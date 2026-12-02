package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.analytics.Aggregator
import com.aktcl.aron.backend.masterdata.GeoRepository
import com.aktcl.aron.backend.masterdata.SqlReachResolver
import com.aktcl.aron.backend.platform.DbServerConfig
import com.aktcl.aron.backend.platform.RegistryDefaults
import com.aktcl.aron.backend.sync.IngestService
import com.aktcl.aron.backend.sync.SyncBatchRequest
import com.aktcl.aron.backend.sync.Uploader
import com.aktcl.aron.contract.Role
import com.aktcl.aron.rules.Money
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jdbi.v3.core.Handle
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.io.File
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * getPromotionReport (contract 1.30.0, S-PROMO1): the promotions applied on memos from `dw.v_memo_promotion` (V0214) under the caller's reach. Memos of sr1001 on 2027-01-03, cloned from one stored sale:
 * A, B in Z-MIR, C in Z-SOU (another territory of D-DHK), D in Z-XFM (another division); a voided, a superseded and a data-voided memo that must not count; H (flagged, no rows) and I (flagged) for the flag counts.
 * Offer 1 is a percent offer, offer 2 free goods; two SKUs of two brands.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PromotionReportApiTest {
    private val repoRoot = File(System.getProperty("aron.repoRoot") ?: "../..")
    private lateinit var world: ApiWorld
    private val day = ApiWorld.BUSINESS_DATE
    private var offer1 = 0L; private var version1 = 0L; private var offer2 = 0L; private var version2 = 0L
    private var sku1 = 0L; private var sku2 = 0L; private var brand1 = 0L; private var brand2 = 0L

    /** memo_no, zone, raw status, server flags, promotion rows (kind, sku 1 or 2, qty, value, offer 1 or 2). */
    private data class M(val no: String, val zone: String, val status: String, val flags: String, val rows: List<R>)
    private data class R(val kind: String, val sku: Int, val qty: Long, val value: Long, val offer: Int)
    private val memos = listOf(
        M("sr1001-270103-801", "Z-MIR", "active", "", listOf(R("offer", 1, 20, 1_000, 1), R("free_goods", 1, 4, 500, 2), R("offer", 2, 10, 300, 1))),
        M("sr1001-270103-802", "Z-MIR", "active", "", listOf(R("offer", 1, 20, 2_000, 1))),
        M("sr1001-270103-803", "Z-SOU", "active", "", listOf(R("offer", 1, 20, 4_000, 1))),
        M("sr1001-270103-804", "Z-XFM", "active", "", listOf(R("offer", 1, 20, 8_000, 1))),
        M("sr1001-270103-805", "Z-MIR", "voided", "", listOf(R("offer", 1, 20, 99_999, 1))),
        M("sr1001-270103-806", "Z-MIR", "superseded", "", listOf(R("offer", 1, 20, 77_777, 1))),
        M("sr1001-270103-807", "Z-MIR", "data_void", "", listOf(R("offer", 1, 20, 55_555, 1))),
        M("sr1001-270103-808", "Z-MIR", "active", "promo_not_applied", emptyList()),
        M("sr1001-270103-809", "Z-SOU", "active", "promo_incomplete", emptyList()),
        M("sr1001-270103-810", "Z-MIR", "voided", "promo_mismatch", emptyList()),
    )
    private val flagged = mapOf("sr1001-270103-801" to "promo_mismatch")

    @BeforeAll
    fun setUp() {
        world = ApiWorld(repoRoot)
        world.fresh.db.jdbi.useHandle<Exception> { h -> seed(h) }
    }

    @AfterAll
    fun tearDown() { world.close() }

    private fun seed(h: Handle) {
        h.execute(
            """
            INSERT INTO app.territory (code, name, name_bn, division_id) SELECT 'T-DHK-S', 'Dhaka South', 'ঢাকা দক্ষিণ', id FROM app.division WHERE code = 'D-DHK';
            INSERT INTO app.house (code, name, territory_id) SELECT 'H-SOU', 'South House', id FROM app.territory WHERE code = 'T-DHK-S';
            INSERT INTO app.zone (code, name, name_bn, territory_id, house_id, dep_name)
              SELECT 'Z-SOU', 'South', 'দক্ষিণ', t.id, hs.id, 'South DEP' FROM app.territory t, app.house hs WHERE t.code = 'T-DHK-S' AND hs.code = 'H-SOU';
            INSERT INTO app.division (code, name, name_bn, wing_id) SELECT 'D-XFM', 'Far Division', 'দূর বিভাগ', id FROM app.wing WHERE code = 'W-CEN';
            INSERT INTO app.territory (code, name, name_bn, division_id) SELECT 'T-XFM', 'Far', 'দূর', id FROM app.division WHERE code = 'D-XFM';
            INSERT INTO app.house (code, name, territory_id) SELECT 'H-XFM', 'Far House', id FROM app.territory WHERE code = 'T-XFM';
            INSERT INTO app.zone (code, name, name_bn, territory_id, house_id, dep_name)
              SELECT 'Z-XFM', 'Far', 'দূর', t.id, hs.id, 'Far DEP' FROM app.territory t, app.house hs WHERE t.code = 'T-XFM' AND hs.code = 'H-XFM';
            INSERT INTO app.route (code, name, display_label, zone_id, kind, visit_kind, visit_days_mask, sequence_no)
              SELECT r.code, r.code, 'Daily', z.id, 'sr', 'daily', 127, 1 FROM (VALUES ('SOU-SR-D', 'Z-SOU'), ('XFM-SR-D', 'Z-XFM')) AS r(code, zone) JOIN app.zone z ON z.code = r.zone;
            """.trimIndent(),
        )
        // two SKUs of two different brands
        val skus = h.createQuery("SELECT DISTINCT ON (b.id) s.id, b.id FROM app.sku s JOIN app.product_node v ON v.id = s.variant_id JOIN app.product_node b ON b.id = v.parent_id ORDER BY b.id, s.id LIMIT 2")
            .map { rs, _ -> rs.getLong(1) to rs.getLong(2) }.list()
        check(skus.size == 2) { "the seed needs two brands" }
        sku1 = skus[0].first; brand1 = skus[0].second; sku2 = skus[1].first; brand2 = skus[1].second
        fun offer(code: String, type: String, cols: String, vals: String): Pair<Long, Long> {
            val o = h.createQuery("INSERT INTO app.offer (code, group_code, status) VALUES ('$code', 'TEST', 'active') RETURNING id").mapTo(Long::class.java).one()
            val v = h.createQuery("INSERT INTO app.offer_version (offer_id, version_no, offer_type, level, title_en, title_bn, valid_from, valid_to, ${cols}stacking) VALUES ($o, 1, '$type', 'line', 'Title $code', 'শিরোনাম $code', DATE '2026-12-01', DATE '2027-12-31', ${vals}'exclusive') RETURNING id")
                .mapTo(Long::class.java).one()
            h.execute("UPDATE app.offer SET current_version_id = $v WHERE id = $o")
            return o to v
        }
        offer("PR-PCT", "pct_discount", "discount_bp, ", "1000, ").let { offer1 = it.first; version1 = it.second }
        offer("PR-FREE", "free_qty", "threshold_qty_base, reward_sku_id, reward_qty_base, ", "20, $sku1, 2, ").let { offer2 = it.first; version2 = it.second }
        // users: a BRAND user of brand 1, one of brand 2, one with no brand scope; each with national scope (the brand cut is the thing under test)
        for (u in listOf("qaprbrand1", "qaprbrand2", "qaprbrandnone")) {
            h.execute(
                "INSERT INTO app.app_user (username, full_name, role, designation, employee_code, locale, home_zone_id, pilot, must_change_password, password_hash) " +
                    "SELECT '$u', 'QA BRAND', 'BRAND', 'QA', upper('$u'), 'en', home_zone_id, true, false, password_hash FROM app.app_user WHERE username = 'admin1001'",
            )
            h.execute("INSERT INTO app.user_scope (user_id, node_type, node_id, valid_from, reason) SELECT id, 'national', 0, DATE '2026-01-01', 'qa' FROM app.app_user WHERE username = '$u'")
        }
        // an ADMIN whose grants do not include `reports` (the module of /v1/dashboards/**), national scope otherwise like admin1001
        h.execute(
            "INSERT INTO app.app_user (username, full_name, role, designation, employee_code, locale, home_zone_id, pilot, must_change_password, password_hash) " +
                "SELECT 'qaprnoreports', 'QA ADMIN', 'ADMIN', 'QA', 'QAPRNOREPORTS', 'en', home_zone_id, true, false, password_hash FROM app.app_user WHERE username = 'admin1001'",
        )
        h.execute("INSERT INTO app.user_scope (user_id, node_type, node_id, valid_from, reason) SELECT id, 'national', 0, DATE '2026-01-01', 'qa' FROM app.app_user WHERE username = 'qaprnoreports'")
        h.execute("INSERT INTO app.user_module_grant (user_id, module, access) SELECT id, 'users', 'r' FROM app.app_user WHERE username = 'qaprnoreports'")
        for ((u, b) in listOf("qaprbrand1" to brand1, "qaprbrand2" to brand2)) {
            h.execute("INSERT INTO app.user_brand_scope (user_id, brand_id, granted_by) SELECT u.id, $b, a.id FROM app.app_user u, app.app_user a WHERE u.username = '$u' AND a.username = 'superadmin1001'")
        }
        val base = storeBaseMemo(h)
        val cols = h.createQuery("SELECT column_name FROM information_schema.columns WHERE table_schema = 'app' AND table_name = 'memo' AND column_name <> 'id' AND is_generated = 'NEVER' ORDER BY ordinal_position").mapTo(String::class.java).list()
        memos.forEachIndexed { i, m ->
            val repl = mapOf(
                "client_uuid" to "gen_random_uuid()", "family_uuid" to "gen_random_uuid()", "visit_client_uuid" to "gen_random_uuid()", "memo_no" to "'${m.no}'",
                "route_id" to "(SELECT id FROM app.route WHERE zone_id = (SELECT id FROM app.zone WHERE code = '${m.zone}') ORDER BY id LIMIT 1)", "device_id" to "NULL", "sig" to "NULL", "external_ref" to "NULL",
                "server_flags" to "'{${m.flags}}'::text[]", "received_at" to "TIMESTAMPTZ '${day}T05:00:00Z' + interval '1 minute' * $i",
                "status" to "'${if (m.status == "data_void") "active" else m.status}'",
                "voided_by_client_uuid" to if (m.status == "voided") "gen_random_uuid()" else "NULL",
                "superseded_by_client_uuid" to if (m.status == "superseded") "gen_random_uuid()" else "NULL",
                "voided_at" to if (m.status == "data_void") "TIMESTAMPTZ '${day}T06:00:00Z'" else "NULL",
            )
            h.execute("INSERT INTO app.memo (${cols.joinToString()}) SELECT ${cols.joinToString { repl[it] ?: it }} FROM app.memo WHERE memo_no = '$base'")
            m.rows.forEachIndexed { j, r ->
                val sku = if (r.sku == 1) sku1 else sku2; val (o, v) = if (r.offer == 1) offer1 to version1 else offer2 to version2
                h.execute(
                    "INSERT INTO app.memo_discount (client_uuid, family_uuid, business_date, user_id, captured_at, config_version, memo_client_uuid, kind, sku_id, qty_base, value_mtk, offer_id, offer_version_id, line_no) " +
                        "SELECT gen_random_uuid(), m.family_uuid, m.business_date, m.user_id, m.captured_at, m.config_version, m.client_uuid, '${r.kind}', $sku, ${r.qty}, ${r.value}, $o, $v, ${j + 1} FROM app.memo m WHERE m.memo_no = '${m.no}'",
                )
            }
        }
        // memo 801 is flagged promo_mismatch (a memo-level fact), 810 (voided) too: only the active one counts
        flagged.forEach { (no, f) -> h.execute("UPDATE app.memo SET server_flags = '{$f}'::text[] WHERE memo_no = '$no'") }
        Aggregator.refreshDimensions(h)
    }

    /** One priced sale of sr1001 on MIR-SR-D stored through the real ingest path (the harness stores no memo); its memo_no. */
    private fun storeBaseMemo(h: Handle): String {
        fun one(sql: String) = h.createQuery(sql).mapTo(Long::class.java).one()
        val route = one("SELECT id FROM app.route WHERE code = 'MIR-SR-D'")
        val outlet = one("SELECT min(id) FROM app.outlet WHERE route_id = $route AND status = 'active'")
        val sr = one("SELECT id FROM app.app_user WHERE username = 'sr1001'")
        val (sku, price, per) = h.createQuery(
            "SELECT s.id, p.amount_mtk, p.per_base_qty FROM app.sku s JOIN app.sku_price p ON p.sku_id = s.id AND p.price_type = 'outlet' " +
                "WHERE p.amount_mtk > 0 AND p.valid_from <= DATE '$day' AND (p.valid_to IS NULL OR p.valid_to > DATE '$day') ORDER BY s.id LIMIT 1",
        ).map { rs, _ -> Triple(rs.getLong(1), rs.getLong(2), rs.getLong(3)) }.one()
        val device = h.createQuery("SELECT id, device_uuid::text FROM app.device WHERE device_uuid = '${ApiWorld.SR_PHONE}'").map { rs, _ -> rs.getLong(1) to rs.getString(2) }.one()
        val gross = Money.lineGrossMtk(20, price, per)
        val memoNo = "sr1001-270103-101"
        val visit = UUID.randomUUID().toString(); val memo = UUID.randomUUID().toString()
        fun env(type: String, cu: String, rank: Int, payload: String) = Json.parseToJsonElement(
            """{"type":"$type","client_uuid":"$cu","family_uuid":"$visit","rank":$rank,"schema_version":1,"business_date":"$day","captured_at":"${day}T03:4$rank:00Z",
               "captured_elapsed_ms":18330000,"boot_count":1,"clock_offset_ms":0,"captured_offline":false,"route_id":$route,"bundle_version":"$day:1","bundle_stale":false,
               "config_version":1,"payload":$payload}""",
        ).jsonObject
        val fix = """{"purpose":"visit_open","fix_status":"ok","lat":23.80,"lng":90.36,"accuracy_m":12.0,"provider":"fused","is_mock":false,"reused":false,
            "device":{"device_owner":true,"dev_options_enabled":false,"adb_enabled":false,"auto_time_enabled":true,"mock_app_present":false}}"""
        val records = listOf(
            env("visit", visit, 0, """{"visit_kind":"sr_call","outlet_id":$outlet,"opened_at":"${day}T03:40:00Z","sequence_no":1,"planned":true,"fix":$fix,
                "geo":{"verdict":"in_range","distance_m":10.0,"radius_m_used":100,"max_accuracy_m_used":100,"location_basis":"master","action":"sale_allowed"}}"""),
            env("memo", memo, 1, """{"visit_client_uuid":"$visit","outlet_id":$outlet,"memo_no":"$memoNo","memo_kind":"sale","committed_at":"${day}T03:41:00Z",
                "price_list_date":"$day","price_type":"outlet","gross_mtk":$gross,"offer_discount_mtk":0,"drp_discount_mtk":0,"qc_deduction_mtk":0,"round_adj_mtk":0,
                "net_mtk":$gross,"paid_mtk":$gross,"due_mtk":0,"is_credit":false,"line_count":1,"discount_line_count":0,"qc_line_count":0,"offer_version_ids":[],
                "rounding_mode":"half_up_paisa"}"""),
            env("memo_line", UUID.randomUUID().toString(), 2, """{"memo_client_uuid":"$memo","line_no":1,"sku_id":$sku,"line_kind":"sale","qty_entered":20,
                "unit_entered":"stick","pack_factor":1,"qty_base":20,"price_type":"outlet","price_valid_from":"2026-01-01","base_price_mtk":$price,"price_per_qty":$per,"gross_mtk":$gross}"""),
        )
        val ingest = IngestService(world.fresh.db, DbServerConfig(world.fresh.db, RegistryDefaults(), world.clock), SqlReachResolver(world.fresh.db, GeoRepository(world.fresh.db, world.clock), world.clock), world.clock)
        val res = ingest.ingest(
            Uploader(sr, Role.SR, 1, device.first, device.second, null),
            SyncBatchRequest(
                batch_uuid = UUID.randomUUID().toString(), device_uuid = device.second, schema_version = 1, app_version = ApiWorld.APP_VERSION, trigger = "manual",
                sent_at_device = "${day}T04:00:00Z", pending_rows = 0, time_anchors = emptyList(), device_counts = emptyMap(), records = records,
            ),
        )
        check(res.acks.all { it.status == "accepted" }) { "base memo not stored: ${res.acks}" }
        return memoNo
    }

    private val tokens = java.util.concurrent.ConcurrentHashMap<String, String>()   // one login per user: a login per call would run into the login rate limit
    private suspend fun HttpClient.token(user: String): String = tokens[user] ?: (world.login(this, ApiWorld.Caller(user, "web", null)) ?: error("no token for $user")).also { tokens[user] = it }
    private suspend fun HttpClient.read(t: String, path: String, device: String? = null): HttpResponse = get("/v1$path") { bearerAuth(t); header("X-App-Version", ApiWorld.APP_VERSION); device?.let { header("X-Device-Id", it) } }
    private suspend fun HttpResponse.obj(): JsonObject = Json.parseToJsonElement(bodyAsText()).jsonObject
    private fun JsonObject.items() = getValue("items").jsonArray.map { it.jsonObject }
    private fun JsonObject.str(k: String) = getValue(k).jsonPrimitive.contentOrNull
    private fun id(sql: String): Long = world.fresh.db.jdbi.withHandle<Long, Exception> { h -> h.createQuery(sql).mapTo(Long::class.java).one() }

    private suspend fun HttpClient.report(user: String, query: String = ""): JsonObject {
        val r = read(token(user), "/dashboards/promotions?from=$day&to=$day$query")
        assertEquals(HttpStatusCode.OK, r.status, "$user: ${r.bodyAsText()}")
        return r.obj()
    }
    private fun JsonObject.fig(k: String) = getValue("figures").jsonObject.getValue(k).jsonPrimitive.content.toLong()
    private fun JsonObject.totalsOf(k: String) = getValue("totals").jsonObject.getValue(k).jsonPrimitive.content.toLong()
    private fun JsonObject.flag(k: String) = getValue("flag_counts").jsonObject.getValue(k).jsonPrimitive.content.toLong()

    @Test
    fun aNationalCallerSeesOnlyEffectiveRowsByOfferWithTotalsCountingAMemoOnce() = testApplication {
        application { aronApi(world.wiring) }
        val c = createClient {}
        val o = c.report("superadmin1001")
        // effective rows only: the voided, superseded and data-voided memos are out
        assertEquals(listOf(offer1, offer2), o.items().map { it["offer_id"]!!.jsonPrimitive.content.toLong() })
        val one = o.items()[0]; val two = o.items()[1]
        assertEquals("PR-PCT", one.str("offer_code")); assertEquals("Title PR-PCT", one.str("offer_title_en")); assertEquals("শিরোনাম PR-PCT", one.str("offer_title_bn"))
        assertEquals(15_300L, one.fig("discount_value_mtk")); assertEquals(4L, one.fig("memo_count")); assertEquals(5L, one.fig("applied_rows"))
        assertEquals(0L, one.fig("free_goods_qty_base"))
        assertEquals(1L, two.fig("memo_count")); assertEquals(1L, two.fig("applied_rows")); assertEquals(4L, two.fig("free_goods_qty_base")); assertEquals(500L, two.fig("free_goods_value_mtk")); assertEquals(0L, two.fig("discount_value_mtk"))
        // a memo with two offers counts in both offer rows, once in the totals
        assertEquals(4L, o.totalsOf("memo_count")); assertEquals(6L, o.totalsOf("applied_rows")); assertEquals(15_300L, o.totalsOf("discount_value_mtk"))
        assertEquals(4L, o.totalsOf("free_goods_qty_base").let { it }); assertEquals(500L, o.totalsOf("free_goods_value_mtk"))
        assertEquals(JsonNull, o["next_cursor"])
        // the other groupings add up to the same figures
        val byDay = c.report("superadmin1001", "&group_by=day").items()
        assertEquals(listOf(day), byDay.map { it.str("day") }); assertEquals(15_300L, byDay.single().fig("discount_value_mtk")); assertEquals(4L, byDay.single().fig("memo_count"))
        val byRoute = c.report("superadmin1001", "&group_by=route").items()
        assertEquals(15_300L, byRoute.sumOf { it.fig("discount_value_mtk") }); assertEquals(500L, byRoute.sumOf { it.fig("free_goods_value_mtk") }); assertEquals(6L, byRoute.sumOf { it.fig("applied_rows") })
        assertEquals(3, byRoute.size)
        // one offer only
        assertEquals(listOf(offer2), c.report("superadmin1001", "&offer_id=$offer2").items().map { it["offer_id"]!!.jsonPrimitive.content.toLong() })
    }

    /** Contract 1.44.0 (lane reports-master): the discount-type grouping and the category filter read the definition shared with the `promotion` report (PromotionSpecSql). */
    @Test
    fun theDiscountTypeGroupingAndTheCategoryFilterCountEveryRowOnceInOneCategory() = testApplication {
        application { aronApi(world.wiring) }
        val c = createClient {}
        val byType = c.report("superadmin1001", "&group_by=discount_type").items().associateBy { it.str("discount_type") }
        // offer 1 is a percent offer (cash), offer 2 gives free units of the same SKU (a gift): the totals split into exactly those two types
        assertEquals(setOf("Absolute Cash", "Gift"), byType.keys)
        assertEquals(15_300L, byType.getValue("Absolute Cash").fig("discount_value_mtk")); assertEquals(5L, byType.getValue("Absolute Cash").fig("applied_rows"))
        assertEquals(4L, byType.getValue("Gift").fig("free_goods_qty_base")); assertEquals(500L, byType.getValue("Gift").fig("free_goods_value_mtk")); assertEquals(1L, byType.getValue("Gift").fig("applied_rows"))
        // every row lies in exactly one category: the four category views add up to the unfiltered report, none is counted twice
        val all = c.report("superadmin1001")
        val parts = listOf("cigarette", "bidi", "lighter", "match").map { c.report("superadmin1001", "&category=$it") }
        assertEquals(all.totalsOf("applied_rows"), parts.sumOf { it.totalsOf("applied_rows") })
        assertEquals(all.totalsOf("discount_value_mtk"), parts.sumOf { it.totalsOf("discount_value_mtk") })
        assertEquals(all.totalsOf("free_goods_qty_base"), parts.sumOf { it.totalsOf("free_goods_qty_base") })
        assertEquals(HttpStatusCode.BadRequest, c.read(c.token("superadmin1001"), "/dashboards/promotions?from=$day&to=$day&category=cheese").status)
        // a brand user keeps the brand cut under the shared definition: another brand's 300 mtk row is not in any figure
        assertEquals(15_000L, c.report("qaprbrand1", "&group_by=discount_type").totalsOf("discount_value_mtk"))
    }

    @Test
    fun theFlagCountsCountEffectiveMemosInScopeAndRange() = testApplication {
        application { aronApi(world.wiring) }
        val c = createClient {}
        val n = c.report("superadmin1001")
        assertEquals(listOf(1L, 1L, 1L), listOf(n.flag("promo_mismatch"), n.flag("promo_not_applied"), n.flag("promo_incomplete")), "the voided memo with promo_mismatch is not counted")
        val tso = c.report("tso1001")
        assertEquals(listOf(1L, 1L, 0L), listOf(tso.flag("promo_mismatch"), tso.flag("promo_not_applied"), tso.flag("promo_incomplete")), "the promo_incomplete memo is in Z-SOU, outside the TSO's territory")
    }

    @Test
    fun aTsoSeesOnlyItsTerritoryAndADmoOnlyItsDivisionAndAnOutsideNodeIs403() = testApplication {
        application { aronApi(world.wiring) }
        val c = createClient {}
        val tso = c.report("tso1001"); val dmo = c.report("dmo1001")
        assertEquals(3_300L, tso.totalsOf("discount_value_mtk")); assertEquals(2L, tso.totalsOf("memo_count"))
        assertEquals(7_300L, dmo.totalsOf("discount_value_mtk")); assertEquals(3L, dmo.totalsOf("memo_count"))
        for ((user, q) in listOf("tso1001" to "level=territory&node_id=${id("SELECT id FROM app.territory WHERE code = 'T-DHK-S'")}", "dmo1001" to "level=division&node_id=${id("SELECT id FROM app.division WHERE code = 'D-XFM'")}")) {
            val r = c.read(c.token(user), "/dashboards/promotions?from=$day&to=$day&$q")
            assertEquals(HttpStatusCode.Forbidden, r.status, "$user $q")
            assertEquals("ERR_OUT_OF_SCOPE", r.obj().str("code"))
        }
        assertEquals(4_000L, c.report("dmo1001", "&level=territory&node_id=${id("SELECT id FROM app.territory WHERE code = 'T-DHK-S'")}").totalsOf("discount_value_mtk"))
    }

    @Test
    fun aBrandUserGetsNoFigureThatIncludesAnotherBrandsRowsAndNoFlagCounts() = testApplication {
        application { aronApi(world.wiring) }
        val c = createClient {}
        val b1 = c.report("qaprbrand1")
        assertEquals(15_000L, b1.totalsOf("discount_value_mtk"), "the 300 mtk row of the other brand is not in it, in the totals either")
        assertEquals(4L, b1.totalsOf("memo_count")); assertEquals(5L, b1.totalsOf("applied_rows")); assertEquals(500L, b1.totalsOf("free_goods_value_mtk"))
        assertEquals(15_000L, b1.items().first { it["offer_id"]!!.jsonPrimitive.content.toLong() == offer1 }.fig("discount_value_mtk"))
        assertEquals(JsonNull, b1["flag_counts"], "flags are memo-level: a BRAND user gets none")
        val b2 = c.report("qaprbrand2")
        assertEquals(300L, b2.totalsOf("discount_value_mtk")); assertEquals(1L, b2.totalsOf("memo_count")); assertEquals(0L, b2.totalsOf("free_goods_qty_base"))
        assertEquals(listOf(offer1), b2.items().map { it["offer_id"]!!.jsonPrimitive.content.toLong() })
        assertEquals(JsonNull, b2["flag_counts"])
        // no brand scope: refused or empty, never everything
        val r = c.read(c.token("qaprbrandnone"), "/dashboards/promotions?from=$day&to=$day")
        if (r.status == HttpStatusCode.OK) assertEquals(0L, r.obj().totalsOf("memo_count")) else assertEquals(HttpStatusCode.Forbidden, r.status)
    }

    @Test
    fun anAdminNeedsReportsAndTheRulesOfTheQuery() = testApplication {
        application { aronApi(world.wiring) }
        val c = createClient {}
        assertEquals(15_300L, c.report("admin1001").totalsOf("discount_value_mtk"), "an ADMIN with reports:r reads it")
        val t = c.token("superadmin1001")
        for (q in listOf("from=2026-10-02&to=2027-01-03", "from=$day&to=${ApiWorld.YESTERDAY}", "from=$day&to=$day&group_by=sku", "from=$day&to=$day&cursor=x", "from=$day&to=$day&limit=0", "from=$day&to=$day&offer_id=0")) {
            assertEquals(HttpStatusCode.BadRequest, c.read(t, "/dashboards/promotions?$q").status, q)
        }
        assertEquals(HttpStatusCode.OK, c.read(t, "/dashboards/promotions?from=2026-10-03&to=2027-01-03").status, "92 days is allowed")
        // paging by offer rows
        val first = c.report("superadmin1001", "&limit=1")
        assertEquals(1, first.items().size); val cur = first.str("next_cursor")
        val second = c.report("superadmin1001", "&limit=1&cursor=$cur")
        assertEquals(listOf(offer1, offer2), (first.items() + second.items()).map { it["offer_id"]!!.jsonPrimitive.content.toLong() })
        assertEquals(JsonNull, second["next_cursor"])
    }

    @Test
    fun theFlagCountsNarrowToTheMemosThatCarryTheChosenOffer() = testApplication {
        application { aronApi(world.wiring) }
        val c = createClient {}
        fun JsonObject.flags() = listOf(flag("promo_mismatch"), flag("promo_not_applied"), flag("promo_incomplete"))
        // memo 801 (promo_mismatch) carries offer 1 and offer 2 rows; the not-applied and incomplete memos carry no offer row at all
        assertEquals(listOf(1L, 1L, 1L), c.report("superadmin1001").flags(), "no offer: every effective flagged memo")
        assertEquals(listOf(1L, 0L, 0L), c.report("superadmin1001", "&offer_id=$offer1").flags())
        assertEquals(listOf(1L, 0L, 0L), c.report("superadmin1001", "&offer_id=$offer2").flags())
        assertEquals(listOf(0L, 0L, 0L), c.report("superadmin1001", "&offer_id=${offer2 + 1000}").flags(), "an offer no memo carries")
        // the narrowing keeps the caller's reach: the TSO's territory has memo 801 only
        assertEquals(listOf(1L, 0L, 0L), c.report("tso1001", "&offer_id=$offer1").flags())
        // the rows and totals were already narrowed by offer_id: unchanged
        assertEquals(listOf(offer2), c.report("superadmin1001", "&offer_id=$offer2").items().map { it["offer_id"]!!.jsonPrimitive.content.toLong() })
    }

    @Test
    fun anAdminWithoutTheReportsGrantSrAmoAndSupportAreRefused() = testApplication {
        application { aronApi(world.wiring) }
        val c = createClient {}
        val path = "/dashboards/promotions?from=$day&to=$day"
        val callers = listOf(
            Triple("ADMIN without reports", c.token("qaprnoreports"), null),
            Triple("SR", world.login(c, ApiWorld.Caller("sr1001", "app_sr", ApiWorld.SR_PHONE)) ?: error("no token for sr1001"), ApiWorld.SR_PHONE),
            Triple("AMO", world.login(c, ApiWorld.Caller("amo1001", "app_amo", ApiWorld.AMO_PHONE)) ?: error("no token for amo1001"), ApiWorld.AMO_PHONE),
            Triple("SUPPORT", c.token("support1001"), null),
        )
        for ((who, t, device) in callers) {
            val r = c.read(t, path, device)
            assertEquals(HttpStatusCode.Forbidden, r.status, "$who: ${r.bodyAsText()}")
            assertEquals("ERR_FORBIDDEN", r.obj().str("code"), who)
        }
        assertEquals(HttpStatusCode.Unauthorized, c.get("/v1$path") { header("X-App-Version", ApiWorld.APP_VERSION) }.status, "no token")
    }
}
