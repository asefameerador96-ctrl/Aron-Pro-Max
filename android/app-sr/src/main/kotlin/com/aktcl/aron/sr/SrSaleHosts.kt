package com.aktcl.aron.sr

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aktcl.aron.core.ui.AronListRow
import com.aktcl.aron.core.ui.AronSecondaryButton
import com.aktcl.aron.core.ui.AronTokens
import com.aktcl.aron.core.database.repo.DayRefusal
import com.aktcl.aron.feature.dayclose.SalesSubmitScreen
import com.aktcl.aron.core.database.entity.OutletEntity

import com.aktcl.aron.feature.memo.ui.KpiStripView
import com.aktcl.aron.feature.memo.ui.MemoDetailView
import com.aktcl.aron.feature.memo.ui.MemoSwitchOption
import com.aktcl.aron.feature.memo.ui.MemoSwitcher
import com.aktcl.aron.feature.memo.ui.MoneyCardsView
import com.aktcl.aron.feature.memo.ui.ReprintDialogs
import com.aktcl.aron.feature.memo.ui.SummaryScreen
import com.aktcl.aron.feature.sale.domain.EditDenied
import com.aktcl.aron.feature.sale.domain.EditReason
import com.aktcl.aron.feature.sale.domain.VisitOutcomeCode
import com.aktcl.aron.feature.outlet.VisitCheckContent
import com.aktcl.aron.feature.outlet.VisitUiState
import com.aktcl.aron.feature.sale.ui.EditReasonDialog
import com.aktcl.aron.feature.sale.ui.EditReasonScreen
import com.aktcl.aron.feature.sale.ui.SaleRoute
import kotlinx.coroutines.launch

/**
 * The call: start prompt, then the sale route; the visit closes `sold` or `zero_sale_stock_ok` when Review has saved (F-SR-060/023/025).
 * The frame (top bar, chip, printer) is [SrFrame]'s in SrApp; [sunlight] and [onSunlight] are kept for source compatibility
 * (the sun switch lives on Home and in the sync sheet, screens-sr s0).
 */
