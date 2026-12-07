package com.aktcl.aron.sr

import android.app.Application
import androidx.work.Configuration
import com.aktcl.aron.core.sync.AronWorkerFactory
import com.aktcl.aron.core.sync.ConnectivityFlush
import com.aktcl.aron.core.sync.WorkManagerSyncScheduler
import com.aktcl.aron.core.sync.device.DeviceRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

/** WorkManager is initialised on demand with the app's worker factory (the default initializer is removed in the manifest). */
@HiltAndroidApp
class AronSRApplication : Application(), Configuration.Provider {
    @Inject lateinit var workerFactory: AronWorkerFactory
    @Inject lateinit var errorReporter: com.aktcl.aron.core.sync.ErrorReporter
    @Inject lateinit var connectivityFlush: ConnectivityFlush
    @Inject lateinit var deviceRuntime: DeviceRuntime
    @Inject lateinit var deviceEnrolment: com.aktcl.aron.core.sync.device.DeviceEnrolment
    @Inject lateinit var syncScheduler: WorkManagerSyncScheduler
    @Inject lateinit var updateShell: com.aktcl.aron.core.sync.shell.UpdateShell
    @Inject lateinit var pushShell: com.aktcl.aron.core.sync.shell.PushShell
    @Inject lateinit var sessionComponents: com.aktcl.aron.core.session.SessionComponents
    @Inject lateinit var mediaShell: MediaShell
    @Inject lateinit var systemShell: SystemShell

    override fun onCreate() {
        com.aktcl.aron.core.common.DebugStrictMode.install(BuildConfig.DEBUG) // before Hilt builds the graph on this thread
        // F-SYS-032: a crash while Hilt builds the graph is kept too (no file is written until a crash happens).
        com.aktcl.aron.core.sync.ErrorReporter.installEarly(
            com.aktcl.aron.core.sync.ErrorReporter.dirOf(this), BuildConfig.VERSION_NAME + "+" + BuildConfig.VERSION_CODE,
            bootCount = { android.provider.Settings.Global.getInt(contentResolver, android.provider.Settings.Global.BOOT_COUNT, 0) },
        )
        com.aktcl.aron.rules.EntryUnits.fieldCountsInBaseUnits = true
        super.onCreate()
        // Developer options gate (D-OWNER-MDM-02): built here, before ANY activity, so ActionGate guards writes from the first moment;
        // "Sync now" on the gate screen asks for an upload at once so queued records leave the phone while the gate is up.
        // The gate's lab grant is judged for THIS phone and THIS environment: the uuid and the API host are known before the first gate check after a cold start.
        com.aktcl.aron.core.system.integrity.IntegrityGates.deviceUuid = { runCatching { sessionComponents.deviceIdentity.deviceUuid }.getOrNull() }
        com.aktcl.aron.core.system.integrity.IntegrityGates.apiHost = { runCatching { sessionComponents.apiClient.origin.url.host }.getOrNull() }
        com.aktcl.aron.core.system.integrity.IntegrityGates.install(this) {
            val id = (sessionComponents.session.state.value as? com.aktcl.aron.core.session.SessionState.Active)?.user?.userId
            if (id != null) syncScheduler.requestSync(id, com.aktcl.aron.contract.SyncTrigger.MANUAL)
        }
        errorReporter.start(this, CoroutineScope(SupervisorJob() + Dispatchers.Default)) // F-SYS-032, first: crashes from here on are kept
        com.aktcl.aron.core.printing.diag.CrashLog.install(this, BuildConfig.VERSION_NAME + "+" + BuildConfig.VERSION_CODE) // owner P0 2026-10-24: last crash in Settings → Printer → Export
        ConnectivityFlush.register(this, connectivityFlush) // T3: flush on reconnect while the process lives
        // DPC: trusted clock and calendar, re-apply the stored policy; integrity evidence after each online login.
        // Off the main thread; nothing here touches the network or waits for it.
        // Enrolment (docs/24 s10.4): the QR path's coordinator, the device UUID repair, a pending enrolment run. No sale waits.
        deviceEnrolment.install(CoroutineScope(SupervisorJob() + Dispatchers.Default))
        deviceRuntime.start(CoroutineScope(SupervisorJob() + Dispatchers.Default), syncScheduler)
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch { // AUD-PERF-05 timing for D-PERF-05 (logcat AronPerf)
            sessionComponents.session.settled()
            android.util.Log.i("AronPerf", "session_restore ms=" + sessionComponents.session.restoreTookMs)
        }
        // F-SYS-020: an update check after every online login (the 12 h throttle is skipped at login); resume checks too.
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            sessionComponents.session.onlineLogins.collect { updateShell.check(atLogin = true) }
        }
        // N-038: push nudges (token for the signed-in user, notices, jittered pulls); off without google-services.json.
        pushShell.install()
        // Photos (F-SYS-010): every user's queue uploads on its own job, whoever is signed in; no network work here.
        mediaShell.install()
        // PDA to Support (F-SYS-021): the worker finds the signed-in user's queue; no network work here.
        systemShell.install()
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()
}
