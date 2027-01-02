package com.aktcl.aron.sr

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.produceState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.aktcl.aron.core.ui.R as CoreR
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import com.aktcl.aron.contract.SyncTrigger
import com.aktcl.aron.core.common.AppLanguage
import com.aktcl.aron.core.database.entity.OutletEntity
import com.aktcl.aron.core.printing.bt.PrinterManager
import com.aktcl.aron.core.printing.ui.HoldPrinter
import com.aktcl.aron.core.printing.ui.PrinterIndicator
import com.aktcl.aron.core.printing.ui.PrinterDiagnosticsScreen
import com.aktcl.aron.core.printing.ui.PrinterPickerDialog
import com.aktcl.aron.core.ui.aron.AronPrinterBadge
import com.aktcl.aron.core.ui.aron.AronScaffold as ParityScaffold
import com.aktcl.aron.core.ui.aron.AronTopBar as ParityTopBar
import com.aktcl.aron.core.system.permission.AndroidPermissions
import com.aktcl.aron.core.system.permission.GatedFeature
import com.aktcl.aron.core.system.permission.PermissionGate
import com.aktcl.aron.core.system.permission.PermissionPolicy
import com.aktcl.aron.core.ui.AronIcons
import com.aktcl.aron.core.ui.AronListRow
import com.aktcl.aron.core.ui.AronPrimaryButton
import com.aktcl.aron.core.ui.AronScreen
import com.aktcl.aron.core.ui.AronScreenTransition
import com.aktcl.aron.core.ui.AronSecondaryButton
import com.aktcl.aron.core.ui.AronStatusChip
import com.aktcl.aron.core.ui.AronTextButton
import com.aktcl.aron.core.ui.AronTokens
import com.aktcl.aron.core.ui.ChipForm
import com.aktcl.aron.core.ui.LocalAppLanguage
import com.aktcl.aron.core.ui.LocalAronColors
import com.aktcl.aron.core.ui.SyncChipState
import com.aktcl.aron.core.ui.localizedNumber
import com.aktcl.aron.feature.attendance.AttendanceContent
import com.aktcl.aron.feature.attendance.AttendanceState
import com.aktcl.aron.feature.home.AppPermission
import com.aktcl.aron.feature.home.BundleFreshness
import com.aktcl.aron.feature.home.DeviceHealth
import com.aktcl.aron.feature.home.FirstBundleState
import com.aktcl.aron.feature.home.HomeContent
import com.aktcl.aron.feature.home.HomeDayModel
import com.aktcl.aron.feature.home.HomeModel
import com.aktcl.aron.feature.home.ComingSoonContent
import com.aktcl.aron.feature.home.HomeTile
import com.aktcl.aron.feature.home.HomeTiles
import com.aktcl.aron.feature.home.HomeUser
import com.aktcl.aron.feature.home.PermissionOnboardingContent
import com.aktcl.aron.feature.home.DataUpdateContent
import com.aktcl.aron.feature.home.DataUpdatePhase
import com.aktcl.aron.feature.home.PlannedRoute
import com.aktcl.aron.feature.home.RouteKind
import com.aktcl.aron.feature.home.RoutePicker
import com.aktcl.aron.feature.home.RoutePickerContent
import com.aktcl.aron.feature.home.SettingsContent
import com.aktcl.aron.core.sync.BundleOutcome
import kotlinx.coroutines.flow.first
import com.aktcl.aron.feature.outlet.R as OutR
import com.aktcl.aron.feature.outlet.srRequestTitle
import com.aktcl.aron.feature.outlet.SrOutletRequestContent
import com.aktcl.aron.feature.outlet.SrClusters
import com.aktcl.aron.feature.outlet.PendingCluster
import com.aktcl.aron.feature.outlet.ClusterNameError
import com.aktcl.aron.feature.outlet.ClustersContent
import com.aktcl.aron.feature.outlet.ForceReason
import com.aktcl.aron.feature.outlet.ForceSaleContent
import com.aktcl.aron.feature.outlet.ForceSaleMissing
import com.aktcl.aron.feature.outlet.ForceSaleResult
import com.aktcl.aron.feature.outlet.OutletMenuContent
import com.aktcl.aron.feature.outlet.OutletPicker
import com.aktcl.aron.feature.outlet.OutletPickerContent
import com.aktcl.aron.feature.outlet.OutletRequestContent
import com.aktcl.aron.feature.outlet.OutletRequestForm
import com.aktcl.aron.feature.outlet.OutletRequestKind
import com.aktcl.aron.feature.outlet.RequestError
import com.aktcl.aron.feature.outlet.RequestValidation
import com.aktcl.aron.feature.outlet.VisitCheckContent
import com.aktcl.aron.feature.outlet.VisitUiState
import com.aktcl.aron.feature.stock.StockContent
import com.aktcl.aron.feature.stock.StockMessage
import com.aktcl.aron.feature.tasks.TaskContent
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.aktcl.aron.feature.home.R as HomeR

/** The screens that write operational records: closed ("check in first") without an open check-in. Reading screens, Sales Submit, Settings, Support and printer diagnostics stay open. */
// D-LEAD-PREREQ-04 (step 3 S7): the reading screens (the outlet menu and the rep's own request list) stay open before check-in; what they write is refused by the write layer with its own words
internal val SR_CHECKIN_GATED = setOf(SrScreen.STOCK, SrScreen.PICKER, SrScreen.VISIT, SrScreen.FORCE, SrScreen.NO_SALE, SrScreen.SKIP, SrScreen.EDIT, SrScreen.REQUEST_FORM, SrScreen.CLUSTERS,
    // lane android-sr-programmes: every write of the programme screens is gated; viewing targets, points and the Loyalty and Astha menus stays open before check-in
    SrScreen.LOYALTY_REDEEM, SrScreen.ASTHA_GIFT, SrScreen.PHOTO_ASTHA, SrScreen.PHOTO_CAMPAIGN)

/** The call screens, where an already open call can still be closed (that close is exempt from the gate). */
internal val SR_CALL_SCREENS = setOf(SrScreen.VISIT, SrScreen.FORCE, SrScreen.NO_SALE)

enum class SrScreen { PERMISSIONS, ROUTE_PICK, HOME, ATTENDANCE, STOCK, PICKER, VISIT, FORCE, TASKS, SETTINGS, PRINTER_DIAG, OUTLET_MENU, OWN_REQUESTS, REQUEST_FORM, NO_SALE, SKIP, MEMO, EDIT, SUMMARY, SUBMIT, JOURNEY, KPI, TUTORIAL, COMING_SOON, CLUSTERS, ASTHA_MENU, ASTHA_TARGET, LOYALTY_MENU, LOYALTY_POINTS, LOYALTY_REDEEM, ASTHA_GIFT, PHOTO_MENU, PHOTO_ASTHA, PHOTO_CAMPAIGN, SKU_TARGET, KPI_BRANDS, STAR, OUTLET_TARGET }

/** The screen tree of the SR app: Back and the top bar's back button follow the same parent mapping; depth drives the transition direction. */
object SrNav {
    fun parent(s: SrScreen): SrScreen = when (s) {
        SrScreen.FORCE, SrScreen.NO_SALE, SrScreen.OUTLET_TARGET -> SrScreen.VISIT
        SrScreen.PRINTER_DIAG -> SrScreen.SETTINGS
        SrScreen.OWN_REQUESTS, SrScreen.REQUEST_FORM, SrScreen.CLUSTERS -> SrScreen.OUTLET_MENU
        SrScreen.SKIP -> SrScreen.PICKER
        SrScreen.ASTHA_TARGET, SrScreen.ASTHA_GIFT -> SrScreen.ASTHA_MENU
        SrScreen.KPI_BRANDS -> SrScreen.KPI
        SrScreen.PHOTO_ASTHA, SrScreen.PHOTO_CAMPAIGN -> SrScreen.PHOTO_MENU
        SrScreen.LOYALTY_POINTS, SrScreen.LOYALTY_REDEEM -> SrScreen.LOYALTY_MENU
        SrScreen.EDIT -> SrScreen.MEMO
        else -> SrScreen.HOME
    }

    /** Home, the first-run permissions and the route choice are roots: no back, no parent. */
    fun isRoot(s: SrScreen): Boolean = s == SrScreen.HOME || s == SrScreen.PERMISSIONS || s == SrScreen.ROUTE_PICK

    fun depth(s: SrScreen): Int = if (isRoot(s)) 0 else 1 + depth(parent(s))

    /** Going deeper is a forward navigation (8 dp from the end); anything else is a back (from the start). */
    fun forward(from: SrScreen, to: SrScreen): Boolean = depth(to) > depth(from)
}

/**
 * The frame of every SR screen but Home (screens-sr s0): the glass top bar with the title, the back button (it dispatches
 * the system Back, see [rememberSystemBack], so a feature's own `BackHandler` wins exactly as it does for the gesture),
 * the printer icon where printing exists and the status chip; the printer banner under the bar; the feature content
 * below. The chip keeps its compact form beside the printer icon and drops to the dot from font scale 1.3.
 */
@Composable
fun SrFrame(
    title: String,
    onBack: (() -> Unit)?,
    sync: SyncChipState?,
    onSync: (() -> Unit)?,
    modifier: Modifier = Modifier,
    printer: PrinterManager? = null,
    /** Ask the nearby-devices permission and toast "printer connected" from this frame: Stock and the sale's VISIT frame ([printerAssistFor]); `SaleRoute` does not ask (one holder per screen). */
    printerAssist: Boolean = false,
    /** The drawable of the screen's tile art (`R.drawable.aron_art_*` of core-ui), shown beside the title. */
    icon: Int? = null,
    subtitle: String? = null,
    bottomBar: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    // the printer-connected bar (manual 17): PrinterBarHost provides the flag the toast sets and draws the bar over the whole frame (no touch taken)
    com.aktcl.aron.core.printing.ui.PrinterBarHost(modifier) {
    if (printer != null) HoldPrinter(printer, assist = printerAssist)
    val back = stringResource(com.aktcl.aron.core.ui.R.string.core_ui_back)
    // the gradient bar of the reference: back chevron, the screen's tile art and the white title; the printer state hangs on the bar's bottom edge
    ParityScaffold(
        modifier = Modifier,
        topBar = {
            ParityTopBar(
                title = title, icon = icon?.let { painterResource(it) }, onBack = onBack, backLabel = back,
                hanging = if (printer != null) ({ SrPrinterBadge(printer) }) else null,
            )
        },
    ) {
        Column(Modifier.fillMaxSize()) {
            // owner 2026-12-06 (the vendor wins): no "1 waiting" / offline strip under the bar on any screen; the vendor bars carry only back, art and title.
            // Sales Submit still shows what is waiting and what the server did not accept.
            subtitle?.let { Text(it, Modifier.padding(horizontal = AronTokens.Space.Screen, vertical = AronTokens.Space.Xs), style = MaterialTheme.typography.bodySmall) }
            Box(Modifier.weight(1f).fillMaxWidth()) { content() }
            bottomBar()
        }
    }
    }
}