@Composable
fun SaleHost(day: SrDay, sunlight: Boolean, onSunlight: (Boolean) -> Unit, onNoSale: () -> Unit, onDone: () -> Unit, onSaleData: (Boolean) -> Unit = {}, onOpenStock: (() -> Unit)? = null, onSaleBarTitle: (SaleBarTitle) -> Unit = {},
    /** The language of the figures of the target pop-up and the opening of the outlet's SKU target page (manual 21). */
    locale: com.aktcl.aron.rules.UiLocale = com.aktcl.aron.rules.UiLocale.BN, onOutletTarget: ((Long) -> Unit)? = null, onOutletPoints: ((Long) -> Unit)? = null,
    /** A letter tapped on the call screen letter bar: the host closes the call and the app opens the outlet list filtered by it (Apsis 19). */
    onPickLetter: ((String) -> Unit)? = null, callChip: String = "") {
    val open by day.visitSession.current.collectAsState()
    val v = open ?: return
    val kit = day.sale
    val scope = rememberCoroutineScope()
    // the vendor Sale flow has no "No sale" button (zero sale covers it): shown only when cfg.sr.no_sale_button_enabled is true (default off)
    var noSaleOn by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { noSaleOn = day.noSaleButtonEnabled() }
    val noSaleAction: (() -> Unit)? = if (noSaleOn) onNoSale else null
    // tso-manual X4a (R-W-11): the lock arrived while this call was open and refused its sale: nothing was stored or printed.
    // The lock text replaces the sale (and its "save failed" dialog); OK ends the call on the phone and goes Home (banner).
    // Only this call's own refusal shows here (fix round), and it is cleared after the call has ended and Home is shown.
    // Follow-up (R-W-23): a sale refused because the SR's own Sales Submit stands shows the submit text the same way.
    val lockRefused by kit.lockRefused.collectAsState()
    val submitRefused by kit.submitRefused.collectAsState()
    val saveRefused = when (v.visitUuid) { lockRefused -> DayRefusal.FINAL_SUBMIT; submitRefused -> DayRefusal.SALES_SUBMIT; else -> null }
    if (saveRefused != null) {
        SrRefusalDialog(saveRefused, onOk = { scope.launch { kit.afterSaleRefusal(onDone) } })
        return
    }
    // tso-manual X4a follow-up (R-W-23): a call whose route-day no longer takes its records (the zone's Final Submit, or the
    // SR's own Sales Submit made while the call was open) cannot go on: the matching text at once, or when the rep leaves it
    // (No, back, the close after Review); OK ends it on the phone with no close written and goes Home. Nothing throws.
    var closed by remember(v.visitUuid) { mutableStateOf<DayRefusal?>(null) }
    // Pass 6: a call opened on an EARLIER date (the day rolled over, the server's job final-submitted it) is ended on the phone at once and today's flow follows; the TSO Final Submit
    // text is only for today's route-day, never for the job's close of a past one
    val pastDayCall = day.visitDate(v) < day.businessDate()
    LaunchedEffect(v.visitUuid) {
        val why = kit.openCallRefusal()
        if (why != null && pastDayCall) { kit.endRefusedCall(); onDone() } else closed = why
    }
    // D-AGATE-18: a close that fails to be written keeps the call open and tells the rep (never a crash, never a silent Home)
    var closeFailed by remember(v.visitUuid) { mutableStateOf(false) }
    val leave: (suspend () -> Unit) -> Unit = { close ->
        scope.launch {
            kit.openCallRefusal()?.let { if (pastDayCall) { kit.endRefusedCall(); onDone() } else closed = it } ?: run {
                val ok = try { close(); true } catch (c: kotlinx.coroutines.CancellationException) { throw c } catch (_: Exception) { false }
                if (ok) onDone() else closeFailed = true
            }
        }
    }
    if (closeFailed) {
        com.aktcl.aron.core.ui.aron.AronDialog(
            stringResource(com.aktcl.aron.feature.attendance.R.string.att_close_failed_title), stringResource(com.aktcl.aron.feature.attendance.R.string.att_close_failed_body),
            stringResource(com.aktcl.aron.feature.attendance.R.string.att_gate_ok), onConfirm = { closeFailed = false }, onDismiss = { closeFailed = false },
        )
    }
    closed?.let { why ->
        SrRefusalDialog(why, onOk = { scope.launch { kit.endRefusedCall(); onDone() } })
        return
    }
    var started by rememberSaveable(v.visitUuid) { mutableStateOf(false) }
    val outletRow = day.dayData.collectAsState().value.outlets.firstOrNull { it.outletId == v.outletId }
    val letterRows = com.aktcl.aron.feature.outlet.OutletPicker.rows(day.dayData.collectAsState().value.outlets)
    var history by remember(v.visitUuid) { mutableStateOf<com.aktcl.aron.feature.memo.domain.SaleHistory?>(null) }
    var showTarget by rememberSaveable(v.visitUuid) { mutableStateOf(false) }
    val h = history
    // Pass 6: a row of the bar's retailer list: this call ends as any other leave does, then the picked outlet's call starts in place (the same row keeps the call)
    val switchOutlet: (com.aktcl.aron.feature.outlet.PickerRow) -> Unit = { row ->
        if (row.outlet.outletId != v.outletId) scope.launch {
            kit.openCallRefusal()?.let { closed = it; return@launch }
            val refused = try { kit.closeCall() } catch (c: kotlinx.coroutines.CancellationException) { throw c } catch (_: Exception) { closeFailed = true; return@launch }
            if (refused != null) { closed = refused; return@launch }
            if (!kit.startCall(row.outlet) { closed = it }) onDone()
        }
    }
    // the frame's title is "সেল ডাটা" while that screen is up (the frame is SrApp's)
    LaunchedEffect(h != null) { onSaleData(h != null) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { onSaleData(false) } }
    BackHandler(enabled = h != null) { history = null }
    if (h != null) {
        com.aktcl.aron.feature.memo.ui.SaleDataScreen(
            h, today = day.businessDate(), outletLabel = outletRow?.let { com.aktcl.aron.feature.outlet.OutletPicker.label(it) }, offlineBanner = false,
            skuName = kit::skuName, skuCategory = kit::skuCategoryCode, oldest = kit.historyOldest(),
            loadOlder = { d -> kit.saleHistoryOn(v.outletId, d) },
        )
        return
    }
    if (showTarget) {
        // manual 21 (left): the outlet's campaign target of the bundle, the server's figures as sent with their closed day; this phone's own sales are separate lines
        var load by remember(v.outletId) { mutableStateOf<TargetPopupLoad>(TargetPopupLoad.Loading) }
        LaunchedEffect(v.outletId) {
            load = try { TargetPopupLoad.Done(readOutletTarget(day, v.outletId)) } catch (c: kotlinx.coroutines.CancellationException) { throw c } catch (_: Exception) { TargetPopupLoad.Failed }
        }
        val l = load
        // Apsis 21: the box is in English with Latin digits, whatever the app language, and has only the campaign line and the six figures
        val baseCtx = androidx.compose.ui.platform.LocalContext.current
        val baseConfig = androidx.compose.ui.platform.LocalConfiguration.current
        val enConfig = remember(baseCtx, baseConfig) { android.content.res.Configuration(baseConfig).apply { setLocale(java.util.Locale.ENGLISH) } }
        val enCtx = remember(baseCtx) { baseCtx.createConfigurationContext(enConfig) }
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.ui.platform.LocalContext provides enCtx, androidx.compose.ui.platform.LocalConfiguration provides enConfig, androidx.compose.ui.platform.LocalResources provides enCtx.resources, // v941 phone: the unit word and the month came out Bangla without the resources
        ) {
            com.aktcl.aron.feature.programmes.OutletTargetPopup(
                outletRow?.let { com.aktcl.aron.feature.outlet.OutletPicker.label(it) }.orEmpty(), (l as? TargetPopupLoad.Done)?.data, com.aktcl.aron.rules.UiLocale.EN, onOkay = { showTarget = false },
                offline = !day.isOnline(), onDetails = null,
                loading = l is TargetPopupLoad.Loading, failed = l is TargetPopupLoad.Failed,
            )
        }
    }
    if (!started) {
        val geo by day.visitSession.geo.collectAsState()
        val g = geo
        val start = { kit.callStarted[v.visitUuid] = day.iso(day.currentMs()); started = true }
        // the manual's call start (s8 / 19, D-SR-MAN-S4-01): Sale History and today's target, then "আপনি কি কল শুরু করতে চান?" with হ্যাঁ and না;
        // না keeps the outlet on screen (the visit is not abandoned; the back arrow does that), and the cart bar says "start the call first"
        var startFirst by rememberSaveable(v.visitUuid) { mutableStateOf(false) }
        val q = com.aktcl.aron.feature.outlet.CallQuestion(
            outletLabel = com.aktcl.aron.core.ui.identifierDigits(kit.callOutletLabel(outletRow, v.outletId)),
            onSaleHistory = { scope.launch { history = kit.saleHistory(v.outletId) } },
            onTodayTarget = { showTarget = true },
            onProceedBlocked = { startFirst = true },
            onPoints = onOutletPoints?.let { open -> { open(v.outletId) } }, // the vendor's Points button on the Sales screen (D-OWNER-FOLLOW-APSIS-01)
            collectDrp = onOutletPoints != null, // Apsis 32: DRP applies to an outlet of the programmes (the same flag as the brown dot and the Points button)
            letters = letterRows.let { com.aktcl.aron.feature.outlet.OutletPicker.chips(it) },
            selectedLetter = callChip.ifEmpty { letterRows.firstOrNull { it.outlet.outletId == v.outletId }?.chip.orEmpty() },
            onLetter = { l -> onPickLetter?.invoke(l); leave { kit.closeCall() } },
            dueMtk = outletRow?.openDueMtk,
            outlets = letterRows, selectedOutletId = v.outletId, onPickOutlet = { row -> switchOutlet(row) },
        )
        if (g == null) {
            // restored after a relaunch: no fix on the phone to show, so no distance panel; the same question
            VisitCheckContent(
                VisitUiState.Open(v), onRefresh = {}, onForceSale = {}, onRetry = {}, onMap = null, onStartCall = start, onNoSale = noSaleAction,
                onBack = { leave { kit.closeCall() } }, callQuestion = q,
            )
        } else {
            // the confirm step (D-MAP-02): distance, radius, verdict and the lite map from the fix the visit already took
            val context = androidx.compose.ui.platform.LocalContext.current
            val mapSlot = rememberOutletMapSlot(day.isOnline())
            VisitCheckContent(
                VisitUiState.Open(v), onRefresh = {}, onForceSale = {}, onRetry = {},
                onMap = null, // Apsis 19: no Maps link on the call screen
                onStartCall = start, onNoSale = noSaleAction, geo = g, mapSlot = mapSlot, geoPanel = true,
                onBack = { leave { kit.closeCall() } }, callQuestion = q,
            )
        }
        if (startFirst) com.aktcl.aron.feature.outlet.StartCallFirstDialog(onOk = { startFirst = false })
        return
    }
    // D-OWNER-FOLLOW-APSIS-01: the outlet photo on every call when cfg.sale.call_photo_required (null = not read yet). A call that already holds its photo or its reasoned skip (Room) goes on.
    var photoDone by rememberSaveable(v.visitUuid) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(v.visitUuid) { if (photoDone == null) photoDone = !kit.callPhotoRequired() || kit.callPhotoDecided(v.visitUuid) }
    if (photoDone == null) return
    if (photoDone == false) {
        val capture = remember(v.visitUuid) { day.newCapture("outlet_call") }
        val cs by capture.state.collectAsState()
        com.aktcl.aron.feature.outlet.CallPhotoStep(
            cs, onShutter = { scope.launch { capture.shutter() } },
            onContinue = { scope.launch { try { kit.saveCallPhoto(v.visitUuid, cs.photo?.photoUuid, null); photoDone = true } catch (c: kotlinx.coroutines.CancellationException) { throw c } catch (e: Exception) { android.util.Log.w("AronVisit", "call photo save failed: type=" + e.javaClass.simpleName, e) /* stays on the step: the rep taps Continue again or skips */ } } },
            onSkip = null, // Apsis 20: no skip link
            onCancel = { kit.callStarted.remove(v.visitUuid); started = false }, // a camera that fails or is denied: a plain error dialog, then the call screen again
        )
        return
    }
    // AV, then KV, then the POSM survey, then the sale (F-SR-020/021); every item reads local data and a missing one is skipped.
    var contentDone by rememberSaveable(v.visitUuid) { mutableStateOf(false) }
    if (!contentDone) {
        // X4a fix round (R-W-23): a survey Save the route-day refused shows the matching text; OK ends the call, as at entry
        CallContentHost(day, v.visitUuid, v.outletId, onRefused = { closed = it }, onBarTitle = onSaleBarTitle) { onSaleBarTitle(SaleBarTitle.SALE); contentDone = true }
        return
    }
    val vm = viewModel(key = "sale-" + v.visitUuid) { kit.newSaleViewModel() }
    LaunchedEffect(v.visitUuid) { kit.prepare(); vm.start(kit.saleVisit(v)) }
    // the quantity popup's আগের দিন and SDLW: this outlet's sales already on the phone (eight local days, SDLW is seven back), filled by the bundle's `outlet_sku_stats` of today, which also gives the ADS (M-11; N/A only for an outlet with no history)
    var skuStats by remember(v.visitUuid) { mutableStateOf<Map<Long, com.aktcl.aron.feature.sale.domain.SkuStats>>(emptyMap()) }
    LaunchedEffect(v.visitUuid) { skuStats = kit.skuStats(v.outletId) }
    val outlet = day.dayData.collectAsState().value.outlets.firstOrNull { it.outletId == v.outletId }
    val route = day.dayData.collectAsState().value.route
    // the bar title follows the sale's stage (manuals 25, 26, 33); the frame is the host's, so the stage is reported up
    var qcStage by remember(v.visitUuid) { mutableStateOf(com.aktcl.aron.feature.sale.ui.SaleStage.Entry) }
    var qcEntryOpen by remember(v.visitUuid) { mutableStateOf(false) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { onSaleBarTitle(SaleBarTitle.SALE) } }
    Column(Modifier.fillMaxSize()) {
        // the outlet stays on screen from quantity entry to the commit-and-print tap (parity audit E1/R1): as the retailer pill on the list
        // and as the three header lines of the review (outlet and code, route, cluster)
        SaleRoute(
            vm, day.printerManager, kit::skuName, modifier = Modifier.weight(1f),
            zeroSaleReasonPicker = false, quantityPopup = true, skuStats = skuStats, vendorQc = true, onOpenStock = onOpenStock, // the open call stays open: Home's Sale tile returns to it, the draft is kept
            onStage = { stage -> qcStage = stage; onSaleBarTitle(saleBarTitle(stage, qcEntryOpen)) },
            onQcEntryPage = { open -> qcEntryOpen = open; onSaleBarTitle(saleBarTitle(qcStage, open)) },
            retailerLabel = outlet?.let { com.aktcl.aron.core.ui.identifierDigits(com.aktcl.aron.feature.outlet.OutletPicker.label(it)) },
            srListHeader = outlet?.let { o -> {
                // Apsis 20, 22: the same header as the call question (outlet bar, letter bar, history / target / points), scrolling with the list
                com.aktcl.aron.feature.outlet.SrOutletHeaderView(
                    com.aktcl.aron.feature.outlet.SrOutletHeader(
                        label = com.aktcl.aron.core.ui.identifierDigits(com.aktcl.aron.feature.outlet.OutletPicker.label(o)),
                        letters = com.aktcl.aron.feature.outlet.OutletPicker.chips(letterRows), onLetter = { l -> onPickLetter?.invoke(l); leave { kit.closeCall() } },
                        onHistory = { scope.launch { history = kit.saleHistory(v.outletId) } },
                        onPoints = onOutletPoints?.let { open -> { open(v.outletId) } },
                        selectedLetter = callChip.ifEmpty { letterRows.firstOrNull { it.outlet.outletId == v.outletId }?.chip.orEmpty() }, dueMtk = o.openDueMtk, onTarget = { showTarget = true },
                        outlets = letterRows, selectedOutletId = v.outletId,
                        onPickOutlet = { row -> switchOutlet(row) },
                    ),
                )
            } },
            outletLines = listOfNotNull(
                outlet?.let { com.aktcl.aron.core.ui.identifierDigits(com.aktcl.aron.feature.outlet.OutletPicker.label(it)) }, // Apsis 24: Name (code-mobile-cluster)
                route?.name?.let { stringResource(R.string.sr_review_route, it) },
                outlet?.clusterName?.let { stringResource(R.string.sr_review_cluster, it) },
            ),
            onFinished = {
                // D-AGATE-18 (B1): the same classification as every other way a call ends, from what the call holds
                leave { kit.closeCall() }
            },
        )
        if (noSaleOn) AronSecondaryButton(stringResource(R.string.sr_no_sale), onNoSale, Modifier.fillMaxWidth().padding(AronTokens.Space.L))
    }
}

