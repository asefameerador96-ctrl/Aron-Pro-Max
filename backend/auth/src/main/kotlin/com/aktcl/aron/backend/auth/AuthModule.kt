package com.aktcl.aron.backend.auth

import com.aktcl.aron.backend.platform.AdminModules
import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.Audience
import com.aktcl.aron.backend.platform.AuthGuardDeps
import com.aktcl.aron.backend.platform.DeviceProof
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.JwtKeys
import com.aktcl.aron.backend.platform.PortalLevels
import com.aktcl.aron.backend.platform.ReachResolver
import com.aktcl.aron.backend.platform.ServerConfig
import com.aktcl.aron.backend.platform.authenticated
import com.aktcl.aron.backend.platform.principal
import com.aktcl.aron.backend.platform.RateLimiter
import com.aktcl.aron.backend.platform.toProblem
import com.aktcl.aron.backend.platform.receiveStrict
import com.aktcl.aron.backend.platform.wire
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import com.aktcl.aron.rules.BusinessDate
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.toJavaLocalDate

/** Everything the auth routes need, wired by backend:app. */
class AuthDeps(
    val login: LoginService,
    val refresh: RefreshService,
    val issuer: TokenIssuer,
    val users: UserStore,
    val devices: DeviceStore,
    val keys: JwtKeys,
    val reach: ReachResolver,
    val config: ServerConfig,
    val guard: AuthGuardDeps,
    val clock: AronClock = AronClock.SYSTEM,
    /** Front Door profile id (`X-Azure-FDID`); only then is `X-Azure-ClientIP` trusted for the lockout IP class. */
    val trustedFrontDoorId: String? = null,
    /** The caller's role row of `cfg.web.menu_by_role` (contract v1.2 `Me.menus`, R10); wired to ConfigPermissions.menusForRole. */
    val menusForRole: (String) -> List<kotlinx.serialization.json.JsonElement>? = { null },
)

