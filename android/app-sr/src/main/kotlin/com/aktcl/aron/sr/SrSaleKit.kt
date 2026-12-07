package com.aktcl.aron.sr

import com.aktcl.aron.feature.memo.domain.SaleHistoryBuilder
import android.content.Context
import com.aktcl.aron.core.common.ClientIds
import com.aktcl.aron.core.database.entity.GeoFixEntity
import com.aktcl.aron.core.database.entity.OutletEntity
import com.aktcl.aron.core.database.repo.DayRefusal
import com.aktcl.aron.core.database.repo.ReconciliationRepository
import com.aktcl.aron.core.printing.doc.DaySummaryPrint
import com.aktcl.aron.core.printing.flow.PrintAttempt
import com.aktcl.aron.feature.dayclose.RoomDaySource
import com.aktcl.aron.feature.dayclose.RoomDaySubmitWriter
import com.aktcl.aron.feature.dayclose.SalesSubmitViewModel
import com.aktcl.aron.feature.dayclose.ServerCounts
import com.aktcl.aron.feature.memo.domain.DaySummary
import com.aktcl.aron.feature.memo.domain.HomeMoney
import com.aktcl.aron.feature.memo.domain.HomeMoneyBuilder
import com.aktcl.aron.feature.memo.domain.KpiStrip
import com.aktcl.aron.feature.memo.domain.KpiStripBuilder
import com.aktcl.aron.feature.memo.domain.PlannedOutlet
import com.aktcl.aron.feature.memo.domain.DaySummaryCalculator
import com.aktcl.aron.feature.memo.domain.PrintMapping
import com.aktcl.aron.feature.memo.domain.PrintNames
import com.aktcl.aron.feature.memo.domain.StoredMemo
import com.aktcl.aron.feature.memo.domain.SummaryDiscount
import com.aktcl.aron.feature.memo.domain.SummaryLine
import com.aktcl.aron.feature.memo.domain.SummaryMemo
import com.aktcl.aron.feature.memo.domain.SummarySku
import com.aktcl.aron.feature.memo.ui.MemoPrintingReprinter
import com.aktcl.aron.feature.memo.ui.MemoViewModel
import com.aktcl.aron.feature.memo.ui.VisitDueCollectionWriter
import com.aktcl.aron.feature.memo.ui.RoomMemoStore
import com.aktcl.aron.feature.outlet.FixReading
import com.aktcl.aron.feature.outlet.GeoSettings
import com.aktcl.aron.feature.outlet.refusingSpoofedFixes
import com.aktcl.aron.feature.sale.domain.CaptureMetaSource
import com.aktcl.aron.feature.sale.domain.EditContext
import com.aktcl.aron.feature.sale.domain.EditDenied
import com.aktcl.aron.feature.sale.domain.EditGate
import com.aktcl.aron.feature.sale.domain.EditReason
import com.aktcl.aron.feature.sale.domain.FileDraftStore
import com.aktcl.aron.feature.sale.domain.MemoPrintSource
import com.aktcl.aron.feature.sale.domain.SaleCatalog
import com.aktcl.aron.feature.sale.domain.SaleCommitStep
import com.aktcl.aron.feature.sale.domain.SaleCommitter
import com.aktcl.aron.feature.sale.domain.SaleFlow
import com.aktcl.aron.feature.sale.domain.SaleSku
import com.aktcl.aron.feature.sale.domain.SaleVisit
import com.aktcl.aron.feature.sale.domain.VisitCloser
import com.aktcl.aron.feature.sale.domain.VisitOutcomeCode
import kotlinx.coroutines.sync.withLock
import com.aktcl.aron.feature.sale.domain.VisitToClose
import com.aktcl.aron.feature.sale.ui.SaleViewModel
import com.aktcl.aron.rules.FixInput
import com.aktcl.aron.rules.GeoVerdict
import com.aktcl.aron.rules.GeoVerdicts
import com.aktcl.aron.rules.OutletGeo
import com.aktcl.aron.rules.PriceType
import com.aktcl.aron.rules.EntryUnits
import java.io.File

/** What the Summary screen shows and prints: the day's aggregate with the QC and due figures the print needs. */
data class SummaryBundle(val summary: DaySummary, val qcMtk: Long, val dueMtk: Long)

/**
 * The production assembly of android-sr-b's modules on the user's database (docs/status/android-sr-b.md "Production
 * adapters"): the sale catalog over bundle prices and the stock tracker, the committer with its memo numbering, the memo,
 * summary and Sales Submit models. One kit per [SrDay]; nothing here waits for the network.
 */
