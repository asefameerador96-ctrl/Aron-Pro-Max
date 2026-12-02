-- V0218 Web Entry in the sales aggregates (lane web-entry-read, D-WEBENTRY-READ-01, owner D-OWNER-GAPS-01 item 4).
-- Rows of app.web_entry_route_day / app.web_entry_line (sales typed in the portal for routes without a phone: manual, BR, Institutional) were read by no
-- aggregate, dashboard, DSS or report, so those routes showed zero. This migration adds the ONE shared, stable place where the web figures and the overlap
-- rule are defined, so nothing can drift:
--   dw.v_route_day_sku_sales  one row per route, business date and SKU: the app figures, the web figures and the effective figures under the overlap rule;
--   dw.v_route_day_sales      one row per route and business date: the effective memo count, gross and net (derived from the view above);
--   dw.web_entry_overlap_rule() the setting cfg.web.entry_sales_overlap (global; default vendor_per_sku).
-- The Aggregator (route-day rebuild), the nightly Reconciler and every dashboard, DSS and report that reads dw.agg_* take their figures from these two views, never
-- from app.web_entry_* directly.
--
-- Overlap rule (setting cfg.web.entry_sales_overlap):
--   vendor_per_sku (default; the vendor's rule as reported by the structure read of the vendor dump, D-OWNER-GAPS-01): where a route-day has both app sales and a
--       live web entry, the web figure REPLACES the app figure PER SKU (a SKU the web entry does not list keeps its app figure).
--   app_wins (ours before this lane, D-40 / D-437): where the route-day has any active app memo the whole web entry is ignored (kept, flagged web_shadowed);
--       a route-day with no app memo takes the web figures.
-- Web figures: sold = issue minus return (base units); memos = the entered memo count of the SKU line; money = sold priced at the OUTLET price of the SKU on the
-- business date (app.sku_price; the entry carries no price and no outlet, so no other price type can be told; D-WEBENTRY-READ-01 item 3). A SKU with no outlet price
-- on the date gets money 0 and web_price_missing = true (never a guess). A web entry has no outlet, no memo number, no discount and no payment: only the route,
-- brand/segment/variant and zone figures include it; outlet-level, memo-level and per-SR figures cannot (docs: D-WEBENTRY-READ-01 item 6).
-- Forward-only; two views, one function, one config key; no table, no data change. dw.view_contract_version() 1.11 -> 1.12 (additive views).
SET lock_timeout = '5s';

INSERT INTO app.cfg_key (key, area, kind, value_type, default_value, bounds, bounds_rule, scope_levels, risk_class, risk_rule, effect, delivery, requires_ack, future_dated_only, editor_permission, description_en) VALUES
  ('cfg.web.entry_sales_overlap', 'web', 'S', 'enum', '"vendor_per_sku"'::jsonb, '{"enum": ["vendor_per_sku", "app_wins"]}'::jsonb, NULL, ARRAY['global']::text[], 2, NULL, 'B', 'server', false, false, 'cfg.edit.field',
   'Which figure counts when a route-day has both app sales and a web entry: vendor_per_sku (the web figure replaces the app figure per SKU; the vendor rule) or app_wins (the app memos win, the web entry is ignored while any app memo exists). Applied by the next rebuild or nightly reconcile.')
ON CONFLICT (key) DO NOTHING;

-- The setting as the views read it: the global value valid now, else the registry default, else vendor_per_sku; an unknown value reads as the default.
-- SECURITY DEFINER because the readers of dw.v_* (bi_reader, web_ro) have no grant on app.cfg_value.
CREATE FUNCTION dw.web_entry_overlap_rule() RETURNS text
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, app, pg_temp
AS $$
  SELECT CASE WHEN v.val IN ('vendor_per_sku', 'app_wins') THEN v.val ELSE 'vendor_per_sku' END
    FROM (SELECT coalesce(
            (SELECT x.value #>> '{}' FROM app.cfg_value x WHERE x.key = 'cfg.web.entry_sales_overlap' AND x.scope_type = 'global'
                AND x.effective_from <= now() AND (x.effective_to IS NULL OR x.effective_to > now()) ORDER BY x.effective_from DESC LIMIT 1),
            (SELECT k.default_value #>> '{}' FROM app.cfg_key k WHERE k.key = 'cfg.web.entry_sales_overlap'),
            'vendor_per_sku') AS val) v
$$;
COMMENT ON FUNCTION dw.web_entry_overlap_rule() IS 'V0218: the value of cfg.web.entry_sales_overlap now (vendor_per_sku or app_wins); the one place the web-entry overlap rule is read from.';

CREATE VIEW dw.v_route_day_sku_sales AS
WITH cfg AS (SELECT dw.web_entry_overlap_rule() AS ovl),
app_s AS (
  SELECT m.route_id, m.business_date, ml.sku_id,
         coalesce(sum(ml.qty_base) FILTER (WHERE ml.line_kind = 'sale'), 0)::bigint AS sold,
         coalesce(sum(ml.qty_base) FILTER (WHERE ml.line_kind <> 'sale'), 0)::bigint AS free,
         coalesce(sum(ml.gross_mtk) FILTER (WHERE ml.line_kind = 'sale'), 0)::bigint AS gross,
         count(DISTINCT m.client_uuid)::int AS memos
    FROM app.memo_line ml JOIN app.memo m ON m.client_uuid = ml.memo_client_uuid AND m.business_date = ml.business_date
   WHERE m.route_id IS NOT NULL AND m.status = 'active' AND m.line_count > 0 AND m.voided_at IS NULL AND ml.voided_at IS NULL
   GROUP BY m.route_id, m.business_date, ml.sku_id),
stock AS (
  SELECT sm.route_id, sm.business_date, sm.sku_id,
         coalesce(sum(sm.qty_base) FILTER (WHERE sm.kind = 'issue'), 0)::bigint AS issued,
         coalesce(sum(sm.qty_base) FILTER (WHERE sm.kind IN ('return', 'qc_return')), 0)::bigint AS ret
    FROM app.stock_movement sm
   WHERE sm.route_id IS NOT NULL AND sm.voided_at IS NULL
   GROUP BY sm.route_id, sm.business_date, sm.sku_id),
web AS (
  SELECT e.route_id, e.business_date, l.sku_id, l.issue_qty_base::bigint AS issued, l.return_qty_base::bigint AS ret,
         (l.issue_qty_base - l.return_qty_base)::bigint AS sold, l.memo_count::int AS memos,
         CASE WHEN pr.amount_mtk IS NULL THEN 0::bigint
              ELSE app.div_half_up((l.issue_qty_base - l.return_qty_base)::bigint * pr.amount_mtk, pr.per_base_qty::bigint) END AS gross,
         (pr.amount_mtk IS NULL) AS price_missing
    FROM app.web_entry_route_day e
    JOIN app.web_entry_line l ON l.entry_client_uuid = e.client_uuid
    LEFT JOIN LATERAL (SELECT p.amount_mtk, p.per_base_qty FROM app.sku_price p
                        WHERE p.sku_id = l.sku_id AND p.price_type = 'outlet' AND p.valid_from <= e.business_date
                          AND (p.valid_to IS NULL OR p.valid_to > e.business_date) LIMIT 1) pr ON true
   WHERE e.replaced_at IS NULL AND e.voided_at IS NULL AND l.voided_at IS NULL),
keys AS (
  SELECT route_id, business_date, sku_id FROM app_s
  UNION SELECT route_id, business_date, sku_id FROM stock
  UNION SELECT route_id, business_date, sku_id FROM web),
j AS (
  SELECT k.route_id, k.business_date, k.sku_id,
         a.sku_id AS a_sku, a.sold AS a_sold, a.free AS a_free, a.gross AS a_gross, a.memos AS a_memos,
         s.sku_id AS s_sku, s.issued AS s_issued, s.ret AS s_ret,
         w.sku_id AS w_sku, w.issued AS w_issued, w.ret AS w_ret, w.sold AS w_sold, w.memos AS w_memos, w.gross AS w_gross, w.price_missing AS w_price_missing,
         count(a.sku_id) OVER (PARTITION BY k.route_id, k.business_date) AS app_rows
    FROM keys k
    LEFT JOIN app_s a ON a.route_id = k.route_id AND a.business_date = k.business_date AND a.sku_id = k.sku_id
    LEFT JOIN stock s ON s.route_id = k.route_id AND s.business_date = k.business_date AND s.sku_id = k.sku_id
    LEFT JOIN web w ON w.route_id = k.route_id AND w.business_date = k.business_date AND w.sku_id = k.sku_id),
u AS (
  SELECT j.*, cfg.ovl, (j.w_sku IS NOT NULL AND (cfg.ovl = 'vendor_per_sku' OR j.app_rows = 0)) AS use_web
    FROM j CROSS JOIN cfg)
SELECT u.business_date, u.route_id, coalesce(app.route_zone_on(u.route_id, u.business_date), r.zone_id) AS zone_id, u.sku_id,
       coalesce(u.a_sold, 0)::bigint AS app_sold_qty_base, coalesce(u.a_free, 0)::bigint AS app_free_qty_base, coalesce(u.a_gross, 0)::bigint AS app_gross_mtk,
       coalesce(u.a_memos, 0)::int AS app_memo_count, coalesce(u.s_issued, 0)::bigint AS app_issued_qty_base, coalesce(u.s_ret, 0)::bigint AS app_returned_qty_base,
       u.w_issued AS web_issue_qty_base, u.w_ret AS web_return_qty_base, u.w_sold AS web_sold_qty_base, u.w_gross AS web_gross_mtk, u.w_memos AS web_memo_count,
       coalesce(u.w_price_missing, false) AS web_price_missing,
       u.ovl AS overlap_rule,
       CASE WHEN u.use_web AND u.a_sku IS NOT NULL THEN 'web_replaces_app' WHEN u.use_web THEN 'web' WHEN u.w_sku IS NOT NULL THEN 'web_shadowed' ELSE 'app' END AS source,
       (CASE WHEN u.use_web THEN u.w_sold ELSE coalesce(u.a_sold, 0) END)::bigint AS sold_qty_base,
       (CASE WHEN u.use_web THEN u.w_gross ELSE coalesce(u.a_gross, 0) END)::bigint AS gross_mtk,
       (CASE WHEN u.use_web THEN u.w_memos ELSE coalesce(u.a_memos, 0) END)::int AS memo_count,
       (CASE WHEN u.use_web THEN u.w_issued ELSE coalesce(u.s_issued, 0) END)::bigint AS issued_qty_base,
       (CASE WHEN u.use_web THEN u.w_ret ELSE coalesce(u.s_ret, 0) END)::bigint AS returned_qty_base,
       r.data_origin, true AS is_effective
  FROM u JOIN app.route r ON r.id = u.route_id;

CREATE VIEW dw.v_route_day_sales AS
WITH hdr AS (
  SELECT m.route_id, m.business_date, count(*)::int AS memos, coalesce(sum(m.gross_mtk), 0)::bigint AS gross, coalesce(sum(m.net_mtk), 0)::bigint AS net
    FROM app.memo m
   WHERE m.route_id IS NOT NULL AND m.status = 'active' AND m.line_count > 0 AND m.voided_at IS NULL
   GROUP BY m.route_id, m.business_date),
w AS (
  SELECT s.route_id, s.business_date,
         coalesce(sum(s.app_gross_mtk) FILTER (WHERE s.source = 'web_replaces_app'), 0)::bigint AS replaced_gross,
         coalesce(sum(s.web_gross_mtk) FILTER (WHERE s.source IN ('web', 'web_replaces_app')), 0)::bigint AS web_gross,
         coalesce(max(s.web_memo_count) FILTER (WHERE s.source IN ('web', 'web_replaces_app')), 0)::int AS web_memos,
         (count(*) FILTER (WHERE s.source IN ('web', 'web_replaces_app')))::int AS web_skus,
         (count(*) FILTER (WHERE s.web_price_missing))::int AS no_price_skus,
         max(s.overlap_rule) AS ovl
    FROM dw.v_route_day_sku_sales s
   GROUP BY s.route_id, s.business_date),
keys AS (SELECT route_id, business_date FROM hdr UNION SELECT route_id, business_date FROM w)
SELECT k.business_date, k.route_id, coalesce(app.route_zone_on(k.route_id, k.business_date), r.zone_id) AS zone_id,
       coalesce(w.ovl, dw.web_entry_overlap_rule()) AS overlap_rule,
       coalesce(h.memos, 0)::int AS app_memo_count, coalesce(h.gross, 0)::bigint AS app_gross_mtk, coalesce(h.net, 0)::bigint AS app_net_mtk,
       coalesce(w.web_skus, 0)::int AS web_sku_count, coalesce(w.web_gross, 0)::bigint AS web_gross_mtk, coalesce(w.web_memos, 0)::int AS web_memo_count,
       coalesce(w.replaced_gross, 0)::bigint AS replaced_app_gross_mtk, coalesce(w.no_price_skus, 0)::int AS web_no_price_sku_count,
       greatest(coalesce(h.memos, 0), coalesce(w.web_memos, 0))::int AS memo_count,
       (coalesce(h.gross, 0) - coalesce(w.replaced_gross, 0) + coalesce(w.web_gross, 0))::bigint AS gross_mtk,
       (coalesce(h.net, 0) - coalesce(w.replaced_gross, 0) + coalesce(w.web_gross, 0))::bigint AS net_mtk,
       r.data_origin, true AS is_effective
  FROM keys k JOIN app.route r ON r.id = k.route_id
  LEFT JOIN hdr h ON h.route_id = k.route_id AND h.business_date = k.business_date
  LEFT JOIN w ON w.route_id = k.route_id AND w.business_date = k.business_date;

COMMENT ON VIEW dw.v_route_day_sku_sales IS 'Stable view: per route, business date and SKU the app sales, the live Web Entry figures and the effective figures under cfg.web.entry_sales_overlap (vendor_per_sku: the web figure replaces the app figure per SKU; app_wins: any app memo of the route-day shadows the web entry). The one definition every aggregate, dashboard, DSS and report takes web sales from; money of a web line is its sold quantity at the outlet price of the date.
owner: worker | capture: SERVER | retention: event_fact | pii: none';
COMMENT ON COLUMN dw.v_route_day_sku_sales.business_date IS 'Asia/Dhaka business date of the route-day.';
COMMENT ON COLUMN dw.v_route_day_sku_sales.route_id IS 'Route (app.route).';
COMMENT ON COLUMN dw.v_route_day_sku_sales.zone_id IS 'Zone the route belonged to on the business date (as-was), else its current zone.';
COMMENT ON COLUMN dw.v_route_day_sku_sales.sku_id IS 'SKU (app.sku).';
COMMENT ON COLUMN dw.v_route_day_sku_sales.app_sold_qty_base IS 'Quantity sold on active app memos (sale lines), in the SKU base unit.';
COMMENT ON COLUMN dw.v_route_day_sku_sales.app_free_qty_base IS 'Quantity given free on active app memos (free-goods, reward and sample lines), in the base unit.';
COMMENT ON COLUMN dw.v_route_day_sku_sales.app_gross_mtk IS 'Gross value of the app sale lines in milli-taka.';
COMMENT ON COLUMN dw.v_route_day_sku_sales.app_memo_count IS 'Distinct active app memos with a line of the SKU.';
COMMENT ON COLUMN dw.v_route_day_sku_sales.app_issued_qty_base IS 'Quantity issued to the route by app stock movements, in the base unit.';
COMMENT ON COLUMN dw.v_route_day_sku_sales.app_returned_qty_base IS 'Quantity returned (returns and QC returns) by app stock movements, in the base unit.';
COMMENT ON COLUMN dw.v_route_day_sku_sales.web_issue_qty_base IS 'Quantity issued on the live Web Entry of the route-day (null when the entry has no line of the SKU).';
COMMENT ON COLUMN dw.v_route_day_sku_sales.web_return_qty_base IS 'Quantity returned on the live Web Entry (null without a line).';
COMMENT ON COLUMN dw.v_route_day_sku_sales.web_sold_qty_base IS 'Web Entry sale quantity: issue minus return (null without a line).';
COMMENT ON COLUMN dw.v_route_day_sku_sales.web_gross_mtk IS 'Web Entry sale quantity priced at the outlet price of the SKU on the business date, in milli-taka; 0 with web_price_missing (null without a line).';
COMMENT ON COLUMN dw.v_route_day_sku_sales.web_memo_count IS 'Memos the SKU was sold on, as entered on the Web Entry line (null without a line).';
COMMENT ON COLUMN dw.v_route_day_sku_sales.web_price_missing IS 'True when the Web Entry line has no outlet price on the business date (its money counts 0).';
COMMENT ON COLUMN dw.v_route_day_sku_sales.overlap_rule IS 'cfg.web.entry_sales_overlap in force when the view is read: vendor_per_sku or app_wins.';
COMMENT ON COLUMN dw.v_route_day_sku_sales.source IS 'Where the effective figures come from: app, web (no app sales of the SKU), web_replaces_app (web figure replaced the app figure) or web_shadowed (a web line the overlap rule ignores; the effective figures are the app figures).';
COMMENT ON COLUMN dw.v_route_day_sku_sales.sold_qty_base IS 'Effective sold quantity in the base unit (web or app per source).';
COMMENT ON COLUMN dw.v_route_day_sku_sales.gross_mtk IS 'Effective gross sale value in milli-taka (web or app per source).';
COMMENT ON COLUMN dw.v_route_day_sku_sales.memo_count IS 'Effective memo count of the SKU (web or app per source).';
COMMENT ON COLUMN dw.v_route_day_sku_sales.issued_qty_base IS 'Effective issued quantity (web issue when the web line counts, else app stock movements).';
COMMENT ON COLUMN dw.v_route_day_sku_sales.returned_qty_base IS 'Effective returned quantity (web return when the web line counts, else app stock movements).';
COMMENT ON COLUMN dw.v_route_day_sku_sales.data_origin IS 'Origin of the route (app.route.data_origin).';
COMMENT ON COLUMN dw.v_route_day_sku_sales.is_effective IS 'True: every row counts in an ordinary total.';

COMMENT ON VIEW dw.v_route_day_sales IS 'Stable view: per route and business date the effective memo count, gross and net sales with the app and Web Entry parts, derived from dw.v_route_day_sku_sales under the same overlap rule. Gross and net = app memo totals minus the app lines a web line replaced plus the web lines that count (a web sale has no discount).
owner: worker | capture: SERVER | retention: event_fact | pii: none';
COMMENT ON COLUMN dw.v_route_day_sales.business_date IS 'Asia/Dhaka business date of the route-day.';
COMMENT ON COLUMN dw.v_route_day_sales.route_id IS 'Route (app.route).';
COMMENT ON COLUMN dw.v_route_day_sales.zone_id IS 'Zone the route belonged to on the business date (as-was), else its current zone.';
COMMENT ON COLUMN dw.v_route_day_sales.overlap_rule IS 'cfg.web.entry_sales_overlap in force when the view is read: vendor_per_sku or app_wins.';
COMMENT ON COLUMN dw.v_route_day_sales.app_memo_count IS 'Active app memos of the route-day.';
COMMENT ON COLUMN dw.v_route_day_sales.app_gross_mtk IS 'Gross of the active app memos in milli-taka.';
COMMENT ON COLUMN dw.v_route_day_sales.app_net_mtk IS 'Net of the active app memos in milli-taka.';
COMMENT ON COLUMN dw.v_route_day_sales.web_sku_count IS 'SKUs whose Web Entry line counts (replaces the app figure or stands alone).';
COMMENT ON COLUMN dw.v_route_day_sales.web_gross_mtk IS 'Gross of the Web Entry lines that count, in milli-taka.';
COMMENT ON COLUMN dw.v_route_day_sales.web_memo_count IS 'Most memos any counted Web Entry line names (a lower bound of the entry memo count: lines are per SKU).';
COMMENT ON COLUMN dw.v_route_day_sales.replaced_app_gross_mtk IS 'App gross of the SKUs a web line replaced, in milli-taka (taken out of the app totals).';
COMMENT ON COLUMN dw.v_route_day_sales.web_no_price_sku_count IS 'Web Entry lines with no outlet price on the date (their money counts 0).';
COMMENT ON COLUMN dw.v_route_day_sales.memo_count IS 'Effective memo count: the greater of the app memos and web_memo_count (never added).';
COMMENT ON COLUMN dw.v_route_day_sales.gross_mtk IS 'Effective gross: app gross minus replaced_app_gross_mtk plus web_gross_mtk, in milli-taka.';
COMMENT ON COLUMN dw.v_route_day_sales.net_mtk IS 'Effective net: app net minus replaced_app_gross_mtk plus web_gross_mtk, in milli-taka (discounts of the app memos stay).';
COMMENT ON COLUMN dw.v_route_day_sales.data_origin IS 'Origin of the route (app.route.data_origin).';
COMMENT ON COLUMN dw.v_route_day_sales.is_effective IS 'True: every row counts in an ordinary total.';

CREATE OR REPLACE FUNCTION dw.view_contract_version() RETURNS text
LANGUAGE sql IMMUTABLE
AS $$ SELECT '1.12' $$;

SELECT app.apply_db_role_grants();
