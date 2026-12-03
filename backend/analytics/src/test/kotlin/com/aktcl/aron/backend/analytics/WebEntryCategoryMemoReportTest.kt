package com.aktcl.aron.backend.analytics

import com.aktcl.aron.contract.Role
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Reconcile row 79 (D-WEBPORTAL-13): the category memo of a Web Entry route-day is the "Total [Category] Memo" the TSO typed (app.web_entry_category_memo),
 * read by the category level of std-memo-by-route; an entry saved before the field existed keeps the earlier lower bound (largest line memo). Two web-only
 * routes, same lines (SKU1 4 memos, SKU2 2 memos, one category): R4 carries a typed memo of 5, R5 none.
 */
class WebEntryCategoryMemoReportTest : ReportFixture() {
    override val extraSql = """
INSERT INTO app.route (code, name, zone_id, kind, visit_kind, visit_days_mask) SELECT c.code, 'Route ' || c.code, id, 'sr', 'daily', 127 FROM app.zone, (VALUES ('R4'), ('R5')) c(code) WHERE zone.code = 'Z1';
INSERT INTO app.sku_price (sku_id, price_type, amount_mtk, per_base_qty, valid_from)
  SELECT id, 'outlet', CASE code WHEN 'SKU1' THEN 800 ELSE 1000 END, 1, DATE '2026-10-01' FROM app.sku WHERE code IN ('SKU1', 'SKU2');
INSERT INTO app.web_entry_route_day (client_uuid, route_id, business_date, successful_calls, target_outlets, entered_by)
  SELECT e.u::uuid, r.id, DATE '2026-10-04', 3, 6, usr.id FROM (VALUES ('00000000-0000-4000-8000-00000000f011', 'R4'), ('00000000-0000-4000-8000-00000000f012', 'R5')) e(u, rc)
    JOIN app.route r ON r.code = e.rc, app.app_user usr WHERE usr.username = 'sr001';
INSERT INTO app.web_entry_line (entry_client_uuid, route_id, business_date, sku_id, issue_qty_base, return_qty_base, memo_count)
  SELECT l.u::uuid, r.id, DATE '2026-10-04', s.id, l.i, l.r, l.m
    FROM (VALUES ('00000000-0000-4000-8000-00000000f011', 'R4', 'SKU1', 100, 20, 4), ('00000000-0000-4000-8000-00000000f011', 'R4', 'SKU2', 30, 5, 2),
                 ('00000000-0000-4000-8000-00000000f012', 'R5', 'SKU1', 100, 20, 4), ('00000000-0000-4000-8000-00000000f012', 'R5', 'SKU2', 30, 5, 2)) l(u, rc, sc, i, r, m)
    JOIN app.route r ON r.code = l.rc JOIN app.sku s ON s.code = l.sc;
INSERT INTO app.web_entry_category_memo (entry_client_uuid, route_id, business_date, category_code, memo_count)
  SELECT '00000000-0000-4000-8000-00000000f011', r.id, DATE '2026-10-04', (SELECT category_code FROM app.sku WHERE code = 'SKU1'), 5 FROM app.route r WHERE r.code = 'R4';
    """.trimIndent()

    private fun one(sql: String): Long = fresh.db.jdbi.withHandle<Long, Exception> { it.createQuery(sql).mapTo(Long::class.java).one() }
    private fun List<JsonObject>.byRoute(code: String) = single { it.str("route_code") == code }

    @Test
    fun theTypedCategoryMemoIsReadAndAnEntryWithoutOneKeepsTheLargestLineMemo() = app {
        val cat = one("SELECT id FROM app.product_node WHERE code = 'CAT'")
        val body = """{"period":{"from":"2026-10-04","to":"2026-10-04"},"output":{"format":"json","page_size":500},"product_type":"category"}"""
        val rows = run(10, Role.ANALYST, "std-memo-by-route", body).result().rows()
        assertEquals(5, rows.byRoute("R4").num("p${cat}_memo").toLong(), "typed Total [Category] Memo")
        assertEquals(4, rows.byRoute("R5").num("p${cat}_memo").toLong(), "no typed row: the largest line memo (earlier lower bound)")
        assertEquals(rows.byRoute("R4").num("p${cat}_std").toLong(), rows.byRoute("R5").num("p${cat}_std").toLong(), "the quantity is not touched")
    }

