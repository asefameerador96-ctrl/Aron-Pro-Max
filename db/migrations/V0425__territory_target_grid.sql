-- V0425 the target grid and its engine (lane portal-parity, D-TARGET-ENGINE-01..). Forward-only; no data change.
-- app.territory_target_grid: the prepared grid of a territory and month (three months of sales and memos per route and variant, the average, the contribution,
-- the prefilled sales target and the memo target). The screen, the workbook and the check of an upload read this one snapshot. Its content never changes.
-- app.territory_target_set_grid links a set to the grid it was filled from and keeps its memo lines; app.territory_target_set_deletion says who deleted a set (two new
-- tables, so the existing one is not altered or locked). app.territory_target_revise is the request to open an approved
-- set again (approval subject territory_target_revise, the same three levels). app.route_variant_memo_target is where the final approval writes the memo lines.
SET lock_timeout = '5s';

CREATE TABLE app.territory_target_grid (
  id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  territory_id   bigint NOT NULL REFERENCES app.territory(id),
  month          date   NOT NULL CHECK (extract(day FROM month) = 1),
  content        jsonb  NOT NULL CHECK (jsonb_typeof(content) = 'object'),
  content_sha256 text   NOT NULL CHECK (content_sha256 ~ '^[0-9a-f]{64}$'),
  prepared_at    timestamptz NOT NULL DEFAULT now(),
  UNIQUE (territory_id, month, content_sha256)
);
CREATE INDEX territory_target_grid_latest ON app.territory_target_grid (territory_id, month, prepared_at DESC);

COMMENT ON TABLE app.territory_target_grid IS 'One row is one prepared target grid of a territory and month: the history and the engine figures the screen, the workbook and the upload check share.
owner: backend:masterdata | capture: ONLINE | retention: master | pii: none';
COMMENT ON COLUMN app.territory_target_grid.id IS 'Surrogate key.';
COMMENT ON COLUMN app.territory_target_grid.territory_id IS 'The territory the grid is for (app.territory id).';
COMMENT ON COLUMN app.territory_target_grid.month IS 'The month the targets are for, as its first day.';
COMMENT ON COLUMN app.territory_target_grid.content IS 'The grid as JSON: months, settings, variants and routes with their cells (base units); never changed after it is written.';
COMMENT ON COLUMN app.territory_target_grid.content_sha256 IS 'Hash of the canonical content, lowercase hex; a workbook carries it and an upload names it.';
COMMENT ON COLUMN app.territory_target_grid.prepared_at IS 'UTC instant the grid was last prepared with this content.';

CREATE TABLE app.territory_target_set_grid (
  set_id     bigint NOT NULL PRIMARY KEY REFERENCES app.territory_target_set(id),
  grid_id    bigint NOT NULL REFERENCES app.territory_target_grid(id),
  memo_lines jsonb  NOT NULL CHECK (jsonb_typeof(memo_lines) = 'array')
);
CREATE INDEX territory_target_set_grid_grid ON app.territory_target_set_grid (grid_id);
COMMENT ON TABLE app.territory_target_set_grid IS 'One row links a territory target set to the prepared grid it was filled from and keeps its memo targets; a set sent as plain rows has none.
owner: backend:masterdata | capture: ONLINE | retention: master | pii: none';
COMMENT ON COLUMN app.territory_target_set_grid.set_id IS 'The target set (app.territory_target_set id).';
COMMENT ON COLUMN app.territory_target_set_grid.grid_id IS 'The prepared grid the set was filled from (app.territory_target_grid id).';
COMMENT ON COLUMN app.territory_target_set_grid.memo_lines IS 'The memo targets of the grid as JSON: route_id, variant_id and memo_target.';

CREATE TABLE app.territory_target_set_deletion (
  set_id     bigint NOT NULL PRIMARY KEY REFERENCES app.territory_target_set(id),
  deleted_at timestamptz NOT NULL DEFAULT now(),
  deleted_by bigint NOT NULL REFERENCES app.app_user(id)
);
CREATE INDEX territory_target_set_deletion_by ON app.territory_target_set_deletion (deleted_by);
COMMENT ON TABLE app.territory_target_set_deletion IS 'One row says that the maker deleted a target set: before any approval, or after an approved revise request. The set itself stays as history.
owner: backend:masterdata | capture: ONLINE | retention: master | pii: none';
COMMENT ON COLUMN app.territory_target_set_deletion.set_id IS 'The deleted target set (app.territory_target_set id).';
COMMENT ON COLUMN app.territory_target_set_deletion.deleted_at IS 'UTC instant of the deletion.';
COMMENT ON COLUMN app.territory_target_set_deletion.deleted_by IS 'User who deleted the set (app.app_user id).';

