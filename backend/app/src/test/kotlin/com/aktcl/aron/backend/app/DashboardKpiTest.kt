package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.masterdata.GeoRepository
import com.aktcl.aron.backend.masterdata.SqlReachResolver
import com.aktcl.aron.backend.masterdata.SqlRoutePlanner
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AronPrincipal
import com.aktcl.aron.backend.platform.DbServerConfig
import com.aktcl.aron.backend.platform.FreshDb
import com.aktcl.aron.backend.platform.RegistryDefaults
import com.aktcl.aron.backend.sync.BundleService
import com.aktcl.aron.contract.Role
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.io.File
import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

import com.aktcl.aron.backend.analytics.DashboardKpiService
import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.Reach
import com.aktcl.aron.backend.platform.ReachNode
import com.aktcl.aron.contract.ProblemCode
import kotlin.test.assertFailsWith

/**
 * The KPI dashboard (lane portal-target-kpi, contract 1.29.0): the figures are the SR bundle's own brand-wise KPI summed over the routes of the caller's node,
 * so the portal and the phone agree. The fixture is SrKpiBundleTest's (owner's screenshot rows 119 and 146); here the dashboard of a route-keyed reach is compared
 * with the bundle's `kpi` of the same route, a BRAND user is cut to its own brands, and a node outside the reach is refused.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DashboardKpiTest {
    private lateinit var fresh: FreshDb
    private val clock = AronClock { Instant.parse("2027-01-03T02:00:00Z") }
    private val day = LocalDate.parse("2027-01-03")
    private var sr = 0L
    private var route = 0L
    private var other = 0L
    private val brands = ArrayList<Long>()

    private fun q(sql: String) = fresh.db.jdbi.withHandle<Long, Exception> { h -> h.createQuery(sql).mapTo(Long::class.java).one() }
    private fun x(sql: String) = fresh.db.jdbi.useHandle<Exception> { h -> h.execute(sql) }

    private fun kpi(): JsonObject {
        val config = DbServerConfig(fresh.db, RegistryDefaults(), clock)
        val geo = GeoRepository(fresh.db, clock)
        val service = BundleService(fresh.db, config, SqlRoutePlanner(fresh.db, geo, config), clock, reach = SqlReachResolver(fresh.db, geo, clock))
        val p = AronPrincipal(sr, "sr1001", Role.SR, 0, "api", null, null, "sr", emptyList(), false, emptyList(), "j", clock.now().plusSeconds(600))
        return assertNotNull(service.bundle(p, day, "1.0.0+1").full.routes.single { it.route_id == route }.kpi)
    }

    @BeforeAll
    fun setUp() {
        fresh = FreshDb.create()
        val seedDir = File(System.getProperty("aron.repoRoot"), "db/seed")
        fresh.dataSource.connection.use { c -> seedDir.listFiles { f -> f.name.matches(Regex("0\\d_.*\\.sql")) }!!.sortedBy { it.name }.forEach { f -> c.createStatement().use { it.execute(f.readText()) } } }
        sr = q("SELECT id FROM app.app_user WHERE username = 'sr1001'")
        val config = DbServerConfig(fresh.db, RegistryDefaults(), clock)
        val geo = GeoRepository(fresh.db, clock)
        route = BundleService(fresh.db, config, SqlRoutePlanner(fresh.db, geo, config), clock, reach = SqlReachResolver(fresh.db, geo, clock))
            .bundle(AronPrincipal(sr, "sr1001", Role.SR, 0, "api", null, null, "sr", emptyList(), false, emptyList(), "j", clock.now().plusSeconds(600)), day, "1.0.0+1").full.routes.first().route_id
        other = q("INSERT INTO app.route (code, name, display_label, zone_id, kind, visit_kind, visit_days_mask, sequence_no) SELECT 'T-OTHER', 'Other route', 'Daily', zone_id, 'sr', 'daily', 127, 99 FROM app.route WHERE id = $route RETURNING id")
        // three brands that own a cigarette SKU
        val rows = fresh.db.jdbi.withHandle<List<List<Long>>, Exception> { h ->
            h.createQuery("SELECT DISTINCT b.id, (SELECT min(s2.id) FROM app.sku s2 JOIN app.product_node v2 ON v2.id = s2.variant_id WHERE v2.parent_id = b.id AND s2.category_code = 'cigarette') FROM app.product_node b WHERE b.level = 'brand' AND EXISTS (SELECT 1 FROM app.sku s JOIN app.product_node v ON v.id = s.variant_id WHERE v.parent_id = b.id AND s.category_code = 'cigarette') ORDER BY 1 LIMIT 3")
                .map { rs, _ -> listOf(rs.getLong(1), rs.getLong(2)) }.list()
        }
        assertEquals(3, rows.size); rows.forEach { brands += it[0] }
        x("INSERT INTO app.route_target_batch (batch_uuid, content_sha256, row_count, committed_by) VALUES ('00000000-0000-4000-8000-00000000b002', decode(repeat('ab', 32), 'hex'), 4, $sr)")
        val b = "'00000000-0000-4000-8000-00000000b002'"
        x("INSERT INTO app.route_monthly_target (route_id, sku_id, month, qty_base, batch_uuid) VALUES ($route, ${rows[0][1]}, DATE '2027-01-01', 10800, $b), ($route, ${rows[1][1]}, DATE '2027-01-01', 16000, $b), ($other, ${rows[0][1]}, DATE '2027-01-01', 999, $b)")
        x("INSERT INTO app.route_brand_kpi_target (route_id, brand_id, month, memo_target, kpi_alloc_mtk, batch_uuid) VALUES ($route, ${rows[0][0]}, DATE '2027-01-01', 119, 2000000, $b), ($route, ${rows[1][0]}, DATE '2027-01-01', 146, 3000000, $b), ($other, ${rows[0][0]}, DATE '2027-01-01', 5, 0, $b)")
        x("INSERT INTO app.route_kpi_month (route_id, month, kpi_alloc_mtk, cpr_target_bp, cpr_alloc_mtk, batch_uuid) VALUES ($route, DATE '2027-01-01', 5700000, 5000, 600000, $b)")
        // Real accepted memos (D-TKPI-12): the phone's brand figures are read from app.memo / app.memo_line (the brand's cigarette SKU), grouped by the current tree.
        val o = q("SELECT id FROM app.outlet WHERE route_id = $route ORDER BY id LIMIT 1")
        val fx = SrMemoFixture({ x(it) }, sr)
        val at = "TIMESTAMPTZ '2027-01-03T01:00:00Z'"
        fx.bulk("a000", route, o, "2027-01-01", rows[0][1], 50, 2000, "TIMESTAMPTZ '2027-01-01T05:00:00Z'")
        fx.bulk("a100", route, o, "2027-01-02", rows[0][1], 40, 367, at)   // 2,367 and 90 memos
        fx.bulk("b000", route, o, "2027-01-02", rows[1][1], 68, 1981, "TIMESTAMPTZ '2027-01-02T05:00:00Z'")
        fx.bulk("c000", route, o, "2027-01-03", rows[0][1], 99, 9999)                      // the bundle date: out
        fx.bulk("d000", other, o, "2027-01-02", rows[0][1], 77, 7777)                      // another route: out
        fx.bulk("e000", route, o, "2026-12-31", rows[1][1], 55, 5555)                      // last month: out
        fx.bulk("f000", route, o, "2027-01-02", rows[2][1], 3, 40, "TIMESTAMPTZ '2027-01-02T06:00:00Z'")   // sells, no target: shown with null percentages
        // The dashboards read the route's place from dw.dim_geo, which the aggregator job refreshes (not a trigger): refresh it for the fixture routes.
        fresh.db.jdbi.useHandle<Exception> { h -> com.aktcl.aron.backend.analytics.Aggregator.refreshDimensions(h) }
        // The dashboard reads the achievement from the stored day totals, which the aggregator writes from the same memos: build every day a fixture memo has, the ones outside the window too.
        fresh.db.jdbi.useHandle<Exception> { h ->
            for ((r, d) in listOf(route to "2026-12-31", route to "2027-01-01", route to "2027-01-02", route to "2027-01-03", other to "2027-01-02"))
                com.aktcl.aron.backend.analytics.Aggregator.rebuildRouteDay(h, r, java.time.LocalDate.parse(d))
        }
    }

    @AfterAll fun tearDown() = fresh.close()

    private fun JsonObject.long(k: String) = this[k]!!.jsonPrimitive.content.toLong()
    private fun JsonObject.longOrNull(k: String) = this[k]!!.let { if (it is JsonNull) null else it.jsonPrimitive.content.toLong() }
    private val service get() = DashboardKpiService(fresh.db, clock)
    private fun zoneOfRoute() = q("SELECT zone_id FROM app.route WHERE id = $route")

    /** A route-keyed reach: the caller holds the route only (no zone), as a route-assignment-only user. */
    private fun routeReach() = Reach(sr, Role.TSO, day, false, emptySet(), setOf(route), false, listOf(ReachNode("route", route, "R", "Route")))
    private fun nationalReach() = Reach(sr, Role.NATIONAL, day, true, emptySet(), emptySet(), false, listOf(ReachNode("national", 0, null, null)))

    @Test
    fun theDashboardOfARouteEqualsTheBundleKpiOfThatRoute() {
        val phone = kpi()
        val web = service.kpi(routeReach(), null, false, "2027-01", null, null)
        assertEquals("2027-01-02", web["through_date"]!!.jsonPrimitive.content)
        for (k in listOf("volume", "memo")) {
            val a = phone[k]!!.jsonObject; val b = web[k]!!.jsonObject
            assertEquals(a.long("target"), b.long("target"), k); assertEquals(a.long("achieved"), b.long("achieved"), k); assertEquals(a.longOrNull("bp"), b.longOrNull("bp"), k)
        }
        assertEquals(phone.long("allocated_mtk"), web.long("allocated_mtk"))
        assertEquals(null, web.longOrNull("achieved_mtk")); assertEquals(null, web.longOrNull("achievement_bp"))
        val pb = phone["brands"]!!.jsonArray.map { it.jsonObject }.associateBy { it.long("brand_id") }
        val wb = web["brands"]!!.jsonArray.map { it.jsonObject }.associateBy { it.long("brand_id") }
        assertEquals(pb.keys, wb.keys)
        for ((id, p) in pb) for (m in listOf("volume_target", "volume_achieved", "memo_target", "memo_achieved", "kpi_alloc_mtk")) assertEquals(p.long(m), wb[id]!!.long(m), "brand $id $m")
        assertTrue(wb.values.all { it["name"]!!.jsonPrimitive.content.isNotBlank() })
    }

    @Test
    fun aBrandUserSeesOnlyOwnBrandsAndNoTotalWithoutABrandDimension() {
        val web = service.kpi(nationalReach(), listOf(brands[0]), true, "2027-01", null, null)
        val rows = web["brands"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf(brands[0]), rows.map { it.long("brand_id") })
        assertEquals(null, web.longOrNull("allocated_mtk"), "the month allocation has no brand dimension")
        assertEquals(JsonNull, web["volume"], "the cigarette volume total has no brand dimension")
        assertEquals(0, web["categories"]!!.jsonArray.size)
        assertEquals(rows.single().long("memo_target"), web["memo"]!!.jsonObject.long("target"))
        // a BRAND user with no brand scope reads nothing
        assertEquals(0, service.kpi(nationalReach(), emptyList(), true, "2027-01", null, null)["brands"]!!.jsonArray.size)
        assertEquals(0, service.kpi(nationalReach(), null, true, "2027-01", null, null)["brands"]!!.jsonArray.size)
    }

    @Test
    fun aNodeOutsideTheReachIsRefusedAndTheClientNeverSendsScope() {
        val none = Reach(sr, Role.TSO, day, false, emptySet(), emptySet(), false, emptyList())
        val e = assertFailsWith<ApiProblem> { service.kpi(none, null, false, "2027-01", "zone", zoneOfRoute()) }
        assertEquals(ProblemCode.ERR_OUT_OF_SCOPE, e.code)
        val nat = service.kpi(nationalReach(), null, false, "2027-01", "zone", zoneOfRoute())
        assertTrue(nat["routes"]!!.jsonPrimitive.content.toInt() >= 1)
        // a zone node lists its routes, each with the SR
        val kids = nat["children"]!!.jsonArray.map { it.jsonObject }
        assertTrue(kids.all { it["node"]!!.jsonObject["type"]!!.jsonPrimitive.content == "route" })
        assertTrue(kids.any { it["node"]!!.jsonObject.long("id") == route })
    }

    @Test
    fun theMonthIsValidatedAndAFutureMonthHasNoAchievement() {
        assertFailsWith<ApiProblem> { service.kpi(nationalReach(), null, false, "2027-13", null, null) }
        assertFailsWith<ApiProblem> { service.kpi(nationalReach(), null, false, null, null, null) }
        val future = service.kpi(nationalReach(), null, false, "2027-06", null, null)
        assertEquals(0, future["memo"]!!.jsonObject.long("achieved"))
    }

    @Test
    fun theNationalNodeListsWingsAndEachChildCarriesItsOwnTotals() {
        val web = service.kpi(nationalReach(), null, false, "2027-01", null, null)
        assertEquals("national", web["node"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        val kids = web["children"]!!.jsonArray.map { it.jsonObject }
        assertTrue(kids.isNotEmpty() && kids.all { it["node"]!!.jsonObject["type"]!!.jsonPrimitive.content == "wing" })
        assertEquals(web["memo"]!!.jsonObject.long("achieved"), kids.sumOf { it["memo"]!!.jsonObject.long("achieved") }, "the wings add up to the national total")
    }

    /** The routes are added up in small groups so the whole country never sits in memory at once: the size of the group must not change a figure. */
    @Test
    fun theAnswerIsTheSameHoweverManyRoutesAreAddedAtOnce() {
        assertTrue(q("SELECT count(*) FROM dw.dim_geo") > 2, "more routes than one group holds")
        for (brand in listOf(null, brands.take(2))) {
            val whole = DashboardKpiService(fresh.db, clock, routesAtOnce = 100_000).kpi(nationalReach(), brand, brand != null, "2027-01", null, null)
            assertTrue(whole["memo"]!!.jsonObject.long("achieved") > 0)
            for (n in listOf(1, 2, 400)) assertEquals(whole, DashboardKpiService(fresh.db, clock, routesAtOnce = n).kpi(nationalReach(), brand, brand != null, "2027-01", null, null), "$n routes at once")
        }
    }
}
