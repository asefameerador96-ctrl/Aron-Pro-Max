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
import org.junit.jupiter.api.AfterEach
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
 * The KPI registry (lane kpi-registry, D-OWNER-CONFIG-PORTALS-01, contract 1.54.0): the before and after proof. The fixture is DashboardKpiTest's (owner's screenshot
 * rows 119 and 146); each test writes the next version of a registry key and asserts the exact figure deltas on the SR bundle and on the dashboard (`defs` included):
 * brand filters on the brand rows, the memo total and the volume total, a retired KPI, a role list and the effective month. That the seeded registry changes nothing
 * is proven by the untouched SrKpi*, DashboardKpi and bundle suites, which pass with the seed.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SrKpiRegistryEffectTest {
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
        // Real accepted memos (D-TKPI-12): the brand figures are read from app.memo / app.memo_line (the brand's cigarette SKU), grouped by the current tree.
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
    }

    @AfterAll fun tearDown() = fresh.close()

    private fun JsonObject.long(k: String) = this[k]!!.jsonPrimitive.content.toLong()
    private fun JsonObject.longOrNull(k: String) = this[k]!!.let { if (it is JsonNull) null else it.jsonPrimitive.content.toLong() }
    private val service get() = DashboardKpiService(fresh.db, clock)
    private fun zoneOfRoute() = q("SELECT zone_id FROM app.route WHERE id = $route")

    /** A route-keyed reach: the caller holds the route only (no zone), as a route-assignment-only user. */
    private fun routeReach() = Reach(sr, Role.TSO, day, false, emptySet(), setOf(route), false, listOf(ReachNode("route", route, "R", "Route")))
    private fun nationalReach() = Reach(sr, Role.NATIONAL, day, true, emptySet(), emptySet(), false, listOf(ReachNode("national", 0, null, null)))

    /** Writes the next version of a registry key, effective from [eff] (the first of a month); null keeps the latest value of the member. */
    private fun change(key: String, eff: String = "2027-01-01", active: Boolean? = null, roles: List<String>? = null, filters: String? = null) {
        val rolesSql = roles?.joinToString(",", "ARRAY[", "]::text[]") { "'$it'" } ?: "v.roles"
        x(
            """
            INSERT INTO app.kpi_def_version (kpi_def_id, version, effective_from, label_en, label_bn, measure_code, unit, filters, period, roles, display_order, active, change_reason, request_uuid, content_sha256)
            SELECT d.id, v.version + 1, DATE '$eff', v.label_en, v.label_bn, v.measure_code, v.unit, ${filters?.let { "'$it'::jsonb" } ?: "v.filters"}, 'month', $rolesSql, v.display_order,
                   ${active ?: "v.active"}, 'test change for the before and after proof', gen_random_uuid(), decode(repeat('ab', 32), 'hex')
              FROM app.kpi_def d JOIN app.kpi_def_version v ON v.kpi_def_id = d.id AND v.version = (SELECT max(version) FROM app.kpi_def_version WHERE kpi_def_id = d.id)
             WHERE d.def_key = '$key'
            """.trimIndent(),
        )
    }

    @AfterEach fun resetRegistry() = x("DELETE FROM app.kpi_def_version WHERE version > 1")

    private fun web(audience: Role = Role.NATIONAL) = service.kpi(routeReach(), null, false, "2027-01", null, null, audience)
    private fun brandIds(k: JsonObject) = k["brands"]!!.jsonArray.map { it.jsonObject.long("brand_id") }
    private fun defKeys(k: JsonObject) = k["defs"]!!.jsonArray.map { it.jsonObject["key"]!!.jsonPrimitive.content }

    @Test
    fun theSeededRegistryGivesTheScreenshotFiguresAndTheDashboardListsTheEightDefinitions() {
        val k = kpi()
        assertEquals(26800, k["volume"]!!.jsonObject.long("target")); assertEquals(4388, k["volume"]!!.jsonObject.long("achieved"))
        assertEquals(265, k["memo"]!!.jsonObject.long("target")); assertEquals(161, k["memo"]!!.jsonObject.long("achieved"))
        assertEquals(3, k["brands"]!!.jsonArray.size); assertEquals(5700000, k.long("allocated_mtk")); assertEquals(5000, k["cpr"]!!.jsonObject.long("target_bp"))
        assertEquals(listOf("blm_bidi", "blm_lighter", "blm_match", "brand_rows", "cpr", "memo_total", "month_allocation", "volume_total").sorted(), defKeys(web()).sorted())
    }

    @Test
    fun aBrandFilterOnTheBrandRowsCutsTheListNotTheTotals() {
        change("brand_rows", filters = """{"brand_ids":[${brands[0]}]}""")
        val k = kpi()
        assertEquals(listOf(brands[0]), brandIds(k))
        assertEquals(26800, k["volume"]!!.jsonObject.long("target")); assertEquals(161, k["memo"]!!.jsonObject.long("achieved"))
        assertEquals(listOf(brands[0]), brandIds(web()))
    }

    @Test
    fun aBrandFilterOnTheMemoTotalChangesOnlyTheMemoTotal() {
        change("memo_total", filters = """{"brand_ids":[${brands[0]}]}""")
        val k = kpi()
        assertEquals(119, k["memo"]!!.jsonObject.long("target")); assertEquals(90, k["memo"]!!.jsonObject.long("achieved")); assertEquals(7563, k["memo"]!!.jsonObject.long("bp"))
        assertEquals(26800, k["volume"]!!.jsonObject.long("target")); assertEquals(4388, k["volume"]!!.jsonObject.long("achieved")); assertEquals(3, k["brands"]!!.jsonArray.size)
        val w = web()["memo"]!!.jsonObject
        assertEquals(119, w.long("target")); assertEquals(90, w.long("achieved"))
    }

    @Test
    fun aBrandFilterOnTheVolumeTotalCutsTheVolumeTotal() {
        change("volume_total", filters = """{"brand_ids":[${brands[1]}],"category_codes":["cigarette"]}""")
        val v = kpi()["volume"]!!.jsonObject
        assertEquals(16000, v.long("target")); assertEquals(1981, v.long("achieved"))
    }

    @Test
    fun retiringTheVolumeTotalRemovesItFromThePhoneAndTheDashboardAndFromTheDefsList() {
        change("volume_total", active = false)
        val k = kpi()
        assertEquals(0, k["volume"]!!.jsonObject.long("target")); assertEquals(0, k["volume"]!!.jsonObject.long("achieved")); assertEquals(null, k["volume"]!!.jsonObject.longOrNull("bp"))
        assertEquals(265, k["memo"]!!.jsonObject.long("target"))
        val w = web()
        assertTrue(w["volume"] is JsonNull)
        assertTrue("volume_total" !in defKeys(w))
    }

    @Test
    fun aRoleListHidesAKpiFromTheOtherRoles() {
        change("month_allocation", roles = listOf("TSO"))
        assertEquals(null, kpi().longOrNull("allocated_mtk"), "the SR no longer sees the month allocation")
        assertTrue("month_allocation" !in defKeys(web(Role.NATIONAL)))
        assertTrue("month_allocation" in defKeys(web(Role.TSO)))
        assertEquals(5700000, web(Role.TSO).long("allocated_mtk"))
    }

    @Test
    fun aCategoryRowCanBeRetiredAndTheCprBlockRemoved() {
        change("cpr", active = false)
        assertTrue(kpi()["cpr"] is JsonNull)
        change("blm_match", active = false)
        assertTrue("blm_match" !in defKeys(web()))
    }

    @Test
    fun aVersionTakesEffectOnlyFromItsMonthAndTheEarlierMonthKeepsTheOldDefinition() {
        change("memo_total", eff = "2027-02-01", filters = """{"brand_ids":[${brands[0]}]}""")
        assertEquals(265, kpi()["memo"]!!.jsonObject.long("target"), "January is still computed with version 1")
        change("memo_total", eff = "2027-01-01", filters = """{"brand_ids":[${brands[1]}]}""")
        assertEquals(146, kpi()["memo"]!!.jsonObject.long("target"), "January now follows the version effective in January")
    }
}
