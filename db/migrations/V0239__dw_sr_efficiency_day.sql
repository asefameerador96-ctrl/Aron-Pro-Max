-- V0239 dw.v_sr_efficiency_day: the stable surface of the vendor "SR Efficiency" report (docs/reports/04-sr-efficiency.md, D-OWNER-GAPS-01, lane reports-sr, contract 1.43.0).
-- One row per business date, route and SR (the user of the completed SR calls and of the active device memos of that route-day): the Raw Data sheet of the vendor workbook.
-- Every figure is read from stable dw views (v_visit, v_memo, v_memo_line, v_dim_product, v_attendance, v_route_day, v_dim_geo), so the report and any later reader share ONE definition:
--   calls    = SR calls (visit_kind sr_call) that are completed, not voided and keyed on the phone (entry_source device); Web Entry never counts (spec: the likely reason the total is below report 07);
--   duration = ended_at - opened_at of a call; a negative duration (ended before opened) is left out of min, max, average and the under-one-minute count;
--   average  = AVG(LEAST(duration, 600 s)): each call capped at ten minutes before averaging;
--   role     = the user's role AS WAS on the business date (dw.v_dim_user_history, valid_from <= date < valid_to; the current role only when there is no history), applied to BOTH halves (D-REPORTS-ASWAS-01), so a promoted or demoted user's past rows keep their calls and memos together;
--   memos    = active device memos of users with role SR (an AMO sells inside the Control Call, visit_kind amo_control_call, and is not an SR of this report) with at least one non-voided SALE line of quantity above 0 (free, promo and DRP lines do not make a successful call);
--   one-SKU / two-SKU cigarette memos count distinct cigarette SKUs of the memo; no-BLM memos have no bidi, lighter or match SKU;
--   windows  = the memo's own commit time (the phone's) in Asia/Dhaka local time: [09,11), [11,13), [13,15), [15,17); a memo before 09:00 or from 17:00 is in none;
--   inactive = a gap above two hours between a call's start and the latest end of the calls before it;
--   outside geo = calls with geo_action force_sale (completed outside the radius);
--   service start = the SR's check-in of the day, else the route's first day_open.
-- forward-only; a VIEW only, no table, no data change. dw.view_contract_version() 1.12 -> 1.13 (additive view).
SET lock_timeout = '5s';