/** Mounts the auth endpoints of this build under /v1 (contract tag `auth`). */
fun Route.authRoutes(d: AuthDeps) {
    // docs/21 s6.1 (AUD-SEC-02): at most 20 refreshes per hour per phone, counted against the device the token's
    // family is bound to and only after its proof verified (a spoofed X-Device-Id never spends a real phone's budget);
    // every call, junk included, also counts against its caller's IP class (checker findings 2 and 3).
    val refreshPerDevice = RateLimiter(20, 3_600, d.clock)
    val refreshPerIpClass = RateLimiter(600, 60, d.clock)
    route("/auth") {
        post("/login") {
            val req = call.receiveStrict(LoginRequest.serializer())
            val res = withContext(Dispatchers.IO) { d.login.login(req, LoginContext(call.request.headers["X-App-Version"], call.clientIp(d.trustedFrontDoorId))) }
            call.respond(if (req.client == "web") call.webCookie(res.refresh_token, res.refresh_expires_at).let { res.copy(refresh_token = null) } else res)
        }
        post("/refresh") {
            val req = call.receiveStrict(RefreshRequest.serializer())
            val ip = refreshPerIpClass.tryAcquire("ip:" + LoginService.ipClass(call.clientIp(d.trustedFrontDoorId)))
            if (!ip.allowed) throw ip.toProblem("too many refreshes; retry later")
            val pair = withContext(Dispatchers.IO) {
                refresh(call, req, d) { deviceId ->
                    refreshPerDevice.tryAcquire("d:$deviceId").let { if (!it.allowed) throw it.toProblem("too many refreshes from this phone; retry later") }
                }
            }
            val web = req.refresh_token == null
            call.respond(if (web) call.webCookie(pair.refresh_token, pair.refresh_expires_at).let { pair.copy(refresh_token = null) } else pair)
        }
        // The login's mfa_token travels in the body (contract verifyMfa, `security: []`); only aud aron-mfa is accepted.
        post("/mfa/verify") {
            val req = call.receiveStrict(MfaVerifyRequest.serializer())
            if (req.mfa_token.length > 4096) throw ApiProblem(ProblemCode.ERR_VALIDATION, "mfa_token is too long", errors = listOf(FieldError("/mfa_token", "max_length")))
            val p = try { d.guard.verifier.verify(req.mfa_token, setOf(Audience.MFA)) } catch (e: ApiProblem) {
                throw ApiProblem(ProblemCode.ERR_AUTH_MFA_INVALID, "the sign-in has expired; sign in again")
            }
            val res = withContext(Dispatchers.IO) { d.login.verifyMfa(p, req.code) }
            call.respond(call.webCookie(res.refresh_token, res.refresh_expires_at).let { res.copy(refresh_token = null) })
        }
        get("/jwks") {
            call.respond(Jwks(d.keys.publicJwks().map {
                JwkEcPublic("EC", "P-256", it.x.toString(), it.y.toString(), it.keyID, "sig", "ES256")
            }))
        }
    }
    // An access token (204) or a web login's password_change_token (200 LoginResponse, R15); a temporary password may call it.
    authenticated(d.guard, { audiences = setOf(Audience.API, Audience.PWCHANGE); allowPasswordChangeRequired = true }) {
        post("/auth/change-password") {
            val req = call.receiveStrict(ChangePasswordRequest.serializer())
            val p = call.principal
            // A web BFF forwards its aron_rt so its own session survives the change (docs/21 s2: "except the caller's").
            val callerRt = call.request.cookies["aron_rt"]
            val res = withContext(Dispatchers.IO) { d.login.changePassword(p, req, callerRt) }
            if (res == null) call.respond(io.ktor.http.HttpStatusCode.NoContent)
            else call.respond(call.webCookie(res.refresh_token, res.refresh_expires_at).let { res.copy(refresh_token = null) })
        }
    }
    // TOTP enrolment (F-WEB-043): a full web session, or the login's mfa_token for the first enrolment of an MFA role.
    authenticated(d.guard, { audiences = setOf(Audience.API, Audience.MFA) }) {
        post("/auth/mfa/enrol") {
            val p = call.principal
            val res = withContext(Dispatchers.IO) { d.login.enrolMfa(p) }
            call.response.headers.append(io.ktor.http.HttpHeaders.CacheControl, "no-store")
            call.respond(res)
        }
    }
    // The login's bind_token only (aud aron-bind); X-Device-Id must name the token's device (the guard checks it).
    authenticated(d.guard, { audiences = setOf(Audience.BIND); allowPasswordChangeRequired = true }) {
        post("/auth/bind-device") {
            val req = call.receiveStrict(BindDeviceRequest.serializer())
            val p = call.principal
            call.respond(withContext(Dispatchers.IO) { d.login.bindDevice(p, req, call.request.headers["X-Device-Proof"]) })
        }
    }
    // Logout (F-API-031): the full or the upload grant. The upload grant may call it too (s3.2), and so may a temporary
    // password; a stale scope version never blocks it.
    authenticated(d.guard, { audiences = setOf(Audience.API, Audience.UPLOAD); allowPasswordChangeRequired = true; checkScopeVersion = false }) {
        post("/auth/logout") {
            val req = call.receiveStrict(LogoutRequest.serializer())
            val p = call.principal
            withContext(Dispatchers.IO) { logout(call, p, req, d) }
            if (!p.isPhone) call.response.headers.append("Set-Cookie", "aron_rt=; Path=/v1/auth/refresh; HttpOnly; Secure; SameSite=Strict; Max-Age=0", safeOnly = false)
            call.respond(io.ktor.http.HttpStatusCode.NoContent)
        }
    }
    authenticated(d.guard) {
        // PII step-up (D-AUTHZ-PII): a web API session re-enters its password (and TOTP) for a short reveal window.
        post("/auth/reauth") {
            val req = call.receiveStrict(ReauthRequest.serializer())
            val p = call.principal
            val res = withContext(Dispatchers.IO) { d.login.reauth(p, req, call.attributes.getOrNull(com.aktcl.aron.backend.platform.RequestIdKey)) }
            call.response.headers.append(io.ktor.http.HttpHeaders.CacheControl, "no-store")
            call.respond(res)
        }
        get("/me") {
            val p = call.principal
            withContext(Dispatchers.IO) { me(call, d) }.let { call.respond(it) }
        }
    }
}

private fun me(call: ApplicationCall, d: AuthDeps): Me {
            val p = call.principal
            val user = d.users.findById(p.userId) ?: throw ApiProblem(ProblemCode.ERR_UNAUTHENTICATED)
            val reach = d.reach.reach(user.id, user.role, user.scopeVersion, BusinessDate.of(d.clock.now().toEpochMilli()).toJavaLocalDate())
            return Me(
                user = UserSummary(user.id, user.username, user.fullName, user.role, user.designation, user.locale),
                permissions = p.permissions,
                scope = ScopeSummary(user.scopeVersion, reach.topNodes.take(16).map { NodeRef(it.type, it.id, it.code, it.name) }),
                pii = p.pii,
                pii_until = if (p.pii) p.piiUntil?.wire() else null,
                mfa_enabled = user.mfaEnabled,
                menus = d.menusForRole(user.role.wire)?.take(200),
                modules = when (p.role) {
                    Role.SUPERADMIN -> AdminModules.ALL.associateWith { "w" }
                    Role.ADMIN -> p.modules
                    else -> null
                },
                brands = if (p.role == Role.BRAND) p.brands else null,
                // tso-manual B1: drives the web Tickets menu. Lane X2 (lead ruling R-W-09 (1)): true only for a caller who may
                // write at the desk, the rule the ticket writes enforce: the desk permission, and for an ADMIN module
                // `support` at `w` (a read grant, or no grant, leaves the desk's writes 403 at the module gate).
                support_desk = "support.ticket.manage" in p.permissions && (p.role != Role.ADMIN || p.modules?.get("support") == "w"),
                device_management = d.config.deviceManagement,
            )
}

