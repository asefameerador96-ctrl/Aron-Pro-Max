-- V0276 Memo count per SKU counts memos with a SOLD line of the SKU (D-OWNER-FOLLOW-APSIS-01; vendor logic doc 01, reconcile row 80).
-- Vendor: memo count of a SKU = COUNT(DISTINCT memo) with at least one SOLD line of the SKU, latest version of the memo. Ours counted a memo that only
-- carried a free (offer or gift) line of the SKU. dw.v_route_day_sku_sales.app_memo_count (and with it memo_count when the app figure is the effective one,
-- and dw.agg_daily_route_sku.memo_count) now counts sale lines only. The free quantity (app_free_qty_base) is unchanged: a SKU with free lines and no sale line
-- keeps its row and its free quantity (Aggregator.rebuildAggRouteSku keeps such a row even when the Web Entry shadows the SKU).
-- Same columns and types (CREATE OR REPLACE VIEW, NOT MATERIALIZED as in V0219), so the dw view contract stays 1.15 (meaning change announced in docs/dw-view-contract.md).
-- Stored agg_daily_route_sku rows of past days keep their old count until the day is rebuilt: range rebuild with the existing admin rebuild (docs/runbooks), no backfill here
-- because the view is read per route-day by the aggregator and the count of a past day only changes for memos that carry a free-only SKU line.
SET lock_timeout = '5s';

CREATE OR REPLACE VIEW dw.v_route_day_sku_sales AS
-- The setting: the global value valid now, else the registry default, else vendor_per_sku; an unknown value reads as the default.
WITH cfg AS (
  SELECT CASE WHEN v.val IN ('vendor_per_sku', 'app_wins') THEN v.val ELSE 'vendor_per_sku' END AS ovl
    FROM (SELECT coalesce(
            (SELECT x.value #>> '{}' FROM app.cfg_value x WHERE x.key = 'cfg.web.entry_sales_overlap' AND x.scope_type = 'global'
                AND x.effective_from <= now() AND (x.effective_to IS NULL OR x.effective_to > now()) ORDER BY x.effective_from DESC LIMIT 1),
            (SELECT k.default_value #>> '{}' FROM app.cfg_key k WHERE k.key = 'cfg.web.entry_sales_overlap'),
            'vendor_per_sku') AS val) v),
app_s AS NOT MATERIALIZED (
  SELECT m.route_id, m.business_date, ml.sku_id,
         coalesce(sum(ml.qty_base) FILTER (WHERE ml.line_kind = 'sale'), 0)::bigint AS sold,
         coalesce(sum(ml.qty_base) FILTER (WHERE ml.line_kind <> 'sale'), 0)::bigint AS free,
         coalesce(sum(ml.gross_mtk) FILTER (WHERE ml.line_kind = 'sale'), 0)::bigint AS gross,
         count(DISTINCT m.client_uuid) FILTER (WHERE ml.line_kind = 'sale')::int AS memos
    FROM app.memo_line ml JOIN app.memo m ON m.client_uuid = ml.memo_client_uuid AND m.business_date = ml.business_date
   WHERE m.route_id IS NOT NULL AND m.status = 'active' AND m.line_count > 0 AND m.voided_at IS NULL AND ml.voided_at IS NULL
   GROUP BY m.route_id, m.business_date, ml.sku_id),
stock AS NOT MATERIALIZED (
  SELECT sm.route_id, sm.business_date, sm.sku_id,
         coalesce(sum(sm.qty_base) FILTER (WHERE sm.kind = 'issue'), 0)::bigint AS issued,
         coalesce(sum(sm.qty_base) FILTER (WHERE sm.kind IN ('return', 'qc_return')), 0)::bigint AS ret
    FROM app.stock_movement sm
   WHERE sm.route_id IS NOT NULL AND sm.voided_at IS NULL
   GROUP BY sm.route_id, sm.business_date, sm.sku_id),
web AS NOT MATERIALIZED (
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

COMMENT ON COLUMN dw.v_route_day_sku_sales.app_memo_count IS 'Distinct active app memos with a SOLD line of the SKU (V0276; a memo with only a free line of the SKU does not count).';

SELECT app.apply_db_role_grants();