CREATE VIEW dw.v_sr_efficiency_day AS
WITH call AS (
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
ca AS (
  SELECT business_date, route_id, user_id, min(zone_id) AS zone_id, min(opened_at) AS first_call_at,
         round(min(dur_s))::int AS min_call_s, round(max(dur_s))::int AS max_call_s, round(avg(least(dur_s, 600))::numeric, 2) AS avg_call_s,
         (count(*) FILTER (WHERE dur_s < 60))::int AS calls_under_1_min,
         coalesce(bool_or(gap > interval '2 hours'), false) AS inactive_over_2h,
         (count(*) FILTER (WHERE outside_geo))::int AS outside_geo_calls
    FROM call GROUP BY business_date, route_id, user_id
),
mm AS (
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
ma AS (
  SELECT business_date, route_id, user_id, min(zone_id) AS zone_id, count(*)::int AS successful_calls,
         (count(*) FILTER (WHERE cig_skus = 1))::int AS memo_1_sku_cigarette, (count(*) FILTER (WHERE cig_skus = 2))::int AS memo_2_sku_cigarette,
         (count(*) FILTER (WHERE NOT has_blm))::int AS memo_no_blm, (count(*) FILTER (WHERE captured_offline))::int AS memo_no_internet,
         (count(*) FILTER (WHERE local_t >= time '09:00' AND local_t < time '11:00'))::int AS memo_9_11,
         (count(*) FILTER (WHERE local_t >= time '11:00' AND local_t < time '13:00'))::int AS memo_11_13,
         (count(*) FILTER (WHERE local_t >= time '13:00' AND local_t < time '15:00'))::int AS memo_13_15,
         (count(*) FILTER (WHERE local_t >= time '15:00' AND local_t < time '17:00'))::int AS memo_15_17
    FROM mm GROUP BY business_date, route_id, user_id
)
SELECT k.business_date, k.route_id, coalesce(ca.zone_id, ma.zone_id) AS zone_id, k.user_id,
       coalesce(att.check_in_at, rd.logged_in_at) AS service_start_at, ca.first_call_at, ca.min_call_s, ca.max_call_s, ca.avg_call_s,
       coalesce(ma.successful_calls, 0) AS successful_calls, coalesce(ma.memo_1_sku_cigarette, 0) AS memo_1_sku_cigarette, coalesce(ma.memo_2_sku_cigarette, 0) AS memo_2_sku_cigarette,
       coalesce(ma.memo_no_blm, 0) AS memo_no_blm, coalesce(ma.memo_no_internet, 0) AS memo_no_internet, coalesce(ca.calls_under_1_min, 0) AS calls_under_1_min,
       coalesce(ma.memo_9_11, 0) AS memo_9_11, coalesce(ma.memo_11_13, 0) AS memo_11_13, coalesce(ma.memo_13_15, 0) AS memo_13_15, coalesce(ma.memo_15_17, 0) AS memo_15_17,
       coalesce(ca.inactive_over_2h, false) AS inactive_over_2h, coalesce(ca.outside_geo_calls, 0) AS outside_geo_calls,
       g.data_origin, true AS is_effective
  FROM (SELECT business_date, route_id, user_id FROM ca UNION SELECT business_date, route_id, user_id FROM ma) k
  LEFT JOIN ca ON ca.business_date = k.business_date AND ca.route_id = k.route_id AND ca.user_id = k.user_id
  LEFT JOIN ma ON ma.business_date = k.business_date AND ma.route_id = k.route_id AND ma.user_id = k.user_id
  LEFT JOIN dw.v_attendance att ON att.business_date = k.business_date AND att.user_id = k.user_id
  LEFT JOIN dw.v_route_day rd ON rd.business_date = k.business_date AND rd.route_id = k.route_id
  JOIN dw.v_dim_geo g ON g.route_id = k.route_id;

COMMENT ON VIEW dw.v_sr_efficiency_day IS 'Stable view: one row per business date, route and SR with the day''s call and memo behaviour measures of the SR Efficiency (AIR) report: first call, call durations (average capped at 10 minutes), one-SKU, two-SKU and no-BLM memos, offline memos, calls under a minute, memos per two-hour window, a gap above two hours and calls outside the geo-fence. Completed SR calls and active device memos of SR users only (AMO and TSO memos are never in it); Web Entry is never in it.
owner: worker | capture: SERVER | retention: event_fact | pii: none';
COMMENT ON COLUMN dw.v_sr_efficiency_day.business_date IS 'Asia/Dhaka business date of the route-day.';
COMMENT ON COLUMN dw.v_sr_efficiency_day.route_id IS 'Route (app.route) the SR worked that day.';
COMMENT ON COLUMN dw.v_sr_efficiency_day.zone_id IS 'Zone of the calls or memos at capture; the report places the route as it was on the date.';
COMMENT ON COLUMN dw.v_sr_efficiency_day.user_id IS 'The SR (app.app_user) who made the calls or memos; names are resolved by the API, not in dw.';
COMMENT ON COLUMN dw.v_sr_efficiency_day.service_start_at IS 'UTC time the SR started the day in the app: the day''s check-in, else the route''s first day_open; null when neither exists.';
COMMENT ON COLUMN dw.v_sr_efficiency_day.first_call_at IS 'UTC time the first completed SR call of the day was opened; null when the SR has memos but no completed call row.';
COMMENT ON COLUMN dw.v_sr_efficiency_day.min_call_s IS 'Shortest call of the day in seconds (opened to ended; a negative duration is left out).';
COMMENT ON COLUMN dw.v_sr_efficiency_day.max_call_s IS 'Longest call of the day in seconds (actual, not capped).';
COMMENT ON COLUMN dw.v_sr_efficiency_day.avg_call_s IS 'Average call length in seconds with each call capped at 600 s before averaging; null when no call has a valid duration.';
COMMENT ON COLUMN dw.v_sr_efficiency_day.successful_calls IS 'Active device memos of the route-day with a sale line of quantity above 0 (a call with a sale, any category).';
COMMENT ON COLUMN dw.v_sr_efficiency_day.memo_1_sku_cigarette IS 'Memos with exactly one distinct cigarette SKU.';
COMMENT ON COLUMN dw.v_sr_efficiency_day.memo_2_sku_cigarette IS 'Memos with exactly two distinct cigarette SKUs (information only, not in AIR).';
COMMENT ON COLUMN dw.v_sr_efficiency_day.memo_no_blm IS 'Memos with no bidi, lighter or match SKU (cigarette-only memos).';
COMMENT ON COLUMN dw.v_sr_efficiency_day.memo_no_internet IS 'Memos captured while the phone had no connection (information only, not in AIR).';
COMMENT ON COLUMN dw.v_sr_efficiency_day.calls_under_1_min IS 'Completed calls shorter than one minute (information only, not in AIR).';
COMMENT ON COLUMN dw.v_sr_efficiency_day.memo_9_11 IS 'Memos committed from 09:00 to before 11:00 Dhaka time.';
COMMENT ON COLUMN dw.v_sr_efficiency_day.memo_11_13 IS 'Memos committed from 11:00 to before 13:00 Dhaka time.';
COMMENT ON COLUMN dw.v_sr_efficiency_day.memo_13_15 IS 'Memos committed from 13:00 to before 15:00 Dhaka time.';
COMMENT ON COLUMN dw.v_sr_efficiency_day.memo_15_17 IS 'Memos committed from 15:00 to before 17:00 Dhaka time; memos before 09:00 or from 17:00 are in no window.';
COMMENT ON COLUMN dw.v_sr_efficiency_day.inactive_over_2h IS 'True when a call started more than two hours after the latest end of the calls before it.';
COMMENT ON COLUMN dw.v_sr_efficiency_day.outside_geo_calls IS 'Completed calls made outside the geo-fence radius (geo_action force_sale).';
COMMENT ON COLUMN dw.v_sr_efficiency_day.data_origin IS 'Origin of the route (production, pilot, test, seed): app.route.data_origin via dw.v_dim_geo.';
COMMENT ON COLUMN dw.v_sr_efficiency_day.is_effective IS 'Always true: the row is an aggregate built from effective calls and memos only.';

CREATE OR REPLACE FUNCTION dw.view_contract_version() RETURNS text
LANGUAGE sql IMMUTABLE
AS $$ SELECT '1.13' $$;

SELECT app.apply_db_role_grants();