/**
 * `session` revokes the full grant at once: the presented refresh tokens' families (body and the web aron_rt cookie, the caller's only)
 * and, on a phone, every full family of the user on that phone. `upload` revokes the upload grant (the phone calls
 * it after its outbox and media queue are empty, D24-57); `all` both. A token of another user is ignored. Idempotent.
 */
private fun logout(call: ApplicationCall, p: com.aktcl.aron.backend.platform.AronPrincipal, req: LogoutRequest, d: AuthDeps) {
    val grants = when (req.scope) { "session" -> setOf(Grant.FULL); "upload" -> setOf(Grant.UPLOAD); else -> setOf(Grant.FULL, Grant.UPLOAD) }
    listOfNotNull(req.refresh_token, call.request.cookies["aron_rt"]).forEach { t ->
        d.refresh.peek(t)?.family?.let { f -> if (f.userId == p.userId && f.grant in grants) d.refresh.revoke(f.id, RefreshService.REASON_LOGOUT) }
    }
    if (p.isPhone) grants.forEach { g -> d.refresh.revokeDeviceGrant(p.userId, p.deviceId, p.deviceUuid, g, RefreshService.REASON_LOGOUT) }
}

/** [proven] is called with the family's device id once the phone's grant and proof checks passed (per-phone limit). */
private fun refresh(call: ApplicationCall, req: RefreshRequest, d: AuthDeps, proven: (Long) -> Unit = {}): TokenPair {
    val token = req.refresh_token ?: call.request.cookies["aron_rt"]
        ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "refresh_token is required", errors = listOf(FieldError("/refresh_token", "required")))
    val grant = if (req.grant == "upload") Grant.UPLOAD else Grant.FULL
    val row = d.refresh.peek(token) ?: throw ApiProblem(ProblemCode.ERR_AUTH_REFRESH_INVALID, "refresh token invalid or expired")
    val fam = row.family

    // A phone grant is bound to its device: X-Device-Id must name it and, once the device has a key, prove it.
    var deviceUuid: String? = null
    if (fam.flavour != "web") {
        // A phone family must be bound to a device row; an unbound one could be replayed from any phone.
        if (fam.deviceId == null) throw ApiProblem(ProblemCode.ERR_DEVICE_PROOF_INVALID, "grant is not bound to a device")
        val headerUuid = call.request.headers["X-Device-Id"]?.lowercase()
            ?: throw ApiProblem(ProblemCode.ERR_DEVICE_PROOF_INVALID, "X-Device-Id is required")
        if (req.device_uuid != null && req.device_uuid != headerUuid) throw ApiProblem(ProblemCode.ERR_DEVICE_PROOF_INVALID, "device_uuid differs from X-Device-Id")
        val device = d.devices.findByUuid(headerUuid)
        if (fam.deviceId != null && device?.id != fam.deviceId) throw ApiProblem(ProblemCode.ERR_DEVICE_PROOF_INVALID, "grant belongs to another device")
        val key = device?.publicKeyJwk?.let(DeviceProof::publicKey)
        if (key != null) {
            val proof = call.request.headers["X-Device-Proof"] ?: throw ApiProblem(ProblemCode.ERR_DEVICE_PROOF_INVALID, "X-Device-Proof is required")
            val ok = DeviceProof.verifyBucketed(key, proof, d.clock.now().epochSecond) { b -> DeviceProof.refreshString(headerUuid, token, b) }
            if (!ok) throw ApiProblem(ProblemCode.ERR_DEVICE_PROOF_INVALID, "device proof does not verify")
        } else if (d.config.bool("cfg.device.require_enrolled")) {
            // In production every phone has a usable Keystore key; without one there is nothing to prove with.
            throw ApiProblem(ProblemCode.ERR_DEVICE_PROOF_INVALID, "device key unknown")
        }
        // Dev database (require_enrolled false): a phone with no usable key (none, or the seed's placeholder) is bound
        // by device_id and X-Device-Id only (DECISIONS.md).
        proven(fam.deviceId!!)
        // Device management parked: the phone's state refuses nothing (the login did not either).
        if (device != null && grant == Grant.FULL && d.config.deviceManagement) {
            when (device.state) {
                "suspended" -> throw ApiProblem(ProblemCode.ERR_DEVICE_SUSPENDED)
                "revoked", "replaced" -> throw ApiProblem(ProblemCode.ERR_DEVICE_REVOKED)
            }
        }
        deviceUuid = headerUuid
    }

    // Every refusal happens BEFORE rotation, so a refused attempt never consumes the token.
    val user = d.users.findById(fam.userId) ?: throw ApiProblem(ProblemCode.ERR_AUTH_REFRESH_INVALID)
    // The upload grant survives user disable so captured rows always reach the server (docs/24 s8.1, D24-57).
    if (grant == Grant.FULL && user.status != "active") throw ApiProblem(ProblemCode.ERR_AUTH_USER_DISABLED)
    // D-ROLES-02: a web family of an SR or AMO (opened before the rule, or after a role change) never refreshes, and a
    // phone family refreshes its full grant only for its flavour's field role (a TSO made BRAND must not keep a tso app
    // token with the new role's reach). The upload grant survives, as it survives a disable.
    if (fam.flavour == "web" && user.role in PortalLevels.NO_PORTAL) throw ApiProblem(ProblemCode.ERR_AUTH_PORTAL_NOT_ALLOWED, "this account uses the field app only")
    if (fam.flavour != "web" && grant == Grant.FULL && PortalLevels.PHONE_ROLE[fam.flavour] != user.role) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "this account cannot use this app")
    // A web family opened without TOTP never refreshes for a user who needs it now (promoted into an MFA role, or
    // enrolled since): the next login asks for the code (BC-89). Only where the store knows the family's amr.
    if (fam.flavour == "web" && fam.amr != null && "mfa" !in fam.amr && (user.role.wire in d.login.mfaRoles() || user.mfaEnabled)) {
        throw ApiProblem(ProblemCode.ERR_AUTH_REFRESH_INVALID, "a login with the second factor is required")
    }
    val rotated = d.refresh.rotate(token, grant)
    // Checker round 2 (B1-bis): the upload grant of a phone whose user changed role (TSO made NATIONAL, SR made BRAND) keeps
    // its flavour's field role, so the captured rows still arrive (D24-57) but ingest judges them by the field role's
    // assignment, never by the new role's national reach; the guard refuses an upload token of any other role.
    val minted = if (fam.flavour != "web" && grant == Grant.UPLOAD) PortalLevels.PHONE_ROLE[fam.flavour]?.let { user.copy(role = it) } ?: user else user
    val access = d.issuer.access(
        TokenSubject(minted, fam.deviceId, deviceUuid, fam.flavour, amr = fam.amr ?: listOf("pwd")),
        if (grant == Grant.UPLOAD) Audience.UPLOAD else Audience.API,
    )
    return TokenPair(
        access_token = access.token,
        access_expires_at = access.expiresAt.wire(),
        refresh_token = rotated.token,
        refresh_expires_at = (rotated.family.absoluteExpiresAt ?: rotated.tokenExpiresAt).wire(),
        scope_version = user.scopeVersion,
        server_time = d.clock.now().wire(),
    )
}