/**
 * The no-sale outcomes of F-SR-057; each writes the visit's one `visit_close`. tso-manual X4a follow-up (R-W-23): when the
 * call's route-day no longer takes the close (the Final Submit lock, or the SR's own Sales Submit), the matching text shows
 * and OK ends the call on the phone with no close written; nothing throws.
 */
@Composable
fun NoSaleHost(day: SrDay, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var refused by remember { mutableStateOf<DayRefusal?>(null) }
    // D-AGATE-19 (step-5 low 2): a close that cannot be written (a persistent write error) keeps the call and shows the existing error state, never a crash; a refusal that lands during the write says the call ended
    var failed by remember { mutableStateOf(false) }
    var ended by remember { mutableStateOf<DayRefusal?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        outcomeRows.forEach { (code, label) ->
            AronListRow(stringResource(label), onClick = {
                scope.launch {
                    try {
                        val early = day.sale.openCallRefusal()
                        if (early != null) refused = early else day.sale.closeVisit(code)?.let { ended = it } ?: onDone()
                    } catch (c: kotlinx.coroutines.CancellationException) { throw c } catch (_: Exception) { failed = true }
                }
            })
        }
    }
    refused?.let { SrRefusalDialog(it, onOk = { scope.launch { day.sale.endRefusedCall(); onDone() } }) }
    ended?.let { SrCallEndedDialog(it, onOk = { ended = null; onDone() }) }
    if (failed) {
        com.aktcl.aron.core.ui.aron.AronDialog(
            stringResource(com.aktcl.aron.feature.attendance.R.string.att_close_failed_title), stringResource(com.aktcl.aron.feature.attendance.R.string.att_close_failed_body),
            stringResource(com.aktcl.aron.feature.attendance.R.string.att_gate_ok), onConfirm = { failed = false }, onDismiss = { failed = false },
        )
    }
}