CREATE TABLE app.territory_target_revise (
  id                  bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  set_id              bigint NOT NULL REFERENCES app.territory_target_set(id),
  request_uuid        uuid   NOT NULL UNIQUE,
  status              text   NOT NULL CHECK (status IN ('pending_approval', 'approved', 'rejected', 'closed')),
  approval_request_id bigint REFERENCES app.approval_request(id),
  created_by          bigint NOT NULL REFERENCES app.app_user(id),
  created_at          timestamptz NOT NULL DEFAULT now(),
  business_date       date   NOT NULL,
  closed_at           timestamptz
);
CREATE UNIQUE INDEX territory_target_revise_one_open ON app.territory_target_revise (set_id) WHERE status IN ('pending_approval', 'approved');
CREATE INDEX territory_target_revise_request    ON app.territory_target_revise (approval_request_id);
CREATE INDEX territory_target_revise_created_by ON app.territory_target_revise (created_by);

COMMENT ON TABLE app.territory_target_revise IS 'One row is one request to revise an approved territory target set; after its last approval the maker may delete the set and submit a corrected one.
owner: backend:masterdata | capture: ONLINE | retention: master | pii: none';
COMMENT ON COLUMN app.territory_target_revise.id IS 'Surrogate key.';
COMMENT ON COLUMN app.territory_target_revise.set_id IS 'The approved set to revise (app.territory_target_set id).';
COMMENT ON COLUMN app.territory_target_revise.request_uuid IS 'Client-generated id of the request (idempotency key).';
COMMENT ON COLUMN app.territory_target_revise.status IS 'pending_approval, approved (the set may be deleted), rejected, or closed (the set was deleted or the request ended without a decision).';
COMMENT ON COLUMN app.territory_target_revise.approval_request_id IS 'The approval request (app.approval_request id); null when the policy was direct.';
COMMENT ON COLUMN app.territory_target_revise.created_by IS 'User who asked for the revision (app.app_user id).';
COMMENT ON COLUMN app.territory_target_revise.created_at IS 'When the revision was asked for (UTC).';
COMMENT ON COLUMN app.territory_target_revise.business_date IS 'Asia/Dhaka date of the request.';
COMMENT ON COLUMN app.territory_target_revise.closed_at IS 'UTC instant the request was rejected or closed; null while pending or approved and unused.';

CREATE TABLE app.route_variant_memo_target (
  route_id    bigint NOT NULL REFERENCES app.route(id),
  variant_id  bigint NOT NULL REFERENCES app.product_node(id),
  month       date   NOT NULL CHECK (extract(day FROM month) = 1),
  memo_target int    NOT NULL CHECK (memo_target BETWEEN 0 AND 1000000),
  batch_uuid  uuid   NOT NULL REFERENCES app.route_target_batch(batch_uuid),
  updated_at  timestamptz NOT NULL DEFAULT now(),
  updated_by  bigint REFERENCES app.app_user(id),
  PRIMARY KEY (route_id, variant_id, month)
);
CREATE INDEX route_variant_memo_target_month      ON app.route_variant_memo_target (month, route_id);
CREATE INDEX route_variant_memo_target_variant    ON app.route_variant_memo_target (variant_id);
CREATE INDEX route_variant_memo_target_batch      ON app.route_variant_memo_target (batch_uuid);
CREATE INDEX route_variant_memo_target_updated_by ON app.route_variant_memo_target (updated_by);

COMMENT ON TABLE app.route_variant_memo_target IS 'One row is the approved memo target of a route and variant for a month, written by the final approval of a territory target set; the KPI engine reads it.
owner: backend:masterdata | capture: ONLINE | retention: master | pii: none';
COMMENT ON COLUMN app.route_variant_memo_target.route_id IS 'Route (app.route id).';
COMMENT ON COLUMN app.route_variant_memo_target.variant_id IS 'Variant node of the product tree (app.product_node, level variant).';
COMMENT ON COLUMN app.route_variant_memo_target.month IS 'The month the target is for, as its first day.';
COMMENT ON COLUMN app.route_variant_memo_target.memo_target IS 'Memos with at least one line of the variant to reach in the month.';
COMMENT ON COLUMN app.route_variant_memo_target.batch_uuid IS 'Submission that wrote the row (app.route_target_batch).';
COMMENT ON COLUMN app.route_variant_memo_target.updated_at IS 'UTC instant of the last write.';
COMMENT ON COLUMN app.route_variant_memo_target.updated_by IS 'User who submitted the set (app.app_user id).';

INSERT INTO app.cfg_key (key, area, kind, value_type, default_value, bounds, bounds_rule, scope_levels, risk_class, risk_rule, effect, delivery, requires_ack, future_dated_only, editor_permission, description_en) VALUES
  ('cfg.target.memo_uplift_pct', 'target', 'S', 'pct', '10'::jsonb, '{"min": 0, "max": 100}'::jsonb, NULL, ARRAY['global']::text[], 1, NULL, 'B', 'server', false, false, 'cfg.edit.programme',
   'Memo target of the territory target grid: per cent added to the highest monthly memo count of the last three months.'),
  ('cfg.target.memo_cap_pct', 'target', 'S', 'pct', '90'::jsonb, '{"min": 1, "max": 100}'::jsonb, NULL, ARRAY['global']::text[], 1, NULL, 'B', 'server', false, false, 'cfg.edit.programme',
   'Memo target of the territory target grid: highest target allowed, as per cent of the planned visits of the route in the month (active outlets x visit days).')
ON CONFLICT (key) DO NOTHING;

SELECT app.apply_db_role_grants();
