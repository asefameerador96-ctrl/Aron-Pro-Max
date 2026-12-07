package com.aktcl.aron.feature.outlet

import com.aktcl.aron.core.common.ClientIds
import com.aktcl.aron.core.database.entity.VisitEntity
import com.aktcl.aron.rules.FixInput
import com.aktcl.aron.rules.GeoAction
import com.aktcl.aron.rules.GeoVerdict
import com.aktcl.aron.rules.GeoVerdictResult
import com.aktcl.aron.rules.GeoVerdicts
import com.aktcl.aron.rules.OutletGeo
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the visit screen shows (F-SR-017). */
sealed interface VisitUiState {
    data object Idle : VisitUiState
    data object ReadingFix : VisitUiState

    /** The geo check is not final: show the Bangla out-of-range message with Refresh (and Force Sale once allowed). */
    data class NeedsDecision(
        val outlet: VisitOutlet,
        val result: GeoVerdictResult,
        val refreshCount: Int,
        val refreshLeft: Boolean,
        val refreshMax: Int,
        val forceSaleAvailable: Boolean,
        val mockWarning: Boolean,
        /**
         * D-GEOCALL-01: the fix is beyond the outlet's outer limit of a force sale ([VisitOutlet.forceSaleMaxM]), so a force sale is refused and the screen says to go to the outlet.
         * Refresh stays (a better fix may be closer); [forceSaleAvailable] is false whenever this is true.
         */
        val tooFarForForceSale: Boolean = false,
        /** The phone's position of the last fix, for the on-demand map (N-041); null without a fix. */
        val phoneLat: Double? = null,
        val phoneLng: Double? = null,
    ) : VisitUiState

    /** The visit row is committed; the sale may continue. */
    data class Open(val visit: OpenVisit) : VisitUiState

    /** Location is off or precise location is denied: the visit screen is blocked until fixed; no Force Sale (docs/24 s11.2). */
    data class LocationBlocked(val reason: String) : VisitUiState

    /** The commit failed (database error): nothing was written; the rep may try again. */
    data class CommitFailed(
        val outlet: VisitOutlet,
        /** Why (D-SRFIX-01): the words the card shows; [CommitFailure.STORAGE] keeps the plain retry text. */
        val failure: CommitFailure = CommitFailure.STORAGE,
        /** The exception's simple class name, for the log and a support report; never shown as an error code to the rep. */
        val typeTag: String = "",
    ) : VisitUiState

    /** Mock policy `block_sale`: the visit is recorded and the rep sees "mock location detected". */
    data class Blocked(val visit: OpenVisit) : VisitUiState
}

/** Why a visit commit failed, so the card tells the rep what to do (D-SRFIX-01). */
enum class CommitFailure {
    /** The route-day is closed by the zone's Final Submit: the lock text. */
    LOCKED,

    /** The rep's own Sales Submit stands for the route-day: the submit text. */
    DAY_SUBMITTED,

    /** D-LEAD-PREREQ-04 ruling 4: the check-in gate refused (no check-in on the call's date): the card says to check in, never the generic failure. */
    NOT_CHECKED_IN,

    /** The date is already checked out: the card says so. */
    CHECKED_OUT,

    /** Any other failure (storage, a constraint): nothing was stored, try again. */
    STORAGE,
}

/** The committed visit that sale screens (android-sr-b) build on. */
data class OpenVisit(
    val visitUuid: String,
    val outletId: Long,
    val routeId: Long,
    val geoVerdict: String,
    val geoAction: String,
    val geoValidated: Boolean,
    val photoValidated: Boolean,
    val forceReasonCode: String?,
    val openedAtIso: String,
) {
    /**
     * True only for a call the phone's own geofence passed (D-OWNER/device walk D-force): a force sale, a manual override or a
     * restored call of one is NEVER a clean geo sale, whatever a later screen has in memory. Every visit decides this again
     * from its own row, so an earlier force sale at the outlet cannot make this one look clean (docs/05).
     */
    val cleanGeoSale: Boolean get() = geoValidated && forceReasonCode == null && geoAction == GeoAction.SALE_ALLOWED.wire

    /** The stored verdict of this visit, for a screen with no fix in memory (a call restored after a relaunch). */
    val verdict: GeoVerdict? get() = GeoVerdict.entries.firstOrNull { it.wire == geoVerdict }
}

