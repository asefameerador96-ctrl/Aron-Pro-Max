package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.masterdata.GeoRepository
import com.aktcl.aron.backend.masterdata.SqlReachResolver
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.DbServerConfig
import com.aktcl.aron.backend.platform.FreshDb
import com.aktcl.aron.backend.platform.RegistryDefaults
import com.aktcl.aron.backend.sync.IngestService
import com.aktcl.aron.backend.sync.PromoOffers
import com.aktcl.aron.backend.sync.RecordWriter
import com.aktcl.aron.backend.sync.SyncBatchRequest
import com.aktcl.aron.backend.sync.SyncBatchResponse
import com.aktcl.aron.backend.sync.Uploader
import com.aktcl.aron.contract.Role
import com.aktcl.aron.rules.Money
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * S-PROMO1 slice 2 (D-OWNER-PROMO-01, money T1): the server re-check of the promotions a memo claims. A claimed promotion that the shared `Promotions.apply`
 * recomputes to the same rows is stored; a different value, an unknown offer version, or free goods without their free line quarantines the memo
 * `arithmetic_mismatch`; a memo claiming NO promotion (the older app) is stored as before. Sunday 2027-01-03, sr1001, MIR-SR-D (as ZeroPriceLineTest).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PromoRecheckTest {
    private lateinit var fresh: FreshDb
    private lateinit var ingest: IngestService
    private val now = Instant.parse("2027-01-03T04:00:00Z")
    private val clock = AronClock { now }
    private val day = "2027-01-03"
    private var routeId = 0L
    private var outletId = 0L
    private var sr = 0L
    private lateinit var device: Pair<Long, String>
    /** (sku, price per per_base_qty, per_base_qty, base_per_pack). */
    private lateinit var sku: List<Long>
    private var pctVersion = 0L
    private var freeVersion = 0L
    private val seq = AtomicInteger(100)
    private val minute = AtomicInteger(0)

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
            outletId = id("SELECT min(id) FROM app.outlet WHERE route_id = $routeId")
            sr = id("SELECT id FROM app.app_user WHERE username = 'sr1001'")
            device = h.createQuery("SELECT id, device_uuid::text FROM app.device ORDER BY id LIMIT 1").map { rs, _ -> rs.getLong(1) to rs.getString(2) }.one()
            sku = h.createQuery(
                "SELECT s.id, p.amount_mtk, p.per_base_qty, s.base_per_pack FROM app.sku s JOIN app.sku_price p ON p.sku_id = s.id AND p.price_type = 'outlet' " +
                    "WHERE p.amount_mtk > 0 AND p.valid_from <= DATE '$day' AND (p.valid_to IS NULL OR p.valid_to > DATE '$day') ORDER BY s.id LIMIT 1",
            ).map { rs, _ -> listOf(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)) }.one()
            pctVersion = offer(h, "PROMO-PCT", "pct_discount", "discount_bp, ", "1000, ", "active", null, null, "2026-12-01", "2027-12-31")
            freeVersion = offer(h, "PROMO-FREE", "free_qty", "threshold_qty_base, reward_sku_id, reward_qty_base, ", "20, ${sku[0]}, 2, ", "active", null, null, "2026-12-01", "2027-12-31")
        }
        RecordWriter.forgetColumns()
        ingest = IngestService(fresh.db, DbServerConfig(fresh.db, RegistryDefaults(), clock), SqlReachResolver(fresh.db, GeoRepository(fresh.db, clock), clock), clock)
    }

    /** One active offer with one version qualifying on the test SKU, everywhere; returns the version id. */
    private fun offer(h: org.jdbi.v3.core.Handle, code: String, type: String, cols: String, vals: String, status: String, x: String?, y: String?, from: String, to: String): Long {
        val offerId = h.createQuery("INSERT INTO app.offer (code, group_code, status) VALUES ('$code', 'TEST', '$status') RETURNING id").mapTo(Long::class.java).one()
        val vid = h.createQuery(
            "INSERT INTO app.offer_version (offer_id, version_no, offer_type, level, title_en, valid_from, valid_to, ${cols}stacking) " +
                "VALUES ($offerId, 1, '$type', 'line', '$code', DATE '$from', DATE '$to', ${vals}'exclusive') RETURNING id",
        ).mapTo(Long::class.java).one()
        h.execute("INSERT INTO app.offer_version_product (offer_version_id, product_level, product_id) VALUES ($vid, 'sku', ${sku[0]})")
        h.execute("UPDATE app.offer SET current_version_id = $vid WHERE id = $offerId")
        return vid
    }

    @AfterAll
    fun tearDown() { RecordWriter.forgetColumns(); fresh.close() }

    private fun uuid() = UUID.randomUUID().toString()
    private fun json(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject
    private fun count(q: String): Long = fresh.db.jdbi.withHandle<Long, Exception> { h -> h.createQuery(q).mapTo(Long::class.java).one() }
    private fun uuidOf(r: JsonObject) = (r["client_uuid"] as JsonPrimitive).content

    private fun envelope(type: String, cu: String, family: String, rank: Int, payload: JsonObject) = buildJsonObject {
        val at = Instant.parse("2027-01-02T18:30:00Z").plusSeconds(minute.incrementAndGet() * 60L).toString()
        put("type", type); put("client_uuid", cu); put("family_uuid", family); put("rank", rank); put("schema_version", 1)
        put("business_date", day); put("captured_at", at); put("captured_elapsed_ms", 18330000); put("boot_count", 412)
        put("clock_offset_ms", 0); put("captured_offline", true); put("route_id", routeId); put("bundle_version", "$day:3")
        put("bundle_stale", false); put("config_version", 1)
        put("payload", payload)
    }

    private val fix = """{"purpose":"visit_open","fix_status":"ok","lat":23.80,"lng":90.36,"accuracy_m":12.0,"provider":"fused","is_mock":false,"reused":false,
        "device":{"device_owner":true,"dev_options_enabled":false,"adb_enabled":false,"auto_time_enabled":true,"mock_app_present":false}}"""

    /** A discount row the phone would send: (kind, sku, qty, value, version id). */
    private class D(val kind: String, val qty: Long, val value: Long, val version: Long?)

    private fun gross(qty: Long) = Money.lineGrossMtk(qty, sku[1], sku[2])

    /** A sale of [qty] sticks of the test SKU, [freeQty] free sticks as a promo_free line (0 = none), the stated [discounts] and [claimed] version ids; all money consistent with what is STATED. */
    private fun sale(qty: Long, discounts: List<D>, claimed: List<Long>, freeQty: Long = 0): List<JsonObject> {
        val visit = uuid(); val memo = uuid(); val memoNo = "sr1001-270103-${seq.incrementAndGet()}"
        val gross = gross(qty) + (if (freeQty > 0) gross(freeQty) else 0)
        val offer = discounts.sumOf { it.value }
        val raw = gross - offer; val net = Money.roundToPaisaHalfUp(raw)
        val nLines = 1 + (if (freeQty > 0) 1 else 0)
        val memoPayload = json(
            """{"visit_client_uuid":"$visit","outlet_id":$outletId,"memo_no":"$memoNo","memo_kind":"sale","committed_at":"${Instant.parse("${day}T00:00:00Z").plusSeconds(60L * minute.incrementAndGet())}",
               "price_list_date":"$day","price_type":"outlet","gross_mtk":$gross,"offer_discount_mtk":$offer,"drp_discount_mtk":0,"qc_deduction_mtk":0,
               "round_adj_mtk":${net - raw},"net_mtk":$net,"paid_mtk":$net,"due_mtk":0,"is_credit":false,"line_count":$nLines,"discount_line_count":${discounts.size},"qc_line_count":0,
               "offer_version_ids":${claimed.joinToString(",", "[", "]")},"rounding_mode":"half_up_paisa"}""",
        )
        val visitPayload = json(
            """{"visit_kind":"sr_call","outlet_id":$outletId,"opened_at":"${day}T03:41:00.120Z","sequence_no":1,"planned":true,"fix":$fix,
               "geo":{"verdict":"in_range","distance_m":38.4,"radius_m_used":100,"max_accuracy_m_used":100,"location_basis":"master","action":"sale_allowed"}}""",
        )
        fun line(no: Int, kind: String, q: Long) = json(
            """{"memo_client_uuid":"$memo","line_no":$no,"sku_id":${sku[0]},"line_kind":"$kind","qty_entered":$q,"unit_entered":"stick","pack_factor":1,"qty_base":$q,
               "price_type":"outlet","price_valid_from":"2026-01-01","base_price_mtk":${sku[1]},"price_per_qty":${sku[2]},"gross_mtk":${gross(q)}}""",
        )
        val recs = mutableListOf(envelope("visit", visit, visit, 0, visitPayload), envelope("memo", memo, visit, 1, memoPayload), envelope("memo_line", uuid(), visit, 2, line(1, "sale", qty)))
        if (freeQty > 0) recs += envelope("memo_line", uuid(), visit, 2, line(2, "promo_free", freeQty))
        discounts.forEach { d ->
            recs += envelope("memo_discount", uuid(), visit, 2, buildJsonObject {
                put("memo_client_uuid", memo); put("kind", d.kind); put("sku_id", sku[0]); put("qty_base", d.qty); put("value_mtk", d.value)
                d.version?.let { put("offer_version_id", it) }
            })
        }
        return recs
    }

    private fun send(records: List<JsonObject>): SyncBatchResponse = ingest.ingest(
        Uploader(sr, Role.SR, 1, device.first, device.second, null),
        SyncBatchRequest(
            batch_uuid = uuid(), device_uuid = device.second, schema_version = 1, app_version = "1.0.9+9", trigger = "manual",
            sent_at_device = now.toString(), pending_rows = 0, time_anchors = emptyList(), device_counts = emptyMap(), records = records,
        ),
    )

    private fun SyncBatchResponse.ack(r: JsonObject) = acks.single { it.client_uuid == uuidOf(r) }.let { "${it.status} ${it.code ?: ""}".trim() }
    private fun stored(f: List<JsonObject>) = count("SELECT count(*) FROM app.memo WHERE client_uuid = '${uuidOf(f[1])}'")

    @Test
    fun aClaimedPercentOfferThatRecomputesIsStored() {
        val f = sale(40, listOf(D("offer", 40, Money.divHalfUp(gross(40) * 1000, 10_000), pctVersion)), listOf(pctVersion))
        val res = send(f)
        assertEquals(f.map { "accepted" }, f.map { res.ack(it) }, res.acks.toString())
        assertEquals(Money.divHalfUp(gross(40) * 1000, 10_000), count("SELECT offer_discount_mtk FROM app.memo WHERE client_uuid = '${uuidOf(f[1])}'"))
        assertEquals(listOf("duplicate"), send(f).acks.map { it.status }.distinct(), "a resend stores nothing more")
    }

    @Test
    fun aDifferentValueIsQuarantinedNotStored() {
        val right = Money.divHalfUp(gross(40) * 1000, 10_000)
        val f = sale(40, listOf(D("offer", 40, right + 10, pctVersion)), listOf(pctVersion))
        val res = send(f)
        assertEquals("quarantined arithmetic_mismatch", res.ack(f[1]), res.acks.toString())
        assertEquals(0, stored(f), "never stored half way")
    }

    @Test
    fun anUnknownOfferVersionIsQuarantined() {
        val f = sale(40, listOf(D("offer", 40, 1000, 999_999)), listOf(999_999))
        assertEquals("quarantined arithmetic_mismatch", send(f).ack(f[1]))
        assertEquals(0, stored(f))
    }

    /** Lead ruling: an older app's memo (no claim) on an outlet that HAS an active offer (PROMO-PCT qualifies on this SKU, everywhere) is accepted untouched: discount 0, no quarantine; it is only counted. */
    @Test
    fun aMemoClaimingNoPromotionIsStoredAsBefore() {
        val f = sale(40, emptyList(), emptyList()) // the older app: offer 0, no ids
        val res = send(f)
        assertEquals(f.map { "accepted" }, f.map { res.ack(it) }, res.acks.toString())
        assertEquals(0, count("SELECT offer_discount_mtk FROM app.memo WHERE client_uuid = '${uuidOf(f[1])}'"))
        assertEquals(1, count("SELECT count(*) FROM app.memo WHERE client_uuid = '${uuidOf(f[1])}' AND 'promo_not_applied' = ANY(server_flags)"), "counted, not refused")
        // a memo that DID claim its offer is not counted
        val ok = sale(40, listOf(D("offer", 40, Money.divHalfUp(gross(40) * 1000, 10_000), pctVersion)), listOf(pctVersion))
        send(ok)
        assertEquals(0, count("SELECT count(*) FROM app.memo WHERE client_uuid = '${uuidOf(ok[1])}' AND 'promo_not_applied' = ANY(COALESCE(server_flags, '{}'))"))
    }

    /**
     * Lead ruling: a correct sale on a route outside the home zone is never quarantined. The server resolves an offer's geography against each bundle route's own chain and serves it as
     * `route` nodes; the phone knows only route and sub-channel; both reach the same rows. Here the offer is scoped to the outlet's ZONE and to a zone the route is NOT in.
     */
    @Test
    fun aZoneScopedOfferIsServedAsItsRoutesAndThePhoneAndServerPriceTheSame() {
        val (inZone, otherZone) = fresh.db.jdbi.withHandle<Pair<Long, Long>, Exception> { h ->
            val zone = h.createQuery("SELECT zone_id FROM app.route WHERE id = $routeId").mapTo(Long::class.java).one()
            val other = h.createQuery("SELECT min(id) FROM app.zone WHERE id <> $zone").mapTo(Long::class.java).findOne().orElse(zone + 1000)
            val inV = offer(h, "PROMO-ZONE", "pct_discount", "discount_bp, ", "2000, ", "active", null, null, "2026-12-01", "2027-12-31")
            h.execute("INSERT INTO app.offer_version_scope (offer_version_id, node_type, node_id) VALUES ($inV, 'zone', $zone)")
            val outV = offer(h, "PROMO-OTHERZONE", "pct_discount", "discount_bp, ", "3000, ", "active", null, null, "2026-12-01", "2027-12-31")
            h.execute("INSERT INTO app.offer_version_scope (offer_version_id, node_type, node_id) VALUES ($outV, 'zone', $other)")
            inV to outV
        }
        val d = java.time.LocalDate.parse(day)
        val served = fresh.db.jdbi.withHandle<List<PromoOffers.Row>, Exception> { h -> PromoOffers.activeFor(h, d, d, listOf(routeId)) }
        val zoneRow = served.single { it.offerVersionIdOf() == inZone }
        assertEquals(setOf(com.aktcl.aron.rules.ScopeRef("route", routeId)), zoneRow.offer.scope, "the zone became the route")
        assertEquals(0, served.count { it.offerVersionIdOf() == otherZone }, "an offer of a zone no route of the bundle is in is not served")
        // the sale prices the best live offer (the 20 percent zone offer beats the 10 percent one); the claim a phone makes with route + sub-channel only is accepted
        val v = Money.divHalfUp(gross(40) * 2000, 10_000)
        val f = sale(40, listOf(D("offer", 40, v, inZone)), listOf(inZone))
        val res = send(f)
        assertEquals(f.map { "accepted" }, f.map { res.ack(it) }, res.acks.toString())
        val phoneSide = com.aktcl.aron.rules.Promotions.apply(
            listOf(com.aktcl.aron.rules.PromoLine(sku[0], 40, gross(40), sku[1], sku[2])), listOf(zoneRow.offer, pctRow(d)), kotlinx.datetime.LocalDate.parse(day),
            setOf(com.aktcl.aron.rules.ScopeRef("route", routeId)),
        ).applied.single()
        assertEquals(v, phoneSide.valueMtk); assertEquals(inZone, phoneSide.offerVersionId)
    }

    private fun PromoOffers.Row.offerVersionIdOf() = offer.offerVersionId
    private fun pctRow(d: java.time.LocalDate) = fresh.db.jdbi.withHandle<com.aktcl.aron.rules.PromoOffer, Exception> { h -> PromoOffers.activeFor(h, d, d, listOf(routeId)).single { it.code == "PROMO-PCT" }.offer }

    @Test
    fun freeGoodsNeedTheirFreeLineAndLeaveTheNetUnchanged() {
        // 45 sticks bought: 2 repeats of "20 get 2" = 4 free sticks, valued at list price, offset by their free line
        val v = gross(4)
        val ok = sale(45, listOf(D("free_goods", 4, v, freeVersion)), listOf(freeVersion), freeQty = 4)
        val res = send(ok)
        assertEquals(ok.map { "accepted" }, ok.map { res.ack(it) }, res.acks.toString())
        assertEquals(gross(45), count("SELECT net_mtk FROM app.memo WHERE client_uuid = '${uuidOf(ok[1])}'") , "net is the bought goods only")
        val noLine = sale(45, listOf(D("free_goods", 4, v, freeVersion)), listOf(freeVersion), freeQty = 0)
        assertEquals("quarantined arithmetic_mismatch", send(noLine).ack(noLine[1]))
        assertEquals(0, stored(noLine))
    }

    @Test
    fun aDraftVersionAndACrossSkuRewardNeverApply() {
        val (draft, cross) = fresh.db.jdbi.withHandle<Pair<Long, Long>, Exception> { h ->
            val other = h.createQuery("SELECT min(id) FROM app.sku WHERE id <> ${sku[0]}").mapTo(Long::class.java).one()
            offer(h, "PROMO-DRAFT", "pct_discount", "discount_bp, ", "1000, ", "draft", null, null, "2026-12-01", "2027-12-31") to
                offer(h, "PROMO-CROSS", "free_qty", "threshold_qty_base, reward_sku_id, reward_qty_base, ", "20, $other, 2, ", "active", null, null, "2026-12-01", "2027-12-31")
        }
        val d = sale(40, listOf(D("offer", 40, Money.divHalfUp(gross(40) * 1000, 10_000), draft)), listOf(draft))
        assertEquals("quarantined arithmetic_mismatch", send(d).ack(d[1]), "a version that was never activated")
        assertEquals(0, stored(d))
        val c = sale(45, listOf(D("free_goods", 4, gross(4), cross)), listOf(cross), freeQty = 4)
        assertEquals("quarantined arithmetic_mismatch", send(c).ack(c[1]), "a cross-SKU reward is never computed, so the claim cannot match")
        assertEquals(0, stored(c))
    }

    @Test
    fun theBundleServesOnlyLiveActiveOffers() {
        fresh.db.jdbi.useHandle<Exception> { h ->
            offer(h, "PROMO-ENDED", "pct_discount", "discount_bp, ", "500, ", "inactive", null, null, "2026-12-01", "2027-12-31")
            offer(h, "PROMO-PAST", "pct_discount", "discount_bp, ", "500, ", "active", null, null, "2026-01-01", "2026-06-30")
            offer(h, "PROMO-LATER", "pct_discount", "discount_bp, ", "500, ", "active", null, null, "2027-03-01", "2027-03-31")
        }
        val codes = fresh.db.jdbi.withHandle<List<String>, Exception> { h ->
            val d = java.time.LocalDate.parse(day)
            PromoOffers.activeFor(h, d, d.plusDays(14), listOf(routeId)).map { it.code }
        }
        // other tests of this class add their own live offers, so: the two basic ones are served, none of the ended, past, later or draft ones is
        assertTrue(codes.containsAll(listOf("PROMO-PCT", "PROMO-FREE")), codes.toString())
        assertTrue(codes.none { it in setOf("PROMO-ENDED", "PROMO-PAST", "PROMO-LATER", "PROMO-DRAFT") }, codes.toString())
    }
}
