package com.aktcl.aron.feature.dayclose

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import com.aktcl.aron.core.database.AronDatabase
import com.aktcl.aron.core.sync.SubmitDigestSource
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.transform

/**
 * D-SUBMIT-LIVE-01: while Sales Submit is open, [onChange] runs when the connection comes or goes and when the phone's queue or the server totals
 * change. The page used to read both once, on opening: after a loss of signal it kept "Offline, 1 waiting" and a grey Sync data button although the
 * record had been sent. No polling (F-SYS-011): Android and Room say when something changed.
 */
@Composable
fun FollowSubmitState(db: AronDatabase, digests: SubmitDigestSource, onChange: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val latest by rememberUpdatedState(onChange)
    LaunchedEffect(db, digests) { submitChanges(db, validatedChanges(context)) { digests.connectionReturned() }.collect { latest() } }
}

/** One signal per burst: an upload of many records changes the queue many times. */
internal fun submitChanges(db: AronDatabase, connection: Flow<Boolean>, onReturned: () -> Unit): Flow<Unit> = merge(
    db.invalidationTracker.createFlow("outbox", "sync_meta", emitInitialState = false).map { },
    connection.distinctUntilChanged().map { if (it) onReturned() },
).conflate().transform { delay(SETTLE_MS); emit(Unit) }

/** True while the default network is validated; signal-strength callbacks repeat the same value and are dropped by the reader. */
private fun validatedChanges(context: Context): Flow<Boolean> = callbackFlow {
    val cm = context.getSystemService(ConnectivityManager::class.java)
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { trySend(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) }
        override fun onLost(network: Network) { trySend(false) }
    }
    runCatching { cm?.registerDefaultNetworkCallback(callback) }
    awaitClose { runCatching { cm?.unregisterNetworkCallback(callback) } }
}

private const val SETTLE_MS = 300L
