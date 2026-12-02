package com.aktcl.aron.feature.sale.domain

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aktcl.aron.core.common.ClientIds
import com.aktcl.aron.core.database.AronDatabase
import com.aktcl.aron.core.database.repo.CaptureRepository
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * D-GEOCALL-03: the cheap connection facts of a closing call. Pure assembly (what is unknown is left out, no speed member exists), and the close stores
 * the facts on the `visit_close` row and sends them in its outbox payload; a probe that throws or finds nothing never costs the close.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class CallConnectionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, AronDatabase::class.java).allowMainThreadQueries().build()
    @After fun tearDown() = db.close()

    private fun obj(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject

    @Test fun netTypeFollowsTheTransportsOfTheActiveNetwork() {
        assertEquals("none", CallConnectionJson.netType(false, false, false, false))
        assertEquals("wifi", CallConnectionJson.netType(true, true, true, false))
        assertEquals("cellular", CallConnectionJson.netType(true, false, true, false))
        assertEquals("ethernet", CallConnectionJson.netType(true, false, false, true))
        assertEquals("other", CallConnectionJson.netType(true, false, false, false))
    }

    @Test fun aSignalOutsideTheContractRangeIsNoFact() {
        assertEquals(-87, CallConnectionJson.signalDbm(-87))
        assertNull(CallConnectionJson.signalDbm(Int.MIN_VALUE)) // the platform's "unspecified"
        assertNull(CallConnectionJson.signalDbm(15))
        assertNull(CallConnectionJson.signalDbm(null))
    }

    @Test fun theObjectCarriesOnlyWhatIsKnownAndNoSpeed() {
        val full = obj(CallConnectionJson.build("cellular", true, -91, true, 23.7938, 90.4042, 12.5))
        assertEquals("cellular", full["net_type"]!!.jsonPrimitive.content)
        assertTrue(full["online"]!!.jsonPrimitive.boolean)
        assertEquals(-91, full["signal_dbm"]!!.jsonPrimitive.int)
        assertTrue(full["printer_connected"]!!.jsonPrimitive.boolean)
        assertEquals(23.7938, full["print_lat"]!!.jsonPrimitive.double, 1e-9)
        assertEquals(12.5, full["print_accuracy_m"]!!.jsonPrimitive.double, 1e-9)
        assertTrue(full.keys.none { "speed" in it || "mbps" in it || "latency" in it })

        val bare = obj(CallConnectionJson.build("none", false, null, null, null, null, null))
        assertEquals(setOf("net_type", "online"), bare.keys)
        assertFalse(bare["online"]!!.jsonPrimitive.boolean)
        // a position needs both coordinates; a lone one is dropped
        assertFalse("print_lat" in obj(CallConnectionJson.build("wifi", true, null, false, 23.7, null, 5.0)))
    }

    private fun closeWith(probe: CallConnectionProbe): String? {
        val repo = CaptureRepository(db) { "2026-10-05T04:36:00.000Z" }
        val uuid = ClientIds.newUuid()
        val (v, f) = Fx.visit(uuid)
        kotlinx.coroutines.runBlocking {
            repo.recordVisitOpen(v, f)
            VisitCloser(repo, { _, r -> Fx.meta().copy(routeId = r) }, { "2026-10-05T04:40:00.000Z" }, connection = probe)
                .close(VisitToClose(uuid, 10231, null), VisitOutcomeCode.SOLD, Fx.DATE)
        }
        return kotlinx.coroutines.runBlocking { db.captureDao().visitClosesOn(Fx.DATE) }.single { it.visitClientUuid == uuid }.connectionJson
    }

    @Test fun theCloseStoresTheFactsOnItsRow() {
        val json = CallConnectionJson.build("wifi", true, -60, true, null, null, null)
        assertEquals(json, closeWith { json })
    }

    @Test fun aProbeThatThrowsOrFindsNothingNeverCostsTheClose() {
        assertNull(closeWith { error("no connectivity service") })
        assertNull(closeWith(CallConnectionProbe.None))
    }

    @Test fun theOutboxPayloadCarriesTheFactsAsTheContractMember() = runTest {
        val repo = CaptureRepository(db) { "2026-10-05T04:36:00.000Z" }
        val uuid = ClientIds.newUuid()
        val (v, f) = Fx.visit(uuid); repo.recordVisitOpen(v, f)
        val json = CallConnectionJson.build("cellular", true, -95, false, null, null, null)
        VisitCloser(repo, { _, r -> Fx.meta().copy(routeId = r) }, { "2026-10-05T04:40:00.000Z" }, connection = { json })
            .close(VisitToClose(uuid, 10231, null), VisitOutcomeCode.CLOSED, Fx.DATE)
        val row = db.outboxDao().nextPending(10).single { it.recordType == "visit_close" }
        val payload = obj(row.payloadJson)["payload"]?.jsonObject ?: obj(row.payloadJson)
        val c = payload["connection"]!!.jsonObject
        assertEquals("cellular", c["net_type"]!!.jsonPrimitive.content)
        assertEquals(-95, c["signal_dbm"]!!.jsonPrimitive.int)
        assertFalse(c["printer_connected"]!!.jsonPrimitive.boolean)
    }
}
