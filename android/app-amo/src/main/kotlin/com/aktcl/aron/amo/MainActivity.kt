package com.aktcl.aron.amo

import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.aktcl.aron.core.sync.shell.ShellLogout
import com.aktcl.aron.core.system.R as SystemR
import com.aktcl.aron.core.system.logout.AppRole
import com.aktcl.aron.core.system.logout.LogoutCheck
import com.aktcl.aron.core.system.logout.LogoutResult
import com.aktcl.aron.core.system.logout.UnsentItemsDialog
import androidx.activity.ComponentActivity
import com.aktcl.aron.core.system.integrity.setGatedContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aktcl.aron.core.common.AppLanguage
import com.aktcl.aron.core.session.SessionComponents
import com.aktcl.aron.core.session.SessionState
import com.aktcl.aron.core.session.UnlockMode
import com.aktcl.aron.core.ui.AppLocale
import com.aktcl.aron.core.ui.AronTheme
import com.aktcl.aron.core.ui.SunlightPreference
import com.aktcl.aron.core.ui.aronPageBackground
import com.aktcl.aron.feature.auth.LoginScreen
import com.aktcl.aron.feature.auth.LoginViewModel
import com.aktcl.aron.feature.amo.AmoApp
import com.aktcl.aron.feature.amo.AmoLeaf
import com.aktcl.aron.feature.amo.AmoScreen
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import com.aktcl.aron.feature.home.HomePlaceholderViewModel
import com.aktcl.aron.feature.home.HomeUser
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Single activity of ARON AMO (docs/24 s5.1): enrolment and login, then [AmoApp] (the Calm Glass Home frame, Settings and the
 * section screens). The language is applied in [attachBaseContext] so every string resource resolves in Bangla or English
 * (docs/24 s5.6); the page background is the root (no opaque surface over it) and the sunlight switch is remembered per user.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var components: SessionComponents
    @Inject lateinit var deviceEnrolment: com.aktcl.aron.core.sync.device.DeviceEnrolment
    @Inject lateinit var shellLogout: ShellLogout
    @Inject lateinit var updateShell: com.aktcl.aron.core.sync.shell.UpdateShell
    @Inject lateinit var systemShell: SystemShell
    @Inject lateinit var pushShell: com.aktcl.aron.core.sync.shell.PushShell
    @Inject lateinit var activityLog: com.aktcl.aron.core.sync.ActivityLog
    @Inject lateinit var telemetry: com.aktcl.aron.core.sync.DeviceTelemetry
    @Inject lateinit var imageCache: com.aktcl.aron.core.sync.ImageCache
    @Inject lateinit var skuPackshots: com.aktcl.aron.core.sync.SkuPackshots
    /** D-AMO-BUNDLE-01: the day-bundle download per user (F-SYS-006); the SR app has called it since its first build. */
    @Inject lateinit var bundleDownloaders: com.aktcl.aron.core.sync.BundleDownloaders
    private val packshotProvider by lazy { com.aktcl.aron.core.ui.aron.BitmapPackshotProvider(skuPackshots::bitmap, skuPackshots::cached) }
    @Inject lateinit var databases: com.aktcl.aron.core.database.UserDatabases
    @Inject lateinit var scheduler: com.aktcl.aron.core.sync.SyncScheduler
    @Inject lateinit var mediaShell: MediaShell
    @Inject lateinit var printerManager: com.aktcl.aron.core.printing.bt.PrinterManager
    @Inject lateinit var fixManager: com.aktcl.aron.core.geo.FixManager
    @Inject lateinit var deviceRuntime: com.aktcl.aron.core.sync.device.DeviceRuntime
    private val locationNotice by lazy { com.aktcl.aron.core.sync.LocationNotice({ databases.of(it) }, components.trustedClock, scheduler, com.aktcl.aron.core.sync.LocationNotice.offlineProbe(applicationContext)) }

    /** F-SYS-020: an update check on every resume (throttled to 12 h inside, cached offline). */
    /** D-AMO-BUNDLE-01: bumped on every resume; the day's bundle effect re-runs on it (a delta at most every 30 minutes, a full one on a new day). */
    private var resumeTick by mutableStateOf(0)

    override fun onResume() {
        super.onResume()
        resumeTick++
        lifecycleScope.launch { updateShell.check(atLogin = false) }
        pushShell.onResume() // N-038: a token not registered yet is tried again (local check first)
        lifecycleScope.launch { components.session.noteTimePassing() } // F-SYS-052: the offline window counts real uptime
        telemetry.sampleSoon() // F-SYS-081: a foreground event is a sample point
        lifecycleScope.launch { // F-SYS-024: today's sampling, then the app-open event
            val id = (components.session.settled() as? SessionState.Active)?.user?.userId ?: return@launch
            activityLog.refreshSampling(id)
            activityLog.log(id, "app", "open")
            // F-SYS-029: the cache cap from the user's bundle (cfg.app.image_cache_mb)
            runCatching {
                val db = databases.of(id)
                com.aktcl.aron.core.sync.SessionSyncRunner.configInt(com.aktcl.aron.core.database.repo.ReferenceRepository(db).config(com.aktcl.aron.core.sync.ImageCache.CFG_CAP_MB, com.aktcl.aron.core.sync.SyncEngine.iso(components.trustedClock.nowMs())))
            }.getOrNull()?.let { imageCache.setCapMb(it) }
        }
    }

    /** F-SYS-024: the buffered events become one outbox row when the app leaves the screen (they ride the next upload). */
    override fun onStop() {
        super.onStop()
        val id = (components.session.state.value as? SessionState.Active)?.user?.userId ?: return
        activityLog.log(id, "app", "close")
        activityLog.flushSoon(id) // the log's own scope: onDestroy right after must not cancel the write
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Calm Glass light theme: dark status and navigation bar icons over the light page (docs/32 s2a legibility).
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply { isAppearanceLightStatusBars = true; isAppearanceLightNavigationBars = true }
        val language = AppLocale.current(this)
        val onLanguageSelect: (AppLanguage) -> Unit = { if (AppLocale.set(this, it)) recreate() }
        val versionName = BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")"
        setGatedContent {
            // PARITY-SPEC s2.6: pack pictures of the Stock and Sale rows (thumbnail cache, then the dev-only bundled art).
            androidx.compose.runtime.CompositionLocalProvider(com.aktcl.aron.core.ui.aron.LocalPackshotProvider provides packshotProvider) {
            var sunlight by remember { mutableStateOf(false) }
            AronTheme(language, sunlight = sunlight) {
                Box(Modifier.fillMaxSize().aronPageBackground()) {
                    val state by components.session.state.collectAsStateWithLifecycle()
                    when (val s = state) {
                        SessionState.Restoring -> Unit // AUD-PERF-05: the background is the splash for the few ms of the restore
                        SessionState.LoggedOut -> com.aktcl.aron.feature.auth.EnrolmentGate(
                            // Enrolment (docs/24 s10.4) before the first login of a new install; never in a signed-in day.
                            status = { com.aktcl.aron.feature.auth.EnrolStatus(deviceEnrolment.enrolled(), deviceEnrolment.pending(), deviceEnrolment.refusedCode(), components.session.deviceManagement()) },
                            submit = deviceEnrolment::submit,
                            appTitle = stringResource(R.string.app_name),
                            onLanguageSelect = onLanguageSelect,
                        ) { onEnrol ->
                            // The bind step (OTP from /device-otp) follows the first login of an enrolled phone.
                            val vm = viewModel { LoginViewModel(components.session::login).also { it.bind = components.session::bindDevice } }
                            // R1: the footer reads "ARON AMO v<version>", never the vendor credit
                            LoginScreen(vm, stringResource(R.string.app_name), versionName, onLanguageSelect, onEnrol, variant = com.aktcl.aron.feature.auth.LoginVariant.Amo, footerText = stringResource(com.aktcl.aron.feature.amo.R.string.amo_shell_login_footer, BuildConfig.VERSION_NAME))
                        }
                        is SessionState.Active -> AronTheme(language, sunlight = sunlight, amo = true) { // D-AMO-MAN-03: the AMO look on every signed-in screen
                            // F-SYS-022: AMO keeps its data; it keeps uploading.
                            val logoutFlow = remember(s.user.userId) { shellLogout.flow(AppRole.AMO, s.user.userId) }
                            var unsent by remember { mutableStateOf<Int?>(null) }
                            unsent?.let { n -> UnsentItemsDialog(n, onSyncNow = { logoutFlow.syncNow(); unsent = null }, onCancel = { unsent = null }) }
                            val logoutTap: () -> Unit = {
                                    lifecycleScope.launch {
                                        // A failed count or a logout already running throws: refuse this tap, never crash.
                                        try {
                                        when (val c = logoutFlow.check()) {
                                            is LogoutCheck.Refused -> unsent = c.unsent
                                            is LogoutCheck.Proceed -> {
                                                // The kept copies of the zone's lists (sales, stock, tasks) do not outlive the sign-in.
                                                (components.session.state.value as? SessionState.Active)?.user?.userId?.let { java.io.File(cacheDir, "amo_api_$it").deleteRecursively() }
                                                when (val r = logoutFlow.logout()) {
                                                is LogoutResult.Refused -> unsent = r.unsent
                                                is LogoutResult.WipeIncomplete -> Toast.makeText(this@MainActivity, SystemR.string.logout_wipe_incomplete, Toast.LENGTH_LONG).show()
                                                else -> Unit
                                                }
                                            }
                                        }
                                        } catch (e: kotlinx.coroutines.CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            Toast.makeText(this@MainActivity, SystemR.string.logout_failed, Toast.LENGTH_LONG).show()
                                        }
                                    }
                            }
                            // The bundle head check of Day 1 stays the source of the status row; nothing on Home waits for it.
                            val vm = viewModel(key = "home-" + s.user.userId) {
                                // conditional on the held bundle: a phone that has today's bundle gets a 304, not the whole zone again
                                HomePlaceholderViewModel(System::currentTimeMillis) {
                                    components.syncApi.bundle(ifNoneMatch = runCatching { com.aktcl.aron.core.database.repo.ReferenceRepository(databases.of(s.user.userId)).etag() }.getOrNull())
                                }
                            }
                            val home by vm.state.collectAsStateWithLifecycle()
                            val sunlightPref = remember(s.user.userId) { SunlightPreference(applicationContext, s.user.userId.toString()) }
                            LaunchedEffect(s.user.userId) { sunlight = sunlightPref.enabled }
                            // F-AMO-001: the Outlet badge and the menu variant come from the stored supervisor section (local read).
                            var reach by remember(s.user.userId) { mutableStateOf(com.aktcl.aron.feature.amo.AmoReach.NONE) }
                            // D-AMO-BUNDLE-01: bumped when the day's bundle was applied to Room, so the zone line and the menu re-read it.
                            var bundleTick by remember(s.user.userId) { mutableStateOf(0) }
                            LaunchedEffect(s.user.userId, home.bundle, bundleTick) {
                                reach = runCatching {
                                    com.aktcl.aron.feature.amo.AmoReach.parse(com.aktcl.aron.core.database.repo.ReferenceRepository(databases.of(s.user.userId)).section("supervisor"), s.user.userId)
                                }.getOrDefault(com.aktcl.aron.feature.amo.AmoReach.NONE)
                            }
                            // F-AMO-003: the day object (attendance first); one per user, restored from Room after a kill.
                            var day by remember(s.user.userId) { mutableStateOf<AmoDay?>(null) }
                            LaunchedEffect(s.user.userId) {
                                val d = AmoDay(
                                    s.user.userId, applicationContext, databases.of(s.user.userId), components, scheduler, fixManager, printerManager, s.user.fullName,
                                    runCatching { com.aktcl.aron.core.database.repo.MemoNumbering(s.user.username, s.user.bindOrdinal ?: 0, s.user.memoSeqBlockSize ?: 500) }.getOrNull(), deviceRuntime,
                                )
                                runCatching { d.reload() }
                                // D-AGATE-15: the day's resume (a forgotten day's close makes one location attempt) never delays the shell: the gate starts closed and follows
                                launch { d.resumeDaySafely() }
                                // F-SYS-030/010: the camera and this user's photo queue (Manual Override, Update Base, outlet requests).
                                runCatching { d.attachMedia(mediaShell.componentsFor(s.user.userId, d::businessDate)) }
                                day = d
                            }
                            // D-AMO-SHELL-10/11: the four Home target cards (`GET /v1/supervisor/call-targets`), read in the background after sign-in, whenever
                            // a bundle is applied and on resume while the numbers are stale or failed; never in the way of the screen. The kept copy (Room, else
                            // the last good values) is held per MONTH inside CachedCallTargets, so a failed read never blanks the cards and never shows another month.
                            var targets by remember(s.user.userId) { mutableStateOf<com.aktcl.aron.feature.amo.CallTargets?>(null) }
                            val dayScopeForResume = androidx.compose.runtime.rememberCoroutineScope()
                            var targetsStatus by remember(s.user.userId) { mutableStateOf(com.aktcl.aron.feature.amo.CallTargetsStatus.Fresh) }
                            var targetsRetryTick by remember(s.user.userId) { mutableStateOf(0) }
                            // coming back to the foreground: a session left open across Dhaka midnight shows the new date; a stale or failed card set tries again (8 s cap, no polling)
                            androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                                vm.onResume()
                                // a session left open across Dhaka midnight: yesterday's check-in must not read as today's (rule 1); the AMO had no boundary handling at all
                                day?.let { d -> dayScopeForResume.launch { d.resumeDaySafely() } }
                                if (targetsStatus != com.aktcl.aron.feature.amo.CallTargetsStatus.Fresh) targetsRetryTick++
                            }
                            // ONE timer for the next Dhaka midnight (no one-minute tick): the day state refreshes then, as the SR boundary effect does; the resume above covers the rest
                            var boundaryTick by remember(s.user.userId) { mutableStateOf(0) }
                            LaunchedEffect(day, boundaryTick) {
                                val d = day ?: return@LaunchedEffect
                                kotlinx.coroutines.delay(d.millisToNextMidnight())
                                d.resumeDaySafely()
                                boundaryTick++
                            }
                            // D-LEAD-PREREQ-03 ruling 1: the automatic close of a day waits for an open call or memo edit and runs when that work ends
                            val amoCallOpen = day?.visitSession?.current?.collectAsStateWithLifecycle()?.value != null
                            val amoEditOpen = day?.sale?.flow?.state?.collectAsStateWithLifecycle()?.value?.let { it.draft?.edit != null && it.committed == null } == true
                            var amoWasOpen by remember(s.user.userId) { mutableStateOf(false) }
                            LaunchedEffect(day, amoCallOpen, amoEditOpen) {
                                val d = day ?: return@LaunchedEffect
                                if (amoCallOpen || amoEditOpen) { amoWasOpen = true; runCatching { d.refreshDayGate() } }
                                else if (amoWasOpen) { amoWasOpen = false; d.resumeDaySafely() }
                            }
                            LaunchedEffect(day, home.businessDate, bundleTick, targetsRetryTick) {
                                val d = day ?: return@LaunchedEffect
                                val r = runCatching { d.callTargets.load(home.businessDate.take(7)) }.getOrNull() ?: return@LaunchedEffect
                                targets = r.targets
                                targetsStatus = r.status
                            }
                            // D-AMO-BUNDLE-01 (F-SYS-006): the day's bundle goes into Room in the background, as the SR app does at day start
                            // and on resume: the full bundle when this phone holds none for today, otherwise a delta at most every 30 minutes.
                            // The screens already show the local data; Stock and the zone line re-read when a bundle was applied.
                            LaunchedEffect(day, resumeTick) {
                                val d = day ?: return@LaunchedEffect
                                val outcome = d.downloadBundle(bundleDownloaders)
                                if (outcome == com.aktcl.aron.core.sync.BundleOutcome.APPLIED || outcome == com.aktcl.aron.core.sync.BundleOutcome.PREFETCH_PROMOTED) bundleTick++
                            }
                            val dayScope = rememberCoroutineScope()
                            val screens: Map<AmoScreen, @Composable (() -> Unit) -> Unit> = day?.let { d ->
                                mapOf<AmoScreen, @Composable (() -> Unit) -> Unit>(
                                    AmoScreen.SALES_SUBMIT to { back ->
                                        com.aktcl.aron.feature.amo.AmoFrame(stringResource(com.aktcl.aron.feature.home.R.string.hm_tile_sales_submit), back, icon = com.aktcl.aron.core.ui.R.drawable.aron_art_sales_submit) { val nav = com.aktcl.aron.feature.amo.LocalAmoNavigate.current; AmoSubmitHost(d, onSupport = { nav(AmoScreen.SUPPORT) }) }
                                    },
                                    AmoScreen.SUPPORT to { back ->
                                        com.aktcl.aron.feature.amo.AmoFrame(stringResource(com.aktcl.aron.feature.home.R.string.set_support), back, icon = com.aktcl.aron.core.ui.R.drawable.aron_ic_gear) { SupportHost(systemShell, d.userId, versionName) }
                                    },
                                    // D-PRINT-02: the same diagnostics as the SR app; no HoldPrinter, the screen opens its own link
                                    AmoScreen.PRINTER to { back ->
                                        com.aktcl.aron.feature.amo.AmoFrame(stringResource(com.aktcl.aron.feature.home.R.string.set_printer), back, icon = com.aktcl.aron.core.ui.R.drawable.aron_ic_gear) {
                                            com.aktcl.aron.core.printing.ui.PrinterDiagnosticsScreen(printerManager, versionName)
                                        }
                                    },
                                    AmoScreen.OUTLET to { back -> AmoOutletHub(d, back) },
                                    AmoScreen.REPORT to { back -> AmoReportHub(d, back) },
                                    // D-AMO-MAN-02: one Home tile per destination; the hosts open straight on the tile's own screen
                                    AmoScreen.TEAM_LOCATION to { back -> AmoTeamHub(d, reach, back, start = AmoLeaf.TEAM_LOCATION) },
                                    AmoScreen.TEAM_PERFORMANCE to { back -> AmoTeamHub(d, reach, back, start = AmoLeaf.TEAM_PERFORMANCE) },
                                    AmoScreen.TASK_DELEGATION to { back -> AmoTeamHub(d, reach, back, start = AmoLeaf.TASK_DELEGATION) },
                                    AmoScreen.LIVE_DASHBOARD to { back -> AmoTeamHub(d, reach, back, start = AmoLeaf.LIVE_DASHBOARD) },
                                    AmoScreen.SR_STOCK to { back -> AmoTeamHub(d, reach, back, start = AmoLeaf.SR_STOCK) },
                                    AmoScreen.EXCEPTIONS to { back -> AmoTeamHub(d, reach, back, startExceptions = true) },
                                    AmoScreen.SALES_JOURNEY to { back -> AmoJourneyHost(d, back) },
                                    AmoScreen.ASTHA to { back -> AmoAsthaHost(d, back) }, // item 38: read-only, no gift selection or redemption
                                    AmoScreen.STOCK to { back -> AmoSaleHub(d, back, start = AmoLeaf.STOCK) },
                                    AmoScreen.SALE to { back -> AmoSaleHub(d, back, start = AmoLeaf.SALE) },
                                    AmoScreen.MEMO to { back -> AmoSaleHub(d, back, start = AmoLeaf.MEMO) },
                                    AmoScreen.SUMMARY to { back -> AmoSaleHub(d, back, start = AmoLeaf.SUMMARY) },
                                    AmoScreen.CONTROL_CALL to { back -> ControlCallHost(d, back) },
                                    AmoScreen.JOINT_CALL to { back -> ControlCallHost(d, back, kind = com.aktcl.aron.feature.amo.AmoVisitKind.JOINT_CALL) },
                                    AmoScreen.ATTENDANCE to { back ->
                                        val attendance by d.attendance.state.collectAsStateWithLifecycle()
                                        // D-NIGHT-CHECKOUT-01: the local Sales Submit is read on every visit (also back from Sales Submit)
                                        LaunchedEffect(d) { d.attendance.refreshSubmit() }
                                        val navigate = com.aktcl.aron.feature.amo.LocalAmoNavigate.current
                                        // screenshots 14 to 16: the user card "<name> (<username>)" over "<zone> AMO, <date>"
                                        val attendanceHeader = com.aktcl.aron.feature.amo.AmoHomeHeader.of(HomeUser(s.user.fullName, s.user.username, s.user.role, false, false, false), home.businessDate, reach.zoneName, stringResource(com.aktcl.aron.feature.amo.R.string.amo_shell_header_zone), stringResource(com.aktcl.aron.feature.amo.R.string.amo_shell_header_plain))
                                        val rolloverText = com.aktcl.aron.feature.attendance.rolloverNoticeText(d.rolloverNotice.collectAsStateWithLifecycle().value)
                                        val gateNotice = d.dayGate.collectAsStateWithLifecycle().value.takeIf { it == com.aktcl.aron.core.database.repo.AttendanceRefusal.NOT_CHECKED_IN || it == com.aktcl.aron.core.database.repo.AttendanceRefusal.CHECKED_OUT }
                                        com.aktcl.aron.core.ui.aron.NoticesAbovePage(rolloverText != null || gateNotice != null || attendance.checkOutBlockedBy != null, {
                                            // what the phone did after Dhaka midnight: told here and on Home until the rep has seen this screen
                                            rolloverText?.let { t ->
                                                com.aktcl.aron.core.ui.AronBanner(t, kind = com.aktcl.aron.core.ui.BannerKind.Warning)
                                                androidx.compose.runtime.DisposableEffect(Unit) { onDispose { d.dismissRolloverNotice() } }
                                            }
                                            // the check-in gate's reason on the Attendance screen, both ways (D-LEAD-PREREQ-04 step 3 S7): check in first, or the day is over after the check-out
                                            when (gateNotice) {
                                                com.aktcl.aron.core.database.repo.AttendanceRefusal.NOT_CHECKED_IN -> com.aktcl.aron.core.ui.AronBanner(stringResource(com.aktcl.aron.feature.attendance.R.string.att_gate_notice), kind = com.aktcl.aron.core.ui.BannerKind.Warning)
                                                com.aktcl.aron.core.database.repo.AttendanceRefusal.CHECKED_OUT -> com.aktcl.aron.core.ui.AronBanner(stringResource(com.aktcl.aron.feature.attendance.R.string.att_gate_out_body), kind = com.aktcl.aron.core.ui.BannerKind.Info)
                                                else -> Unit
                                            }
                                            // a call or a memo edit still open refuses the check-out (it submits the day), and says so (D-AGATE-06)
                                            attendance.checkOutBlockedBy?.let { w ->
                                                com.aktcl.aron.core.ui.AronBanner(
                                                    stringResource(if (w == com.aktcl.aron.feature.attendance.OpenWork.OPEN_CALL) com.aktcl.aron.feature.attendance.R.string.att_checkout_open_call else com.aktcl.aron.feature.attendance.R.string.att_checkout_open_edit),
                                                    kind = com.aktcl.aron.core.ui.BannerKind.Warning,
                                                )
                                            }
                                        }) {
                                                com.aktcl.aron.feature.amo.AmoAttendance(
                                                    attendance, d.checkoutAtLabel(), onCheckIn = { dayScope.launch { d.attendance.checkIn() } },
                                                    onCheckOut = { dayScope.launch { d.attendance.checkOut() } }, onBack = back,
                                                    onOpenSalesSubmit = { navigate(AmoScreen.SALES_SUBMIT) },
                                                    offline = !d.online(),
                                                    userTitle = attendanceHeader.title, userSubtitle = attendanceHeader.subtitle,
                                                )
                                        }
                                    },
                                )
                            } ?: emptyMap()
                            // The UI mirror of the check-in gate (D-OWNER-PREREQ-01 rule 1): the operational screens show "check in first" (or "checked out")
                            // until the day has an open check-in. The write layer refuses regardless; reading screens and Sales Submit stay open.
                            val gateNow by (day?.dayGate ?: remember { kotlinx.coroutines.flow.MutableStateFlow<com.aktcl.aron.core.database.repo.AttendanceRefusal?>(null) }).collectAsStateWithLifecycle()
                            val openCallNow by (day?.visitSession?.current ?: remember { kotlinx.coroutines.flow.MutableStateFlow<com.aktcl.aron.feature.outlet.OpenVisit?>(null) }).collectAsStateWithLifecycle()
                            // D-LEAD-PREREQ-04 (step 3 S7): only the screens that exist to write (stock, sale, the two calls) are closed; the reading screens (outlet, tasks, SR stock, exceptions) stay open before check-in, their writes are refused by the write layer
                            val gatedScreens = setOf(AmoScreen.STOCK, AmoScreen.SALE, AmoScreen.CONTROL_CALL, AmoScreen.JOINT_CALL)
                            val writeGuardedScreens = setOf(AmoScreen.OUTLET, AmoScreen.TASK_DELEGATION, AmoScreen.SR_STOCK, AmoScreen.EXCEPTIONS)
                            val gatedScreensMap: Map<AmoScreen, @Composable (() -> Unit) -> Unit> = screens.mapValues { (k, content) ->
                                // D-AGATE-15 (T4): these screens READ before check-in but also WRITE; every write button refuses with the named reason (never a generic failure afterwards)
                                if (k in writeGuardedScreens) { back: () -> Unit ->
                                    val earlierOutletName by produceState<String?>(null, openCallNow?.outletId) { value = openCallNow?.outletId?.let { id -> runCatching { databases.of(s.user.userId).referenceDao().outlet(id)?.name }.getOrNull() } }
                                    val navigate = com.aktcl.aron.feature.amo.LocalAmoNavigate.current
                                    com.aktcl.aron.feature.attendance.ProvideWriteGuard(gateNow, earlierOutletName, onCheckIn = { navigate(AmoScreen.ATTENDANCE) }) { content(back) }
                                } else if (k !in gatedScreens) content else { back: () -> Unit ->
                                    val why = gateNow
                                    // D-LEAD-PREREQ-04 ruling 4: an earlier day's open call is the only thing that works; the call's own screens stay open
                                    val earlierCall = why == com.aktcl.aron.core.database.repo.AttendanceRefusal.EARLIER_CALL_OPEN
                                    val earlierOutlet by produceState<String?>(null, openCallNow?.outletId) { value = openCallNow?.outletId?.let { id -> runCatching { databases.of(s.user.userId).referenceDao().outlet(id)?.name }.getOrNull() } }
                                    if (why == null || (earlierCall && k in setOf(AmoScreen.CONTROL_CALL, AmoScreen.JOINT_CALL, AmoScreen.SALE))) content(back) else {
                                        val navigate = com.aktcl.aron.feature.amo.LocalAmoNavigate.current
                                        com.aktcl.aron.feature.amo.AmoFrame(stringResource(if (earlierCall) com.aktcl.aron.feature.attendance.R.string.att_gate_earlier_title else com.aktcl.aron.feature.attendance.R.string.att_gate_title), back) {
                                            // D-AGATE-19: the gate with its failure and refusal texts (see AmoCheckInGate)
                                            AmoCheckInGate(
                                                day, why, canCloseCall = openCallNow != null && (earlierCall || k in setOf(AmoScreen.CONTROL_CALL, AmoScreen.JOINT_CALL, AmoScreen.SALE)),
                                                earlierOutlet = earlierOutlet, onCheckIn = { navigate(AmoScreen.ATTENDANCE) }, onCallClosed = { back() },
                                            )
                                        }
                                    }
                                }
                            }
                            val updateState by updateShell.state.collectAsStateWithLifecycle()
                            // F-SYS-075: the location notice first.
                            // D-AGATE-22/25 (item 5): the lock-out fallback state; while it shows Back does nothing and the screens below are hidden from TalkBack (the screen itself takes every touch)
                            val closeLockout by (day?.closeLockout ?: remember { kotlinx.coroutines.flow.MutableStateFlow<com.aktcl.aron.feature.attendance.DayCloseFailure?>(null) }).collectAsStateWithLifecycle()
                            var tryingAgain by remember { mutableStateOf(false) }
                            androidx.activity.compose.BackHandler(enabled = closeLockout != null) { }
                            Box(Modifier.fillMaxSize().then(if (closeLockout != null) Modifier.clearAndSetSemantics { } else Modifier)) {
                            com.aktcl.aron.feature.auth.LocationNoticeGate(
                                key = s.user.userId,
                                load = { locationNotice.state(s.user.userId).let { com.aktcl.aron.feature.auth.NoticeNeed(it.needed, it.required) } },
                                accept = { shownAt -> locationNotice.accept(s.user.userId, language.tag, shownAt) },
                                nowMs = components.trustedClock::nowMs,
                                onLogout = { logoutTap() },
                            ) {
                            UpdateHost(updateShell, dayOpen = { false }, serverSaidTooOld = s.updateRequired, onLogout = { logoutTap() }) { AmoApp(
                                user = HomeUser(
                                    fullName = s.user.fullName,
                                    username = s.user.username,
                                    role = s.user.role,
                                    offline = s.mode == UnlockMode.OFFLINE,
                                    reauthRequired = s.reauthRequired,
                                    updateRequired = s.updateRequired,
                                ),
                                businessDate = home.businessDate,
                                bundle = home.bundle,
                                versionText = versionName,
                                onLanguageSelect = onLanguageSelect,
                                onLogout = { logoutTap() },
                                sunlight = sunlight,
                                onSunlight = { on -> sunlight = on; sunlightPref.enabled = on },
                                onUpdate = { updateShell.openPage() },
                                reach = reach, screens = gatedScreensMap, gateLocked = if (gateNow != null && gateNow != com.aktcl.aron.core.database.repo.AttendanceRefusal.EARLIER_CALL_OPEN) gatedScreens else emptySet(), targets = targets, targetsStatus = targetsStatus,
                                updateAvailable = updateState is com.aktcl.aron.core.system.update.UpdateState.Available,
                                // tso-manual X4a (R-W-11, A3 ask 1): the routes closed by the zone's Final Submit; empty while all are open
                                banners = amoParallelRunBanners(day) + amoDayLockBanners(day) + amoRolloverBanners(day),
                            ) }
                            }
                            }

                            // D-AGATE-22 (item 5): the lock-out fallback (see SrApp): a forgotten day or an earlier call that kept failing to close is a plain full-screen message with a short code and Try again
                            closeLockout?.let { f ->
                                com.aktcl.aron.feature.attendance.DayCloseFailedScreen(f.code, tryingAgain, onTryAgain = {
                                    dayScope.launch { tryingAgain = true; try { day?.resumeDaySafely() } finally { tryingAgain = false } }
                                })
                            }
                        }
                    }
                }
            }
        }
        }
    }
}
