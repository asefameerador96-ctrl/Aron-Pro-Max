package com.aktcl.aron.sr

import kotlinx.coroutines.sync.withLock
import androidx.room.withTransaction
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.testTag
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.aktcl.aron.contract.SyncTrigger
import com.aktcl.aron.core.common.AppLanguage
import com.aktcl.aron.core.database.AronDatabase
import com.aktcl.aron.core.database.entity.CaptureMeta
import com.aktcl.aron.core.database.entity.OutletEntity
import com.aktcl.aron.core.database.entity.RouteEntity
import com.aktcl.aron.core.database.repo.CaptureRepository
import com.aktcl.aron.core.database.repo.DayRefusal
import com.aktcl.aron.core.database.repo.FinalSubmitLock
import com.aktcl.aron.core.database.repo.LockAcks
import com.aktcl.aron.core.database.repo.ReferenceRepository
import com.aktcl.aron.core.geo.FixManager
import com.aktcl.aron.core.session.SessionComponents
import com.aktcl.aron.core.sync.BundleOutcome
import com.aktcl.aron.core.sync.BundleDownloaders
import com.aktcl.aron.core.sync.SyncScheduler
import com.aktcl.aron.feature.attendance.AttendanceFlow
import com.aktcl.aron.feature.home.BundleFreshness
import com.aktcl.aron.feature.outlet.CapturedPhoto
import com.aktcl.aron.feature.outlet.CaptureMetaProvider
import com.aktcl.aron.feature.outlet.FixManagerSource
import com.aktcl.aron.feature.outlet.ForceSaleController
import com.aktcl.aron.feature.outlet.GeoPhotoCapture
import com.aktcl.aron.feature.outlet.GeoSettings
import com.aktcl.aron.feature.outlet.OpenVisit
import com.aktcl.aron.feature.outlet.OutletRequests
import com.aktcl.aron.feature.outlet.PhotoPipeline
import com.aktcl.aron.feature.outlet.VisitFlow
import com.aktcl.aron.feature.outlet.VisitOutlet
import com.aktcl.aron.feature.outlet.VisitSession
import com.aktcl.aron.feature.outlet.toEntities
import com.aktcl.aron.feature.stock.StockLoad
import com.aktcl.aron.feature.tasks.RoomTaskStore
import com.aktcl.aron.feature.tasks.TaskBoard
import com.aktcl.aron.rules.BusinessDate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.datetime.LocalDate
import java.time.Instant
import java.time.format.DateTimeFormatter

/** What Home and the picker read; a new value is published whenever the bundle, the date or the route changes. */
data class DayData(
    val businessDate: String,
    val route: RouteEntity?,
    /** Every route of the date's bundle (the SR picks among the planned ones when there are several). */
    val routes: List<RouteEntity>,
    val outlets: List<OutletEntity>,
    val freshness: BundleFreshness,
    val downloading: Boolean,
)