/** The printer state of the reference (sr/stock.webp): a red crossed printer when not connected, tap opens the connect flow. */
@Composable
internal fun SrPrinterBadge(manager: PrinterManager) {
    val state by manager.state.collectAsState()
    var picking by remember { mutableStateOf(false) }
    val ind = PrinterIndicator.of(state)
    AronPrinterBadge(connected = ind.green, label = stringResource(ind.banner), onClick = { picking = true })
    if (picking) PrinterPickerDialog(manager) { picking = false }
}

/**
 * The top bar's back as the system Back: it dispatches through the activity's `OnBackPressedDispatcher`, so whatever
 * `BackHandler` is enabled deepest (a memo open on the Memo screen, the Sales Submit cancel) runs first and the app's
 * own handler (the parent mapping of [SrNav]) only when none is. [fallback] runs where no dispatcher owner exists.
 */
@Composable
fun rememberSystemBack(fallback: () -> Unit): () -> Unit {
    val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    return { if (dispatcher != null) dispatcher.onBackPressed() else fallback() }
}

/**
 * The SR day host: Home, Attendance, Stock, the Sale picker with the geo check and Force Sale, Tasks, the Outlet menu and
 * its request forms, Settings and the first-run permissions. Every screen reads the local database; nothing waits for the
 * network. Memo, Summary, Sales Submit and the sale screens belong to android-sr-b (they plug in through [onOtherTile] and
 * the open [com.aktcl.aron.feature.outlet.VisitSession]).
 */
