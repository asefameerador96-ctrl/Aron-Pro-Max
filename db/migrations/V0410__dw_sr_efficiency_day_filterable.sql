-- V0410 scale audit, finding 4 (lane scale-fixes, D-SCALE-02): a date or route filter on dw.v_sr_efficiency_day reaches the fact scans.
-- Problem (V0239): the CTEs ca (the day's calls per SR) and ma (the day's memos per SR) were each read twice (once for the key list, once in a LEFT JOIN).
-- PostgreSQL 12 and later MATERIALIZES a CTE that is read more than once, so the SR Efficiency (AIR) sheets aggregated every visit, memo and memo line of
-- the whole history before the report's date range applied: the cost of one report grew with total history, and the 13-sheet workbook runs it 13 times.
-- Marking ca and ma NOT MATERIALIZED alone is not enough: the copies in the LEFT JOINs are aggregates joined on their keys, and a range filter is not passed
-- through a join into an aggregate, so those copies would still read all history.
-- Fix: the same view, same columns, types and figures, built in ONE pass. ca and ma are each read once, stacked with UNION ALL and folded to one row per
-- (business_date, route_id, user_id); each key has at most one ca row and at most one ma row, so the fold only merges the two halves (min or max over one
-- value; the zone is the calls' zone, else the memos', as before). A filter on business_date, route_id or user_id is on the grouping keys at every level
-- (and in the PARTITION BY of the gap window), so the planner pushes it down to dw.fact_visit and dw.fact_memo (partition pruning and their indexes); the
-- memo lines are then reached by their memo. Every CTE is marked NOT MATERIALIZED so the push-down does not depend on how often a later edit reads one.
-- CREATE OR REPLACE VIEW keeps the column list (PostgreSQL refuses a changed name, order or type), the comments and the grants, so
-- dw.view_contract_version() is unchanged. V0239 is not edited. The figures are pinned by SrAirReportsTest; the plan by SrEfficiencyViewPlanTest.
-- forward-only; a VIEW only, no table, no data change.
SET lock_timeout = '5s';