/** The reason for skipping [outlet] from the list (`visit_skip`, F-SR-057): the same outcome list, no fix, not a visit. */
@Composable
fun SkipHost(day: SrDay, outlet: com.aktcl.aron.core.database.entity.OutletEntity, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    // tso-manual X4a: the skip was refused by the Final Submit lock; follow-up (R-W-23, ask 4): or by the SR's own Sales Submit
    var refused by remember { mutableStateOf<DayRefusal?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        androidx.compose.material3.Text(outlet.name, style = androidx.compose.material3.MaterialTheme.typography.titleLarge, modifier = Modifier.padding(AronTokens.Space.L))
        outcomeRows.forEach { (code, label) -> AronListRow(stringResource(label), onClick = { scope.launch { if (day.sale.skipOutlet(outlet, code) { refused = it }) onDone() } }) }
    }
    refused?.let { SrRefusalDialog(it, onOk = onDone) }
}

private val outcomeRows = listOf(
    VisitOutcomeCode.CLOSED to R.string.sr_outcome_closed, VisitOutcomeCode.OWNER_ABSENT to R.string.sr_outcome_owner_absent,
    VisitOutcomeCode.REFUSED to R.string.sr_outcome_refused, VisitOutcomeCode.COMPETITOR_EXCLUSIVE to R.string.sr_outcome_competitor,
    VisitOutcomeCode.NOT_REACHED to R.string.sr_outcome_not_reached,
)

