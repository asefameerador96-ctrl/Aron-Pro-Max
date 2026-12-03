package com.aktcl.aron.backend.analytics

import com.aktcl.aron.contract.Role
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Reconcile rows 8 and 88 (D-WEBPORTAL-12): `qc-report` and `route-qc` read the QC the TSO entered on the web next to the app QC, each row naming its origin and
 * never added to it. The fixture is the app QC of ReportBatchCTest (zone 1: SKU1 broken MFC 3, SKU1 stale MKT 2, SKU2 broken MFC 1; settlement 4 800) plus one web market
 * entry on route R1 (SKU1 stale, 7) and one web warehouse entry of zone 1 (SKU2 broken, 5); a second zone has a web warehouse entry of its own (SKU1, 9).
 */
class WebQcReportTest : ReportFixture() {
    override val extraSql = """
        INSERT INTO app.qc_entry (visit_client_uuid, business_date, user_id, route_id, outlet_id)
          SELECT '00000000-0000-4000-8000-000000000001', DATE '2026-10-04', u.id, r.id, o.id FROM app.app_user u, app.route r, app.outlet o WHERE u.username = 'sr001' AND r.code = 'R1' AND o.code = 'O1';
        INSERT INTO app.qc_entry_line (client_uuid, family_uuid, business_date, user_id, route_id, captured_at, config_version, qc_entry_id, visit_client_uuid, memo_client_uuid, applied_to_memo, sku_id, fault_type_code, fault_group, qty_base, unit_price_mtk, settlement_mtk)
          SELECT gen_random_uuid(), gen_random_uuid(), DATE '2026-10-04', u.id, r.id, TIMESTAMPTZ '2026-10-04 04:20Z', 1, (SELECT id FROM app.qc_entry), '00000000-0000-4000-8000-000000000001', '00000000-0000-4000-8000-0000000000a1', true, s.id, l.fault, l.grp, l.q, 800, l.q * 800
            FROM app.app_user u, app.route r, app.sku s, (VALUES ('SKU1', 'broken', 'MFC', 3), ('SKU1', 'stale', 'MKT', 2), ('SKU2', 'broken', 'MFC', 1)) l(sku, fault, grp, q) WHERE u.username = 'sr001' AND r.code = 'R1' AND s.code = l.sku;
        INSERT INTO app.qc_summary_entry (client_uuid, qc_source, zone_id, route_id, business_date, reason, entered_by)
          SELECT e.u::uuid, e.src, z.id, r.id, DATE '2026-10-04', CASE e.src WHEN 'warehouse' THEN 'Warehouse QC entered for the test' END, usr.id
            FROM (VALUES ('00000000-0000-4000-8000-00000000f021', 'market', 'Z1', 'R1'), ('00000000-0000-4000-8000-00000000f022', 'warehouse', 'Z1', NULL), ('00000000-0000-4000-8000-00000000f023', 'warehouse', 'Z2', NULL)) e(u, src, zc, rc)
            JOIN app.zone z ON z.code = e.zc LEFT JOIN app.route r ON r.code = e.rc, app.app_user usr WHERE usr.username = 'sr001';
        INSERT INTO app.qc_summary_entry_line (entry_client_uuid, sku_id, fault_type_code, qty_base)
          SELECT l.u::uuid, s.id, l.fault, l.q FROM (VALUES ('00000000-0000-4000-8000-00000000f021', 'SKU1', 'stale', 7), ('00000000-0000-4000-8000-00000000f022', 'SKU2', 'broken', 5), ('00000000-0000-4000-8000-00000000f023', 'SKU1', 'broken', 9)) l(u, sku, fault, q)
            JOIN app.sku s ON s.code = l.sku;
    """.trimIndent()

