package com.aktcl.aron.backend.analytics

import com.aktcl.aron.contract.Role
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Checker findings on the sales reports (D-REPORTS-SALES-06), synthetic data on top of seed_day.sql (2026-10-04):
 *   memo a4 (R2, O4, SKU2 5 sticks) is a paper-backfilled memo (entry_source 'manual', captured_offline false)          -> report 11
 *   R2 has no frozen target and a live Web Entry (target 5, calls 4, SKU1 2 memos); R3 has no frozen target and no entry  -> report 07
 *   outlet O1 (memos on R1 / zone 1) moved to R3 / zone 2 after its sales                                                  -> report 03
 */
class SalesReportsCheckerFixesTest : ReportFixture() {
    override val extraSql = """
INSERT INTO app.sku_price (sku_id, price_type, amount_mtk, per_base_qty, valid_from)
  SELECT id, 'outlet', CASE code WHEN 'SKU1' THEN 800 ELSE 1000 END, 1, DATE '2026-10-01' FROM app.sku WHERE code IN ('SKU1', 'SKU2');
ALTER TABLE app.memo DISABLE TRIGGER USER;
UPDATE app.memo SET entry_source = 'manual', entered_by_user_id = (SELECT id FROM app.app_user WHERE username = 'sr001') WHERE client_uuid = '00000000-0000-4000-8000-0000000000a4';
ALTER TABLE app.memo ENABLE TRIGGER USER;
UPDATE app.route_day SET target_outlets = NULL WHERE business_date = DATE '2026-10-04' AND route_id IN (SELECT id FROM app.route WHERE code IN ('R2', 'R3'));
INSERT INTO app.web_entry_route_day (client_uuid, route_id, business_date, successful_calls, target_outlets, entered_by)
  SELECT '00000000-0000-4000-8000-00000000f003', r.id, DATE '2026-10-04', 4, 5, usr.id FROM app.route r, app.app_user usr WHERE r.code = 'R2' AND usr.username = 'sr001';
INSERT INTO app.web_entry_line (entry_client_uuid, route_id, business_date, sku_id, issue_qty_base, return_qty_base, memo_count)
  SELECT '00000000-0000-4000-8000-00000000f003', r.id, DATE '2026-10-04', s.id, 30, 0, 2 FROM app.route r, app.sku s WHERE r.code = 'R2' AND s.code = 'SKU1';
UPDATE app.outlet SET route_id = (SELECT id FROM app.route WHERE code = 'R3'), zone_id = (SELECT id FROM app.zone WHERE code = 'Z2'),
                      cluster_id = (SELECT id FROM app.cluster WHERE zone_id = (SELECT id FROM app.zone WHERE code = 'Z2')) WHERE code = 'O1';
    """.trimIndent()

    private fun q(extra: String = "") = """{"period":{"from":"2026-10-04","to":"2026-10-04"},"output":{"format":"json","page_size":500}$extra}"""
    private fun one(sql: String): Long = fresh.db.jdbi.withHandle<Long, Exception> { it.createQuery(sql).mapTo(Long::class.java).one() }
    private fun List<JsonObject>.byRoute(code: String) = single { it.str("route_code") == code }
    private fun near(expected: Double, actual: Double) = kotlin.test.assertTrue(kotlin.math.abs(expected - actual) < 1e-9, "expected $expected but was $actual")