/** Memo menu, detail with Print, Edit and Mark paid, and the outlet's sale history (F-SR-030/031/032/054). */
@Composable
fun MemoHost(day: SrDay, sunlight: Boolean, onSunlight: (Boolean) -> Unit, onEdit: (String) -> Unit, onSaleData: (Boolean) -> Unit = {}) {
    val kit = day.sale
    val vm = viewModel(key = "memo-" + day.userId) { kit.newMemoViewModel() }
    val st by vm.state.collectAsState()
    val scope = rememberCoroutineScope()
    // SRM-B-09/11: the outlet as the sale picker names it: name (code-phone-cluster), digits per language
    val outlets = day.dayData.collectAsState().value.outlets
    val labels = outlets.associate { it.outletId to com.aktcl.aron.core.ui.identifierDigits(com.aktcl.aron.feature.outlet.OutletPicker.label(it)) }
    val outletLabel: (Long) -> String = { id -> labels[id] ?: kit.outletName(id) }
    LaunchedEffect(Unit) { kit.prepare(); vm.refresh() }
    // tso-manual X4a (R-W-11): the push day_final_submitted pulls the delta; Mark Paid and Edit follow the lock while on screen
    var pulls by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) { com.aktcl.aron.core.sync.push.PushRuntime.pulled.collect { pulls++; vm.refresh() } }
    BackHandler(enabled = st.selected != null) { vm.open("") }
    // the open memo scrolls inside itself (its Print and Edit dock at the bottom, Apsis 36); the shop menu and the loading page scroll here
    val memoOpen = st.selected != null
    Column(Modifier.fillMaxSize().then(if (memoOpen) Modifier else Modifier.verticalScroll(rememberScrollState()))) {
        val sel = st.selected
        when {
            !st.loaded -> com.aktcl.aron.core.ui.aron.AronLoadingScreen()
            // Apsis 36: the Memo menu is the shop dropdown and the letter bar alone; choosing a shop opens its memo at once
            sel == null -> com.aktcl.aron.feature.memo.ui.VendorMemoSelectScreen(
                st.rows.map { MemoSwitchOption(it.memoUuid, outletLabel(it.outletId), st.remainingByMemo[it.memoUuid] ?: it.dueMtk, it.totalMtk) }, onSelect = { vm.open(it) },
            )
            else -> {
                // an edit is a new memo: on a route-day closed by Final Submit it is disabled with the lock text (Print stays);
                // checked again on every applied push pull (fix round), not only when Mark Paid's own check changes;
                // follow-up (R-W-23): after the SR's own Sales Submit it is disabled with the submit text
                var editRefused by remember(sel.memo.memoUuid) { mutableStateOf<DayRefusal?>(null) }
                LaunchedEffect(sel.memo.memoUuid, st.dayLocked, pulls) { editRefused = kit.editRefusal(sel.memo.memoUuid) }
                MemoDetailView(
                    sel, st.canMarkPaid, st.remainingDueMtk, kit::skuName, onPrint = vm::reprint, onEdit = { onEdit(sel.memo.memoUuid) }, onMarkPaid = vm::markPaid, skuCategory = kit::skuCategoryCode,
                    // SRM-B-11/19/10/12/14/20: the outlet heads the memo, the due box is the dashed one with the button beside the sentence,
                    // the selector and letter bar, the category quantities, the banner with Print and Edit in a row, the "marked as paid" modal
                    outletName = outletLabel(sel.memo.outletId), dashedDueBox = true, dueSideBySide = true, subtotalQuantities = true, letterFilter = true,
                    switcher = MemoSwitcher(
                        st.rows.map { MemoSwitchOption(it.memoUuid, outletLabel(it.outletId), st.remainingByMemo[it.memoUuid] ?: it.dueMtk, it.totalMtk) }, sel.memo.memoUuid, onSelect = { vm.open(it) },
                    ),
                    buttonsInRow = true,
                    paidDialog = st.paidDone, onPaidDialogOk = vm::dismissPaidDone, vendorLayout = true, // P-SR2: manuals 36, 38
                    editDisabledReason = when (editRefused) {
                        DayRefusal.FINAL_SUBMIT -> stringResource(R.string.sr_lock_body)
                        DayRefusal.SALES_SUBMIT -> stringResource(com.aktcl.aron.feature.dayclose.R.string.submit_blocked_done)
                        null -> null
                    },
                )
                ReprintDialogs(vm)
            }
        }
    }
    // tso-manual X4a: a Mark Paid the lock refused (nothing stored); fix round: or the day's Sales Submit refused it
    if (st.lockRefused) SrDayLockDialog(onOk = vm::dismissLockRefusal)
    if (st.submitRefused) SrMarkPaidSubmittedDialog(onOk = vm::dismissLockRefusal)
}

