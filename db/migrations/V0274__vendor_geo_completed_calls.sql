-- V0274 Geo figures count COMPLETED calls only (D-OWNER-FOLLOW-APSIS-01; vendor logic docs 01/13, reconcile rows 33, 67, 69, 70).
-- Vendor rule: only completed calls count (a zero-memo call is completed, an abandoned or not-reached one is not); Geo Fencing Total Calls is every completed
-- call in scope; geo % = completed calls inside the fence / completed calls.
-- 1. dw.agg_daily_zone gets completed_calls and completed_geo_valid_calls (the route-day pair existed since V0099); the zone rollup fills them; set-based backfill
--    here from dw.agg_daily_route (the route-day pair, already stored) so no day needs a rebuild for the new columns.
-- 2. dw.v_daily_sr and dw.v_geo_integrity: geo_valid_visits and geo_valid_pct now count completed calls inside the fence
--    (dw.fact_visit.within_fence = coalesce(server, device)); visits and server_in_range keep their meaning (server_in_range is the integrity figure).
-- Columns and types of every view are unchanged (CREATE OR REPLACE), so the column table of contract 1.14 holds; the meaning change is announced as 1.15.
SET lock_timeout = '5s';

ALTER TABLE dw.agg_daily_zone ADD COLUMN IF NOT EXISTS completed_calls int NOT NULL DEFAULT 0;
ALTER TABLE dw.agg_daily_zone ADD COLUMN IF NOT EXISTS completed_geo_valid_calls int NOT NULL DEFAULT 0;
COMMENT ON COLUMN dw.agg_daily_zone.completed_calls IS 'SR calls of the zone-day closed with an outcome other than abandoned or not_reached, with or without a memo, on every route of the zone (Geo Fencing Total Calls; V0274).';
COMMENT ON COLUMN dw.agg_daily_zone.completed_geo_valid_calls IS 'Completed calls of the zone-day whose server verdict, else device verdict, is in_range (Geo Validation; V0274).';

UPDATE dw.agg_daily_zone z SET completed_calls = s.c, completed_geo_valid_calls = s.g
  FROM (SELECT business_date, zone_id, sum(completed_calls)::int AS c, sum(completed_geo_valid_calls)::int AS g FROM dw.agg_daily_route GROUP BY 1, 2) s
 WHERE s.business_date = z.business_date AND s.zone_id = z.zone_id AND (z.completed_calls, z.completed_geo_valid_calls) IS DISTINCT FROM (s.c, s.g);

CREATE OR REPLACE VIEW dw.v_daily_sr AS
 SELECT business_date,
    user_id,
    array_agg(DISTINCT route_id) FILTER (WHERE k = 'v'::text AND route_id IS NOT NULL) AS route_ids,
    count(*) FILTER (WHERE k = 'v'::text) AS visits,
    count(DISTINCT outlet_id) FILTER (WHERE k = 'v'::text AND reached) AS visited_outlets,
    count(DISTINCT outlet_id) FILTER (WHERE k = 'm'::text) AS successful_calls,
    count(*) FILTER (WHERE k = 'v'::text AND completed AND within_fence) AS geo_valid_visits,
    dw.pct(count(*) FILTER (WHERE k = 'v'::text AND completed AND within_fence)::numeric, count(*) FILTER (WHERE k = 'v'::text AND completed)::numeric) AS geo_valid_pct,
    count(*) FILTER (WHERE k = 'v'::text AND geo_action = 'force_sale'::text) AS force_sale_visits,
    count(*) FILTER (WHERE k = 'v'::text AND is_mock) AS mock_visits,
    count(*) FILTER (WHERE k = 'm'::text) AS active_memo_count,
    COALESCE(sum(gross_mtk), 0::numeric)::bigint AS gross_mtk,
    COALESCE(sum(net_mtk), 0::numeric)::bigint AS net_mtk,
    COALESCE(sum(due_mtk), 0::numeric)::bigint AS due_mtk,
    count(*) FILTER (WHERE k = 'm'::text AND captured_offline) AS memos_captured_offline,
    min(at) FILTER (WHERE k = 'v'::text) AS first_visit_at,
    max(end_at) FILTER (WHERE k = 'v'::text) AS last_visit_end_at,
    count(*) FILTER (WHERE k = 'm'::text AND entry_source = 'manual'::text) AS memos_entered_manually,
    max(data_origin) AS data_origin,
    true AS is_effective
   FROM ( SELECT 'v'::text AS k,
            fact_visit.business_date,
            fact_visit.user_id,
            fact_visit.route_id,
            fact_visit.outlet_id,
            fact_visit.outcome_code IS DISTINCT FROM 'abandoned'::text AND fact_visit.call_declined IS NOT TRUE AS reached,
            coalesce(fact_visit.completed, false) AS completed,
            coalesce(fact_visit.within_fence, false) AS within_fence,
            fact_visit.geo_action,
            fact_visit.is_mock,
            NULL::bigint AS gross_mtk,
            NULL::bigint AS net_mtk,
            NULL::bigint AS due_mtk,
            NULL::boolean AS captured_offline,
            fact_visit.opened_at AS at,
            COALESCE(fact_visit.ended_at, fact_visit.opened_at) AS end_at,
            fact_visit.entry_source,
            fact_visit.data_origin
           FROM dw.fact_visit
          WHERE NOT fact_visit.voided AND fact_visit.visit_kind = 'sr_call'::text
        UNION ALL
         SELECT 'm'::text AS text,
            fact_memo.business_date,
            fact_memo.user_id,
            fact_memo.route_id,
            fact_memo.outlet_id,
            NULL::boolean AS bool,
            NULL::boolean AS completed,
            NULL::boolean AS within_fence,
            NULL::text AS text,
            NULL::boolean AS bool,
            fact_memo.gross_mtk,
            fact_memo.net_mtk,
            fact_memo.due_mtk,
            fact_memo.captured_offline,
            NULL::timestamp with time zone AS timestamptz,
            NULL::timestamp with time zone AS timestamptz,
            fact_memo.entry_source,
            fact_memo.data_origin
           FROM dw.fact_memo
          WHERE fact_memo.status = 'active'::text AND fact_memo.line_count > 0) x
  GROUP BY business_date, user_id;

