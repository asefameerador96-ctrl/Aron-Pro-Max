-- V0297 target change log (lane target-portal, D-TARGET-PORTAL-01; D-OWNER-CONFIG-PORTALS-01).
-- app.target_change_log: one append-only line per target cell a change touched, written in the SAME transaction as the live write: what the key held before
-- and after, which batch and approval request made it, who made it and who applied it (the last approver, or the maker under the direct policy), the
-- Dhaka business date, and whether it corrected a month that had already started (cfg.target.lock_after_month_start). The live tables stay what phones
-- and dashboards read; this table is the history ("who changed this target, from what, when, why"). Never updated, never deleted.
SET lock_timeout = '5s';

CREATE TABLE app.target_change_log (
  id                  bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  kind                text   NOT NULL CHECK (kind IN ('route_volume', 'route_kpi_brand', 'route_kpi_month', 'route_programme', 'campaign_outlet', 'campaign_outlet_sku', 'supervisor_call', 'sales_plan', 'astha', 'zone_product')),
  key                 text   NOT NULL CHECK (length(key) BETWEEN 1 AND 200),
  old_value           jsonb,
  new_value           jsonb,
  change              text   NOT NULL CHECK (change IN ('insert', 'update')),
  batch_uuid          uuid   NOT NULL,
  approval_request_id bigint REFERENCES app.approval_request(id),
  made_by             bigint NOT NULL REFERENCES app.app_user(id),
  applied_by          bigint NOT NULL REFERENCES app.app_user(id),
  reason              text   NOT NULL CHECK (length(reason) BETWEEN 10 AND 500),
  correction          boolean NOT NULL DEFAULT false,
  applied_at          timestamptz NOT NULL DEFAULT now(),
  business_date       date   NOT NULL
);
CREATE INDEX target_change_log_key ON app.target_change_log (kind, key, id DESC);
CREATE INDEX target_change_log_batch ON app.target_change_log (batch_uuid);
CREATE INDEX target_change_log_request ON app.target_change_log (approval_request_id);
CREATE INDEX target_change_log_made_by ON app.target_change_log (made_by);
CREATE INDEX target_change_log_applied_by ON app.target_change_log (applied_by);

CREATE TRIGGER target_change_log_append_only BEFORE UPDATE OR DELETE ON app.target_change_log FOR EACH ROW EXECUTE FUNCTION app.deny_mutation();
CREATE TRIGGER target_change_log_no_truncate BEFORE TRUNCATE ON app.target_change_log FOR EACH STATEMENT EXECUTE FUNCTION app.deny_mutation();
REVOKE UPDATE, DELETE, TRUNCATE ON app.target_change_log FROM PUBLIC;
UPDATE app.db_role_grant SET except_tables = except_tables || '{target_change_log}'::text[]
 WHERE role = 'api_rw' AND schema_name = 'app' AND object = '*/update'
   AND NOT ('target_change_log' = ANY (except_tables));

COMMENT ON TABLE app.target_change_log IS 'Append-only history of target changes: one line per target cell, with the value before and after, who made and who applied the change, the batch and the approval request.
owner: backend:admin | capture: ONLINE | retention: audit | pii: none';
COMMENT ON COLUMN app.target_change_log.id IS 'Server surrogate key; the order of changes.';
COMMENT ON COLUMN app.target_change_log.kind IS 'Kind of target the line is about: route_volume, route_kpi_brand, route_kpi_month, route_programme, campaign_outlet, campaign_outlet_sku, supervisor_call, sales_plan, astha or zone_product.';
COMMENT ON COLUMN app.target_change_log.key IS 'Natural key of the cell as text, for example route code, SKU code and month; the portal history filters by it.';
COMMENT ON COLUMN app.target_change_log.old_value IS 'The cell before the change (JSON); null for an insert.';
COMMENT ON COLUMN app.target_change_log.new_value IS 'The cell after the change (JSON).';
COMMENT ON COLUMN app.target_change_log.change IS 'insert (the cell did not exist) or update (it held another value); an unchanged cell writes no line.';
COMMENT ON COLUMN app.target_change_log.batch_uuid IS 'Client batch or request UUID of the change (the idempotency key of the write).';
COMMENT ON COLUMN app.target_change_log.approval_request_id IS 'Approval request that carried the change; null under the direct policy.';
COMMENT ON COLUMN app.target_change_log.made_by IS 'User who made the change (the maker).';
COMMENT ON COLUMN app.target_change_log.applied_by IS 'User whose action applied it: the last approver, or the maker under the direct policy.';
COMMENT ON COLUMN app.target_change_log.reason IS 'Reason given with the change, 10 to 500 characters.';
COMMENT ON COLUMN app.target_change_log.correction IS 'True when the change was applied after the first day of the month it targets (cfg.target.lock_after_month_start).';
COMMENT ON COLUMN app.target_change_log.applied_at IS 'UTC instant the change was applied.';
COMMENT ON COLUMN app.target_change_log.business_date IS 'Asia/Dhaka business date the change was applied.';

SELECT app.apply_db_role_grants();