@Composable
fun SrApp(
    day: SrDay, user: HomeUser, health: DeviceHealth?, versionText: String,
    onLanguageSelect: (AppLanguage) -> Unit, onLogout: () -> Unit, onOtherTile: (HomeTile) -> Unit,
    startBundleDownload: suspend () -> Unit,
    /** PDA to Support (F-SR-006); null in previews and tests (the tile is hidden). */
    shell: SystemShell? = null,
    sunlight: Boolean = false, onSunlight: (Boolean) -> Unit = {},
    /** N-038: a new value means the rep tapped a task notification (android-core wiring). */
    openTasks: kotlinx.coroutines.flow.MutableStateFlow<Int>? = null,
    /** Settings > App update (F-SYS-020) and Photos only on Wi-Fi (F-SYS-037); null in previews and tests (rows hidden). */
    updateShell: com.aktcl.aron.core.sync.shell.UpdateShell? = null,
    mediaShell: MediaShell? = null,
) {
    val context = LocalContext.current
    val activity = context as? Activity
    var screen by rememberSaveable { mutableStateOf(SrScreen.HOME) }
    // PDA to Support sends the data file at once from the Settings tile (and the Sales Submit link) and answers in a box (shots 63, 64)
    val sendSupport = rememberSupportSend(shell, day.userId, versionText)
    var soonTile by rememberSaveable { mutableStateOf(HomeTile.ASTHA) }
    // The outlet points page is a navigation target that takes an outlet id (null = pick one): the Loyalty menu opens it with none; the Sales
    // screen entry of manual 55 is wired by lane android-parity-sr-1 by setting this and screen = LOYALTY_POINTS (docs/status/android-sr-programmes.md).
    var targetOutlet by rememberSaveable { mutableStateOf<Long?>(null) }
    var pointsOutlet by rememberSaveable { mutableStateOf<Long?>(null) }
    // the Points button on the Sales screen opens the points page for that outlet and Back returns to the call (D-OWNER-FOLLOW-APSIS-01); the Loyalty menu entry still goes Back to its menu
    var pointsFromVisit by rememberSaveable { mutableStateOf(false) }
    // a letter tapped on the sale page opens the outlet list filtered by it (Apsis 19); the list reads this once when it opens
    var pickerChipSeed by rememberSaveable { mutableStateOf(OutletPicker.ALL_CHIP) }
    var toPicker by remember { mutableStateOf(false) }
    // the letter the outlet was picked under stays highlighted on the sale page (Apsis 19: R, Apsis 20: All)
    var callChip by rememberSaveable { mutableStateOf(OutletPicker.ALL_CHIP) }
    // the request form's kind lives here (saveable): the frame title AND the form read the same value after a recreate or process death
    var requestKind by rememberSaveable { mutableStateOf(day.requestKind) }
    var skipFirstBundle by rememberSaveable { mutableStateOf(false) }
    val loaded by day.loaded.collectAsState() // the local day has been read once (survives recreation; no first-bundle flash)
    val scope = rememberCoroutineScope()
    var editMemo by rememberSaveable { mutableStateOf("") }
    var skipOutlet by remember { mutableStateOf<OutletEntity?>(null) }
    // "সেল ডাটা" is up inside the sale or memo host: the frame says so (SaleHost and MemoHost report it)
    var saleData by remember { mutableStateOf(false) }
    var saleBarTitle by remember { mutableStateOf(SaleBarTitle.SALE) }
    val data by day.dayData.collectAsState()
    val tasks by day.taskBoard.state.collectAsState()
    val stockAttempt by day.stockAttempt.collectAsState()
    val attendance by day.attendance.state.collectAsState()
    var permissions by remember { mutableStateOf(activity?.let(SrPermissions::state) ?: com.aktcl.aron.feature.home.PermissionGate.initial()) }
    var asking by remember { mutableStateOf<AppPermission?>(null) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        asking?.let { SrPermissions.markAsked(context, it) }
        asking = null
        activity?.let { permissions = SrPermissions.state(it) }
    }
    // A resume, a boundary or a sync request bumps this; the Home hero and the chip re-read Room on it (never a timer).
    var resumeTick by remember { mutableStateOf(0) }

    // Start: local data first (never waits), then the bundle in the background, then a refresh of what Home shows.
    LaunchedEffect(Unit) {
        day.recoverPrinting(); day.resumeMedia()
        day.reload(); day.nextSequenceFromStore()
        // the open call is restored from the day of the open check-in, an earlier call past its 04:00 limit is ended, and a day the rep never checked out of is closed by
        // the phone BEFORE anything else (D-AGATE-06, D-LEAD-PREREQ-04): one function, the same for start, resume, the midnight timer and the end of a call
        // D-AGATE-15: not awaited (the close of a forgotten day makes one location attempt of up to ~30 s; the shell, the permission redirect and the bundle never wait for it)
        launch { day.resumeDaySafely(); day.taskBoard.load() }
        day.attendance.refreshSubmit()
        if (screen == SrScreen.HOME && permissions.toAsk.isNotEmpty()) screen = SrScreen.PERMISSIONS
        launch { startBundleDownload(); day.taskBoard.load(); resumeTick++ }
    }
    // No polling: the day state refreshes on resume and at the real boundaries (17:00 check-out gate, Dhaka midnight).
    var boundary by remember { mutableStateOf(0) }
    LaunchedEffect(boundary) {
        delay(day.millisToNextBoundary())
        // across Dhaka midnight yesterday's check-in must not read as today's (D-OWNER-PREREQ-01): restore from Room, never just tick the old copy
        day.resumeDaySafely(); day.reloadSafely(); day.taskBoard.load()
        boundary++; resumeTick++
    }
    // D-LEAD-PREREQ-03 ruling 1: the automatic close of a day waits for an open call or memo edit and runs when that work ends
    val srCallOpen = day.visitSession.current.collectAsState().value != null
    val srEditOpen = day.sale.flow.state.collectAsState().value.let { it.draft?.edit != null && it.committed == null }
    var srWasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(srCallOpen, srEditOpen) {
        if (srCallOpen || srEditOpen) { srWasOpen = true; day.refreshDayGate() }
        else if (srWasOpen) {
            srWasOpen = false
            day.resumeDaySafely(); day.reloadSafely(); resumeTick++
        }
    }
    // N-038: a task notification opens the task list; a pull a push asked for refreshes it when it lands.
    // A tap is consumed once (reset to 0), and never pulls the rep out of a visit, sale or memo: it waits until they are
    // back on a list screen.
    val openTasksTap = openTasks?.collectAsState()?.value ?: 0
    LaunchedEffect(openTasksTap, screen) {
        if (openTasksTap > 0 && screen in setOf(SrScreen.HOME, SrScreen.PICKER, SrScreen.TASKS, SrScreen.SETTINGS, SrScreen.KPI, SrScreen.JOURNEY)) {
            openTasks?.value = 0
            screen = SrScreen.TASKS
            day.taskBoard.load()
        }
    }
    LaunchedEffect(Unit) { com.aktcl.aron.core.sync.push.PushRuntime.pulled.collect { day.taskBoard.load() } }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        scope.launch { day.resumeDaySafely(); day.attendance.refreshSubmit(); day.reloadSafely(); day.taskBoard.load(); resumeTick++ }
    }
    // Several routes planned today: the SR picks one before anything else (F-SR-065).
    val planned = data.routes.map { PlannedRoute(it.routeId, it.name, it.plannedToday, it.sequenceNo) }
    LaunchedEffect(planned, screen) {
        if (screen == SrScreen.HOME && RoutePicker.needsChoice(planned, day.chosenRouteId())) screen = SrScreen.ROUTE_PICK
    }
    // Points opened from the sale screen returns there; the bare tree mapping would land on the Loyalty menu and then home
    val stepBack: () -> Unit = { screen = if (screen == SrScreen.LOYALTY_POINTS && pointsFromVisit) { pointsFromVisit = false; SrScreen.VISIT } else SrNav.parent(screen) }
    BackHandler(enabled = !SrNav.isRoot(screen)) { stepBack() }
    val goBack: () -> Unit = rememberSystemBack { stepBack() }

    // The status chip of every screen (screens-sr s0): outbox counts and the newest ack, read on resume and on every
    // screen change, never polled; connectivity is one read. Offline is a chip state, never a modal.
    val locale = SrHomeReads.locale(LocalAppLanguage.current)
    var syncSnap by remember { mutableStateOf<SrSyncSnapshot?>(null) }
    // The device line (F-SR-064) rides the same read: battery and free storage once per resume, never a receiver or a timer.
    var deviceHealth by remember { mutableStateOf<DeviceHealth?>(null) }
    LaunchedEffect(screen, resumeTick, data.businessDate, loaded) {
        if (loaded) {
            val s = runCatching { SrHomeReads.sync(day, context, locale) }.getOrNull()
            syncSnap = s
            deviceHealth = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { SrHomeReads.health(context, s, day.currentMs()) }
        }
    }
    val sync = syncSnap?.chip ?: if (user.offline) SyncChipState.Offline else null
    // owner 2026-12-07 (S1): no sync status anywhere in the SR; the chip sheet is gone, background sync is silent
    val openSync: () -> Unit = { }

    // Home's hero, KPI row and cards: one Room pass off the main thread, keyed on the day data, attendance and the resume
    // tick; the tiles never wait for it (the hero shows a skeleton until the read lands).
    val categoryLabels = mapOf(
        "cigarette" to stringResource(R.string.sr_cat_cigarette), "bidi" to stringResource(R.string.sr_cat_bidi),
        "lighter" to stringResource(R.string.sr_cat_lighter), "match" to stringResource(R.string.sr_cat_match),
    )
    val unitLabels = listOf("packet", "box", "dozen", "stick", "piece").associateWith { com.aktcl.aron.core.ui.entryUnitLabel(it) }
    var homeSnap by remember { mutableStateOf<SrHomeSnapshot?>(null) }
    var kpiKind by rememberSaveable { mutableStateOf(com.aktcl.aron.feature.programmes.KpiKind.VOLUME) }
    // the STD of the Home Target card: the server's cigarette figures of the bundle (null: a dash)
    var homeStd by remember { mutableStateOf<com.aktcl.aron.feature.home.HomeStd?>(null) }
    LaunchedEffect(data, resumeTick, screen == SrScreen.HOME) { if (screen == SrScreen.HOME) homeStd = runCatching { readHomeStd(day) }.getOrNull() }
    // SRM-B-61: Astha, Loyalty Point and Match Program show only when their cfg.flag.* is on for this user
    var enabledTiles by remember { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(data, resumeTick) { enabledTiles = day.enabledProgrammeTiles(); day.loadGeoSettings(); try { day.enqueueOldClusters() } catch (c: kotlinx.coroutines.CancellationException) { throw c } catch (_: Exception) { /* closed gate or not checked in: tried again at the next start */ } }
    val onHome = screen == SrScreen.HOME
    // after the SR's own Sales Submit the Stock and Sales tiles are locked for the day, as the vendor's are
    var daySubmitted by remember { mutableStateOf(false) }
    var submittedNotice by remember { mutableStateOf(false) }
    if (submittedNotice) SrDaySubmittedDialog(onOk = { submittedNotice = false })
    LaunchedEffect(data, resumeTick, onHome) { if (onHome) daySubmitted = runCatching { day.daySubmitted() }.getOrDefault(false) }
    LaunchedEffect(data, attendance, resumeTick, onHome, loaded) {
        if (loaded && onHome) homeSnap = runCatching { SrHomeReads.snapshot(day, attendance, locale, { categoryLabels[it] ?: it }, { unitLabels[it] ?: it }) }.getOrNull()
    }

    // The camera draws only while a capture is open (and sits behind the camera permission gate of core-system).
    com.aktcl.aron.core.printing.ui.PrintAttemptDialogs(stockAttempt, onAnswer = day::answerStockPrint, onClose = day::closeStockAttempt)
    val dayGate by day.dayGate.collectAsState()
    val rollover by day.rolloverNotice.collectAsState()
    val openCallNow by day.visitSession.current.collectAsState()
    // D-AGATE-15 (T1): an unsaved memo edit dropped at midnight leaves the edit screen for Home, where the notice says so (never a dead screen)
    LaunchedEffect(rollover.editDropped, screen) { if (rollover.editDropped && screen == SrScreen.EDIT) screen = SrScreen.HOME }
    var checkInNotice by remember { mutableStateOf(false) }
    // D-AGATE-22/25 (item 5): the lock-out fallback state; while it shows, Back does nothing and the screens below are hidden from TalkBack (the screen itself takes every touch)
    val closeLockout by day.closeLockout.collectAsState()
    var tryingAgain by remember { mutableStateOf(false) }
    BackHandler(enabled = closeLockout != null) { }
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
    AronScreenTransition(screen, SrNav::forward, Modifier.fillMaxSize().then(if (closeLockout != null) Modifier.clearAndSetSemantics { } else Modifier)) { s ->
        // the UI mirror of the check-in gate: an operational screen shows "check in first" (or "checked out") instead of its content
        val closed = dayGate
        // D-LEAD-PREREQ-04 ruling 4: while an earlier day's call is open only THAT call's screens work; every other gated screen names the reason and offers to close the call
        val earlierCall = closed == com.aktcl.aron.core.database.repo.AttendanceRefusal.EARLIER_CALL_OPEN
        if (closed != null && s in SR_CHECKIN_GATED && !(earlierCall && s in SR_CALL_SCREENS)) {
            val earlierOutlet by produceState<String?>(null, openCallNow?.outletId) { value = openCallNow?.outletId?.let { id -> runCatching { day.database.referenceDao().outlet(id)?.name }.getOrNull() } }
            SrFrame(stringResource(if (earlierCall) com.aktcl.aron.feature.attendance.R.string.att_gate_earlier_title else com.aktcl.aron.feature.attendance.R.string.att_gate_title), goBack, sync, openSync) {
                SrCheckInGate(
                    day, closed, canCloseCall = openCallNow != null && (earlierCall || s in SR_CALL_SCREENS), earlierOutlet = earlierOutlet,
                    onCheckIn = { checkInNotice = true; screen = SrScreen.ATTENDANCE }, onCallClosed = { screen = SrScreen.HOME },
                )
            }
            return@AronScreenTransition
        }
        when (s) {
        SrScreen.PERMISSIONS -> {
            LaunchedEffect(permissions) { if (permissions.toAsk.isEmpty()) screen = SrScreen.HOME }
            // owner 2026-12-07 (D24): no rationale screen of ours; the system request opens at once, one permission after the next
            val next = permissions.toAsk.firstOrNull()
            LaunchedEffect(next) {
                if (next != null) {
                    val names = SrPermissions.manifestNames(next)
                    if (names.isEmpty()) { SrPermissions.markAsked(context, next); activity?.let { permissions = SrPermissions.state(it) } }
                    else { asking = next; permissionLauncher.launch(names.toTypedArray()) }
                }
            }
            AronScreen(Modifier.fillMaxSize()) {}
        }
        SrScreen.ROUTE_PICK -> RoutePickerContent(planned, RoutePicker.inUse(planned, day.chosenRouteId()), onPick = { r -> scope.launch { day.chooseRoute(r.routeId); screen = SrScreen.HOME } })
        SrScreen.HOME -> if (!loaded) {
            AronScreen(Modifier.fillMaxSize()) {} // the page background until the local day is read (no splash, no spinner)
        } else if (data.freshness is BundleFreshness.Missing && !skipFirstBundle) {
            // F-SR-001: a phone with no bundle yet shows the first-bundle download (resumable); check-in never waits for it.
            // SR manual 08 (SRM-A-11): while the download runs, "অ্যাপ আপডেট হচ্ছে" with the real step counter; when it stopped
            // (offline, failed, sign-in ended) the Bangla "new updates found" prompt, whose আপডেট button is the retry (resumable).
            val outcome by day.bundleOutcome.collectAsState()
            val progress by day.bundleProgress.collectAsState()
            val ui = SrDataUpdate.ui(data.downloading, outcome, progress)
            DataUpdateContent(
                phase = ui.phase,
                versionName = SrDataUpdate.versionName(), // the version NAME only, never "name (code)"
                onUpdate = { scope.launch { startBundleDownload(); day.taskBoard.load() } },
                stepsDone = ui.stepsDone, stepCount = ui.stepCount, reason = ui.reason,
                onSkip = { skipFirstBundle = true },
            )
        } else {
            val header = HomeModel.header("SR", user.fullName, user.username, data.route?.name, data.route?.visitKind, data.businessDate)
            val snap = homeSnap
            HomeContent(
                header, HomeTiles.resolve(enabledTiles, tasks.openCount, locked = srLockedTiles(dayGate, daySubmitted)), data.freshness, user.offline, health ?: deviceHealth,
                onTile = { t ->
                    // check-in gate (rule 1): a locked tile leads straight to check-in, with the reason, never a dead end
                    // an earlier day's open call (EARLIER_CALL_OPEN) is not a check-in matter: the tile opens its screen, which names the reason
                    if (daySubmitted && t in HomeTiles.OPERATIONAL) { submittedNotice = true; return@HomeContent }
                    if (dayGate != null && dayGate != com.aktcl.aron.core.database.repo.AttendanceRefusal.EARLIER_CALL_OPEN && t in HomeTiles.OPERATIONAL) { checkInNotice = true; screen = SrScreen.ATTENDANCE; return@HomeContent }
                    when (t) {
                        HomeTile.ATTENDANCE -> screen = SrScreen.ATTENDANCE
                        HomeTile.STOCK -> { day.forgetStock(); screen = SrScreen.STOCK }
                        HomeTile.SALE -> screen = if (day.visitSession.current.value != null) SrScreen.VISIT else SrScreen.PICKER
                        HomeTile.TASKS -> screen = SrScreen.TASKS
                        HomeTile.OUTLET -> screen = SrScreen.OUTLET_MENU
                        HomeTile.MEMO -> screen = SrScreen.MEMO
                        HomeTile.SUMMARY -> screen = SrScreen.SUMMARY
                        HomeTile.SALES_SUBMIT -> screen = SrScreen.SUBMIT
                        HomeTile.SALES_JOURNEY -> screen = SrScreen.JOURNEY
                        HomeTile.KPI -> screen = SrScreen.KPI
                        HomeTile.TUTORIAL -> screen = SrScreen.TUTORIAL
                        // the programme tiles (Astha, Loyalty Point, Photo Capture, Match Program) open the plain "coming with the next
                        // update" screen until the lane that owns the screen has built it (SRM-A-13); never a dead tile
                        HomeTile.ASTHA -> screen = SrScreen.ASTHA_MENU // lane android-sr-programmes, manual 48
                        HomeTile.LOYALTY_POINT -> screen = SrScreen.LOYALTY_MENU // lane android-sr-programmes, manual 53/55
                        HomeTile.PHOTO_CAPTURE -> screen = SrScreen.PHOTO_MENU // lane android-sr-programmes, manual 56
                        HomeTile.MATCH_PROGRAM -> screen = SrScreen.STAR // lane android-sr-programmes, manual 62
                        else -> onOtherTile(t)
                    }
                },
                onSettings = { screen = SrScreen.SETTINGS },
                // tso-manual X4a (R-W-11, A3 ask 1): the download first, else the day lock after the zone's Final Submit (null while open)
                banner = srHomeBanner(data.downloading) { com.aktcl.aron.feature.attendance.rolloverNoticeText(rollover) ?: srDayLockBannerText(day) },
                hero = snap?.hero, kpis = snap?.kpis, money = snap?.money, loading = snap == null,
                dock = snap?.let { HomeDayModel.dock(it.dayState) },
                sync = sync, onSync = openSync, std = homeStd, onHero = { screen = SrScreen.SKU_TARGET },
                sunlight = sunlight, onSunlight = onSunlight,
                routeKindLabel = routeKindText(data.route?.visitKind),
                reauthRequired = user.reauthRequired, updateRequired = user.updateRequired,
                noRoute = data.route == null && data.freshness !is BundleFreshness.Missing,
                parallelNotice = com.aktcl.aron.feature.home.parallelRunNoticeText(day.parallelMode.collectAsState().value),
            )
        }
        SrScreen.ATTENDANCE -> SrFrame(stringResource(HomeR.string.hm_tile_attendance), goBack, sync, openSync, icon = CoreR.drawable.aron_art_attendance) {
            PermissionGate(GatedFeature.ATTENDANCE, onBack = goBack) {
                val who = HomeModel.header("SR", user.fullName, user.username, data.route?.name, data.route?.visitKind, data.businessDate)
                // D-NIGHT-CHECKOUT-01: the local Sales Submit is read on every visit (also back from the Sales Submit screen)
                LaunchedEffect(Unit) {
                    day.attendance.refreshSubmit()
                    // owner 2026-12-07 (shot 11): the street address shows as soon as the screen opens, before the check-in: one display-only balanced-power fix
                    // per visit to the screen (never continuous), only while the screen has no location yet; offline the coordinates show, the address follows when online
                    val st = day.attendance.state.value
                    if (st.addressText == null && st.coordinatesText == null) day.attendance.refreshFix()
                }
                val rolloverText = com.aktcl.aron.feature.attendance.rolloverNoticeText(rollover)
                val dayOver = dayGate == com.aktcl.aron.core.database.repo.AttendanceRefusal.CHECKED_OUT
                val checkInFirst = checkInNotice && dayGate == com.aktcl.aron.core.database.repo.AttendanceRefusal.NOT_CHECKED_IN
                com.aktcl.aron.core.ui.aron.NoticesAbovePage(rolloverText != null || dayOver || checkInFirst || attendance.checkOutBlockedBy != null, {
                    // what the phone did after Dhaka midnight (closed the day, ended a call): told here and on Home until the rep has seen the Attendance screen
                    rolloverText?.let { t ->
                        com.aktcl.aron.core.ui.AronBanner(t, kind = com.aktcl.aron.core.ui.BannerKind.Warning)
                        DisposableEffect(Unit) { onDispose { day.dismissRolloverNotice() } }
                    }
                    // after the check-out the day is over: say so on the Attendance screen too (D-LEAD-PREREQ-04 step 3 S7), not only on a gated screen
                    if (dayOver) {
                        com.aktcl.aron.core.ui.AronBanner(stringResource(com.aktcl.aron.feature.attendance.R.string.att_gate_out_body), kind = com.aktcl.aron.core.ui.BannerKind.Info)
                    }
                    // arrived from a locked tile: say why (rule 1); gone once the rep has checked in
                    if (checkInFirst) {
                        com.aktcl.aron.core.ui.AronBanner(stringResource(com.aktcl.aron.feature.attendance.R.string.att_gate_notice), kind = com.aktcl.aron.core.ui.BannerKind.Warning)
                    }
                    // a call or a memo edit still open refuses the check-out (it submits the day), and says so (D-AGATE-06)
                    attendance.checkOutBlockedBy?.let { w ->
                        com.aktcl.aron.core.ui.AronBanner(
                            stringResource(if (w == com.aktcl.aron.feature.attendance.OpenWork.OPEN_CALL) com.aktcl.aron.feature.attendance.R.string.att_checkout_open_call else com.aktcl.aron.feature.attendance.R.string.att_checkout_open_edit),
                            kind = com.aktcl.aron.core.ui.BannerKind.Warning,
                        )
                    }
                }) {
                        SrAttendanceContent(
                            attendance, day.checkoutAtLabel(), onCheckIn = { scope.launch { day.attendance.checkIn(); resumeTick++ } }, onCheckOut = { scope.launch { day.attendance.checkOut(); resumeTick++ } },
                            userTitle = who.title, userSubtitle = who.subtitle, // Latin digits, as in the reference
                            onOpenSalesSubmit = { screen = SrScreen.SUBMIT },
                            offline = !day.isOnline(), // read on each composition of the screen (one capabilities read, no callback)
                            onRefreshFix = { scope.launch { day.attendance.refreshFix() } },
                        )
                }
            }
        }
        SrScreen.SETTINGS -> {
            val update = updateShell?.state?.collectAsState()?.value
            // The switch's stored value is a SharedPreferences read: loaded off the main thread, row shown once known.
            var wifiOnly by rememberSaveable { mutableStateOf<Boolean?>(null) }
            LaunchedEffect(mediaShell) { if (wifiOnly == null) wifiOnly = mediaShell?.let { m -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { m.wifiOnly.wifiOnly() } } }
            SettingsContent(
                versionText, onLanguageSelect, onLogout,
                onUpdate = updateShell?.let { u -> { u.openPage() } },
                updateAvailable = update is com.aktcl.aron.core.system.update.UpdateState.Available,
                photosWifiOnly = wifiOnly,
                onPhotosWifiOnly = { on -> wifiOnly = on; mediaShell?.setWifiOnly(on) },
                onSupport = sendSupport,
                onPrinter = { screen = SrScreen.PRINTER_DIAG },
                onUpdateConfig = {
                    // SRM-B-52 (owner question 5 default): pull the bundle and configuration now, applied in place.
                    // A download already running is waited for and its outcome reported, never a second request.
                    if (!day.isOnline()) com.aktcl.aron.feature.home.ConfigUpdate.FAILED else {
                        if (day.dayData.value.downloading) day.dayData.first { !it.downloading } else startBundleDownload()
                        resumeTick++
                        configUpdateOf(day.bundleOutcome.value)
                    }
                },
                configDownloading = data.downloading,
                submitPending = { day.salesSubmitPending() }, onSalesSubmit = { screen = SrScreen.SUBMIT },
                onBack = goBack, sunlight = sunlight, onSunlight = onSunlight, sync = sync, onSync = openSync, health = health ?: deviceHealth,
                vendorLayout = true, onConfigClose = { activity?.finishAffinity() },
            )
        }
        // D-PRINT-02: no HoldPrinter here, the diagnostics open their own link (the printer takes one at a time)
        SrScreen.PRINTER_DIAG -> SrFrame(stringResource(HomeR.string.set_printer), goBack, sync, openSync) { PrinterDiagnosticsScreen(day.printerManager, versionText) }
        SrScreen.STOCK -> SrFrame(stringResource(HomeR.string.hm_tile_stock), goBack, sync, openSync, printer = day.printerManager, printerAssist = printerAssistFor(SrScreen.STOCK), icon = CoreR.drawable.aron_art_stock) { StockHost(day) }
        SrScreen.PICKER -> SrFrame(stringResource(HomeR.string.hm_tile_sale), goBack, sync, openSync, icon = CoreR.drawable.aron_art_sale) {
            PermissionGate(GatedFeature.SALE, onBack = goBack) {
                var chip by rememberSaveable { mutableStateOf(pickerChipSeed) }
                LaunchedEffect(Unit) { pickerChipSeed = OutletPicker.ALL_CHIP }
                var opening by remember { mutableStateOf(false) }
                var skipping by rememberSaveable { mutableStateOf(false) }
                // the vendor Sale page has no skip control: shown only when cfg.sr.skip_shop_enabled is true (default off)
                var skipShopOn by remember { mutableStateOf(false) }
                LaunchedEffect(data) { skipShopOn = day.skipShopEnabled() }
                // tso-manual X4a: no new call on a route-day closed by Final Submit; follow-up (R-W-23): nor after the SR's own Sales Submit
                var lockNotice by remember { mutableStateOf<com.aktcl.aron.core.database.repo.DayRefusal?>(null) }
                lockNotice?.let { SrRefusalDialog(it, onOk = { lockNotice = null }) }
                val all = OutletPicker.rows(data.outlets)
                Column {
                    // Skip: an outlet marked not reached from the list, no fix, no geo gate, not a visit (F-SR-057).
                    if (skipShopOn) AronSecondaryButton(
                        stringResource(if (skipping) R.string.sr_skip_cancel else R.string.sr_skip_outlet), { skipping = !skipping },
                        Modifier.padding(horizontal = AronTokens.Space.L, vertical = AronTokens.Space.S),
                    )
                    OutletPickerContent(OutletPicker.rows(data.outlets, chip), OutletPicker.chips(all), chip, { chip = it }, { r ->
                        if (skipping && skipShopOn) { skipOutlet = r.outlet; skipping = false; screen = SrScreen.SKIP }
                        else if (!opening) {
                            opening = true
                            scope.launch {
                                // tso-manual X4a (R-W-11, A3 ask 11; R-W-23): the lock or submit text, not a fix and a generic failed commit
                                if (!day.sale.startCall(r.outlet) { lockNotice = it }) { opening = false; return@launch }
                                callChip = chip
                                opening = false; screen = SrScreen.VISIT
                            }
                        }
                    }, manualRows = true)
                }
            }
        }
        SrScreen.VISIT -> SrFrame(
            when {
                saleData -> stringResource(com.aktcl.aron.feature.memo.R.string.sale_data_title)
                // R1: the bar says "QC", "QC এন্ট্রি" or "স্লাইড" while those pages are up
                saleBarTitle == SaleBarTitle.QC -> stringResource(R.string.sr_bar_qc)
                saleBarTitle == SaleBarTitle.QC_ENTRY -> stringResource(R.string.sr_bar_qc_entry)
                saleBarTitle == SaleBarTitle.SLIDE -> stringResource(R.string.sr_bar_slide)
                saleBarTitle == SaleBarTitle.KV -> stringResource(R.string.sr_content_kv)
                saleBarTitle == SaleBarTitle.AV -> stringResource(R.string.sr_content_av)
                saleBarTitle == SaleBarTitle.SURVEY -> stringResource(R.string.sr_survey_title)
                saleBarTitle == SaleBarTitle.REVIEW -> stringResource(R.string.sr_bar_review)
                else -> stringResource(HomeR.string.hm_tile_sale)
            }, goBack, sync, openSync, printer = day.printerManager, printerAssist = printerAssistFor(SrScreen.VISIT),
            // the vendor's QC, QC entry and slide pages carry a plain centred title, no tile art
            icon = if (!saleData && saleBarTitle in setOf(SaleBarTitle.QC, SaleBarTitle.QC_ENTRY, SaleBarTitle.SLIDE, SaleBarTitle.KV, SaleBarTitle.AV, SaleBarTitle.SURVEY)) null else CoreR.drawable.aron_art_sale) {
            PermissionGate(GatedFeature.SALE, onBack = goBack) {
                val st by day.visitFlow.state.collectAsState()
                val open by day.visitSession.current.collectAsState()
                if (open != null) {
                    SaleHost(day, sunlight, onSunlight, onNoSale = { screen = SrScreen.NO_SALE }, onDone = { screen = if (toPicker) { toPicker = false; SrScreen.PICKER } else SrScreen.HOME }, onPickLetter = { l -> pickerChipSeed = l; toPicker = true }, callChip = callChip, onSaleData = { saleData = it }, onSaleBarTitle = { saleBarTitle = it }, locale = locale, onOutletTarget = { targetOutlet = it; screen = SrScreen.OUTLET_TARGET }, onOutletPoints = if (SrProgrammeNav.pointsButton(enabledTiles)) { id -> pointsOutlet = id; pointsFromVisit = true; screen = SrScreen.LOYALTY_POINTS } else null, onOpenStock = { day.forgetStock(); screen = SrScreen.STOCK })
                } else {
                    // tso-manual X4a (R-W-11): the lock landed while the fix was read, so the committer refused the call (nothing
                    // stored): the lock text instead of the generic failed commit and its retry; follow-up (R-W-23): the submit
                    // text when the SR's own Sales Submit refused it
                    // no call is open and nothing is reading a fix (the screen came back after the app was reopened, or a fix read never answered):
                    // the page would wait for ever on "checking your location", so it returns to the outlet list
                    LaunchedEffect(st) {
                        when (st) {
                            VisitUiState.Idle -> { kotlinx.coroutines.delay(1_500); screen = SrScreen.PICKER }
                            VisitUiState.ReadingFix -> { kotlinx.coroutines.delay(30_000); screen = SrScreen.PICKER }
                            else -> Unit
                        }
                    }
                    val failed = st as? VisitUiState.CommitFailed
                    var lockedOut by remember(failed) { mutableStateOf<com.aktcl.aron.core.database.repo.DayRefusal?>(null) }
                    LaunchedEffect(failed) { lockedOut = day.sale.commitRefusal(failed) }
                    lockedOut?.let { SrRefusalDialog(it, onOk = { screen = SrScreen.HOME }) }
                    val hist = remember { mutableStateOf<com.aktcl.aron.feature.memo.domain.SaleHistory?>(null) }
                    val pointsNav: ((Long) -> Unit)? = if (SrProgrammeNav.pointsButton(enabledTiles)) { id -> pointsOutlet = id; pointsFromVisit = true; screen = SrScreen.LOYALTY_POINTS } else null
                    val header = srVisitHeader(day, (st as? VisitUiState.NeedsDecision)?.outlet?.outletId, { l -> pickerChipSeed = l; screen = SrScreen.PICKER }, pointsNav, hist, callChip, onPickOutlet = { row -> scope.launch { if (day.sale.startCall(row.outlet)) screen = SrScreen.VISIT } })
                    hist.value?.let { SaleHistoryOverlay(day, (st as? VisitUiState.NeedsDecision)?.outlet?.outletId, it) { hist.value = null }; return@PermissionGate }
                    VisitCheckContent(
                        st, srHeader = header, onRefresh = { scope.launch { day.visitFlow.refresh() } }, onForceSale = { screen = SrScreen.FORCE },
                        onRetry = { scope.launch { day.visitFlow.retryCommit() } },
                        onMap = (st as? VisitUiState.NeedsDecision)?.takeIf { it.outlet.lat != null && it.outlet.lng != null }?.let { d ->
                            { context.startActivity(OutletMapActivity.intent(context, d.outlet.name, d.outlet.lat!!, d.outlet.lng!!, d.outlet.radiusM, d.phoneLat, d.phoneLng)) }
                        },
                        mapSlot = rememberOutletMapSlot(day.isOnline()), geoPanel = true,
                        // the page's way out when nothing can be forced or refreshed (the visit is not open: back only leaves the screen)
                        onBack = if (st is VisitUiState.NeedsDecision) goBack else null,
                    )
                }
            }
        }
        SrScreen.OUTLET_TARGET -> SrFrame(stringResource(com.aktcl.aron.feature.programmes.R.string.pg_ot_tab), goBack, sync, openSync) {
            targetOutlet?.let { OutletTargetHost(day, locale, it, offline = !day.isOnline()) } ?: LaunchedEffect(Unit) { screen = SrScreen.VISIT }
        }
        SrScreen.NO_SALE -> SrFrame(stringResource(R.string.sr_no_sale), goBack, sync, openSync) { NoSaleHost(day, onDone = { screen = SrScreen.HOME }) }
        SrScreen.SKIP -> SrFrame(stringResource(R.string.sr_skip_outlet), goBack, sync, openSync) {
            skipOutlet?.let { o -> SkipHost(day, o, onDone = { screen = SrScreen.HOME }) } ?: LaunchedEffect(Unit) { screen = SrScreen.PICKER }
        }
        SrScreen.MEMO -> SrFrame(if (saleData) stringResource(com.aktcl.aron.feature.memo.R.string.sale_data_title) else stringResource(HomeR.string.hm_tile_memo), goBack, sync, openSync, printer = day.printerManager, icon = CoreR.drawable.aron_art_memo) {
            MemoHost(day, sunlight, onSunlight, onEdit = { editMemo = it; screen = SrScreen.EDIT }, onSaleData = { saleData = it })
        }
        SrScreen.EDIT -> SrFrame(stringResource(HomeR.string.hm_tile_memo), goBack, sync, openSync, icon = CoreR.drawable.aron_art_memo) { EditHost(day, editMemo, sunlight, onSunlight, onDone = { screen = SrScreen.MEMO }) }
        SrScreen.SUMMARY -> SrFrame(stringResource(com.aktcl.aron.feature.memo.R.string.summary_title), goBack, sync, openSync, printer = day.printerManager, icon = CoreR.drawable.aron_art_summary) { SummaryHost(day, sunlight, onSunlight) }
        SrScreen.SUBMIT -> SrFrame(stringResource(HomeR.string.hm_tile_sales_submit), goBack, sync, openSync, icon = CoreR.drawable.aron_art_sales_submit) { SubmitHost(day, onSupport = sendSupport) }
        SrScreen.JOURNEY -> SrFrame(stringResource(HomeR.string.hm_tile_sales_journey), goBack, sync, openSync, icon = CoreR.drawable.aron_art_sales_journey) { JourneyHost(day, locale) }
        SrScreen.KPI -> SrFrame(stringResource(com.aktcl.aron.feature.programmes.R.string.pg_kpi_title), goBack, sync, openSync) { KpiDashboardHost(day, locale, offline = !day.isOnline(), onSeeAll = { kpiKind = it; screen = SrScreen.KPI_BRANDS }) }
        SrScreen.STAR -> SrFrame(stringResource(com.aktcl.aron.feature.programmes.R.string.pg_star_title), goBack, sync, openSync) { StarHost(day, locale, offline = !day.isOnline()) }
        SrScreen.KPI_BRANDS -> SrFrame(stringResource(com.aktcl.aron.feature.programmes.R.string.pg_kpi_brands_title), goBack, sync, openSync) { BrandKpiHost(day, locale, kpiKind, offline = !day.isOnline()) }
        SrScreen.TUTORIAL -> TutorialHost(day, onBack = goBack)
        SrScreen.ASTHA_MENU -> SrFrame(stringResource(com.aktcl.aron.feature.programmes.R.string.pg_astha_title), goBack, sync, openSync) {
            com.aktcl.aron.feature.programmes.AsthaMenuScreen(onTarget = { screen = SrScreen.ASTHA_TARGET }, onGift = { screen = SrScreen.ASTHA_GIFT })
        }
        SrScreen.LOYALTY_MENU -> SrFrame(stringResource(HomeR.string.hm_tile_loyalty_point), goBack, sync, openSync) {
            // the vendor menu has only Redemption: points are reached from the Sale page Points button (D-SR-PARITY V53)
            com.aktcl.aron.feature.programmes.LoyaltyMenuScreen(onPoints = null, onRedeem = { pointsOutlet = null; screen = SrScreen.LOYALTY_REDEEM })
        }
        SrScreen.LOYALTY_POINTS -> SrFrame(stringResource(com.aktcl.aron.feature.programmes.R.string.pg_loyalty_points), goBack, sync, openSync) { OutletPointsHost(day, locale, pointsOutlet) { id -> pointsOutlet = id; screen = SrScreen.LOYALTY_REDEEM } }
        SrScreen.LOYALTY_REDEEM -> SrFrame(stringResource(com.aktcl.aron.feature.programmes.R.string.pg_redeem_title), goBack, sync, openSync) { RedemptionHost(day, locale, pointsOutlet) }
        SrScreen.ASTHA_GIFT -> SrFrame(stringResource(com.aktcl.aron.feature.programmes.R.string.pg_astha_tile_gift), goBack, sync, openSync) { GiftSelectionHost(day, locale) }
        SrScreen.SKU_TARGET -> SrFrame(stringResource(com.aktcl.aron.feature.programmes.R.string.pg_tgt_title), goBack, sync, openSync) { SkuTargetHost(day, locale, offline = !day.isOnline()) }
        SrScreen.ASTHA_TARGET -> SrFrame(stringResource(com.aktcl.aron.feature.programmes.R.string.pg_astha_title), goBack, sync, openSync) { AsthaHost(day, locale) }
        SrScreen.PHOTO_MENU -> SrFrame(stringResource(HomeR.string.hm_tile_photo_capture), goBack, sync, openSync) {
            com.aktcl.aron.feature.programmes.PhotoMenuScreen(onAstha = { screen = SrScreen.PHOTO_ASTHA }, onCampaign = { screen = SrScreen.PHOTO_CAMPAIGN })
        }
        SrScreen.PHOTO_ASTHA -> SrFrame(stringResource(com.aktcl.aron.feature.programmes.R.string.pg_photo_astha_title), goBack, sync, openSync) { GiftPhotoHost(day, locale) }
        SrScreen.PHOTO_CAMPAIGN -> SrFrame(stringResource(com.aktcl.aron.feature.programmes.R.string.pg_photo_campaign_title), goBack, sync, openSync) { CampaignPhotoHost(day, locale) }
        SrScreen.COMING_SOON -> SrFrame(stringResource(soonTitle(soonTile)), goBack, sync, openSync) { ComingSoonContent(onBack = goBack) }
        SrScreen.FORCE -> SrFrame(stringResource(HomeR.string.hm_tile_sale), goBack, sync, openSync, printer = day.printerManager, icon = CoreR.drawable.aron_art_sale) {
            val st by day.visitFlow.state.collectAsState()
            // Pass 5: a reason tap opens the camera at once; a cancel makes a fresh capture and the reason page again
            var attempt by remember { mutableStateOf(0) }
            var pendingReason by remember { mutableStateOf<ForceReason?>(null) }
            var confirming by remember { mutableStateOf(false) }
            val capture = remember(attempt) { day.newCapture("outlet_capture") }
            val cap by capture.state.collectAsState()
            var reason by remember { mutableStateOf<ForceReason?>(null) }
            var missing by remember { mutableStateOf<Set<ForceSaleMissing>>(emptySet()) }
            val decision = st as? VisitUiState.NeedsDecision
            if (decision == null) {
                LaunchedEffect(Unit) { screen = SrScreen.VISIT }
            } else {
                val controller = remember(capture) { day.forceSaleController(capture) { activity?.let { SrPermissions.state(it).canOpenVisit } ?: true } }
                val hist = remember { mutableStateOf<com.aktcl.aron.feature.memo.domain.SaleHistory?>(null) }
                val pointsNav: ((Long) -> Unit)? = if (SrProgrammeNav.pointsButton(enabledTiles)) { id -> pointsOutlet = id; pointsFromVisit = true; screen = SrScreen.LOYALTY_POINTS } else null
                val header = srVisitHeader(day, decision.outlet.outletId, { l -> pickerChipSeed = l; screen = SrScreen.PICKER }, pointsNav, hist, callChip, onPickOutlet = { row -> scope.launch { if (day.sale.startCall(row.outlet)) screen = SrScreen.VISIT } })
                hist.value?.let { SaleHistoryOverlay(day, decision.outlet.outletId, it) { hist.value = null }; return@SrFrame }
                // Apsis 31: the reason buttons stay on the visit page; a tap starts the forced call at once and the normal call flow
                // (outlet photo, sale list) follows, so the old Force Sale page is not part of the SR path
                val startForce: (ForceReason?) -> Unit = { picked ->
                    scope.launch {
                        when (val r = controller.confirm(picked, decision.outlet)) {
                            is ForceSaleResult.Invalid -> { missing = r.missing; pendingReason = null; confirming = false; attempt++ }
                            is ForceSaleResult.Started -> {
                                // the force photo is the call photo too: the sale list follows with no second photo
                                try { day.sale.forcePhotoIsCallPhoto(r.visit.visitUuid, cap.photo?.photoUuid) } catch (c: kotlinx.coroutines.CancellationException) { throw c } catch (e: Exception) { android.util.Log.w("AronVisit", "force photo as call photo failed", e) }
                                screen = SrScreen.VISIT
                            }
                            ForceSaleResult.NotAvailable -> screen = SrScreen.VISIT
                        }
                    }
                }
                // a reason tap: the camera first where the server asks for the force photo, else the sale at once
                val onReason: (ForceReason) -> Unit = { picked ->
                    if (day.geoSettings.forceRequiresPhoto) pendingReason = picked else startForce(picked)
                }
                pendingReason?.let { picked ->
                    com.aktcl.aron.feature.outlet.CallPhotoStep(
                        cap, onShutter = { scope.launch { capture.shutter() } },
                        onContinue = { if (!confirming) { confirming = true; startForce(picked) } },
                        onSkip = null,
                        onCancel = { pendingReason = null; confirming = false; attempt++ },
                    )
                    return@SrFrame
                }
                val noLocation = decision.result.verdict == com.aktcl.aron.rules.GeoVerdict.NO_OUTLET_LOCATION
                if (noLocation) {
                    LaunchedEffect(Unit) { onReason(ForceReason.NO_OUTLET_LOCATION) } // the outlet has no location: its own reason, the camera first where a photo is required
                } else {
                    ForceSaleContent(
                        srHeader = header,
                        selected = null, capture = cap, missing = missing - ForceSaleMissing.LOCATION_PERMISSION,
                        noOutletLocation = false,
                        onReason = onReason, onShutter = {}, manual = true, onConfirm = {},
                    )
                }
                if (ForceSaleMissing.LOCATION_PERMISSION in missing) {
                    com.aktcl.aron.core.ui.AronManualDialog(
                        com.aktcl.aron.core.ui.ManualDialogKind.Warning, null, stringResource(OutR.string.out_err_permission),
                        stringResource(OutR.string.out_ok), { missing = emptySet() },
                    )
                }
            }
        }
        SrScreen.TASKS -> SrFrame(stringResource(R.string.sr_tasks_title), goBack, sync, openSync) {
            LaunchedEffect(Unit) { day.taskBoard.load() }
            // the list is reading and stays open; RESOLVING a task is an operational write: refused AT THE BUTTON with the NAMED reason (check in first / checked out / finish yesterday's call), never a crash
            val earlierTaskOutlet by produceState<String?>(null, openCallNow?.outletId) { value = openCallNow?.outletId?.let { id -> runCatching { day.database.referenceDao().outlet(id)?.name }.getOrNull() } }
            com.aktcl.aron.feature.attendance.ProvideWriteGuard(dayGate, earlierTaskOutlet, onCheckIn = { checkInNotice = true; screen = SrScreen.ATTENDANCE }) {
                val guard = com.aktcl.aron.feature.attendance.rememberWriteGuardOrOpen()
                TaskContent(
                    tasks,
                    onResolve = { id ->
                        if (!guard.refused()) scope.launch {
                            try { day.taskBoard.resolve(id) } catch (e: com.aktcl.aron.core.database.repo.AttendanceRefusedException) { day.refreshDayGate() }
                        }
                    },
                    manual = true, // no "my outlet requests" link: the vendor task list has none (owner 2026-12-06)
                )
            }
        }
        SrScreen.OWN_REQUESTS -> SrFrame(stringResource(HomeR.string.hm_tile_outlet), goBack, sync, openSync, icon = CoreR.drawable.aron_art_outlet) {
            // a failed read is an error with a retry, not an empty list that says "no requests"
            val own = com.aktcl.aron.core.ui.aron.rememberAsyncLoad { day.ownRequests() }
            com.aktcl.aron.core.ui.aron.AronLoaded(own, stringResource(com.aktcl.aron.feature.outlet.R.string.out_own_load_failed), stringResource(HomeR.string.fb_retry)) { rows ->
                com.aktcl.aron.feature.outlet.OwnRequestsContent(rows)
            }
        }
        SrScreen.OUTLET_MENU -> SrFrame(stringResource(HomeR.string.hm_tile_outlet), goBack, sync, openSync, icon = CoreR.drawable.aron_art_outlet) {
            OutletMenuContent(onKind = { k ->
                day.requestKind = k; requestKind = k
                day.requestOutlet = null
                // the outlet (close, change information) is chosen inside the form (SRM-B-37, 39); the cluster tile is the Clusters list (SRM-B-43)
                screen = if (k == OutletRequestKind.CLUSTER) SrScreen.CLUSTERS else SrScreen.REQUEST_FORM
            })
        }
        SrScreen.CLUSTERS -> SrFrame(stringResource(OutR.string.out_clusters_title), goBack, sync, openSync) { // no title icon: screenshot 45
            ClustersHost(day, data.route, data.outlets)
        }
        SrScreen.REQUEST_FORM -> {
            val k = requestKind
            val art = when (k) { OutletRequestKind.NEW -> CoreR.drawable.aron_art_outlet_new; OutletRequestKind.CLOSE -> CoreR.drawable.aron_art_outlet_close; else -> CoreR.drawable.aron_art_outlet_edit }
            SrFrame(stringResource(srRequestTitle(k)), goBack, sync, openSync, icon = art) {
                PermissionGate(GatedFeature.OUTLET_REQUEST, onBack = goBack) {
                    RequestHost(day, data.outlets, kind = k, onKind = { requestKind = it; day.requestKind = it }, onDone = { screen = SrScreen.OUTLET_MENU })
                }
            }
        }
        }
    }
    // D-AGATE-22 (item 5): the lock-out fallback. A forgotten day or an earlier call that kept failing to close (3 attempts) is a plain full-screen message with a short code and Try again;
    // check-in is never silently off. It goes the moment a close succeeds.
    closeLockout?.let { f ->
        com.aktcl.aron.feature.attendance.DayCloseFailedScreen(f.code, tryingAgain, onTryAgain = { scope.launch { tryingAgain = true; try { day.resumeDaySafely(); day.reloadSafely() } finally { tryingAgain = false }; resumeTick++ } })
    }
    }
}