CREATE OR REPLACE VIEW dw.v_geo_integrity AS
 SELECT business_date,
    user_id,
    count(*) FILTER (WHERE k = 'v'::text) AS visits,
    count(*) FILTER (WHERE k = 'v'::text AND server_verdict = 'in_range'::text) AS server_in_range,
    dw.pct(count(*) FILTER (WHERE k = 'v'::text AND completed AND within_fence)::numeric, count(*) FILTER (WHERE k = 'v'::text AND completed)::numeric) AS geo_valid_pct,
    count(*) FILTER (WHERE k = 'v'::text AND server_verdict = 'out_of_range'::text) AS server_out_of_range,
    count(*) FILTER (WHERE k = 'v'::text AND device_verdict = 'no_fix'::text) AS no_fix,
    count(*) FILTER (WHERE k = 'v'::text AND device_verdict = 'accuracy_too_low'::text) AS accuracy_too_low,
    count(*) FILTER (WHERE k = 'v'::text AND (device_verdict = 'mocked'::text OR is_mock)) AS mocked_visits,
    count(*) FILTER (WHERE k = 'v'::text AND geo_action = 'force_sale'::text) AS force_sale_visits,
    count(*) FILTER (WHERE k = 'v'::text AND geo_action = 'blocked'::text) AS blocked_visits,
    count(*) FILTER (WHERE k = 'v'::text AND server_verdict IS NOT NULL AND server_verdict <> device_verdict) AS device_server_mismatch,
    count(*) FILTER (WHERE k = 'f'::text) AS fixes,
    count(*) FILTER (WHERE k = 'f'::text AND is_mock) AS mock_fixes,
    round(avg(accuracy_m)::numeric, 1) AS avg_accuracy_m,
    max(data_origin) AS data_origin,
    true AS is_effective
   FROM ( SELECT 'v'::text AS k,
            fact_visit.business_date,
            fact_visit.user_id,
            fact_visit.server_verdict,
            fact_visit.device_verdict,
            fact_visit.geo_action,
            fact_visit.is_mock,
            coalesce(fact_visit.completed, false) AS completed,
            coalesce(fact_visit.within_fence, false) AS within_fence,
            NULL::double precision AS accuracy_m,
            fact_visit.data_origin
           FROM dw.fact_visit
          WHERE NOT fact_visit.voided
        UNION ALL
         SELECT 'f'::text AS text,
            fact_geo_fix.business_date,
            fact_geo_fix.user_id,
            NULL::text AS text,
            NULL::text AS text,
            NULL::text AS text,
            fact_geo_fix.is_mock,
            NULL::boolean AS completed,
            NULL::boolean AS within_fence,
            fact_geo_fix.accuracy_m,
            fact_geo_fix.data_origin
           FROM dw.fact_geo_fix) x
  GROUP BY business_date, user_id;

COMMENT ON COLUMN dw.v_daily_sr.geo_valid_visits IS 'Completed SR calls of the day whose server verdict, else device verdict, is in_range (V0274; vendor rule: only completed calls count).';
COMMENT ON COLUMN dw.v_daily_sr.geo_valid_pct IS 'geo_valid_visits / completed SR calls x 100 (V0274); null when the SR completed no call.';
COMMENT ON COLUMN dw.v_geo_integrity.geo_valid_pct IS 'Completed calls inside the fence (server verdict, else device verdict) / completed calls x 100 (V0274). server_in_range stays the server-verdict-only integrity count.';

CREATE OR REPLACE FUNCTION dw.view_contract_version() RETURNS text
LANGUAGE sql IMMUTABLE
AS $$ SELECT '1.15' $$;
