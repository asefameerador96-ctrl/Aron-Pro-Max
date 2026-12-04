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

    /**
     * One offer with one version qualifying on the test SKU, everywhere; returns the version id. [status] `active` and `inactive` also write the status trail a real activation leaves
     * (`app.offer_status_change`: activated at [activatedAt], ended at [endedAt]), because the re-check judges the times from it; `draft` writes none.
     */
    private fun offer(
        h: org.jdbi.v3.core.Handle, code: String, type: String, cols: String, vals: String, status: String, x: String?, y: String?, from: String, to: String,
        level: String = "line", activatedAt: String = "2026-12-01T00:00:00Z", endedAt: String = "2026-12-02T00:00:00Z", qualify: Boolean = true,
    ): Long {
        val offerId = h.createQuery("INSERT INTO app.offer (code, group_code, status) VALUES ('$code', 'TEST', '$status') RETURNING id").mapTo(Long::class.java).one()
        val vid = version(h, offerId, 1, type, cols, vals, from, to, level)
        if (qualify) h.execute("INSERT INTO app.offer_version_product (offer_version_id, product_level, product_id) VALUES ($vid, 'sku', ${sku[0]})")
        h.execute("UPDATE app.offer SET current_version_id = $vid WHERE id = $offerId")
        if (status != "draft") {
            val actor = h.createQuery("SELECT id FROM app.app_user WHERE username = 'aron.system'").mapTo(Long::class.java).one()
            h.execute("INSERT INTO app.offer_status_change (offer_id, from_status, to_status, request_uuid, reason, actor, at) VALUES ($offerId, 'draft', 'active', gen_random_uuid(), 'activated for the test', $actor, TIMESTAMPTZ '$activatedAt')")
            if (status == "inactive") h.execute("INSERT INTO app.offer_status_change (offer_id, from_status, to_status, request_uuid, reason, actor, at) VALUES ($offerId, 'active', 'inactive', gen_random_uuid(), 'ended for the test', $actor, TIMESTAMPTZ '$endedAt')")
        }
        return vid
    }

    private fun version(h: org.jdbi.v3.core.Handle, offerId: Long, no: Int, type: String, cols: String, vals: String, from: String, to: String, level: String = "line"): Long =
        h.createQuery(
            "INSERT INTO app.offer_version (offer_id, version_no, offer_type, level, title_en, valid_from, valid_to, ${cols}stacking) " +
                "VALUES ($offerId, $no, '$type', '$level', 'v$no', DATE '$from', DATE '$to', ${vals}'exclusive') RETURNING id",
        ).mapTo(Long::class.java).one()

    @AfterAll
    fun tearDown() { RecordWriter.forgetColumns(); fresh.close() }

    private fun uuid() = UUID.randomUUID().toString()
    private fun json(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject
    private fun count(q: String): Long = fresh.db.jdbi.withHandle<Long, Exception> { h -> h.createQuery(q).mapTo(Long::class.java).one() }
    private fun uuidOf(r: JsonObject) = (r["client_uuid"] as JsonPrimitive).content

    private fun envelope(type: String, cu: String, family: String, rank: Int, payload: JsonObject, route: Long = routeId) = buildJsonObject {
        val at = Instant.parse("2027-01-02T18:30:00Z").plusSeconds(minute.incrementAndGet() * 60L).toString()
        put("type", type); put("client_uuid", cu); put("family_uuid", family); put("rank", rank); put("schema_version", 1)
        put("business_date", day); put("captured_at", at); put("captured_elapsed_ms", 18330000); put("boot_count", 412)
        put("clock_offset_ms", 0); put("captured_offline", true); put("route_id", route); put("bundle_version", "$day:3")
        put("bundle_stale", false); put("config_version", 1)
        put("payload", payload)
    }

    private val fix = """{"purpose":"visit_open","fix_status":"ok","lat":23.80,"lng":90.36,"accuracy_m":12.0,"provider":"fused","is_mock":false,"reused":false,
        "device":{"device_owner":true,"dev_options_enabled":false,"adb_enabled":false,"auto_time_enabled":true,"mock_app_present":false}}"""

    /** A discount row the phone would send: (kind, sku, qty, value, version id). */
    private class D(val kind: String, val qty: Long, val value: Long, val version: Long?, val sku: Long? = null, val memoLevel: Boolean = false)

    private fun gross(qty: Long) = Money.lineGrossMtk(qty, sku[1], sku[2])

    /** A sale of [qty] sticks of the test SKU, [freeQty] free sticks as a promo_free line (0 = none), the stated [discounts] and [claimed] version ids; all money consistent with what is STATED. */
    private fun sale(qty: Long, discounts: List<D>, claimed: List<Long>, freeQty: Long = 0, priceListDate: String = day, freePrice: Long? = null,
                     committedAt: String? = null, envRoute: Long = routeId, supersedes: String? = null, memoUuid: String = uuid(),
                     /** Cross-SKU free goods (D-PROMO-MECH-01): the reward SKU as (id, price, per_base_qty); the free line is of this SKU, priced at [freePrice] or its own list price. */
                     reward: List<Long>? = null,
                     /** A second SALE line (D-PROMO-COMBO-01): (sku, price, per_base_qty, qty). */
                     second: List<Long>? = null): List<JsonObject> {
        val visit = uuid(); val memo = memoUuid; val memoNo = "sr1001-270103-${seq.incrementAndGet()}"
        val freeGross = if (freeQty > 0) Money.lineGrossMtk(freeQty, freePrice ?: reward?.get(1) ?: sku[1], reward?.get(2) ?: sku[2]) else 0L
        val secondGross = second?.let { Money.lineGrossMtk(it[3], it[1], it[2]) } ?: 0L
        val gross = gross(qty) + freeGross + secondGross
        val offer = discounts.sumOf { it.value }
        val raw = gross - offer; val net = Money.roundToPaisaHalfUp(raw)
        val nLines = 1 + (if (second != null) 1 else 0) + (if (freeQty > 0) 1 else 0)
        val memoPayload = json(
            """{"visit_client_uuid":"$visit","outlet_id":$outletId,"memo_no":"$memoNo","memo_kind":"sale","committed_at":"${committedAt ?: Instant.parse("${day}T00:00:00Z").plusSeconds(60L * minute.incrementAndGet()).toString()}",
               "price_list_date":"$priceListDate","price_type":"outlet","gross_mtk":$gross,"offer_discount_mtk":$offer,"drp_discount_mtk":0,"qc_deduction_mtk":0,
               "round_adj_mtk":${net - raw},"net_mtk":$net,"paid_mtk":$net,"due_mtk":0,"is_credit":false,"line_count":$nLines,"discount_line_count":${discounts.size},"qc_line_count":0,
               "offer_version_ids":${claimed.joinToString(",", "[", "]")},"rounding_mode":"half_up_paisa"${supersedes?.let { ""","supersedes_client_uuid":"$it","edit_reason_code":"wrong_quantity"""" } ?: ""}}""",
        )
        val visitPayload = json(
            """{"visit_kind":"sr_call","outlet_id":$outletId,"opened_at":"${day}T03:41:00.120Z","sequence_no":1,"planned":true,"fix":$fix,
               "geo":{"verdict":"in_range","distance_m":38.4,"radius_m_used":100,"max_accuracy_m_used":100,"location_basis":"master","action":"sale_allowed"}}""",
        )
        fun line(no: Int, kind: String, q: Long, price: Long = sku[1], skuId: Long = sku[0], per: Long = sku[2]) = json(
            """{"memo_client_uuid":"$memo","line_no":$no,"sku_id":$skuId,"line_kind":"$kind","qty_entered":$q,"unit_entered":"stick","pack_factor":1,"qty_base":$q,
               "price_type":"outlet","price_valid_from":"2026-01-01","base_price_mtk":$price,"price_per_qty":$per,"gross_mtk":${Money.lineGrossMtk(q, price, per)}}""",
        )
        val recs = mutableListOf(envelope("visit", visit, visit, 0, visitPayload, envRoute), envelope("memo", memo, visit, 1, memoPayload, envRoute), envelope("memo_line", uuid(), visit, 2, line(1, "sale", qty), envRoute))
        if (second != null) recs += envelope("memo_line", uuid(), visit, 2, line(2, "sale", second[3], second[1], second[0], second[2]), envRoute)
        if (freeQty > 0) recs += envelope("memo_line", uuid(), visit, 2, line(if (second != null) 3 else 2, "promo_free", freeQty, freePrice ?: reward?.get(1) ?: sku[1], reward?.get(0) ?: sku[0], reward?.get(2) ?: sku[2]), envRoute)
        discounts.forEach { d ->
            recs += envelope("memo_discount", uuid(), visit, 2, buildJsonObject {
                put("memo_client_uuid", memo); put("kind", d.kind); if (!d.memoLevel) put("sku_id", d.sku ?: sku[0]); put("qty_base", d.qty); put("value_mtk", d.value)
                d.version?.let { put("offer_version_id", it) }
            }, envRoute)
        }
        return recs
    }

    private fun send(records: List<JsonObject>, via: IngestService = ingest): SyncBatchResponse = via.ingest(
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

    /**
     * D-PROMO-MECH-01 (cross-SKU free goods, money T1): buy 20 of the test SKU, get 2 of ANOTHER priced SKU free. The server values the free units at the reward SKU's list price of the
     * memo's price type on its price list date (`app.sku_price`), the free line must be of the reward SKU at that price, and the row names the reward SKU.
     */
    @Test
    fun crossSkuFreeGoodsAreJudgedAtTheRewardSkusListPrice() {
        val reward = fresh.db.jdbi.withHandle<List<Long>, Exception> { h ->
            h.createQuery(
                "SELECT s.id, p.amount_mtk, p.per_base_qty FROM app.sku s JOIN app.sku_price p ON p.sku_id = s.id AND p.price_type = 'outlet' " +
                    "WHERE s.id <> ${sku[0]} AND p.amount_mtk > 0 AND p.valid_from <= DATE '$day' AND (p.valid_to IS NULL OR p.valid_to > DATE '$day') ORDER BY s.id LIMIT 1",
            ).map { rs, _ -> listOf(rs.getLong(1), rs.getLong(2), rs.getLong(3)) }.one()
        }
        val crossVersion = fresh.db.jdbi.withHandle<Long, Exception> { h ->
            offer(h, "PROMO-CROSS-SKU", "free_qty", "threshold_qty_base, reward_sku_id, reward_qty_base, rule, ", "20, ${reward[0]}, 2, '{\"cross_sku\": true}'::jsonb, ", "active", null, null, "2026-12-01", "2027-12-31")
        }
        val d = java.time.LocalDate.parse(day)
        // what the server serves and recomputes from: the version reads as a cross-SKU offer, and the reward's list price comes from the price list
        val row = fresh.db.jdbi.withHandle<PromoOffers.Row, Exception> { h -> PromoOffers.byVersionIds(h, listOf(crossVersion)).rows.single() }
        assertEquals(true, row.offer.crossSku); assertEquals(reward[0], row.offer.rewardSkuId)
        val prices = fresh.db.jdbi.withHandle<Map<Long, com.aktcl.aron.rules.PromoPrice>, Exception> { h -> com.aktcl.aron.backend.sync.PromoRecheck.rewardPrices(h, listOf(row.offer), "outlet", kotlinx.datetime.LocalDate(d.year, d.monthValue, d.dayOfMonth)) }
        assertEquals(mapOf(reward[0] to com.aktcl.aron.rules.PromoPrice(reward[1], reward[2])), prices)
        assertEquals(emptyMap(), fresh.db.jdbi.withHandle<Map<Long, com.aktcl.aron.rules.PromoPrice>, Exception> { h -> com.aktcl.aron.backend.sync.PromoRecheck.rewardPrices(h, listOf(row.offer), "outlet", kotlinx.datetime.LocalDate(2000, 1, 1)) }, "no price row on that day")
        // 45 bought = 2 repeats = 4 free units of the reward SKU, valued at ITS price; the net is the bought goods only
        val v = Money.lineGrossMtk(4, reward[1], reward[2])
        val ok = sale(45, listOf(D("free_goods", 4, v, crossVersion, sku = reward[0])), listOf(crossVersion), freeQty = 4, reward = reward)
        val res = send(ok)
        assertEquals(ok.map { "accepted" }, ok.map { res.ack(it) }, res.acks.toString())
        assertEquals(gross(45), count("SELECT net_mtk FROM app.memo WHERE client_uuid = '${uuidOf(ok[1])}'"), "net is the bought goods only")
        assertEquals(1, count("SELECT count(*) FROM app.memo_line WHERE memo_client_uuid = '${uuidOf(ok[1])}' AND line_kind = 'promo_free' AND sku_id = ${reward[0]} AND qty_base = 4"))
        assertEquals(1, count("SELECT count(*) FROM app.memo_discount WHERE memo_client_uuid = '${uuidOf(ok[1])}' AND kind = 'free_goods' AND sku_id = ${reward[0]} AND value_mtk = $v"))
        // the free line at the BOUGHT SKU's price (a phone that valued the reward wrongly), or of the bought SKU, or with a row of the bought SKU: quarantined, never stored
        val dearer = reward[1] * 2 + 7
        val wrongPrice = sale(45, listOf(D("free_goods", 4, Money.lineGrossMtk(4, dearer, reward[2]), crossVersion, sku = reward[0])), listOf(crossVersion), freeQty = 4, reward = reward, freePrice = dearer)
        assertEquals("quarantined arithmetic_mismatch", send(wrongPrice).ack(wrongPrice[1])); assertEquals(0, stored(wrongPrice))
        val boughtSkuLine = sale(45, listOf(D("free_goods", 4, gross(4), crossVersion)), listOf(crossVersion), freeQty = 4)
        assertEquals("quarantined arithmetic_mismatch", send(boughtSkuLine).ack(boughtSkuLine[1])); assertEquals(0, stored(boughtSkuLine))
        val noLine = sale(45, listOf(D("free_goods", 4, v, crossVersion, sku = reward[0])), listOf(crossVersion), freeQty = 0, reward = reward)
        assertEquals("quarantined arithmetic_mismatch", send(noLine).ack(noLine[1])); assertEquals(0, stored(noLine))
    }

    /**
     * D-PROMO-MECH-01 (Entire Memo, money T1): a memo-level offer is a percent off the memo once the qualifying memo value is met. The memo row has no SKU and no line; the server recomputes
     * it after the line offers, on what the qualifying lines still cost, and quarantines a claim that does not recompute (below the threshold, a wrong value).
     */
    @Test
    fun anEntireMemoClaimIsRecomputedAndStoredWithNoSkuAndNoLine() {
        val memoVersion = fresh.db.jdbi.withHandle<Long, Exception> { h ->
            offer(h, "PROMO-ENTIRE", "pct_discount", "discount_bp, rule, ", "500, '{\"min_memo_value_mtk\": ${gross(40)}}'::jsonb, ", "active", null, null, "2026-12-01", "2027-12-31", level = "memo")
        }
        val d = java.time.LocalDate.parse(day)
        val row = fresh.db.jdbi.withHandle<PromoOffers.Row, Exception> { h -> PromoOffers.byVersionIds(h, listOf(memoVersion)).rows.single() }
        assertEquals(com.aktcl.aron.rules.PromoLevel.MEMO, row.offer.level); assertEquals(gross(40), row.offer.memoMinValueMtk)
        assertEquals(true, fresh.db.jdbi.withHandle<Boolean, Exception> { h -> PromoOffers.activeFor(h, d, d, listOf(routeId)).any { it.offer.offerVersionId == memoVersion } }, "a memo-level offer is served to the phone")
        val v = Money.divHalfUp(gross(40) * 500, 10_000)
        val ok = sale(40, listOf(D("offer", 40, v, memoVersion, memoLevel = true)), listOf(memoVersion))
        val res = send(ok)
        assertEquals(ok.map { "accepted" }, ok.map { res.ack(it) }, res.acks.toString())
        assertEquals(1, count("SELECT count(*) FROM app.memo_discount WHERE memo_client_uuid = '${uuidOf(ok[1])}' AND sku_id IS NULL AND line_no IS NULL AND kind = 'offer' AND value_mtk = $v AND offer_version_id = $memoVersion"))
        assertEquals(v, count("SELECT offer_discount_mtk FROM app.memo WHERE client_uuid = '${uuidOf(ok[1])}'"))
        // below the memo value threshold, or a wrong value: quarantined, never stored
        val below = sale(39, listOf(D("offer", 39, Money.divHalfUp(gross(39) * 500, 10_000), memoVersion, memoLevel = true)), listOf(memoVersion))
        assertEquals("quarantined arithmetic_mismatch", send(below).ack(below[1])); assertEquals(0, stored(below))
        val wrong = sale(40, listOf(D("offer", 40, v + 1, memoVersion, memoLevel = true)), listOf(memoVersion))
        assertEquals("quarantined arithmetic_mismatch", send(wrong).ack(wrong[1])); assertEquals(0, stored(wrong))
        // with a line offer on the same line (the 10 percent one): the memo offer is taken on what still is payable, and both rows are needed
        val lineV = Money.divHalfUp(gross(40) * 1000, 10_000)
        val memoAfter = Money.divHalfUp((gross(40) - lineV) * 500, 10_000)
        val both = sale(40, listOf(D("offer", 40, lineV, pctVersion), D("offer", 40, memoAfter, memoVersion, memoLevel = true)), listOf(pctVersion, memoVersion))
        val rb = send(both)
        assertEquals(both.map { "accepted" }, both.map { rb.ack(it) }, rb.acks.toString())
        val onGross = sale(40, listOf(D("offer", 40, lineV, pctVersion), D("offer", 40, v, memoVersion, memoLevel = true)), listOf(pctVersion, memoVersion))
        assertEquals("quarantined arithmetic_mismatch", send(onGross).ack(onGross[1]), "the memo offer is not taken on the gross the line offer already reduced")
    }

    /**
     * D-PROMO-COMBO-01 (Combo, money T1): a memo-level offer needing a list of SKUs bought together. The server reads it from the rule jsonb, serves it to the phone, recomputes a claimed row from the
     * memo's two sale lines, quarantines a claim on a partial set or with a wrong value, accepts a memo that claims nothing (an older phone that skipped the offer) untouched and counts it
     * `promo_not_applied`, and judges combo free goods by the reward SKU's free line at its list price.
     */
    @Test
    fun aComboClaimIsRecomputedAndAPartialSetOrAWrongValueIsQuarantined() {
        val other = fresh.db.jdbi.withHandle<List<Long>, Exception> { h ->
            h.createQuery(
                "SELECT s.id, p.amount_mtk, p.per_base_qty FROM app.sku s JOIN app.sku_price p ON p.sku_id = s.id AND p.price_type = 'outlet' " +
                    "WHERE s.id <> ${sku[0]} AND p.amount_mtk > 0 AND p.valid_from <= DATE '$day' AND (p.valid_to IS NULL OR p.valid_to > DATE '$day') ORDER BY s.id LIMIT 1",
            ).map { rs, _ -> listOf(rs.getLong(1), rs.getLong(2), rs.getLong(3)) }.one()
        }
        val items = """{"combo":[{"sku_id":${sku[0]},"qty_base":20},{"sku_id":${other[0]},"qty_base":10}]}"""
        val comboVersion = fresh.db.jdbi.withHandle<Long, Exception> { h ->
            offer(h, "PROMO-COMBO", "pct_discount", "discount_bp, rule, ", "1000, '$items'::jsonb, ", "active", null, null, "2026-12-01", "2027-12-31", level = "memo", qualify = false)
        }
        val freeVersion = fresh.db.jdbi.withHandle<Long, Exception> { h ->
            offer(h, "PROMO-COMBO-FREE", "free_qty", "reward_sku_id, reward_qty_base, rule, ", "${other[0]}, 3, '$items'::jsonb, ", "active", null, null, "2026-12-01", "2027-12-31", level = "memo", qualify = false)
        }
        val d = java.time.LocalDate.parse(day)
        val row = fresh.db.jdbi.withHandle<PromoOffers.Row, Exception> { h -> PromoOffers.byVersionIds(h, listOf(comboVersion)).rows.single() }
        assertEquals(com.aktcl.aron.rules.PromoLevel.MEMO, row.offer.level)
        assertEquals(setOf(com.aktcl.aron.rules.ComboItem(sku[0], 20), com.aktcl.aron.rules.ComboItem(other[0], 10)), row.offer.combo.toSet())
        assertEquals(null, row.offer.thresholdQtyBase)
        val served = PromoOffers.json(row)
        assertEquals(2, (served.getValue("combo") as kotlinx.serialization.json.JsonArray).size); assertEquals(JsonPrimitive(false), served.getValue("per_set"))
        assertEquals(true, fresh.db.jdbi.withHandle<Boolean, Exception> { h -> PromoOffers.activeFor(h, d, d, listOf(routeId)).any { it.offer.offerVersionId == comboVersion } }, "a combo is served to the phone")
        // the complete set (20 + 10): 10 percent of what the two lines cost, one memo-level row (no SKU, no line)
        val set = listOf(other[0], other[1], other[2], 10L)
        val v = Money.divHalfUp((gross(20) + Money.lineGrossMtk(10, other[1], other[2])) * 1000, 10_000)
        val ok = sale(20, listOf(D("offer", 30, v, comboVersion, memoLevel = true)), listOf(comboVersion), second = set)
        val res = send(ok)
        assertEquals(ok.map { "accepted" }, ok.map { res.ack(it) }, res.acks.toString())
        assertEquals(1, count("SELECT count(*) FROM app.memo_discount WHERE memo_client_uuid = '${uuidOf(ok[1])}' AND sku_id IS NULL AND line_no IS NULL AND kind = 'offer' AND value_mtk = $v AND offer_version_id = $comboVersion"))
        assertEquals(v, count("SELECT offer_discount_mtk FROM app.memo WHERE client_uuid = '${uuidOf(ok[1])}'"))
        // a partial set claiming the combo, a wrong value, and the combo priced as a percent of more than the combo units are quarantined, never stored
        val partial = sale(20, listOf(D("offer", 29, v, comboVersion, memoLevel = true)), listOf(comboVersion), second = listOf(other[0], other[1], other[2], 9L))
        assertEquals("quarantined arithmetic_mismatch", send(partial).ack(partial[1])); assertEquals(0, stored(partial))
        val wrong = sale(20, listOf(D("offer", 30, v + 1, comboVersion, memoLevel = true)), listOf(comboVersion), second = set)
        assertEquals("quarantined arithmetic_mismatch", send(wrong).ack(wrong[1])); assertEquals(0, stored(wrong))
        val wholeMemo = sale(40, listOf(D("offer", 50, Money.divHalfUp((gross(40) + Money.lineGrossMtk(10, other[1], other[2])) * 1000, 10_000), comboVersion, memoLevel = true)), listOf(comboVersion), second = set)
        assertEquals("quarantined arithmetic_mismatch", send(wholeMemo).ack(wholeMemo[1])); assertEquals(0, stored(wholeMemo))
        // an older phone skipped the combo (it cannot read a memo-level offer with no threshold): its complete set claims nothing, is accepted untouched and counted, never refused
        val old = sale(20, emptyList(), emptyList(), second = set)
        val ro = send(old)
        assertEquals(old.map { "accepted" }, old.map { ro.ack(it) }, ro.acks.toString())
        assertEquals(0, count("SELECT offer_discount_mtk FROM app.memo WHERE client_uuid = '${uuidOf(old[1])}'"))
        assertEquals(1, count("SELECT count(*) FROM app.memo WHERE client_uuid = '${uuidOf(old[1])}' AND 'promo_not_applied' = ANY(server_flags)"), "counted, not refused")
        // combo free goods: 3 units of the reward SKU as a free line at ITS list price, offset by a free_goods row of that SKU
        val fv = Money.lineGrossMtk(3, other[1], other[2])
        val free = sale(20, listOf(D("free_goods", 3, fv, freeVersion, sku = other[0])), listOf(freeVersion), freeQty = 3, reward = other, second = set)
        val rf = send(free)
        assertEquals(free.map { "accepted" }, free.map { rf.ack(it) }, rf.acks.toString())
        assertEquals(1, count("SELECT count(*) FROM app.memo_line WHERE memo_client_uuid = '${uuidOf(free[1])}' AND line_kind = 'promo_free' AND sku_id = ${other[0]} AND qty_base = 3"))
        assertEquals(gross(20) + Money.lineGrossMtk(10, other[1], other[2]), count("SELECT net_mtk FROM app.memo WHERE client_uuid = '${uuidOf(free[1])}'"), "net is the bought goods only")
        val noLine = sale(20, listOf(D("free_goods", 3, fv, freeVersion, sku = other[0])), listOf(freeVersion), freeQty = 0, reward = other, second = set)
        assertEquals("quarantined arithmetic_mismatch", send(noLine).ack(noLine[1])); assertEquals(0, stored(noLine))
        val partialFree = sale(20, listOf(D("free_goods", 3, fv, freeVersion, sku = other[0])), listOf(freeVersion), freeQty = 3, reward = other, second = listOf(other[0], other[1], other[2], 9L))
        assertEquals("quarantined arithmetic_mismatch", send(partialFree).ack(partialFree[1])); assertEquals(0, stored(partialFree))
    }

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

    private fun pctClaim(version: Long, bp: Long = 1000, wrongBy: Long = 0, priceListDate: String = day, committedAt: String? = null, envRoute: Long = routeId, supersedes: String? = null, memoUuid: String = uuid()) =
        sale(40, listOf(D("offer", 40, Money.divHalfUp(gross(40) * bp, 10_000) + wrongBy, version)), listOf(version), priceListDate = priceListDate, committedAt = committedAt, envRoute = envRoute, supersedes = supersedes, memoUuid = memoUuid)

    private fun quarantined(f: List<JsonObject>) { assertEquals("quarantined arithmetic_mismatch", send(f).ack(f[1])); assertEquals(0, stored(f)) }

    /** S-R2 B1: only a version that WENT LIVE can be claimed. */
    @Test
    fun aSupersededDraftVersionAndAMemoLevelVersionAreNotClaimable() {
        val (v1, memoLevel, v2) = fresh.db.jdbi.withHandle<Triple<Long, Long, Long>, Exception> { h ->
            // a draft edited (50 percent, then 5 percent) and then activated: only the second version ever went live
            val offerId = h.createQuery("INSERT INTO app.offer (code, group_code, status) VALUES ('PROMO-EDITED', 'TEST', 'active') RETURNING id").mapTo(Long::class.java).one()
            val first = version(h, offerId, 1, "pct_discount", "discount_bp, ", "5000, ", "2026-12-01", "2027-12-31")
            val second = version(h, offerId, 2, "pct_discount", "discount_bp, ", "500, ", "2026-12-01", "2027-12-31")
            listOf(first, second).forEach { h.execute("INSERT INTO app.offer_version_product (offer_version_id, product_level, product_id) VALUES ($it, 'sku', ${sku[0]})") }
            h.execute("UPDATE app.offer SET current_version_id = $second WHERE id = $offerId")
            val actor = h.createQuery("SELECT id FROM app.app_user WHERE username = 'aron.system'").mapTo(Long::class.java).one()
            h.execute("INSERT INTO app.offer_status_change (offer_id, from_status, to_status, request_uuid, reason, actor) VALUES ($offerId, 'draft', 'active', gen_random_uuid(), 'activated for the test', $actor)")
            val ml = offer(h, "PROMO-MEMOLEVEL", "pct_discount", "discount_bp, ", "1000, ", "active", null, null, "2026-12-01", "2027-12-31", level = "memo")
            Triple(first, ml, second)
        }
        quarantined(pctClaim(v1, bp = 5000))
        quarantined(pctClaim(memoLevel))
        val ok = pctClaim(v2, bp = 500)
        val res = send(ok)
        assertEquals(ok.map { "accepted" }, ok.map { res.ack(it) }, "the live version is claimable: " + res.acks.toString())
        assertEquals(1, stored(ok))
    }

    @Test
    fun anOfferNotYetLiveAtTheCommitOrEndedBeforeTheDayIsNotClaimableButOneEndedMidDayIs() {
        val (later, endedBefore, endedMidDay) = fresh.db.jdbi.withHandle<Triple<Long, Long, Long>, Exception> { h ->
            Triple(
                offer(h, "PROMO-LATE", "pct_discount", "discount_bp, ", "1000, ", "active", null, null, "2026-12-01", "2027-12-31", activatedAt = "2027-02-01T00:00:00Z"),
                offer(h, "PROMO-GONE", "pct_discount", "discount_bp, ", "1000, ", "inactive", null, null, "2026-12-01", "2027-12-31", endedAt = "2027-01-02T10:00:00Z"), // before 2027-01-03 00:00 Dhaka (= 2027-01-02T18:00Z)
                offer(h, "PROMO-MIDDAY", "pct_discount", "discount_bp, ", "1000, ", "inactive", null, null, "2026-12-01", "2027-12-31", endedAt = "2027-01-03T08:00:00Z"), // switched off during the day
            )
        }
        quarantined(pctClaim(later)); quarantined(pctClaim(endedBefore))
        val ok = pctClaim(endedMidDay)
        val res = send(ok)
        assertEquals(ok.map { "accepted" }, ok.map { res.ack(it) }, "an honest phone holding the morning bundle: " + res.acks.toString())
    }

    /** S-R2 B2: the memo's own date is its business date or the day before. */
    @Test
    fun aPriceListDateOtherThanTheBusinessDateOrTheDayBeforeIsQuarantined() {
        quarantined(pctClaim(pctVersion, priceListDate = "2027-01-01")) // two days back
        quarantined(pctClaim(pctVersion, priceListDate = "2027-01-04")) // after
        val before = pctClaim(pctVersion, priceListDate = "2027-01-02") // opened before Dhaka midnight
        val res = send(before)
        assertEquals(before.map { "accepted" }, before.map { res.ack(it) }, res.acks.toString())
    }

    /** S-R2 B3: a family that arrives in pieces is judged by the same check when it completes, in either order, and a replay changes nothing. */
    @Test
    fun aSplitFamilyIsJudgedWhenItCompletesInBothOrdersAndAReplayChangesNothing() {
        fun flags(f: List<JsonObject>) = count("SELECT count(*) FROM app.memo WHERE client_uuid = '${uuidOf(f[1])}' AND 'arithmetic_mismatch' = ANY(server_flags) AND 'promo_mismatch' = ANY(server_flags)")
        // header first, children later: over-discounted
        val bad = pctClaim(pctVersion, wrongBy = 10_000)
        send(bad.take(2)); assertEquals(1, stored(bad)); assertEquals(0, flags(bad), "not judged while children are missing")
        send(bad.drop(2)); assertEquals(1, flags(bad), "judged when complete")
        send(bad); send(bad.take(2)); send(bad.drop(2)); assertEquals(1, flags(bad), "a replay changes nothing")
        assertEquals(1, count("SELECT count(*) FROM app.memo WHERE client_uuid = '${uuidOf(bad[1])}' AND cardinality(array_positions(server_flags, 'promo_mismatch')) = 1"), "each flag once")
        // header first, children later: a right claim stays clean
        val good = pctClaim(pctVersion)
        send(good.take(2)); send(good.drop(2))
        assertEquals(1, stored(good)); assertEquals(0, count("SELECT count(*) FROM app.memo WHERE client_uuid = '${uuidOf(good[1])}' AND 'promo_mismatch' = ANY(COALESCE(server_flags, '{}'))"))
        // children first (held for their parent), then the header, then the children again
        val bad2 = pctClaim(pctVersion, wrongBy = 10_000)
        send(bad2.drop(2)); send(bad2.take(2)); send(bad2.drop(2))
        assertEquals(1, stored(bad2)); assertEquals(1, flags(bad2))
        val good2 = pctClaim(pctVersion)
        send(good2.drop(2)); send(good2.take(2)); send(good2.drop(2))
        assertEquals(1, stored(good2)); assertEquals(0, count("SELECT count(*) FROM app.memo WHERE client_uuid = '${uuidOf(good2[1])}' AND 'promo_mismatch' = ANY(COALESCE(server_flags, '{}'))"))
    }

    /** S-R2 B4: the free line is tied to its free_goods row by SKU, price and value, not by quantity alone. */
    @Test
    fun aFreeLinePricedAtZeroWhileItsRowCarriesTheFullValueIsQuarantined() {
        val v = gross(4)
        val zero = sale(45, listOf(D("free_goods", 4, v, freeVersion)), listOf(freeVersion), freeQty = 4, freePrice = 0)
        quarantined(zero)
        val half = sale(45, listOf(D("free_goods", 4, v, freeVersion)), listOf(freeVersion), freeQty = 4, freePrice = sku[1] / 2)
        quarantined(half)
    }

    /** M2 (S-R2): an offer scoped to a route reaches every route of the bundle: the served scope names each route that matches, the phone's route-only nodes equal the server's full chain. */
    @Test
    fun anOfferScopedToARouteIsServedForEachBundleRouteThatMatches() {
        val d = java.time.LocalDate.parse(day)
        val (other, version) = fresh.db.jdbi.withHandle<Pair<Long, Long>, Exception> { h ->
            val o = h.createQuery("INSERT INTO app.route (code, name, zone_id, kind, visit_kind, visit_days_mask) SELECT 'PROMO-OTHER', 'Other route', zone_id, 'sr', 'daily', 127 FROM app.route WHERE id = $routeId RETURNING id").mapTo(Long::class.java).one()
            val v = offer(h, "PROMO-TWOROUTES", "pct_discount", "discount_bp, ", "1500, ", "active", null, null, "2026-12-01", "2027-12-31")
            h.execute("INSERT INTO app.offer_version_scope (offer_version_id, node_type, node_id) VALUES ($v, 'route', $o)")
            h.execute("INSERT INTO app.offer_version_scope (offer_version_id, node_type, node_id) VALUES ($v, 'route', $routeId)")
            o to v
        }
        val served = fresh.db.jdbi.withHandle<List<PromoOffers.Row>, Exception> { h -> PromoOffers.activeFor(h, d, d, listOf(routeId, other)) }
        assertEquals(setOf(com.aktcl.aron.rules.ScopeRef("route", routeId), com.aktcl.aron.rules.ScopeRef("route", other)), served.single { it.offerVersionIdOf() == version }.offer.scope)
        val onlyOther = fresh.db.jdbi.withHandle<List<PromoOffers.Row>, Exception> { h -> PromoOffers.activeFor(h, d, d, listOf(other)) }
        assertEquals(setOf(com.aktcl.aron.rules.ScopeRef("route", other)), onlyOther.single { it.offerVersionIdOf() == version }.offer.scope)
    }

    /** M1 (S-R2/S-R3): a REAL edit (supersedes_client_uuid) keeps the original memo's offer version although the offer was switched off mid-day; the edit carries the original's business date and is accepted under the went-live rule. What bounds an edit in time: its business date (the ingest window), the day locks (Final Submit) and the date checks of the promotion header. */
    @Test
    fun aRealEditKeepingAnOfferSwitchedOffMidDayIsAccepted() {
        val paused = fresh.db.jdbi.withHandle<Long, Exception> { h -> offer(h, "PROMO-PAUSED", "pct_discount", "discount_bp, ", "1000, ", "inactive", null, null, "2026-12-01", "2027-12-31", endedAt = "2027-01-03T09:00:00Z") }
        val original = pctClaim(paused)
        val first = send(original)
        assertEquals(original.map { "accepted" }, original.map { first.ack(it) }, first.acks.toString())
        val edit = pctClaim(paused, supersedes = uuidOf(original[1]), committedAt = "2027-01-03T10:00:00Z") // committed after the switch-off, same business date
        val res = send(edit)
        assertEquals(edit.map { "accepted" }, edit.map { res.ack(it) }, res.acks.toString())
        assertEquals(1, count("SELECT count(*) FROM app.memo WHERE client_uuid = '${uuidOf(edit[1])}' AND supersedes_client_uuid = '${uuidOf(original[1])}'"))
    }

    /** S-R3 B6: the scope chain is the OUTLET's own route; a route_id the client names does not move it. An SR on routes A and B sells at an outlet of A with route_id = B and does not get B's offer. */
    @Test
    fun aForgedRouteIdDoesNotBringTheOfferOfAnotherRoute() {
        val (other, version) = fresh.db.jdbi.withHandle<Pair<Long, Long>, Exception> { h ->
            val b = h.createQuery("INSERT INTO app.route (code, name, zone_id, kind, visit_kind, visit_days_mask) SELECT 'PROMO-B', 'Route B', zone_id, 'sr', 'daily', 127 FROM app.route WHERE id = $routeId RETURNING id").mapTo(Long::class.java).one()
            h.execute("INSERT INTO app.route_assignment (route_id, user_id, kind, valid_from, reason) VALUES ($b, $sr, 'primary', DATE '2026-01-01', 'test')")
            val v = offer(h, "PROMO-ONLY-B", "pct_discount", "discount_bp, ", "4000, ", "active", null, null, "2026-12-01", "2027-12-31")
            h.execute("INSERT INTO app.offer_version_scope (offer_version_id, node_type, node_id) VALUES ($v, 'route', $b)")
            b to v
        }
        val forged = pctClaim(version, bp = 4000, envRoute = other)
        // a fresh service: the uploader's routes are cached per instance, and route B was assigned just now
        val fresher = IngestService(fresh.db, DbServerConfig(fresh.db, RegistryDefaults(), clock), SqlReachResolver(fresh.db, GeoRepository(fresh.db, clock), clock), clock)
        val res = send(forged, fresher)
        assertEquals("quarantined arithmetic_mismatch", res.ack(forged[1]), "the outlet is on its own route, not on B: " + res.acks.toString())
        assertEquals(0, stored(forged))
    }

    /** B6, direct: an outlet moved to another route is judged on the route it is on NOW (server data), whatever route a record names. */
    @Test
    fun theScopeChainIsTheOutletsOwnRouteAfterAMove() {
        val moved = fresh.db.jdbi.withHandle<Long, Exception> { h ->
            h.createQuery("INSERT INTO app.route (code, name, zone_id, kind, visit_kind, visit_days_mask) SELECT 'PROMO-MV', 'Moved to', zone_id, 'sr', 'daily', 127 FROM app.route WHERE id = $routeId RETURNING id").mapTo(Long::class.java).one()
        }
        fun nodes() = fresh.db.jdbi.withHandle<Set<com.aktcl.aron.rules.ScopeRef>, Exception> { h -> PromoOffers.outletNodes(h, outletId) }
        val before = nodes()
        fresh.db.jdbi.useHandle<Exception> { it.execute("UPDATE app.outlet SET route_id = $moved WHERE id = $outletId") }
        try {
            assertTrue(com.aktcl.aron.rules.ScopeRef("route", moved) in nodes() && com.aktcl.aron.rules.ScopeRef("route", routeId) !in nodes())
            assertTrue(com.aktcl.aron.rules.ScopeRef("route", routeId) in before)
        } finally {
            fresh.db.jdbi.useHandle<Exception> { it.execute("UPDATE app.outlet SET route_id = $routeId WHERE id = $outletId") }
        }
        assertEquals(before, nodes())
    }

    /**
     * D-PROMO-SLAB-01: a TIERED percent offer is recomputed by the server with the same tier the phone used (the shared calculation over the stored `rule`), at both sides of a boundary, and a claim of
     * another tier's rate, or of a tier the quantity is not in, is quarantined as any other mismatch. The offer is scoped to a sub-channel no outlet has, which the test outlet takes for the
     * duration, so no other test sees it.
     */
    @Test
    fun aTieredOfferIsRecomputedWithTheTierOfTheQuantityAndAWrongTierIsQuarantined() {
        val rule = """{"tiers":[{"from_qty_base":20,"to_qty_base":39,"discount_bp":100},{"from_qty_base":40,"to_qty_base":null,"discount_bp":300}]}"""
        val (vid, special, old) = fresh.db.jdbi.inTransaction<Triple<Long, Long, Long?>, Exception> { h ->
            val sc = h.createQuery("INSERT INTO app.sub_channel (channel, code, name) VALUES ('GT', 'SC-TIER', 'Tier test') RETURNING id").mapTo(Long::class.java).one()
            val v = offer(h, "PROMO-TIER", "pct_discount", "rule, ", "'$rule'::jsonb, ", "active", null, null, "2026-12-01", "2027-12-31")
            h.execute("INSERT INTO app.offer_version_scope (offer_version_id, node_type, node_id) VALUES ($v, 'sub_channel', $sc)")
            val was = h.createQuery("SELECT sub_channel_id FROM app.outlet WHERE id = $outletId").mapTo(Long::class.javaObjectType).one()
            Triple(v, sc, was)
        }
        fun at(bp: Long) = fun(qty: Long) = Money.divHalfUp(gross(qty) * bp, 10_000)
        fun claim(qty: Long, value: Long) = sale(qty, listOf(D("offer", qty, value, vid)), listOf(vid))
        fresh.db.jdbi.useHandle<Exception> { it.execute("UPDATE app.outlet SET sub_channel_id = $special WHERE id = $outletId") }
        try {
            // the tier of the quantity: 39 is the last of the first tier (1%), 40 the first of the open tier (3%)
            val a = claim(39, at(100)(39)); assertEquals("accepted", send(a).ack(a[1]))
            val b = claim(40, at(300)(40)); assertEquals("accepted", send(b).ack(b[1]))
            assertEquals(at(300)(40), count("SELECT offer_discount_mtk FROM app.memo WHERE client_uuid = '${uuidOf(b[1])}'"))
            // the other tier's rate, or a rate below the first threshold, is a mismatch and nothing is stored
            quarantined(claim(40, at(100)(40)))
            quarantined(claim(39, at(300)(39)))
            quarantined(claim(19, at(100)(19)))
        } finally {
            fresh.db.jdbi.useHandle<Exception> { it.execute("UPDATE app.outlet SET sub_channel_id = ${old ?: "NULL"} WHERE id = $outletId") }
        }
    }

    /** S-R3 B5: committed_at is the phone's own clock: its Dhaka date must be the business date or the next day, and the offer must have gone live before the business day ENDED. */
    @Test
    fun aForgedCommittedAtCannotReachAnOfferThatWentLiveAfterTheBusinessDay() {
        val (late) = fresh.db.jdbi.withHandle<List<Long>, Exception> { h ->
            // activated 2027-01-10: long after business date 2027-01-03 ended
            listOf(offer(h, "PROMO-JAN10", "pct_discount", "discount_bp, ", "1000, ", "active", null, null, "2026-12-01", "2027-12-31", activatedAt = "2027-01-10T00:00:00Z"))
        }
        quarantined(pctClaim(late, committedAt = "2027-02-01T00:00:00Z")) // committed_at forged forward (and the commit date is out of bounds)
        quarantined(pctClaim(late, committedAt = "2027-01-10T12:00:00Z")) // a believable commit time for the activation, still a Jan 3 memo (commit date out of bounds)
        // the activation rule on its own: committed the next Dhaka day (in bounds), the offer activated after the business day ended but before that commit
        val jan4 = fresh.db.jdbi.withHandle<Long, Exception> { h -> offer(h, "PROMO-JAN4", "pct_discount", "discount_bp, ", "1000, ", "active", null, null, "2026-12-01", "2027-12-31", activatedAt = "2027-01-04T10:00:00Z") }
        quarantined(pctClaim(jan4, committedAt = "2027-01-04T12:00:00Z"))
        // activated in the evening of the business day itself, after the commit: refused too (went live after the memo was committed)
        val evening = fresh.db.jdbi.withHandle<Long, Exception> { h -> offer(h, "PROMO-EVE", "pct_discount", "discount_bp, ", "1000, ", "active", null, null, "2026-12-01", "2027-12-31", activatedAt = "2027-01-03T12:00:00Z") }
        quarantined(pctClaim(evening, committedAt = "2027-01-03T01:00:00Z"))
        // a late straddling sale, committed the next Dhaka day after the offer went live in the business day: accepted
        val ok = pctClaim(evening, committedAt = "2027-01-03T20:00:00Z") // 2027-01-04 02:00 Dhaka
        val res = send(ok)
        assertEquals(ok.map { "accepted" }, ok.map { res.ack(it) }, res.acks.toString())
    }

    /** S-R3 B7: the header alone is judged at store time; a family that never completes is flagged at the day close. */
    @Test
    fun aHeaderAloneIsJudgedAtStoreAndAnIncompleteFamilyIsFlaggedAtTheDayClose() {
        val gone = fresh.db.jdbi.withHandle<Long, Exception> { h -> offer(h, "PROMO-GONE2", "pct_discount", "discount_bp, ", "1000, ", "inactive", null, null, "2026-12-01", "2027-12-31", endedAt = "2027-01-02T10:00:00Z") }
        val bad = pctClaim(gone)
        val headerOnly = bad.take(2)
        assertEquals("quarantined arithmetic_mismatch", send(headerOnly).ack(headerOnly[1]), "the header alone names a version that had ended")
        assertEquals(0, stored(bad))
        // a live claim whose discount row never comes: stored, then flagged when the day closes
        val live = pctClaim(pctVersion)
        send(live.take(3)) // visit, memo, line: the discount row is never sent
        assertEquals(1, stored(live))
        fresh.db.jdbi.useHandle<Exception> { h -> com.aktcl.aron.backend.sync.PromoRecheck.flagIncompleteAtDayClose(h, sr, java.time.LocalDate.parse(day)) }
        assertEquals(1, count("SELECT count(*) FROM app.memo WHERE client_uuid = '${uuidOf(live[1])}' AND 'promo_mismatch' = ANY(server_flags) AND 'arithmetic_mismatch' = ANY(server_flags)"))
        // and an offer discount stated with no version behind it is refused outright
        val noVersion = sale(40, listOf(D("offer", 40, 1000, null)), emptyList())
        quarantined(noVersion)
    }

    private val cycle = AtomicInteger(0)

    /** A real Sales Submit (`day_submit`) record of the uploader's route for the test day; its money is not compared by the ingest, only stored. */
    private fun daySubmit(): JsonObject {
        val sub = uuid()
        return buildJsonObject {
            put("type", "day_submit"); put("client_uuid", sub); put("family_uuid", sub); put("rank", 0); put("schema_version", 1)
            put("business_date", day); put("captured_at", "2027-01-03T03:55:00Z"); put("captured_elapsed_ms", 0); put("boot_count", 0)
            put("clock_offset_ms", 0); put("captured_offline", false); put("route_id", routeId); put("config_version", 1)
            put("payload", json(
                """{"scope":"route_day","submit_cycle":${cycle.incrementAndGet()},"device_counts":{},"device_money":{"active_memo_count":0,"gross_mtk":0,"offer_discount_mtk":0,"drp_discount_mtk":0,
                   "qc_deduction_mtk":0,"net_mtk":0,"paid_mtk":0,"due_mtk":0,"due_collected_mtk":0,"net_by_category_mtk":{},"issued_qty_base_by_sku":{},"sold_qty_base_by_sku":{}},
                   "rejected_count":0,"quarantined_count":0,"pending_count":0,"submitted_with_dues":false,"dues_outstanding_mtk":0,"retailers_with_dues":0,"stock_slip_printed":false}""",
            ))
        }
    }

    private fun flagged(f: List<JsonObject>, flag: String) = count("SELECT count(*) FROM app.memo WHERE client_uuid = '${uuidOf(f[1])}' AND '$flag' = ANY(COALESCE(server_flags, '{}'))")

    /** S-R4 L5: through a REAL day_submit ingest, a family whose promotion row never came is flagged, and a complete family is not. */
    @Test
    fun aRealDaySubmitFlagsAnIncompleteFamilyAndNotACompleteOne() {
        val incomplete = pctClaim(pctVersion)
        send(incomplete.take(3)) // visit, memo, line: the offer row never comes
        val complete = pctClaim(pctVersion)
        val rc = send(complete)
        assertEquals(complete.map { "accepted" }, complete.map { rc.ack(it) }, rc.acks.toString())
        val res = send(listOf(daySubmit()))
        assertEquals("accepted", res.acks.single().status, res.acks.toString())
        assertEquals(1, flagged(incomplete, "promo_mismatch")); assertEquals(1, flagged(incomplete, "arithmetic_mismatch")); assertEquals(0, flagged(incomplete, "promo_incomplete"))
        assertEquals(0, flagged(complete, "promo_mismatch")); assertEquals(0, flagged(complete, "promo_incomplete"))
    }

    /** S-R4 L2: a memo whose own promotion row was refused for another reason gets the distinct `promo_incomplete`, never a lasting `promo_mismatch`. */
    @Test
    fun aMemoWhoseChildWasRefusedForAnotherReasonIsOnlyPromoIncomplete() {
        val f = pctClaim(pctVersion)
        send(f.take(3))
        val bad = JsonObject(f[3] + ("payload" to JsonObject((f[3]["payload"] as JsonObject) + ("kind" to JsonPrimitive("bogus")))))
        send(listOf(bad))
        assertTrue(count("SELECT count(*) FROM app.sync_rejected WHERE payload -> 'payload' ->> 'memo_client_uuid' = '${uuidOf(f[1])}'") >= 1, "the discount row was refused")
        send(listOf(daySubmit()))
        assertEquals(1, flagged(f, "promo_incomplete")); assertEquals(0, flagged(f, "promo_mismatch"))
    }

    /** S-R4 L1: a failing flag statement (a real SQL error, injected through the constructor of a test-only service) leaves the day_submit stored and the transaction usable. */
    @Test
    fun aFailingDayCloseFlagLeavesTheDaySubmitStoredAndTheTransactionUsable() {
        val faulty = IngestService(
            fresh.db, DbServerConfig(fresh.db, RegistryDefaults(), clock), SqlReachResolver(fresh.db, GeoRepository(fresh.db, clock), clock), clock,
            promoDayCloseFault = { h -> h.execute("SELECT 1/0") },
        )
        val submit = daySubmit()
        val res = send(listOf(submit), faulty)
        assertEquals("accepted", res.acks.single().status, "the day_submit is stored, not parked as server_error: " + res.acks.toString())
        assertEquals(1, count("SELECT count(*) FROM app.ingest_registry WHERE client_uuid = CAST('${uuidOf(submit)}' AS uuid) AND status = 'accepted'"))
        // and the next record of the same user goes through the same service as usual
        val next = pctClaim(pctVersion)
        val res2 = send(next, faulty)
        assertEquals(next.map { "accepted" }, next.map { res2.ack(it) }, res2.acks.toString())
    }

    /** S-R3 low: a promo_free line on a memo that claims nothing is judged (its row is missing). */
    @Test
    fun aFreeLineOnAMemoThatClaimsNothingIsQuarantined() {
        quarantined(sale(40, emptyList(), emptyList(), freeQty = 4))
    }

    /** Lead question: a memo flagged `promo_mismatch` or `promo_not_applied` is in the flagged-memos list of the portal (dw.v_memo_flags, which getFlaggedMemos reads). */
    @Test
    fun aPromoFlaggedMemoAppearsInTheFlaggedMemosView() {
        val bad = pctClaim(pctVersion, wrongBy = 10_000)
        send(bad.take(2)); send(bad.drop(2))
        val listed = count("SELECT count(*) FROM dw.v_memo_flags v JOIN app.memo m ON m.id = v.memo_id WHERE m.client_uuid = '${uuidOf(bad[1])}' AND 'promo_mismatch' = ANY(v.flags) AND 'arithmetic_mismatch' = ANY(v.flags)")
        assertEquals(1, listed)
        val old = sale(40, emptyList(), emptyList())
        send(old)
        assertEquals(1, count("SELECT count(*) FROM dw.v_memo_flags v JOIN app.memo m ON m.id = v.memo_id WHERE m.client_uuid = '${uuidOf(old[1])}' AND 'promo_not_applied' = ANY(v.flags)"))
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

    /**
     * D-PROMO-PORTAL-04 (lane promo-portal): an offer of a campaign that is PAUSED is left out of what the phone is served (the offer row stays active); a memo sold on a business day the campaign
     * was paused is never counted as under-discounted (the phone may or may not have had the offer); a memo of any other day is judged exactly as before; an offer of no campaign is not affected.
     * Every active offer of the class is put into one campaign for the test, so nothing else of the class decides the flag; the campaign is removed again at the end.
     */
    @Test
    fun aPausedCampaignLeavesTheBundleAndItsPauseDaysAreNotHeldAgainstTheOffer() {
        val offerId = count("SELECT offer_id FROM app.offer_version WHERE id = $pctVersion")
        val by = count("SELECT id FROM app.app_user WHERE username = 'aron.system'")
        val d = java.time.LocalDate.parse(day)
        fun served() = fresh.db.jdbi.withHandle<Boolean, Exception> { h -> PromoOffers.activeFor(h, d, d.plusDays(1), listOf(routeId)).any { it.offer.offerId == offerId } }
        fun current() = fresh.db.jdbi.withHandle<Boolean, Exception> { h -> PromoOffers.currentActive(h, d, d).any { it.offer.offerId == offerId } }
        fun sql(q: String) = fresh.db.jdbi.useHandle<Exception> { it.execute(q) }
        fun flagged(f: List<JsonObject>) = count("SELECT count(*) FROM app.memo WHERE client_uuid = '${uuidOf(f[1])}' AND 'promo_not_applied' = ANY(COALESCE(server_flags, '{}'))")
        assertTrue(served() && current(), "an offer of no campaign is served as before")
        val campaign = count("INSERT INTO app.campaign (code, name_en, valid_from, valid_to, status, created_by, updated_by) VALUES ('PAUSE-T', 'Pause test', DATE '2026-12-01', DATE '2027-12-31', 'approved', $by, $by) RETURNING id")
        try {
            sql("INSERT INTO app.campaign_offer (campaign_id, offer_id, added_by) SELECT $campaign, id, $by FROM app.offer WHERE status = 'active'")
            assertTrue(served(), "an approved campaign leaves its offers served")
            // A: paused and resumed the same day: the pause covers the memo's business day (both ends inclusive), the offer is served again, the memo is not counted
            sql("INSERT INTO app.campaign_pause (campaign_id, paused_on, resumed_on) VALUES ($campaign, DATE '$day', DATE '$day')")
            assertTrue(served() && current())
            val a = sale(40, emptyList(), emptyList()); val ra = send(a)
            assertEquals(a.map { "accepted" }, a.map { ra.ack(it) }, ra.acks.toString())
            assertEquals(0, flagged(a), "sold on a day the campaign was paused")
            // B: a pause that ended the day before does not cover the memo's day: the memo is counted as before
            sql("UPDATE app.campaign_pause SET paused_on = DATE '${d.minusDays(5)}', resumed_on = DATE '${d.minusDays(1)}' WHERE campaign_id = $campaign")
            val b = sale(40, emptyList(), emptyList()); val rb = send(b)
            assertEquals(b.map { "accepted" }, b.map { rb.ack(it) }, rb.acks.toString())
            assertEquals(1, flagged(b), "a day outside the pause is judged as before")
            // C: paused now (an open pause): the bundle and the live list leave the offer out, the offer row is untouched, and a memo of that day is not counted
            sql("UPDATE app.campaign_pause SET paused_on = DATE '$day', resumed_on = NULL WHERE campaign_id = $campaign")
            sql("UPDATE app.campaign SET status = 'paused' WHERE id = $campaign")
            assertTrue(!served() && !current(), "a paused campaign's offer is not served")
            assertEquals("active", fresh.db.jdbi.withHandle<String, Exception> { h -> h.createQuery("SELECT status FROM app.offer WHERE id = $offerId").mapTo(String::class.java).one() })
            val c = sale(40, emptyList(), emptyList()); val rc = send(c)
            assertEquals(c.map { "accepted" }, c.map { rc.ack(it) }, rc.acks.toString())
            assertEquals(0, flagged(c), "sold while the campaign is paused")
            // a memo that CLAIMS the paused offer is never refused for it: the claim is judged against its stored version, as always
            val claim = sale(40, listOf(D("offer", 40, Money.divHalfUp(gross(40) * 1000, 10_000), pctVersion)), listOf(pctVersion)); val rClaim = send(claim)
            assertEquals(claim.map { "accepted" }, claim.map { rClaim.ack(it) }, rClaim.acks.toString())
        } finally {
            sql("DELETE FROM app.campaign_pause WHERE campaign_id = $campaign"); sql("DELETE FROM app.campaign_offer WHERE campaign_id = $campaign"); sql("DELETE FROM app.campaign WHERE id = $campaign")
        }
        assertTrue(served() && current(), "removing the campaign serves the offer again")
    }

    /**
     * Lane audience-rules: an offer limited to an audience version is claimable by the outlets of that version's frozen run only. Membership has no date, so a newer version of the
     * audience changes nothing for the offer (it names the old version) or for a stored memo. The offers are also scoped to a sub-channel no outlet has, which the test outlet takes
     * for the duration, so no other test sees them. Every date is derived from the test day.
     */
    @Test
    fun anOfferLimitedToAnAudienceIsClaimableByTheFrozenMembersOnlyAndANewerAudienceVersionChangesNothing() {
        val d = java.time.LocalDate.parse(day)
        val from = d.minusDays(30).toString(); val to = d.plusDays(300).toString()
        val asOf = d.withDayOfMonth(1)
        fun audience(h: org.jdbi.v3.core.Handle, key: String, version: Int, member: Long?): Long {
            h.execute("INSERT INTO app.audience_def (def_key) VALUES ('$key') ON CONFLICT (def_key) DO NOTHING")
            val vid = h.createQuery(
                "INSERT INTO app.audience_def_version (audience_def_id, version, label_en, tree, lookback_months, content_sha256, change_reason, request_uuid) " +
                    "SELECT id, $version, 'Audience $key', CAST('{\"op\":\"all\",\"items\":[{\"measure\":\"sku_qty\",\"ids\":[${sku[0]}],\"mode\":\"total\",\"threshold\":1}]}' AS jsonb), 1, sha256(''::bytea), " +
                    "'Seeded by the test', gen_random_uuid() FROM app.audience_def WHERE def_key = '$key' RETURNING id",
            ).mapTo(Long::class.java).one()
            val run = h.createQuery(
                "INSERT INTO app.audience_run (audience_version_id, as_of_month, window_from, window_to, status, member_count, evaluated_outlets, members_sha256) " +
                    "VALUES ($vid, DATE '$asOf', DATE '${asOf.minusMonths(1)}', DATE '$asOf', 'complete', ${if (member == null) 0 else 1}, 1, sha256(''::bytea)) RETURNING id",
            ).mapTo(Long::class.java).one()
            if (member != null) h.execute("INSERT INTO app.audience_member (run_id, outlet_id, evidence) VALUES ($run, $member, CAST('{\"n\":1,\"leaves\":[{\"i\":0,\"months\":[40],\"total\":40}]}' AS jsonb))")
            return vid
        }
        class Made(val audIn: Long, val audOut: Long, val offerIn: Long, val offerOut: Long, val special: Long, val old: Long?)
        val m = fresh.db.jdbi.inTransaction<Made, Exception> { h ->
            val sc = h.createQuery("INSERT INTO app.sub_channel (channel, code, name) VALUES ('GT', 'SC-AUD', 'Audience test') RETURNING id").mapTo(Long::class.java).one()
            val audIn = audience(h, "recheck_in", 1, outletId); val audOut = audience(h, "recheck_out", 1, null)
            val offerIn = offer(h, "PROMO-AUD-IN", "pct_discount", "discount_bp, ", "1000, ", "active", null, null, from, to)
            val offerOut = offer(h, "PROMO-AUD-OUT", "pct_discount", "discount_bp, ", "1000, ", "active", null, null, from, to)
            for ((v, a) in listOf(offerIn to audIn, offerOut to audOut)) {
                h.execute("INSERT INTO app.offer_version_scope (offer_version_id, node_type, node_id) VALUES ($v, 'sub_channel', $sc)")
                h.execute("INSERT INTO app.offer_version_scope (offer_version_id, node_type, node_id) VALUES ($v, 'audience', $a)")
            }
            Made(audIn, audOut, offerIn, offerOut, sc, h.createQuery("SELECT sub_channel_id FROM app.outlet WHERE id = $outletId").mapTo(Long::class.javaObjectType).one())
        }
        fun nodes() = fresh.db.jdbi.withHandle<Set<com.aktcl.aron.rules.ScopeRef>, Exception> { h -> PromoOffers.outletNodes(h, outletId) }
        fresh.db.jdbi.useHandle<Exception> { it.execute("UPDATE app.outlet SET sub_channel_id = ${m.special} WHERE id = $outletId") }
        try {
            assertTrue(com.aktcl.aron.rules.ScopeRef("audience", m.audIn) in nodes() && com.aktcl.aron.rules.ScopeRef("audience", m.audOut) !in nodes())
            // a member's claim is recomputed and stored; the same claim on the audience the outlet is not in is a mismatch and nothing is stored
            val ok = pctClaim(m.offerIn)
            val res = send(ok)
            assertEquals(ok.map { "accepted" }, ok.map { res.ack(it) }, "a member claims the offer: " + res.acks.toString())
            assertEquals(1, stored(ok))
            quarantined(pctClaim(m.offerOut))
            // a newer version of the audience without the outlet: the offer names the old version, so the stored memo and a new claim are judged as before
            val newer = fresh.db.jdbi.inTransaction<Long, Exception> { h -> audience(h, "recheck_in", 2, null) }
            assertTrue(com.aktcl.aron.rules.ScopeRef("audience", m.audIn) in nodes() && com.aktcl.aron.rules.ScopeRef("audience", newer) !in nodes())
            assertEquals(null, fresh.db.jdbi.withHandle<String?, Exception> { h -> com.aktcl.aron.backend.sync.PromoRecheck.checkStored(h, uuidOf(ok[1])) }, "the stored memo still holds up")
            val later = pctClaim(m.offerIn)
            assertEquals("accepted", send(later).ack(later[1]))
        } finally {
            fresh.db.jdbi.useHandle<Exception> { it.execute("UPDATE app.outlet SET sub_channel_id = ${m.old ?: "NULL"} WHERE id = $outletId") }
        }
    }
}
