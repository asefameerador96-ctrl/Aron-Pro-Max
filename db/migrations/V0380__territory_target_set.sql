-- V0380 territory target sets (lane targets-parity, owner ruling 2 of 2026-12-04, D-TARGET-SET-01..). Forward-only; no data change.
-- app.territory_target_set: one row per submission of the route-wise monthly target of a territory (Territory - NAME  - Route Wise Target of -  MONTH-YEAR).
-- The TSO downloads the semi-filled workbook, types the new month target and submits; the set waits in the approval engine (subject type territory_target_set:
-- DMO, then Wing Manager, then the Target Portal Owner) and its lines (route x variant, base units) stay here as JSON until the final approval writes them to
-- app.route_monthly_target, the table the dashboards and the apps already read. A later submission of the same territory and month is a new revision.
SET lock_timeout = '5s';

CREATE TABLE app.territory_target_set (
  id                  bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  territory_id        bigint NOT NULL REFERENCES app.territory(id),
  month               date   NOT NULL CHECK (extract(day FROM month) = 1),
  revision_no         int    NOT NULL CHECK (revision_no >= 1),
  name                text   NOT NULL CHECK (length(name) BETWEEN 1 AND 200),
  product_type        text   NOT NULL DEFAULT 'variant' CHECK (product_type IN ('variant')),
  target_type         text   NOT NULL DEFAULT 'stt' CHECK (target_type IN ('stt')),
  status              text   NOT NULL CHECK (status IN ('pending_approval', 'approved', 'rejected', 'superseded')),
  source              text   NOT NULL CHECK (source IN ('grid', 'excel', 'migration')),
  batch_uuid          uuid   NOT NULL UNIQUE,
  content_sha256      text   NOT NULL CHECK (content_sha256 ~ '^[0-9a-f]{64}$'),
  lines               jsonb  NOT NULL CHECK (jsonb_typeof(lines) = 'array'),
  lines_count         int    NOT NULL CHECK (lines_count BETWEEN 1 AND 20000),
  total_qty_base      bigint NOT NULL CHECK (total_qty_base >= 0),
  change_reason       text   NOT NULL CHECK (length(change_reason) BETWEEN 10 AND 500),
  approval_request_id bigint REFERENCES app.approval_request(id),
  created_by          bigint NOT NULL REFERENCES app.app_user(id),
  created_at          timestamptz NOT NULL DEFAULT now(),
  business_date       date   NOT NULL,
  applied_at          timestamptz,
  closed_at           timestamptz,
  UNIQUE (territory_id, month, revision_no),
  CHECK (applied_at IS NULL OR status IN ('approved', 'superseded'))
);
CREATE UNIQUE INDEX territory_target_set_one_live    ON app.territory_target_set (territory_id, month) WHERE status = 'approved';
CREATE UNIQUE INDEX territory_target_set_one_pending ON app.territory_target_set (territory_id, month) WHERE status = 'pending_approval';
CREATE INDEX territory_target_set_month      ON app.territory_target_set (month, status);
CREATE INDEX territory_target_set_request    ON app.territory_target_set (approval_request_id);
CREATE INDEX territory_target_set_created_by ON app.territory_target_set (created_by);

COMMENT ON TABLE app.territory_target_set IS 'One row is one submission of the route-wise monthly target of a territory (route x variant, base units): the unit the DMO, the Wing Manager and the Target Portal Owner approve; the lines are applied to app.route_monthly_target on the final approval.
owner: backend:masterdata | capture: ONLINE | retention: master | pii: none';
COMMENT ON COLUMN app.territory_target_set.id IS 'Surrogate key.';
COMMENT ON COLUMN app.territory_target_set.territory_id IS 'The territory the targets are for (app.territory id).';
COMMENT ON COLUMN app.territory_target_set.month IS 'The month the targets are for, as its first day.';
COMMENT ON COLUMN app.territory_target_set.revision_no IS 'Revision of the territory and month, from 1; a later submission is the next revision.';
COMMENT ON COLUMN app.territory_target_set.name IS 'The target name the reports print (Territory, the territory name, Route Wise Target of, the month and the year).';
COMMENT ON COLUMN app.territory_target_set.product_type IS 'Product level of the lines; variant only today.';
COMMENT ON COLUMN app.territory_target_set.target_type IS 'Target type of the lines; stt (sales volume) only today.';
COMMENT ON COLUMN app.territory_target_set.status IS 'pending_approval, approved (applied), rejected, or superseded (replaced by a later revision or closed without a decision).';
COMMENT ON COLUMN app.territory_target_set.source IS 'How the lines were entered: grid, excel (the uploaded workbook) or migration.';
COMMENT ON COLUMN app.territory_target_set.batch_uuid IS 'Client-generated id of the submission (idempotency key; also the batch of the applied route targets).';
COMMENT ON COLUMN app.territory_target_set.content_sha256 IS 'Hash of the submitted content (territory, month, rows), lowercase hex; the same hash the preview answered.';
COMMENT ON COLUMN app.territory_target_set.lines IS 'The lines as JSON: route_id, route_code, variant_id, qty_base and sr_user_id (the SR of the route when submitted); zero cells are left out.';
COMMENT ON COLUMN app.territory_target_set.lines_count IS 'Number of lines.';
COMMENT ON COLUMN app.territory_target_set.total_qty_base IS 'Sum of the line quantities in base units (sticks, pieces and dozens added as entered; a control total, not a sales figure).';
COMMENT ON COLUMN app.territory_target_set.change_reason IS 'Why the maker submitted the set, 10 to 500 characters.';
COMMENT ON COLUMN app.territory_target_set.approval_request_id IS 'The approval request of the set (app.approval_request id); null when the policy was direct.';
COMMENT ON COLUMN app.territory_target_set.created_by IS 'User who submitted the set (app.app_user id).';
COMMENT ON COLUMN app.territory_target_set.created_at IS 'When the set was submitted (UTC); the Upload Status of the Target Allocation Report.';
COMMENT ON COLUMN app.territory_target_set.business_date IS 'Asia/Dhaka date of the submission.';
COMMENT ON COLUMN app.territory_target_set.applied_at IS 'UTC instant the lines were written to app.route_monthly_target; null until the final approval.';
COMMENT ON COLUMN app.territory_target_set.closed_at IS 'UTC instant the set was rejected or superseded; null while pending or live.';

SELECT app.apply_db_role_grants();
