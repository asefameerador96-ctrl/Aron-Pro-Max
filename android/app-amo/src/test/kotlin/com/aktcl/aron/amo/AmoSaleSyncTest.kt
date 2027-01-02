package com.aktcl.aron.amo

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aktcl.aron.contract.SyncTrigger
import com.aktcl.aron.core.sync.SyncScheduler
import com.aktcl.aron.rules.QtyUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** D-AMO-SALE-SYNC-01: the save itself asks for the upload, before the print question and before the call closes; it used to wait for the periodic run. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class AmoSaleSyncTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val asked = java.util.concurrent.CopyOnWriteArrayList<SyncTrigger>()
    private lateinit var f: AmoLockFixture

    @Before fun setUp() {
        Dispatchers.setMain(MainLooperImmediate.dispatcher)
        f = AmoLockFixture(context, latePolicy = null, scheduler = object : SyncScheduler {
            override fun requestSync(userId: Long, trigger: SyncTrigger) { asked.add(trigger) }
        })
    }

    @After fun tearDown() { try { f.work.roomExecutor.release(); f.close() } finally { Dispatchers.resetMain() } }

    @Test fun savingTheSaleAsksForTheUploadAtOnceBeforeAnyCloseOrPrint() {
        val v = f.controlCall(); f.day.visitSession.restore(v)
        f.stockedCatalog()
        runBlocking { f.day.sale.prepare(); f.day.sale.flow.start(f.day.sale.saleVisit(v)); f.day.sale.flow.setQuantity(105, 2, QtyUnit.DOZEN) }
        asked.clear()
        runBlocking { f.day.sale.commitSale() }
        assertTrue("the memo is queued", f.db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM memo WHERE visit_client_uuid = '${v.visitUuid}'").use { it.moveToFirst(); it.getInt(0) } == 1)
        assertEquals("one request, made by the save itself, with no debounce", listOf(SyncTrigger.FOREGROUND), asked.toList())
        assertEquals("the call is still open: nothing waited for the close", 0, f.db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM visit_close WHERE visit_client_uuid = '${v.visitUuid}'").use { it.moveToFirst(); it.getInt(0) })
    }
}