/** The one place that holds the visit in progress; sale, review, QC and dues screens read it and never open a visit. */
class VisitSession {
    private val state = MutableStateFlow<OpenVisit?>(null)
    val current: StateFlow<OpenVisit?> = state.asStateFlow()
    private val geoState = MutableStateFlow<VisitGeoInfo?>(null)

    /** The fix, distance and verdict of the open visit for the confirm step (D-MAP-02); null for a visit restored after a relaunch. */
    val geo: StateFlow<VisitGeoInfo?> = geoState.asStateFlow()
    internal fun set(v: OpenVisit?, geo: VisitGeoInfo? = null) { geoState.value = geo; state.value = v }

    /** Puts a visit that is already committed in the database (found after a relaunch) back as the call in progress. */
    fun restore(v: OpenVisit) { geoState.value = null; state.value = v }
    fun close() { geoState.value = null; state.value = null }
}

/**
 * Open visit and geo check (F-SR-017) plus Refresh GPS (F-SR-019) and the Force Sale hand-off (F-SR-018).
 *
 * Decision recorded in docs/status/android-sr-a.md: a visit record carries exactly one fix and one final verdict
 * (contract `DeviceGeoVerdict.action` is sale_allowed, force_sale or blocked), so the row is committed as soon as the
 * verdict is final: at once when in range, after Force Sale or after a block otherwise. A refresh re-reads one fix and
 * re-evaluates in memory; nothing waits on the network, and a kill during a refresh restarts the check.
 */
