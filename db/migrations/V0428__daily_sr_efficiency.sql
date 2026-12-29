-- V0428 the figures of the SR Efficiency sheets per route, SR and day (D-SR-EFF-DAY-01). The view dw.v_sr_efficiency_day works them out from every visit, memo and memo line of the
-- period each time it is read: with a month of the whole country the thirteen sheets could not be opened. The projector now keeps one row per route-day and SR, written with the other
-- report tables of the route-day (Aggregator.rebuildRouteDay); the reports read this table. The view stays for the BI readers and is the definition the rows are compared with
-- (SrAirReportsTest).
SET lock_timeout = '5s';

CREATE TABLE dw.agg_daily_sr_efficiency (
  business_date        date NOT NULL,
  route_id             bigint NOT NULL,
  user_id              bigint NOT NULL,
  first_call_at        timestamptz,
  min_call_s           int,
  max_call_s           int,
  avg_call_s           numeric(12, 2),
  calls_under_1_min    int NOT NULL DEFAULT 0,
  inactive_over_2h     boolean NOT NULL DEFAULT false,
  outside_geo_calls    int NOT NULL DEFAULT 0,
  successful_calls     int NOT NULL DEFAULT 0,
  memo_1_sku_cigarette int NOT NULL DEFAULT 0,
  memo_2_sku_cigarette int NOT NULL DEFAULT 0,
  memo_no_blm          int NOT NULL DEFAULT 0,
  memo_no_internet     int NOT NULL DEFAULT 0,
  memo_9_11            int NOT NULL DEFAULT 0,
  memo_11_13           int NOT NULL DEFAULT 0,
  memo_13_15           int NOT NULL DEFAULT 0,
  memo_15_17           int NOT NULL DEFAULT 0,
  last_event_id        bigint NOT NULL DEFAULT 0,
  updated_at           timestamptz NOT NULL DEFAULT now(),
  data_origin          app.data_origin,
  PRIMARY KEY (business_date, route_id, user_id)
);

COMMENT ON TABLE dw.agg_daily_sr_efficiency IS 'SR Efficiency figures per route, SR and business date: call times, call lengths and memo mix of the SR''s own calls from the phone (the rules of dw.v_sr_efficiency_day). Read by the SR Efficiency sheets.
owner: worker | capture: SERVER | retention: event_fact | pii: none';
COMMENT ON COLUMN dw.agg_daily_sr_efficiency.business_date IS 'Asia/Dhaka business date of the calls and memos.';
COMMENT ON COLUMN dw.agg_daily_sr_efficiency.route_id IS 'Route (app.route) the calls and memos were made on.';
COMMENT ON COLUMN dw.agg_daily_sr_efficiency.user_id IS 'The SR (app.app_user); users who were not SR on that date have no row.';
COMMENT ON COLUMN dw.agg_daily_sr_efficiency.first_call_at IS 'Start of the first completed call.';
COMMENT ON COLUMN dw.agg_daily_sr_efficiency.min_call_s IS 'Shortest completed call, seconds.';
COMMENT ON COLUMN dw.agg_daily_sr_efficiency.max_call_s IS 'Longest completed call, seconds.';
COMMENT ON COLUMN dw.agg_daily_sr_efficiency.avg_call_s IS 'Average length of the completed calls in seconds, each call counted with at most 10 minutes.';
COMMENT ON COLUMN dw.agg_daily_sr_efficiency.calls_under_1_min IS 'Completed calls shorter than one minute.';
COMMENT ON COLUMN dw.agg_daily_sr_efficiency.inactive_over_2h IS 'More than two hours passed between the end of a call and the start of the next.';
COMMENT ON COLUMN dw.agg_daily_sr_efficiency.outside_geo_calls IS 'Completed calls made by force sale, outside the outlet''s fence.';
COMMENT ON COLUMN dw.agg_daily_sr_efficiency.successful_calls IS 'Active memos with a sold quantity.';
COMMENT ON COLUMN dw.agg_daily_sr_efficiency.memo_1_sku_cigarette IS 'Of these, memos with exactly one cigarette SKU.';
COMMENT ON COLUMN dw.agg_daily_sr_efficiency.memo_2_sku_cigarette IS 'Of these, memos with exactly two cigarette SKUs.';
COMMENT ON COLUMN dw.agg_daily_sr_efficiency.memo_no_blm IS 'Of these, memos without bidi, lighter or match.';
COMMENT ON COLUMN dw.agg_daily_sr_efficiency.memo_no_internet IS 'Of these, memos captured while the phone was offline.';
COMMENT ON COLUMN dw.agg_daily_sr_efficiency.memo_9_11 IS 'Of these, memos committed from 09:00 up to 11:00 Dhaka time.';
COMMENT ON COLUMN dw.agg_daily_sr_efficiency.memo_11_13 IS 'Of these, memos committed from 11:00 up to 13:00 Dhaka time.';
COMMENT ON COLUMN dw.agg_daily_sr_efficiency.memo_13_15 IS 'Of these, memos committed from 13:00 up to 15:00 Dhaka time.';
COMMENT ON COLUMN dw.agg_daily_sr_efficiency.memo_15_17 IS 'Of these, memos committed from 15:00 up to 17:00 Dhaka time.';
COMMENT ON COLUMN dw.agg_daily_sr_efficiency.last_event_id IS 'Domain event id the projection last applied (watermark).';
COMMENT ON COLUMN dw.agg_daily_sr_efficiency.updated_at IS 'UTC time the row was last rebuilt.';
COMMENT ON COLUMN dw.agg_daily_sr_efficiency.data_origin IS 'Origin (production, pilot, test, seed) of the route-day (dw.agg_daily_route), copied when the row is built.';

