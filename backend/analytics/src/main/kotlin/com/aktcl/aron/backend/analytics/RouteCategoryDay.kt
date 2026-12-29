package com.aktcl.aron.backend.analytics

import org.jdbi.v3.core.Handle
import java.time.LocalDate

/**
 * The daily figures of a route that the wide reports otherwise count from the single memo lines and visits of the period (V0429, D-ROUTE-CATEGORY-DAY-01):
 * `dw.agg_daily_route_category` (distinct memos per product category, and the quantity of the memos made on the device split by its online/offline flag) and the
 * online/offline split of the completed SR calls on `dw.agg_daily_route`. Built from the facts of the route-day, after the step that marks the completed calls.
 */
internal object RouteCategoryDay {
    fun clearSql(routes: String) = "DELETE FROM dw.agg_daily_route_category WHERE business_date = :d AND route_id $routes"

    fun fillSql(routes: String) = """
        INSERT INTO dw.agg_daily_route_category (business_date, route_id, category_id, memo_count, online_qty_base, offline_qty_base, last_event_id, updated_at, data_origin)
        SELECT :d, x.route_id, x.category_id, x.memos, x.online, x.offline, :wm, now(), coalesce(a.data_origin, 'production')
          FROM (SELECT l.route_id, sg.parent_id AS category_id, count(DISTINCT l.memo_client_uuid) AS memos,
                       coalesce(sum(l.qty_base) FILTER (WHERE m.entry_source = 'device' AND NOT m.captured_offline), 0) AS online,
                       coalesce(sum(l.qty_base) FILTER (WHERE m.entry_source = 'device' AND m.captured_offline), 0) AS offline
                  FROM dw.fact_memo_line l JOIN dw.fact_memo m ON m.memo_client_uuid = l.memo_client_uuid AND m.business_date = l.business_date AND m.business_date = :d
                  JOIN app.sku s ON s.id = l.sku_id JOIN app.product_node v ON v.id = s.variant_id JOIN app.product_node b ON b.id = v.parent_id JOIN app.product_node sg ON sg.id = b.parent_id
                 WHERE l.business_date = :d AND l.route_id $routes AND m.status = 'active' AND m.line_count > 0 AND NOT l.voided AND l.line_kind = 'sale' AND sg.parent_id IS NOT NULL
                 GROUP BY l.route_id, sg.parent_id) x
          LEFT JOIN dw.agg_daily_route a ON a.business_date = :d AND a.route_id = x.route_id"""

    fun callsSql(routes: String) = """
        UPDATE dw.agg_daily_route a SET online_calls = coalesce(c.online, 0), offline_calls = coalesce(c.offline, 0)
          FROM dw.agg_daily_route b
          LEFT JOIN (SELECT f.route_id, count(*) FILTER (WHERE NOT v.captured_offline) AS online, count(*) FILTER (WHERE v.captured_offline) AS offline
                       FROM dw.fact_visit f JOIN app.visit v ON v.client_uuid = f.visit_client_uuid AND v.business_date = f.business_date AND v.business_date = :d
                      WHERE f.business_date = :d AND f.route_id $routes AND f.completed AND NOT f.voided AND f.visit_kind = 'sr_call'
                      GROUP BY f.route_id) c ON c.route_id = b.route_id
         WHERE b.business_date = :d AND b.route_id $routes AND a.business_date = b.business_date AND a.route_id = b.route_id
           AND (a.online_calls, a.offline_calls) IS DISTINCT FROM (coalesce(c.online, 0)::int, coalesce(c.offline, 0)::int)"""

    fun rebuild(h: Handle, routeId: Long, date: LocalDate, wm: Long) {
        h.createUpdate(clearSql("= :r")).bind("r", routeId).bind("d", date).execute()
        h.createUpdate(fillSql("= :r")).bind("r", routeId).bind("d", date).bind("wm", wm).execute()
        h.createUpdate(callsSql("= :r")).bind("r", routeId).bind("d", date).execute()
    }
}