class SrSaleKit(private val day: SrDay, private val context: Context, private val syncScheduler: com.aktcl.aron.core.sync.SyncScheduler, private val online: () -> Boolean) {
    private val db get() = day.database
    private val dao get() = db.captureDao()
    private val store = RoomMemoStore(db)
    private val reads by lazy { RoomSaleReads(db, day.reference) }

    @Volatile private var skuNames: Map<Long, String> = emptyMap()
    @Volatile private var skuCategory: Map<Long, String> = emptyMap()
    /** Promotion gift names by gift id, from the served ladders (the printed memo is Bangla: the Bangla name when the offer has one). */
    @Volatile private var giftNames: Map<Long, String> = emptyMap()

    /** Loads the SKU names once per screen entry; the print and name lookups below are synchronous reads of it. */
    suspend fun prepare() {
        val skus = day.reference.skus()
        skuNames = skus.associate { it.skuId to it.shortName }
        skuCategory = skus.associate { it.skuId to it.categoryCode }
        // a failed read of the offers leaves the last names: a memo still prints, the gift row then without its name
        runCatching { reads.giftNames() }.onSuccess { giftNames = it }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
    }

    /**
     * D-AGATE-06: the day_submit(s) the check-out writes by itself (one per route-day with captures and no submit standing). Loads the SKU
     * categories first, so the money totals are the same ones the manual Sales Submit writes.
     */
    internal fun autoDaySubmits() = com.aktcl.aron.feature.dayclose.AutoDaySubmits(
        db, day.capture, { r -> day.metaProvider.meta(r ?: 0L) }, { id -> skuCategory[id] ?: "other" }, stockSlipPrinted = { date -> !day.slipNotPrintedOn(date) },
    )

    fun skuName(id: Long): String = skuNames[id] ?: id.toString()
    fun outletName(id: Long): String = day.dayData.value.outlets.firstOrNull { it.outletId == id }?.let { it.name + " (" + it.code + ")" } ?: id.toString()
    fun skuCategoryCode(id: Long): String? = skuCategory[id]

    /** The outlet pill of the call-start screen (digits are localised by the screen): the picker label `Name (code-phone-cluster)` when the day holds the outlet, else the bare outlet id (the day's outlets are not loaded). */
    fun callOutletLabel(outlet: com.aktcl.aron.core.database.entity.OutletEntity?, id: Long): String =
        outlet?.let { com.aktcl.aron.feature.outlet.OutletPicker.label(it) } ?: outletName(id)
    fun names() = PrintNames(::skuName, ::outletName, day.userDisplayName, day.dayData.value.route?.name.orEmpty(), category = { id -> com.aktcl.aron.feature.memo.ui.MemoCategories.label(context, skuCategory[id]) }, categoryCode = { id -> skuCategory[id].orEmpty() }, gift = { id -> giftNames[id].orEmpty() })

    /** Prices of the bundle and the day's stock (docs/24 s7.2, F-SYS-045). */
    val catalog = SaleCatalog { date, priceType -> reads.catalog(date, priceType) }

    private val committer = SaleCommitter(
        day.capture, numbers = { _, _ -> error("memo numbering is wired through SrDay.memoNumbering") },
        metaSource = CaptureMetaSource.dated { rid -> day.metaProvider.meta(rid ?: 0L) }, nowIso = { day.iso(day.currentMs()) },
        findMemo = { dao.memo(it) }, numbering = day.memoNumbering, keepZeroSaleReason = true, // D-OWNER-FOLLOW-APSIS-01: the reason rides on the call's visit_close
    )
    val flow = SaleFlow(
        FileDraftStore(File(context.filesDir, "sale-drafts-" + day.userId)), catalog, committer,
        ownTaken = { memoUuid ->
            // a memo's lines plus its reward packs: what an edit of it gets back into the stock figure
            val taken = HashMap<Long, Long>()
            dao.linesOf(memoUuid).forEach { taken.merge(it.skuId, it.qtyBase, Long::plus) }
            dao.discountsOf(memoUuid).filter { it.kind == "drp" && it.skuId != null }.forEach { taken.merge(it.skuId!!, it.qtyBase ?: 0L, Long::plus) }
            taken
        },
        isCallClosed = { d -> dao.visitClosesOn(d.businessDate).any { it.visitClientUuid == d.visitUuid } }, // D-AGATE-19
        promoSource = object : com.aktcl.aron.feature.sale.domain.PromoSource { // D-OWNER-PROMO-01
            override suspend fun context(outletId: Long, businessDate: String) = reads.promo(outletId, businessDate)
            override suspend fun original(memoUuid: String) = reads.promoOriginal(memoUuid)
            override suspend fun dayContext(outletId: Long, businessDate: String, offers: List<com.aktcl.aron.rules.PromoOffer>, editing: String?) = reads.promoDay(outletId, businessDate, offers, editing)
        },
    )