/**
 * tso-manual X4a (fix round): a Mark Paid refused because today's sales are already submitted (the button was drawn before
 * the submit landed): "Mark paid" and the Sales Submit screen's own "already submitted" words, bn and en; nothing was stored.
 */
@Composable
fun SrMarkPaidSubmittedDialog(onOk: () -> Unit) {
    com.aktcl.aron.core.ui.aron.AronDialog(
        stringResource(com.aktcl.aron.feature.memo.R.string.memo_mark_paid), stringResource(com.aktcl.aron.feature.dayclose.R.string.submit_blocked_done),
        stringResource(R.string.sr_ok), onConfirm = onOk, onDismiss = onOk,
    )
}

/** Sales Summary with its printed copy (F-SR-036); the print needs no connection and never blocks anything. */
@Composable
fun SummaryHost(day: SrDay, sunlight: Boolean, onSunlight: (Boolean) -> Unit) {
    val kit = day.sale
    var bundle by remember { mutableStateOf<SummaryBundle?>(null) }
    val attempt by day.summaryAttempt.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) { bundle = kit.summary() }
    val b = bundle
    if (b == null) com.aktcl.aron.core.ui.aron.AronLoadingScreen() else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        // SRM-B-22: the category rows in the app language, never the raw codes
        // the vendor's category order is a display choice of the SR screen only; the bundle (and so the print) keeps the original order
        SummaryScreen(com.aktcl.aron.feature.memo.domain.DaySummaryCalculator.inCategoryOrder(b.summary), kit::skuName, onPrint = { day.printSummary(b) }, categoryLabel = { com.aktcl.aron.feature.memo.ui.MemoCategories.label(context, it).ifBlank { it } })
    }
    com.aktcl.aron.core.printing.ui.PrintAttemptDialogs(
        attempt, onAnswer = day::answerSummaryPrint, onClose = day::closeSummaryAttempt,
    )
}

/** Sales Submit with the reconciliation table and the Sync data button (F-SR-034/035). */
@Composable
fun SubmitHost(day: SrDay, onSupport: (() -> Unit)? = null) {
    val vm = viewModel(key = "submit-" + day.userId) { day.sale.newSubmitViewModel() }
    val st by vm.state.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) { vm.beginVisit(); vm.refresh() }
    com.aktcl.aron.feature.dayclose.FollowSubmitState(day.database, day.submitDigests) { vm.refresh() }
    val recordLabels = mapOf(
        "visit" to stringResource(R.string.sr_rec_visit), "memo" to stringResource(R.string.sr_rec_memo), "stock_movement" to stringResource(R.string.sr_rec_stock_movement),
        "qc_line" to stringResource(R.string.sr_rec_qc_line), "memo_discount" to stringResource(R.string.sr_rec_memo_discount), "visit_close" to stringResource(R.string.sr_rec_visit_close),
        "due_collection" to stringResource(R.string.sr_rec_due_collection), "attendance_event" to stringResource(R.string.sr_rec_attendance_event), "visit_skip" to stringResource(R.string.sr_rec_visit_skip),
    )
    SalesSubmitScreen(
        online = st.online, counts = st.counts, gate = st.gate, progress = st.progress, typeLabel = { recordLabels[it] ?: it },
        onSync = vm::sync, onSubmit = vm::submit, syncing = st.syncing,
        seen = st.seen, rejectedReadFailed = st.rejectedReadFailed, onMarkUnseen = vm::markUnseen, onSupport = onSupport, refusedNotShown = st.refusedNotShown, onShowMore = vm::showMoreRefused,  onRetryRead = vm::refresh, onMarkSeen = vm::markSeen, onMarkAllSeen = vm::markAllSeen, onSendAgain = vm::sendAgain, outbox = st.outbox, // D-AGATE-04
        rejected = st.rejected, dismissed = st.dismissed, serverKnown = st.serverKnown, today = day.businessDate(), // D-NIGHT-DAYCLOSE-01
        business = st.business, serverBusiness = st.serverBusiness, categoryLabel = { com.aktcl.aron.feature.memo.ui.MemoCategories.label(context, it).ifBlank { it } },
        requireSyncFirst = true, syncedThisVisit = st.syncedThisVisit, // D68: grey until Sync data ran in this visit
        vendorDialogs = true, srDuesInDialog = true, checkoutHint = true, // SRM-B-27/29: the manual's dues modal and the success modal over the table (shots 40, 41)
    )
}