class VisitFlow(
    private val fixes: LocationFixSource,
    private val metaProvider: CaptureMetaProvider,
    private val committer: VisitCommitter,
    private val session: VisitSession,
    private val settings: () -> GeoSettings = { GeoSettings.DEFAULT },
    private val newUuid: () -> String = ClientIds::newUuid,
    private val nowIso: () -> String,
    /** The visit's order of the day (1-based), supplied by the sale picker. */
    private val nextSequenceNo: () -> Int,
    /** Called after a `blocked` visit is committed: the shell writes its `visit_close` with outcome `abandoned` (s11.2). */
    private val onBlocked: suspend (OpenVisit) -> Unit = {},
    private val openStore: OpenVisitStore = OpenVisitStore.None,
    private val configCheck: ConfigCheck = ConfigCheck.None,
    /** The SR (Apsis 30): an out-of-range page offers Refresh without a limit and without a counter. Off keeps the configured cap (AMO, TSO). */
    private val unlimitedOutOfRangeRefresh: Boolean = false,
    /**
     * D-SRFIX-01: after a failed commit, the visit this phone already holds for the flow's visit uuid (a commit that landed before its failure was seen). A capture is never lost: it is resumed.
     */
    private val storedCall: StoredCallLookup = StoredCallLookup.None,
    /** D-SRFIX-01: told every commit exception, so the next report names its type (production logs it). */
    private val onCommitError: (Throwable) -> Unit = {},
    /** The config check runs here, never awaited: the network is not in the critical path of a visit (R9). */
    private val background: kotlinx.coroutines.CoroutineScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default),
) {
    private val lock = Mutex()
    private var visitUuid: String = ""

    private val ui = MutableStateFlow<VisitUiState>(VisitUiState.Idle)
    val state: StateFlow<VisitUiState> = ui.asStateFlow()

    private var outlet: VisitOutlet? = null
    private var refreshCount = 0
    private var lastFix: FixReading? = null
    private var fixUuid: String? = null

    /** Selecting an outlet: one fix, one verdict, and a committed visit when the verdict is final. */
    suspend fun open(selected: VisitOutlet): VisitUiState = lock.withLock {
        session.current.value?.let { cur ->
            // A second tap on the same outlet while its visit is open changes nothing; another outlet needs the first closed.
            if (cur.outletId == selected.outletId) return@withLock VisitUiState.Open(cur)
            error("a visit is already open: close it first")
        }
        outlet = selected
        refreshCount = 0
        fixUuid = null
        visitUuid = newUuid() // minted once per open(): a retried commit reuses it and cannot create a second visit
        // R8: the local OPEN row exists at once, so a kill and relaunch resumes the visit; no outbox record yet.
        runCatching { openStore.begin(visitUuid, selected.outletId, selected.routeId, metaProvider.meta(selected.routeId).capturedAt) }
        ui.value = VisitUiState.ReadingFix
        evaluate(fixes.readFix(PURPOSE_VISIT))
    }

    /** After a relaunch: the OPEN row of today, so the screen can continue the check for the same visit uuid. */
    suspend fun pendingOpenRow(businessDate: String): OpenVisitRow? = openStore.findOpen(businessDate)

    /** Resumes a visit found by [pendingOpenRow]: same visit uuid, a fresh fix, a fresh count of refreshes. */
    suspend fun resume(row: OpenVisitRow, outlet: VisitOutlet): VisitUiState = lock.withLock {
        check(session.current.value == null) { "a visit is already open: close it first" }
        this.outlet = outlet; refreshCount = 0; fixUuid = null; visitUuid = row.visitUuid
        ui.value = VisitUiState.ReadingFix
        evaluate(fixes.readFix(PURPOSE_VISIT))
    }

    /** Refresh GPS: re-read one fix and re-evaluate, capped by `cfg.geo.refresh_max` per outlet. */
    suspend fun refresh(): VisitUiState = lock.withLock {
        val cur = ui.value
        check(cur is VisitUiState.NeedsDecision) { "refresh only applies while the geo check is undecided" }
        if (!cur.refreshLeft) return@withLock cur
        refreshCount += 1
        background.launch { runCatching { configCheck.checkOnResume() } } // F-SYS-092: launched, never awaited, never throws into the flow
        ui.value = VisitUiState.ReadingFix
        evaluate(fixes.readFix(PURPOSE_VISIT, refreshCount))
    }

    /**
     * Force Sale: allowed only when the geo check says so. [reasonCode] is a `force_reason` code (internet_problem or
     * location_change), [photoUuid] the outlet photo (required when `cfg.sale.force_requires_photo`).
     */
    suspend fun forceSale(reasonCode: String, photoUuid: String?): VisitUiState = lock.withLock {
        val cur = ui.value
        check(cur is VisitUiState.NeedsDecision && cur.forceSaleAvailable) { "force sale is not available" }
        check(!cur.tooFarForForceSale) { "force sale is beyond the outlet's outer limit" }
        require(reasonCode.matches(REASON)) { "reason code shape" }
        require(!settings().forceRequiresPhoto || photoUuid != null) { "an outlet photo is required for a force sale" }
        require(photoUuid == null || ClientIds.isUuidV4(photoUuid)) { "photo id must be a client uuid" }
        commit(cur.outlet, cur.result, GeoAction.FORCE_SALE, reasonCode, photoUuid)
    }

    private suspend fun evaluate(fix: FixReading): VisitUiState {
        val o = checkNotNull(outlet)
        lastFix = fix
        if (fix.status == "permission_denied" || fix.status == "location_off") {
            return VisitUiState.LocationBlocked(fix.status).also { ui.value = it }
        }
        // D-OWNER-FOLLOW-APSIS-01: cfg.geo.refresh_max (0..5, default 3) no longer gates Force Sale for an out-of-range fix (Geo.kt offers it at once). It still sets how many
        // refreshes an unreadable or inaccurate fix needs first, with a floor of one so those stay refresh-first; an out-of-range fix gets a few optional refreshes beside Force Sale.
        val configuredMax = settings().policyBase.refreshMax
        val policy = settings().policyBase.copy(refreshCount = refreshCount, refreshMax = maxOf(configuredMax, 1)).refusingSpoofedFixes()
        val result = GeoVerdicts.verdict(
            fix = FixInput(fix.isOk, fix.lat ?: Double.NaN, fix.lng ?: Double.NaN, fix.accuracyM, fix.isMock),
            outlet = OutletGeo(o.locationUsable, o.lat ?: Double.NaN, o.lng ?: Double.NaN),
            radiusM = o.radiusM, maxAccuracyM = o.maxAccuracyM, policy = policy,
        )
        // D-GEOCALL-01: the same shared rule the server re-checks; offline, from the limit downloaded with the outlet. A mocked, unreadable or location-less case has no
        // measured distance, so only the existing rules judge it.
        val tooFar = result.action == GeoAction.FORCE_SALE && com.aktcl.aron.rules.ForceSaleLimit.beyond(result, fix.accuracyM, o.forceSaleMaxM)
        return when (result.action) {
            GeoAction.SALE_ALLOWED -> commit(o, result, GeoAction.SALE_ALLOWED, null, null)
            GeoAction.BLOCKED -> commit(o, result, GeoAction.BLOCKED, null, null)
            GeoAction.REFRESH_OFFERED, GeoAction.FORCE_SALE -> {
                val cap = if (result.verdict == GeoVerdict.OUT_OF_RANGE) maxOf(policy.refreshMax, OPTIONAL_REFRESH_MAX) else policy.refreshMax
                val st = VisitUiState.NeedsDecision(
                    outlet = o, result = result, refreshCount = refreshCount,
                    refreshLeft = (unlimitedOutOfRangeRefresh && result.verdict == GeoVerdict.OUT_OF_RANGE) || refreshCount < cap, refreshMax = cap,
                    forceSaleAvailable = result.action == GeoAction.FORCE_SALE && !tooFar,
                    mockWarning = result.warnRep, tooFarForForceSale = tooFar,
                    phoneLat = fix.lat.takeIf { fix.isOk }, phoneLng = fix.lng.takeIf { fix.isOk },
                )
                ui.value = st
                st
            }
        }
    }

    /** After [VisitUiState.CommitFailed]: tries the same commit again with the same visit and fix ids. */
    suspend fun retryCommit(): VisitUiState = lock.withLock {
        check(ui.value is VisitUiState.CommitFailed) { "nothing to retry" }
        val a = checkNotNull(pending)
        commit(a.o, a.result, a.action, a.reason, a.photoUuid)
    }

    private class Pending(val o: VisitOutlet, val result: GeoVerdictResult, val action: GeoAction, val reason: String?, val photoUuid: String?)
    private var pending: Pending? = null

    private suspend fun commit(o: VisitOutlet, result: GeoVerdictResult, action: GeoAction, reason: String?, photoUuid: String?): VisitUiState {
        pending = Pending(o, result, action, reason, photoUuid)
        val fix = checkNotNull(lastFix)
        val purpose = when {
            action == GeoAction.FORCE_SALE -> "force_sale"
            refreshCount > 0 -> PURPOSE_REFRESH
            else -> PURPOSE_VISIT
        }
        val fixEntity = fix.toEntity(fixUuid ?: newUuid().also { fixUuid = it }, visitUuid, purpose, refreshCount)
        val meta = metaProvider.meta(o.routeId)
        val opened = meta.capturedAt
        val visit = VisitEntity(
            clientUuid = visitUuid, meta = meta, visitKind = o.visitKind, outletId = o.outletId,
            openedAt = opened, sequenceNo = nextSequenceNo(), planned = o.planned, fixClientUuid = fixEntity.clientUuid,
            geoVerdict = result.verdict.wire, geoDistanceM = result.distanceM, geoRadiusMUsed = o.radiusM,
            geoMaxAccuracyMUsed = o.maxAccuracyM, geoLocationBasis = o.locationBasis, geoOutletLat = o.lat, geoOutletLng = o.lng,
            geoAction = action.wire, geoForceReasonCode = reason, geoForcePhotoUuid = photoUuid,
        )
        try {
            committer.commit(visit, fixEntity)
        } catch (t: kotlinx.coroutines.CancellationException) {
            throw t
        } catch (t: Throwable) {
            runCatching { onCommitError(t) }
            val why = commitFailureOf(t)
            // D-SRFIX-01: a refusal is worded as such; any other failure first looks for the call this phone already holds
            val held = if (why != CommitFailure.STORAGE) null else runCatching { storedCall.find(visitUuid, o.outletId) }.getOrNull()
            if (held == null) {
                val st = VisitUiState.CommitFailed(o, why, t.javaClass.simpleName)
                ui.value = st
                return st
            }
            return resumeHeld(held, o, result, fix)
        }
        val open = OpenVisit(
            visitUuid = visitUuid, outletId = o.outletId, routeId = o.routeId, geoVerdict = result.verdict.wire,
            geoAction = action.wire, geoValidated = result.verdict == GeoVerdict.IN_RANGE,
            photoValidated = photoUuid != null, forceReasonCode = reason, openedAtIso = opened,
        )
        runCatching { openStore.clear(visitUuid) }
        val st = if (action == GeoAction.BLOCKED) VisitUiState.Blocked(open) else VisitUiState.Open(open)
        if (action != GeoAction.BLOCKED) {
            // the confirm step reads the fix the visit already took; no second sample (D-MAP-02)
            session.set(open, VisitGeoInfo.of(o, result.verdict, result.distanceM, fix.lat.takeIf { fix.isOk }, fix.lng.takeIf { fix.isOk }))
        }
        ui.value = st
        if (action == GeoAction.BLOCKED) onBlocked(open)
        return st
    }

    /** D-SRFIX-01: the call the phone already holds becomes the open visit (same uuid, nothing written twice). */
    private suspend fun resumeHeld(held: OpenVisit, o: VisitOutlet, result: GeoVerdictResult, fix: FixReading): VisitUiState {
        visitUuid = held.visitUuid
        runCatching { openStore.clear(held.visitUuid) }
        val blocked = held.geoAction == GeoAction.BLOCKED.wire
        val st = if (blocked) VisitUiState.Blocked(held) else VisitUiState.Open(held)
        if (!blocked) session.set(held, VisitGeoInfo.of(o, result.verdict, result.distanceM, fix.lat.takeIf { fix.isOk }, fix.lng.takeIf { fix.isOk }))
        ui.value = st
        if (blocked) onBlocked(held)
        return st
    }

    companion object {
        /** The words for [t]: the zone lock, the rep's own submit, or a plain storage failure. */
        fun commitFailureOf(t: Throwable): CommitFailure = if (t is com.aktcl.aron.core.database.repo.AttendanceRefusedException) {
            if (t.why == com.aktcl.aron.core.database.repo.AttendanceRefusal.CHECKED_OUT) CommitFailure.CHECKED_OUT else CommitFailure.NOT_CHECKED_IN
        } else when (com.aktcl.aron.core.database.repo.DayRefusal.of(t)) {
            com.aktcl.aron.core.database.repo.DayRefusal.FINAL_SUBMIT -> CommitFailure.LOCKED
            com.aktcl.aron.core.database.repo.DayRefusal.SALES_SUBMIT -> CommitFailure.DAY_SUBMITTED
            null -> CommitFailure.STORAGE
        }

        const val PURPOSE_VISIT = "visit_open"
        const val PURPOSE_REFRESH = "refresh"

        /** Optional refreshes offered beside Force Sale for an out-of-range fix (each is a GPS read: the battery cap of docs/04). */
        const val OPTIONAL_REFRESH_MAX = 3
        private val REASON = Regex("^[a-z][a-z0-9_]{1,40}$")
    }
}
