package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.Reach
import com.aktcl.aron.backend.platform.ReachNode
import com.aktcl.aron.contract.Role
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * V0218, D-WEBENTRY-READ-01: a route with only a Web Entry (R4, zone 1) and a route whose app sales one web line replaces per SKU (R1) show in every report and dashboard
 * that reads the sales aggregates, under the server-side reach of the caller. Prices (outlet): SKU1 800, SKU2 1 000. Control totals on top of seed_day.sql:
 *   R4  web only: SKU1 issue 100, return 20, 4 memos (sold 80, 64 000); SKU2 issue 30, return 5, 2 memos (sold 25, 25 000)  -> gross = net = 89 000, memos 4
 *   R1  web SKU1 issue 50, return 10, 3 memos (sold 40, 32 000) replaces the app SKU1 (30, 24 000, 2 memos); SKU2 stays app (10, 10 000, 1 memo) -> 42 000, memos 3
 * Zone 1 = R1 + R2 (5 000) + R4 = 136 000; zone 2 = R3 24 000.
 */
class WebEntryReportsTest : ReportFixture() {
    override val extraSql = """
INSERT INTO app.route (code, name, zone_id, kind, visit_kind, visit_days_mask) SELECT 'R4', 'Route4', id, 'sr', 'daily', 127 FROM app.zone WHERE code = 'Z1';
INSERT INTO app.sku_price (sku_id, price_type, amount_mtk, per_base_qty, valid_from)
  SELECT id, 'outlet', CASE code WHEN 'SKU1' THEN 800 ELSE 1000 END, 1, DATE '2026-10-01' FROM app.sku WHERE code IN ('SKU1', 'SKU2');
INSERT INTO app.web_entry_route_day (client_uuid, route_id, business_date, successful_calls, target_outlets, entered_by)
  SELECT e.u::uuid, r.id, DATE '2026-10-04', 3, 6, usr.id FROM (VALUES ('00000000-0000-4000-8000-00000000f001', 'R4'), ('00000000-0000-4000-8000-00000000f002', 'R1')) e(u, rc)
    JOIN app.route r ON r.code = e.rc, app.app_user usr WHERE usr.username = 'sr001';
INSERT INTO app.web_entry_line (entry_client_uuid, route_id, business_date, sku_id, issue_qty_base, return_qty_base, memo_count)
  SELECT l.u::uuid, r.id, DATE '2026-10-04', s.id, l.i, l.r, l.m
    FROM (VALUES ('00000000-0000-4000-8000-00000000f001', 'R4', 'SKU1', 100, 20, 4), ('00000000-0000-4000-8000-00000000f001', 'R4', 'SKU2', 30, 5, 2),
                 ('00000000-0000-4000-8000-00000000f002', 'R1', 'SKU1', 50, 10, 3)) l(u, rc, sc, i, r, m)
    JOIN app.route r ON r.code = l.rc JOIN app.sku s ON s.code = l.sc;
    """.trimIndent()

    private fun forRoute(rows: List<kotlinx.serialization.json.JsonObject>, code: String) = rows.single { it.str("route_code") == code }

    @Test
    fun routeMemoShowsTheWebOnlyRouteAndTheReplacedFigureUnderTheCallersReach() = app {
        val all = run(10, Role.ANALYST, "route-memo").result()
        val r4 = forRoute(all.rows(), "R4")
        assertEquals(4, r4.num("memos").toInt()); assertEquals(89_000, r4.num("gross_mtk").toLong()); assertEquals(89_000, r4.num("net_mtk").toLong())
        assertEquals(0, r4.num("paid_mtk").toLong()); assertEquals(0, r4.num("due_mtk").toLong())
        val r1 = forRoute(all.rows(), "R1")
        assertEquals(3, r1.num("memos").toInt()); assertEquals(42_000, r1.num("gross_mtk").toLong()); assertEquals(42_000, r1.num("net_mtk").toLong()); assertEquals(26_000, r1.num("paid_mtk").toLong())
        assertEquals(24_000, forRoute(all.rows(), "R3").num("gross_mtk").toLong())
        assertEquals(42_000 + 5_000 + 24_000 + 89_000, all.total("gross_mtk"))
        // Server-side scope: the TSO of zone 1 sees R1, R2 and R4; the TSO of zone 2 sees R3 only and nothing of R4.
        val z1 = run(11, Role.TSO, "route-memo").result()
        assertEquals(listOf("R1", "R2", "R4"), z1.rows().map { it.str("route_code")!! }.sorted()); assertEquals(136_000, z1.total("gross_mtk"))
        val z2 = run(14, Role.TSO, "route-memo").result()
        assertEquals(listOf("R3"), z2.rows().map { it.str("route_code")!! }); assertEquals(24_000, z2.total("gross_mtk"))
    }