/**
 * tso-manual X4a (R-W-11, A3 ask 1): the SR Home's one banner slot. The first-bundle download keeps its text first; otherwise
 * [lockText] (`srDayLockBannerText`, the day lock after the zone's Final Submit: title, body and the held and refused
 * counts; null while the day is open).
 */
@Composable
internal fun srHomeBanner(downloading: Boolean, lockText: @Composable () -> String?): String? =
    if (downloading) stringResource(R.string.sr_bundle_downloading) else lockText()

/** AKTCL's route kind wording, kept in English on every language (screens-sr s2 header note). */
@Composable
private fun routeKindText(wire: String?): String? = when (RouteKind.of(wire)) {
    RouteKind.DAILY -> stringResource(R.string.sr_route_kind_daily)
    RouteKind.THREE_F -> stringResource(R.string.sr_route_kind_3f)
    RouteKind.TWO_F -> stringResource(R.string.sr_route_kind_2f)
    null -> null
}

/** The form of a fresh request of [kind] for [o] (null for a new shop or before the outlet is chosen); the shop's own values prefilled, [uuid] the request's one client uuid. */
private fun requestForm(kind: OutletRequestKind, o: OutletEntity?, uuid: String) = OutletRequestForm(
    kind = kind, outletId = o?.outletId, requestUuid = uuid, currentClusterId = o?.clusterId,
    // SRM-B-40/42: change information and add-to-route start on the shop's own cluster
    clusterId = if (kind == OutletRequestKind.INFO || kind == OutletRequestKind.ROUTE_ADD) o?.clusterId else null,
    name = if (kind == OutletRequestKind.INFO) o?.name else null, ownerName = if (kind == OutletRequestKind.INFO) o?.ownerName else null,
    mobile = if (kind == OutletRequestKind.INFO) o?.contactNumber else null, openDueMtk = o?.openDueMtk ?: 0,
)

