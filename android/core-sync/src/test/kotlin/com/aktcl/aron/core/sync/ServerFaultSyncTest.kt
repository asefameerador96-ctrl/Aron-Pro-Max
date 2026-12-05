package com.aktcl.aron.core.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aktcl.aron.contract.RecordAck
import com.aktcl.aron.contract.SyncTrigger
import com.aktcl.aron.core.common.WallClock
import com.aktcl.aron.core.database.AronDatabase
import com.aktcl.aron.core.database.entity.OutboxEntity
import com.aktcl.aron.core.database.entity.OutboxState
import com.aktcl.aron.core.database.repo.CaptureRepository
import com.aktcl.aron.core.network.ApiOrigin
import com.aktcl.aron.core.network.AronApiClient
import com.aktcl.aron.core.network.ClientIdentity
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import kotlin.random.Random

/**
 * D-SCALE-01 (scale audit finding 2): a fault of the server is not a failure of the row. A `server_error` ack, a 5xx, an unreadable or
 * mismatched answer and a lost connection never count toward `row_max_retries` and never park a sale; the delay between runs grows; rows
 * an older build parked go back by themselves. Only a definite refusal of the record counts and parks, as before.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class ServerFaultSyncTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val server = MockWebServer()
    private val fake = FakeIngestServer()
    private lateinit var db: AronDatabase
    private lateinit var api: SyncBatchApi
    private val auth = SyncEngineTest.FakeAuth()

    /** Requests still to be answered 200 with every record `rejected(server_error)`, retryable (what the server sends after its own three tries). */
    private var serverErrorAnswers = 0

    /** With [serverErrorAnswers]: only the families of these memos fail; every other record of the batch answers `parent_missing` (its parent was in the failed family). */
    private var parentMissingBeside = false

    /** Requests still to be answered 200 with a body that is not the contract's answer. */
    private var unreadableAnswers = 0

    /** Requests still to be answered 200 with a well-formed answer for another batch. */
    private var mismatchedAnswers = 0

    private class Clock(var now: Long = MONDAY) : WallClock {
        override fun nowMs(): Long = now
        override fun elapsedRealtimeMs(): Long = 1_000_000L
    }

    private val clock = Clock()

    @Before fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.url.encodedPath != "/v1/sync/batch") return fake.dispatch(request)
                if (unreadableAnswers > 0) { unreadableAnswers--; return ok("<html>gateway</html>") }
                if (mismatchedAnswers > 0) { mismatchedAnswers--; return ok(answer(body(request), emptyList(), batchUuid = "00000000-0000-4000-8000-00000000dead")) }
                if (serverErrorAnswers > 0) {
                    serverErrorAnswers--
                    val body = body(request)
                    val records = body["records"]!!.jsonArray.map { it.jsonObject }
                    val acks = records.mapIndexed { i, r ->
                        val echo = parentMissingBeside && i > 0
                        buildJsonObject {
                            put("client_uuid", r["client_uuid"]!!); put("type", r["type"]!!); put("status", JsonPrimitive("rejected"))
                            put("code", JsonPrimitive(if (echo) "parent_missing" else "server_error")); put("retryable", JsonPrimitive(true))
                        }
                    }
                    return ok(answer(body, acks))
                }
                return fake.dispatch(request)
            }
        }
        server.start()
        context.deleteDatabase(AronDatabase.fileName(USER))
        db = AronDatabase.open(context, USER, null)
        val http = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).retryOnConnectionFailure(false).build()
        val client = AronApiClient(ApiOrigin.parse(server.url("/").toString().trimEnd('/'), allowCleartextLoopback = true), http, ClientIdentity("1.0.3+10003") { DEVICE })
        api = SyncBatchApi(client, null)
    }

    @After fun tearDown() {
        db.close()
        server.close()
    }

    private fun body(request: RecordedRequest): JsonObject =
        Json.parseToJsonElement(GZIPInputStream((request.body?.toByteArray() ?: ByteArray(0)).inputStream()).readBytes().decodeToString()).jsonObject

    private fun ok(body: String) = MockResponse.Builder().code(200).addHeader("X-Aron-Api", "1").addHeader("Content-Type", "application/json").body(body).build()

    private fun answer(body: JsonObject, acks: List<JsonObject>, batchUuid: String? = null) = buildJsonObject {
        put("batch_uuid", batchUuid?.let { JsonPrimitive(it) } ?: body["batch_uuid"]!!)
        put("replayed", JsonPrimitive(false))
        put("received_at", JsonPrimitive("2026-10-05T10:00:00.000Z"))
        put("acks", JsonArray(acks))
        put("summary", buildJsonObject {
            put("accepted", JsonPrimitive(0)); put("duplicate", JsonPrimitive(0)); put("rejected", JsonPrimitive(acks.size)); put("quarantined", JsonPrimitive(0))
        })
        put("server_totals", buildJsonArray { })
        put("day_states", buildJsonArray { })
        put("resolutions", buildJsonArray { })
        put("hold_s", JsonPrimitive(0))
        put("config_version", JsonPrimitive(318))
        put("generation", JsonPrimitive(SyncEngine.NIL_GENERATION))
    }.toString()

    private fun engine(policy: SyncPolicy = SyncPolicy(), seed: Int = 7) =
        SyncEngine(USER, db, api, auth, { DEVICE }, "1.0.3+10003", clock, policy, random = Random(seed))

    private suspend fun sale(n: Int): String {
        val repo = CaptureRepository(db) { "2026-10-05T04:36:00.000Z" }
        val (visit, fix) = TestRows.visit(outletId = 50001L + n, seq = n)
        repo.recordVisitOpen(visit, fix)
        val s = TestRows.sale(visit.clientUuid, memoNo = "sr334003-261005-%03d".format(n))
        repo.recordSale(s.copy(memo = s.memo.copy(outletId = 50001L + n)))
        repo.recordVisitClose(TestRows.close(visit.clientUuid))
        return s.memo.clientUuid
    }

    private suspend fun all(): List<OutboxEntity> {
        val out = ArrayList<OutboxEntity>()
        val c = db.openHelper.readableDatabase.query("SELECT client_uuid FROM outbox ORDER BY seq")
        while (c.moveToNext()) out += db.outboxDao().byClientUuid(c.getString(0))!!
        c.close()
        return out
    }

    private suspend fun assertNothingParkedOrCounted(why: String) {
        val rows = all()
        assertTrue("$why: every row still waits to be sent: ${rows.groupBy { it.state }.mapValues { it.value.size }}", rows.all { it.state == OutboxState.PENDING || it.state == OutboxState.IN_FLIGHT })
        assertTrue("$why: no failure counted (max attempts ${rows.maxOf { it.attempts }})", rows.all { it.attempts == 0 })
    }

    /** The audit's case: twenty runs in a row, every record acked `server_error`. Twice the old limit of ten: nothing is parked, then all is stored once. */
    @Test fun twentyRunsOfServerErrorAcksParkNothingAndTheSalesAreStoredOnceAfterwards() = runBlocking {
        repeat(5) { sale(it + 1) }
        repeat(20) {
            serverErrorAnswers = 1
            val r = engine().run(SyncTrigger.PERIODIC)
            assertEquals(SyncStop.RETRY_LATER, r.stop)
            assertEquals("no row given up in run ${it + 1}", 0, r.rejected)
        }
        assertNothingParkedOrCounted("20 runs of server_error acks")
        assertEquals("server_error", all().first().lastCode)
        assertEquals(SyncStop.DRAINED, engine().run(SyncTrigger.PERIODIC).stop)
        assertEquals(5, fake.storedOf("memo").size)
        assertTrue(all().all { it.state == OutboxState.ACKED })
    }

    /** Twenty runs of plain HTTP 500 (every batch, down to a single family): nothing is parked or counted, then all is stored once. */
    @Test fun twentyRunsOfHttp500ParkNothing() = runBlocking {
        repeat(3) { sale(it + 1) }
        repeat(20) {
            repeat(60) { fake.failBefore += 500 }
            val r = engine().run(SyncTrigger.PERIODIC)
            fake.failBefore.clear()
            assertEquals(SyncStop.RETRY_LATER, r.stop)
            assertEquals(0, r.rejected)
        }
        assertNothingParkedOrCounted("20 runs of HTTP 500")
        assertEquals(SyncStop.DRAINED, engine().run(SyncTrigger.PERIODIC).stop)
        assertEquals(3, fake.storedOf("memo").size)
    }

    /** 502 and 504 at single-family size (a gateway between the phone and the server) are the same: not the row's fault. */
    @Test fun gatewayErrorsAreNotCountedEither() = runBlocking {
        sale(1)
        for (status in listOf(502, 504)) repeat(12) { fake.failBefore += status; engine().run(SyncTrigger.PERIODIC) }
        assertNothingParkedOrCounted("24 gateway errors")
        assertEquals(SyncStop.DRAINED, engine().run(SyncTrigger.PERIODIC).stop)
        assertEquals(1, fake.storedOf("memo").size)
    }

    /** A dead connection (the server is gone): the batch stays in flight, nothing is counted, and the same batch goes when the server is back. */
    @Test fun twentyRunsWithNoConnectionParkNothing() = runBlocking {
        sale(1)
        // a loopback port nothing listens on: the connection is refused
        val http = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).retryOnConnectionFailure(false).build()
        val dead = SyncBatchApi(AronApiClient(ApiOrigin.parse("http://127.0.0.1:1", allowCleartextLoopback = true), http, ClientIdentity("1.0.3+10003") { DEVICE }), null)
        repeat(20) {
            val r = SyncEngine(USER, db, dead, auth, { DEVICE }, "1.0.3+10003", clock, SyncPolicy(), random = Random(it)).run(SyncTrigger.PERIODIC)
            assertEquals(SyncStop.OFFLINE, r.stop)
        }
        assertNothingParkedOrCounted("20 runs with no connection")
        val batch = db.outboxDao().inFlightBatches().single()
        assertEquals(SyncStop.DRAINED, engine().run(SyncTrigger.CONNECTIVITY).stop)
        assertEquals("the same batch went when the server was reachable", batch, fake.requests.single().batchUuid)
        assertEquals(1, fake.storedOf("memo").size)
    }

    /** An answer the phone cannot read, or one for another batch, twenty times (a proxy that mangles answers): nothing parked, nothing counted. */
    @Test fun unreadableAndMismatchedAnswersParkNothing() = runBlocking {
        sale(1); sale(2)
        repeat(20) {
            unreadableAnswers = 1
            assertEquals(SyncStop.FAILED, engine().run(SyncTrigger.PERIODIC).stop)
        }
        repeat(20) {
            mismatchedAnswers = 1
            val r = engine().run(SyncTrigger.PERIODIC)
            assertEquals(SyncStop.FAILED, r.stop)
            assertEquals("ack_mismatch", r.code)
        }
        assertNothingParkedOrCounted("40 bad answers")
        assertEquals(SyncStop.DRAINED, engine().run(SyncTrigger.PERIODIC).stop)
        assertEquals(2, fake.storedOf("memo").size)
    }

    /** A `parent_missing` beside a `server_error` in the same answer is the fault's echo (the parent's family failed): not counted. */
    @Test fun parentMissingBesideAServerErrorIsNotCounted() = runBlocking {
        sale(1)
        parentMissingBeside = true
        repeat(20) { serverErrorAnswers = 1; engine().run(SyncTrigger.PERIODIC) }
        assertNothingParkedOrCounted("parent_missing while the server fails")
        assertTrue(all().any { it.lastCode == "parent_missing" })
    }

    /** The rule itself: only a server fault is uncounted; a `parent_missing` with no fault in the run still counts and is given up at the limit. */
    @Test fun theAckRuleTellsAServerFaultFromADefiniteFailure() {
        fun rejected(code: String, retryable: Boolean? = true) = RecordAck("u", "memo", "rejected", code, retryable)
        val fault = AckRules.target(rejected("server_error"), failures = 9, rowMaxRetries = 10)
        assertEquals(AckTarget(OutboxState.PENDING, "server_error", transient = true), fault)
        assertFalse(AckRules.isFailure(fault))
        // the catalogue decides when `retryable` is absent
        assertFalse(AckRules.isFailure(AckRules.target(rejected("server_error", null), 9, 10)))
        val lone = AckRules.target(rejected("parent_missing"), failures = 9, rowMaxRetries = 10)
        assertEquals(AckTarget(OutboxState.REJECTED, AckRules.RETRY_EXHAUSTED), lone)
        assertTrue(AckRules.isFailure(lone))
        assertFalse(AckRules.isFailure(AckRules.target(rejected("parent_missing"), 9, 10, serverFault = true)))
        // a definite refusal is final whatever the run met
        assertEquals(AckTarget(OutboxState.REJECTED, "schema_invalid"), AckRules.target(rejected("schema_invalid", false), 0, 10, serverFault = true))
        // any other retryable code counts even while the server fails: it is about the record
        assertTrue(AckRules.isFailure(AckRules.target(rejected("price_list_unknown"), 0, 10, serverFault = true)))
    }

    /** A definite refusal still counts and parks: a record the request validator refuses (400 naming it) is given up after `row_max_retries`. */
    @Test fun aRecordTheServerRefusesAsInvalidIsStillGivenUpAtTheLimit() = runBlocking {
        val bad = sale(1); sale(2)
        fake.invalid += bad
        repeat(12) { engine().run(SyncTrigger.PERIODIC) }
        val row = db.outboxDao().byClientUuid(bad)!!
        assertEquals(OutboxState.REJECTED, row.state)
        assertEquals(AckRules.RETRY_EXHAUSTED, row.lastCode)
        assertEquals(10, row.attempts)
        assertEquals("the healthy sale went", 1, fake.storedOf("memo").size)
    }

    /** The delay after a run that sent rows back grows run by run, with jitter, up to the cap, and starts again after a clean run. */
    @Test fun theDelayGrowsWithEveryFailingRunUpToTheCapAndStartsAgainAfterACleanRun() = runBlocking {
        sale(1)
        val policy = SyncPolicy()
        val delays = (1..12).map {
            serverErrorAnswers = 1
            engine(policy, seed = it).run(SyncTrigger.PERIODIC).retryAfterMs!!
        }
        delays.forEachIndexed { i, d ->
            val full = minOf(policy.retryCapS * 1000L, policy.retryBackoffS * 1000L * (1L shl i))
            assertTrue("run ${i + 1}: $d ms within [${full / 2}, $full]", d in (full / 2)..full)
        }
        assertTrue("the first delay is seconds", delays[0] <= 2_000)
        assertTrue("from the ninth run the delay is at the 300 s cap (150 to 300 s): ${delays.drop(8)}", delays.drop(8).all { it in 150_000L..300_000L })
        assertTrue("jitter: the capped delays differ ${delays.drop(8)}", delays.drop(8).toSet().size > 1)
        assertEquals("12", db.referenceDao().meta(SyncEngine.KEY_TROUBLE_STREAK))
        assertEquals(SyncStop.DRAINED, engine(policy).run(SyncTrigger.PERIODIC).stop)
        assertNull("a clean run ends the streak", db.referenceDao().meta(SyncEngine.KEY_TROUBLE_STREAK))
        sale(2)
        serverErrorAnswers = 1
        assertTrue("and the next fault starts at the base again", engine(policy).run(SyncTrigger.PERIODIC).retryAfterMs!! <= 2_000)
    }

    /** A run that used all its batches while the server was failing does not restart at once: it reports the growing delay. */
    @Test fun aRunThatHitsItsBatchLimitDuringAFaultWaitsInsteadOfRestartingAtOnce() = runBlocking {
        repeat(6) { sale(it + 1) }
        repeat(200) { fake.failBefore += 500 }
        val r = engine(SyncPolicy(maxBatchesPerRun = 4)).run(SyncTrigger.PERIODIC)
        fake.failBefore.clear()
        assertEquals(SyncStop.RETRY_LATER, r.stop)
        assertTrue("a delay is reported: ${r.retryAfterMs}", (r.retryAfterMs ?: 0) >= 1_000)
        assertNothingParkedOrCounted("a run cut at its batch limit")
    }

    /** Without a fault a run cut at its batch limit still continues at once (RUN_LIMIT, no delay), as before. */
    @Test fun aHealthyRunCutAtItsBatchLimitStillContinuesAtOnce() = runBlocking {
        repeat(4) { sale(it + 1) }
        val r = engine(SyncPolicy(batchMaxRows = 7, maxBatchesPerRun = 2)).run(SyncTrigger.PERIODIC)
        assertEquals(SyncStop.RUN_LIMIT, r.stop)
        assertNull(r.retryAfterMs)
    }

    /**
     * Rows an older build gave up on (it counted server faults) go back by themselves on the first run, with the same uuid and payload,
     * and are stored once; no "Send again" by the rep.
     */
    @Test fun rowsAnOlderBuildParkedAreSentAgainOnTheFirstRunWithoutTheRep() = runBlocking {
        val memo = sale(1)
        val before = all().associate { it.clientUuid to it.payloadSha256 }
        db.openHelper.writableDatabase.execSQL("UPDATE outbox SET state = 'rejected', last_code = 'retry_exhausted', attempts = 10")
        assertEquals(0, db.outboxDao().unsentCount())
        assertEquals(SyncStop.DRAINED, engine().run(SyncTrigger.FOREGROUND).stop)
        assertEquals(OutboxState.ACKED, db.outboxDao().byClientUuid(memo)!!.state)
        assertEquals(1, fake.storedOf("memo").size)
        assertEquals("same records as captured", before, all().associate { it.clientUuid to it.payloadSha256 })
        engine().run(SyncTrigger.PERIODIC)
        assertTrue("the rounds are kept through the day of the release", db.referenceDao().meta(SyncEngine.KEY_EXHAUSTED_RELEASE) != null)
        clock.now = MONDAY + DAY_MS // Tuesday
        engine().run(SyncTrigger.PERIODIC)
        assertNull("no parked row is left: the episode is over", db.referenceDao().meta(SyncEngine.KEY_EXHAUSTED_RELEASE))
    }

    /**
     * A row the phone gives up on today (a definite refusal, ten times) is not released the same day; it is released on a later business
     * date, at most [SyncEngine.EXHAUSTED_RELEASE_ROUNDS] times, and then waits for "Send again" as before. Dates: Monday to Thursday and Saturday (no Friday).
     */
    @Test fun aRowGivenUpTodayIsReleasedOnLaterDaysInBoundedRounds() = runBlocking {
        val bad = sale(1)
        fake.invalid += bad
        val policy = SyncPolicy(rowMaxRetries = 2)
        suspend fun parked() = db.outboxDao().byClientUuid(bad)!!.let { it.state == OutboxState.REJECTED && it.lastCode == AckRules.RETRY_EXHAUSTED }
        repeat(6) { engine(policy).run(SyncTrigger.PERIODIC) }
        assertTrue("given up on Monday and not released on Monday", parked())
        val sendsOnMonday = fake.requests.size
        assertEquals(2, sendsOnMonday)
        for ((round, day) in listOf(1, 2, 3).withIndex()) {
            clock.now = MONDAY + day * DAY_MS
            engine(policy).run(SyncTrigger.FOREGROUND)
            assertFalse("released on day $day (round ${round + 1})", parked())
            repeat(3) { engine(policy).run(SyncTrigger.PERIODIC) }
            assertTrue("refused again and given up again on day $day", parked())
        }
        val sends = fake.requests.size
        clock.now = MONDAY + 5 * DAY_MS // Saturday
        repeat(3) { engine(policy).run(SyncTrigger.FOREGROUND) }
        assertTrue("after the rounds it stays parked for the rep's Send again", parked())
        assertEquals("and is not sent again", sends, fake.requests.size)
        // the rep's own Send again still works, and a fixed server stores it once
        fake.invalid.clear()
        assertTrue(db.outboxDao().requeueRetryExhausted(bad) > 0)
        assertEquals(SyncStop.DRAINED, engine(policy).run(SyncTrigger.MANUAL).stop)
        assertEquals(1, fake.storedOf("memo").size)
    }

    /** A child whose parent the SERVER refused for good is not released (it could only be answered `parent_missing` again). */
    @Test fun aChildOfAParentTheServerRefusedIsNotReleased() = runBlocking {
        val memo = sale(1)
        val family = db.outboxDao().byClientUuid(memo)!!.familyUuid
        db.openHelper.writableDatabase.execSQL("UPDATE outbox SET state = 'rejected', last_code = 'schema_invalid' WHERE client_uuid = ?", arrayOf(family))
        db.openHelper.writableDatabase.execSQL("UPDATE outbox SET state = 'rejected', last_code = 'retry_exhausted', attempts = 10 WHERE client_uuid <> ?", arrayOf(family))
        engine().run(SyncTrigger.FOREGROUND)
        val children = all().filter { it.familyUuid == family && it.recordType in setOf("memo", "memo_line") }
        assertTrue("the family has children", children.isNotEmpty())
        assertTrue("no child of the refused parent went back: ${children.map { it.recordType + "/" + it.state }}", children.all { it.state == OutboxState.REJECTED && it.lastCode == AckRules.RETRY_EXHAUSTED })
        assertTrue("and none reached the server", fake.storedOf("memo").isEmpty())
    }

    private companion object {
        const val USER = 334003L
        const val DEVICE = "6f1c2d3e-4b5a-4c6d-8e7f-9a0b1c2d3e50"
        /** 2026-10-05 (a Monday) 10:00 UTC. */
        const val MONDAY = 1_791_194_400_000L
        const val DAY_MS = 86_400_000L
    }
}
