-- V0284 (lane web-portal-pages; D-WEBPORTAL-18): corrects V0283. The typed "Total [Category] Memo" raises the route-day memo total only when the web entry is
-- actually counted on that route-day. Under cfg.web.entry_sales_overlap = app_wins an app memo shadows the whole web entry (every web SKU row is 'web_shadowed'),
-- and the category reader (ReportWide.categoryFacts) ignores it too; V0283 took max(category memo) without a source filter, so memo_count showed the shadowed entry's
-- memos next to the app money. Now the category memo counts only where at least one SKU row of the route-day has source web or web_replaces_app.
-- Same column list and order as V0283; only web_memos changes. Forward-only; V0283 is not edited.

SET lock_timeout = '5s';

CREATE OR REPLACE VIEW dw.v_route_day_sales AS
WITH hdr AS NOT MATERIALIZED (
  SELECT m.route_id, m.business_date, count(*)::int AS memos, coalesce(sum(m.gross_mtk), 0)::bigint AS gross, coalesce(sum(m.net_mtk), 0)::bigint AS net
    FROM app.memo m
   WHERE m.route_id IS NOT NULL AND m.status = 'active' AND m.line_count > 0 AND m.voided_at IS NULL
   GROUP BY m.route_id, m.business_date),
cmx AS NOT MATERIALIZED (
  SELECT cm.route_id, cm.business_date, max(cm.memo_count)::int AS memos
    FROM app.web_entry_category_memo cm
    JOIN app.web_entry_route_day we ON we.client_uuid = cm.entry_client_uuid
   WHERE cm.voided_at IS NULL AND we.replaced_at IS NULL AND we.voided_at IS NULL
   GROUP BY cm.route_id, cm.business_date),
w AS NOT MATERIALIZED (
  SELECT s.route_id, s.business_date,
         coalesce(sum(s.app_gross_mtk) FILTER (WHERE s.source = 'web_replaces_app'), 0)::bigint AS replaced_gross,
         coalesce(sum(s.web_gross_mtk) FILTER (WHERE s.source IN ('web', 'web_replaces_app')), 0)::bigint AS web_gross,
         greatest(coalesce(max(s.web_memo_count) FILTER (WHERE s.source IN ('web', 'web_replaces_app')), 0),
                  CASE WHEN count(*) FILTER (WHERE s.source IN ('web', 'web_replaces_app')) > 0 THEN coalesce(max(c.memos), 0) ELSE 0 END)::int AS web_memos,
         (count(*) FILTER (WHERE s.source IN ('web', 'web_replaces_app')))::int AS web_skus,
         (count(*) FILTER (WHERE s.web_price_missing))::int AS no_price_skus,
         max(s.overlap_rule) AS ovl
    FROM dw.v_route_day_sku_sales s
    LEFT JOIN cmx c ON c.route_id = s.route_id AND c.business_date = s.business_date
   GROUP BY s.route_id, s.business_date),
keys AS (SELECT route_id, business_date FROM hdr UNION SELECT route_id, business_date FROM w)
SELECT k.business_date, k.route_id, coalesce(app.route_zone_on(k.route_id, k.business_date), r.zone_id) AS zone_id,
       coalesce(w.ovl, 'vendor_per_sku') AS overlap_rule,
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

SELECT app.apply_db_role_grants();
