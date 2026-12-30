package com.aktcl.aron.core.session

import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.core.common.DispatcherProvider
import com.aktcl.aron.core.common.WallClock
import com.aktcl.aron.core.network.AccessTokenSource
import com.aktcl.aron.core.network.ApiResult
import com.aktcl.aron.core.network.AuthApi
import com.aktcl.aron.core.network.Grant
import com.aktcl.aron.core.network.LoginStatus
import com.aktcl.aron.contract.LoginRequest
import com.aktcl.aron.contract.LoginResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Offline-unlock limits (docs/24 s8.1); the values come from `cfg.auth.*` once the bundle row applies config. */
data class OfflineUnlockPolicy(
    /** `cfg.auth.offline_unlock_max_days` (7). */
    val maxDays: Int = 7,
    /** `cfg.auth.offline_unlock_max_attempts` (10) failures start the cool-down. */
    val maxAttempts: Int = 10,
    /** First cool-down; doubles with every further failure (android-core decision AC-03, docs/status/android-core.md). */
    val cooldownBaseMs: Long = 60_000,
    val cooldownCapMs: Long = 3_600_000,
) {
    /** The limits for [profile]: its own `cfg.auth.*` values when its bundle carried them, within the registry bounds. */
    fun forProfile(profile: UserProfile): OfflineUnlockPolicy = copy(
        maxDays = profile.offlineMaxDays?.takeIf { it in MAX_DAYS_RANGE } ?: maxDays,
        maxAttempts = profile.offlineMaxAttempts?.takeIf { it in MAX_ATTEMPTS_RANGE } ?: maxAttempts,
    )

    fun cooldownAfter(failures: Int): Long {
        if (failures < maxAttempts) return 0
        val doublings = (failures - maxAttempts).coerceAtMost(30)
        return (cooldownBaseMs shl doublings).coerceAtMost(cooldownCapMs).coerceAtLeast(cooldownBaseMs)
    }

    companion object {
        /** Registry bounds (docs/24 s9): a value outside them is ignored and the default holds. */
        val MAX_DAYS_RANGE = 1..14
        val MAX_ATTEMPTS_RANGE = 3..20
    }
}

/** Why an offline unlock was not possible. */
enum class OfflineRefusal {
    NEVER_ONLINE_ON_THIS_PHONE,
    EXPIRED,
    WRONG_PASSWORD,
    COOLDOWN,

    /** The phone's date is before the last online login: wrong clock (or a rollback); offline unlock is refused. */
    CLOCK_INCONSISTENT,
}

/** What the OTP screen shows after Verify (F-SYS-003). [Failed.code] is the contract problem code; null = no answer. */
sealed interface BindOutcome {
    data class Bound(val login: LoginOutcome.LoggedIn) : BindOutcome
    data class Failed(val code: String?, val offline: Boolean = false, val retryAfterS: Int? = null) : BindOutcome

    /** Bound (the OTP is spent), but the password is temporary: the screen goes to the password change, as after login. */
    data object PasswordChangeRequired : BindOutcome
}

/** What the login screen shows after a tap. */
sealed interface LoginOutcome {
    data class LoggedIn(val user: UserProfile, val mode: UnlockMode, val updateRequired: Boolean = false) : LoginOutcome
    data object InvalidCredentials : LoginOutcome
    data class BindRequired(val bindToken: String?) : LoginOutcome {
        override fun toString(): String = "BindRequired(***)"
    }
    data object PasswordChangeRequired : LoginOutcome

    /** 403 and other refusals by the API; [code] picks the localised text (`ERR_AUTH_ACCOUNT_LOCKED`, `ERR_DEVICE_NOT_ENROLLED`, ...). */
    data class Refused(val code: String?, val retryAfterS: Int?) : LoginOutcome

    /** The API could not be reached or could not answer, and offline unlock was not possible. */
    data class OfflineUnavailable(val refusal: OfflineRefusal, val cooldownUntilMs: Long? = null, val serverAnswer: Int? = null) : LoginOutcome
}

/**
 * Login, offline unlock, token storage and refresh for one app (docs/24 s1.2 core-session, s5.3, s8.1).
 *
 * Rules: selling never needs a live token, so a refresh failure only flags [SessionState.Active.reauthRequired];
 * an online "wrong password" never falls back to offline unlock; any transport failure, edge page, 429 or 5xx does
 * (the cloud never blocks the day, docs/23 s5). Several users may log in on one phone; each keeps their own tokens.
 */