    @Test
    fun theWebQcIsListedNextToTheAppQcAndNeverAddedToIt() = app {
        val q = run(10, Role.ANALYST, "qc-report").result()
        val rows = q.rows()
        assertEquals(3, rows.count { it.str("origin") == "app" }, "the app rows are the same three as before")
        assertEquals(3, rows.count { it.str("origin") == "web" }, "market R1 and the two warehouse entries")
        assertEquals(4_800, q.total("settlement_mtk"), "a web row has no settlement: the total is the app QC alone")
        val webMarket = rows.single { it.str("origin") == "web" && it.str("source") == "market" }
        assertEquals("R1", webMarket.str("route_code")); assertEquals("MKT", webMarket.str("fault_group")); assertEquals(7, webMarket.num("qty_base").toInt())
        val webWh = rows.filter { it.str("origin") == "web" && it.str("source") == "warehouse" }
        assertEquals(setOf(5, 9), webWh.map { it.num("qty_base").toInt() }.toSet()); assertEquals(setOf("MFC"), webWh.map { it.str("fault_group") }.toSet())
        // The QC Type filter narrows both origins; the app rows are unchanged under it.
        val mkt = run(10, Role.ANALYST, "qc-report", body(""","qc_source":"market"""")).result().rows()
        assertEquals(setOf("app" to "market", "web" to "market"), mkt.map { it.str("origin")!! to it.str("source")!! }.toSet())
        assertEquals(1, mkt.count { it.str("origin") == "app" })
        val wh = run(10, Role.ANALYST, "qc-report", body(""","qc_source":"warehouse"""")).result().rows()
        assertEquals(setOf("app" to "warehouse", "web" to "warehouse"), wh.map { it.str("origin")!! to it.str("source")!! }.toSet())
    }

    @Test
    fun routeQcKeepsTheAppFiguresAndListsTheWebQcOnRowsOfItsOwn() = app {
        val r = run(10, Role.ANALYST, "route-qc").result()
        val app = r.rows().filter { it.str("origin") == "app" }
        assertEquals(setOf("MFC" to 4, "MKT" to 2), app.map { it.str("fault_group")!! to it.num("qty_base").toInt() }.toSet(), "the app-only figures of ReportBatchCTest, unchanged")
        assertEquals(3_200, app.single { it.str("fault_group") == "MFC" }.num("settlement_mtk").toLong())
        val web = r.rows().filter { it.str("origin") == "web" }
        assertEquals(3, web.size)
        assertEquals(7, web.single { it.str("fault_group") == "MKT" }.num("qty_base").toInt())
        assertEquals("R1", web.single { it.str("fault_group") == "MKT" }.str("route_code"))
        assertEquals(setOf(null), web.filter { it.str("fault_group") == "MFC" }.map { it.str("route_code") }.toSet(), "a warehouse row has no route; it is listed under its zone")
        assertEquals(app.sumOf { it.num("lines").toInt() }, r.total("lines").toInt(), "lines count the app QC lines only")
        assertEquals(3, r.total("web_lines").toInt()); assertEquals(4_800, r.total("settlement_mtk"))
        assertEquals(listOf("web"), run(10, Role.ANALYST, "route-qc", body(""","qc_source":"market"""")).result().rows().filter { it.num("web_lines").toInt() > 0 }.map { it.str("origin")!! }.distinct())
    }

    @Test
    fun theWebQcIsScopedToTheCallersZones() = app {
        // Zone 1's TSO sees its market and warehouse entries, never zone 2's (9); zone 2's TSO sees the zone 2 warehouse entry only.
        val z1 = run(11, Role.TSO, "qc-report").result().rows().filter { it.str("origin") == "web" }
        assertEquals(setOf(7, 5), z1.map { it.num("qty_base").toInt() }.toSet())
        val z2 = run(14, Role.TSO, "qc-report").result().rows()
        assertEquals(setOf(9), z2.map { it.num("qty_base").toInt() }.toSet()); assertEquals(setOf("web"), z2.map { it.str("origin") }.toSet())
    }
}
