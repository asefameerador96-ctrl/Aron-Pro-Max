package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.analytics.Aggregator
import com.aktcl.aron.backend.analytics.KpiEngineService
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.TestMethodOrder
import java.io.File
import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The KPI engine end to end (lane portal-parity, D-KPI-ENGINE-01..08; docs/reports/15-ff-kpi.md) on one synthetic territory: SR "kpiena" holds two routes with targets and
 * calls, "kpienb" one route with neither, "kpienc" is disabled. May 2027 decides, June 2027 is calculated; "today" starts at Wednesday 16 June. Every expected figure is worked
 * by hand from the owner's rules, not read back from the code.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation::class)
class KpiEngineFlowTest {
    private lateinit var fresh: FreshDb
    private var now = Instant.parse("2027-06-16T02:00:00Z")
    private val clock = AronClock { now }
    private val engine get() = KpiEngineService(fresh.db, clock)
    private val service get() = KpiPayoutService(fresh.db, clock)
    private val june = LocalDate.parse("2027-06-01")
    private var admin = 0L
    private var srA = 0L
    private var srB = 0L
    private var srC = 0L
    private var territory = 0L
    private var zone = 0L
    private var otherZone = 0L

    private fun q(sql: String) = fresh.db.jdbi.withHandle<Long, Exception> { h -> h.createQuery(sql).mapTo(Long::class.java).one() }
    private fun x(sql: String) = fresh.db.jdbi.useHandle<Exception> { h -> h.execute(sql) }
    private fun rows(sql: String) = fresh.db.jdbi.withHandle<List<String>, Exception> { h -> h.createQuery(sql).mapTo(String::class.java).list() }
    private fun owner() = AronPrincipal(admin, "admin1001", Role.ADMIN, 0, "api", null, null, "web", emptyList(), false, emptyList(), "j", clock.now().plusSeconds(600), modules = mapOf("kpi" to "w"))
    private fun national() = Reach(admin, Role.NATIONAL, june, true, emptySet(), emptySet(), false, listOf(ReachNode("national", 0, null, null)))
    private fun zoneReach(z: Long) = Reach(admin, Role.TSO, june, false, setOf(z), emptySet(), false, listOf(ReachNode("zone", z, "Z", "Zone")))
    private fun JsonObject.text(k: String) = this[k]!!.jsonPrimitive.content

    /** The stored rows of the current June preparation without the instant of the calculation. */
    private fun stored(sr: Long) = rows(
        "SELECT concat_ws('|', x.component_key, x.reason, x.target, x.actual, x.projection_milli, x.raw_bp, x.printed_bp, x.amount_mtk, x.bonus_mtk, x.earned_mtk, x.status) " +
            "FROM app.kpi_sr_result x JOIN app.kpi_preparation p ON p.id = x.preparation_id WHERE p.month = DATE '2027-06-01' AND p.is_current AND x.user_id = $sr ORDER BY x.component_key",
    )

    /** Reason, target, actual, printed percentage (bp), amount, earned: the hand-worked sheet of SR A. 4 of 26 days are worked, so a projection is the actual x 6.5. */
    private val sheetA = mapOf(
        "sales_maxim" to "eligible|20000|3000|9750|1150000|1121250", // 19,500 of 20,000 = 97.50 %: 1,150 x 0.975
        "sales_avon" to "eligible|10000|1000|0|300000|0", // 6,500 = 65 %: below 89.5, printed 0
        "sales_aris" to "not_eligible|0|500|0|0|0", // 19,999 sold in May: one below the limit, its 300 goes to Marise
        "sales_marise" to "halved|1000|200|12000|550000|660000", // 500 halved plus 300; 1,300 of 1,000 is capped at 120 %
        "sales_supreme" to "eligible|0|100|0|150000|0", // no target pays nothing
        "sales_esse" to "not_eligible|0|0|0|0|0",
        "memo_maxim" to "eligible|100|15|9750|1100000|1072500", // 97.5 of 100 memos
        "memo_avon" to "eligible|100|13|8450|350000|0", // 84.50 % is shown as calculated and pays nothing below 90
        "memo_aris" to "eligible|0|0|0|350000|0",
        "memo_marise" to "leading|10|2|13000|600000|720000", // paid at 120 %, printed 130
        "memo_black_diamond" to "not_eligible|0|0|0|0|0",
        "bidi" to "eligible|1000|140|9100|300000|273000",
        "lighter" to "eligible|100|14|9100|150000|136500",
        "match" to "eligible|0|0|0|150000|0",
        "cpr" to "eligible|7333|7000|9546|600000|572750", // 66.66 % in May plus a tenth of itself; 70.00 now: the owner's example
    )

