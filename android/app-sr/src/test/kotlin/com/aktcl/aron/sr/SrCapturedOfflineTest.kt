package com.aktcl.aron.sr

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

/**
 * Owner instruction 2026-12-07 (S4): every record's `captured_offline` is the phone's REAL connectivity at the moment the record is saved (a validated
 * network right now), never the sync state or the login mode. The same capture meta feeds every SR record, so the reports can split online and offline memos.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class SrCapturedOfflineTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var f: SrLockFixture

    @Before fun setUp() { Dispatchers.setMain(MainLooperImmediate.dispatcher); f = SrLockFixture(context, latePolicy = null, checkoutMinutes = 0) }
    @After fun tearDown() { f.close(); Dispatchers.resetMain() }

    private fun network(validated: Boolean) {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        if (validated) shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
    }

    @Test fun theMetaOfAnySavedRecordSaysOfflineWhenNoValidatedNetworkAndOnlineWhenThereIsOne() {
        network(validated = true)
        assertEquals("a validated network at the moment of saving: online", false, f.day.metaProvider.meta(0L).capturedOffline)
        network(validated = false)
        assertEquals("connected to a network that does not reach the server: offline", true, f.day.metaProvider.meta(0L).capturedOffline)
        network(validated = true)
        assertEquals("read at every save, not remembered", false, f.day.metaProvider.meta(0L).capturedOffline)
    }
}