/** Everything one logged-in SR needs for the day, built on the user's own database. No screen waits for the network. */
class SrDay(
    val userId: Long,
    private val context: Context,
    private val db: AronDatabase,
    private val components: SessionComponents,
    private val scheduler: SyncScheduler,
    fixManager: FixManager,
    val printerManager: com.aktcl.aron.core.printing.bt.PrinterManager,
    private val userName: String,
    /** The phone's memo numbering (username, bind ordinal, block size) from the login; null only in previews and tests. */
    val memoNumbering: com.aktcl.aron.core.database.repo.MemoNumbering? = null,
    /** Geo, integrity and DPC wiring (core-sync); null in previews and tests. */
    private val deviceRuntime: com.aktcl.aron.core.sync.device.DeviceRuntime? = null,
    /** F-SYS-092 resume config check; null in previews and tests. */
    private val resumeConfigCheck: com.aktcl.aron.core.sync.ResumeConfigCheck? = null,
    /**
     * The parent of the day's own scopes (the background work, the print runner, the print scope, the visit flow's config
     * check). Null on the phone: each scope is its own root, as before, and lives as long as the day. A test passes its own
     * job, so it can let the day's work finish, cancel it and join it before it closes the database (CI run 41750277921).
     */
    parentJob: kotlinx.coroutines.Job? = null,
    /** The configured earliest check-out in minutes after midnight (`cfg.day.checkout_earliest_time`); null on the phone (read from [deviceRuntime]), a test passes its own. */
    private val checkoutMinutes: (() -> Int)? = null,
) {
    /** Work started from the day that nobody waits for (the resume config check, settings reloads). */
    private val background = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob(parentJob) + kotlinx.coroutines.Dispatchers.Default)

    /** Prints and print confirms run here, so leaving a screen never cuts a receipt short (see [PrintRunner]). */
    val printRunner = PrintRunner(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob(parentJob) + kotlinx.coroutines.Dispatchers.Main))

    /**
     * R9: launches the conditional config check and returns at once; a visit or a sale never waits for it. Also bound as
     * the VisitFlow's [com.aktcl.aron.feature.outlet.ConfigCheck], so even an awaiting caller only pays a launch.
     */
    fun launchConfigCheck() {
        val check = resumeConfigCheck ?: return
        background.launch {
            val r = runCatching { check.checkOnResume(userId) }.getOrNull()
            if (r == com.aktcl.aron.core.sync.ConfigCheckResult.APPLIED) {
                deviceRuntime?.refreshDayConfig(userId, db)
                // reload() writes the day's plain fields; it runs where the screens run it, on the main thread.
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { runCatching { reload() } }
            }
        }
    }

    /** F-SYS-007: on foreground, a bundle delta at most every 30 min; the day reloads only when rows changed. Never awaited. */
    fun launchDeltaRefresh(downloaders: BundleDownloaders) {
        heldDownloaders = downloaders
        background.launch {
            val r = runCatching { downloaders.of(userId).refreshOnForeground() }.getOrNull()
            if (r?.outcome == BundleOutcome.APPLIED) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { runCatching { reload() } }
        }
    }

    /** Reloads what device code reads synchronously (cfg.geo.* for fixes, the trusted-clock calendar) from this user's bundle. */
    fun launchDayConfigRefresh() { deviceRuntime?.let { rt -> background.launch { rt.refreshDayConfig(userId, db) } } }

    internal val database: AronDatabase get() = db
    val userDisplayName: String get() = userName
    private val clock = components.trustedClock
    /** D-OWNER-PREREQ-01 rule 1: the operational writes of this day object are refused without an open check-in (the write layer decides, from Room). */
    val capture = CaptureRepository(db, requireCheckIn = true) { iso(clock.nowMs()) }

    /** D-GEOCALL-03: the cheap connection facts a closing call carries (reads state, never samples; no speed test, no new permission). */
    val callConnectionProbe: com.aktcl.aron.feature.sale.domain.CallConnectionProbe = com.aktcl.aron.feature.sale.domain.AndroidCallConnectionProbe(context, db.captureDao(), db.printDao()) {
        printerManager.state.value.let { it is com.aktcl.aron.core.printing.bt.PrinterState.Connected || it is com.aktcl.aron.core.printing.bt.PrinterState.Printing || it is com.aktcl.aron.core.printing.bt.PrinterState.PaperOut }
    }

    /**
     * The UI mirror of the gate: why operational screens are closed right now, or null. Starts locked (fail closed) and is re-read from Room on
     * start, after every check-in and check-out, on resume and at the Dhaka boundaries; the write layer never trusts it.
     */
    val dayGate = kotlinx.coroutines.flow.MutableStateFlow<com.aktcl.aron.core.database.repo.AttendanceRefusal?>(com.aktcl.aron.core.database.repo.AttendanceRefusal.NOT_CHECKED_IN)
    suspend fun refreshDayGate() {
        // D-LEAD-PREREQ-03 rulings 1 and 2: while a call or a memo edit of an EARLIER, still open check-in is open, the screens of that work stay open
        // (its records carry the visit's date); the write layer judges each record by its own date. When the work ends the day is closed and the gate follows today.
        dayGate.value = runCatching {
            val today = capture.attendanceRefusal(businessDate())
            // D-LEAD-PREREQ-04 ruling 4: the call's own screens work; every other operational screen names the reason (EARLIER_CALL_OPEN), never a generic failure
            if (today == com.aktcl.aron.core.database.repo.AttendanceRefusal.NOT_CHECKED_IN && openWorkNow() != null &&
                capture.openAttendanceDates().any { it < businessDate() }) com.aktcl.aron.core.database.repo.AttendanceRefusal.EARLIER_CALL_OPEN else today
        }.getOrDefault(dayGate.value)
    }
    val reference = ReferenceRepository(db)
    val visitSession = VisitSession()
    /** Sale, memo, summary and Sales Submit of android-sr-b on this user's database (one per day object). */
    val sale: SrSaleKit by lazy { SrSaleKit(this, context, scheduler, ::online) }

    private val isoMillis = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(java.time.ZoneOffset.UTC)
    fun iso(ms: Long): String = isoMillis.format(Instant.ofEpochMilli(ms))
    fun currentMs(): Long = clock.nowMs()
    fun requestSync() = scheduler.requestSync(userId, SyncTrigger.WRITE_DEBOUNCE)
    /** D-NIGHT-DAYCLOSE-01, contract 1.9 row 4: the Sales Submit digest (`GET /v1/sync/totals`), read when the screen asks. */
    val submitDigests = com.aktcl.aron.core.sync.SubmitDigestSource(
        userId, com.aktcl.aron.core.sync.SessionReadAuth(components.session), com.aktcl.aron.core.sync.SyncTotalsDigestApi(components.apiClient),
        nowMs = { components.clock.elapsedRealtimeMs() },
    )
    /** D-SR-DAYFLOW-17: Sale History of a date older than the phone's window, read online on demand (`GET /v1/memos`). */
    val memoHistory = com.aktcl.aron.core.sync.MemoHistorySource(
        userId, com.aktcl.aron.core.sync.SessionReadAuth(components.session), com.aktcl.aron.core.sync.ListMemosApi(components.apiClient),
    )
    /** The sync sheet's "sync now" (screens-sr s19): a manual trigger, scheduled, never awaited. */
    /**
     * The Sync button: the pending records go now, and (field finding 2026-12-06: an outlet approved during the day reached the phone
     * only after a restart) the route's changed rows are fetched now too, not at the next 30-minute foreground refresh. Never awaited.
     */
    fun requestSyncNow() {
        scheduler.requestSync(userId, SyncTrigger.MANUAL)
        val d = heldDownloaders ?: return
        background.launch {
            val r = runCatching { d.of(userId).refreshDelta() }.getOrNull()
            if (r?.outcome == BundleOutcome.APPLIED) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { runCatching { reload() } }
        }
    }

    /** The app's bundle downloaders, kept from the first foreground refresh or day-start download for [requestSyncNow]. */
    @Volatile private var heldDownloaders: BundleDownloaders? = null

    /**
     * Field finding 2026-12-06: a saved memo is asked to go to the server at once (the pending job, no debounce, nothing replaced or
     * waited for), not with whichever later write happens to ask: before, a sale that then waited on the printer reached the
     * server only when the visit closed, minutes later.
     */
    fun requestSyncSoon() = scheduler.requestSync(userId, SyncTrigger.FOREGROUND)
    fun businessDate(): String = BusinessDate.of(clock.nowMs()).toString()
    /**
     * The business date of an open call's VISIT (the date every record of the call carries, D-LEAD-PREREQ-03 ruling 2, also after Dhaka midnight):
     * the date of the trusted time the visit opened at. Falls back to the clock's date when the stored time cannot be read.
     */
    fun visitDate(v: com.aktcl.aron.feature.outlet.OpenVisit): String =
        runCatching { BusinessDate.of(java.time.Instant.parse(v.openedAtIso).toEpochMilli()).toString() }.getOrElse { businessDate() }

    /** D-LEAD-PREREQ-04 ruling 5: the meta of a record of the call [visitUuid] (content view, survey): the VISIT's date when that is the open call, else the clock's. */
    fun callMetaOf(visitUuid: String?): CaptureMeta = metaProvider.meta(0L).let { m ->
        visitSession.current.value?.takeIf { it.visitUuid == visitUuid }?.let { v -> visitDate(v).takeIf { it < m.businessDate }?.let { m.copy(businessDate = it) } } ?: m
    }

    /** The capture meta of [v]'s route dated with the VISIT's date (never the clock's), for the route-day checks and the records of the call. */
    fun callMeta(v: com.aktcl.aron.feature.outlet.OpenVisit) = metaProvider.meta(v.routeId).copy(businessDate = visitDate(v))

    /** Milliseconds until the next check-out time (`cfg.day.checkout_earliest_time`, 17:00 by default) or the next midnight on Dhaka trusted time (at least one second). */
    fun millisToNextBoundary(): Long {
        val dayMs = 24L * 3_600_000L
        val now = (clock.nowMs() + BusinessDate.DHAKA_OFFSET_MS).mod(dayMs)
        // the check-out time is `cfg.day.checkout_earliest_time` from the bundle (17:00 until it is read), not a constant (D-AGATE-06)
        val seventeen = configuredCheckoutMinutes() * 60_000L
        // D-AGATE-15: also 04:00, the limit of an earlier day's open call (a call kept on screen past it must not keep selling dated yesterday)
        val limit = com.aktcl.aron.feature.attendance.DayRollover.ABANDON_AT_HOUR * 3_600_000L
        val next = listOf(limit, seventeen, dayMs).filter { it > now }.min()
        return (next - now + 1_000L).coerceAtLeast(1_000L)
    }
    fun dhakaMinutesNow(): Int = ((clock.nowMs() + BusinessDate.DHAKA_OFFSET_MS) / 60_000L).mod(24 * 60L).toInt()

    @Volatile var routeId: Long? = null
    @Volatile var actingForUserId: Long? = null
    @Volatile private var freshness: BundleFreshness = BundleFreshness.Missing
    @Volatile private var bundleVersion: String? = null
    @Volatile private var configVersion: Long = 0

    private val data = MutableStateFlow(DayData(businessDate(), null, emptyList(), emptyList(), BundleFreshness.Missing, false))
    val dayData: StateFlow<DayData> = data.asStateFlow()

    /** Re-reads the bundle stamp, the route, the outlets and the freshness from Room; cheap and safe to call every minute. */
    suspend fun reload() {
        loadPrintConfig()
        val date = businessDate()
        bundleVersion = reference.bundleVersion()
        val bundleDate = reference.businessDate()
        configVersion = db.referenceDao().meta(ReferenceRepository.KEY_CONFIG_VERSION)?.toLongOrNull() ?: 0L
        freshness = BundleFreshness.of(bundleDate?.let(LocalDate::parse), LocalDate.parse(date))
        val routes = reference.routesOfDay(date).ifEmpty { bundleDate?.let { reference.routesOfDay(it) }.orEmpty() }
        val planned = routes.filter { it.route.plannedToday }
        val chosen = chosenRouteId()?.let { id -> planned.firstOrNull { it.route.routeId == id } }
        val route = chosen ?: planned.singleOrNull() ?: planned.minByOrNull { it.route.sequenceNo ?: Int.MAX_VALUE } ?: routes.firstOrNull()
        routeId = route?.route?.routeId
        val outlets = if (planned.size > 1 && route != null) route.outlets else routes.flatMap { it.outlets }
        data.value = DayData(date, route?.route, routes.map { it.route }, outlets, freshness, data.value.downloading)
        _loaded.value = true
        // tso-manual A3 (D-TSO-MAN-35): the Task screen shows the task type's label from this user's bundle, not its code
        com.aktcl.aron.feature.tasks.TaskTypeLabels.hold(com.aktcl.aron.feature.tasks.TaskTypeLabels.parse(runCatching { reference.section("code_lists") }.getOrNull()))
        refreshLock()
    }

    // ---- tso-manual A3: the day lock after the zone's Final Submit (D-TSO-MAN-31)
    private val _dayLock = MutableStateFlow<DayLock?>(null)

    /** The route-day's Final Submit lock and the day's records that met it on the server; null when neither applies. */
    val dayLock: StateFlow<DayLock?> = _dayLock.asStateFlow()

    /**
     * Re-reads the lock from the held day state (bundle or delta, the push `day_final_submitted` pulls the delta; or the last
     * sync answer) for today's route, and the acks of records that met it. Local reads only; called by [reload] and by
     * [SrDayLockBanner] on each applied push pull. This drives the banner and the check-out gate; a new call on the closed
     * route-day is refused by the visit flow's committer and a call in progress ends on the phone ([SrCallLock], D-A3-22).
     */
    suspend fun refreshLock() {
        val date = businessDate()
        // owner decision 2026-11-04: the lock (and its banner) only while the late-sale policy locks (FinalSubmitLock.locks)
        val locked = routeId?.let { FinalSubmitLock.locks(db, date, it, iso(clock.nowMs())) } ?: false
        // not runCatching: a cancelled refreshLock must not write the default over the shared lock (D-AMO-CALLS-37)
        val acks = com.aktcl.aron.core.common.orDefaultKeepingCancellation(LockAcks(0, 0)) { FinalSubmitLock.metLock(db, date) }
        _dayLock.value = if (locked || acks.any) DayLock(locked, acks) else null
    }

    /**
     * True when the phone locks today's route-day: closed by its zone's Final Submit while the late-sale policy locks
     * (quarantine or reject; owner decision 2026-11-04, [FinalSubmitLock.locks]); read from the database, not the cached flow.
     */
    suspend fun finalLocked(): Boolean = routeId?.let { FinalSubmitLock.locks(db, businessDate(), it, iso(clock.nowMs())) } ?: false

    private val routePrefs = context.getSharedPreferences("aron-route-$userId", Context.MODE_PRIVATE)
    /** The route the SR picked for today's date (F-SR-065), or null. */
    fun chosenRouteId(): Long? = routePrefs.getLong("route-" + businessDate(), -1L).takeIf { it > 0 }
    suspend fun chooseRoute(id: Long) { routePrefs.edit().putLong("route-" + businessDate(), id).apply(); reload() }

    // Outlet request in progress (kept here so a language switch does not lose the chosen kind and outlet).
    @Volatile var requestKind: com.aktcl.aron.feature.outlet.OutletRequestKind = com.aktcl.aron.feature.outlet.OutletRequestKind.NEW
    @Volatile var requestOutlet: OutletEntity? = null


    /**
     * Placeholder end of a call until the sale screens exist: no memo, so the visit closes `abandoned` (docs/24 s4.2).
     * tso-manual A3 (D-A3-22): on a route-day closed by its zone's Final Submit the call ends on the phone, never a crash;
     * X4a follow-up (R-W-23): so does a call whose route-day the SR's own Sales Submit closed. Returns why the call ended on
     * the phone without a close, or null (a close was queued, or no call was open).
     */
    /** D-AGATE-18: ONE lock for every close of a call on the SR (the rep's finish, Close and back press, and the phone's end): two closes of one call cannot both be written. */
    internal val closeLock = kotlinx.coroutines.sync.Mutex()

    /** The `abandoned` close of the open call, with [closeLock] held by the caller ([SrSaleKit.closeCall] decides from what the call holds that nothing is saved). */
    internal suspend fun abandonLocked(marks: List<com.aktcl.aron.core.database.entity.PhoneMarkEntity> = emptyList()): DayRefusal? {
        val v = visitSession.current.value ?: return null
        var why: DayRefusal? = null
        if (SrCallLock.abandon(capture, visitSession, callMeta(v), iso(clock.nowMs()), marks) { why = it }) runCatching { requestSync() }
        return why
    }

    /**
     * tso-manual X4a follow-up (R-W-23): why the open call can no longer take its records, or null: its route-day is closed
     * by its zone's Final Submit, or a Sales Submit of it stands (the SR's own). Pure reads; the call screens show the
     * matching text before anything is read or written.
     */
    suspend fun openCallRefusal(): DayRefusal? {
        val v = visitSession.current.value ?: return null
        return SrCallLock.refusal(capture, callMeta(v))
    }

    /**
     * tso-manual A3 (D-TSO-MAN-31): for the sale screens' own close (SrSaleKit): when the open call's close would be refused
     * (its route-day closed by its zone's Final Submit, or, X4a follow-up R-W-23, by the SR's own Sales Submit), the call
     * ends on the phone now, no close is to be written, and the answer says why. Null leaves everything as it was.
     */
    suspend fun endCallIfClosed(): DayRefusal? {
        val v = visitSession.current.value ?: return null
        return SrCallLock.endedBy(capture, visitSession, callMeta(v))
    }

    /**
     * One Save of the Stock screen (F-SR-013/014) on today's route: tso-manual X4a (R-W-22), a Save the zone's Final Submit
     * refuses stores and queues nothing and says why (the screen shows the lock text; no slip is offered for it).
     */
    suspend fun saveStock(load: StockLoad): com.aktcl.aron.feature.stock.StockSaveResult =
        // UAT 2026-12-06 (K2): after the SR's own Sales Submit a stock edit is refused with the submitted words, also when the Stock screen was already open
        if (runCatching { daySubmitted() }.getOrDefault(false)) com.aktcl.aron.feature.stock.StockSaveResult(message = null, refused = DayRefusal.SALES_SUBMIT)
        else com.aktcl.aron.feature.stock.StockSaving.save(load, ::currentMs, metaProvider.meta(0L), storedAlready = { ids -> ids.filter { db.captureDao().stockMovement(it) != null }.toSet() }) { capture.recordStock(it) }

    private val bundleRunning = java.util.concurrent.atomic.AtomicBoolean(false)
    private val _loaded = MutableStateFlow(false)

    /** True once the local day has been read once; survives a recreated screen (no first-bundle flash). */
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    private val _bundleOutcome = MutableStateFlow<BundleOutcome?>(null)

    /** How the last day-start download ended (null while one runs or none ran); the first-bundle screen reads it. */
    val bundleOutcome: StateFlow<BundleOutcome?> = _bundleOutcome.asStateFlow()

    private val _bundleProgress = MutableStateFlow<Pair<Int, Int>?>(null)

    /** Steps done and the step count of the bundle download in flight (SR manual 08 "Processing(n/N)"); null when none runs or the size is not known yet. */
    val bundleProgress: StateFlow<Pair<Int, Int>?> = _bundleProgress.asStateFlow()

    /** Day start: the first bundle download (resumable, F-SYS-006) in the background; the day never waits for it. */
    suspend fun downloadBundle(downloaders: BundleDownloaders) {
        // One run at a time, in the day's own scope: a rotation or language switch recreates the screen but never cancels
        // the download or sends a second request; a caller that leaves only stops waiting.
        heldDownloaders = downloaders
        if (!bundleRunning.compareAndSet(false, true)) return
        data.value = data.value.copy(downloading = true)
        _bundleOutcome.value = null
        background.launch {
            try {
                val outcome = try {
                    downloaders.of(userId).download(businessDate()) { stepsDone, stepCount -> _bundleProgress.value = stepsDone to stepCount }.outcome
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    BundleOutcome.FAILED
                }
                _bundleOutcome.value = outcome
                if (outcome == BundleOutcome.APPLIED || outcome == BundleOutcome.UNCHANGED || outcome == BundleOutcome.PREFETCH_PROMOTED) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { reload() }
                    deviceRuntime?.refreshDayConfig(userId, db)
                }
            } finally {
                _bundleProgress.value = null
                data.value = data.value.copy(downloading = false)
                bundleRunning.set(false)
            }
        }.join()
    }

    /** After a relaunch or a language switch: a committed visit with no close is the call in progress (R8). */
    /** Re-arms uploads of photos a killed process left (WorkManager keeps the jobs, this fills gaps). */
    suspend fun resumeMedia() { runCatching { media?.resume() } }

    suspend fun restoreOpenVisit() {
        if (visitSession.current.value != null) return
        // tso-manual A3: a call on a route-day closed by Final Submit is not restored (it cannot go on; D-A3-22)
        // D-LEAD-PREREQ-04 ruling 1: from the day of the OPEN CHECK-IN too, so a call opened on D is found after a kill and a relaunch on D+1
        val last = FinalSubmitLock.callToRestoreAcross(db, businessDate(), iso(clock.nowMs())) { it.geoAction != "blocked" } ?: return
        // tso-manual X4a follow-up (R-W-23): nor a call whose route-day the SR's own Sales Submit closed (its sale and close
        // would be refused); a server void of the submit brings it back
        if (SrCallLock.refusal(capture, last.meta) != null) return
        visitSession.restore(
            OpenVisit(
                visitUuid = last.clientUuid, outletId = last.outletId, routeId = last.meta.routeId ?: 0L, geoVerdict = last.geoVerdict,
                geoAction = last.geoAction, geoValidated = last.geoVerdict == "in_range", photoValidated = last.geoForcePhotoUuid != null,
                forceReasonCode = last.geoForceReasonCode, openedAtIso = last.openedAt,
            ),
        )
    }

    /** The `tutorials` section of the user's bundle as stored (F-SR-048): the list is read from the phone, never fetched here. */
    suspend fun tutorialsJson(): String? = withContext(Dispatchers.IO) { db.referenceDao().section("tutorials") }

    fun isOnline(): Boolean = online()

    /** The SR's own Sales Submit for today stands (vendor: after Bikroy Joma no more sales can be made for the day); read from the phone's own records. */
    suspend fun daySubmitted(): Boolean = com.aktcl.aron.feature.dayclose.RoomDaySource(db).alreadySubmitted(businessDate())

    /** SRM-B-55: today has sales or visits on this phone and no Sales Submit yet (offline read). */
    suspend fun salesSubmitPending(): Boolean {
        val source = com.aktcl.aron.feature.dayclose.RoomDaySource(db)
        val date = businessDate()
        if (source.alreadySubmitted(date) || finalLocked()) return false
        val c = source.deviceCounts(date)
        return (c["memo"] ?: 0) + (c["visit"] ?: 0) > 0
    }

    private fun online(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    val metaProvider = CaptureMetaProvider { rid ->
        val now = clock.nowMs()
        CaptureMeta(
            businessDate = BusinessDate.of(now).toString(), capturedAt = iso(now), capturedElapsedMs = clock.elapsedRealtimeMs(),
            bootCount = clock.bootCountNow(), clockOffsetMs = clock.clockOffsetMs(), capturedOffline = !online(),
            routeId = rid.takeIf { it != 0L } ?: routeId, actingForUserId = actingForUserId, bundleVersion = bundleVersion,
            bundleStale = freshness.markRecordsStale, configVersion = configVersion,
        )
    }

    /** The SR programme records (Astha, Loyalty): reads of what the phone holds and the one write path (lane android-sr-programmes). */
    val programmes by lazy { ProgrammeStore(db, capture, metaProvider, claimPhoto = { photoUuid, recordUuid, fix -> claimGiftPhoto(photoUuid, recordUuid, fix) }, releasePhoto = { photoUuid, recordUuid -> media?.release(photoUuid, com.aktcl.aron.core.media.MediaRef("gift_photo", "gift_photo", recordUuid)) }) { requestSync() } }

    /** The Astha months read online and kept on the phone: app-private files per user and route, no database (the screen works offline from them and after a kill and relaunch). */
    val asthaMonths by lazy { com.aktcl.aron.feature.programmes.AsthaMonthCache(java.io.File(context.filesDir, "astha-months-$userId")) }

    /** Reads a quarter of Astha rows online for the given routes and keeps its months; null when all came, else why not (offline is "connect once", never an error). */
    suspend fun readAsthaQuarter(quarter: String, routeIds: Collection<Long>, months: List<String>): com.aktcl.aron.feature.programmes.QuarterFetch? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { // parsing and file writes stay off the main thread
        // what this phone holds of each month is recorded under the sync lock at the moment the read is requested, exactly like the bundle's acknowledged set (no upload batch in flight then)
        val sides = HashMap<Pair<Long, String>, com.aktcl.aron.feature.programmes.ReadSide>()
        com.aktcl.aron.core.sync.SyncEngine.underUserLock(userId) { routeIds.distinct().forEachIndexed { i, r -> programmes.readSideOf(months, r, countRoutelessMemos = i == 0).forEach { (m, side) -> sides[r to m] = side } } }
        com.aktcl.aron.feature.programmes.AsthaQuarterFetcher(asthaMonths) { q, route, cursor ->
            when (val r = components.syncApi.listAsthaTargets(q, route, cursor)) {
                is com.aktcl.aron.core.network.ApiResult.Success -> com.aktcl.aron.feature.programmes.PageOutcome.Page(r.value)
                is com.aktcl.aron.core.network.ApiResult.Transport -> if (r.failure == com.aktcl.aron.core.network.TransportFailure.MALFORMED) com.aktcl.aron.feature.programmes.PageOutcome.Failed else com.aktcl.aron.feature.programmes.PageOutcome.Offline
                else -> com.aktcl.aron.feature.programmes.PageOutcome.Failed
            }
        }.fetch(quarter, routeIds, months) { route, month -> sides[route to month] ?: com.aktcl.aron.feature.programmes.ReadSide(null, 0) }
    }

    /** Fix reuse (D-74) is limited to the visit cycle of the day; attendance and requests always take their own fix. */
    val fixSource = FixManagerSource(fixManager) { purpose -> if (purpose == "visit_open") "outlets-" + businessDate() else null }

    private val addressResolver = com.aktcl.aron.core.map.AddressResolver(
        online = ::online,
        backend = com.aktcl.aron.core.map.AndroidGeocodeBackend(context),
        language = { com.aktcl.aron.core.ui.AppLocale.current(context) },
        last = com.aktcl.aron.core.map.PrefsLastAddressStore(context, userId),
    )

    /** "HH:mm" of the configured earliest check-out (`cfg.day.checkout_earliest_time`), for the amber "after 5" box (D-SR-MAN-S3-01). */
    fun checkoutAtLabel(): String = checkoutLabel(configuredCheckoutMinutes())

    private fun configuredCheckoutMinutes(): Int = checkoutMinutes?.invoke() ?: deviceRuntime?.dayConfig?.checkoutEarliestMinutes ?: com.aktcl.aron.core.sync.device.DayConfig.DEFAULT_CHECKOUT_MINUTES

    val attendance = AttendanceFlow(
        fixes = fixSource, metaProvider = metaProvider,
        committer = { e, f -> commitAttendance(e, f) },
        routeIdOf = { routeId }, nowIso = { iso(clock.nowMs()) }, dhakaMinutesNow = ::dhakaMinutesNow,
        // cfg.day.checkout_earliest_time from the user's bundle (DayConfig), 17:00 until it is read.
        checkoutEarliestMinutes = { configuredCheckoutMinutes() },
        // F-SYS-074: the address resolves online only (platform geocoder, after the commit, display only); offline the
        // coordinates stay, with the last resolved address when the fix is near it.
        addressResolver = { lat, lng -> addressResolver.displayText(context, lat, lng) },
        // D-AGATE-06 (owner rule 3): the check-out submits the day by itself, so "Sales Submit first" (D-NIGHT-CHECKOUT-01) is gone; what is
        // still open (a call, a memo edit) refuses the check-out instead.
        openWork = { openWorkNow() }, settleFirst = true, // D-AGATE-18: not usable until the first resumeDay result is in
        // tso-manual A3: the zone's Final Submit closed the route-day for the rep, so it opens the check-out as a Sales Submit
        // would (D-TSO-MAN-31: the server accepts attendance and a late Sales Submit after the lock, state only)
    )

    /**
     * D-OWNER-PREREQ-01 rule 3: a check-out writes the day's Sales Submit(s) and itself in ONE transaction ([CaptureRepository.recordCheckOut]),
     * offline; a check-in is the plain attendance write. The DPC, breadcrumb and sync hooks run after the commit, each in runCatching: the
     * record is safe in Room and a failing hook must never undo it or leave the screen half-updated.
     */
    internal suspend fun commitAttendance(
        e: com.aktcl.aron.core.database.entity.AttendanceEventEntity, f: com.aktcl.aron.core.database.entity.GeoFixEntity,
        phoneMarks: List<com.aktcl.aron.core.database.entity.PhoneMarkEntity> = emptyList(),
    ) {
        if (e.kind == "check_out") {
            sale.prepare()
            // D-AGATE-22 (item 6): the rep's check-out looks at the open work AGAIN inside its transaction (a call committed while its fix was read refuses it, nothing written)
            val guard: (suspend () -> Unit)? = if (phoneMarks.isEmpty()) ({ openWorkStored()?.let { throw com.aktcl.aron.feature.attendance.OpenWorkAtCheckOutException(it) } }) else null
            capture.recordCheckOut(e, f, phoneMarks, guard) { date -> sale.autoDaySubmits().build(date) }
        } else capture.recordAttendance(e, f)
        refreshDayGate()
        // N-035 breadcrumbs (D-MDM-BREADCRUMB-01): starts or ends the day's window; a no-op while breadcrumbs are off.
        runCatching { deviceRuntime?.onAttendanceCommitted(e.kind, userId) }
        // Play Integrity evidence at check-in (docs/24 s8.7): collected by the next sync run, never awaited here.
        if (e.kind == "check_in") runCatching { deviceRuntime?.wantEvidenceAtCheckIn() }
        runCatching { scheduler.requestSync(userId, if (e.kind == "check_in") SyncTrigger.WRITE_DEBOUNCE else SyncTrigger.CHECKOUT) }
    }

    /**
     * D-AGATE-22 (item 6): [openWorkNow] plus the STORED view of an open call (the lookup [restoreOpenVisit] uses): a call whose visit is committed in Room but not yet in the session
     * (it opened while the check-out was reading its fix) still counts. Read inside the check-out's transaction.
     */
    internal suspend fun openWorkStored(): com.aktcl.aron.feature.attendance.OpenWork? = openWorkNow() ?: run {
        val last = FinalSubmitLock.callToRestoreAcross(db, businessDate(), iso(clock.nowMs())) { it.geoAction != "blocked" }
        if (last != null && SrCallLock.refusal(capture, last.meta) == null) com.aktcl.aron.feature.attendance.OpenWork.OPEN_CALL else null
    }

    /** What is still open at check-out: a call in progress, or a memo edit being made. Read at the press. */
    suspend fun openWorkNow(): com.aktcl.aron.feature.attendance.OpenWork? = when {
        visitSession.current.value != null -> com.aktcl.aron.feature.attendance.OpenWork.OPEN_CALL
        sale.flow.state.value.draft?.edit != null && sale.flow.state.value.committed == null -> com.aktcl.aron.feature.attendance.OpenWork.OPEN_EDIT
        else -> null
    }

    /**
     * D-AGATE-06: a day the rep checked in and never checked out (the phone was left, the app killed, midnight passed) is closed by the
     * phone at the next start, BEFORE a new check-in: its Sales Submit(s) and a check-out in one transaction, for the date of that
     * check-in. The check-out is the phone's own, flagged by its fix (`provider_unavailable`: no location was asked) and by a capture
     * time on a later date than its business date; the local "closed by the phone" marker is stored in the SAME transaction (D-AGATE-18).
     * Idempotent: a closed day has its check-out and is never found again. Returns the dates closed. [reading] is the location attempt when the caller already made it
     * (outside the resume lock); null makes it here.
     */
    suspend fun closeForgottenDays(reading: com.aktcl.aron.feature.outlet.FixReading? = null): List<String> {
        val stale = forgottenDays()
        if (stale.isEmpty()) return emptyList()
        val r = reading ?: readCloseFix()
        val closed = ArrayList<String>()
        for (d in stale) {
            if (attendance.state.value.busy) break // the rep pressed check-out meanwhile: his press goes first (D-AGATE-25)
            val eventUuid = com.aktcl.aron.core.common.ClientIds.newUuid()
            val fix = r.toEntity(com.aktcl.aron.core.common.ClientIds.newUuid(), eventUuid, "attendance_out", 0)
            val coords = if (r.isOk) String.format(java.util.Locale.ROOT, "%.6f, %.6f", r.lat, r.lng) else null
            val event = com.aktcl.aron.core.database.entity.AttendanceEventEntity(
                eventUuid, metaProvider.meta(0L).copy(routeId = null, businessDate = d), "check_out", fix.clientUuid, coords,
            )
            val mark = com.aktcl.aron.core.database.entity.PhoneMarkEntity(kind = com.aktcl.aron.core.database.entity.PhoneMarkEntity.DAY_CLOSED, businessDate = d, createdAt = iso(clock.nowMs()))
            val res = com.aktcl.aron.feature.attendance.catching { commitAttendance(event, fix, listOf(mark)) }
            // D-AGATE-22 (item 5): the local counter of failed closes per forgotten date; reset on success
            if (res.isSuccess) { closed += d; com.aktcl.aron.feature.attendance.catching { closeFailures.succeeded(com.aktcl.aron.feature.attendance.CloseFailures.KIND_DAY, d) } }
            else res.exceptionOrNull()?.let { t -> com.aktcl.aron.feature.attendance.catching { closeFailures.failed(com.aktcl.aron.feature.attendance.CloseFailures.KIND_DAY, d, t, clock.nowMs()) } }
        }
        if (closed.isNotEmpty()) {
            attendance.restore(attendanceForScreen()); refreshDayGate()
            restoreRolloverNotice() // the rep is told the day was closed for him, from the stored marker
        }
        return closed
    }

    /** The earlier dates whose check-in has no check-out and that the phone may close now: none while a call or a memo edit is open (D-LEAD-PREREQ-03 ruling 1). */
    suspend fun forgottenDays(): List<String> {
        if (openWorkNow() != null) return emptyList()
        // D-AGATE-25: while the rep's own check-out is in flight (its fix is being read) the phone does not start a close of the same day: it could land first and turn the rep's press into a failure
        if (attendance.state.value.busy) return emptyList()
        val today = businessDate()
        return com.aktcl.aron.feature.attendance.catching { capture.openAttendanceDates() }.getOrDefault(emptyList()).filter { it < today }
    }

    /** D-LEAD-PREREQ-04 ruling 2: ONE on-demand location attempt with the normal limit; the reading is stored when obtained, otherwise the fix says why not. A cancellation is not swallowed. */
    suspend fun readCloseFix(): com.aktcl.aron.feature.outlet.FixReading =
        com.aktcl.aron.feature.attendance.catching { fixSource.readFix("attendance_out") }.getOrElse { com.aktcl.aron.feature.outlet.FixReading("provider_unavailable", null, null, null, false) }

    /** What the phone did for the rep after Dhaka midnight (day closed, an earlier call ended, an unsaved draft dropped), told once until dismissed. Built from the local markers (D-AGATE-18). */
    val rolloverNotice = kotlinx.coroutines.flow.MutableStateFlow(com.aktcl.aron.feature.attendance.RolloverNotice())
    /** The newest marker the notice on screen covers: dismissing deletes up to it, so a marker written meanwhile is shown next time. */
    @Volatile private var shownMarkId = 0L
    /** Markers up to this id were dismissed by the rep (set at once; the delete in Room follows), so a restore never shows them again. */
    @Volatile private var dismissedUpTo = 0L
    /** The rep has seen the notice: its markers are deleted from the phone. */
    fun dismissRolloverNotice() {
        rolloverNotice.value = com.aktcl.aron.feature.attendance.RolloverNotice()
        val upTo = shownMarkId
        dismissedUpTo = upTo
        background.launch { runCatching { capture.clearPhoneMarks(upTo) } }
    }

    /**
     * D-AGATE-18: the notice is read from the stored "ended by the phone" markers (written in the transaction of the close they describe), so it survives a process kill, is never
     * claimed for a call or day the rep closed himself, and a dropped draft or edit is told only when something was really dropped. Shown once: dismissing deletes the markers.
     */
    suspend fun restoreRolloverNotice() {
        com.aktcl.aron.feature.attendance.catching {
            val marks = capture.phoneMarks().filter { it.id > dismissedUpTo }
            shownMarkId = marks.maxOfOrNull { it.id } ?: shownMarkId
            if (marks.isNotEmpty()) rolloverNotice.value = com.aktcl.aron.feature.attendance.rolloverNoticeOf(marks)
        }
    }

    /**
     * D-LEAD-PREREQ-04 ruling 3 (step 3 S3): an open call of an EARLIER day has a limit. At the first start or resume at or after 04:00 Dhaka of the next day the phone
     * ends it (the close is dated with the VISIT's date, classified by what the call holds, and carries the local "ended by the phone" marker in the same transaction),
     * an unsaved sale draft is dropped (the notice says so only if one was), a saved sale is never touched, and then the day can close. Returns true when a call was ended.
     */
    suspend fun abandonStaleCall(): Boolean {
        val v = visitSession.current.value ?: return false
        val vd = visitDate(v)
        if (vd >= businessDate() || !com.aktcl.aron.feature.attendance.DayRollover.abandonLimitReached(vd, clock.nowMs())) return false
        // a failing write is caught and the call and its draft stay until a close is stored; a cancellation is not swallowed
        val closeRes = com.aktcl.aron.feature.attendance.catching { sale.closeCall(phoneEnd = true) }
        val refusal = closeRes.getOrNull()
        if (visitSession.current.value != null) {
            // D-AGATE-22 (item 5): a close that threw counts as one failed attempt for this call's date (a refusal is not a failure)
            closeRes.exceptionOrNull()?.let { t -> com.aktcl.aron.feature.attendance.catching { closeFailures.failed(com.aktcl.aron.feature.attendance.CloseFailures.KIND_CALL, vd, t, clock.nowMs()) } }
            return false
        }
        com.aktcl.aron.feature.attendance.catching { closeFailures.succeeded(com.aktcl.aron.feature.attendance.CloseFailures.KIND_CALL, vd) } // the close could not be written: the next start or resume tries again, nothing is lost
        // the draft goes only after the close is stored (a close that throws never drops it)
        // D-AGATE-19 (step-5 low 3): the route-day refused the close (Final Submit / Sales Submit): the call ended on the phone with no close, so no marker came with one; the rep is still told
        if (refusal != null) com.aktcl.aron.feature.attendance.catching { capture.addPhoneMark(com.aktcl.aron.core.database.entity.PhoneMarkEntity(kind = com.aktcl.aron.core.database.entity.PhoneMarkEntity.CALL_ENDED, businessDate = vd, outletId = v.outletId, createdAt = iso(clock.nowMs()))) }
        // D-AGATE-19: the notice is stored BEFORE the draft goes (inside the draft's own lock, and only when something is really there to drop)
        val dropped = com.aktcl.aron.feature.attendance.catching { sale.flow.dropUnsavedDraft(v.visitUuid) { capture.addPhoneMark(com.aktcl.aron.core.database.entity.PhoneMarkEntity(kind = com.aktcl.aron.core.database.entity.PhoneMarkEntity.DRAFT_DROPPED, businessDate = vd, createdAt = iso(clock.nowMs()))) } }.getOrDefault(false)
        return true
    }

    /**
     * D-AGATE-15 (T1, lead ruling): an UNSAVED memo edit never holds a day open. At the first timer, start or resume after Dhaka midnight an open edit of an earlier date is dropped
     * with a plain notice (the saved memo is untouched: only the draft file and the screen state go), so the day can close. Only an open CALL holds a day (until 04:00).
     * D-AGATE-18: the notice is stored only when `dropUnsavedDraft` really dropped something (a Save that won the flow lock keeps the edit and tells nothing).
     */
    suspend fun dropStaleEdit(): Boolean {
        val s = sale.flow.state.value
        val d = s.draft ?: return false
        if (d.edit == null || s.committed != null || d.businessDate >= businessDate()) return false
        // D-AGATE-19: the notice is stored BEFORE the draft goes (inside the draft's own lock, and only when something is really there to drop)
        val dropped = com.aktcl.aron.feature.attendance.catching { sale.flow.dropUnsavedDraft(d.visitUuid) { capture.addPhoneMark(com.aktcl.aron.core.database.entity.PhoneMarkEntity(kind = com.aktcl.aron.core.database.entity.PhoneMarkEntity.EDIT_DROPPED, businessDate = d.businessDate, createdAt = iso(clock.nowMs()))) } }.getOrDefault(false)
        return dropped
    }

    /** D-AGATE-22 (item 5): the local counters of failed closes (in `sync_meta`), and the lock-out they raise after [com.aktcl.aron.feature.attendance.CloseFailures.LIMIT] failures. */
    internal val closeFailures = com.aktcl.aron.feature.attendance.CloseFailures(db.referenceDao())
    val closeLockout = kotlinx.coroutines.flow.MutableStateFlow<com.aktcl.aron.feature.attendance.DayCloseFailure?>(null)

    /** Re-reads the lock-out: a counter whose day was closed (or whose call is gone) is deleted and never shown. Never throws (a cancellation propagates). */
    suspend fun refreshCloseLockout() {
        closeLockout.value = com.aktcl.aron.feature.attendance.catching {
            closeFailures.lockedOut { kind, date ->
                if (kind == com.aktcl.aron.feature.attendance.CloseFailures.KIND_DAY) date in capture.openAttendanceDates()
                else visitSession.current.value?.let { visitDate(it) == date } == true
            }
        }.getOrNull()
    }

    private val resumeLock = kotlinx.coroutines.sync.Mutex()
    /** One location attempt at a time for the phone's close of a forgotten day; a caller that finds one running does not wait for it (it is closing the day). */
    private val fixLock = kotlinx.coroutines.sync.Mutex()

    /**
     * The ONE sequence of a start, a resume, the Dhaka-midnight timer and the end of an open call (D-LEAD-PREREQ-04 rulings 1 to 3): restore the open call from the day of
     * the open check-in, end an earlier call that passed its 04:00 limit, close the forgotten day(s), then re-read the screens' state. Every caller goes through it,
     * so a test of it is a test of the production start path. The database steps run one at a time under [resumeLock] (no two closes), but the LOCATION ATTEMPT of the phone's
     * close does not: it runs between two locked parts, so a resume, the timer or the end of a call are not held up behind up to 30 seconds of GPS (D-AGATE-18). The gate,
     * the Attendance screen and the notice are re-read even when a step throws, and the Attendance screen opens only now (`settle`). A cancellation propagates.
     */
    suspend fun resumeDay() {
        try {
            val stale = resumeLock.withLock { restoreOpenVisit(); dropStaleEdit(); abandonStaleCall(); forgottenDays() }
            if (stale.isNotEmpty() && fixLock.tryLock()) {
                try {
                    val reading = readCloseFix() // no lock held while the phone waits for a fix
                    resumeLock.withLock { closeForgottenDays(reading) }
                } finally { fixLock.unlock() }
            }
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                com.aktcl.aron.feature.attendance.catching { attendance.restore(attendanceForScreen()) }
                attendance.settle()
                refreshDayGate()
                refreshCloseLockout()
                restoreRolloverNotice()
            }
        }
    }

    /**
     * D-AGATE-22 (item 4): what the app's composition effects call. A Room read failure inside [resumeDay] (restoring an open call, reading the attendance) must never crash the
     * app: it is caught here (cancellation is rethrown, never swallowed) and the next start, resume or boundary tries again, exactly as the AMO does.
     */
    suspend fun resumeDaySafely() {
        com.aktcl.aron.feature.attendance.catchingLive { resumeDay() }.exceptionOrNull()?.let { android.util.Log.w("AronDay", "resume failed: type=" + it.javaClass.simpleName) } // the class only: no message, no payload
    }

    /** D-AGATE-25: `reload()` for the composition effects that follow a resume: a Room read failure there must not crash the app either (and is logged by class). */
    suspend fun reloadSafely() {
        com.aktcl.aron.feature.attendance.catchingLive { reload() }.exceptionOrNull()?.let { android.util.Log.w("AronDay", "reload failed: type=" + it.javaClass.simpleName) }
    }

    @Volatile private var nextSequence = 1
    suspend fun nextSequenceFromStore() { nextSequence = db.captureDao().visitsOn(businessDate()).size + 1 }

    /** The geofence policy from the downloaded config (D-OWNER-FOLLOW-APSIS-01); [GeoSettings.DEFAULT] until [loadGeoSettings] has read it. */
    @Volatile var geoSettings: GeoSettings = GeoSettings.DEFAULT
        private set

    suspend fun loadGeoSettings() {
        val now = com.aktcl.aron.core.sync.SyncEngine.iso(clock.nowMs())
        geoSettings = GeoSettings.fromConfig(
            com.aktcl.aron.core.common.orNullKeepingCancellation { reference.config("cfg.geo.refresh_max", now) },
            com.aktcl.aron.core.common.orNullKeepingCancellation { reference.config("cfg.geo.no_location_policy", now) },
            com.aktcl.aron.core.common.orNullKeepingCancellation { reference.config("cfg.sale.force_requires_photo", now) },
        )
    }

    val visitFlow: VisitFlow = VisitFlow(
        fixes = fixSource, metaProvider = metaProvider,
        committer = { v, f ->
            // tso-manual A3 (D-TSO-MAN-31): no new call on a route-day closed by its zone's Final Submit; the flow shows a failed commit
            com.aktcl.aron.core.common.ActionGate.requireOpen() // Developer options gate first: a refused visit must not leave a claimed photo behind (D-OWNER-MDM-02)
            FinalSubmitLock.requireCallOpen(db, v.meta)
            v.geoForcePhotoUuid?.let { claimPhoto(it, "force_sale", "visit", v.clientUuid, f) }
            capture.recordVisitOpen(v, f); runCatching { requestSync() }
        },
        session = visitSession, settings = { geoSettings }, nowIso = { iso(clock.nowMs()) },
        nextSequenceNo = { nextSequence++ },
        configCheck = com.aktcl.aron.feature.outlet.ConfigCheck { launchConfigCheck() },
        unlimitedOutOfRangeRefresh = true,
        background = background,
        // D-SRFIX-01: a failed commit first looks for the call this phone already holds (resume, never lose the capture)
        storedCall = com.aktcl.aron.feature.outlet.StoredCallLookup { uuid, outletId -> heldCall(uuid, outletId) },
        onCommitError = { t -> android.util.Log.w("AronVisit", "visit commit failed: type=" + t.javaClass.simpleName, t) },
    )

    /**
     * D-SRFIX-01: the visit this phone already stored under [uuid] (a commit that landed before the failure was seen), as the
     * open visit; null if none. Same uuid only: another call at the same outlet is never taken for this one (checker).
     */
    @Suppress("UNUSED_PARAMETER")
    private suspend fun heldCall(uuid: String, outletId: Long): OpenVisit? {
        val v = db.captureDao().visit(uuid) ?: return null
        return OpenVisit(
            visitUuid = v.clientUuid, outletId = v.outletId, routeId = v.meta.routeId ?: 0L, geoVerdict = v.geoVerdict,
            geoAction = v.geoAction, geoValidated = v.geoVerdict == "in_range", photoValidated = v.geoForcePhotoUuid != null,
            forceReasonCode = v.geoForceReasonCode, openedAtIso = v.openedAt,
        )
    }

    // ---- printing (F-SR-015): the ledger is Room, the renderer is built once (font parsing is the expensive part)
    private val renderer: com.aktcl.aron.core.printing.PaperRenderer by lazy {
        val labels = com.aktcl.aron.core.printing.AndroidPrintLabels(context, AppLanguage.BN)
        fun font(id: Int) = context.resources.openRawResource(id).use { it.readBytes() }
        com.aktcl.aron.core.printing.PaperRenderer(
            com.aktcl.aron.core.printing.render.PrintFonts(font(com.aktcl.aron.core.ui.R.font.noto_sans_bengali_regular), font(com.aktcl.aron.core.ui.R.font.noto_sans_bengali_bold)),
            com.aktcl.aron.core.printing.TemplateSet(emptyList(), labels), labels,
            parallelTest = { _parallelMode.value == com.aktcl.aron.core.common.ParallelRunMode.PRINT_TEST_WATERMARK },
        )
    }

    val printing: com.aktcl.aron.core.printing.flow.MemoPrinting by lazy {
        com.aktcl.aron.core.printing.flow.MemoPrinting(
            printerManager, { renderer }, com.aktcl.aron.core.database.repo.RoomPrintLedger(db, { base -> base ?: metaProvider.meta(0L) }),
            com.aktcl.aron.core.common.ClientIds::newUuid, clock::nowMs,
            reprintMax = { printConfig.reprintMax }, confirmAfterPrint = { printConfig.confirmAfterPrint },
            parallelMode = { _parallelMode.value },
        )
    }

    /**
     * The Home tiles of the programmes this user's config switches on (SRM-B-61): `cfg.flag.astha_ui` and `cfg.flag.loyalty_ui` (registry
     * default on) show Astha and Loyalty Point, `cfg.flag.superstar_ui` (registry default on since D-OWNER-FOLLOW-APSIS-01) shows Match Program. A key absent from the
     * stored config falls back to the registry default; the tile keys are those of [com.aktcl.aron.feature.home.HomeTile].
     */
    suspend fun noSaleButtonEnabled(): Boolean = ProgrammeFlags.noSaleButtonEnabled(reference, com.aktcl.aron.core.sync.SyncEngine.iso(clock.nowMs()))

    suspend fun skipShopEnabled(): Boolean = ProgrammeFlags.skipShopEnabled(reference, com.aktcl.aron.core.sync.SyncEngine.iso(clock.nowMs()))

    suspend fun enabledProgrammeTiles(): Set<String> = ProgrammeFlags.enabledTiles(reference, com.aktcl.aron.core.sync.SyncEngine.iso(clock.nowMs()))

    /** The last `cfg.memo.reprint_max` and `cfg.print.confirm_after_print` read from the stored config (contract defaults until the first read). */
    @Volatile private var printConfig = PrintConfig()

    /**
     * `cfg.flag.parallel_run_mode` as the last bundle delivered it (D-152; `off` until a value is stored). Offline the last value holds: it is
     * read from the stored config, never from the network. A stored text that is not one of the three values keeps the value before it.
     */
    private val _parallelMode = MutableStateFlow(com.aktcl.aron.core.common.ParallelRunMode.OFF)
    val parallelMode: StateFlow<com.aktcl.aron.core.common.ParallelRunMode> = _parallelMode.asStateFlow()

    suspend fun loadPrintConfig() {
        val now = com.aktcl.aron.core.sync.SyncEngine.iso(clock.nowMs())
        runCatching { reference.config(com.aktcl.aron.core.common.ParallelRunMode.KEY, now) }.onSuccess {
            _parallelMode.value = com.aktcl.aron.core.common.ParallelRunMode.parse(it, _parallelMode.value)
        }
        printConfig = PrintConfig.from(
            runCatching { reference.config("cfg.memo.reprint_max", now) }.getOrNull(),
            runCatching { reference.config("cfg.print.confirm_after_print", now) }.getOrNull(),
        )
    }

    /** Finishes jobs a killed process left (paper out becomes printed, else failed); once per process, before any print. */
    private var printingRecovered = false

    suspend fun recoverPrinting() {
        if (printingRecovered) return
        printingRecovered = true
        runCatching { printing.recover() }
    }

    /** The stock slip of one Save, from the stored rows only (quantities as counted: packets, boxes, dozens, with their unit word). */
    suspend fun stockSlip(movements: List<com.aktcl.aron.core.database.entity.StockMovementEntity>): com.aktcl.aron.core.printing.doc.StockSlipPrint {
        val skus = reference.skus().associateBy { it.skuId }
        return com.aktcl.aron.core.printing.doc.StockSlipPrint(
            printedAtEpochMs = clock.nowMs(), sr = userName, route = data.value.route?.name.orEmpty(), distributor = "",
            lines = movements.sortedBy { it.skuId }.map { com.aktcl.aron.core.printing.doc.StockSlipLine(skus[it.skuId]?.categoryCode.orEmpty(), skus[it.skuId]?.shortName ?: it.skuId.toString(), it.qtyBase, it.qtyEntered, com.aktcl.aron.feature.memo.domain.PrintMapping.unitKeyOf(skus[it.skuId]?.categoryCode.orEmpty(), it.unitEntered), com.aktcl.aron.rules.EntryUnits.baseLabelKey(skus[it.skuId]?.categoryCode.orEmpty())) },
        )
    }

    /** True while any stock row of today is not on a printed slip (Sales Submit warns on this). */
    suspend fun slipNotPrinted(): Boolean = slipNotPrintedOn(businessDate())

    /** D-AGATE-22 (item 2): the same for ONE date: the automatic Sales Submit of a forgotten day reads the slip of the day it closes, not today's. */
    suspend fun slipNotPrintedOn(date: String): Boolean = db.captureDao().stockOn(date).any { !it.slipPrinted }

    /** Outlives every screen: a print and its readable-question answer must finish even if the SR leaves Stock. */
    private val printScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob(parentJob) + kotlinx.coroutines.Dispatchers.Default)
    private val _stockAttempt = MutableStateFlow<com.aktcl.aron.core.printing.flow.PrintAttempt?>(null)
    val stockAttempt: StateFlow<com.aktcl.aron.core.printing.flow.PrintAttempt?> = _stockAttempt.asStateFlow()

    // ---- AV, KV and the POSM survey during the call (F-SR-020/021) ----

    /** The cached file of an AV/KV item (disk only; null = missing). Set by the activity once the content shell is injected. */
    @Volatile var contentFile: (suspend (com.aktcl.aron.core.database.entity.ContentItemEntity) -> java.io.File?)? = null

    /** Items for this outlet today, with the ones already logged for this visit left out (a kill and relaunch does not replay them). */
    suspend fun pendingContent(visitUuid: String, outletId: Long): List<com.aktcl.aron.core.database.entity.ContentItemEntity> {
        val logged = db.captureDao().contentViewsOf(visitUuid).map { it.contentId }.toSet()
        return db.referenceDao().contentForOutlet(outletId, businessDate()).filter { it.contentId !in logged }
            .sortedWith(compareBy({ if (it.kind == "av") 0 else 1 }, { it.sequence }, { it.contentId })) // AV before KV, whatever the DAO order
    }

    /** One event per item per visit; a repeat returns false and is ignored. Logged after the item ends. */
    suspend fun logContentView(
        visitUuid: String, item: com.aktcl.aron.core.database.entity.ContentItemEntity, outcome: com.aktcl.aron.feature.outlet.ContentOutcome,
        startedAtMs: Long?, durationMs: Long?, sequenceNo: Int,
    ) {
        runCatching {
            capture.recordContentView(
                com.aktcl.aron.core.database.entity.ContentViewEntity(
                    com.aktcl.aron.core.common.ClientIds.newUuid(), callMetaOf(visitUuid), visitUuid, item.contentId, item.version, item.kind,
                    outcome.wire, sequenceNo.coerceIn(1, 20), startedAtMs?.let(::iso), durationMs,
                ),
            )
        }
    }

    /** The survey of the call with its questions, or null when the bundle has none or this visit already answered it. */
    suspend fun pendingSurvey(visitUuid: String): Pair<com.aktcl.aron.core.database.entity.SurveyEntity, List<com.aktcl.aron.core.database.entity.SurveyQuestionEntity>>? {
        if (db.captureDao().surveyResponsesOf(visitUuid).isNotEmpty()) return null
        val survey = db.referenceDao().surveys().firstOrNull() ?: return null
        val questions = db.referenceDao().surveyQuestions(survey.surveyId)
        return if (questions.isEmpty()) null else survey to questions
    }

    /**
     * tso-manual X4a fix round (R-W-23, checker low): the survey's Save as its host words it. Null when stored, or when it
     * failed for any other reason (the sale goes on, as before); otherwise why the route-day refused it (the SR's own Sales
     * Submit, or the Final Submit lock): nothing is stored and the call's host shows the matching text. Never throws but for
     * cancellation.
     */
    suspend fun saveSurveyRefusal(
        visitUuid: String, survey: com.aktcl.aron.core.database.entity.SurveyEntity,
        rows: List<com.aktcl.aron.feature.outlet.SurveyResponseRow>,
    ): DayRefusal? = saveSurveyResult(visitUuid, survey, rows).dayRefusal

    /** What a survey Save did: stored (both null), refused by the route-day ([dayRefusal]), or refused by the check-in gate ([attendance]: the answers were NOT stored and the rep is told). */
    data class SurveySaveResult(val dayRefusal: DayRefusal? = null, val attendance: com.aktcl.aron.core.database.repo.AttendanceRefusal? = null)

    /** D-LEAD-PREREQ-04 ruling 5: a refused survey is never reported as saved; the check-in gate's refusal comes back so the host can say so. */
    suspend fun saveSurveyResult(
        visitUuid: String, survey: com.aktcl.aron.core.database.entity.SurveyEntity,
        rows: List<com.aktcl.aron.feature.outlet.SurveyResponseRow>,
    ): SurveySaveResult = try {
        saveSurvey(visitUuid, survey, rows)
        SurveySaveResult()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: com.aktcl.aron.core.database.repo.AttendanceRefusedException) {
        SurveySaveResult(attendance = e.why)
    } catch (e: Exception) {
        SurveySaveResult(dayRefusal = DayRefusal.of(e))
    }

    /** Writes the confirmed answers (one per question per visit) and claims the photos for them. */
    suspend fun saveSurvey(
        visitUuid: String, survey: com.aktcl.aron.core.database.entity.SurveyEntity,
        rows: List<com.aktcl.aron.feature.outlet.SurveyResponseRow>,
    ) {
        // All or nothing: a kill mid-way must not leave Q1 saved and Q1.1 lost (pendingSurvey treats any stored answer as answered).
        db.withTransaction { for (r in rows) {
            val a = r.answer
            capture.recordSurveyResponse(
                com.aktcl.aron.core.database.entity.SurveyResponseEntity(
                    r.clientUuid, callMetaOf(visitUuid), visitUuid, survey.surveyId, survey.version, r.question.questionId,
                    r.question.answerType.name.lowercase(), a.bool, a.num, a.optionCode, a.text, a.photoUuid,
                ),
            )
        } }
        for (r in rows) r.answer.photoUuid?.let { runCatching { claimPhoto(it, "survey", "survey_response", r.clientUuid, null) } }
    }

    /** Today's stock rows not yet on a printed slip, read from Room (survives a kill and relaunch). */
    suspend fun unprintedStock() = db.captureDao().stockOn(businessDate()).filter { !it.slipPrinted }

    /**
     * The Save the Print tap would print next: the oldest unprinted one. tso-manual X4a fix round (R-W-22, "no stock slip
     * prints after the lock"): a Save whose route-day the zone's Final Submit closed is left out, also one stored before the
     * lock; it stays unprinted and prints once the day reopens. Empty when nothing may print.
     */
    suspend fun printableStockSave(): List<com.aktcl.aron.core.database.entity.StockMovementEntity> {
        val closed = HashMap<Pair<Long?, String>, Boolean>()
        val open = unprintedStock().filter { r ->
            !closed.getOrPut(r.meta.routeId to r.meta.businessDate) { capture.dayRefusal(r.meta, "stock_movement") != null }
        }
        return StockSlips.oldestUnprintedSave(open)
    }

    /** True when the Print tap has a slip it may print ([printableStockSave]); the Stock screen draws Print only then. */
    suspend fun stockSlipPrintable(): Boolean = printableStockSave().isNotEmpty()

    /** Prints one slip for every unprinted stock row of today; the confirmation question is answered by [answerStockPrint]. */
    fun printUnprintedStock() {
        printScope.launch {
            if (_stockAttempt.value != null) return@launch
            // One slip covers exactly one Save (the ledger flips the rows of the named row's Save); the next Save prints on the next tap.
            // X4a fix round (R-W-22): never the slip of a Save on a route-day closed by Final Submit, even if the button was drawn.
            val save = printableStockSave()
            if (save.isEmpty()) return@launch
            _stockAttempt.value = com.aktcl.aron.feature.sale.domain.guardedPrint { printing.printStockSlip(StockSlips.slipUuid(save), stockSlip(save)) }
        }
    }

    fun answerStockPrint(a: com.aktcl.aron.core.printing.flow.PrintAttempt.AwaitingConfirmation, readable: Boolean) {
        // A ledger error keeps the attempt, so the answer can be given again; it never crashes the app.
        printScope.launch { runCatching { printing.confirm(a, readable) }.onSuccess { _stockAttempt.value = null } }
    }

    fun closeStockAttempt() { _stockAttempt.value = null }

    /** The Summary print result lives here, not in the screen: leaving Summary while "readable?" is open keeps the question. */
    private val _summaryAttempt = MutableStateFlow<com.aktcl.aron.core.printing.flow.PrintAttempt?>(null)
    val summaryAttempt: StateFlow<com.aktcl.aron.core.printing.flow.PrintAttempt?> = _summaryAttempt.asStateFlow()

    fun printSummary(b: SummaryBundle) {
        printScope.launch { if (_summaryAttempt.value == null) _summaryAttempt.value = com.aktcl.aron.feature.sale.domain.guardedPrint { sale.printSummary(b) } }
    }

    fun answerSummaryPrint(a: com.aktcl.aron.core.printing.flow.PrintAttempt.AwaitingConfirmation, readable: Boolean) {
        printScope.launch { runCatching { printing.confirm(a, readable) }.onSuccess { _summaryAttempt.value = null } }
    }

    fun closeSummaryAttempt() { _summaryAttempt.value = null }

    suspend fun attendanceToday() = db.captureDao().attendanceOn(businessDate())

    /**
     * The events the Attendance screen restores from: today's, or, when today has no check-in and an EARLIER date was never checked out, that open
     * date's (so after Dhaka midnight the rep's own check-out closes the open check-in's day, D-LEAD-PREREQ-03 ruling 3).
     */
    suspend fun attendanceForScreen(): List<com.aktcl.aron.core.database.entity.AttendanceEventEntity> {
        val today = attendanceToday()
        if (today.any { it.kind == "check_in" }) return today
        val open = runCatching { capture.openAttendanceDates() }.getOrDefault(emptyList()).filter { it < businessDate() }.maxOrNull() ?: return today
        return db.captureDao().attendanceOn(open)
    }


    /** Today's day is open on this phone: attendance recorded and no Sales Submit yet (the updater's day gate, F-SYS-020). */
    suspend fun dayOpen(): Boolean = businessDate().let { d -> db.captureDao().attendanceOn(d).isNotEmpty() && db.captureDao().daySubmitsOn(d).isEmpty() }

    fun visitOutlet(o: OutletEntity) = VisitOutlet(
        outletId = o.outletId, routeId = o.routeId, name = o.name, code = o.code, lat = o.lat ?: o.provisionalLat, lng = o.lng ?: o.provisionalLng,
        locationBasis = if ((o.lat ?: o.provisionalLat) == null || (o.lng ?: o.provisionalLng) == null) "none" else if (o.locationConfirmed) "master" else "provisional",   // D-GEOCALL-02: a provisional base the server took from the first good capture counts until an approved point exists
        radiusM = o.radiusM, maxAccuracyM = o.maxAccuracyM, forceSaleMaxM = com.aktcl.aron.rules.ForceSaleLimit.MAX_M, // SR: Force Sale at any distance (parity batch 1)
    )

    // ---- stock: one StockLoad per day and screen visit; the re-save guard survives a kill (SharedPreferences)
    private var stock: StockLoad? = null
    suspend fun stockLoad(): StockLoad = stock ?: run {
        val loaded = db.captureDao().stockBalanceOn(businessDate()).associate { it.skuId to it.qtyBase }
        // the on-hand figure (display only) from the same tracker the sale warning, the KPI strip and the Summary use
        val onHand = com.aktcl.aron.feature.stock.StockTracker.of(db, businessDate()).mapValues { it.value.current }
        StockLoad(reference.skus(), loaded, currentBaseBySku = onHand, attemptStore = com.aktcl.aron.feature.stock.FileStockAttemptStore(java.io.File(context.filesDir, "stock-attempt-$userId")), businessDate = businessDate()).also { stock = it }
    }
    fun forgetStock() { stock = null }

    // ---- tasks (Room, F-SR-046/047)
    val taskBoard = TaskBoard(
        RoomTaskStore(
            reference, capture, outletName = { id -> data.value.outlets.firstOrNull { it.outletId == id }?.name },
            metaFor = { metaProvider.meta(0L) },
            syncedAtIso = { db.referenceDao().meta(ReferenceRepository.KEY_BUNDLE_SERVER_TIME) },
        ),
        { iso(clock.nowMs()) },
    )

    // ---- outlet requests (F-SR-037/038/039/076, N-040): one Room commit with the request's own fix
    private val requestFixUuids = java.util.concurrent.ConcurrentHashMap<String, String>()
    val outletRequests = OutletRequests(
        committer = object : com.aktcl.aron.feature.outlet.OutletRequestCommitter {
            override suspend fun commit(draft: com.aktcl.aron.feature.outlet.OutletRequestDraft) = commitAll(listOf(draft))

            /** Every draft of one save in ONE Room transaction (a failure of a later one leaves none), photos claimed first as before. */
            override suspend fun commitAll(drafts: List<com.aktcl.aron.feature.outlet.OutletRequestDraft>) {
                com.aktcl.aron.core.common.ActionGate.requireOpen() // Developer options gate FIRST (D-AGATE-31): before the fix read and the photo claims, so a refused request leaves no claimed photo behind (the repository gates again inside its transaction)
                val rows = drafts.map { draft ->
                    val fix = draft.fix ?: fixSource.readFix("outlet_capture")
                    // One fix uuid per request across commit retries: the photo's stamp names the fix row that is finally stored.
                    val fixUuid = requestFixUuids.getOrPut(draft.requestUuid) { com.aktcl.aron.core.common.ClientIds.newUuid() }
                    val (entity, fixEntity) = draft.toEntities(metaProvider.meta(0L), fix, fixUuid)
                    draft.photoUuids.forEach { claimPhoto(it, "outlet_capture", "outlet_change_request", entity.clientUuid, fixEntity) }
                    entity to fixEntity
                }
                capture.recordOutletRequests(rows)
                runCatching { requestSync() }
            }
        },
    )

    /**
     * Saves one outlet request, or a change-information request with its cluster change ([companion]), in the DAY's own scope: a
     * rotation, a language switch or leaving the screen recreates the composition but never cancels a save that has started.
     */
    fun submitOutletRequest(form: com.aktcl.aron.feature.outlet.OutletRequestForm, companion: com.aktcl.aron.feature.outlet.OutletRequestForm? = null): kotlinx.coroutines.Deferred<com.aktcl.aron.feature.outlet.RequestValidation> =
        background.async { if (companion == null) outletRequests.submit(form) else outletRequests.submitPair(form, companion) }

    /** True when a request with this client uuid is already stored on the phone (the form re-opened after a save shows "saved", not an editable form). */
    suspend fun requestStored(requestUuid: String): Boolean = db.captureDao().outletRequestCount(requestUuid) > 0

    /** The clusters this SR created on the phone for [routeId] (SRM-B-44): local only, see [ClusterCreateEntity]. */
    suspend fun pendingClusters(routeId: Long): List<com.aktcl.aron.feature.outlet.PendingCluster> =
        db.captureDao().clusterCreates().filter { it.routeId == routeId }.map { com.aktcl.aron.feature.outlet.PendingCluster(it.clientUuid, it.name, it.routeId, it.routeName, it.createdAt) }

    /**
     * Stores a cluster the SR created, with the GEO fix of the moment, in one Room transaction and in the day's scope (idempotent by
     * [clientUuid]); the proposal is queued for the server in the same transaction (D-OWNER-FOLLOW-APSIS-01).
     */
    fun createCluster(name: String, clientUuid: String, routeId: Long, routeName: String): kotlinx.coroutines.Deferred<Boolean> = background.async {
        val fix = fixSource.readFix("outlet_capture")
        val fixUuid = com.aktcl.aron.core.common.ClientIds.newUuid()
        val entity = com.aktcl.aron.core.database.entity.ClusterCreateEntity(clientUuid, name, routeId, routeName, iso(clock.nowMs()), businessDate(), fixUuid)
        capture.recordClusterCreate(entity, fix.toEntity(fixUuid, clientUuid, "outlet_capture", 0), metaProvider.meta(routeId))
    }

    /** Queues the clusters an older build kept on the phone only (once each; a replay or a restart queues nothing new). */
    suspend fun enqueueOldClusters(): Int = capture.enqueueUnsentClusters { metaProvider.meta(it) }

    /** F-SR-040: the bundle's own requests (30 days, status, reason) merged with those still only on this phone. Local reads only. */
    suspend fun ownRequests(): List<com.aktcl.aron.feature.outlet.OwnRequestRow> {
        val names = data.value.outlets.associate { it.outletId to it.name }
        val local = db.captureDao().outletRequests().map { r ->
            val proposed = runCatching { (kotlinx.serialization.json.Json.parseToJsonElement(r.proposedJson) as? kotlinx.serialization.json.JsonObject)?.get("name") }.getOrNull()
            val name = (proposed as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content ?: r.outletId?.let(names::get)
            val ob = db.outboxDao().byClientUuid(r.clientUuid)
            com.aktcl.aron.feature.outlet.LocalRequest(r.clientUuid, r.requestType, name, r.meta.capturedAt, ob?.state, ob?.lastCode)
        }
        val since = iso(clock.nowMs() - 30L * 24 * 3600 * 1000)
        return com.aktcl.aron.feature.outlet.OwnRequests.rows(reference.section("my_outlet_requests"), local, since)
    }

    /** The camera pipeline of F-SYS-030; [attachMedia] replaces the placeholder once the user's media queue is open. */
    @Volatile var photoPipeline: PhotoPipeline = NoCameraPipeline

    /** This user's camera and photo queue (core-media); null in previews and tests (no camera, nothing to claim). */
    @Volatile var media: com.aktcl.aron.core.media.MediaComponents? = null
        private set

    /** Shell wiring (MainActivity): the camera, then photos a killed process left are re-armed for upload. */
    suspend fun attachMedia(m: com.aktcl.aron.core.media.MediaComponents) {
        media = m
        photoPipeline = MediaPhotoPipeline(m)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { m.resume() } // file I/O, never on the main thread
    }

    /**
     * Claims a photo for the record about to be committed (F-SYS-030: before the commit, so the media worker uploads it
     * after the record's ack). Idempotent for the same record. A photo that already belongs to another record (the Force
     * Sale shot reused by its location request) stays with the first record; the request still names it. The stamp is the
     * owning record's stored fix (the contract's `media_meta.fix` is a stored geo_fix row); for Force Sale that is the
     * visit's fix, and the shutter fix travels in the location request's own fix row.
     */
    private suspend fun claimPhoto(photoUuid: String, purpose: String, refType: String, refUuid: String, fix: com.aktcl.aron.core.database.entity.GeoFixEntity?) {
        val m = media ?: return
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { claimPhotoIo(m, photoUuid, purpose, refType, refUuid, fix) }
    }

    /**
     * The call-start outlet photo (media purpose `outlet_call`, ref type `visit`): already compressed and queued by the camera, it is stamped with the visit's own open fix and tied to the
     * visit, so the server links it through `call_photo_uuid` on the close. A photo already tied to another record is left alone.
     */
    suspend fun claimCallPhoto(photoUuid: String, visitUuid: String) {
        com.aktcl.aron.core.common.ActionGate.requireOpen() // Developer options gate first: a refused call must not leave a claimed photo behind (D-OWNER-MDM-02)
        val fix = db.captureDao().visit(visitUuid)?.fixClientUuid?.let { db.captureDao().fix(it) }
        claimPhoto(photoUuid, "outlet_call", "visit", visitUuid, fix)
    }

    /** Claims a gift photo for its record; unlike the other captures a photo that is gone from the media queue, or already belongs to ANOTHER record, is an error (the record must never be saved without its photo). */
    private suspend fun claimGiftPhoto(photoUuid: String, recordUuid: String, fix: com.aktcl.aron.core.database.entity.GeoFixEntity?) {
        val m = media ?: return // no camera queue (previews, tests): nothing to claim
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val item = m.store.get(photoUuid) ?: throw IllegalStateException("the photo is no longer in the media queue")
            val owner = item.ref
            check(owner == null || owner.refClientUuid == recordUuid) { "the photo already belongs to another record" }
            // the record uuid is fixed by its subject: a claim left by a save that was cancelled or killed before its record committed must not upload beside this photo
            val stamp = fix?.let { com.aktcl.aron.core.media.PhotoStamp(it.lat, it.lng, it.accuracyM, it.isMock, it.clientUuid) }
            m.attachExclusive(photoUuid, com.aktcl.aron.core.media.MediaRef("gift_photo", "gift_photo", recordUuid), stamp)
        }
    }

    private suspend fun claimPhotoIo(
        m: com.aktcl.aron.core.media.MediaComponents, photoUuid: String, purpose: String, refType: String, refUuid: String,
        fix: com.aktcl.aron.core.database.entity.GeoFixEntity?,
    ) {
        val item = m.store.get(photoUuid) ?: return
        val owner = item.ref
        if (owner != null && owner.refClientUuid != refUuid) return
        m.attach(
            photoUuid, com.aktcl.aron.core.media.MediaRef(purpose, refType, refUuid),
            fix?.let { com.aktcl.aron.core.media.PhotoStamp(it.lat, it.lng, it.accuracyM, it.isMock, it.clientUuid) },
        )
    }

    /**
     * The shared GEO-and-photo capture. Gift photos (manual 58: "delete and retake freely before Submit", D-OWNER-FOLLOW-APSIS-01) allow [GIFT_PHOTO_RETAKES] retakes; outlet and call
     * captures keep their one retake (D-SR-MAN-S4-07). A retake discards the earlier compressed file and its queued media row, so only the last one is ever uploaded.
     */
    fun newCapture(purpose: String, preCheck: Boolean = false) = GeoPhotoCapture(fixSource, object : PhotoPipeline {
        override suspend fun captureAndCompress(photoUuid: String) = photoPipeline.captureAndCompress(photoUuid)
        override suspend fun discard(photoUuid: String) = photoPipeline.discard(photoUuid)
    }, purpose, maxRetakes = if (purpose == "gift_photo") GIFT_PHOTO_RETAKES else 1, preCheck = preCheck)

    fun forceSaleController(capture: GeoPhotoCapture, locationGranted: () -> Boolean) =
        ForceSaleController(visitFlow, capture, outletRequests, locationGranted, forceRequiresPhoto = { geoSettings.forceRequiresPhoto }) // Pass 5: the reason page opens the camera first; the photo is the force photo
}