    /** When each call was started (the SR tapped Yes on the start prompt); read when the visit closes. */
    val callStarted = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * `cfg.sale.call_photo_required` (SR manual s8 / 20): the outlet photo after হ্যাঁ on every call (vendor, D-OWNER-FOLLOW-APSIS-01; registry default true since V0257, which
     * supersedes "shipped off", D-SR-MAN-S4-07). Read from the downloaded config; a key the bundle does not carry (an older server) is OFF: the phone never asks for a photo the
     * server was not told to expect. The skip-with-reason path stays, so a broken camera never blocks a sale.
     */
    suspend fun callPhotoRequired(): Boolean = ProgrammeFlags.on(
        com.aktcl.aron.core.common.orNullKeepingCancellation { day.reference.config(CALL_PHOTO_KEY, com.aktcl.aron.core.sync.SyncEngine.iso(day.currentMs())) }, default = false,
    )

    /** Whether this call already holds its photo or its reasoned skip (Room: it survives a kill and relaunch in the middle of the step). */
    suspend fun callPhotoDecided(visitUuid: String): Boolean = day.capture.callPending(visitUuid)?.let { it.callPhotoUuid != null || it.callPhotoSkipReasonCode != null } == true

    /**
     * Pass 5: the photo taken for a force sale is also this call's photo (the SR is not asked twice). It is already claimed as the force photo,
     * so only the visit's call-photo decision is stored (no second claim that would change the media purpose).
     */
    suspend fun forcePhotoIsCallPhoto(visitUuid: String, photoUuid: String?) {
        if (photoUuid != null) day.capture.recordCallPhoto(visitUuid, photoUuid, null)
    }

    /** The rep kept the photo ([photoUuid]) or skipped it with [CALL_PHOTO_SKIP_CAMERA]: claim the queued media row for this visit, then store the choice with the visit. */
    suspend fun saveCallPhoto(visitUuid: String, photoUuid: String?, skipCode: String?) {
        if (photoUuid != null) day.claimCallPhoto(photoUuid, visitUuid)
        day.capture.recordCallPhoto(visitUuid, photoUuid, skipCode)
    }


    /** The fresh geofence fix of the edit in progress (F-SR-033): taken by [prepareEdit], consumed by the commit, never reused. */
    @Volatile private var editReading: FixReading? = null
    private val editFixUuid get() = editFixId ?: ClientIds.newUuid().also { editFixId = it }
    @Volatile private var editFixId: String? = null
    private fun editFix(): GeoFixEntity? = editReading?.toEntity(editFixUuid, flow.state.value.draft?.memoUuid.orEmpty(), "memo_edit", 0)

    private val printSource = MemoPrintSource { uuid ->
        prepare()
        val date = dao.memo(uuid)!!.meta.businessDate
        PrintMapping.memo(store.memos(date).first { it.memoUuid == uuid }, names())
    }
    private val commitStep = SaleCommitStep(flow, printSource) { editFix() }

    // tso-manual X4a (R-W-11; fix round): the sale or edit whose save the Final Submit lock refused (the lock arrived while
    // it was open), by its draft key, so only that sale's or edit's host shows the lock text
    private val _lockRefused = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    /**
     * The draft key of the sale or memo edit the Final Submit lock refused (nothing was stored or printed), or null: the
     * call's visit uuid for a sale, the edited memo's uuid for an edit ([refusalKey]). The host whose key it is shows the lock text.
     */
    val lockRefused: kotlinx.coroutines.flow.StateFlow<String?> = _lockRefused

    // tso-manual X4a follow-up (R-W-23): the same for a save refused because the SR's own Sales Submit stands
    private val _submitRefused = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    /**
     * The draft key ([refusalKey]) of the sale or memo edit refused because today's sales are already submitted (the SR's
     * own Sales Submit stands; nothing was stored or printed), or null. The host whose key it is shows the submit text.
     */
    val submitRefused: kotlinx.coroutines.flow.StateFlow<String?> = _submitRefused

    /** Why the save of the draft keyed [key] was refused, or null ([lockRefused], [submitRefused]). */
    fun saveRefusal(key: String): DayRefusal? = when (key) {
        _lockRefused.value -> DayRefusal.FINAL_SUBMIT
        _submitRefused.value -> DayRefusal.SALES_SUBMIT
        else -> null
    }

    /** The host has shown the text of a refused save. */
    fun clearLockRefusal() { _lockRefused.value = null; _submitRefused.value = null }