/**
 * The identity of one outlet request form: its client uuid, the uuid of the cluster change that may travel with it (SRM-B-40) and the
 * "saved" flag. All three are `rememberSaveable`, so a rotation, a language switch or process death before OK never mints a second uuid
 * (a re-save would otherwise file the request twice). A new [kind] is a new form with new uuids.
 */
internal class RequestIdentity(
    private val requestUuidState: androidx.compose.runtime.MutableState<String>,
    val clusterRequestUuidState: androidx.compose.runtime.MutableState<String>,
    val savedState: androidx.compose.runtime.MutableState<Boolean>,
) {
    val requestUuid: String get() = requestUuidState.value
}

@Composable
internal fun rememberRequestIdentity(kind: OutletRequestKind, newUuid: () -> String): RequestIdentity {
    val request = rememberSaveable(kind, key = "req-uuid-$kind") { mutableStateOf(newUuid()) }
    val cluster = rememberSaveable(kind, key = "req-cluster-uuid-$kind") { mutableStateOf(newUuid()) }
    val saved = rememberSaveable(kind, key = "req-saved-$kind") { mutableStateOf(false) }
    return remember(request, cluster, saved) { RequestIdentity(request, cluster, saved) }
}

/**
 * The outlet request form. Its identity survives a rotation, a language switch and process death: the kind, the chosen outlet, BOTH client
 * uuids and the "saved" state are `rememberSaveable`, so a recreate before OK can never mint a second uuid. A save runs in the DAY's scope
 * ([SrDay.submitOutletRequest]), and a form that opens on a request already stored shows "saved", not an editable form (SRM-B-35).
 */