/** Retakes a gift photo allows before Submit (vendor: delete and retake freely; D-OWNER-FOLLOW-APSIS-01). Outlet and call photos keep one. */
const val GIFT_PHOTO_RETAKES = 5

/** F-SYS-030 camera, compression and queue behind the outlet lane's [PhotoPipeline]; null when cancelled or no space. */
class MediaPhotoPipeline(private val media: com.aktcl.aron.core.media.MediaComponents) : PhotoPipeline {
    override suspend fun captureAndCompress(photoUuid: String): CapturedPhoto? =
        media.capture(photoUuid)?.let { CapturedPhoto(photoUuid, it.thumbnailPath, it.item.bytes.toLong()) }
    override suspend fun discard(photoUuid: String) { media.discard(photoUuid) }
}

/** Placeholder until F-SYS-030 (photo capture and compression) is on INT: no photo, so photo-gated steps stay incomplete. */
object NoCameraPipeline : PhotoPipeline {
    override suspend fun captureAndCompress(photoUuid: String): CapturedPhoto? = null
    override suspend fun discard(photoUuid: String) = Unit
}

/**
 * The SR's route-day lock after the zone's Final Submit (tso-manual A3, D-TSO-MAN-31): [locked] when the route-day is
 * closed; [acks] the day's records the server held for review (captured before the lock) or refused (captured after).
 */