CREATE OR REPLACE VIEW dw.v_sr_efficiency_day AS
WITH call AS NOT MATERIALIZED (
  SELECT v.business_date, v.route_id, v.user_id, v.zone_id, v.opened_at,
         CASE WHEN v.ended_at >= v.opened_at THEN extract(epoch FROM v.ended_at - v.opened_at) END AS dur_s,
         (v.geo_action = 'force_sale') AS outside_geo,
         v.opened_at - max(coalesce(v.ended_at, v.opened_at)) OVER (
           PARTITION BY v.business_date, v.route_id, v.user_id ORDER BY v.opened_at, v.visit_client_uuid ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING) AS gap
    FROM dw.v_visit v
    LEFT JOIN dw.v_dim_user cu ON cu.user_id = v.user_id
    LEFT JOIN LATERAL (SELECT x.role FROM dw.v_dim_user_history x WHERE x.user_id = v.user_id
                          AND (x.valid_from IS NULL OR x.valid_from <= v.business_date) AND (x.valid_to IS NULL OR x.valid_to > v.business_date) LIMIT 1) uh ON true
   WHERE coalesce(uh.role, cu.role) = 'SR'
     AND v.is_effective AND v.visit_kind = 'sr_call' AND v.completed AND v.entry_source = 'device' AND v.route_id IS NOT NULL
),
ca AS NOT MATERIALIZED (
  SELECT business_date, route_id, user_id, min(zone_id) AS zone_id, min(opened_at) AS first_call_at,
         round(min(dur_s))::int AS min_call_s, round(max(dur_s))::int AS max_call_s, round(avg(least(dur_s, 600))::numeric, 2) AS avg_call_s,
         (count(*) FILTER (WHERE dur_s < 60))::int AS calls_under_1_min,
         coalesce(bool_or(gap > interval '2 hours'), false) AS inactive_over_2h,
         (count(*) FILTER (WHERE outside_geo))::int AS outside_geo_calls
    FROM call GROUP BY business_date, route_id, user_id
),
mm AS NOT MATERIALIZED (
  SELECT m.business_date, m.route_id, m.user_id, m.zone_id, m.memo_client_uuid, m.captured_offline,
         (m.committed_at AT TIME ZONE 'Asia/Dhaka')::time AS local_t,
         count(DISTINCT l.sku_id) FILTER (WHERE p.category_code = 'cigarette') AS cig_skus,
         coalesce(bool_or(p.category_code IN ('bidi', 'lighter', 'match')), false) AS has_blm
    FROM dw.v_memo m
    JOIN dw.v_memo_line l ON l.memo_client_uuid = m.memo_client_uuid AND l.business_date = m.business_date AND l.is_effective AND l.line_kind = 'sale' AND l.qty_base > 0
    JOIN dw.v_dim_product p ON p.sku_id = l.sku_id
    LEFT JOIN dw.v_dim_user cu ON cu.user_id = m.user_id
    LEFT JOIN LATERAL (SELECT x.role FROM dw.v_dim_user_history x WHERE x.user_id = m.user_id
                          AND (x.valid_from IS NULL OR x.valid_from <= m.business_date) AND (x.valid_to IS NULL OR x.valid_to > m.business_date) LIMIT 1) uh ON true
   WHERE coalesce(uh.role, cu.role) = 'SR'
     AND m.is_effective AND m.entry_source = 'device' AND m.route_id IS NOT NULL
   GROUP BY m.business_date, m.route_id, m.user_id, m.zone_id, m.memo_client_uuid, m.captured_offline, m.committed_at
),
ma AS NOT MATERIALIZED (
  SELECT business_date, route_id, user_id, min(zone_id) AS zone_id, count(*)::int AS successful_calls,
         (count(*) FILTER (WHERE cig_skus = 1))::int AS memo_1_sku_cigarette, (count(*) FILTER (WHERE cig_skus = 2))::int AS memo_2_sku_cigarette,
         (count(*) FILTER (WHERE NOT has_blm))::int AS memo_no_blm, (count(*) FILTER (WHERE captured_offline))::int AS memo_no_internet,
         (count(*) FILTER (WHERE local_t >= time '09:00' AND local_t < time '11:00'))::int AS memo_9_11,
         (count(*) FILTER (WHERE local_t >= time '11:00' AND local_t < time '13:00'))::int AS memo_11_13,
         (count(*) FILTER (WHERE local_t >= time '13:00' AND local_t < time '15:00'))::int AS memo_13_15,
         (count(*) FILTER (WHERE local_t >= time '15:00' AND local_t < time '17:00'))::int AS memo_15_17
    FROM mm GROUP BY business_date, route_id, user_id
),
-- One row per key: the calls half and the memos half of the same (date, route, SR), each present at most once.
k AS NOT MATERIALIZED (
  SELECT u.business_date, u.route_id, u.user_id,
         coalesce(min(u.zone_id) FILTER (WHERE u.half = 1), min(u.zone_id) FILTER (WHERE u.half = 2)) AS zone_id,
         min(u.first_call_at) AS first_call_at, min(u.min_call_s) AS min_call_s, max(u.max_call_s) AS max_call_s, max(u.avg_call_s) AS avg_call_s,
         max(u.calls_under_1_min) AS calls_under_1_min, bool_or(u.inactive_over_2h) AS inactive_over_2h, max(u.outside_geo_calls) AS outside_geo_calls,
         max(u.successful_calls) AS successful_calls, max(u.memo_1_sku_cigarette) AS memo_1_sku_cigarette, max(u.memo_2_sku_cigarette) AS memo_2_sku_cigarette,
         max(u.memo_no_blm) AS memo_no_blm, max(u.memo_no_internet) AS memo_no_internet,
         max(u.memo_9_11) AS memo_9_11, max(u.memo_11_13) AS memo_11_13, max(u.memo_13_15) AS memo_13_15, max(u.memo_15_17) AS memo_15_17
    FROM (
      SELECT 1 AS half, ca.business_date, ca.route_id, ca.user_id, ca.zone_id,
             ca.first_call_at, ca.min_call_s, ca.max_call_s, ca.avg_call_s, ca.calls_under_1_min, ca.inactive_over_2h, ca.outside_geo_calls,
             NULL::int AS successful_calls, NULL::int AS memo_1_sku_cigarette, NULL::int AS memo_2_sku_cigarette, NULL::int AS memo_no_blm, NULL::int AS memo_no_internet,
             NULL::int AS memo_9_11, NULL::int AS memo_11_13, NULL::int AS memo_13_15, NULL::int AS memo_15_17
        FROM ca
      UNION ALL
      SELECT 2 AS half, ma.business_date, ma.route_id, ma.user_id, ma.zone_id,
             NULL::timestamptz, NULL::int, NULL::int, NULL::numeric, NULL::int, NULL::boolean, NULL::int,
             ma.successful_calls, ma.memo_1_sku_cigarette, ma.memo_2_sku_cigarette, ma.memo_no_blm, ma.memo_no_internet,
             ma.memo_9_11, ma.memo_11_13, ma.memo_13_15, ma.memo_15_17
        FROM ma
    ) u
   GROUP BY u.business_date, u.route_id, u.user_id
)
SELECT k.business_date, k.route_id, k.zone_id, k.user_id,
       coalesce(att.check_in_at, rd.logged_in_at) AS service_start_at, k.first_call_at, k.min_call_s, k.max_call_s, k.avg_call_s,
       coalesce(k.successful_calls, 0) AS successful_calls, coalesce(k.memo_1_sku_cigarette, 0) AS memo_1_sku_cigarette, coalesce(k.memo_2_sku_cigarette, 0) AS memo_2_sku_cigarette,
       coalesce(k.memo_no_blm, 0) AS memo_no_blm, coalesce(k.memo_no_internet, 0) AS memo_no_internet, coalesce(k.calls_under_1_min, 0) AS calls_under_1_min,
       coalesce(k.memo_9_11, 0) AS memo_9_11, coalesce(k.memo_11_13, 0) AS memo_11_13, coalesce(k.memo_13_15, 0) AS memo_13_15, coalesce(k.memo_15_17, 0) AS memo_15_17,
       coalesce(k.inactive_over_2h, false) AS inactive_over_2h, coalesce(k.outside_geo_calls, 0) AS outside_geo_calls,
       g.data_origin, true AS is_effective
  FROM k
  LEFT JOIN dw.v_attendance att ON att.business_date = k.business_date AND att.user_id = k.user_id
  LEFT JOIN dw.v_route_day rd ON rd.business_date = k.business_date AND rd.route_id = k.route_id
  JOIN dw.v_dim_geo g ON g.route_id = k.route_id;
