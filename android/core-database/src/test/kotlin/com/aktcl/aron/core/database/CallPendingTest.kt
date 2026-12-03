package com.aktcl.aron.core.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aktcl.aron.core.common.ClientIds
import com.aktcl.aron.core.database.record.RecordMapping
import com.aktcl.aron.core.database.repo.CaptureRepository
import com.aktcl.aron.core.database.repo.SaleCapture
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * D-OWNER-FOLLOW-APSIS-01: the call photo (or its reasoned skip) and the zero-sale reason travel with the call to its `visit_close`. The pending row is Room, so a kill and
 * relaunch mid-call keeps it; the close takes it in the same transaction that writes it; a replay is one record.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class CallPendingTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: AronDatabase
    private lateinit var repo: CaptureRepository

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AronDatabase::class.java).allowMainThreadQueries().build()
        repo = CaptureRepository(db) { "2026-10-05T04:36:00.000Z" }
    }
    @After fun tearDown() = db.close()

    private suspend fun openVisit(): String {
        val (v, f) = TestRows.visit(); repo.recordVisitOpen(v, f); return v.clientUuid
    }

    private suspend fun closePayload(visit: String) = db.outboxDao().nextPending(100).single { it.recordType == "visit_close" }.payloadJson.let { Json.parseToJsonElement(it).jsonObject["payload"]!!.jsonObject }

    @Test fun aCallPhotoSurvivesAndRidesOnTheClose() = runTest {
        val visit = openVisit(); val photo = ClientIds.newUuid()
        repo.recordCallPhoto(visit, photo, null)
        // "kill and relaunch": a new repository over the same database still holds it
        assertEquals(photo, CaptureRepository(db) { "x" }.callPending(visit)!!.callPhotoUuid)
        repo.recordVisitClose(TestRows.close(visit))
        val p = closePayload(visit)
        assertEquals(photo, p["call_photo_uuid"]!!.jsonPrimitive.content)
        assertNull(db.captureDao().callPending(visit)) // consumed with the close
    }

    @Test fun aReasonedSkipRidesOnTheCloseAndNeverBesideAPhoto() = runTest {
        val visit = openVisit()
        repo.recordCallPhoto(visit, null, "camera_unavailable")
        repo.recordVisitClose(TestRows.close(visit))
        val p = closePayload(visit)
        assertEquals("camera_unavailable", p["call_photo_skip_reason_code"]!!.jsonPrimitive.content)
        assertEquals(JsonNull, p["call_photo_uuid"] ?: JsonNull)
        // the mapping itself drops a skip code beside a photo (the server answers schema_invalid)
        val both = TestRows.close(visit).copy(callPhotoUuid = ClientIds.newUuid(), callPhotoSkipReasonCode = "camera_unavailable")
        val mapped = Json.parseToJsonElement(RecordMapping.visitClose(both, "2026-10-05T04:40:00.000Z").payloadJson).jsonObject["payload"]!!.jsonObject
        assertEquals(JsonNull, mapped["call_photo_skip_reason_code"] ?: JsonNull)
    }

    @Test fun aRetakeAfterASkipReplacesItAndExactlyOneOfTheTwoIsAccepted() = runTest {
        val visit = openVisit(); val photo = ClientIds.newUuid()
        repo.recordCallPhoto(visit, null, "camera_unavailable")
        repo.recordCallPhoto(visit, photo, null)
        val p = repo.callPending(visit)!!
        assertEquals(photo, p.callPhotoUuid); assertNull(p.callPhotoSkipReasonCode)
        assertThrows(IllegalArgumentException::class.java) { runBlockingCall { repo.recordCallPhoto(visit, photo, "camera_unavailable") } }
        assertThrows(IllegalArgumentException::class.java) { runBlockingCall { repo.recordCallPhoto(visit, null, null) } }
    }

    @Test fun aClosedCallTakesNoLatePhoto() = runTest {
        val visit = openVisit(); repo.recordVisitClose(TestRows.close(visit))
        assertThrows(IllegalStateException::class.java) { runBlockingCall { repo.recordCallPhoto(visit, ClientIds.newUuid(), null) } }
    }

    @Test fun theZeroSaleReasonRidesOnAZeroSaleCloseAndNotOnAnyOther() = runTest {
        val visit = openVisit()
        val m = zeroMemo(visit)
        repo.recordSale(SaleCapture(m, emptyList(), zeroSaleReasonCode = "stock_ok"))
        assertEquals("stock_ok", repo.callPending(visit)!!.zeroSaleReasonCode)
        repo.recordVisitClose(TestRows.close(visit).copy(outcomeCode = "zero_sale_stock_ok", isZeroSale = true))
        assertEquals("stock_ok", closePayload(visit)["zero_sale_reason_code"]!!.jsonPrimitive.content)
    }

    @Test fun aSoldCloseSendsNoZeroReasonEvenIfOneWasStored() {
        val sold = TestRows.close(ClientIds.newUuid()).copy(zeroSaleReasonCode = "stock_ok", isZeroSale = false)
        val p = Json.parseToJsonElement(RecordMapping.visitClose(sold, "2026-10-05T04:40:00.000Z").payloadJson).jsonObject["payload"]!!.jsonObject
        assertEquals(JsonNull, p["zero_sale_reason_code"] ?: JsonNull) // the server refuses it on a close that is not a zero sale (schema_invalid)
    }

    @Test fun aReasonOnASaleWithLinesIsRefused() = runTest {
        val visit = openVisit()
        val sale = TestRows.sale(visit)
        assertThrows(IllegalArgumentException::class.java) { runBlockingCall { repo.recordSale(sale.copy(zeroSaleReasonCode = "stock_ok")) } }
    }

    private fun zeroMemo(visit: String) = TestRows.sale(visit).memo.copy(
        memoKind = "zero_sale", grossMtk = 0, offerDiscountMtk = 0, qcDeductionMtk = 0, netMtk = 0, paidMtk = 0, lineCount = 0, discountLineCount = 0, qcLineCount = 0, offerVersionIdsJson = "[]",
    )

    private fun runBlockingCall(block: suspend () -> Unit) = kotlinx.coroutines.runBlocking { block() }
}