/** The outlet line of the journey: the picker's own `name (code-phone-cluster)` (one copy of the format); the screen localizes the digits. */
internal fun journeyOutletLine(o: OutletEntity?, outletId: Long): String = o?.let { com.aktcl.aron.feature.outlet.OutletPicker.label(it) } ?: "#$outletId"

/** The Sales Journey: today's calls in time order from the device's own rows, offline (SRM-B-82 to 85). */
@Composable
fun JourneyHost(day: SrDay, locale: com.aktcl.aron.rules.UiLocale) {
    // a failed read is an error with a retry, never a crash (rememberAsyncLoad rethrows a cancellation and catches the rest)
    val load = com.aktcl.aron.core.ui.aron.rememberAsyncLoad {
        day.sale.journeyCalls().map { (row, o) -> com.aktcl.aron.feature.memo.ui.SalesJourneyCall(row, journeyOutletLine(o, row.input.outletId)) }
    }
    com.aktcl.aron.core.ui.aron.AronLoaded(load, stringResource(R.string.sr_journey_load_failed), stringResource(com.aktcl.aron.feature.home.R.string.fb_retry)) { calls ->
        com.aktcl.aron.feature.memo.ui.SalesJourneyScreen(calls, locale)
    }
}

/** What the SR frame's bar says while the sale flow is up: "বিক্রয়" by default, then "QC", "QC এন্ট্রি" or "স্লাইড" (R1). */
enum class SaleBarTitle { SALE, REVIEW, QC, QC_ENTRY, SLIDE, KV, AV, SURVEY }

internal fun saleBarTitle(stage: com.aktcl.aron.feature.sale.ui.SaleStage, qcEntryOpen: Boolean): SaleBarTitle = when {
    stage == com.aktcl.aron.feature.sale.ui.SaleStage.Slide -> SaleBarTitle.SLIDE
    stage == com.aktcl.aron.feature.sale.ui.SaleStage.Qc -> if (qcEntryOpen) SaleBarTitle.QC_ENTRY else SaleBarTitle.QC
    // manual 24: the review page is titled "নিরীক্ষণ" (the partial-payment box over it keeps that title)
    stage == com.aktcl.aron.feature.sale.ui.SaleStage.Review || stage == com.aktcl.aron.feature.sale.ui.SaleStage.Credit -> SaleBarTitle.REVIEW
    else -> SaleBarTitle.SALE
}

/**
 * The KPI tile's page. Lead ruling 2026-11-13 (owner question R2): the tile opens the vendor's KPI Dashboard (manual 60), not the
 * plain strip, and "See all brands" opens Brand wise KPI (manual 61). Everything the strip computed — outlets visited, the strike
 * rate, non-visit, no-sale, and issue and current stock per category — is carried into the dashboard for real; the programme
 * figures say "later". The two money cards of F-SR-069 stay under it, so no figure the rep had has been taken away.
 */
@Composable
fun KpiHost(day: SrDay, onSeeAllBrands: () -> Unit) {
    var data by remember { mutableStateOf<Pair<com.aktcl.aron.feature.memo.domain.KpiStrip, com.aktcl.aron.feature.memo.domain.HomeMoney>?>(null) }
    LaunchedEffect(Unit) { data = day.sale.kpi() }
    val cats = mapOf(
        "cigarette" to stringResource(R.string.sr_cat_cigarette), "bidi" to stringResource(R.string.sr_cat_bidi),
        "lighter" to stringResource(R.string.sr_cat_lighter), "match" to stringResource(R.string.sr_cat_match),
    )
    val units = listOf("packet", "box", "dozen", "stick", "piece").associateWith { com.aktcl.aron.core.ui.entryUnitLabel(it) }
    val month = remember(day) { srKpiMonth(day.businessDate()) }
    val loaded = data
    if (loaded == null) com.aktcl.aron.core.ui.aron.AronLoadingScreen() else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        val (strip, money) = loaded
        com.aktcl.aron.feature.memo.ui.KpiDashboardContent(
            strip, month, categoryLabel = { cats[it] ?: it }, unitLabel = { units[it] ?: it }, onSeeAllBrands = onSeeAllBrands,
        )
        MoneyCardsView(money, categoryLabel = { cats[it] ?: it })
    }
}

