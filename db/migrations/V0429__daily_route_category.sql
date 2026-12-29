-- V0429 the daily figures the wide sales reports counted from the single memo lines and visits (D-ROUTE-CATEGORY-DAY-01): distinct memos per route, day and product category, the
-- quantity sold on the device split by its online/offline flag, and the same split of the completed calls. STD and Memo by route, the online/offline reports and CPR/BSR by category
-- read them, so a month of the whole country no longer reads every memo line. Written with the other report tables of a route-day (RouteCategoryDay).
SET lock_timeout = '5s';

ALTER TABLE dw.agg_daily_route ADD COLUMN online_calls int NOT NULL DEFAULT 0, ADD COLUMN offline_calls int NOT NULL DEFAULT 0;
COMMENT ON COLUMN dw.agg_daily_route.online_calls IS 'Completed SR calls the phone made while it was online (the flag set at the call, kept after sync).';
COMMENT ON COLUMN dw.agg_daily_route.offline_calls IS 'Completed SR calls the phone made while it was offline.';

CREATE TABLE dw.agg_daily_route_category (
  business_date    date NOT NULL,
  route_id         bigint NOT NULL,
  category_id      bigint NOT NULL,
  memo_count       int NOT NULL DEFAULT 0,
  online_qty_base  bigint NOT NULL DEFAULT 0,
  offline_qty_base bigint NOT NULL DEFAULT 0,
  last_event_id    bigint NOT NULL DEFAULT 0,
  updated_at       timestamptz NOT NULL DEFAULT now(),
  data_origin      app.data_origin,
  PRIMARY KEY (business_date, route_id, category_id)
);
COMMENT ON TABLE dw.agg_daily_route_category IS 'Memos and device sales per route, business date and product category. The app''s memos only: a manual Web Entry is added by the reports.
owner: worker | capture: SERVER | retention: event_fact | pii: none';
COMMENT ON COLUMN dw.agg_daily_route_category.business_date IS 'Asia/Dhaka business date of the memos.';
COMMENT ON COLUMN dw.agg_daily_route_category.route_id IS 'Route (app.route) the memos were made on.';
COMMENT ON COLUMN dw.agg_daily_route_category.category_id IS 'Product category (app.product_node, level category) of the sold SKUs.';
COMMENT ON COLUMN dw.agg_daily_route_category.memo_count IS 'Distinct active memos with a sale line of the category.';
COMMENT ON COLUMN dw.agg_daily_route_category.online_qty_base IS 'Quantity sold, base units, on memos the phone made while online.';
COMMENT ON COLUMN dw.agg_daily_route_category.offline_qty_base IS 'Quantity sold, base units, on memos the phone made while offline.';
COMMENT ON COLUMN dw.agg_daily_route_category.last_event_id IS 'Domain event id the projection last applied (watermark).';
COMMENT ON COLUMN dw.agg_daily_route_category.updated_at IS 'UTC time the row was last rebuilt.';
COMMENT ON COLUMN dw.agg_daily_route_category.data_origin IS 'Origin (production, pilot, test, seed) of the route-day (dw.agg_daily_route), copied when the row is built.';

-- The days that are already there, one date at a time.
DO $do$
DECLARE
  day date;
BEGIN
  FOR day IN SELECT DISTINCT business_date FROM dw.agg_daily_route WHERE active_memo_count > 0 OR completed_calls > 0 ORDER BY 1 LOOP
    EXECUTE $q$
        INSERT INTO dw.agg_daily_route_category (business_date, route_id, category_id, memo_count, online_qty_base, offline_qty_base, last_event_id, updated_at, data_origin)
        SELECT $1, x.route_id, x.category_id, x.memos, x.online, x.offline, 0, now(), coalesce(a.data_origin, 'production')
          FROM (SELECT l.route_id, sg.parent_id AS category_id, count(DISTINCT l.memo_client_uuid) AS memos,
                       coalesce(sum(l.qty_base) FILTER (WHERE m.entry_source = 'device' AND NOT m.captured_offline), 0) AS online,
                       coalesce(sum(l.qty_base) FILTER (WHERE m.entry_source = 'device' AND m.captured_offline), 0) AS offline
                  FROM dw.fact_memo_line l JOIN dw.fact_memo m ON m.memo_client_uuid = l.memo_client_uuid AND m.business_date = l.business_date AND m.business_date = $1
                  JOIN app.sku s ON s.id = l.sku_id JOIN app.product_node v ON v.id = s.variant_id JOIN app.product_node b ON b.id = v.parent_id JOIN app.product_node sg ON sg.id = b.parent_id
                 WHERE l.business_date = $1 AND m.status = 'active' AND m.line_count > 0 AND NOT l.voided AND l.line_kind = 'sale' AND sg.parent_id IS NOT NULL
                 GROUP BY l.route_id, sg.parent_id) x
          LEFT JOIN dw.agg_daily_route a ON a.business_date = $1 AND a.route_id = x.route_id
    $q$ USING day;
    EXECUTE $q$
        UPDATE dw.agg_daily_route a SET online_calls = coalesce(c.online, 0), offline_calls = coalesce(c.offline, 0)
          FROM dw.agg_daily_route b
          LEFT JOIN (SELECT f.route_id, count(*) FILTER (WHERE NOT v.captured_offline) AS online, count(*) FILTER (WHERE v.captured_offline) AS offline
                       FROM dw.fact_visit f JOIN app.visit v ON v.client_uuid = f.visit_client_uuid AND v.business_date = f.business_date AND v.business_date = $1
                      WHERE f.business_date = $1 AND f.completed AND NOT f.voided AND f.visit_kind = 'sr_call'
                      GROUP BY f.route_id) c ON c.route_id = b.route_id
         WHERE b.business_date = $1 AND a.business_date = b.business_date AND a.route_id = b.route_id
           AND (a.online_calls, a.offline_calls) IS DISTINCT FROM (coalesce(c.online, 0)::int, coalesce(c.offline, 0)::int)
    $q$ USING day;
  END LOOP;
END $do$;

-- The rights of the new table, from the one map.
SELECT app.apply_db_role_grants();
