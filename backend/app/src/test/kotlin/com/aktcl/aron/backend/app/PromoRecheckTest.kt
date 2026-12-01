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
        level: String = "line", activatedAt: String = "2026-12-01T00:00:00Z", endedAt: String = "2026-12-02T00:00:00Z",
    ): Long {
        val offerId = h.createQuery("INSERT INTO app.offer (code, group_code, status) VALUES ('$code', 'TEST', '$status') RETURNING id").mapTo(Long::class.java).one()
        val vid = version(h, offerId, 1, type, cols, vals, from, to, level)
        h.execute("INSERT INTO app.offer_version_product (offer_version_id, product_level, product_id) VALUES ($vid, 'sku', ${sku[0]})")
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
    private fun sale(qty: Long, discounts: List<D>, claimed: List<Long>, freeQty: Long = 0, priceListDate: String = day, freePrice: Long? = null): List<JsonObject> {
        val visit = uuid(); val memo = uuid(); val memoNo = "sr1001-270103-${seq.incrementAndGet()}"
        val freeGross = if (freeQty > 0) Money.lineGrossMtk(freeQty, freePrice ?: sku[1], sku[2]) else 0L
        val gross = gross(qty) + freeGross
        val offer = discounts.sumOf { it.value }
        val raw = gross - offer; val net = Money.roundToPaisaHalfUp(raw)
        val nLines = 1 + (if (freeQty > 0) 1 else 0)
        val memoPayload = json(
            """{"visit_client_uuid":"$visit","outlet_id":$outletId,"memo_no":"$memoNo","memo_kind":"sale","committed_at":"${Instant.parse("${day}T00:00:00Z").plusSeconds(60L * minute.incrementAndGet())}",
               "price_list_date":"$priceListDate","price_type":"outlet","gross_mtk":$gross,"offer_discount_mtk":$offer,"drp_discount_mtk":0,"qc_deduction_mtk":0,
               "round_adj_mtk":${net - raw},"net_mtk":$net,"paid_mtk":$net,"due_mtk":0,"is_credit":false,"line_count":$nLines,"discount_line_count":${discounts.size},"qc_line_count":0,
               "offer_version_ids":${claimed.joinToString(",", "[", "]")},"rounding_mode":"half_up_paisa"}""",
        )
        val visitPayload = json(
            """{"visit_kind":"sr_call","outlet_id":$outletId,"opened_at":"${day}T03:41:00.120Z","sequence_no":1,"planned":true,"fix":$fix,
               "geo":{"verdict":"in_range","distance_m":38.4,"radius_m_used":100,"max_accuracy_m_used":100,"location_basis":"master","action":"sale_allowed"}}""",
        )
        fun line(no: Int, kind: String, q: Long, price: Long = sku[1]) = json(
            """{"memo_client_uuid":"$memo","line_no":$no,"sku_id":${sku[0]},"line_kind":"$kind","qty_entered":$q,"unit_entered":"stick","pack_factor":1,"qty_base":$q,
               "price_type":"outlet","price_valid_from":"2026-01-01","base_price_mtk":$price,"price_per_qty":${sku[2]},"gross_mtk":${Money.lineGrossMtk(q, price, sku[2])}}""",
        )
        val recs = mutableListOf(envelope("visit", visit, visit, 0, visitPayload), envelope("memo", memo, visit, 1, memoPayload), envelope("memo_line", uuid(), visit, 2, line(1, "sale", qty)))
        if (freeQty > 0) recs += envelope("memo_line", uuid(), visit, 2, line(2, "promo_free", freeQty, freePrice ?: sku[1]))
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

    private fun pctClaim(version: Long, bp: Long = 1000, wrongBy: Long = 0, priceListDate: String = day) =
        sale(40, listOf(D("offer", 40, Money.divHalfUp(gross(40) * bp, 10_000) + wrongBy, version)), listOf(version), priceListDate = priceListDate)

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

    /**
     * M3 (S-R2): an outlet moved to another route after the phone priced the sale. The ingest itself holds any record whose outlet is outside the uploader's reach `scope_out_of_reach`
     * before a promotion is looked at (so a promotion can never be the reason an honest memo of a moved outlet is held); the promotion check still reads the scope chain from the
     * route the memo was sold on, so a memo that does pass the scope check (the outlet moved to a route the uploader also works) is judged by the same nodes the phone used.
     */
    @Test
    fun theScopeChainOfAMemoIsTheRouteItWasSoldOnEvenIfTheOutletMovedSince() {
        val moved = fresh.db.jdbi.withHandle<Long, Exception> { h ->
            h.createQuery("INSERT INTO app.route (code, name, zone_id, kind, visit_kind, visit_days_mask) SELECT 'PROMO-MV', 'Moved to', zone_id, 'sr', 'daily', 127 FROM app.route WHERE id = $routeId RETURNING id").mapTo(Long::class.java).one()
        }
        fun nodes(hint: Long?) = fresh.db.jdbi.withHandle<Set<com.aktcl.aron.rules.ScopeRef>, Exception> { h -> PromoOffers.outletNodes(h, outletId, hint) }
        val before = nodes(null)
        fresh.db.jdbi.useHandle<Exception> { it.execute("UPDATE app.outlet SET route_id = $moved WHERE id = $outletId") }
        try {
            assertTrue(com.aktcl.aron.rules.ScopeRef("route", moved) in nodes(null), "no hint: the outlet as it is now")
            val sold = nodes(routeId)
            assertTrue(com.aktcl.aron.rules.ScopeRef("route", routeId) in sold && com.aktcl.aron.rules.ScopeRef("route", moved) !in sold, "the route the memo was sold on")
            assertEquals(before, sold, "the very nodes the phone used before the move")
            assertEquals(nodes(null), nodes(moved), "a hint equal to the outlet's route changes nothing")
        } finally {
            fresh.db.jdbi.useHandle<Exception> { it.execute("UPDATE app.outlet SET route_id = $routeId WHERE id = $outletId") }
        }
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

    /** M1 (S-R2): an edit keeps the original memo's offer version although the offer was switched off since; the server accepts it under the went-live rule. */
    @Test
    fun anEditKeepingAnOfferSwitchedOffMidDayIsAccepted() {
        val paused = fresh.db.jdbi.withHandle<Long, Exception> { h -> offer(h, "PROMO-PAUSED", "pct_discount", "discount_bp, ", "1000, ", "inactive", null, null, "2026-12-01", "2027-12-31", endedAt = "2027-01-03T09:00:00Z") }
        val edit = pctClaim(paused)
        val res = send(edit)
        assertEquals(edit.map { "accepted" }, edit.map { res.ack(it) }, res.acks.toString())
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
}