    /**
     * D-AGATE-19 (step-5 low 1): the sale's commit runs under the SAME [SrDay.closeLock] as every close of a call, so a Save and the phone's 04:00 end cannot interleave: either the memo is
     * committed first (the close then reads it: `sold`) or the close came first and the Save is refused here, inside the lock, before anything is written (a memo is never stored on a call the
     * phone just closed as abandoned). A memo EDIT is a new memo on an old call and is not refused for a closed call. The print step that follows runs outside the lock.
     */
    private suspend fun commitUnderCloseLock(): com.aktcl.aron.core.printing.flow.CommittedMemo = day.closeLock.withLock {
        commitStep().also { runCatching { day.requestSyncSoon() } } // the closed-call refusal is the flow's own (isCallClosed), after its "already committed" answer; a saved memo goes up now, before any print or close
    }

    /** The Save as the sale screen runs it (also the entry the retry test uses). */
    internal suspend fun commitSale() = commitUnderCloseLock()
    fun newSaleViewModel() = SaleViewModel(flow, SrLockGate.saveAndPrint(::commitUnderCloseLock, day.printing) { why ->
        val key = flow.state.value.draft?.let(::refusalKey)
        when (why) {
            DayRefusal.FINAL_SUBMIT -> _lockRefused.value = key
            DayRefusal.SALES_SUBMIT -> _submitRefused.value = key
        }
    })

    /**
     * tso-manual X4a (fix round): OK on the text of a refused sale. The call ends on the phone when its route-day still
     * refuses it (the Final Submit lock, or since the follow-up the SR's own Sales Submit; no close is written), then
     * [onDone] (Home with the banner); the refusal is cleared last, so the sale's generic "save failed" never shows in between.
     */
    suspend fun afterSaleRefusal(onDone: () -> Unit) {
        endRefusedCall()
        onDone()
        clearLockRefusal()
    }

    /**
     * tso-manual X4a follow-up (R-W-23): OK on the text of a call that can no longer take its records: the call ends on the
     * phone when its route-day still refuses it (no close is written) and its start time is forgotten; returns why, or null
     * when the day was reopened meanwhile (the call stays open and goes on).
     */
    suspend fun endRefusedCall(): DayRefusal? {
        val v = day.visitSession.current.value ?: return null
        return day.endCallIfClosed()?.also { callStarted.remove(v.visitUuid) }
    }
    fun saleVisit(v: com.aktcl.aron.feature.outlet.OpenVisit) =
        SaleVisit(v.visitUuid, v.outletId, v.routeId, day.visitDate(v), PriceType.OUTLET.wire, canSell = v.geoAction != "blocked")

    private val closer = VisitCloser(
        day.capture, CaptureMetaSource.dated { rid -> day.metaProvider.meta(rid ?: 0L) }, { day.iso(day.currentMs()) },
        connection = day.callConnectionProbe,
    )

    /**
     * Writes the visit's one `visit_close` with [outcome] and closes the call; the sync is asked for afterwards (never awaited).
     * tso-manual X4a (R-W-11, A3 ask 11): on a route-day closed by its zone's Final Submit the call ends on the phone first and
     * no close is written (the server would refuse it); a lock that lands during the write ends it the same way. Follow-up
     * (R-W-23): the same for a route-day the SR's own Sales Submit closed. Never throws for either; returns why the call ended
     * on the phone without a close, or null (a close was queued, or no call was open). The hosts ask [openCallRefusal] first
     * and show the text before calling it.
     */
    suspend fun closeVisit(outcome: VisitOutcomeCode, declined: Boolean = false): DayRefusal? = day.closeLock.withLock { closeVisitLocked(outcome, declined) }

    /** [closeVisit] with [day]'s close lock already held (one lock for the rep's close and the phone's close: two closes of one call cannot both be written). */
    private suspend fun closeVisitLocked(
        outcome: VisitOutcomeCode, declined: Boolean = false, marks: List<com.aktcl.aron.core.database.entity.PhoneMarkEntity> = emptyList(),
    ): DayRefusal? {
        val open = day.visitSession.current.value ?: return null
        day.endCallIfClosed()?.let { callStarted.remove(open.visitUuid); return it }
        var why: DayRefusal? = null
        val queued = SrLockGate.closeCall(day.visitSession, { why = it }) { v ->
            closer.close(VisitToClose(v.visitUuid, v.routeId, callStartedAtIso = callStarted.remove(v.visitUuid)), outcome, day.visitDate(v), declined, marks)
        }
        if (queued) runCatching { day.requestSync() }
        return why
    }