@Composable
private fun RequestHost(day: SrDay, outlets: List<OutletEntity>, kind: OutletRequestKind, onKind: (OutletRequestKind) -> Unit, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var outletId by rememberSaveable { mutableStateOf(day.requestOutlet?.outletId) }
    val outlet = outletId?.let { id -> outlets.firstOrNull { it.outletId == id } }
    val identity = rememberRequestIdentity(kind) { day.outletRequests.newRequestUuid() }
    val requestUuid = identity.requestUuid
    var clusterRequestUuid by identity.clusterRequestUuidState
    var form by remember(kind, requestUuid) { mutableStateOf(requestForm(kind, outlet, requestUuid)) }
    val capture = remember(kind, outletId) { day.newCapture("outlet_capture") }
    val cap by capture.state.collectAsState()
    var errors by remember { mutableStateOf<Set<RequestError>>(emptySet()) }
    var saving by remember { mutableStateOf(false) }
    var savedDialog by identity.savedState
    // a re-entry (recreate, process death, Back then in again) on a request that is already stored shows "saved"
    LaunchedEffect(requestUuid) { if (!savedDialog && day.requestStored(requestUuid)) savedDialog = true }
    val clusterNote = stringResource(OutR.string.out_info_cluster_note)
    // only confirmed clusters can take a new shop; a cluster created on the phone is never offered here (SRM-B-44)
    val clusters = remember(outlets) { SrClusters.selectable(SrClusters.list(outlets, "", emptyList())) }
    // D-SR-DAYFLOW-18: a new shop may join a cluster created on this phone and not yet confirmed (it travels as `proposed.cluster_request_uuid`, after its own cluster_create)
    var pendingClusters by remember { mutableStateOf<List<com.aktcl.aron.feature.outlet.PendingCluster>>(emptyList()) }
    LaunchedEffect(Unit) { day.chosenRouteId()?.let { pendingClusters = day.pendingClusters(it) } }
    SrOutletRequestContent(
        form = form, errors = errors, clusters = clusters, outlets = outlets, capture = cap, saving = saving || savedDialog, savedDialog = savedDialog, pendingClusters = pendingClusters,
        onChange = { form = it },
        onPickOutlet = { o ->
            outletId = o.outletId; day.requestOutlet = o; form = requestForm(kind, o, requestUuid); errors = emptySet()
            clusterRequestUuid = day.outletRequests.newRequestUuid() // a different shop is a different cluster change
        },
        onShutter = { scope.launch { capture.shutter() } },
        onAddToRoute = { onKind(OutletRequestKind.ROUTE_ADD) },
        onSavedOk = onDone,
        onSave = {
            // one save at a time: the button is off while it runs; a second tap that slips in is ignored, and the same uuid makes a replay a no-op
            if (!saving && !savedDialog) {
                saving = true
                scope.launch {
                    val toSend = form.copy(fix = cap.fix, photoUuids = listOfNotNull(cap.photo?.photoUuid))
                    // SRM-B-40: a changed cluster is its own `cluster` request, committed WITH the information request in ONE Room transaction
                    // (until the info proposal takes cluster_id); both are validated first, so either both are stored or none
                    val moved = kind == OutletRequestKind.INFO && form.clusterId != null && form.clusterId != form.currentClusterId
                    val companion = if (!moved) null else OutletRequestForm(
                        kind = OutletRequestKind.CLUSTER, outletId = form.outletId, clusterId = form.clusterId, currentClusterId = form.currentClusterId,
                        note = clusterNote, fix = cap.fix, confirmed = true, requestUuid = clusterRequestUuid,
                    )
                    // the save runs in the day's scope; a failure of it (a Room error) is shown as an error and the form stays editable,
                    // never a crash. A cancelled composition is rethrown, not swallowed.
                    val result = try { day.submitOutletRequest(toSend, companion).await() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
                    when (result) {
                        null -> { errors = setOf(RequestError.SAVE_FAILED); saving = false }
                        is RequestValidation.Invalid -> { errors = result.errors; saving = false }
                        is RequestValidation.Ok -> { errors = emptySet(); savedDialog = true }
                    }
                }
            }
        },
    )
}

/** The Clusters list and the create dialog (SRM-B-43, 44); the clusters come from the route's outlets plus this phone's own `cluster_create` rows. */
@Composable
private fun ClustersHost(day: SrDay, route: com.aktcl.aron.core.database.entity.RouteEntity?, outlets: List<OutletEntity>) {
    var tick by remember { mutableStateOf(0) }
    var pending by remember { mutableStateOf<List<PendingCluster>>(emptyList()) }
    val routeId = route?.routeId
    val routeName = route?.name.orEmpty()
    LaunchedEffect(tick, routeId) { pending = if (routeId == null) emptyList() else day.pendingClusters(routeId) }
    val clusters = remember(outlets, pending) { SrClusters.list(outlets, routeName, pending) }
    ClustersContent(clusters, onCreate = { name, uuid ->
        // the dialog's own uuid is looked up in the stored rows FIRST: a retry after a recreate finds its record and reports saved
        val onPhone = if (routeId == null) emptyList() else SrClusters.list(outlets, routeName, day.pendingClusters(routeId))
        if (onPhone.any { it.clientUuid == uuid }) { tick++; null }
        else SrClusters.validate(name, onPhone, ownUuid = uuid) ?: run {
            // stored in the day's scope with the GEO fix of the moment; a failure of that save is told to the rep (NOT_SAVED), never a
            // crash or a silent "saved"; cancellation is rethrown
            val ok = routeId != null && try { day.createCluster(name, uuid, routeId, routeName).await() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { false }
            if (!ok) ClusterNameError.NOT_SAVED else { tick++; null }
        }
    })
}

/**
 * Stock issue and the slip (F-SR-013/014); the printer icon and banner are on the frame, the hold is the frame's too.
 * tso-manual X4a (R-W-22): a Save the zone's Final Submit refuses (the lock already there, or landing while the rep types)
 * stores and queues nothing and shows the lock text; no slip is offered for it. Fix round: no stock slip prints after the
 * lock, also not the slip of a Save stored before it: Print is not drawn while the day's route is final
 * ([SrDay.stockSlipPrintable]), re-read when the lock lands, and the print itself checks again.
 */
@Composable
internal fun StockHost(day: SrDay) {
    val scope = rememberCoroutineScope()
    var version by remember { mutableStateOf(0) }
    var message by remember { mutableStateOf<StockMessage?>(null) }
    var refused by remember { mutableStateOf<com.aktcl.aron.core.database.repo.DayRefusal?>(null) }
    var unprinted by remember { mutableStateOf(true) }
    var printable by remember { mutableStateOf(false) }
    val att by day.stockAttempt.collectAsState()
    val lock by day.dayLock.collectAsState()
    LaunchedEffect(att, lock) { unprinted = day.slipNotPrinted(); printable = day.stockSlipPrintable() }
    // a thrown read is an error with a retry, never a crash and never a screen stuck on the loading card
    val read = com.aktcl.aron.core.ui.aron.rememberAsyncLoad { day.stockLoad().also { unprinted = day.slipNotPrinted(); printable = day.stockSlipPrintable() } }
    com.aktcl.aron.core.ui.aron.AronLoaded(read, stringResource(com.aktcl.aron.feature.stock.R.string.stk_load_failed), stringResource(HomeR.string.fb_retry)) { l ->
        version.let {} // the content recomposes on every edit: StockLoad is a plain object, this counter is its signal
    StockContent(
        srParity = true, rows = l.rows, totals = l.totals, message = message, slipNotPrinted = unprinted,
        onIssue = { id, q -> l.setEntered(id, q.toLong()); version++ },
        onSave = {
            scope.launch {
                val r = day.saveStock(l)
                message = r.message; refused = r.refused
                if (r.saved) { unprinted = day.slipNotPrinted(); printable = day.stockSlipPrintable(); runCatching { day.requestSync() } }
                version++
            }
        },
        // Print never blocks Save: it is offered after a Save and may be retried later (Q-UI-03); never after the lock (R-W-22).
        onPrint = if (unprinted && printable && PermissionPolicy.allowed(GatedFeature.PRINT, AndroidPermissions.snapshotOf(LocalContext.current))) ({ day.printUnprintedStock() }) else null,
    )
    }
    refused?.let { SrRefusalDialog(it, onOk = { refused = null }) }
}

/** The title of the "coming soon" screen: the tile's own name. */
internal fun soonTitle(t: HomeTile): Int = when (t) {
    HomeTile.ASTHA -> HomeR.string.hm_tile_astha
    HomeTile.LOYALTY_POINT -> HomeR.string.hm_tile_loyalty_point
    HomeTile.MATCH_PROGRAM -> HomeR.string.hm_tile_match_program
    else -> HomeR.string.hm_tile_photo_capture
}

/**
 * D-SR-MAN-S3-02: the screen frames that may ask the nearby-devices permission and toast "printer connected": Stock and the sale's VISIT frame, ONE holder
 * per screen. The sale is asked at the frame, not inside `SaleRoute`: the frame is composed when the call opens, so it sees the link coming up (the
 * toast), while `SaleRoute` only appears after "Start the call?" and the AV/KV/POSM steps, when a granted printer is long connected and no toast
 * would ever show. Memo, Summary and every other frame never repeat the prompt or the toast.
 */
/** The programme entries of the call screens. */
internal object SrProgrammeNav {
    /** The Points button shows when the loyalty tile is on (`cfg.flag.loyalty_ui`, the same flag as the Home tile). */
    fun pointsButton(enabledTiles: Set<String>): Boolean = "loyalty_point" in enabledTiles
}

internal fun printerAssistFor(screen: SrScreen): Boolean = screen == SrScreen.STOCK || screen == SrScreen.VISIT

/**
 * The SR attendance screen as the app shows it (D-SR-MAN-S3-01): the shared content with the manual's dashed status boxes
 * (`statusBoxes = true`, screenshots 11 to 13) and the configured check-out time in the amber box. A function of its own so a host test
 * exercises the real wiring.
 */
@Composable
internal fun SrAttendanceContent(
    attendance: AttendanceState, checkoutAtLabel: String, onCheckIn: () -> Unit, onCheckOut: () -> Unit,
    userTitle: String?, userSubtitle: String?, onOpenSalesSubmit: () -> Unit, offline: Boolean, onRefreshFix: (() -> Unit)? = null,
) = AttendanceContent(
    attendance, checkoutAtLabel, onCheckIn = onCheckIn, onCheckOut = onCheckOut, userTitle = userTitle, userSubtitle = userSubtitle,
    onOpenSalesSubmit = onOpenSalesSubmit, offline = offline, statusBoxes = true, onRefreshFix = onRefreshFix,
)


/**
 * The check-in gate of an operational SR screen with its guided way out (D-AGATE-18): "Close the open call" closes the call through the ONE classification
 * ([SrSaleKit.closeCall]: a saved sale is `sold`, a saved zero-sale or QC memo is a zero sale, nothing saved is `abandoned`), and a close that cannot be written keeps the call
 * and tells the rep (no crash, no silent Home).
 */
@Composable
internal fun SrCheckInGate(
    day: SrDay, why: com.aktcl.aron.core.database.repo.AttendanceRefusal, canCloseCall: Boolean, earlierOutlet: String?, onCheckIn: () -> Unit, onCallClosed: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    // D-AGATE-19: the route-day refused the close (Final Submit or Sales Submit): the call is ended on the phone with nothing written, and the rep is told so before Home
    var ended by remember { mutableStateOf<com.aktcl.aron.core.database.repo.DayRefusal?>(null) }
    com.aktcl.aron.feature.attendance.CheckInFirst(
        why, onCheckIn = onCheckIn,
        onCloseCall = if (canCloseCall) {
            {
                scope.launch {
                    var refusal: com.aktcl.aron.core.database.repo.DayRefusal? = null
                    val ok = try { refusal = day.sale.closeCall(); true } catch (c: kotlinx.coroutines.CancellationException) { throw c } catch (_: Exception) { false }
                    if (!ok) failed = true else if (refusal != null) ended = refusal else onCallClosed()
                }
            }
        } else null,
        earlierCallOutlet = earlierOutlet,
    )
    ended?.let { SrCallEndedDialog(it, onOk = { ended = null; onCallClosed() }) }
    if (failed) {
        com.aktcl.aron.core.ui.aron.AronDialog(
            stringResource(com.aktcl.aron.feature.attendance.R.string.att_close_failed_title), stringResource(com.aktcl.aron.feature.attendance.R.string.att_close_failed_body),
            stringResource(com.aktcl.aron.feature.attendance.R.string.att_gate_ok), onConfirm = { failed = false }, onDismiss = { failed = false },
        )
    }
}


/** The Home tiles shown locked: without an open check-in the operational tiles (Sales stays open for an earlier day's open call); after the SR's own Sales Submit, Stock and Sales for the day. */
internal fun srLockedTiles(dayGate: com.aktcl.aron.core.database.repo.AttendanceRefusal?, submitted: Boolean): Set<HomeTile> {
    val byGate = when (dayGate) {
        null -> emptySet()
        com.aktcl.aron.core.database.repo.AttendanceRefusal.EARLIER_CALL_OPEN -> HomeTiles.OPERATIONAL - HomeTile.SALE
        else -> HomeTiles.OPERATIONAL
    }
    return if (submitted) byGate + HomeTiles.OPERATIONAL else byGate
}


/**
 * The header of the SR's outside-range and force-reason pages (Apsis 30, 31): the outlet dropdown, the letter bar (a tap goes back to the picker) and
 * Sale History / Points. [history] holds the history being shown; the caller draws [SaleHistoryOverlay] while it is set.
 */
@androidx.compose.runtime.Composable
private fun srVisitHeader(
    day: SrDay, outletId: Long?, onLetter: (String) -> Unit, onPoints: ((Long) -> Unit)?,
    history: androidx.compose.runtime.MutableState<com.aktcl.aron.feature.memo.domain.SaleHistory?>, chip: String,
    onPickOutlet: ((com.aktcl.aron.feature.outlet.PickerRow) -> Unit)? = null,
): com.aktcl.aron.feature.outlet.SrOutletHeader? {
    val outlets = day.dayData.collectAsState().value.outlets
    val row = outlets.firstOrNull { it.outletId == outletId } ?: return null
    val scope = rememberCoroutineScope()
    return com.aktcl.aron.feature.outlet.SrOutletHeader(
        label = OutletPicker.label(row), letters = OutletPicker.chips(OutletPicker.rows(outlets)), onLetter = onLetter,
        selectedLetter = chip, dueMtk = row.openDueMtk,
        outlets = OutletPicker.rows(outlets), selectedOutletId = row.outletId, onPickOutlet = onPickOutlet,
        onHistory = { scope.launch { history.value = day.sale.saleHistory(row.outletId) } },
        onPoints = onPoints?.let { open -> { open(row.outletId) } },
    )
}

@androidx.compose.runtime.Composable
private fun SaleHistoryOverlay(day: SrDay, outletId: Long?, h: com.aktcl.aron.feature.memo.domain.SaleHistory, close: () -> Unit) {
    BackHandler { close() }
    val row = day.dayData.collectAsState().value.outlets.firstOrNull { it.outletId == outletId }
    com.aktcl.aron.feature.memo.ui.SaleDataScreen(
        h, today = day.businessDate(), outletLabel = row?.let { OutletPicker.label(it) }, offlineBanner = false,
        skuName = day.sale::skuName, skuCategory = day.sale::skuCategoryCode, oldest = day.sale.historyOldest(),
        loadOlder = { d -> day.sale.saleHistoryOn(outletId ?: 0L, d) },
    )
}