data class DayLock(val locked: Boolean, val acks: LockAcks)

/**
 * tso-manual A3 (D-TSO-MAN-31, D-A3-22): how the SR's call in progress ends when its route-day is closed by the zone's Final
 * Submit, without the day object (tests run it on a plain database). The server refuses a `visit_close` captured after the
 * lock, so none is queued: the call ends on the phone and nothing throws, also when the lock arrived mid-visit.
 */
internal object SrCallLock {
    /**
     * Why the call's close with [meta] would be refused, or null: the zone's Final Submit closed its route-day, or, X4a
     * follow-up (R-W-23), a Sales Submit of it stands. The same rule CaptureRepository.recordVisitClose applies. Pure reads.
     * X4a fix round (checker low): judged by [capture], the day's own repository on trusted time ([SrDay.capture]), so a
     * guard reads the late-sale policy at the same instant the write will (never the device's wall clock).
     */
    suspend fun refusal(capture: CaptureRepository, meta: CaptureMeta): DayRefusal? =
        runCatching { capture.dayRefusal(meta, "visit_close") }.getOrNull()

    /** Ends the open call on the phone when its close would be refused ([refusal]; no close queued) and says why; null otherwise. */
    suspend fun endedBy(capture: CaptureRepository, session: VisitSession, meta: CaptureMeta): DayRefusal? {
        if (session.current.value == null) return null
        val why = refusal(capture, meta) ?: return null
        session.close()
        return why
    }

