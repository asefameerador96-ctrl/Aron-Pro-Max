-- V0273 CPR, BSR, Target Outlet and Target Route count only normal SR routes (D-OWNER-FOLLOW-APSIS-01; vendor logic doc 07, reconcile row 41).
-- Vendor rule: only routes with route_type SR that are not manual count; dummy BR / Institutional routes and AMO routes are out. Until now only the
-- national cards filtered the route class; the target-route flag of dw.v_route_day and the zone rollup did not.
-- 1. dw.is_normal_sr_route_on(route, date): the route class and kind AS THEY WERE on the date (app.route_history), else the current dw.dim_geo row.
--    SECURITY DEFINER (reads app.route_history for the readers of the dw views, who hold no app grants), executable by the api, worker, web and bi roles only.
-- 2. dw.v_route_day.is_target_route = planned AND NOT exception_approved AND that function. Same columns and types (CREATE OR REPLACE keeps comments and grants).
-- The zone rollup (Aggregator.rebuildZoneDay) uses the same function, so the view, the rollup and the reports cannot disagree.
-- Contract version is announced by V0274 (1.15). Older days are rebuilt by the range rebuild (D-VENDOR-KPI-01); the Reconciler heals 7 days.
SET lock_timeout = '5s';

CREATE OR REPLACE FUNCTION dw.is_normal_sr_route_on(p_route bigint, p_date date) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, app, dw
AS $$
  SELECT coalesce(
    (SELECT h.route_class = 'normal' AND h.kind = 'sr' FROM app.route_history h
      WHERE h.route_id = p_route AND (h.valid_from IS NULL OR h.valid_from <= p_date) AND (h.valid_to IS NULL OR h.valid_to > p_date) LIMIT 1),
    (SELECT g.route_class = 'normal' AND g.route_kind = 'sr' FROM dw.dim_geo g WHERE g.route_id = p_route),
    false)
$$;
REVOKE ALL ON FUNCTION dw.is_normal_sr_route_on(bigint, date) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION dw.is_normal_sr_route_on(bigint, date) TO api_rw, worker_rw, web_ro, bi_reader;
COMMENT ON FUNCTION dw.is_normal_sr_route_on(bigint, date) IS 'True when the route was a normal (not manual, not dummy BR or Institutional) SR route on the business date: the vendor rule for Target Route, Target Outlet, CPR and BSR (V0273).';

CREATE OR REPLACE VIEW dw.v_route_day AS
SELECT a.business_date, a.route_id, a.zone_id,
       a.planned, a.exception_approved, (a.planned AND NOT a.exception_approved AND dw.is_normal_sr_route_on(a.route_id, a.business_date)) AS is_target_route,
       a.day_state, a.downloaded_at, a.logged_in_at, a.checked_in_at,
       (a.logged_in_at IS NOT NULL AND a.downloaded_at IS NOT NULL AND a.checked_in_at IS NOT NULL) AS successful_login,
       (a.day_state IN ('sales_submitted', 'final_submitted')
        AND a.logged_in_at IS NOT NULL AND a.downloaded_at IS NOT NULL AND a.checked_in_at IS NOT NULL) AS sales_submitted,
       a.sales_submitted_at, a.final_submitted_at,
       coalesce(z.final_submitted_at IS NOT NULL AND NOT z.auto_submitted, false) AS zone_final_submitted, z.final_submitted_at AS zone_final_submitted_at,
       coalesce(z.auto_submitted, false) AS zone_auto_submitted,
       a.first_sale_at, a.last_sale_at,
       a.target_outlets, a.visited_outlets, a.successful_calls, a.completed_calls, a.completed_geo_valid_calls,
       a.visits, a.geo_valid_visits, a.force_sale_visits, a.mock_visits, a.suspicious_visits,
       a.active_memo_count, a.gross_mtk, a.offer_discount_mtk, a.drp_discount_mtk, a.qc_deduction_mtk, a.net_mtk,
       a.paid_mtk, a.due_mtk, a.dues_collected_mtk, a.late_rows_after_final,
       coalesce(rd.late_rows_after_sales_submit, 0) AS late_rows_after_sales_submit,
       a.updated_at, a.data_origin, true AS is_effective
  FROM dw.agg_daily_route a
  LEFT JOIN dw.agg_daily_zone z ON z.business_date = a.business_date AND z.zone_id = a.zone_id
  LEFT JOIN app.route_day rd ON rd.route_id = a.route_id AND rd.business_date = a.business_date;

COMMENT ON COLUMN dw.v_route_day.is_target_route IS 'Planned, not excused and a normal SR route on the date (vendor rule, V0273): manual, dummy BR / Institutional and AMO routes are never target routes.';