    private fun figures(sr: Long) = rows(
        "SELECT concat_ws('|', x.component_key, x.reason, x.target, x.actual, x.printed_bp, x.amount_mtk, x.earned_mtk) FROM app.kpi_sr_result x JOIN app.kpi_preparation p ON p.id = x.preparation_id " +
            "WHERE p.month = DATE '2027-06-01' AND p.is_current AND x.user_id = $sr",
    ).associate { it.substringBefore('|') to it.substringAfter('|') }

    @BeforeAll
    fun setUp() {
        fresh = FreshDb.create()
        val seedDir = File(System.getProperty("aron.repoRoot"), "db/seed")
        fresh.dataSource.connection.use { c -> seedDir.listFiles { f -> f.name.matches(Regex("0\\d_.*\\.sql")) }!!.sortedBy { it.name }.forEach { f -> c.createStatement().use { it.execute(f.readText()) } } }
        admin = q("SELECT id FROM app.app_user WHERE username = 'admin1001'")
        otherZone = q("SELECT id FROM app.zone WHERE code = 'Z-MIR'")
        territory = q("INSERT INTO app.territory (code, name, division_id) SELECT 'T-KEN', 'KPI engine territory', t.division_id FROM app.territory t JOIN app.zone z ON z.territory_id = t.id WHERE z.id = $otherZone RETURNING id")
        val house = q("INSERT INTO app.house (code, name, territory_id) VALUES ('H-KEN', 'KPI engine house', $territory) RETURNING id")
        zone = q("INSERT INTO app.zone (code, name, name_bn, territory_id, house_id, dep_name) VALUES ('Z-KEN', 'KPI engine zone', 'কেপিআই জোন', $territory, $house, 'KEN DEP') RETURNING id")
        fun route(code: String, seq: Int) =
            q("INSERT INTO app.route (code, name, display_label, zone_id, kind, visit_kind, visit_days_mask, sequence_no) VALUES ('$code', 'KPI engine route $code', 'Daily', $zone, 'sr', 'daily', 127, $seq) RETURNING id")
        fun sr(username: String, status: String) = q("INSERT INTO app.app_user (username, full_name, role, status) VALUES ('$username', 'Synthetic $username', 'SR', '$status') RETURNING id")
        val r1 = route("KEN-1", 911)
        val r2 = route("KEN-2", 912)
        val r3 = route("KEN-3", 913)
        val r4 = route("KEN-4", 914)
        // The worker copies the geography into dw.dim_geo; a report resolves a node of the reach there.
        fresh.db.jdbi.useHandle<Exception> { Aggregator.refreshDimensions(it) }
        srA = sr("kpiena", "active")
        srB = sr("kpienb", "active")
        srC = sr("kpienc", "disabled")
        for ((r, u) in listOf(r1 to srA, r2 to srA, r3 to srB, r4 to srC)) x("INSERT INTO app.route_assignment (route_id, user_id, kind, valid_from, reason) VALUES ($r, $u, 'primary', DATE '2027-01-02', 'kpi engine fixture')")

        fun brand(name: String) = q("SELECT id FROM app.product_node WHERE level = 'brand' AND name = '$name'")
        fun variant(name: String) = q("SELECT min(id) FROM app.product_node WHERE level = 'variant' AND parent_id = ${brand(name)}")
        fun sku(name: String) = q("SELECT min(s.id) FROM app.sku s JOIN app.product_node v ON v.id = s.variant_id WHERE v.parent_id = ${brand(name)} AND s.category_code = 'cigarette'")
        fun categorySku(c: String) = q("SELECT min(id) FROM app.sku WHERE category_code = '$c'")
        fun sold(day: String, r: Long, sku: Long, qty: Long) = x("INSERT INTO dw.agg_daily_route_sku (business_date, route_id, sku_id, sold_qty_base) VALUES (DATE '$day', $r, $sku, $qty)")
        fun day(day: String, r: Long, memos: Int, calls: Int, planned: Int) =
            x("INSERT INTO dw.agg_daily_route (business_date, route_id, zone_id, active_memo_count, successful_calls, target_outlets, visits) VALUES (DATE '$day', $r, $zone, $memos, $calls, $planned, $calls)")
        fun brandDay(day: String, r: Long, name: String, qty: Long, memos: Int) =
            x("INSERT INTO dw.agg_daily_route_brand (business_date, route_id, brand_id, sold_qty_base, memo_count) VALUES (DATE '$day', $r, ${brand(name)}, $qty, $memos)")

        // May 2027 decides. Marise leads Black Diamond and is below 500,000; ARIS is one below its limit; Avon is exactly at its limit; Supreme beats Sunmoon.
        for ((name, qty) in listOf("Maxim" to 1_000L, "Avon" to 30_000L, "ARIS" to 19_999L, "Marise" to 400_000L, "Black Diamond" to 300_000L, "Sunmoon" to 100L, "Supreme" to 200L)) sold("2027-05-10", r1, sku(name), qty)
        day("2027-05-10", r1, 1, 2_000, 3_000)
        day("2027-05-11", r2, 1, 1_333, 2_000)
        // June: sales on the 2nd, 3rd, 7th and 8th, and on Friday the 4th, which is no working day. Today, the 16th, is not counted.
        day("2027-06-02", r1, 5, 40, 50)
        day("2027-06-03", r2, 5, 30, 50)
        day("2027-06-04", r1, 1, 0, 0)
        day("2027-06-07", r3, 1, 0, 0)
        day("2027-06-08", r3, 1, 0, 0)
        day("2027-06-16", r1, 9, 50, 50)
        brandDay("2027-05-10", r1, "Maxim", 1_000, 90)
        brandDay("2027-06-02", r1, "Maxim", 2_000, 9)
        brandDay("2027-06-03", r2, "Maxim", 1_000, 6)
        brandDay("2027-06-16", r1, "Maxim", 90_000, 90)
        brandDay("2027-06-02", r1, "Avon", 1_000, 13)
        brandDay("2027-06-02", r1, "ARIS", 500, 0)
        brandDay("2027-06-03", r2, "Marise", 200, 2)
        brandDay("2027-06-02", r1, "Supreme", 100, 0)
        sold("2027-06-02", r1, categorySku("bidi"), 140)
        sold("2027-06-03", r2, categorySku("lighter"), 14)

        // The approved targets of June, as the Target Engine writes them.
        val b = "'00000000-0000-4000-8000-00000000c426'"
        x("INSERT INTO app.route_target_batch (batch_uuid, content_sha256, row_count, committed_by) VALUES ($b, decode(repeat('ce', 32), 'hex'), 1, $admin)")
        val sales = listOf(
            Triple(r1, sku("Maxim"), 12_000), Triple(r2, sku("Maxim"), 8_000), Triple(r1, sku("Avon"), 10_000), Triple(r1, sku("ARIS"), 5_000), Triple(r2, sku("Marise"), 1_000),
            Triple(r1, categorySku("bidi"), 1_000), Triple(r2, categorySku("lighter"), 100),
        )
        for ((r, s, n) in sales) x("INSERT INTO app.route_monthly_target (route_id, sku_id, month, qty_base, batch_uuid) VALUES ($r, $s, DATE '2027-06-01', $n, $b)")
        for ((r, v, n) in listOf(Triple(r1, variant("Maxim"), 60), Triple(r2, variant("Maxim"), 40), Triple(r1, variant("Avon"), 100), Triple(r1, variant("Marise"), 10))) {
            // The brand table alone, as the admin's KPI target upload leaves it (a territory target set writes its sum per brand there too).
            x("INSERT INTO app.route_brand_kpi_target (route_id, brand_id, month, memo_target, batch_uuid) SELECT $r, v.parent_id, DATE '2027-06-01', $n, $b FROM app.product_node v WHERE v.id = $v")
        }
        assertEquals("yes", rows("SELECT CASE WHEN app.seed_kpi_engine_plan(DATE '2027-06-01') THEN 'yes' ELSE 'no' END").single(), "the owner's sheet is written for the seeded brands")
    }