    /** D-WEBPORTAL-17: a typed category memo above every line memo (R4: lines 4 and 2, typed 5) is also the route-day memo total, so the category and the route never disagree. */
    @Test
    fun theRouteMemoTotalIsNeverBelowTheTypedCategoryMemo() = app {
        val cat = one("SELECT id FROM app.product_node WHERE code = 'CAT'")
        fun aggMemos(code: String) = one("SELECT a.active_memo_count FROM dw.agg_daily_route a JOIN app.route r ON r.id = a.route_id WHERE r.code = '$code' AND a.business_date = '2026-10-04'")
        fun viewMemos(code: String) = one("SELECT v.memo_count FROM dw.v_route_day_sales v JOIN app.route r ON r.id = v.route_id WHERE r.code = '$code' AND v.business_date = '2026-10-04'")
        assertEquals(5, aggMemos("R4"), "agg_daily_route.active_memo_count takes the typed category memo")
        assertEquals(5, viewMemos("R4"))
        assertEquals(4, aggMemos("R5"), "no typed row: the largest line memo")
        val rows = run(10, Role.ANALYST, "dss-by-route", """{"period":{"from":"2026-10-04","to":"2026-10-04"},"output":{"format":"json","page_size":500}}""").result().rows()
        assertEquals(5, rows.single { it.str("section") == "Route" && it.str("route_code") == "R4" }.num("memos").toLong(), "the DSS Memos column")
        val std = run(10, Role.ANALYST, "std-memo-by-route", """{"period":{"from":"2026-10-04","to":"2026-10-04"},"output":{"format":"json","page_size":500},"product_type":"category"}""").result().rows()
        assertEquals(std.byRoute("R4").num("p${cat}_memo").toLong(), aggMemos("R4"), "the category memo and the route memo agree")
    }

    private fun exec(sql: String) = fresh.db.jdbi.useHandle<Exception> { it.execute(sql) }

    /**
     * D-WEBPORTAL-18: under app_wins the app memos of R1 (2) shadow the whole web entry, so a typed category memo of 3 on that entry must not raise the memo count:
     * the view, the aggregate and the category level of std-memo-by-route all stay at the 2 app memos.
     */
    @Test
    fun anAppWinsRouteDayKeepsTheAppMemoCountDespiteATypedCategoryMemo() = app {
        val cat = one("SELECT id FROM app.product_node WHERE code = 'CAT'")
        val v = one("INSERT INTO app.cfg_version (config_version, kind, committed_by, summary) SELECT (SELECT max(config_version) + 1 FROM app.cfg_version), 'change', id, 'overlap test' FROM app.app_user WHERE username = 'aron.system' RETURNING config_version")
        exec("UPDATE app.cfg_value SET effective_to = now() - interval '1 second', superseded_in_version = $v WHERE key = 'cfg.web.entry_sales_overlap' AND scope_type = 'global' AND effective_to IS NULL")
        exec("INSERT INTO app.cfg_value (key, scope_type, scope_id, value, effective_from, config_version, created_by, reason) SELECT 'cfg.web.entry_sales_overlap', 'global', 0, '\"app_wins\"'::jsonb, now() - interval '1 second', $v, id, 'overlap test' FROM app.app_user WHERE username = 'aron.system'")
        exec("""
INSERT INTO app.web_entry_route_day (client_uuid, route_id, business_date, successful_calls, target_outlets, entered_by)
  SELECT '00000000-0000-4000-8000-00000000f021'::uuid, r.id, DATE '2026-10-04', 3, 6, u.id FROM app.route r, app.app_user u WHERE r.code = 'R1' AND u.username = 'sr001';
INSERT INTO app.web_entry_line (entry_client_uuid, route_id, business_date, sku_id, issue_qty_base, return_qty_base, memo_count)
  SELECT '00000000-0000-4000-8000-00000000f021'::uuid, r.id, DATE '2026-10-04', s.id, 50, 10, 3 FROM app.route r, app.sku s WHERE r.code = 'R1' AND s.code = 'SKU1';
INSERT INTO app.web_entry_category_memo (entry_client_uuid, route_id, business_date, category_code, memo_count)
  SELECT '00000000-0000-4000-8000-00000000f021'::uuid, r.id, DATE '2026-10-04', (SELECT category_code FROM app.sku WHERE code = 'SKU1'), 3 FROM app.route r WHERE r.code = 'R1';
SELECT app.mark_dirty('route_day_agg', (SELECT id FROM app.route WHERE code = 'R1'), DATE '2026-10-04', 'web_entry');
""")
        AggregationWorker(fresh.db).also { it.runUntilIdle() }
        fun viewCol(col: String) = one("SELECT v.$col FROM dw.v_route_day_sales v JOIN app.route r ON r.id = v.route_id WHERE r.code = 'R1' AND v.business_date = '2026-10-04'")
        assertEquals(2, viewCol("app_memo_count"))
        assertEquals(0, viewCol("web_sku_count"), "every web row is shadowed")
        assertEquals(0, viewCol("web_memo_count"), "a shadowed entry contributes no memo")
        assertEquals(2, viewCol("memo_count"))
        assertEquals(2, one("SELECT a.active_memo_count FROM dw.agg_daily_route a JOIN app.route r ON r.id = a.route_id WHERE r.code = 'R1' AND a.business_date = '2026-10-04'"))
        val std = run(10, Role.ANALYST, "std-memo-by-route", """{"period":{"from":"2026-10-04","to":"2026-10-04"},"output":{"format":"json","page_size":500},"product_type":"category"}""").result().rows()
        assertEquals(2, std.byRoute("R1").num("p${cat}_memo").toLong(), "the category level agrees with the route")
    }
}