    /** True when [endedBy] ended the call on the phone. */
    suspend fun endsOnPhone(capture: CaptureRepository, session: VisitSession, meta: CaptureMeta): Boolean = endedBy(capture, session, meta) != null

    /**
     * Leaves the open call as `abandoned` (the call prompt's No and back): the close is queued with its outbox row, or on a
     * closed route-day the call ends on the phone only ([endedBy]; [onRefused] says why). True when a close was queued (the
     * caller asks for a sync).
     */
    suspend fun abandon(
        capture: CaptureRepository, session: VisitSession, meta: CaptureMeta, nowIso: String,
        marks: List<com.aktcl.aron.core.database.entity.PhoneMarkEntity> = emptyList(),
        onRefused: (DayRefusal) -> Unit = {},
    ): Boolean {
        if (session.current.value == null) return false
        endedBy(capture, session, meta)?.let { onRefused(it); return false }
        // tso-manual X4a (R-W-11): CaptureRepository refuses a visit_close on a closed route-day now; a refusal that lands
        // between the check above and the write ends the call on the phone the same way (SrLockGate.closeCall)
        return SrLockGate.closeCall(session, onRefused) { v ->
            capture.recordVisitClose(
                com.aktcl.aron.core.database.entity.VisitCloseEntity(
                    clientUuid = com.aktcl.aron.core.common.ClientIds.newUuid(), meta = meta, visitClientUuid = v.visitUuid, outcomeCode = "abandoned",
                    callStartedAt = null, callDeclined = false, endedAt = nowIso, isZeroSale = true,
                ),
                marks,
            )
        }
    }
}