    @AfterAll
    fun tearDown() = fresh.close()

    @Test
    @Order(1)
    fun theDailyRunPreparesTheMonthAndMatchesTheHandWorkedSheet() {
        engine.daily()
        assertEquals(sheetA, figures(srA))
        // SR B has no call records in May, so no CPR line; the territory's decisions are its amounts, and without targets nothing is paid.
        val b = figures(srB)
        assertEquals(sheetA.keys - "cpr", b.keys)
        assertEquals("halved|0|0|0|550000|0", b["sales_marise"])
        assertTrue(figures(srC).isEmpty(), "a disabled SR is not in the KPI")
        assertEquals("2027-06-15|26|4", rows("SELECT concat_ws('|', through_date, days_total, days_elapsed) FROM app.kpi_calculation ORDER BY id DESC LIMIT 1").single())
        // The removed brands are kept as decisions and are no line of an SR.
        assertEquals(
            listOf("sales_black_diamond|300000|0", "sales_sunmoon|100|0"),
            rows("SELECT concat_ws('|', component_key, previous_sales, amount_mtk) FROM app.kpi_territory_decision WHERE territory_id = $territory AND reason = 'removed' ORDER BY component_key"),
        )
    }

    @Test
    @Order(2)
    fun aSecondRunStoresTheSameRowsAndANewPreparationKeepsTheEarlierOne() {
        val before = stored(srA) + stored(srB)
        engine.daily() // the day is done: nothing happens
        assertEquals(1L, q("SELECT count(*) FROM app.kpi_calculation"))
        now = now.plusSeconds(3_600)
        assertNotNull(engine.calculate(june, LocalDate.parse("2027-06-15")))
        assertEquals(before, stored(srA) + stored(srB))
        assertEquals(1L, q("SELECT count(*) FROM app.kpi_preparation WHERE month = DATE '2027-06-01'"))
        // "Run preparation again" from the admin page: asked for twice with one id, stored once, worked off by the worker.
        val body = Json.parseToJsonElement("""{"request_uuid":"6f1c2b0e-8d1a-4c5e-9f3a-2b7d4e6a8c26","reason":"A target of the month was corrected"}""").jsonObject
        assertEquals("waiting", service.requestRun(owner(), "2027-06", body, "req-1")["requests"]!!.jsonArray.single().jsonObject.text("outcome"))
        service.requestRun(owner(), "2027-06", body, "req-2")
        assertEquals(1, engine.runRequests())
        assertEquals(0, engine.runRequests())
        val runs = service.runs("2027-06")
        assertEquals("done", runs["requests"]!!.jsonArray.single().jsonObject.text("outcome"))
        assertEquals(listOf("2" to "true", "1" to "false"), runs["preparations"]!!.jsonArray.map { it.jsonObject.text("version") to it.jsonObject.text("current") })
        assertEquals(before, stored(srA) + stored(srB), "the same inputs give the same month")
        assertEquals(ProblemCode.ERR_VALIDATION, assertFailsWith<ApiProblem> { service.requestRun(owner(), "2027-07", body, null) }.code, "not before the month starts")
    }

