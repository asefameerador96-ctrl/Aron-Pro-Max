package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.auth.PasswordHasher
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.FreshDb
import com.aktcl.aron.backend.platform.Settings
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * D-CUT-PARALLEL-01 (D-152): `cfg.flag.parallel_run_mode` through the real sync path. A due collection captured while the mode, resolved
 * for the collector AT THE CAPTURE INSTANT, is not `off` is stored `parallel = true` and never reaches the outlet balance; it still sits in
 * the daily route source the parallel comparison reads. The narrowest scope wins (zone over territory over global), a mode that starts
 * later never re-judges an earlier capture, and a resend of a parallel collection changes nothing. Fixtures follow DuesRecheckTest.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ParallelRunIngestTest {
    private lateinit var fresh: FreshDb
    private lateinit var wiring: Wiring
    private lateinit var keyFile: File
    private val password = "throwaway-" + System.nanoTime()
    private val devPhone = "00000000-0000-4000-8000-000000000001"
    @Volatile private var nowMs = Instant.parse("2027-01-03T04:00:00Z").toEpochMilli()
    private val clock = AronClock { Instant.ofEpochMilli(nowMs) }
    private var routeId = 0L
    private var baseOutlet = 0L
    private val skus = mutableListOf<Pair<Long, Long>>()
    private val memoSeq = AtomicInteger(7000)
    private val outletSeq = AtomicInteger(0)

    @BeforeAll
    fun setUp() {
        fresh = FreshDb.create()
        val seedDir = File(System.getProperty("aron.repoRoot"), "db/seed")
        fresh.dataSource.connection.use { c ->
            seedDir.listFiles { f -> f.name.matches(Regex("0\\d_.*\\.sql")) }!!.sortedBy { it.name }.forEach { f -> c.createStatement().use { it.execute(f.readText()) } }
        }
        fresh.db.jdbi.useHandle<Exception> { h ->
            h.createUpdate("UPDATE app.app_user SET password_hash = :h WHERE pilot").bind("h", PasswordHasher().hash(password)).execute()
            routeId = h.createQuery("SELECT id FROM app.route WHERE code = 'MIR-SR-D'").mapTo(Long::class.java).one()
            baseOutlet = h.createQuery("SELECT id FROM app.outlet WHERE route_id = :r ORDER BY id LIMIT 1").bind("r", routeId).mapTo(Long::class.java).one()
            skus += h.createQuery("SELECT s.id, p.amount_mtk FROM app.sku s JOIN app.sku_price p ON p.sku_id = s.id AND p.price_type = 'outlet' WHERE p.amount_mtk > 0 ORDER BY s.id LIMIT 2")
                .map { rs, _ -> rs.getLong(1) to rs.getLong(2) }.list()
        }
        keyFile = File.createTempFile("aron-jwt", ".pem").apply {
            deleteOnExit()
            val k = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair().private
            writeText("-----BEGIN " + "PRIVATE KEY-----\n" + Base64.getMimeEncoder().encodeToString(k.encoded) + "\n-----END PRIVATE KEY-----\n")
        }
        wiring = Wiring.production(Settings.load(mapOf("ARON_ROLE" to "api", "ARON_DB_URL" to fresh.url, "ARON_JWT_SIGNING_KEY_FILE" to keyFile.absolutePath)), clock)
    }

    @AfterAll
    fun tearDown() { wiring.database?.close(); fresh.close() }

    // ---- fixtures (as DuesRecheckTest) -----------------------------------------------------------------------------

    private fun newOutlet(): Long = fresh.db.jdbi.withHandle<Long, Exception> { h ->
        h.createQuery(
            """
            INSERT INTO app.outlet (code, name, owner_name, zone_id, route_id, cluster_id, channel, sub_channel_id, geo_class, lat, lng, location_basis, location_confirmed)
            SELECT 'PAR-' || :n, name, owner_name, zone_id, route_id, cluster_id, channel, sub_channel_id, geo_class, lat, lng, location_basis, location_confirmed
            FROM app.outlet WHERE id = :o RETURNING id
            """.trimIndent(),
        ).bind("n", outletSeq.incrementAndGet()).bind("o", baseOutlet).mapTo(Long::class.java).one()
    }

    private fun json(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject
    private fun uuid() = UUID.randomUUID().toString()
    private var cachedToken: String? = null

    private suspend fun HttpClient.token(): String = cachedToken ?: run {
        val r = post("/v1/auth/login") {
            contentType(ContentType.Application.Json); header("X-App-Version", "1.0.9+9")
            setBody("""{"username":"sr1001","password":"$password","client":"app_sr","device_uuid":"$devPhone"}""")
        }
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        json(r.bodyAsText())["access_token"]!!.jsonPrimitive.content.also { cachedToken = it }
    }

    private fun gz(s: String): ByteArray = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(s.toByteArray()) } }.toByteArray()

    private fun batch(records: List<JsonObject>): String = buildJsonObject {
        put("batch_uuid", uuid()); put("device_uuid", devPhone); put("schema_version", 1); put("app_version", "1.0.9+9")
        put("trigger", "manual"); put("sent_at_device", "2027-01-03T04:00:00.000Z"); put("pending_rows", 0)
        put("time_anchors", kotlinx.serialization.json.JsonArray(emptyList()))
        put("device_counts", buildJsonObject { put("2027-01-03", buildJsonObject { put("visit", 1) }) })
        put("records", kotlinx.serialization.json.JsonArray(records))
    }.toString()

    private suspend fun HttpClient.send(records: List<JsonObject>): List<JsonObject> {
        val body = gz(batch(records))
        repeat(20) {
            val r = post("/v1/sync/batch") {
                bearerAuth(token()); header("X-Device-Id", devPhone); header("X-App-Version", "1.0.9+9"); header("Content-Encoding", "gzip")
                setBody(io.ktor.http.content.ByteArrayContent(body, ContentType.Application.Json))
            }
            when (r.status) {
                HttpStatusCode.TooManyRequests -> nowMs += 61_000
                HttpStatusCode.Unauthorized -> cachedToken = null
                else -> return (json(r.bodyAsText())["acks"] ?: error("no acks: ${r.bodyAsText()}")).jsonArray.map { it.jsonObject }
            }
        }
        error("sync kept failing")
    }

    private fun envelope(type: String, cu: String, family: String, rank: Int, payload: JsonObject, at: String, bd: String) = buildJsonObject {
        put("type", type); put("client_uuid", cu); put("family_uuid", family); put("rank", rank); put("schema_version", 1)
        put("business_date", bd); put("captured_at", at); put("captured_elapsed_ms", 18330000); put("boot_count", 412)
        put("clock_offset_ms", -1840); put("captured_offline", true); put("route_id", routeId); put("bundle_version", "$bd:3")
        put("bundle_stale", false); put("config_version", 1)
        put("payload", payload)
    }

    private val fixJson = """{"purpose":"visit_open","fix_status":"ok","lat":23.80,"lng":90.36,"accuracy_m":12.0,"provider":"fused","is_mock":false,"reused":false,
        "device":{"device_owner":true,"dev_options_enabled":false,"adb_enabled":false,"auto_time_enabled":true,"mock_app_present":false}}"""

    private class Sale(val memo: String, val memoNo: String, val records: List<JsonObject>)

    private fun sale(outlet: Long, dueMtk: Long, at: String, bd: String): Sale {
        val visit = uuid(); val memo = uuid(); val memoNo = "sr1001-${bd.substring(2).replace("-", "")}-${memoSeq.incrementAndGet()}"
        val (s1, p1) = skus[0]; val (s2, p2) = skus[1]
        val qty1 = 30; val g1 = qty1 * p1; val g2 = 10 * p2; val gross = g1 + g2
        check(gross >= dueMtk) { "gross $gross < due $dueMtk" }
        val v = envelope("visit", visit, visit, 0, json(
            """
            {"visit_kind":"sr_call","outlet_id":$outlet,"opened_at":"$at","sequence_no":1,"planned":true,"fix":$fixJson,
             "geo":{"verdict":"in_range","distance_m":38.4,"radius_m_used":100,"max_accuracy_m_used":100,"location_basis":"master","action":"sale_allowed"}}
            """.trimIndent(),
        ), at, bd)
        val header = envelope("memo", memo, visit, 1, json(
            """
            {"visit_client_uuid":"$visit","outlet_id":$outlet,"memo_no":"$memoNo","memo_kind":"sale","committed_at":"$at",
             "price_list_date":"$bd","price_type":"outlet","gross_mtk":$gross,"offer_discount_mtk":0,"drp_discount_mtk":0,"qc_deduction_mtk":0,
             "round_adj_mtk":0,"net_mtk":$gross,"paid_mtk":${gross - dueMtk},"due_mtk":$dueMtk,"is_credit":${dueMtk > 0},"line_count":2,"discount_line_count":0,"qc_line_count":0,
             "offer_version_ids":[],"rounding_mode":"half_up_paisa"}
            """.trimIndent(),
        ), at, bd)
        fun line(no: Int, sku: Long, qty: Int, price: Long, g: Long) = envelope("memo_line", uuid(), visit, 2, json(
            """
            {"memo_client_uuid":"$memo","line_no":$no,"sku_id":$sku,"line_kind":"sale","qty_entered":$qty,"unit_entered":"stick","pack_factor":1,"qty_base":$qty,
             "price_type":"outlet","price_valid_from":"2026-01-01","base_price_mtk":$price,"price_per_qty":1,"gross_mtk":$g}
            """.trimIndent(),
        ), at, bd)
        val close = envelope("visit_close", uuid(), visit, 1, json("""{"visit_client_uuid":"$visit","outcome_code":"sold","call_declined":false,"ended_at":"$at","is_zero_sale":false}"""), at, bd)
        return Sale(memo, memoNo, listOf(v, header, line(1, s1, qty1, p1, g1), line(2, s2, 10, p2, g2), close))
    }

    private fun collection(outlet: Long, memo: String, memoNo: String, amount: Long, outstandingBefore: Long, at: String, bd: String, cu: String = uuid()): JsonObject =
        envelope("due_collection", cu, cu, 0, json(
            """{"outlet_id":$outlet,"against_memo_client_uuid":"$memo","against_memo_no":"$memoNo","against_memo_business_date":"2027-01-01","amount_mtk":$amount,
               "is_full_settlement":${amount >= outstandingBefore},"outstanding_before_mtk":$outstandingBefore,"payment_mode":"cash"}""",
        ), at, bd)

    private fun count(sql: String): Long = fresh.db.jdbi.withHandle<Long, Exception> { h -> h.createQuery(sql).mapTo(Long::class.java).one() }
    private fun balance(outlet: Long): Long = count("SELECT COALESCE(sum(amount_mtk), 0) FROM app.due_ledger WHERE outlet_id = $outlet")
    private fun parallelOf(cu: String): Boolean = fresh.db.jdbi.withHandle<Boolean, Exception> { h -> h.createQuery("SELECT parallel FROM app.due_collection WHERE client_uuid = CAST(:c AS uuid)").bind("c", cu).mapTo(Boolean::class.java).one() }

    private fun setMode(scope: String, scopeIdSql: String, mode: String, from: String) = fresh.db.jdbi.useHandle<Exception> { h ->
        val v = h.createQuery(
            "INSERT INTO app.cfg_version (config_version, kind, committed_by, summary) SELECT (SELECT max(config_version) + 1 FROM app.cfg_version), 'change', id, 'parallel run test' FROM app.app_user WHERE username = 'aron.system' RETURNING config_version",
        ).mapTo(Long::class.java).one()
        h.execute(
            "INSERT INTO app.cfg_value (key, scope_type, scope_id, value, effective_from, config_version, created_by, reason) " +
                "SELECT 'cfg.flag.parallel_run_mode', '$scope', $scopeIdSql, '\"$mode\"'::jsonb, TIMESTAMPTZ '$from', $v, u.id, 'parallel run test' FROM app.app_user u WHERE u.username = 'aron.system'",
        )
    }

    private fun ApplicationTestBuilder.app() = application { aronApi(wiring) }

    private fun assertAllAccepted(acks: List<JsonObject>) =
        assertEquals(emptyList(), acks.filter { it["status"]!!.jsonPrimitive.content !in setOf("accepted", "duplicate") }.map { "${it["type"]}:${it["status"]}:${it["code"]}" })

    // ---- the test -----------------------------------------------------------------------------------------------

    @Test
    fun theModeInForceAtTheCaptureInstantDecidesWhetherACollectionReachesTheBalance() = testApplication {
        app()
        val outlet = newOutlet()
        val zoneId = "(SELECT home_zone_id FROM app.app_user WHERE username = 'sr1001')"
        val territoryId = "(SELECT z.territory_id FROM app.zone z WHERE z.id = $zoneId)"
        val s = sale(outlet, 50_000, at = "2026-12-31T20:00:00Z", bd = "2027-01-01")
        assertAllAccepted(client.send(s.records))
        assertEquals(50_000L, balance(outlet))

        // 1. No row yet: the registry default is off, so the collection is a normal one.
        val c1 = collection(outlet, s.memo, s.memoNo, 20_000, 50_000, at = "2027-01-01T08:00:00Z", bd = "2027-01-01")
        assertAllAccepted(client.send(listOf(c1)))
        assertEquals(false, parallelOf(c1["client_uuid"]!!.jsonPrimitive.content))
        assertEquals(30_000L, balance(outlet))

        // 2. capture_only for everyone from 2027-01-02 00:00Z: the collection is stored, marked parallel, and books nothing (also on a resend).
        setMode("global", "0", "capture_only", "2027-01-02T00:00:00Z")
        val c2 = collection(outlet, s.memo, s.memoNo, 10_000, 30_000, at = "2027-01-02T10:00:00Z", bd = "2027-01-02")
        assertAllAccepted(client.send(listOf(c2)))
        assertAllAccepted(client.send(listOf(c2)))
        assertEquals(true, parallelOf(c2["client_uuid"]!!.jsonPrimitive.content))
        assertEquals(30_000L, balance(outlet), "a parallel collection is never taken off the balance")
        assertEquals(1L, count("SELECT count(*) FROM app.due_collection WHERE route_id = $routeId AND business_date = DATE '2027-01-02' AND voided_at IS NULL AND parallel"), "the daily route source still counts it")

        // 3. An earlier capture uploaded late is judged by ITS instant: the mode started after it, so it is normal.
        val c0 = collection(outlet, s.memo, s.memoNo, 1_000, 30_000, at = "2027-01-01T09:00:00Z", bd = "2027-01-01")
        assertAllAccepted(client.send(listOf(c0)))
        assertEquals(false, parallelOf(c0["client_uuid"]!!.jsonPrimitive.content))
        assertEquals(29_000L, balance(outlet))

        // 4. The narrowest scope wins: a territory row print_test_watermark and a zone row off from 2027-01-03 00:00Z; the zone's off beats both.
        setMode("territory", territoryId, "print_test_watermark", "2027-01-03T00:00:00Z")
        setMode("zone", zoneId, "off", "2027-01-03T00:00:00Z")
        val c3 = collection(outlet, s.memo, s.memoNo, 5_000, 29_000, at = "2027-01-03T02:00:00Z", bd = "2027-01-03")
        assertAllAccepted(client.send(listOf(c3)))
        assertEquals(false, parallelOf(c3["client_uuid"]!!.jsonPrimitive.content))
        assertEquals(24_000L, balance(outlet))
    }
}