-- The days that are already there, one date at a time: the planner then reads one day of each fact instead of the whole history.
DO $do$
DECLARE
  day date;
BEGIN
  FOR day IN SELECT DISTINCT business_date FROM dw.agg_daily_route WHERE active_memo_count > 0 OR completed_calls > 0 ORDER BY 1 LOOP
    EXECUTE $q$
      WITH who AS (SELECT user_id FROM dw.fact_visit WHERE business_date = $1 UNION SELECT user_id FROM dw.fact_memo WHERE business_date = $1),
      sr AS MATERIALIZED (SELECT w.user_id FROM who w JOIN app.app_user u ON u.id = w.user_id
               LEFT JOIN LATERAL (SELECT x.role FROM app.user_history x WHERE x.user_id = w.user_id AND (x.valid_from IS NULL OR x.valid_from <= $1) AND (x.valid_to IS NULL OR x.valid_to > $1) LIMIT 1) uh ON true
              WHERE coalesce(uh.role, u.role) = 'SR'),
      call AS (SELECT v.route_id, v.user_id, v.opened_at, CASE WHEN v.ended_at >= v.opened_at THEN extract(epoch FROM v.ended_at - v.opened_at) END AS dur_s, v.geo_action = 'force_sale' AS outside_geo,
                      v.opened_at - max(coalesce(v.ended_at, v.opened_at)) OVER (PARTITION BY v.route_id, v.user_id ORDER BY v.opened_at, v.visit_client_uuid ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING) AS gap
                 FROM dw.fact_visit v JOIN sr ON sr.user_id = v.user_id
                WHERE v.business_date = $1 AND NOT v.voided AND v.visit_kind = 'sr_call' AND v.completed AND v.entry_source = 'device'),
      ca AS (SELECT route_id, user_id, min(opened_at) AS first_call_at, round(min(dur_s))::int AS min_call_s, round(max(dur_s))::int AS max_call_s, round(avg(least(dur_s, 600))::numeric, 2) AS avg_call_s,
                    count(*) FILTER (WHERE dur_s < 60) AS u1, coalesce(bool_or(gap > interval '2 hours'), false) AS idle, count(*) FILTER (WHERE outside_geo) AS geo
               FROM call GROUP BY route_id, user_id),
      mm AS (SELECT m.route_id, m.user_id, m.memo_client_uuid, m.captured_offline, (m.committed_at AT TIME ZONE 'Asia/Dhaka')::time AS t,
                    count(DISTINCT l.sku_id) FILTER (WHERE s.category_code = 'cigarette') AS cig, coalesce(bool_or(s.category_code IN ('bidi', 'lighter', 'match')), false) AS blm
               FROM dw.fact_memo m JOIN sr ON sr.user_id = m.user_id
               JOIN dw.fact_memo_line l ON l.memo_client_uuid = m.memo_client_uuid AND l.business_date = m.business_date AND l.business_date = $1 AND NOT l.voided AND l.line_kind = 'sale' AND l.qty_base > 0
               JOIN app.sku s ON s.id = l.sku_id
              WHERE m.business_date = $1 AND m.status = 'active' AND m.line_count > 0 AND m.entry_source = 'device'
              GROUP BY m.route_id, m.user_id, m.memo_client_uuid, m.captured_offline, m.committed_at),
      ma AS (SELECT route_id, user_id, count(*) AS n, count(*) FILTER (WHERE cig = 1) AS c1, count(*) FILTER (WHERE cig = 2) AS c2, count(*) FILTER (WHERE NOT blm) AS nb, count(*) FILTER (WHERE captured_offline) AS off,
                    count(*) FILTER (WHERE t >= time '09:00' AND t < time '11:00') AS h9, count(*) FILTER (WHERE t >= time '11:00' AND t < time '13:00') AS h11,
                    count(*) FILTER (WHERE t >= time '13:00' AND t < time '15:00') AS h13, count(*) FILTER (WHERE t >= time '15:00' AND t < time '17:00') AS h15
               FROM mm GROUP BY route_id, user_id)
      INSERT INTO dw.agg_daily_sr_efficiency (business_date, route_id, user_id, first_call_at, min_call_s, max_call_s, avg_call_s, calls_under_1_min, inactive_over_2h, outside_geo_calls,
             successful_calls, memo_1_sku_cigarette, memo_2_sku_cigarette, memo_no_blm, memo_no_internet, memo_9_11, memo_11_13, memo_13_15, memo_15_17, last_event_id, updated_at, data_origin)
      SELECT $1, k.route_id, k.user_id, k.first_call_at, k.min_call_s, k.max_call_s, k.avg_call_s, coalesce(k.u1, 0), coalesce(k.idle, false), coalesce(k.geo, 0),
             coalesce(k.n, 0), coalesce(k.c1, 0), coalesce(k.c2, 0), coalesce(k.nb, 0), coalesce(k.off, 0), coalesce(k.h9, 0), coalesce(k.h11, 0), coalesce(k.h13, 0), coalesce(k.h15, 0), 0, now(),
             coalesce(a.data_origin, 'production')
        FROM (SELECT * FROM ca FULL JOIN ma USING (route_id, user_id)) k LEFT JOIN dw.agg_daily_route a ON a.business_date = $1 AND a.route_id = k.route_id
    $q$ USING day;
  END LOOP;
END $do$;

-- The rights of the new table, from the one map.
SELECT app.apply_db_role_grants();
