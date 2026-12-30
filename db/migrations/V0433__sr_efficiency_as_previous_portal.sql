-- V0433 SR Efficiency as the previous portal computes it (docs/reports/04, checked against a full month of its raw data):
-- 1. "inactive more than 2 hours" is Yes when at least one of the four two-hour windows (09-11, 11-13, 13-15, 15-17) has no memo. That is exact on every row checked; a gap between
--    two calls, the rule until now, agreed on two rows of three.
-- 2. The call lengths (shortest, longest, average, under one minute) are those of the calls that ended in a sale. A visit without a sale has no memo to complete, and is no call length there.
-- The view keeps its columns, types, comments and grants (CREATE OR REPLACE), so its contract version is unchanged. dw.agg_daily_sr_efficiency has the same rules in SrEfficiencyDay; the
-- worker rebuilds the days it touches, older test days are refreshed by the loader's `efficiency` phase. A view only: no table is read or changed.
SET lock_timeout = '5s';

CREATE OR REPLACE VIEW dw.v_sr_efficiency_day AS
WITH call AS NOT MATERIALIZED (
  SELECT v.business_date, v.route_id, v.user_id, v.zone_id, v.opened_at,
         CASE WHEN v.ended_at >= v.opened_at AND v.outcome_code = 'sold' THEN extract(epoch FROM v.ended_at - v.opened_at) END AS dur_s,
         (v.geo_action = 'force_sale') AS outside_geo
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
         max(u.calls_under_1_min) AS calls_under_1_min, max(u.outside_geo_calls) AS outside_geo_calls,
         max(u.successful_calls) AS successful_calls, max(u.memo_1_sku_cigarette) AS memo_1_sku_cigarette, max(u.memo_2_sku_cigarette) AS memo_2_sku_cigarette,
         max(u.memo_no_blm) AS memo_no_blm, max(u.memo_no_internet) AS memo_no_internet,
         max(u.memo_9_11) AS memo_9_11, max(u.memo_11_13) AS memo_11_13, max(u.memo_13_15) AS memo_13_15, max(u.memo_15_17) AS memo_15_17
    FROM (
      SELECT 1 AS half, ca.business_date, ca.route_id, ca.user_id, ca.zone_id,
             ca.first_call_at, ca.min_call_s, ca.max_call_s, ca.avg_call_s, ca.calls_under_1_min, ca.outside_geo_calls,
             NULL::int AS successful_calls, NULL::int AS memo_1_sku_cigarette, NULL::int AS memo_2_sku_cigarette, NULL::int AS memo_no_blm, NULL::int AS memo_no_internet,
             NULL::int AS memo_9_11, NULL::int AS memo_11_13, NULL::int AS memo_13_15, NULL::int AS memo_15_17
        FROM ca
      UNION ALL
      SELECT 2 AS half, ma.business_date, ma.route_id, ma.user_id, ma.zone_id,
             NULL::timestamptz, NULL::int, NULL::int, NULL::numeric, NULL::int, NULL::int,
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
       (coalesce(k.memo_9_11, 0) = 0 OR coalesce(k.memo_11_13, 0) = 0 OR coalesce(k.memo_13_15, 0) = 0 OR coalesce(k.memo_15_17, 0) = 0) AS inactive_over_2h, coalesce(k.outside_geo_calls, 0) AS outside_geo_calls,
       g.data_origin, true AS is_effective
  FROM k
  LEFT JOIN dw.v_attendance att ON att.business_date = k.business_date AND att.user_id = k.user_id
  LEFT JOIN dw.v_route_day rd ON rd.business_date = k.business_date AND rd.route_id = k.route_id
  JOIN dw.v_dim_geo g ON g.route_id = k.route_id;

COMMENT ON COLUMN dw.v_sr_efficiency_day.min_call_s IS 'Shortest call with a sale of the day in seconds (opened to ended; a negative length is left out).';
COMMENT ON COLUMN dw.v_sr_efficiency_day.max_call_s IS 'Longest call with a sale of the day in seconds (actual, not capped).';
COMMENT ON COLUMN dw.v_sr_efficiency_day.avg_call_s IS 'Average length in seconds of the calls with a sale, each capped at 600 s before averaging.';
COMMENT ON COLUMN dw.v_sr_efficiency_day.calls_under_1_min IS 'Calls with a sale shorter than one minute (information only, not in AIR).';
COMMENT ON COLUMN dw.v_sr_efficiency_day.inactive_over_2h IS 'True when at least one of the windows 09-11, 11-13, 13-15 and 15-17 has no memo.';