class SessionRepository(
    private val authApi: AuthApi,
    private val store: SessionStore,
    private val verifier: PasswordVerifier,
    private val deviceIdentity: DeviceIdentity,
    /** `app_sr`, `app_amo` or `app_tso`. */
    private val client: String,
    private val clock: WallClock = WallClock.System,
    private val policy: OfflineUnlockPolicy = OfflineUnlockPolicy(),
    private val dispatchers: DispatcherProvider = DispatcherProvider.Standard,
) : AccessTokenSource {

    private val loginMutex = Mutex()
    private val refreshMutex = Mutex()
    private val _state = MutableStateFlow<SessionState>(SessionState.Restoring)

    /**
     * Starts as [SessionState.Restoring] (AUD-PERF-05): the stored session is read and its tokens unwrapped by the Keystore
     * off the main thread, never in the constructor (Hilt builds this on the main thread at cold start). The shells show
     * the splash until it settles. Background readers use [settled] instead of `state.value`.
     */
    val state: StateFlow<SessionState> = _state.asStateFlow()
    private val restoreLock = Any()


    private val _onlineLogins = MutableSharedFlow<Long>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * The user id of every completed online login (not a restore, not an offline unlock). Listeners (integrity evidence,
     * docs/24 s8.7) react after the login has returned; nothing here waits for them.
     */
    val onlineLogins: SharedFlow<Long> = _onlineLogins.asSharedFlow()

    /** How long the cold-start restore took (monotonic ms; -1 until it ran). Logged by the shells for D-PERF-05. */
    @Volatile var restoreTookMs: Long = -1L
        private set

    init { // last of the properties: the restore may run inline on a test dispatcher
        CoroutineScope(SupervisorJob() + dispatchers.io).launch { settleBlocking() }
    }

    /**
     * The session once the restore has run (it runs here, on the IO dispatcher, if the background start has not done it
     * yet). Never [SessionState.Restoring].
     */
    suspend fun settled(): SessionState = _state.value.takeIf { it != SessionState.Restoring } ?: withContext(dispatchers.io) { settleBlocking() }

    /**
     * Runs the restore at most once; a login, logout or forget that already moved the state wins (compare-and-set). A
     * Keystore or file failure restores nothing: the user signs in again (offline unlock still works).
     */
    private fun settleBlocking(): SessionState {
        if (_state.value != SessionState.Restoring) return _state.value
        synchronized(restoreLock) {
            if (_state.value == SessionState.Restoring) {
                val start = clock.elapsedRealtimeMs()
                val restored = try { restore() } catch (_: Exception) { SessionState.LoggedOut }
                restoreTookMs = clock.elapsedRealtimeMs() - start
                _state.compareAndSet(SessionState.Restoring, restored)
            }
        }
        return _state.value
    }

    private fun restore(): SessionState {
        val active = store.active() ?: return SessionState.LoggedOut
        val profile = store.profileByUserId(active.userId) ?: return SessionState.LoggedOut
        val mode = runCatching { UnlockMode.valueOf(active.mode) }.getOrDefault(UnlockMode.OFFLINE)
        return SessionState.Active(profile, mode, store.tokens(profile.userId).reauthRequired)
    }

    suspend fun login(username: String, password: String): LoginOutcome {
        settled() // a restore finishing later must not overwrite this login
        return loginMutex.withLock { withContext(dispatchers.io) { loginLocked(SessionStore.normalize(username), password) } }
    }

    private suspend fun loginLocked(username: String, password: String): LoginOutcome {
        val request = LoginRequest(username, password, client, deviceIdentity.deviceUuid)
        return when (val r = authApi.login(request)) {
            is ApiResult.Success -> onLoginAnswer(r.value, password)
            is ApiResult.NotModified -> offlineUnlock(username, password, serverAnswer = 304, updateRequired = false)
            is ApiResult.Transport -> offlineUnlock(username, password, serverAnswer = null, updateRequired = false)
            is ApiResult.Failure -> when {
                r.problem.problemCode == ProblemCode.ERR_AUTH_INVALID_CREDENTIALS -> LoginOutcome.InvalidCredentials
                r.httpStatus == 401 -> LoginOutcome.Refused(r.problem.code, null)
                r.httpStatus == 426 -> offlineUnlock(username, password, 426, updateRequired = true).let {
                    if (it is LoginOutcome.OfflineUnavailable) LoginOutcome.Refused(ProblemCode.ERR_APP_VERSION_UNSUPPORTED.wire, null) else it
                }
                r.httpStatus == 429 || r.httpStatus >= 500 -> offlineUnlock(username, password, r.httpStatus, updateRequired = false).let {
                    if (it is LoginOutcome.OfflineUnavailable && r.httpStatus == 429) {
                        LoginOutcome.Refused(r.problem.code ?: ProblemCode.ERR_RATE_LIMITED.wire, r.problem.retryAfterS ?: r.meta.retryAfterS)
                    } else it
                }
                else -> LoginOutcome.Refused(r.problem.code, r.problem.retryAfterS ?: r.meta.retryAfterS)
            }
        }
    }

    /**
     * Binds this phone to the user with the OTP from the TSO (docs/24 s7.5, F-SYS-003) after a `bind_required` login;
     * [password] is the one just typed (the offline verifier is built from it, as at login). Bengali digits are
     * normalised. Never falls back to offline unlock: binding needs the server once. A refusal keeps nothing; the OTP
     * stays valid on the server unless the code says otherwise (`ERR_DEVICE_LIMIT_REACHED` is refused before the OTP is
     * spent, so the rep can retry once the TSO frees a phone).
     */
    suspend fun bindDevice(bindToken: String, otp: String, password: String): BindOutcome = loginMutex.withLock {
        withContext(dispatchers.io) {
            val digits = otp.map { if (it in '\u09E6'..'\u09EF') '0' + (it - '\u09E6') else it }.joinToString("")
            val answer = try {
                authApi.bindDevice(bindToken, digits)
            } catch (_: IllegalStateException) {
                return@withContext BindOutcome.Failed(null) // no device uuid: nothing to bind (never a crash)
            }
            when (val r = answer) {
                is ApiResult.Success -> when (val o = onLoginAnswer(r.value, password)) {
                    is LoginOutcome.LoggedIn -> BindOutcome.Bound(o)
                    // The server binds before its temporary-password check: the phone IS bound and the OTP is spent.
                    LoginOutcome.PasswordChangeRequired -> BindOutcome.PasswordChangeRequired
                    else -> BindOutcome.Failed(null)
                }
                is ApiResult.Transport, is ApiResult.NotModified -> BindOutcome.Failed(null, offline = true)
                is ApiResult.Failure -> BindOutcome.Failed(r.problem.code ?: "http_${r.httpStatus}", retryAfterS = r.problem.retryAfterS ?: r.meta.retryAfterS)
            }
        }
    }

    /**
     * Whether the server runs enrolment and device management (`LoginResponse.device_management` of the last answered login on
     * this phone; false = PARKED, also before the first login). The logged-out entry shows the enrolment screen first only when
     * this is true; a parked server never asks for enrolment, a bind code or a device approval. Reads a file: call off the main thread.
     */
    fun deviceManagement(): Boolean = runCatching { store.serverFacts().deviceManagement }.getOrDefault(false)

    private fun onLoginAnswer(answer: LoginResponse, password: String): LoginOutcome {
        // Every answered login says where the server stands, whatever its status; a failed write never fails the login.
        runCatching { store.saveServerFacts(ServerFacts(deviceManagement = answer.deviceManagement == true)) }
        return onLoginStatus(answer, password)
    }

    private fun onLoginStatus(answer: LoginResponse, password: String): LoginOutcome = when (answer.status) {
        LoginStatus.OK -> {
            val access = answer.accessToken
            val refresh = answer.refreshToken
            if (access == null || refresh == null) {
                LoginOutcome.Refused(null, null)
            } else {
                val previous = store.profileByUserId(answer.user.userId)
                val profile = UserProfile(
                    userId = answer.user.userId,
                    username = SessionStore.normalize(answer.user.username),
                    fullName = answer.user.fullName,
                    role = answer.user.role,
                    designation = answer.user.designation,
                    locale = answer.user.locale,
                    verifier = verifier.create(password),
                    lastOnlineLoginMs = clock.wallClockMs(),
                    lastOnlineLoginElapsedMs = clock.elapsedRealtimeMs(),
                    highWaterMs = clock.wallClockMs(),
                    observedElapsedMs = clock.elapsedRealtimeMs(),
                    observedBootCount = clock.bootCount(),
                    deviceId = answer.device?.deviceId ?: previous?.deviceId,
                    bindOrdinal = answer.device?.bindOrdinal ?: previous?.bindOrdinal,
                    memoSeqBlockSize = answer.device?.memoSeqBlockSize ?: previous?.memoSeqBlockSize,
                    configVersion = answer.configVersion,
                    scopeVersion = answer.scope?.scopeVersion?.toLong(),
                    // Kept until the user's config is read again: a configured limit is safer than the default meanwhile.
                    offlineMaxDays = previous?.offlineMaxDays,
                    offlineMaxAttempts = previous?.offlineMaxAttempts,
                )
                // Tokens first, then the profile, then the active pointer: a kill between steps leaves either the old
                // session or a complete new one, never a pointer to a user without tokens.
                store.saveTokens(
                    profile.userId,
                    store.tokens(profile.userId).copy(
                        accessToken = access,
                        accessExpiresAt = answer.accessExpiresAt,
                        refreshToken = refresh,
                        refreshExpiresAt = answer.refreshExpiresAt,
                        uploadRefreshToken = answer.uploadRefreshToken ?: store.tokens(profile.userId).uploadRefreshToken,
                        uploadAccessToken = null,
                        uploadAccessExpiresAt = null,
                        scopeVersion = answer.scope?.scopeVersion?.toLong(),
                        reauthRequired = false,
                        uploadReauthRequired = false,
                    ),
                )
                store.saveProfile(profile)
                activate(profile, UnlockMode.ONLINE, reauthRequired = false, updateRequired = false)
                _onlineLogins.tryEmit(profile.userId)
                LoginOutcome.LoggedIn(profile, UnlockMode.ONLINE)
            }
        }
        LoginStatus.BIND_REQUIRED -> LoginOutcome.BindRequired(answer.bindToken)
        LoginStatus.PASSWORD_CHANGE_REQUIRED -> LoginOutcome.PasswordChangeRequired
        else -> LoginOutcome.Refused(null, null) // mfa_required is a web outcome; a phone never gets it
    }

    private fun offlineUnlock(username: String, password: String, serverAnswer: Int?, updateRequired: Boolean): LoginOutcome {
        val stored = store.profileByUsername(username)
            ?: return LoginOutcome.OfflineUnavailable(OfflineRefusal.NEVER_ONLINE_ON_THIS_PHONE, serverAnswer = serverAnswer)
        val wall = clock.wallClockMs()
        val elapsed = clock.elapsedRealtimeMs()
        if (wall < stored.lastOnlineLoginMs - CLOCK_TOLERANCE_MS) {
            return LoginOutcome.OfflineUnavailable(OfflineRefusal.CLOCK_INCONSISTENT, serverAnswer = serverAnswer)
        }
        // Setting the date back never helps: time only moves forward from the highest value seen.
        val now = maxOf(wall, stored.highWaterMs)
        val profile = aged(stored.copy(highWaterMs = now), elapsed)
        val policy = policy.forProfile(profile)
        if (inCooldown(profile, now, elapsed)) {
            store.saveProfile(profile)
            return LoginOutcome.OfflineUnavailable(OfflineRefusal.COOLDOWN, profile.cooldownUntilMs, serverAnswer)
        }
        // Without a reboot since the login, the monotonic clock proves how much real time has passed, whatever the date says.
        val realAge = if (elapsed >= profile.lastOnlineLoginElapsedMs) elapsed - profile.lastOnlineLoginElapsedMs else 0L
        if (maxOf(now - profile.lastOnlineLoginMs, realAge, profile.provenAgeMs) > policy.maxDays * DAY_MS) {
            store.saveProfile(profile)
            return LoginOutcome.OfflineUnavailable(OfflineRefusal.EXPIRED, serverAnswer = serverAnswer)
        }
        if (!verifier.matches(password, profile.verifier)) {
            val failures = profile.offlineFailures + 1
            val cooldown = policy.cooldownAfter(failures)
            val updated = if (cooldown > 0) {
                profile.copy(
                    offlineFailures = failures, cooldownUntilMs = now + cooldown,
                    cooldownStartElapsedMs = elapsed, cooldownUntilElapsedMs = elapsed + cooldown,
                )
            } else {
                profile.copy(offlineFailures = failures)
            }
            store.saveProfile(updated)
            return if (cooldown > 0) LoginOutcome.OfflineUnavailable(OfflineRefusal.COOLDOWN, updated.cooldownUntilMs, serverAnswer)
            else LoginOutcome.OfflineUnavailable(OfflineRefusal.WRONG_PASSWORD, serverAnswer = serverAnswer)
        }
        val unlocked = profile.copy(offlineFailures = 0, cooldownUntilMs = 0, cooldownStartElapsedMs = 0, cooldownUntilElapsedMs = 0)
        store.saveProfile(unlocked)
        activate(unlocked, UnlockMode.OFFLINE, store.tokens(unlocked.userId).reauthRequired, updateRequired)
        return LoginOutcome.LoggedIn(unlocked, UnlockMode.OFFLINE, updateRequired)
    }

    /** Adds the uptime seen since [UserProfile.observedElapsedMs] (after a reboot: everything since boot) to the proven age. */
    private fun aged(p: UserProfile, elapsed: Long): UserProfile {
        val boot = clock.bootCount()
        val base = if (p.observedElapsedMs > 0) p.observedElapsedMs else p.lastOnlineLoginElapsedMs
        val rebooted = elapsed < base || (boot > 0 && p.observedBootCount > 0 && boot != p.observedBootCount)
        val passed = if (rebooted) elapsed else elapsed - base
        return p.copy(provenAgeMs = p.provenAgeMs + passed, observedElapsedMs = elapsed, observedBootCount = boot)
    }

    /**
     * Records that time passed for the signed-in user (app in front, a sync run): the date high-water mark and the proven
     * uptime, so the 7-day offline window cannot be stretched by rebooting and setting the date back. Never throws.
     */
    suspend fun noteTimePassing() {
        settled()
        loginMutex.withLock { // never interleaved with a login writing the same profile
            try {
                val id = (state.value as? SessionState.Active)?.user?.userId ?: return
                val p = withContext(dispatchers.io) { store.profileByUserId(id) } ?: return
                withContext(dispatchers.io) {
                    store.saveProfile(aged(p.copy(highWaterMs = maxOf(p.highWaterMs, clock.wallClockMs())), clock.elapsedRealtimeMs()))
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Keeps [userId]'s `cfg.auth.offline_unlock_max_days` and `_max_attempts` (F-SYS-052) in the profile, which the offline
     * unlock reads before any database is open. Called after the user's config is (re)read; null clears to the default.
     * A user with no profile on this phone gets nothing. Never throws.
     */
    suspend fun noteOfflineUnlockConfig(userId: Long, maxDays: Int?, maxAttempts: Int?) {
        settled()
        loginMutex.withLock {
            try {
                val p = withContext(dispatchers.io) { store.profileByUserId(userId) } ?: return
                val days = maxDays?.takeIf { it in OfflineUnlockPolicy.MAX_DAYS_RANGE }
                val attempts = maxAttempts?.takeIf { it in OfflineUnlockPolicy.MAX_ATTEMPTS_RANGE }
                if (p.offlineMaxDays == days && p.offlineMaxAttempts == attempts) return
                withContext(dispatchers.io) { store.saveProfile(p.copy(offlineMaxDays = days, offlineMaxAttempts = attempts)) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    /**
     * The cool-down runs on elapsedRealtime, which date changes cannot move. After a reboot (elapsed below the start) the
     * monotonic clock restarted: the cool-down then lasts until BOTH its wall-clock end has passed and its full length has
     * run since boot, so neither a reboot nor a date change shortens it.
     */
    private fun inCooldown(p: UserProfile, now: Long, elapsed: Long): Boolean {
        if (p.cooldownUntilMs == 0L) return false
        val rebooted = elapsed < p.cooldownStartElapsedMs
        if (!rebooted) return elapsed < p.cooldownUntilElapsedMs
        return now < p.cooldownUntilMs || elapsed < p.cooldownUntilElapsedMs - p.cooldownStartElapsedMs
    }

    private fun activate(profile: UserProfile, mode: UnlockMode, reauthRequired: Boolean, updateRequired: Boolean) {
        store.saveActive(ActiveSession(profile.userId, mode.name))
        _state.value = SessionState.Active(profile, mode, reauthRequired, updateRequired)
    }

    /**
     * Ends the session on this phone at once. The user's database, outbox and upload grant stay (D24-57): logging out
     * never deletes or blocks pending rows. The server revocation runs afterwards, best effort, with a short timeout;
     * offline it simply fails and the server-side family expires on its own.
     */
    suspend fun logout() {
        settled()
        val revoke = loginMutex.withLock {
            val active = _state.value as? SessionState.Active ?: return
            val userId = active.user.userId
            val tokens = withContext(dispatchers.io) {
                store.tokens(userId).also { t ->
                    store.saveTokens(userId, t.copy(accessToken = null, accessExpiresAt = null, refreshToken = null, refreshExpiresAt = null))
                    store.saveActive(null)
                }
            }
            _state.value = SessionState.LoggedOut
            tokens
        }
        val access = revoke.accessToken
        if (access != null && revoke.refreshToken != null) {
            withContext(dispatchers.io) { runCatching { authApi.logout("session", revoke.refreshToken, access) } }
        }
    }

    /**
     * After a TSO wipe (F-SYS-022, android-sys LogoutFlow): drops [userId]'s tokens (upload grant included), profile and
     * offline verifier, so the phone keeps nothing that could sign that user in or upload as them. Local only; the
     * session was already ended by [logout].
     */
    suspend fun forgetUser(userId: Long) {
        settled() // a restore still running must not bring back the user forgotten here
        loginMutex.withLock {
            withContext(dispatchers.io) { store.forget(userId) }
            if ((_state.value as? SessionState.Active)?.user?.userId == userId) _state.value = SessionState.LoggedOut
        }
    }

    // ---- AccessTokenSource: used by every authenticated call of core-network ----

    override fun currentAccessToken(grant: Grant): String? {
        val active = settleBlocking() as? SessionState.Active ?: return null // network threads only, never main
        val tokens = store.tokens(active.user.userId)
        return if (grant == Grant.FULL) tokens.accessToken else tokens.uploadAccessToken
    }

    /**
     * The stored upload-grant access token of [userId], whether or not that user is the active one (the sync engine
     * uploads a logged-out or switched-away user's rows under that user's own grant, D24-57). Null when none is held;
     * the engine then calls [refresh] with [Grant.UPLOAD].
     */
    suspend fun uploadAccessToken(userId: Long): String? = withContext(dispatchers.io) { store.tokens(userId).uploadAccessToken }

    /**
     * The stored full-grant access token of [userId] (the one every API route accepts), for the on-demand reads of the day screens
     * (`GET /v1/sync/totals`, `GET /v1/memos`): the upload-grant token is accepted by the batch upload only, so those reads were
     * answered 401 (field finding 2026-12-06). Null when none is held; the caller then calls [refresh] with [Grant.FULL].
     */
    suspend fun fullAccessToken(userId: Long): String? = withContext(dispatchers.io) { store.tokens(userId).accessToken }

    /**
     * The token an upload of [userId]'s rows and photos goes out with (D-UPLOAD-GRANT-01). Normally the upload grant's; once that grant has
     * ended (it idles out after 7 days without an upload, a phone's sign-in after 30) the signed-in user's own full token, which the server
     * takes on the same routes. Without this a phone unused for a week sold on and never sent a row, and nobody was told. A user who
     * logged out holds no full token, so nothing changes for them.
     */
    suspend fun uploadToken(userId: Long): String? = withContext(dispatchers.io) {
        store.tokens(userId).let { it.uploadAccessToken ?: if (it.uploadRefreshToken == null) it.accessToken else null }
    }

    /** Renews what [uploadToken] returns: the upload grant, or the full one when the upload grant has ended (never because the network failed). */
    suspend fun refreshForUpload(userId: Long, rejected: String? = null): Boolean {
        suspend fun ended() = withContext(dispatchers.io) { store.tokens(userId).uploadRefreshToken == null }
        if (!ended() && refresh(userId, Grant.UPLOAD, rejected)) return true
        if (!ended()) return false
        val held = fullAccessToken(userId)
        return (held != null && held != rejected) || refresh(userId, Grant.FULL, rejected)
    }

    override suspend fun refreshAfterUnauthorized(grant: Grant, rejectedToken: String?, code: ProblemCode?): Boolean {
        val active = settled() as? SessionState.Active ?: return false
        return refresh(active.user.userId, grant, rejectedToken)
    }

    /**
     * Rotates the refresh token of [grant] for [userId] (also used by the sync engine to obtain an upload access token
     * for a user who is not the active one). Returns true when a new access token is stored.
     *
     * The network call runs outside the session lock; the result is written under it and only if the token that was
     * sent is still the stored one, so a logout or a new login that happened meanwhile is never overwritten.
     */
    suspend fun refresh(userId: Long, grant: Grant, rejectedToken: String? = null): Boolean = refreshMutex.withLock {
        val sent = withContext(dispatchers.io) {
            val tokens = store.tokens(userId)
            val current = if (grant == Grant.FULL) tokens.accessToken else tokens.uploadAccessToken
            if (current != null && rejectedToken != null && current != rejectedToken) return@withContext null // rotated meanwhile
            (if (grant == Grant.FULL) tokens.refreshToken else tokens.uploadRefreshToken) ?: ""
        } ?: return@withLock true
        if (sent.isEmpty()) return@withLock false
        val result = withContext(dispatchers.io) { authApi.refresh(sent, grant) }
        loginMutex.withLock {
            withContext(dispatchers.io) {
                val tokens = store.tokens(userId)
                val stillSame = (if (grant == Grant.FULL) tokens.refreshToken else tokens.uploadRefreshToken) == sent
                if (!stillSame) return@withContext false // logged out or logged in again meanwhile: drop the result
                when (result) {
                    is ApiResult.Success -> {
                        val pair = result.value
                        store.saveTokens(
                            userId,
                            if (grant == Grant.FULL) {
                                tokens.copy(
                                    accessToken = pair.accessToken, accessExpiresAt = pair.accessExpiresAt,
                                    refreshToken = pair.refreshToken ?: sent, refreshExpiresAt = pair.refreshExpiresAt,
                                    scopeVersion = pair.scopeVersion.toLong(), reauthRequired = false,
                                )
                            } else {
                                tokens.copy(
                                    uploadAccessToken = pair.accessToken, uploadAccessExpiresAt = pair.accessExpiresAt,
                                    uploadRefreshToken = pair.refreshToken ?: sent, uploadReauthRequired = false,
                                )
                            },
                        )
                        if (grant == Grant.FULL) setReauth(userId, false)
                        true
                    }
                    is ApiResult.Failure -> {
                        if (endsFamily(grant, result.problem.problemCode)) {
                            // The family is gone (reused, invalid, password changed): keep selling, ask for the password later.
                            store.saveTokens(
                                userId,
                                if (grant == Grant.FULL) tokens.copy(accessToken = null, refreshToken = null, reauthRequired = true)
                                else tokens.copy(uploadAccessToken = null, uploadRefreshToken = null, uploadReauthRequired = true),
                            )
                            if (grant == Grant.FULL) setReauth(userId, true)
                        }
                        false
                    }
                    is ApiResult.NotModified, is ApiResult.Transport -> false
                }
            }
        }
    }

    /**
     * Only these answers end a refresh family (docs/24 s3.4). A bad device proof, a suspended device or a lockout keeps
     * the tokens: the next attempt (fixed key, lifted suspension) can still succeed. The upload grant survives a password
     * change and a user disable (D24-57), so those end only the full grant.
     */
    private fun endsFamily(grant: Grant, code: ProblemCode?): Boolean = when (code) {
        ProblemCode.ERR_AUTH_REFRESH_INVALID, ProblemCode.ERR_AUTH_REFRESH_REUSED -> true
        ProblemCode.ERR_PASSWORD_CHANGED, ProblemCode.ERR_AUTH_USER_DISABLED -> grant == Grant.FULL
        else -> false
    }

    private fun setReauth(userId: Long, value: Boolean) {
        val s = _state.value
        if (s is SessionState.Active && s.user.userId == userId && s.reauthRequired != value) _state.value = s.copy(reauthRequired = value)
    }

    private companion object {
        const val DAY_MS = 86_400_000L

        /** A clock a little behind the server-stamped login time (NTP drift) is not a rollback. */
        const val CLOCK_TOLERANCE_MS = 10 * 60_000L
    }
}
