package com.aktcl.aron.sr

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.aktcl.aron.core.system.integrity.setGatedContent
import androidx.compose.foundation.layout.fillMaxSize

import com.aktcl.aron.core.ui.aronPageBackground
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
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
import com.aktcl.aron.feature.auth.LoginScreen
import com.aktcl.aron.feature.auth.LoginViewModel
import com.aktcl.aron.feature.home.HomeUser
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import com.aktcl.aron.core.database.UserDatabases
import com.aktcl.aron.core.geo.FixManager
import com.aktcl.aron.core.sync.SyncScheduler
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import javax.inject.Inject

/**
 * Single activity of ARON SR (docs/24 s5.1). Day-1 shell (N-001): login, then the home placeholder. The language is
 * applied in [attachBaseContext] so every string resource resolves in Bangla or English (docs/24 s5.6).
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var components: SessionComponents
    @Inject lateinit var deviceEnrolment: com.aktcl.aron.core.sync.device.DeviceEnrolment
    @Inject lateinit var databases: UserDatabases
    @Inject lateinit var scheduler: SyncScheduler
    @Inject lateinit var fixManager: FixManager
    @Inject lateinit var printerManager: com.aktcl.aron.core.printing.bt.PrinterManager
    @Inject lateinit var bundleDownloaders: com.aktcl.aron.core.sync.BundleDownloaders
    @Inject lateinit var deviceRuntime: com.aktcl.aron.core.sync.device.DeviceRuntime
    @Inject lateinit var resumeConfigCheck: com.aktcl.aron.core.sync.ResumeConfigCheck
    @Inject lateinit var mediaShell: MediaShell
    @Inject lateinit var contentShell: com.aktcl.aron.core.sync.ContentShell
    @Inject lateinit var systemShell: SystemShell
    @Inject lateinit var shellLogout: com.aktcl.aron.core.sync.shell.ShellLogout
    @Inject lateinit var updateShell: com.aktcl.aron.core.sync.shell.UpdateShell
    @Inject lateinit var pushShell: com.aktcl.aron.core.sync.shell.PushShell
    @Inject lateinit var activityLog: com.aktcl.aron.core.sync.ActivityLog
    @Inject lateinit var telemetry: com.aktcl.aron.core.sync.DeviceTelemetry
    @Inject lateinit var imageCache: com.aktcl.aron.core.sync.ImageCache
    @Inject lateinit var skuPackshots: com.aktcl.aron.core.sync.SkuPackshots
    private val packshotProvider by lazy { com.aktcl.aron.core.ui.aron.BitmapPackshotProvider(skuPackshots::bitmap, skuPackshots::cached) }
    private val locationNotice by lazy { com.aktcl.aron.core.sync.LocationNotice({ databases.of(it) }, components.trustedClock, scheduler, com.aktcl.aron.core.sync.LocationNotice.offlineProbe(applicationContext), enabledKey = "cfg.sr.location_notice_enabled", enabledDefault = false) }
    private var dayHolder: SrDayHolder? = null
    /** N-038: counts taps on a task notification; SrApp opens the task list on each new value. */
    private val openTasks = kotlinx.coroutines.flow.MutableStateFlow(0)

    private fun takePushIntent(intent: android.content.Intent?) {
        if (!com.aktcl.aron.core.sync.push.PushNotices.opensTasks(intent)) return
        intent?.removeExtra(com.aktcl.aron.core.sync.push.PushNotices.EXTRA_OPEN) // a recreate must not open it again
        openTasks.value += 1
        pushShell.openedTasks()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        takePushIntent(intent)
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    /** In front: the R9 config check (F-SYS-092) and the bundle delta (F-SYS-007); both launched, never awaited. */
    override fun onResume() {
        super.onResume()
        dayHolder?.day?.value?.let { it.launchConfigCheck(); it.launchDeltaRefresh(bundleDownloaders) }
        lifecycleScope.launch { updateShell.check(atLogin = false) } // F-SYS-020, throttled to 12 h inside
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

    /** F-SYS-022: SR keeps its data (it keeps uploading); a failure never crashes the app. */
    private fun srLogout(userId: Long) {
        lifecycleScope.launch {
            try {
                shellLogout.flow(com.aktcl.aron.core.system.logout.AppRole.SR, userId).logout()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                android.widget.Toast.makeText(this@MainActivity, com.aktcl.aron.core.system.R.string.logout_failed, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Calm Glass light theme: dark status and navigation bar icons over the light page (docs/32 s2a legibility).
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply { isAppearanceLightStatusBars = true; isAppearanceLightNavigationBars = true }
        if (savedInstanceState == null) takePushIntent(intent)
        val language = AppLocale.current(this)
        val onLanguageSelect: (AppLanguage) -> Unit = { if (AppLocale.set(this, it)) recreate() }
        val versionName = BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")"
        setGatedContent {
            // PARITY-SPEC s2.6: pack pictures of the Stock and Sale rows (thumbnail cache, then the dev-only bundled art).
            androidx.compose.runtime.CompositionLocalProvider(
                com.aktcl.aron.core.ui.aron.LocalPackshotProvider provides packshotProvider,
                com.aktcl.aron.core.system.permission.LocalManualPermissionLook provides true,
                com.aktcl.aron.core.ui.LocalSrManualLook provides true,
            ) {
            var sunlight by remember { mutableStateOf(false) }
            AronTheme(language, sunlight = sunlight) {
                // The page (tokens s2.1): the calm gradient and glows behind every screen; no Surface colour may paint over it.
                androidx.compose.foundation.layout.Box(modifier = Modifier.fillMaxSize().aronPageBackground()) {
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
                            // SR manual 03/04 (D-SR-MAN-S1-01): the manual login and OTP; the footer shows the version name only ("SR App (version - x)")
                            LoginScreen(vm, stringResource(R.string.app_name), BuildConfig.VERSION_NAME, onLanguageSelect, onEnrol, variant = com.aktcl.aron.feature.auth.LoginVariant.Sr)
                        }
                        is SessionState.Active -> {
                            val holder = viewModel(key = "sr-day-" + s.user.userId) { SrDayHolder() }.also { dayHolder = it }
                            val day by holder.day.collectAsStateWithLifecycle()
                            LaunchedEffect(s.user.userId) {
                                if (holder.day.value == null) {
                                    holder.day.value = SrDay(
                                        s.user.userId, applicationContext, databases.of(s.user.userId), components, scheduler, fixManager, printerManager, s.user.fullName,
                                        runCatching { com.aktcl.aron.core.database.repo.MemoNumbering(s.user.username, s.user.bindOrdinal ?: 0, s.user.memoSeqBlockSize ?: 500) }.getOrNull(),
                                        deviceRuntime, resumeConfigCheck,
                                    ).also { d ->
                                        d.launchDayConfigRefresh()
                                        // F-SYS-030/010: the camera and this user's photo queue (opened before the day is shown).
                                        d.attachMedia(mediaShell.componentsFor(s.user.userId, d::businessDate))
                                        d.contentFile = { item -> contentShell.assets.file(item) }
                                    }
                                }
                            }
                            val sunlightPref = remember(s.user.userId) { com.aktcl.aron.core.ui.SunlightPreference(applicationContext, s.user.userId.toString()) }
                            LaunchedEffect(s.user.userId) { sunlight = sunlightPref.enabled }
                            // F-SYS-020: an open day (checked in, not submitted) is never interrupted by a required update.
                            // F-SYS-075: the location notice before anything else of the day (no sale before acceptance when required).
                            day?.let { d -> SrLocationGates(notice = { inner -> com.aktcl.aron.feature.auth.LocationNoticeGate(
                                key = s.user.userId,
                                load = { locationNotice.state(s.user.userId).let { com.aktcl.aron.feature.auth.NoticeNeed(it.needed, it.required) } },
                                accept = { shownAt -> locationNotice.accept(s.user.userId, language.tag, shownAt) },
                                nowMs = components.trustedClock::nowMs,
                                onLogout = { srLogout(s.user.userId) },
                                content = inner,
                            ) }) { UpdateHost(updateShell, dayOpen = { d.dayOpen() }, serverSaidTooOld = s.updateRequired, onLogout = { srLogout(s.user.userId) }) {
                                SrApp(
                                    day = d,
                                    user = HomeUser(
                                        fullName = s.user.fullName, username = s.user.username, role = s.user.role,
                                        offline = s.mode == UnlockMode.OFFLINE, reauthRequired = s.reauthRequired, updateRequired = s.updateRequired,
                                    ),
                                    health = null, versionText = versionName,
                                    onLanguageSelect = onLanguageSelect,
                                    updateShell = updateShell, mediaShell = mediaShell,
                                    // F-SYS-022: SR keeps its data (it keeps uploading); the flow schedules the upload.
                                    onLogout = { srLogout(s.user.userId) },
                                    onOtherTile = { },
                                    sunlight = sunlight,
                                    onSunlight = { on -> sunlight = on; sunlightPref.enabled = on },
                                    startBundleDownload = { day?.downloadBundle(bundleDownloaders) },
                                    openTasks = openTasks,
                                    shell = systemShell,
                                )
                            } } }
                            // Drawn after the screens so the camera covers them while a capture is open (F-SYS-030).
                            day?.media?.let { com.aktcl.aron.core.media.CameraCaptureOverlay(it.camera) }
                        }
                    }
                }
            }
        }
        }
    }
}