    @Test
    fun onlineOfflineSalesLeavesOutPaperBackfilledMemos() = app {
        val rows = run(10, Role.ANALYST, "online-offline-sales", q()).result().rows()
        // R2's only cigarette memo was keyed from paper: it has no device flag, so it is neither Online nor Offline
        val r2 = rows.byRoute("R2")
        assertEquals(0, r2.num("total_std").toLong()); assertEquals(0, r2.num("online_std").toLong()); assertEquals(0, r2.num("offline_std").toLong())
        assertNull(r2.str("offline_std_percentage"))
        // device memos are untouched: R1 online 20 and offline 20, R3 online 30
        assertEquals(40, rows.byRoute("R1").num("total_std").toLong()); assertEquals(30, rows.byRoute("R3").num("total_std").toLong())
        val t = run(10, Role.ANALYST, "online-offline-sales", q(""","location":"territory"""")).result().rows().single()
        assertEquals(70, t.num("total_std").toLong()); assertEquals(0, t.num("offline_std").toLong())
        assertEquals(t.num("total_std").toLong(), t.num("offline_std").toLong() + t.num("online_std").toLong())
    }

    @Test
    fun cprAndBsrKeepNumeratorAndDenominatorOnTheSameRouteDays() = app {
        val s1 = one("SELECT id FROM app.sku WHERE code = 'SKU1'"); val s2 = one("SELECT id FROM app.sku WHERE code = 'SKU2'")
        val rows = run(10, Role.ANALYST, "cpr-bsr-by-route", q()).result().rows()
        // R1: frozen target 3, app calls 2 (unchanged)
        assertEquals(3, rows.byRoute("R1").num("target_outlets").toLong()); assertEquals(2, rows.byRoute("R1").num("successful_calls").toLong())
        // R2: no bundle was downloaded, the TSO keyed the day on the web (target 5, calls 4, SKU1 on 2 memos): the Web Entry memos have a Web Entry denominator
        val r2 = rows.byRoute("R2")
        assertEquals(5, r2.num("target_outlets").toLong()); assertEquals(4, r2.num("successful_calls").toLong()); near(0.8, r2.num("cpr"))
        assertEquals(2, r2.num("p${s1}_memo").toLong()); near(0.4, r2.num("p${s1}_bsr"))
        assertEquals(1, r2.num("p${s2}_memo").toLong()); near(0.2, r2.num("p${s2}_bsr"))
        // R3: planned, target never frozen (the SR did not download), no entry: the route's active outlets stand in (O5 and the moved O1 = 2), so CPR is a real 50% and not null
        val r3 = rows.byRoute("R3")
        assertEquals(2, r3.num("target_outlets").toLong()); assertEquals(1, r3.num("successful_calls").toLong()); near(0.5, r3.num("cpr"))
        assertEquals(1, r3.num("p${s1}_memo").toLong()); near(0.5, r3.num("p${s1}_bsr"))
        // BSR of a route never exceeds its memos over a denominator that includes them: no memo without a target
        for (row in rows) kotlin.test.assertTrue(kotlin.math.abs(row.num("p${s1}_memo") / row.num("target_outlets") - row.num("p${s1}_bsr")) < 1e-6)
    }

    @Test
    fun byOutletProductDoesNotShowAnotherTerritorysPlacementOrSr() = app {
        val s1 = one("SELECT id FROM app.sku WHERE code = 'SKU1'")
        // O1 sold on R1 / zone 1, then moved to R3 / zone 2. Vendor rule (D-OWNER-FOLLOW-APSIS-01 row 34): the sale stays with the route it was made on, so the TSO of zone 1
        // sees its sales on R1 with the geography and the SR of that route on the memo date, and nothing of where O1 is today (R3, zone 2) nor who works there now.
        val tso1 = run(11, Role.TSO, "by-outlet-product", q(), pii = true).result().rows()
        val o1 = tso1.filter { it.str("outlet_code") == "O1" }
        assertEquals(1, o1.size, "one placement: the sales are all on R1")
        assertEquals(20, o1.single().num("p${s1}_std").toLong())
        assertEquals("R1", o1.single().str("route_code")); assertEquals("sr001", o1.single().str("sales_rep_id")); assertEquals("W1", o1.single().str("wing_code"))
        assertTrue(o1.single().str("sales_rep_id") != "sr003", "today's SR of R3 is not shown")
        // an outlet inside the reach keeps its placement and SR
        val o2 = tso1.single { it.str("outlet_code") == "O2" }
        assertEquals("R1", o2.str("route_code")); assertEquals("sr001", o2.str("sales_rep_id")); assertEquals("SR One", o2.str("sales_rep_name"))
        // the TSO of zone 2 lists O1 (it is theirs today, with no sales of theirs) and sees its placement and SR
        val tso2 = run(14, Role.TSO, "by-outlet-product", q(), pii = true).result().rows()
        val mine = tso2.single { it.str("outlet_code") == "O1" }
        assertEquals("R3", mine.str("route_code")); assertEquals("sr003", mine.str("sales_rep_id")); assertEquals(0, mine.num("p${s1}_std").toLong())
        // the national reader sees it placed on R3
        assertNotNull(run(10, Role.ANALYST, "by-outlet-product", q(), pii = true).result().rows().single { it.str("outlet_code") == "O1" }.str("route_code"))
    }
}
