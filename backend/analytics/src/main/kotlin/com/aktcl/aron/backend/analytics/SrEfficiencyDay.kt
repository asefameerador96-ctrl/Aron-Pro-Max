package com.aktcl.aron.backend.analytics

import org.jdbi.v3.core.Handle
import java.time.LocalDate

/**
 * `dw.agg_daily_sr_efficiency` (V0428, D-SR-EFF-DAY-01): one row per route, SR and day with the figures of the thirteen SR Efficiency sheets, built from the visit and memo facts of
 * the route-day right after they are written. The rules are those of the view `dw.v_sr_efficiency_day` (V0410); SrAirReportsTest compares the two row by row. The role and the
 * product category are read from the masters, so a person or SKU created minutes ago is not missed.
 */
internal object SrEfficiencyDay {
    fun clearSql(routes: String) = "DELETE FROM dw.agg_daily_sr_efficiency WHERE business_date = :d AND route_id $routes"

    /** [routes]: `= :r` or `= ANY(:rs)`. */
    fun fillSql(routes: String) = """
        WITH who AS (SELECT user_id FROM dw.fact_visit WHERE business_date = :d AND route_id $routes UNION SELECT user_id FROM dw.fact_memo WHERE business_date = :d AND route_id $routes),
        sr AS MATERIALIZED (SELECT w.user_id FROM who w JOIN app.app_user u ON u.id = w.user_id
                 LEFT JOIN LATERAL (SELECT x.role FROM app.user_history x WHERE x.user_id = w.user_id AND (x.valid_from IS NULL OR x.valid_from <= :d) AND (x.valid_to IS NULL OR x.valid_to > :d) LIMIT 1) uh ON true
                WHERE coalesce(uh.role, u.role) = 'SR'),
        call AS (SELECT v.route_id, v.user_id, v.opened_at, CASE WHEN v.ended_at >= v.opened_at THEN extract(epoch FROM v.ended_at - v.opened_at) END AS dur_s, v.geo_action = 'force_sale' AS outside_geo,
                        v.opened_at - max(coalesce(v.ended_at, v.opened_at)) OVER (PARTITION BY v.route_id, v.user_id ORDER BY v.opened_at, v.visit_client_uuid ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING) AS gap
                   FROM dw.fact_visit v JOIN sr ON sr.user_id = v.user_id
                  WHERE v.business_date = :d AND v.route_id $routes AND NOT v.voided AND v.visit_kind = 'sr_call' AND v.completed AND v.entry_source = 'device'),
        ca AS (SELECT route_id, user_id, min(opened_at) AS first_call_at, round(min(dur_s))::int AS min_call_s, round(max(dur_s))::int AS max_call_s, round(avg(least(dur_s, 600))::numeric, 2) AS avg_call_s,
                      count(*) FILTER (WHERE dur_s < 60) AS u1, coalesce(bool_or(gap > interval '2 hours'), false) AS idle, count(*) FILTER (WHERE outside_geo) AS geo
                 FROM call GROUP BY route_id, user_id),
        mm AS (SELECT m.route_id, m.user_id, m.memo_client_uuid, m.captured_offline, (m.committed_at AT TIME ZONE 'Asia/Dhaka')::time AS t,
                      count(DISTINCT l.sku_id) FILTER (WHERE s.category_code = 'cigarette') AS cig, coalesce(bool_or(s.category_code IN ('bidi', 'lighter', 'match')), false) AS blm
                 FROM dw.fact_memo m JOIN sr ON sr.user_id = m.user_id
                 JOIN dw.fact_memo_line l ON l.memo_client_uuid = m.memo_client_uuid AND l.business_date = m.business_date AND l.business_date = :d AND NOT l.voided AND l.line_kind = 'sale' AND l.qty_base > 0
                 JOIN app.sku s ON s.id = l.sku_id
                WHERE m.business_date = :d AND m.route_id $routes AND m.status = 'active' AND m.line_count > 0 AND m.entry_source = 'device'
                GROUP BY m.route_id, m.user_id, m.memo_client_uuid, m.captured_offline, m.committed_at),
        ma AS (SELECT route_id, user_id, count(*) AS n, count(*) FILTER (WHERE cig = 1) AS c1, count(*) FILTER (WHERE cig = 2) AS c2, count(*) FILTER (WHERE NOT blm) AS nb, count(*) FILTER (WHERE captured_offline) AS off,
                      count(*) FILTER (WHERE t >= time '09:00' AND t < time '11:00') AS h9, count(*) FILTER (WHERE t >= time '11:00' AND t < time '13:00') AS h11,
                      count(*) FILTER (WHERE t >= time '13:00' AND t < time '15:00') AS h13, count(*) FILTER (WHERE t >= time '15:00' AND t < time '17:00') AS h15
                 FROM mm GROUP BY route_id, user_id)
        INSERT INTO dw.agg_daily_sr_efficiency (business_date, route_id, user_id, first_call_at, min_call_s, max_call_s, avg_call_s, calls_under_1_min, inactive_over_2h, outside_geo_calls,
               successful_calls, memo_1_sku_cigarette, memo_2_sku_cigarette, memo_no_blm, memo_no_internet, memo_9_11, memo_11_13, memo_13_15, memo_15_17, last_event_id, updated_at, data_origin)
        SELECT :d, k.route_id, k.user_id, k.first_call_at, k.min_call_s, k.max_call_s, k.avg_call_s, coalesce(k.u1, 0), coalesce(k.idle, false), coalesce(k.geo, 0),
               coalesce(k.n, 0), coalesce(k.c1, 0), coalesce(k.c2, 0), coalesce(k.nb, 0), coalesce(k.off, 0), coalesce(k.h9, 0), coalesce(k.h11, 0), coalesce(k.h13, 0), coalesce(k.h15, 0), :wm, now(),
               coalesce(a.data_origin, 'production')
          FROM (SELECT * FROM ca FULL JOIN ma USING (route_id, user_id)) k LEFT JOIN dw.agg_daily_route a ON a.business_date = :d AND a.route_id = k.route_id"""

    fun rebuild(h: Handle, routeId: Long, date: LocalDate, wm: Long) {
        h.createUpdate(clearSql("= :r")).bind("r", routeId).bind("d", date).execute()
        h.createUpdate(fillSql("= :r")).bind("r", routeId).bind("d", date).bind("wm", wm).execute()
    }
}
