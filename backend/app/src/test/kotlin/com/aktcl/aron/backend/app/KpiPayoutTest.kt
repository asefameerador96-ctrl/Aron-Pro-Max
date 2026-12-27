package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.analytics.KpiPayoutService
import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AronPrincipal
import com.aktcl.aron.backend.platform.FreshDb
import com.aktcl.aron.backend.platform.Reach
import com.aktcl.aron.backend.platform.ReachNode
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.util.zip.ZipFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The SR KPI payout (lane kpi-payout, contract 1.65.0; owner rulings 2026-12-04 sections 4 and 4a): the plan of a KPI month and the KPI Report
 * (`GET /dashboards/kpi-payout`, `GET /dashboards/kpi-payout/xlsx`) computed from it. The fixture is synthetic: SR "kpisrb" holds two routes in one
 * zone and carries the figures of the owner's sample row SR-B (30-day month, 15 elapsed days, 80 % threshold, 120 % cap), "kpisrc" holds a route in
 * another zone. The month is June 2027 and "today" is Wednesday 16 June, so yesterday, the 15th, is the last counted day.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class KpiPayoutTest {
    private lateinit var fresh: FreshDb
    private val clock = AronClock { Instant.parse("2027-06-16T02:00:00Z") }
    private val day = LocalDate.parse("2027-06-16")
    private var admin = 0L
    private var srB = 0L
    private var srC = 0L
    private var zoneA = 0L
    private var zoneB = 0L
    private val brands = ArrayList<Long>()

    private fun q(sql: String) = fresh.db.jdbi.withHandle<Long, Exception> { h -> h.createQuery(sql).mapTo(Long::class.java).one() }
    private fun x(sql: String) = fresh.db.jdbi.useHandle<Exception> { h -> h.execute(sql) }
    private val service get() = KpiPayoutService(fresh.db, clock)
    private fun owner() = AronPrincipal(admin, "admin1001", Role.ADMIN, 0, "api", null, null, "web", emptyList(), false, emptyList(), "j", clock.now().plusSeconds(600), modules = mapOf("kpi" to "w"))
    private fun national() = Reach(admin, Role.NATIONAL, day, true, emptySet(), emptySet(), false, listOf(ReachNode("national", 0, null, null)))
    private fun zoneReach(zone: Long) = Reach(admin, Role.TSO, day, false, setOf(zone), emptySet(), false, listOf(ReachNode("zone", zone, "Z", "Zone")))

    private fun JsonObject.long(k: String) = this[k]!!.jsonPrimitive.content.toLong()
    private fun JsonObject.text(k: String) = this[k]!!.jsonPrimitive.content
    private fun JsonObject.rowOf(username: String) = this["rows"]!!.jsonArray.map { it.jsonObject }.single { it.text("username") == username }
    private fun JsonObject.cell(key: String) = this["components"]!!.jsonArray.map { it.jsonObject }.single { it.text("key") == key }
    private fun code(block: () -> Unit): ProblemCode = assertFailsWith<ApiProblem> { block() }.code

    private fun component(key: String, section: String, measure: String, brand: Long?, category: String?, source: String, display: String, order: Int) =
        """{"key":"$key","section":"$section","label_en":"${key.replace('_', ' ')}","label_bn":null,"measure":"$measure","brand_id":${brand ?: "null"},"category_code":${category?.let { "\"$it\"" } ?: "null"},""" +
            """"target_source":"$source","threshold_bp":null,"cap_bp":null,"display":"$display","display_order":$order,"active":true}"""

    private fun amount(key: String, scope: String, id: Long, mtk: Long?, target: Long? = null) =
        """{"component_key":"$key","scope_type":"$scope","scope_id":$id,"amount_mtk":${mtk ?: "null"},"target_value":${target ?: "null"}}"""

    /** The plan of the fixture month: two sales brands, two memo brands, bidi with a typed target, and the CPR. */
    private fun planBody(status: String = "published", brandVisible: Boolean = false, threshold: Int = 8000, extraAmount: String? = null, components: String? = null): JsonObject {
        val cs = components ?: listOf(
            component("sales_a", "cig_sales", "sales_volume_brand", brands[0], null, "route_targets", "effective", 1),
            component("sales_c", "cig_sales", "sales_volume_brand", brands[2], null, "route_targets", "effective", 2),
            component("memo_a", "cig_memo", "memo_count_brand", brands[0], null, "route_kpi_upload", "raw", 1),
            component("memo_c", "cig_memo", "memo_count_brand", brands[2], null, "route_kpi_upload", "raw", 2),
            component("bidi", "blm", "sales_volume_category", null, "bidi", "plan_upload", "effective", 1),
            component("cpr", "cpr", "cpr", null, null, "route_kpi_upload", "raw", 1),
        ).joinToString(",")
        val amounts = listOfNotNull(
            amount("sales_a", "default", 0, 1_150_000), amount("sales_c", "default", 0, 500_000), amount("memo_a", "default", 0, 1_100_000), amount("memo_c", "default", 0, 600_000),
            amount("bidi", "default", 0, 300_000, 1_000), amount("cpr", "default", 0, 600_000),
            amount("memo_a", "zone", zoneB, 2_000_000), amount("sales_a", "zone", zoneB, 900_000), amount("sales_a", "sr", srC, 700_000), extraAmount,
        ).joinToString(",")
        return Json.parseToJsonElement(
            """{"name":"SR KPI June 2027","status":"$status","projection_basis":"calendar_days","include_today":false,"threshold_bp":$threshold,"cap_bp":12000,"brand_visible":$brandVisible,""" +
                """"change_reason":"the synthetic June plan of the payout test","components":[$cs],"amounts":[$amounts]}""",
        ).jsonObject
    }

    private fun version(month: String) = service.plan(month).long("version").toInt()

    @BeforeAll
    fun setUp() {
        fresh = FreshDb.create()
        val seedDir = File(System.getProperty("aron.repoRoot"), "db/seed")
        fresh.dataSource.connection.use { c -> seedDir.listFiles { f -> f.name.matches(Regex("0\\d_.*\\.sql")) }!!.sortedBy { it.name }.forEach { f -> c.createStatement().use { it.execute(f.readText()) } } }
        admin = q("SELECT id FROM app.app_user WHERE username = 'admin1001'")
        val rows = fresh.db.jdbi.withHandle<List<List<Long>>, Exception> { h ->
            h.createQuery("SELECT DISTINCT b.id, (SELECT min(s2.id) FROM app.sku s2 JOIN app.product_node v2 ON v2.id = s2.variant_id WHERE v2.parent_id = b.id AND s2.category_code = 'cigarette') FROM app.product_node b WHERE b.level = 'brand' AND EXISTS (SELECT 1 FROM app.sku s JOIN app.product_node v ON v.id = s.variant_id WHERE v.parent_id = b.id AND s.category_code = 'cigarette') ORDER BY 1 LIMIT 3")
                .map { rs, _ -> listOf(rs.getLong(1), rs.getLong(2)) }.list()
        }
        assertEquals(3, rows.size); rows.forEach { brands += it[0] }
        val bidiSku = q("SELECT min(id) FROM app.sku WHERE category_code = 'bidi'")
        zoneA = q("SELECT id FROM app.zone WHERE code = 'Z-MIR'")
        zoneB = q("INSERT INTO app.zone (code, name, name_bn, territory_id, house_id, dep_name) SELECT 'Z-KPI', 'KPI payout zone', 'কেপিআই জোন', territory_id, house_id, 'KPI DEP' FROM app.zone WHERE id = $zoneA RETURNING id")
        fun route(code: String, zone: Long, seq: Int) =
            q("INSERT INTO app.route (code, name, display_label, zone_id, kind, visit_kind, visit_days_mask, sequence_no) VALUES ('$code', 'KPI payout route $code', 'Daily', $zone, 'sr', 'daily', 127, $seq) RETURNING id")
        fun sr(username: String, name: String) = q("INSERT INTO app.app_user (username, full_name, role) VALUES ('$username', '$name', 'SR') RETURNING id")
        val b1 = route("KPI-B1", zoneA, 901); val b2 = route("KPI-B2", zoneA, 902); val c1 = route("KPI-C1", zoneB, 903)
        srB = sr("kpisrb", "Synthetic SR B"); srC = sr("kpisrc", "Synthetic SR C")
        x("INSERT INTO app.route_assignment (route_id, user_id, kind, valid_from, reason) VALUES ($b1, $srB, 'primary', DATE '2027-01-02', 'kpi payout fixture'), ($b2, $srB, 'primary', DATE '2027-01-02', 'kpi payout fixture'), ($c1, $srC, 'primary', DATE '2027-01-02', 'kpi payout fixture')")
        val b = "'00000000-0000-4000-8000-00000000c065'"
        val m = "DATE '2027-06-01'"
        x("INSERT INTO app.route_target_batch (batch_uuid, content_sha256, row_count, committed_by) VALUES ($b, decode(repeat('cd', 32), 'hex'), 4, $admin)")
        x("INSERT INTO app.route_monthly_target (route_id, sku_id, month, qty_base, batch_uuid) VALUES ($b1, ${rows[0][1]}, $m, 12000, $b), ($b2, ${rows[0][1]}, $m, 8000, $b), ($b1, ${rows[2][1]}, $m, 226530, $b), ($c1, ${rows[0][1]}, $m, 24000, $b)")
        x("INSERT INTO app.route_brand_kpi_target (route_id, brand_id, month, memo_target, kpi_alloc_mtk, batch_uuid) VALUES ($b1, ${brands[0]}, $m, 126, 0, $b), ($b2, ${brands[0]}, $m, 100, 0, $b), ($b1, ${brands[2]}, $m, 1312, 0, $b), ($c1, ${brands[0]}, $m, 492, 0, $b)")
        x("INSERT INTO app.route_kpi_month (route_id, month, kpi_alloc_mtk, cpr_target_bp, cpr_alloc_mtk, batch_uuid) VALUES ($b1, $m, 0, 9000, NULL, $b), ($c1, $m, 0, 9000, NULL, $b)")
        // The daily aggregates the report reads: the 2nd and the 14th count, today (the 16th) and last month do not.
        x(
            "INSERT INTO dw.agg_daily_route_brand (business_date, route_id, brand_id, memo_count, sold_qty_base) VALUES " +
                "(DATE '2027-06-02', $b1, ${brands[0]}, 100, 4000), (DATE '2027-06-14', $b2, ${brands[0]}, 52, 2680), (DATE '2027-06-14', $b1, ${brands[2]}, 644, 113670), " +
                "(DATE '2027-06-16', $b1, ${brands[0]}, 999, 99999), (DATE '2027-05-31', $b1, ${brands[0]}, 999, 99999), (DATE '2027-06-02', $c1, ${brands[0]}, 180, 5240)",
        )
        x("INSERT INTO dw.agg_daily_route_sku (business_date, route_id, sku_id, sold_qty_base) VALUES (DATE '2027-06-02', $b1, $bidiSku, 2000)")
        x("INSERT INTO dw.agg_daily_route (business_date, route_id, zone_id, successful_calls, target_outlets) VALUES (DATE '2027-06-02', $b1, $zoneA, 9231, 10000), (DATE '2027-06-02', $c1, $zoneB, 6951, 10000)")
        // An explicit node is resolved through dw.dim_geo, which the aggregator job refreshes: refresh it for the fixture routes.
        fresh.db.jdbi.useHandle<Exception> { h -> com.aktcl.aron.backend.analytics.Aggregator.refreshDimensions(h) }
        service.putPlan(owner(), "2027-06", 0, planBody(), "req-kpi-setup")
    }

    @AfterAll fun tearDown() = fresh.close()

    @Test
    fun theReportReproducesTheOwnersRuleFromThePublishedPlan() {
        val report = service.report(national(), Role.NATIONAL, null, "2027-06", null, null)
        assertEquals("2027-06-15", report.text("through_date")); assertEquals(30L, report.long("days_total")); assertEquals(15L, report.long("days_elapsed"))
        assertEquals("false", report.text("final")); assertEquals("KPI Report List(SR KPI June 2027).xlsx", report.text("file_name"))
        assertEquals(listOf("cig_sales", "cig_memo", "blm", "cpr"), report["sections"]!!.jsonArray.map { it.jsonObject.text("key") })
        val b = report.rowOf("kpisrb")
        assertEquals("Synthetic SR B", b.text("fullname"))
        // Sales of the first brand over both routes: 6,680 of 20,000 projects to 13,360 = 66.80 %, below the threshold: nothing, and the cell prints 0.
        b.cell("sales_a").let { c ->
            assertEquals(20_000L, c.long("target")); assertEquals(6_680L, c.long("actual")); assertEquals(13_360_000L, c.long("projection_milli"))
            assertEquals(6_680L, c.long("raw_bp")); assertEquals(0L, c.long("printed_bp")); assertEquals(0L, c.long("earned_mtk")); assertEquals("below_threshold", c.text("status"))
        }
        // 500 x 227,340 / 226,530 = 501.79 from the unrounded ratio.
        b.cell("sales_c").let { c -> assertEquals(227_340_000L, c.long("projection_milli")); assertEquals(10_036L, c.long("printed_bp")); assertEquals(501_790L, c.long("earned_mtk")) }
        // Memo: 152 of 226 projects to 134.51 %: capped at 120 % of 1,100; the memo section prints the real percentage.
        b.cell("memo_a").let { c -> assertEquals(226L, c.long("target")); assertEquals(152L, c.long("actual")); assertEquals(13_451L, c.long("printed_bp")); assertEquals(1_320_000L, c.long("earned_mtk")); assertEquals("capped", c.text("status")) }
        b.cell("memo_c").let { c -> assertEquals(9_817L, c.long("printed_bp")); assertEquals(589_020L, c.long("earned_mtk")) }
        // Bidi: the target typed in the plan (1,000), 2,000 sold projects to 400 %: 360 of 300, and the BLM section prints the cap.
        b.cell("bidi").let { c -> assertEquals(1_000L, c.long("target")); assertEquals(40_000L, c.long("raw_bp")); assertEquals(12_000L, c.long("printed_bp")); assertEquals(360_000L, c.long("earned_mtk")) }
        // CPR is a rate and is not projected: 92.31 % against 90 % pays 615.40.
        b.cell("cpr").let { c -> assertEquals(9_000L, c.long("target")); assertEquals(9_231L, c.long("actual")); assertEquals(JsonNull, c["projection_milli"]); assertEquals(10_257L, c.long("printed_bp")); assertEquals(615_400L, c.long("earned_mtk")) }
        assertEquals(4_250_000L, b.long("total_amount_mtk")); assertEquals(3_386_210L, b.long("total_earned_mtk"))
        // A draft or missing month has no report.
        assertEquals(ProblemCode.ERR_NOT_FOUND, code { service.report(national(), Role.NATIONAL, null, "2027-09", null, null) })
        assertEquals(ProblemCode.ERR_VALIDATION, code { service.report(national(), Role.NATIONAL, null, "June", null, null) })
    }

    /** `GET /dashboards/kpi-payout` and `GET /dashboards/kpi-payout/xlsx`: an SR is listed under its zone; a caller reads only the zones of its reach. */
    @Test
    fun aNodeOutsideTheReachIsRefusedAndAmountsResolveBySpecificity() {
        val c = service.report(national(), Role.NATIONAL, null, "2027-06", null, null).rowOf("kpisrc")
        assertEquals(700_000L, c.cell("sales_a").long("amount_mtk"), "the SR row beats the zone row")
        assertEquals(2_000_000L, c.cell("memo_a").long("amount_mtk"), "the zone row beats the default")
        assertEquals(600_000L, c.cell("cpr").long("amount_mtk"), "the default")
        assertEquals(7_317L, c.cell("memo_a").long("printed_bp")); assertEquals(0L, c.cell("memo_a").long("earned_mtk"))
        // A caller whose reach is zone A sees SR B and not SR C, in the JSON and in the workbook; zone B as an explicit node is refused.
        val own = service.report(zoneReach(zoneA), Role.TSO, null, "2027-06", null, null)
        val names = own["rows"]!!.jsonArray.map { it.jsonObject.text("username") }
        assertTrue("kpisrb" in names); assertFalse("kpisrc" in names)
        assertFalse("kpisrc" in unzip(service.workbook(zoneReach(zoneA), Role.TSO, null, "2027-06", null, null).second))
        assertEquals(ProblemCode.ERR_OUT_OF_SCOPE, code { service.report(zoneReach(zoneA), Role.TSO, null, "2027-06", "zone", zoneB) })
        assertEquals(ProblemCode.ERR_OUT_OF_SCOPE, code { service.workbook(zoneReach(zoneA), Role.TSO, null, "2027-06", "zone", zoneB) })
        assertTrue("kpisrc" in service.report(national(), Role.NATIONAL, null, "2027-06", "zone", zoneB)["rows"]!!.jsonArray.map { it.jsonObject.text("username") })
        // The multi-select of the page: the union of the nodes, and one node outside the reach refuses the whole read.
        val both = service.report(national(), Role.NATIONAL, null, "2027-06", "zone", null, nodeIds = listOf(zoneA, zoneB))["row_count"]
        assertEquals(service.report(national(), Role.NATIONAL, null, "2027-06", "zone", zoneA)["row_count"]!!.jsonPrimitive.int + service.report(national(), Role.NATIONAL, null, "2027-06", "zone", zoneB)["row_count"]!!.jsonPrimitive.int, both!!.jsonPrimitive.int)
        assertEquals(ProblemCode.ERR_OUT_OF_SCOPE, code { service.report(zoneReach(zoneA), Role.TSO, null, "2027-06", "zone", null, nodeIds = listOf(zoneA, zoneB)) })
    }

    @Test
    fun aBrandUserIsRefusedUnlessThePlanOpensItAndThenSeesOnlyItsOwnBrands() {
        assertEquals(ProblemCode.ERR_FORBIDDEN, code { service.report(national(), Role.BRAND, listOf(brands[0]), "2027-06", null, null) })
        assertEquals(ProblemCode.ERR_FORBIDDEN, code { service.workbook(national(), Role.BRAND, listOf(brands[0]), "2027-06", null, null) })
        assertEquals(0, service.months(Role.BRAND)["items"]!!.jsonArray.size)
        assertEquals(listOf("2027-06"), service.months(Role.NATIONAL)["items"]!!.jsonArray.map { it.jsonObject.text("month") })
        service.putPlan(owner(), "2027-06", version("2027-06"), planBody(brandVisible = true), "req-kpi-open")
        try {
            val report = service.report(national(), Role.BRAND, listOf(brands[0]), "2027-06", null, null)
            assertEquals(listOf("cig_sales", "cig_memo"), report["sections"]!!.jsonArray.map { it.jsonObject.text("key") })
            val b = report.rowOf("kpisrb")
            assertEquals(listOf("sales_a", "memo_a"), b["components"]!!.jsonArray.map { it.jsonObject.text("key") })
            assertEquals(2_250_000L, b.long("total_amount_mtk")); assertEquals(1_320_000L, b.long("total_earned_mtk"))
            assertEquals(1, service.months(Role.BRAND)["items"]!!.jsonArray.size)
            // A BRAND user with no brand sees no component at all.
            assertEquals(0, service.report(national(), Role.BRAND, emptyList(), "2027-06", null, null)["sections"]!!.jsonArray.size)
        } finally {
            service.putPlan(owner(), "2027-06", version("2027-06"), planBody(), "req-kpi-close")
        }
    }

    @Test
    fun thePlanIsValidatedVersionedAndAudited() {
        val v = version("2027-06")
        assertEquals(ProblemCode.ERR_PRECONDITION_FAILED, code { service.putPlan(owner(), "2027-06", v + 7, planBody(), "r") })
        assertEquals(ProblemCode.ERR_PRECONDITION_FAILED, code { service.putPlan(owner(), "2027-08", 3, planBody(status = "draft"), "r") })
        assertEquals(ProblemCode.ERR_VALIDATION, code { service.putPlan(owner(), "2027-06", v, planBody(threshold = 13_000), "r") }, "threshold above the cap")
        assertEquals(ProblemCode.ERR_VALIDATION, code { service.putPlan(owner(), "2027-06", v, planBody(extraAmount = amount("cpr", "wing", 1, 1_005)), "r") }, "more than two decimals of a taka")
        assertEquals(ProblemCode.ERR_VALIDATION, code { service.putPlan(owner(), "2027-06", v, planBody(extraAmount = amount("cpr", "sr", admin, 10_000)), "r") }, "an amount row for a user that is not an SR")
        assertEquals(ProblemCode.ERR_VALIDATION, code { service.putPlan(owner(), "2027-06", v, planBody(extraAmount = amount("nothing", "default", 0, 10_000)), "r") }, "an amount for no component")
        val wrongSection = component("x", "cig_memo", "sales_volume_brand", brands[0], null, "route_targets", "raw", 1)
        assertEquals(ProblemCode.ERR_VALIDATION, code { service.putPlan(owner(), "2027-06", v, planBody(components = wrongSection, extraAmount = null).let { JsonObject(it + ("amounts" to Json.parseToJsonElement("[]"))) }, "r") })
        val noBrand = component("sales_x", "cig_sales", "sales_volume_brand", 987_654_321L, null, "route_targets", "effective", 1)
        assertEquals(ProblemCode.ERR_VALIDATION, code { service.putPlan(owner(), "2027-06", v, JsonObject(planBody(components = noBrand) + ("amounts" to Json.parseToJsonElement("[]"))), "r") })
        assertEquals(v, version("2027-06"), "a refused write changes nothing")
        // A draft month: stored, listed, not reported; the next write needs the new version.
        val draft = service.putPlan(owner(), "2027-08", 0, planBody(status = "draft"), "req-kpi-draft")
        assertEquals(1L, draft.long("version")); assertEquals("draft", draft.text("status")); assertEquals(6, draft["components"]!!.jsonArray.size); assertEquals(9, draft["amounts"]!!.jsonArray.size)
        assertEquals(ProblemCode.ERR_NOT_FOUND, code { service.report(national(), Role.NATIONAL, null, "2027-08", null, null) })
        assertEquals(2L, service.putPlan(owner(), "2027-08", 1, planBody(status = "draft", threshold = 7_500), "req-kpi-draft-2").long("version"))
        val listed = service.plans()["items"]!!.jsonArray.map { it.jsonObject }.single { it.text("month") == "2027-08" }
        assertEquals(7_500L, listed.long("threshold_bp")); assertEquals(4_250_000L, listed.long("default_total_mtk")); assertEquals(6L, listed.long("components"))
        assertEquals(ProblemCode.ERR_NOT_FOUND, code { service.plan("2031-01") })
        assertEquals(2L, q("SELECT count(*) FROM app.audit_log WHERE entity = 'kpi_plan' AND entity_id = '2027-08'"))
    }

    @Test
    fun aMonthIsCopiedWithAMultiplierAndOnceTheMonthIsOverTheProjectionIsTheActual() {
        // The owner doubled the SR total from one month to the next: the copy doubles every amount and keeps the rule, the components and the typed targets.
        val copyBody = Json.parseToJsonElement("""{"from_month":"2027-06","multiplier_bp":20000,"change_reason":"the amounts are doubled from this month"}""").jsonObject
        val copy = service.copyPlan(owner(), "2027-07", copyBody, "req-kpi-copy")
        assertEquals("draft", copy.text("status")); assertEquals("2027-06", copy.text("copied_from")); assertEquals(20_000L, copy.long("multiplier_bp")); assertEquals("SR KPI July 2027", copy.text("name"))
        val amounts = copy["amounts"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2_300_000L, amounts.single { it.text("component_key") == "sales_a" && it.text("scope_type") == "default" }.long("amount_mtk"))
        assertEquals(1_400_000L, amounts.single { it.text("component_key") == "sales_a" && it.text("scope_type") == "sr" }.long("amount_mtk"))
        amounts.single { it.text("component_key") == "bidi" }.let { assertEquals(600_000L, it.long("amount_mtk")); assertEquals(1_000L, it.long("target_value")) }
        assertEquals(8_500_000L, service.plans()["items"]!!.jsonArray.map { it.jsonObject }.single { it.text("month") == "2027-07" }.long("default_total_mtk"))
        assertEquals(ProblemCode.ERR_CONFLICT, code { service.copyPlan(owner(), "2027-07", copyBody, "r") })
        assertEquals(ProblemCode.ERR_NOT_FOUND, code { service.copyPlan(owner(), "2027-10", JsonObject(copyBody + ("from_month" to Json.parseToJsonElement("\"2027-09\""))), "r") })
        assertEquals(ProblemCode.ERR_VALIDATION, code { service.copyPlan(owner(), "2027-10", JsonObject(copyBody + ("multiplier_bp" to Json.parseToJsonElement("0"))), "r") })
        // Monday 5 July: June is over, every day counts, so Monthly_Projection is the actual and the figure is the month's payout.
        val later = KpiPayoutService(fresh.db, AronClock { Instant.parse("2027-07-05T02:00:00Z") })
        val june = later.report(national(), Role.NATIONAL, null, "2027-06", null, null)
        assertEquals("true", june.text("final")); assertEquals(30L, june.long("days_elapsed")); assertEquals("2027-06-30", june.text("through_date"))
        june.rowOf("kpisrb").cell("sales_c").let { c -> assertEquals(113_670L, c.long("actual")); assertEquals(113_670_000L, c.long("projection_milli")); assertEquals(5_018L, c.long("raw_bp")); assertEquals(0L, c.long("earned_mtk")) }
        assertEquals(106_679L, june.rowOf("kpisrb").cell("sales_a").long("actual"), "the 16th is inside the month once it is over; May is not")
    }

    /** Every entry of the workbook as text. Read through the central directory: the writer streams, so its local headers carry no sizes. */
    private fun unzip(bytes: ByteArray): String {
        val file = File.createTempFile("kpi-report", ".xlsx")
        try {
            file.writeBytes(bytes)
            val out = StringBuilder()
            ZipFile(file).use { zip ->
                for (e in zip.entries()) out.append(" [").append(e.name).append("] ").append(zip.getInputStream(e).use { it.readBytes().decodeToString() })
            }
            return out.toString()
        } finally {
            file.delete()
        }
    }

    @Test
    fun theWorkbookHasTheLayoutOfTheCurrentPortal() {
        val (name, bytes) = service.workbook(national(), Role.NATIONAL, null, "2027-06", null, null)
        assertEquals("KPI Report List(SR KPI June 2027).xlsx", name)
        val xml = unzip(bytes)
        assertTrue("name=\"KPI Report\"" in xml, "the sheet name")
        for (text in listOf(
            "KPI Report", "Wing", "Division", "Territory_Code", "Territory", "Zone_Code", "Zone", "Username", "Fullname", "Cigarette Sales", "Cigarette Memo", "BLM", "CPR",
            "Target", "Sales", "Memo", "Monthly_Projection", "Achievement", "Kpi_Amount", "Earned_Kpi", "Total", "Total KPI Amount", "Total Earned KPI", "sales a", "memo c", "kpisrb", "Synthetic SR C",
        )) assertTrue(">$text<" in xml, "the text cell $text")
        // B2:I3 the title; row 4 the sections; row 5 the brands and the section totals; the CPR over rows 4 and 5; the two grand totals over rows 4 to 6.
        for (merge in listOf("B2:I3", "J4:W4", "J5:O5", "P5:U5", "V5:W5", "X4:AK4", "X5:AC5", "AD5:AI5", "AJ5:AK5", "AL4:AS4", "AL5:AQ5", "AR5:AS5", "AT4:AW5", "AX4:AX6", "AY4:AY6"))
            assertTrue("ref=\"$merge\"" in xml, "the merged range $merge")
        // The totals are formulas over the row's own cells, the first data row is row 7.
        for (formula in listOf("SUM(N7,T7)", "SUM(O7,U7)", "SUM(AB7,AH7)", "SUM(AC7,AI7)", "SUM(AP7)", "SUM(AQ7)", "SUM(N7,T7,AB7,AH7,AP7,AV7)", "SUM(O7,U7,AC7,AI7,AQ7,AW7)"))
            assertTrue(">$formula<" in xml, "the formula $formula")
        // SR B's cells: the projection, the capped memo payout, the CPR target (90 %), its achievement and its payout, as exact decimals.
        for (value in listOf("227340", "501.79", "1320", "589.02", "615.4", "90", "102.57"))
            assertTrue(Regex(">${Regex.escape(value)}(?:[.]0+)?0*<").containsMatchIn(xml), "the number $value")
        assertTrue("#,##0.000" in xml, "the number format")
    }
}
