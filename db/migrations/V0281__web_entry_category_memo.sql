-- V0281 (lane web-portal-pages; reconcile row 79, D-WEBPORTAL-13): the "Total [Category] Memo" of a Web Entry route-day, typed by the TSO.
-- Vendor rule (docs/reference, 02 STD and Memo By Route s5, s9): the number of memos that hold a category cannot be derived from the per-SKU memo counts, so the
-- TSO types it per category; a memo count is mandatory when a quantity is entered. One row per entry (the browser's save uuid) and category, same keys, same
-- composite foreign key, same write-once guard and same data-void wiring as app.web_entry_line (V0039): route_id, business_date, client_uuid and voided_at.
-- Entries saved before this migration have no rows here: the readers fall back to the largest line memo of the category (the earlier lower bound), pinned by tests.
-- Forward-only; a new table, no change to a shipped table or view; no dw view change (the report reader joins this table).

SET lock_timeout = '5s';

CREATE TABLE app.web_entry_category_memo (
  id                bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  client_uuid       uuid NOT NULL DEFAULT gen_random_uuid() UNIQUE,
  entry_client_uuid uuid NOT NULL,
  route_id          bigint NOT NULL,
  business_date     date NOT NULL,
  category_code     text NOT NULL CHECK (category_code ~ '^[a-z][a-z0-9_]{1,40}$'),
  memo_count        int NOT NULL CHECK (memo_count BETWEEN 0 AND 100000),
  voided_at         timestamptz,
  data_origin       app.data_origin,
  UNIQUE (entry_client_uuid, category_code),
  FOREIGN KEY (entry_client_uuid, route_id, business_date)
    REFERENCES app.web_entry_route_day (client_uuid, route_id, business_date)
);
CREATE INDEX web_entry_category_memo_route_date ON app.web_entry_category_memo (route_id, business_date);
CREATE TRIGGER web_entry_category_memo_immutable BEFORE UPDATE OR DELETE ON app.web_entry_category_memo
  FOR EACH ROW EXECUTE FUNCTION app.guard_synced_row('=voided_at', 'data_origin');
CREATE TRIGGER web_entry_category_memo_stamp_origin BEFORE INSERT ON app.web_entry_category_memo
  FOR EACH ROW EXECUTE FUNCTION app.stamp_data_origin('web_entry_route_day', 'entry_client_uuid', 'client_uuid');
CREATE TRIGGER web_entry_category_memo_guard_origin BEFORE UPDATE ON app.web_entry_category_memo
  FOR EACH ROW EXECUTE FUNCTION app.guard_data_origin();
INSERT INTO app.data_origin_capture (table_name, parent, child_col, parent_col, pass) VALUES ('web_entry_category_memo', 'web_entry_route_day', 'entry_client_uuid', 'client_uuid', 2);

COMMENT ON TABLE app.web_entry_category_memo IS 'One row is the number of memos of a product category on a route-day web entry ("Total [Category] Memo"), typed by the TSO.
owner: backend:masterdata | capture: ONLINE | retention: transaction | pii: none';
COMMENT ON COLUMN app.web_entry_category_memo.id IS 'Server surrogate key.';
COMMENT ON COLUMN app.web_entry_category_memo.client_uuid IS 'Server-generated UUID of the row (the browser sends category memos without one); data void reports it.';
COMMENT ON COLUMN app.web_entry_category_memo.entry_client_uuid IS 'client_uuid of the route-day entry the row belongs to.';
COMMENT ON COLUMN app.web_entry_category_memo.route_id IS 'Route of the entry (equal to the entry''s by foreign key).';
COMMENT ON COLUMN app.web_entry_category_memo.business_date IS 'Asia/Dhaka business date of the entry (equal to the entry''s by foreign key).';
COMMENT ON COLUMN app.web_entry_category_memo.category_code IS 'Product category (app.sku.category_code: cigarette, bidi, lighter, match).';
COMMENT ON COLUMN app.web_entry_category_memo.memo_count IS 'Number of memos that hold at least one SKU of the category, as typed by the TSO (at least the largest per-SKU memo count of the category).';
COMMENT ON COLUMN app.web_entry_category_memo.voided_at IS 'UTC time a data void voided the row (tombstone); written once.';
COMMENT ON COLUMN app.web_entry_category_memo.data_origin IS 'Origin of the row (production, pilot, test, seed): the most synthetic of its users, outlet, route and parent row (app.web_entry_route_day), stamped at insert; changes only through app.restamp_data_origin.';

SELECT app.apply_db_role_grants();