    @Test
    @Order(3)
    fun theReportAndTheExplanationReadTheStoredRowsInsideTheReach() {
        val row = service.report(zoneReach(zone), Role.TSO, null, "2027-06", null, null)["rows"]!!.jsonArray.map { it.jsonObject }.single { it.text("username") == "kpiena" }
        val cells = row["components"]!!.jsonArray.map { it.jsonObject }.associateBy { it.text("key") }
        for ((key, line) in sheetA) {
            val v = line.split('|')
            assertEquals(listOf(v[1], v[2], v[3], v[5]), listOf("target", "actual", "printed_bp", "earned_mtk").map { cells.getValue(key).text(it) }, key)
        }
        assertTrue(service.report(zoneReach(otherZone), Role.TSO, null, "2027-06", null, null)["rows"]!!.jsonArray.none { it.jsonObject.text("username") == "kpiena" })
        val why = service.explain(zoneReach(zone), Role.TSO, "2027-06", srA)
        assertEquals("6666", why.text("previous_cpr_bp"))
        val lines = why["lines"]!!.jsonArray.map { it.jsonObject }.associateBy { it.text("key") }
        assertEquals(listOf("halved", "400000", "300000", "550000"), listOf("reason", "previous_sales", "bonus_mtk", "amount_mtk").map { lines.getValue("sales_marise").text(it) })
        assertEquals("removed", lines.getValue("sales_black_diamond").text("reason"))
        assertEquals("no_calls", service.explain(national(), Role.NATIONAL, "2027-06", srB)["lines"]!!.jsonArray.map { it.jsonObject }.single { it.text("key") == "cpr" }.text("reason"))
        assertEquals(ProblemCode.ERR_NOT_FOUND, assertFailsWith<ApiProblem> { service.explain(zoneReach(otherZone), Role.TSO, "2027-06", srA) }.code)
        assertEquals(ProblemCode.ERR_FORBIDDEN, assertFailsWith<ApiProblem> { service.explain(national(), Role.BRAND, "2027-06", srA) }.code)
    }