    /**
     * D-AGATE-18 (B1): THE ONE classification of how a call ends on the SR, used by every way it ends that does not carry a reason the rep chose: the sale screen's finish, the gate's
     * "Close the open call", the back press of a restored call and the phone's own end at 04:00. It reads what the call really HOLDS: a saved memo with lines = `sold`; a saved
     * zero-sale or QC-only memo = `zero_sale_stock_ok`; nothing saved (a survey answer alone included, as the back press always did) = `abandoned`. The memo read and the close are under
     * ONE lock, and the sale's own commit takes the same lock ([commitUnderCloseLock]), so a sale committed between them cannot be missed and a Save after the close is refused; [phoneEnd] also stores the local "ended by the phone" marker with the close, in the same transaction.
     */
    suspend fun closeCall(phoneEnd: Boolean = false): DayRefusal? = day.closeLock.withLock {
        val open = day.visitSession.current.value ?: return@withLock null
        val vd = day.visitDate(open)
        val live = dao.memosOn(vd).filter { it.visitClientUuid == open.visitUuid }.let { memos ->
            val superseded = memos.mapNotNull { it.supersedesClientUuid }.toSet()
            memos.filter { it.clientUuid !in superseded }.maxByOrNull { it.committedAt }
        }
        val marks = if (phoneEnd) listOf(com.aktcl.aron.core.database.entity.PhoneMarkEntity(kind = com.aktcl.aron.core.database.entity.PhoneMarkEntity.CALL_ENDED, businessDate = vd, outletId = open.outletId, createdAt = day.iso(day.currentMs()))) else emptyList()
        when {
            live != null && live.lineCount > 0 -> closeVisitLocked(VisitOutcomeCode.SOLD, false, marks)
            live != null -> closeVisitLocked(VisitOutcomeCode.ZERO_SALE, false, marks)
            else -> day.abandonLocked(marks)
        }
    }

    /**
     * tso-manual X4a follow-up (R-W-23): why the open call can no longer take its records (no sale, no close), or null. The
     * call screens show the lock text or the submit text, and OK ends the call on the phone ([closeVisit] or
     * `SrDay.abandonLocked`, which write nothing then). Pure reads.
     */
    suspend fun openCallRefusal(): DayRefusal? = day.openCallRefusal()

    /**
     * tso-manual X4a (R-W-11; follow-up R-W-23): why a new call on [routeId] (the outlet's route, as the visit records it) would
     * be refused today, or null: the Final Submit lock, or the SR's own Sales Submit of that route-day. The outlet list shows
     * the matching text instead of reading a fix.
     */
    suspend fun newCallRefusal(routeId: Long): DayRefusal? =
        runCatching { day.capture.dayRefusal(day.metaProvider.meta(routeId), "visit") }.getOrNull()

    /**
     * tso-manual X4a (R-W-11, A3 ask 11): true when a new call on [routeId] would be refused by the Final Submit lock today;
     * it is `SrDay.finalLocked()` for the day's route.
     */
    suspend fun callLocked(routeId: Long): Boolean = newCallRefusal(routeId) == DayRefusal.FINAL_SUBMIT

    /**
     * tso-manual X4a (R-W-11, fix round; follow-up R-W-23): the outlet picker's tap. False when a new call on [outlet]'s route
     * would be refused ([newCallRefusal]; [onRefused] says why): no fix is read and nothing is stored, the picker shows the
     * matching text. Otherwise the visit flow opens the call (it reads the fix and commits; its state says how that went)
     * and the picker moves to the visit screen.
     */
    suspend fun startCall(outlet: com.aktcl.aron.core.database.entity.OutletEntity, onRefused: (DayRefusal) -> Unit = {}): Boolean {
        newCallRefusal(outlet.routeId)?.let { onRefused(it); return false }
        runCatching { day.visitFlow.open(day.visitOutlet(outlet)) }
        return true
    }

    /**
     * tso-manual X4a (R-W-11, fix round; follow-up R-W-23): why [state] is a call commit the route-day refused (the lock, or
     * the SR's own Sales Submit, landed while the fix was read; nothing was stored), or null. The visit screen shows the
     * matching text, not the generic retry.
     */
    suspend fun commitRefusal(state: com.aktcl.aron.feature.outlet.VisitUiState?): DayRefusal? =
        (state as? com.aktcl.aron.feature.outlet.VisitUiState.CommitFailed)?.let { newCallRefusal(it.outlet.routeId) }

    /** True when [commitRefusal] is the Final Submit lock. */
    suspend fun refusedByLock(state: com.aktcl.aron.feature.outlet.VisitUiState?): Boolean = commitRefusal(state) == DayRefusal.FINAL_SUBMIT

    /**
     * tso-manual X4a (R-W-11; follow-up R-W-23): why an edit of [memoUuid] would be refused (the edit is a new `memo` on the
     * old memo's route, today), or null: the Final Submit lock, or the SR's own Sales Submit of that route-day. The memo
     * screen disables Edit with the matching text and the edit host starts nothing; reprints stay allowed.
     */
    suspend fun editRefusal(memoUuid: String): DayRefusal? {
        val memo = dao.memo(memoUuid) ?: return null
        // not runCatching: it would turn the cancellation of a superseded LaunchedEffect run into null, which that run then writes over the newer answer (D-AMO-CALLS-35)
        // the memo's own date: the edit carries it (ruling 2)
        return com.aktcl.aron.core.common.orNullKeepingCancellation { day.capture.dayRefusal(day.metaProvider.meta(memo.meta.routeId ?: 0L).copy(businessDate = memo.meta.businessDate), "memo") }
    }

