package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.masterdata.GeoRepository
import com.aktcl.aron.backend.masterdata.OutletChangeRequestHandler
import com.aktcl.aron.backend.masterdata.SqlReachResolver
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.DbServerConfig
import com.aktcl.aron.backend.platform.FreshDb
import com.aktcl.aron.backend.platform.RecordHandlers
import com.aktcl.aron.backend.platform.RegistryDefaults
import com.aktcl.aron.backend.sync.GeoRecheckHandler
import com.aktcl.aron.backend.sync.IngestService
import com.aktcl.aron.backend.sync.RecordWriter
import com.aktcl.aron.backend.sync.SyncBatchRequest
import com.aktcl.aron.backend.sync.SyncBatchResponse
import com.aktcl.aron.backend.sync.Uploader
import com.aktcl.aron.contract.Role
import com.aktcl.aron.rules.Geo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Lane geo-call-gaps (D-GEOCALL-01 to -03), through the real ingest on a migrated database:
 * - the outer limit of a force sale: held `force_sale_too_far` beyond the outlet's limit (default 1000 m, a per-outlet value overrides it), stored within it,
 *   untouched for a mocked fix (the mock rule is not changed) and for a visit that is not a force sale;
 * - an outlet with NO base point takes the first good capture as a provisional base, with every refusal the task names (approved point, mock, vague, spoof signals,
 *   unknown signals, the setting OFF) and the flag the portal queue shows;
 * - the connection facts of `visit_close`, stored on the visit and judged for their shape.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class GeoCallGapsIngestTest {
    private lateinit var fresh: FreshDb
    private lateinit var ingest: IngestService
    private val now = Instant.parse("2027-01-03T04:00:00Z")
    private val clock = AronClock { now }
    private val day = "2027-01-03"
    private var routeId = 0L
    private var template = 0L
    private var sr = 0L
    private lateinit var device: Pair<Long, String>
    private val minute = AtomicInteger(0)
    private val seq = AtomicInteger(0)
    private val pinLat = 23.80
    private val pinLng = 90.36

    @BeforeAll
    fun setUp() {
        fresh = FreshDb.create()
        val seedDir = File(System.getProperty("aron.repoRoot"), "db/seed")
        fresh.dataSource.connection.use { c ->
            seedDir.listFiles { f -> f.name.matches(Regex("0\\d_.*\\.sql")) }!!.sortedBy { it.name }.forEach { f -> c.createStatement().use { it.execute(f.readText()) } }
        }
        fresh.db.jdbi.useHandle<Exception> { h ->
            fun id(q: String) = h.createQuery(q).mapTo(Long::class.java).one()
            routeId = id("SELECT id FROM app.route WHERE code = 'MIR-SR-D'")
            template = id("SELECT min(id) FROM app.outlet WHERE route_id = $routeId")
            sr = id("SELECT id FROM app.app_user WHERE username = 'sr1001'")
            device = h.createQuery("SELECT id, device_uuid::text FROM app.device ORDER BY id LIMIT 1").map { rs, _ -> rs.getLong(1) to rs.getString(2) }.one()
        }
        RecordWriter.forgetColumns()
        ingest = IngestService(
            fresh.db, DbServerConfig(fresh.db, RegistryDefaults(), clock), SqlReachResolver(fresh.db, GeoRepository(fresh.db, clock), clock), clock,
            handlers = RecordHandlers(listOf(GeoRecheckHandler(), OutletChangeRequestHandler())),
        )
    }

    @AfterAll
    fun tearDown() { RecordWriter.forgetColumns(); fresh.close() }

    private fun uuid() = UUID.randomUUID().toString()
    private fun json(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject
    private fun uuidOf(r: JsonObject) = (r["client_uuid"] as JsonPrimitive).content
    private fun north(m: Double) = pinLat + m / (Geo.EARTH_RADIUS_M * PI / 180.0)
    private fun str(q: String): String? = fresh.db.jdbi.withHandle<String?, Exception> { h -> h.createQuery(q).mapTo(String::class.java).findOne().orElse(null) }
    private fun count(q: String): Long = fresh.db.jdbi.withHandle<Long, Exception> { h -> h.createQuery(q).mapTo(Long::class.java).one() }

    /** A new active outlet on the test route: a master pin at the test point, or none at all (no coordinates, basis none). */
    private fun newOutlet(code: String, withPin: Boolean = true): Long = fresh.db.jdbi.withHandle<Long, Exception> { h ->
        h.createQuery(
            """
            INSERT INTO app.outlet (code, name, owner_name, zone_id, route_id, cluster_id, channel, sub_channel_id, geo_class, lat, lng, location_basis, location_confirmed)
            SELECT :code, name, owner_name, zone_id, route_id, cluster_id, channel, sub_channel_id, geo_class, :la, :ln, :basis, :conf FROM app.outlet WHERE id = :t
            RETURNING id
            """.trimIndent(),
        ).bind("code", code).bind("la", if (withPin) pinLat else null).bind("ln", if (withPin) pinLng else null)
            .bind("basis", if (withPin) "master" else "none").bind("conf", withPin).bind("t", template).mapTo(Long::class.java).one()
    }

    private fun commitCfg(key: String, scopeType: String, scopeId: Long, valueJson: String, fromSql: String = "TIMESTAMPTZ '2027-01-01 00:00:00+00'") {
        fresh.db.jdbi.useHandle<Exception> { h ->
            h.execute(
                "INSERT INTO app.cfg_version (config_version, kind, committed_by, summary) SELECT max(config_version) + 1, 'change', (SELECT id FROM app.app_user WHERE username = 'aron.system'), 'geo call gaps' FROM app.cfg_version",
            )
            h.execute(
                "INSERT INTO app.cfg_value (key, scope_type, scope_id, value, effective_from, effective_to, config_version, reason) " +
                    "SELECT '$key', '$scopeType', $scopeId, '$valueJson'::jsonb, $fromSql, NULL, max(config_version), 'geo call gaps' FROM app.cfg_version",
            )
        }
    }

    private fun envelope(type: String, cu: String, family: String, rank: Int, payload: JsonObject) = buildJsonObject {
        val at = Instant.parse("2027-01-02T18:30:00Z").plusSeconds(minute.incrementAndGet() * 60L).toString()
        put("type", type); put("client_uuid", cu); put("family_uuid", family); put("rank", rank); put("schema_version", 1)
        put("business_date", day); put("captured_at", at); put("captured_elapsed_ms", 18330000); put("boot_count", 412)
        put("clock_offset_ms", 0); put("captured_offline", true); put("route_id", routeId); put("bundle_version", "$day:3")
        put("bundle_stale", false); put("config_version", 1)
        put("payload", payload)
    }

    private fun send(records: List<JsonObject>): SyncBatchResponse = ingest.ingest(
        Uploader(sr, Role.SR, 1, device.first, device.second, null),
        SyncBatchRequest(
            batch_uuid = uuid(), device_uuid = device.second, schema_version = 1, app_version = "1.0.9+9", trigger = "manual",
            sent_at_device = now.toString(), pending_rows = 0, time_anchors = emptyList(), device_counts = emptyMap(), records = records,
        ),
    )

    private fun SyncBatchResponse.ack(r: JsonObject) = acks.single { it.client_uuid == uuidOf(r) }.let { "${it.status} ${it.code ?: ""}".trim() }

    private val deviceState = """"device":{"device_owner":true,"dev_options_enabled":false,"adb_enabled":false,"auto_time_enabled":true,"mock_app_present":false}"""

    /** A visit with a fix [metres] north of the pin; a force sale (reason location_change) or a plain geo-validated one. */
    private fun visit(outlet: Long, metres: Double, force: Boolean, mock: Boolean = false): JsonObject {
        val n = seq.incrementAndGet()
        val action = if (force) "force_sale" else "sale_allowed"
        val verdict = if (force) "out_of_range" else "in_range"
        val extra = if (force) ""","force_sale_reason":"location_change"""" else ""
        val geoExtra = if (force) ""","force_reason_code":"location_change"""" else ""
        val cu = uuid()
        return envelope(
            "visit", cu, cu, 0,
            json(
                """{"visit_kind":"sr_call","outlet_id":$outlet,"opened_at":"${day}T03:41:00.120Z","sequence_no":$n,"planned":true$extra,
                   "fix":{"purpose":"visit_open","fix_status":"ok","lat":${north(metres)},"lng":$pinLng,"accuracy_m":12.0,"provider":"fused","is_mock":$mock,"reused":false,$deviceState},
                   "geo":{"verdict":"$verdict","distance_m":$metres,"radius_m_used":100,"max_accuracy_m_used":100,"location_basis":"master","action":"$action"$geoExtra}}""",
            ),
        )
    }

    // ---------------------------------------------------------------- 1. the outer limit of a force sale

    @Test
    fun aForceSaleBeyondTheLimitIsHeldForReviewAndNotStored() {
        val o = newOutlet("GCG-LIM-1")
        // V0423 lifted the registry default to 20,000,000 m, so the check is exercised with the 1000 m limit set on the outlet (the old default)
        commitCfg("cfg.geo.force_sale_max_distance_m", "outlet", o, "1000")
        val v = visit(o, 1500.0, force = true)
        val a = send(listOf(v)).ack(v)
        assertEquals("quarantined force_sale_too_far", a)
        assertEquals(0L, count("SELECT count(*) FROM app.visit WHERE client_uuid = '${uuidOf(v)}'"), "a held record is not a visit")
        assertEquals("force_sale_too_far", str("SELECT code FROM app.sync_quarantine WHERE client_uuid = '${uuidOf(v)}' AND status = 'open'"))
        val detail = str("SELECT detail FROM app.sync_quarantine WHERE client_uuid = '${uuidOf(v)}'")!!
        assertTrue("1000" in detail && "m from the outlet" in detail, detail)
        // a resend is the same answer, never a second row
        assertEquals("quarantined force_sale_too_far", send(listOf(v)).ack(v))
        assertEquals(1L, count("SELECT count(*) FROM app.sync_quarantine WHERE client_uuid = '${uuidOf(v)}'"))
    }

    @Test
    fun aForceSaleWithinTheLimitIsStoredAsBefore() {
        val o = newOutlet("GCG-LIM-2")
        val v = visit(o, 600.0, force = true)
        assertEquals("accepted", send(listOf(v)).ack(v))
        assertEquals("force_sale", str("SELECT geo_action FROM app.visit WHERE client_uuid = '${uuidOf(v)}'"))
        assertEquals("out_of_range", str("SELECT server_verdict FROM app.visit WHERE client_uuid = '${uuidOf(v)}'"), "the re-check still runs")
    }

    @Test
    fun theLimitIsPerOutletAndOnlyAForceSaleIsJudgedByIt() {
        val tight = newOutlet("GCG-LIM-3")
        commitCfg("cfg.geo.force_sale_max_distance_m", "outlet", tight, "300")
        val forced = visit(tight, 600.0, force = true)
        assertEquals("quarantined force_sale_too_far", send(listOf(forced)).ack(forced), "the outlet's own 300 m limit")
        val wide = newOutlet("GCG-LIM-4")
        commitCfg("cfg.geo.force_sale_max_distance_m", "outlet", wide, "5000")
        val farButAllowed = visit(wide, 3000.0, force = true)
        assertEquals("accepted", send(listOf(farButAllowed)).ack(farButAllowed), "a wider per-outlet limit lets the same distance through")
        // a visit the phone booked as geo-validated is not a force sale: the outer limit does not touch it
        val plain = visit(tight, 600.0, force = false)
        assertEquals("accepted", send(listOf(plain)).ack(plain))
    }

    @Test
    fun aMockedForceSaleKeepsItsOwnRuleAndIsNotJudgedByTheLimit() {
        val o = newOutlet("GCG-LIM-5")
        val v = visit(o, 5000.0, force = true, mock = true)
        assertEquals("accepted", send(listOf(v)).ack(v), "the mock rule is unchanged: no distance, so the outer limit has nothing to compare")
        assertEquals("mocked", str("SELECT server_verdict FROM app.visit WHERE client_uuid = '${uuidOf(v)}'"))
    }

    // ---------------------------------------------------------------- 2. an outlet with no base point

    private fun locationRequest(outlet: Long, accuracy: Double = 12.0, mock: Boolean = false, signals: String? = "[]", lat: Double = pinLat, lng: Double = pinLng): JsonObject {
        val cu = uuid()
        val sig = if (signals == null) "" else ""","signals":$signals"""
        return envelope(
            "outlet_change_request", cu, cu, 0,
            json(
                """{"request_type":"location","outlet_id":$outlet,"proposed":{"lat":$lat,"lng":$lng},"photo_uuids":[],
                   "fix":{"purpose":"force_sale","fix_status":"ok","lat":$lat,"lng":$lng,"accuracy_m":$accuracy,"provider":"fused","is_mock":$mock,"reused":false,$deviceState$sig}}""",
            ),
        )
    }

    private fun flagsOf(request: String) = fresh.db.jdbi.withHandle<List<String>, Exception> { h ->
        h.createQuery("SELECT event FROM app.outlet_request_event WHERE request_uuid = CAST(:u AS uuid) AND event LIKE 'flag_%' ORDER BY event").bind("u", request).mapTo(String::class.java).list()
    }

    @Test
    fun theFirstGoodCaptureOfAnOutletWithNoBaseBecomesItsProvisionalBaseAtOnce() {
        val o = newOutlet("GCG-PRV-1", withPin = false)
        val r = locationRequest(o)
        assertEquals("accepted", send(listOf(r)).ack(r))
        assertEquals("provisional", str("SELECT location_basis FROM app.outlet WHERE id = $o"))
        assertEquals(pinLat.toString(), str("SELECT provisional_lat FROM app.outlet WHERE id = $o"))
        assertNull(str("SELECT lat FROM app.outlet WHERE id = $o"), "an approved point is never written by the capture")
        assertEquals("f", str("SELECT location_confirmed FROM app.outlet WHERE id = $o"))
        assertEquals(listOf("flag_provisional_base"), flagsOf(uuidOf(r)), "the portal queue shows it")
        assertEquals("pending", str("SELECT status FROM app.outlet_change_request WHERE client_uuid = CAST('${uuidOf(r)}' AS uuid)"), "still awaiting AMO verification")
        assertEquals("provisional", str("SELECT basis FROM app.outlet_location_history WHERE outlet_id = $o"))
        // later calls are geo-validated against it: a visit 40 m from the provisional point re-checks in_range
        val v = visit(o, 40.0, force = false)
        assertEquals("accepted", send(listOf(v)).ack(v))
        assertEquals("in_range", str("SELECT server_verdict FROM app.visit WHERE client_uuid = '${uuidOf(v)}'"))
        // a second capture never moves the first (a replay or another request changes nothing)
        val second = locationRequest(o, lat = north(900.0))
        send(listOf(second))
        assertEquals(pinLat.toString(), str("SELECT provisional_lat FROM app.outlet WHERE id = $o"))
        assertEquals(emptyList(), flagsOf(uuidOf(second)))
    }

    @Test
    fun aProvisionalPointNeverOverridesAnApprovedOne() {
        val o = newOutlet("GCG-PRV-2", withPin = true)
        val r = locationRequest(o, lat = north(400.0))
        assertEquals("accepted", send(listOf(r)).ack(r))
        assertEquals(pinLat.toString(), str("SELECT lat FROM app.outlet WHERE id = $o"))
        assertNull(str("SELECT provisional_lat FROM app.outlet WHERE id = $o"))
        assertEquals(emptyList(), flagsOf(uuidOf(r)))
    }

    @Test
    fun spoofSignalsAVagueFixAnUnknownPhoneAndTheSettingOffAllBlockIt() {
        fun blocked(name: String, r: (Long) -> JsonObject) {
            val o = newOutlet("GCG-PRV-$name", withPin = false)
            val rec = r(o)
            assertEquals("accepted", send(listOf(rec)).ack(rec), name)
            assertNull(str("SELECT provisional_lat FROM app.outlet WHERE id = $o"), "$name: no provisional base")
            assertEquals("none", str("SELECT location_basis FROM app.outlet WHERE id = $o"), name)
            assertEquals(emptyList(), flagsOf(uuidOf(rec)), name)
        }
        blocked("MOCK") { locationRequest(it, mock = true, signals = """["mock_flag"]""") }
        blocked("SOFT") { locationRequest(it, signals = """["fake_gps_app_installed"]""") }
        blocked("VAGUE") { locationRequest(it, accuracy = 250.0) }
        blocked("OLD") { locationRequest(it, signals = null) }
        // the setting OFF (the pilot default is ON): the same good capture changes nothing
        // the handler reads the setting as of the database clock (HandleConfig), so the row starts in the real past; it is closed, never deleted, afterwards
        commitCfg("cfg.geo.provisional_base_on_first_capture", "global", 0, "false", "now() - interval '1 hour'")
        try {
            blocked("OFF") { locationRequest(it) }
        } finally {
            fresh.db.jdbi.useHandle<Exception> { h -> h.execute("UPDATE app.cfg_value SET effective_to = now() WHERE key = 'cfg.geo.provisional_base_on_first_capture' AND effective_to IS NULL") }
        }
    }

    // ---------------------------------------------------------------- 3. per-call connection facts

    private fun close(visit: String, connection: String?): JsonObject {
        val conn = if (connection == null) "" else ""","connection":$connection"""
        return envelope(
            "visit_close", uuid(), visit, 1,
            json("""{"visit_client_uuid":"$visit","outcome_code":"closed","call_declined":false,"ended_at":"${day}T04:10:00.000Z","is_zero_sale":false$conn}"""),
        )
    }

    @Test
    fun theConnectionFactsOfACloseAreStoredOnTheVisitAndShapeCheckedFirst() {
        val o = newOutlet("GCG-CON-1")
        val v = visit(o, 20.0, force = false)
        send(listOf(v))
        val vu = uuidOf(v)
        // a malformed member is refused whole (schema_invalid), the visit stays open
        for (bad in listOf(
            """{"net_type":"5g","online":true}""", """{"net_type":"wifi"}""", """{"net_type":"wifi","online":true,"signal_dbm":12}""",
            """{"net_type":"wifi","online":true,"speed_mbps":40}""", """{"net_type":"wifi","online":true,"print_lat":123.0,"print_lng":90.0}""",
        )) {
            val rec = close(vu, bad)
            assertTrue(send(listOf(rec)).ack(rec).startsWith("rejected schema_invalid"), bad)
        }
        assertNull(str("SELECT close_client_uuid::text FROM app.visit WHERE client_uuid = '$vu'"))
        val facts = """{"net_type":"cellular","online":true,"signal_dbm":-93,"printer_connected":true,"print_lat":$pinLat,"print_lng":$pinLng,"print_accuracy_m":12.5}"""
        val ok = close(vu, facts)
        assertEquals("accepted", send(listOf(ok)).ack(ok))
        assertEquals("cellular", str("SELECT call_connection ->> 'net_type' FROM app.visit WHERE client_uuid = '$vu'"))
        assertEquals("-93", str("SELECT call_connection ->> 'signal_dbm' FROM app.visit WHERE client_uuid = '$vu'"))
        assertEquals("true", str("SELECT call_connection ->> 'printer_connected' FROM app.visit WHERE client_uuid = '$vu'"))
    }

    @Test
    fun aCloseWithoutFactsFromAnOlderPhoneStoresNullAndStillCloses() {
        val o = newOutlet("GCG-CON-2")
        val v = visit(o, 20.0, force = false)
        send(listOf(v))
        val rec = close(uuidOf(v), null)
        assertEquals("accepted", send(listOf(rec)).ack(rec))
        assertNull(str("SELECT call_connection::text FROM app.visit WHERE client_uuid = '${uuidOf(v)}'"))
        assertEquals(uuidOf(rec), str("SELECT close_client_uuid::text FROM app.visit WHERE client_uuid = '${uuidOf(v)}'"))
    }
}