/**
 * The banner of the closed route-day (D-TSO-MAN-31): no new call starts and sales, edits and collections are not accepted, printing still
 * works, and how many of the day's records met the lock on the server. It refreshes itself when a push pull lands (the
 * push `day_final_submitted` pulls the delta that carries the day state), only while it is on screen: no timer, no listener
 * outside its composition. Nothing shows while the day is open.
 */
@androidx.compose.runtime.Composable
fun SrDayLockBanner(day: SrDay, modifier: androidx.compose.ui.Modifier = androidx.compose.ui.Modifier) {
    val lock = day.dayLock.collectAsState().value
    androidx.compose.runtime.LaunchedEffect(day) {
        day.refreshLock()
        com.aktcl.aron.core.sync.push.PushRuntime.pulled.collect { day.refreshLock() }
    }
    SrDayLockBannerContent(lock, modifier)
}

/**
 * tso-manual A3 (ask 1): the lock banner as one text, for a host whose banner slot takes a string (the SR Home's
 * `HomeContent(banner = ...)`): the title and the lines of [SrDayLockBanner], refreshed the same way. Null while the day is open.
 */
@androidx.compose.runtime.Composable
fun srDayLockBannerText(day: SrDay): String? {
    val lock = day.dayLock.collectAsState().value
    androidx.compose.runtime.LaunchedEffect(day) {
        day.refreshLock()
        com.aktcl.aron.core.sync.push.PushRuntime.pulled.collect { day.refreshLock() }
    }
    return srDayLockText(lock)
}