    /** True when [editRefusal] is the Final Submit lock. */
    suspend fun editLocked(memoUuid: String): Boolean = editRefusal(memoUuid) == DayRefusal.FINAL_SUBMIT

    /**
     * Edit gate of F-SR-033 for a stored memo: still live, before QC, and inside the outlet geofence on a fresh fix. Null when
     * the edit may start (the fix is kept for the commit); the SR never types a location.
     */
    suspend fun prepareEdit(memoUuid: String): EditDenied? {
        val memo = dao.memo(memoUuid)
        val date = memo?.meta?.businessDate ?: day.businessDate() // the memo's own day: the write checks the same date (a memo of yesterday is judged on yesterday's rows)
        val live = memo != null && dao.memosOn(date).none { it.supersedesClientUuid == memoUuid }
        // SRM-B-17: QC "entered for the outlet" on the business date, whichever visit of that outlet recorded it
        val qcDone = memo != null && EditGate.qcEnteredForOutlet(memo.outletId, dao.qcLinesOn(date).map { dao.visit(it.visitClientUuid)?.outletId })
        // an edit of an EARLIER day's memo whose day is closed (checked out or submitted) says so ("that day is closed"), never "check in first": the rep may be checked in today
        if (memo != null && date != day.businessDate() && day.capture.attendanceRefusal(date) != null) return EditDenied.DayClosed
        if (memo != null && editRefusal(memoUuid) != null) return EditDenied.DayClosed
        EditGate.check(inGeofenceNow = true, qcCompleted = qcDone, memoIsLive = live, memoExists = memo != null, checkedIn = day.capture.attendanceRefusal(date) == null)?.let { return it }
        // the route-day of the memo must still be open for the save: an edit is never let in and then refused at the save (D-AGATE-09)
        if (editRefusal(memoUuid) != null) return EditDenied.DayClosed
        val o = day.dayData.value.outlets.firstOrNull { it.outletId == memo!!.outletId }?.let(day::visitOutlet) ?: return EditDenied.OutsideGeofence
        val reading = day.fixSource.readFix("memo_edit")
        val verdict = GeoVerdicts.verdict(
            FixInput(reading.isOk, reading.lat ?: Double.NaN, reading.lng ?: Double.NaN, reading.accuracyM, reading.isMock),
            OutletGeo(o.locationUsable, o.lat ?: Double.NaN, o.lng ?: Double.NaN), o.radiusM, o.maxAccuracyM, GeoSettings.DEFAULT.policyBase.refusingSpoofedFixes(),
        )
        // A fake location is its own reason (the hard refusal), not "outside the geofence".
        if (reading.isMock) return EditDenied.MockLocation
        if (verdict.verdict != GeoVerdict.IN_RANGE) return EditDenied.OutsideGeofence
        editReading = reading; editFixId = null
        return null
    }

    /** Starts the edit draft: the old memo's lines and payment pre-filled, the outlet read-only, the reason recorded. False (nothing prefilled) when the visit's sale is QC-locked. */
    suspend fun beginEdit(memoUuid: String, reason: EditReason): Boolean {
        val old = checkNotNull(dao.memo(memoUuid)) { "memo not on this phone" }
        flow.start(SaleVisit(old.visitClientUuid, old.outletId, old.meta.routeId, old.meta.businessDate, PriceType.OUTLET.wire), editing = memoUuid) // the edit gets its own memo's quantity back
        // a QC-locked sale of this visit cannot become an edit: refused BEFORE anything is prefilled (the old memo's payment must never be written into a locked draft); the host tells the rep
        if (flow.state.value.draft?.qcCompleted == true) return false
        val catalog = flow.state.value.catalog
        dao.linesOf(memoUuid).forEach { l -> catalog[l.skuId]?.let { sku -> EntryUnits.restore(sku.entry, sku.baseUnit, l.qtyBase).let { (q, u) -> flow.setQuantity(l.skuId, q, u) } } }
        if (old.paidMtk > 0) flow.setPaid(old.paidMtk)
        // false (nothing changed) when the draft refused the edit marker; the edit then never opens on a draft that does not carry it
        return flow.withEdit(EditContext(memoUuid, reason.wire)) && flow.state.value.draft?.edit != null
    }