    @Test
    @Order(4)
    fun onTheFirstTheEndedMonthIsCountedToItsLastDayAndLockedAndTheNextIsPrepared() {
        now = Instant.parse("2027-07-01T02:00:00Z")
        // The daily totals of a route-day of the 30th still wait in the queue: June is counted so far but stays open, and July, which is decided by June, is not prepared (D-KPI-ENGINE-09).
        val waiting = q("SELECT min(route_id) FROM dw.agg_daily_route WHERE business_date = DATE '2027-06-16'")
        x("SELECT app.mark_dirty('route_day_agg', $waiting, DATE '2027-06-30', 'test')")
        engine.daily()
        assertEquals("0|0", rows("SELECT concat_ws('|', count(closed_at), count(*) FILTER (WHERE month = DATE '2027-07-01')) FROM app.kpi_preparation").single())
        assertEquals("93000", figures(srA).getValue("sales_maxim").split('|')[2], "the figures so far are shown while the month waits")
        x("DELETE FROM app.dirty_key WHERE subject_id = $waiting AND business_date = DATE '2027-06-30'")
        engine.daily()
        assertEquals("2027-06-30|5", rows("SELECT concat_ws('|', c.through_date, c.days_elapsed) FROM app.kpi_calculation c JOIN app.kpi_preparation p ON p.id = c.preparation_id WHERE p.month = DATE '2027-06-01' ORDER BY c.id DESC LIMIT 1").single())
        assertEquals("93000", figures(srA).getValue("sales_maxim").split('|')[2], "the 16th counts now")
        val closed = stored(srA)
        assertNull(engine.calculate(june, LocalDate.parse("2027-06-30")))
        assertEquals(KpiEngineService.Outcome.CLOSED, engine.prepare(june).outcome)
        assertFails { x("UPDATE app.kpi_sr_result SET earned_mtk = 0 WHERE month = DATE '2027-06-01'") }
        assertEquals(closed, stored(srA))
        // July runs on the June plan until a newer one is published.
        assertEquals("2027-06-01|1", rows("SELECT concat_ws('|', plan_month, version) FROM app.kpi_preparation WHERE month = DATE '2027-07-01' AND is_current").single())
    }

    @Test
    @Order(5)
    fun targetsThatArriveAfterTheFirstAreTakenByTheNextDailyRunAndAChangedTargetIsNot() {
        fun julyTarget() = rows("SELECT concat_ws('|', p.version, x.target) FROM app.kpi_sr_result x JOIN app.kpi_preparation p ON p.id = x.preparation_id WHERE p.month = DATE '2027-07-01' AND p.is_current AND x.user_id = $srA AND x.component_key = 'bidi'").single()
        assertEquals("1|0", julyTarget())
        x("INSERT INTO app.route_monthly_target (route_id, sku_id, month, qty_base, batch_uuid) SELECT route_id, sku_id, DATE '2027-07-01', qty_base, batch_uuid FROM app.route_monthly_target WHERE month = DATE '2027-06-01'")
        now = Instant.parse("2027-07-06T02:00:00Z")
        engine.daily()
        assertEquals("2|1000", julyTarget())
        x("UPDATE app.route_monthly_target SET qty_base = qty_base * 2, updated_at = now() WHERE month = DATE '2027-07-01'")
        now = Instant.parse("2027-07-07T02:00:00Z")
        engine.daily()
        assertEquals("2|1000", julyTarget(), "a changed target waits for the button")
    }

    @Test
    @Order(6)
    fun aMonthIsNotHeldOpenForEver() {
        val waiting = q("SELECT min(route_id) FROM dw.agg_daily_route WHERE business_date = DATE '2027-06-16'")
        x("SELECT app.mark_dirty('route_day_agg', $waiting, DATE '2027-07-31', 'test')")
        now = Instant.parse("2027-08-04T02:00:00Z")
        engine.daily()
        assertEquals(1L, q("SELECT count(*) FROM app.kpi_preparation WHERE month = DATE '2027-07-01' AND closed_at IS NOT NULL"))
        assertEquals(1L, q("SELECT count(*) FROM app.kpi_preparation WHERE month = DATE '2027-08-01'"))
    }
}