/** The words of [lock] as one text: the title (when the route-day is closed), then each line; null when nothing applies. */
@androidx.compose.runtime.Composable
fun srDayLockText(lock: DayLock?): String? {
    val l = lock ?: return null
    val title = if (l.locked) androidx.compose.ui.res.stringResource(R.string.sr_lock_title) else null
    return (listOfNotNull(title) + srLockLines(l)).joinToString(separator = LINE_BREAK).ifEmpty { null }
}

@androidx.compose.runtime.Composable
private fun srLockLines(l: DayLock): List<String> = buildList {
    if (l.locked) add(androidx.compose.ui.res.stringResource(R.string.sr_lock_body))
    if (l.acks.held > 0) add(androidx.compose.ui.res.stringResource(R.string.sr_lock_held, com.aktcl.aron.core.ui.localizedNumber(l.acks.held.toLong())))
    if (l.acks.refused > 0) add(androidx.compose.ui.res.stringResource(R.string.sr_lock_refused, com.aktcl.aron.core.ui.localizedNumber(l.acks.refused.toLong())))
}

/** What [SrDayLockBanner] draws for [lock] (null: nothing). */
@androidx.compose.runtime.Composable
fun SrDayLockBannerContent(lock: DayLock?, modifier: androidx.compose.ui.Modifier = androidx.compose.ui.Modifier) {
    val l = lock ?: return
    val body = srLockLines(l).joinToString(separator = LINE_BREAK)
    com.aktcl.aron.core.ui.AronBanner(
        body, modifier.then(androidx.compose.ui.Modifier.testTag(SrDayLockTags.BANNER)), kind = com.aktcl.aron.core.ui.BannerKind.Warning,
        title = if (l.locked) androidx.compose.ui.res.stringResource(R.string.sr_lock_title) else null,
    )
}

object SrDayLockTags { const val BANNER = "sr_day_lock_banner" }

private const val LINE_BREAK = "\n"


/** Minutes after midnight as "HH:mm". */
internal fun checkoutLabel(minutes: Int): String = "%02d:%02d".format(java.util.Locale.ROOT, minutes / 60, minutes % 60)