    /**
     * Marks an outlet of the list as not reached: one `visit_skip` with its outbox record, no fix and no geo gate (F-SR-057).
     * tso-manual X4a (R-W-11): false when the Final Submit lock refused it (nothing stored; the host shows the lock text);
     * follow-up (R-W-23, ask 4): or the SR's own Sales Submit refused it (the host shows the submit text). [onRefused] says
     * which; nothing throws.
     */
    suspend fun skipOutlet(outlet: com.aktcl.aron.core.database.entity.OutletEntity, reason: VisitOutcomeCode, onRefused: (DayRefusal) -> Unit = {}): Boolean {
        val queued = SrLockGate.skip(onRefused, onAttendanceRefused = { day.refreshDayGate() }) {
            day.capture.recordVisitSkip(
                com.aktcl.aron.core.database.entity.VisitSkipEntity(ClientIds.newUuid(), day.metaProvider.meta(outlet.routeId), outlet.outletId, reason.wire),
            )
        }
        if (queued) runCatching { day.requestSync() }
        return queued
    }

    /**
     * The memo screen. tso-manual X4a (R-W-11 (3), fix round): Mark Paid writes through [VisitDueCollectionWriter] (the
     * collection carries the route of the visit it attaches to) and is drawn only when that write would be accepted, so it
     * is hidden after the Final Submit lock and after the SR's own Sales Submit; a tap the lock beats is refused with words.
     */
    fun newMemoViewModel() = MemoViewModel(
        store,
        VisitDueCollectionWriter(db, day.capture, { rid -> day.metaProvider.meta(rid ?: 0L) }, day::businessDate, openCall = { day.visitSession.current.value?.visitUuid }),
        MemoPrintingReprinter(day.printing), ::names, day::businessDate,
    )

    /** [days] local days ending today; Sale History keeps the 7-day window. */
    suspend fun history(days: Int = LOCAL_HISTORY_DAYS): List<StoredMemo> = store.history(day.businessDate(), days)

    /** An outlet's sales on the phone for Sale History / "সেল ডাটা"; cancellation propagates, any other failure reads as no sales. */
    suspend fun saleHistory(outletId: Long): com.aktcl.aron.feature.memo.domain.SaleHistory =
        com.aktcl.aron.core.common.orDefaultKeepingCancellation(com.aktcl.aron.feature.memo.domain.SaleHistory(emptyList(), 0L, false)) {
            SaleHistoryBuilder.build(history(), outletId)
        }

    /**
     * D-SR-DAYFLOW-17 (vendor row 18): one outlet's sales of ONE date older than the local window, read from the server (`GET /v1/memos`, scoped by the token). Null = could not be read now (offline, refused, slow);
     * the screen then says so, never "no sale". Nothing is stored: the server's page is a view, the local window and the outbox are untouched.
     */
    suspend fun saleHistoryOn(outletId: Long, iso: String): com.aktcl.aron.feature.memo.domain.SaleHistory? {
        if (!online()) return null
        val body = day.memoHistory.fetch(outletId, iso, iso) ?: return null
        return com.aktcl.aron.feature.memo.domain.SaleHistoryBuilder.build(com.aktcl.aron.feature.memo.domain.ServerMemoHistory.parse(body), outletId, fromServer = true)
    }

    /** The oldest date the local window holds (today and the six days before it): older dates cannot be shown offline. */
    fun historyOldest(): String = java.time.LocalDate.parse(day.businessDate()).minusDays((LOCAL_HISTORY_DAYS - 1).toLong()).toString()

    /**
     * The quantity popup's আগের দিন and SDLW for one outlet (D-SR-MAN-S4-05). SDLW is exactly seven days back, so the window is eight local
     * days (today and the seven before it); Sale History keeps its seven. The read keeps cancellation; any other failure shows no figures.
     */
    suspend fun skuStats(outletId: Long): Map<Long, com.aktcl.aron.feature.sale.domain.SkuStats> {
        val rows = com.aktcl.aron.core.common.orDefaultKeepingCancellation(emptyList()) {
            SaleHistoryBuilder.build(history(STATS_DAYS), outletId).days.flatMap { d ->
                d.skuRows.map { r -> com.aktcl.aron.feature.sale.domain.StatRow(d.businessDate, r.skuId, r.qtyEntered, r.unitEntered) }
            }
        }
        val local = com.aktcl.aron.feature.sale.domain.SkuStatsBuilder.build(rows, day.businessDate())
        // D-SR-DAYFLOW-16: the server's history of the outlet (bundle `outlet_sku_stats`, base units) fills what the phone's own memos cannot give (a new phone, an outlet not sold in the last 8 days, the ADS).
        // Used only when the bundle is OF TODAY: its previous day and same weekday last week are counted from the bundle's own date.
        return com.aktcl.aron.core.common.orDefaultKeepingCancellation(local) {
            if (day.reference.businessDate() != day.businessDate()) return@orDefaultKeepingCancellation local
            val server = com.aktcl.aron.feature.sale.domain.ServerSkuStats.parse(day.reference.section("outlet_sku_stats"), outletId)
            if (server.isEmpty()) return@orDefaultKeepingCancellation local
            val specs = day.reference.skus().associate { it.skuId to EntryUnits.resolve(it.baseUnit, it.basePerPack, it.entryUnitDefault) }
            com.aktcl.aron.feature.sale.domain.ServerSkuStats.merge(local, server) { specs[it] }
        }
    }