/** The dashboard's month line from the Dhaka business date: the month as written, the day of the month and the days it has. */
internal fun srKpiMonth(businessDate: String): com.aktcl.aron.feature.memo.ui.KpiMonth? = runCatching {
    val d = java.time.LocalDate.parse(businessDate)
    com.aktcl.aron.feature.memo.ui.KpiMonth(
        d.month.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH) + " " + d.year,
        d.dayOfMonth, d.lengthOfMonth(),
    )
}.getOrNull()

/** Sale edit (F-SR-033): the gate and a fresh fix first, then the reason, then the pre-filled sale route; Print supersedes the memo. */
@Composable
fun EditHost(day: SrDay, memoUuid: String, sunlight: Boolean, onSunlight: (Boolean) -> Unit, onDone: () -> Unit) {
    val kit = day.sale
    var denied by remember(memoUuid) { mutableStateOf<EditDenied?>(null) }
    var checked by remember(memoUuid) { mutableStateOf(false) }
    var reason by remember(memoUuid) { mutableStateOf<EditReason?>(null) }
    var ready by remember(memoUuid) { mutableStateOf(false) }
    // the visit's sale is QC-locked: the edit does not open and the rep is told why (never a silent return)
    var editLocked by remember(memoUuid) { mutableStateOf(false) }
    // tso-manual X4a (R-W-11): an edit on a route-day closed by Final Submit is not started (no fix is taken) and says why;
    // one the lock refuses at the save shows the same text, nothing stored or printed. Follow-up (R-W-23): the same with the
    // submit text after the SR's own Sales Submit.
    var startRefused by remember(memoUuid) { mutableStateOf<DayRefusal?>(null) }
    val lockRefused by kit.lockRefused.collectAsState()
    val submitRefused by kit.submitRefused.collectAsState()
    LaunchedEffect(memoUuid) { kit.prepare(); val why = kit.editRefusal(memoUuid); if (why != null) startRefused = why else denied = kit.prepareEdit(memoUuid); checked = true }
    // only this edit's own refusal (fix round); cleared after leaving, so the edit's "save failed" never shows in between
    val refused = startRefused ?: when (memoUuid) { lockRefused -> DayRefusal.FINAL_SUBMIT; submitRefused -> DayRefusal.SALES_SUBMIT; else -> null }
    if (refused != null) {
        SrRefusalDialog(refused, onOk = { onDone(); kit.clearLockRefusal() })
        return
    }
    val r = reason
    when {
        !checked -> com.aktcl.aron.core.ui.aron.AronLoadingScreen(label = stringResource(R.string.sr_edit_checking))
        denied != null -> EditReasonScreen(denied, onReason = { reason = it }, reasons = EditReason.manual)
        // SRM-B-16 (shot 37): the reason is a modal with the dropdown, বাতিল and জমা দিন; জমা দিন starts the edit
        r == null -> { Box(Modifier.fillMaxSize()); EditReasonDialog(onSubmit = { reason = it }, onCancel = onDone) }
        else -> {
            LaunchedEffect(r) { if (kit.beginEdit(memoUuid, r)) ready = true else editLocked = true }
            if (editLocked) com.aktcl.aron.core.ui.aron.AronDialog(
                stringResource(com.aktcl.aron.feature.sale.R.string.qc_title), stringResource(com.aktcl.aron.feature.sale.R.string.qc_locked),
                stringResource(android.R.string.ok), onConfirm = { onDone() }, onDismiss = { onDone() },
            )
            if (ready) {
                val vm = viewModel(key = "edit-" + memoUuid) { kit.newSaleViewModel() }
                // SRM-B-18: the outlet, route and cluster lines of a normal sale
                val data = day.dayData.collectAsState().value
                val editOutlet = data.outlets.firstOrNull { it.outletId == vm.state.collectAsState().value.draft?.outletId }
                Column(Modifier.fillMaxSize()) {
                    SaleRoute(
                        vm, day.printerManager, kit::skuName, modifier = Modifier.weight(1f),
                        retailerLabel = editOutlet?.let { com.aktcl.aron.core.ui.identifierDigits(com.aktcl.aron.feature.outlet.OutletPicker.label(it)) },
                        outletLines = listOfNotNull(
                            editOutlet?.let { com.aktcl.aron.core.ui.identifierDigits(com.aktcl.aron.feature.outlet.OutletPicker.label(it)) },
                            data.route?.name?.let { stringResource(R.string.sr_review_route, it) },
                            editOutlet?.clusterName?.let { stringResource(R.string.sr_review_cluster, it) },
                        ),
                        onFinished = { onDone() },
                    )
                }
            }
        }
    }
}


/** What the outlet target pop-up has read so far: loading, the campaigns (null: none for the outlet) or a failed read. */
private sealed interface TargetPopupLoad {
    data object Loading : TargetPopupLoad
    data object Failed : TargetPopupLoad
    data class Done(val data: com.aktcl.aron.feature.programmes.OutletTargetData?) : TargetPopupLoad
}
