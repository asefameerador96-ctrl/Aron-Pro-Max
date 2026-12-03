package com.aktcl.aron.backend.analytics

import com.aktcl.aron.contract.Role
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * D-OWNER-FOLLOW-APSIS-01 row 34 (vendor: a sale belongs to the route on the memo, the SR of that route on the memo date): an outlet that moved to another
 * route keeps its past sales with the old route; its outlet reports show one row per route, totals unchanged. seed_day.sql (2026-10-04) plus a route R4 in
 * zone Z1 that O2 moved to today, and a memo of O2 made on R4 (SKU1 7 sticks) next to its R1 memo a2 (SKU1 10, SKU2 10).
 */
class OutletReportRouteAttributionTest : ReportFixture() {
    override val extraSql = """
INSERT INTO app.route (code, name, zone_id, kind, visit_kind, visit_days_mask) SELECT 'R4', 'Route4', id, 'sr', 'daily', 127 FROM app.zone WHERE code = 'Z1';
SELECT pg_temp.memo('00000000-0000-4000-8000-0000000000a7', '00000000-0000-4000-8000-000000000002', 'sr001', 'R4', 'O2', 'sr001-261004-007', TIMESTAMPTZ '2026-10-04 08:10Z', 5600, 5600, 1, 'active');
SELECT pg_temp.line('00000000-0000-4000-8000-0000000000a7', 1, 'SKU1', 7, 800, 'sale');
UPDATE app.outlet SET route_id = (SELECT id FROM app.route WHERE code = 'R4') WHERE code = 'O2';
    """.trimIndent()

    private fun one(sql: String): Long = fresh.db.jdbi.withHandle<Long, Exception> { it.createQuery(sql).mapTo(Long::class.java).one() }

    private fun q() = """{"period":{"from":"2026-10-04","to":"2026-10-04"},"output":{"format":"json","page_size":500}}"""

    @Test
    fun byOutletProductShowsAMovedOutletOnEachRouteOfItsMemos() = app {
        val s1 = one("SELECT id FROM app.sku WHERE code = 'SKU1'")
        val rows = run(10, Role.ANALYST, "by-outlet-product", q()).result().rows()
        val o2 = rows.filter { it.str("outlet_code") == "O2" }.sortedBy { it.str("route_code") }
        assertEquals(listOf("R1", "R4"), o2.map { it.str("route_code") }, "one row per route the outlet sold on")
        assertEquals(10, o2[0].num("p${s1}_std").toLong()); assertEquals(7, o2[1].num("p${s1}_std").toLong())
        assertEquals(17, o2.sumOf { it.num("p${s1}_std").toLong() }, "totals unchanged by the split")
        assertEquals("Z1", o2[0].str("zone_code")); assertEquals("sr001", o2[0].str("sales_rep_id"))
        // never moved: one row on its own route, as before
        val o1 = rows.filter { it.str("outlet_code") == "O1" }
        assertEquals(1, o1.size); assertEquals("R1", o1.single().str("route_code")); assertEquals(20, o1.single().num("p${s1}_std").toLong())
        assertEquals(1, rows.count { it.str("outlet_code") == "O5" })
    }

    @Test
    fun byOutletReportKeepsAMovedOutletsPastSalesOnTheOldRoute() = app {
        val rows = run(10, Role.ANALYST, "by-outlet", q()).result().rows().filter { it.str("outlet_code") == "O2" }.sortedBy { it.str("route_code") }
        assertEquals(listOf("R1", "R4"), rows.map { it.str("route_code") })
        assertEquals(listOf(1, 1), rows.map { it.num("memos").toInt() })
        assertEquals(18000L + 5600L, rows.sumOf { it.num("net_mtk").toLong() }, "money unchanged by the split")
    }
}