    companion object {
        const val LOCAL_HISTORY_DAYS = 7
        const val STATS_DAYS = 8
        private const val CALL_PHOTO_KEY = "cfg.sale.call_photo_required"
    }

    suspend fun summary(): SummaryBundle { prepare(); return reads.summary(day.businessDate()) }
    /** The call timeline of today (SRM-B-82): rows by the shared rule, with their outlet for the "Name (code-phone-cluster)" line. */
    suspend fun journeyCalls(): List<Pair<com.aktcl.aron.rules.JourneyCallRow, OutletEntity?>> {
        val calls = reads.journeyCalls(day.businessDate())
        val byId = calls.associate { it.input.visitUuid to it.outlet }
        return com.aktcl.aron.rules.JourneyTimeline.build(calls.map { it.input }).map { it to byId[it.input.visitUuid] }
    }
    suspend fun packetsSold(): Long { prepare(); return reads.packetsSold(day.businessDate()) }
    suspend fun kpi(): Pair<KpiStrip, HomeMoney> {
        prepare()
        val d = day.dayData.value
        // Outlets visited / Strike rate / Non-visit count the outlets of today's planned route(s), as the vendor's "route outlets" do, not every route the SR holds
        return reads.kpi(d.businessDate, plannedRouteScope(d.routes.map { it.routeId to it.plannedToday }, d.outlets) { it.routeId })
    }

    /** One stable v4 UUID per user and business date, so every print of the day is one document (docs/requests/android-print-integration.md). */
    private fun summaryUuid(date: String): String {
        val prefs = context.getSharedPreferences("aron-summary-" + day.userId, Context.MODE_PRIVATE)
        return prefs.getString("uuid-$date", null) ?: ClientIds.newUuid().also { prefs.edit().putString("uuid-$date", it).apply() }
    }

    suspend fun printSummary(b: SummaryBundle): PrintAttempt {
        val date = day.businessDate()
        return day.printing.printDaySummary(summaryUuid(date), PrintMapping.daySummary(b.summary, b.qcMtk, b.dueMtk, day.currentMs(), names())).also { runCatching { day.requestSync() } }
    }


    fun newSubmitViewModel() = SalesSubmitViewModel(
        day.userId, day::businessDate, RoomDaySource(db), com.aktcl.aron.feature.dayclose.DigestServerCounts(serverCounts, day.submitDigests, db),
        RoomDaySubmitWriter(db, day.capture, { day.metaProvider.meta(0L) }, { id -> skuCategory[id] ?: "other" }, stockSlipPrinted = { !day.slipNotPrinted() }),
        syncScheduler, online,
        // SRM-B-25: the device figures are this phone's rows. M-13: the server column is `digest.business_totals` (contract 1.14.0), built by the same
        // row builder; without it (offline, older server) the column is hidden. Display only: the gate never reads either.
        businessSource = com.aktcl.aron.feature.dayclose.BusinessSource { date -> prepare(); reads.businessTotals(date) },
        serverBusiness = com.aktcl.aron.feature.dayclose.DigestServerBusiness(day.submitDigests) { perSku -> reads.categoryRows(perSku) },
    )

    /** The sync response's `server_totals` as accepted + rejected + quarantined per record type; null before the first answer. */
    private val serverCounts = ServerCounts { date ->
        ReconciliationRepository(db) { day.iso(day.currentMs()) }.serverTotals(date)?.byType?.mapValues { (_, v) ->
            runCatching {
                val o = v as kotlinx.serialization.json.JsonObject
                listOf("accepted", "rejected", "quarantined").sumOf { (o[it] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() ?: 0 }
            }.getOrDefault(0)
        }
    }
}


/** The items of the routes planned today; when no route is planned (or none is known) every item, so the card never shows 0 planned by mistake. */
internal fun <T> plannedRouteScope(routes: List<Pair<Long, Boolean>>, items: List<T>, routeOf: (T) -> Long): List<T> {
    val planned = routes.filter { it.second }.map { it.first }.toSet()
    return if (planned.isEmpty()) items else items.filter { routeOf(it) in planned }
}