/**
 * Client address for the lockout IP class only (never for rate limits). `X-Azure-ClientIP` is trusted only when the
 * request carries our Front Door id (`X-Azure-FDID` = ARON_FRONT_DOOR_ID); `X-Forwarded-For` is never trusted
 * (the client writes it). Otherwise the socket address.
 */
fun ApplicationCall.clientIp(trustedFrontDoorId: String?): String? {
    val fd = request.headers["X-Azure-FDID"]
    if (trustedFrontDoorId != null && fd == trustedFrontDoorId) request.headers["X-Azure-ClientIP"]?.let { return it }
    return request.local.remoteAddress
}

/**
 * Web refresh token as the `aron_rt` cookie (contract: null in the body on the web; HttpOnly, Secure,
 * SameSite=Strict, Path=/v1/auth/refresh). The BFF is the cookie jar for the browser.
 */
private fun ApplicationCall.webCookie(token: String?, expiresAt: String?) {
    if (token == null) return
    val maxAge = expiresAt?.let { java.time.Duration.between(java.time.Instant.now(), java.time.Instant.parse(it)).seconds.coerceAtLeast(0) }
    response.headers.append(
        "Set-Cookie",
        "aron_rt=$token; Path=/v1/auth/refresh; HttpOnly; Secure; SameSite=Strict" + (maxAge?.let { "; Max-Age=$it" } ?: ""),
        safeOnly = false,
    )
}