    @Test
    fun routeStdAndDsRrsCarryTheWebQuantitiesPerSku() = app {
        val std = run(10, Role.ANALYST, "route-std").result().rows()
        fun cell(route: String, sku: String) = std.single { it.str("route_code") == route && it.str("sku_code") == sku }
        assertEquals(80, cell("R4", "SKU1").num("sold_qty_base").toLong()); assertEquals(64_000, cell("R4", "SKU1").num("gross_mtk").toLong()); assertEquals(4, cell("R4", "SKU1").num("memos").toInt())
        assertEquals(25, cell("R4", "SKU2").num("sold_qty_base").toLong())
        assertEquals(40, cell("R1", "SKU1").num("sold_qty_base").toLong(), "the web figure replaced the app figure 30"); assertEquals(32_000, cell("R1", "SKU1").num("gross_mtk").toLong())
        assertEquals(10, cell("R1", "SKU2").num("sold_qty_base").toLong(), "a SKU the entry does not list keeps its app figure")
        val rrs = run(10, Role.ANALYST, "ds-rrs").result().rows()
        fun zoneSku(zone: String, sku: String) = rrs.single { it.str("zone_name") == zone && it.str("sku_code") == sku }
        assertEquals(120, zoneSku("Zone1", "SKU1").num("sold_qty_base").toLong()); assertEquals(150, zoneSku("Zone1", "SKU1").num("issued_qty_base").toLong()); assertEquals(30, zoneSku("Zone1", "SKU1").num("returned_qty_base").toLong())
        assertEquals(40, zoneSku("Zone1", "SKU2").num("sold_qty_base").toLong()); assertEquals(30, zoneSku("Zone1", "SKU2").num("issued_qty_base").toLong())
        assertEquals(30, zoneSku("Zone2", "SKU1").num("sold_qty_base").toLong())
        // The TSO of zone 2 reads nothing of zone 1.
        assertEquals(setOf("Zone2"), run(14, Role.TSO, "ds-rrs").result().rows().map { it.str("zone_name")!! }.toSet())
    }

    @Test
    fun dssBrandAndSalesSummaryReportsCountTheWebEntry() = app {
        val dss = run(10, Role.ANALYST, "dss").result()
        val zone1 = dss.rows().by("zone_name", "Zone1")
        assertEquals(136_000, zone1.num("gross_mtk").toLong()); assertEquals(136_000, zone1.num("net_mtk").toLong()); assertEquals(8, zone1.num("memos").toInt())
        assertEquals(24_000, dss.rows().by("zone_name", "Zone2").num("gross_mtk").toLong())
        // CPR and BSR: the brand memo counts of the web-only route (BrandOne 4, BrandTwo 2 of its 4 memos).
        val bsr = run(10, Role.ANALYST, "route-bsr-cpr").result().rows().filter { it.str("route_code") == "R4" }
        assertEquals(4, bsr.by("brand_name", "BrandOne").num("brand_memos").toInt()); assertEquals(2, bsr.by("brand_name", "BrandTwo").num("brand_memos").toInt())
        assertEquals(4, bsr.first().num("active_memos").toInt())
        val sum = run(10, Role.ANALYST, "sales-summary").result().rows().filter { it.str("route_code") == "R4" }
        assertEquals(89_000, sum.first().num("net_mtk").toLong()); assertEquals(4, sum.first().num("memos").toInt())
        assertEquals(4, sum.by("brand_name", "BrandOne").num("brand_memos").toInt())
    }

    @Test
    fun theDashboardsAndTheNationalSalesCardCountTheWebEntryUnderReach() {
        val now = Instant.parse("2026-10-04T12:00:00Z")
        val dash = DashboardService(fresh.db, AronClock { now })
        val national = dash.summary(Reach(1, Role.TSO, day, true, emptySet(), emptySet(), false, emptyList()), null, null, day, day)
        assertEquals(136_000 + 24_000, national.kpis.gross_mtk); assertEquals(136_000 + 24_000, national.kpis.net_mtk); assertEquals(4 + 3 + 1 + 1, national.kpis.active_memo_count)
        val zone1 = dash.summary(Reach(1, Role.TSO, day, false, setOf(z1), emptySet(), false, listOf(ReachNode("zone", z1))), null, null, day, day)
        assertEquals(136_000, zone1.kpis.gross_mtk); assertEquals(8, zone1.kpis.active_memo_count)
        val zone2 = dash.summary(Reach(1, Role.TSO, day, false, setOf(z2), emptySet(), false, listOf(ReachNode("zone", z2))), null, null, day, day)
        assertEquals(24_000, zone2.kpis.gross_mtk)
        // The national sales card (agg_daily_route_sku, no route-class filter): SKU1 40 + 30 + 80, SKU2 10 + 5 + 25 = 190 sticks (75 before the entries).
        val nat = NationalDashboardService(fresh.db, AronClock { now })
        val cig = nat.sales(NationalCaller(Reach(1, Role.TOP, day, true, emptySet(), emptySet(), false, emptyList())), NationalDashboardFilter(date = "2026-10-04")).cards.single { it.category_code == "cigarette" }
        assertEquals(190, cig.total_sales)
        val onlyZone2 = nat.sales(NationalCaller(Reach(1, Role.TSO, day, false, setOf(z2), emptySet(), false, listOf(ReachNode("zone", z2)))), NationalDashboardFilter(date = "2026-10-04")).cards.single { it.category_code == "cigarette" }
        assertEquals(30, onlyZone2.total_sales)
    }
}
