-- V0250 approval engine (lane approval-core, D-APPROVAL-CORE-01..; D-OWNER-CONFIG-PORTALS-01; contract 1.46.0).
-- ONE maker-checker engine that targets, offers/promotions, programmes and gifts and KPI definitions plug into later. It does not touch their
-- tables and migrates none of the existing flows (config change approval, dues adjustment, MDM pending_approval stay as they are).
-- 1. app.approval_policy_version: the policy per subject type, versioned and effective-dated, append-only. No row = the DEFAULT policy `direct`
--    (no approval: the subject commits as it does today), so nothing changes until a SUPERADMIN configures a policy in the portal.
-- 2. app.approval_request: one request per submission (request_uuid from the client, idempotent), with the payload snapshot, its SHA-256, the policy as it
--    was when submitted (an in-flight request keeps it), the level it waits at, a row_version (If-Match) and the Dhaka business date. At most one
--    PENDING request per (subject_type, subject_id). A closed request (approved, rejected, withdrawn, superseded, expired) is final (guard trigger).
-- 3. app.approval_decision: one row per level decision, append-only; the maker can never decide their own request (trigger, besides the service).
-- 4. app.user_module_grant gains the module `approvals` (CHECK widened NOT VALID here, validated by V0251; the V0160 pattern).
SET lock_timeout = '5s';

CREATE TABLE app.approval_policy_version (
  id                 bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  subject_type       text   NOT NULL CHECK (subject_type ~ '^[a-z][a-z0-9_]{1,40}$'),
  version            int    NOT NULL CHECK (version >= 1),
  mode               text   NOT NULL CHECK (mode IN ('direct', 'maker_checker')),
  levels             jsonb  NOT NULL DEFAULT '[]'::jsonb CHECK (jsonb_typeof(levels) = 'array' AND jsonb_array_length(levels) <= 5),
  value_bands        jsonb  NOT NULL DEFAULT '[]'::jsonb CHECK (jsonb_typeof(value_bands) = 'array' AND jsonb_array_length(value_bands) <= 5),
  scope_rule         boolean NOT NULL DEFAULT false,
  distinct_approvers boolean NOT NULL DEFAULT true,
  fallback_user_id   bigint REFERENCES app.app_user(id),
  expire_after_days  int    CHECK (expire_after_days BETWEEN 1 AND 365),
  effective_from     date   NOT NULL,
  change_reason      text   NOT NULL CHECK (length(change_reason) BETWEEN 10 AND 500),
  request_uuid       uuid   NOT NULL UNIQUE,
  request_fingerprint text  NOT NULL CHECK (request_fingerprint ~ '^[0-9a-f]{64}$'),
  created_by         bigint NOT NULL REFERENCES app.app_user(id),
  created_at         timestamptz NOT NULL DEFAULT now(),
  business_date      date   NOT NULL,
  UNIQUE (subject_type, version),
  CHECK ((mode = 'direct' AND jsonb_array_length(levels) = 0) OR (mode = 'maker_checker' AND jsonb_array_length(levels) BETWEEN 1 AND 5))
);
CREATE INDEX approval_policy_version_created_by ON app.approval_policy_version (created_by);
CREATE INDEX approval_policy_version_fallback ON app.approval_policy_version (fallback_user_id);

CREATE TABLE app.approval_request (
  id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  request_uuid   uuid   NOT NULL UNIQUE,
  subject_type   text   NOT NULL CHECK (subject_type ~ '^[a-z][a-z0-9_]{1,40}$'),
  subject_id     text   NOT NULL CHECK (length(subject_id) BETWEEN 1 AND 64),
  subject_version int   CHECK (subject_version >= 0),
  payload        jsonb,
  payload_hash   text   NOT NULL CHECK (payload_hash ~ '^[0-9a-f]{64}$'),
  summary        jsonb  NOT NULL DEFAULT '{}'::jsonb CHECK (jsonb_typeof(summary) = 'object'),
  value_mtk      bigint CHECK (value_mtk >= 0),
  scope_zone_ids bigint[] NOT NULL DEFAULT '{}',
  maker_user_id  bigint NOT NULL REFERENCES app.app_user(id),
  maker_role     text   NOT NULL,
  reason         text   NOT NULL CHECK (length(reason) BETWEEN 10 AND 500),
  status         text   NOT NULL DEFAULT 'pending' CHECK (status IN ('pending', 'approved', 'rejected', 'withdrawn', 'superseded', 'expired')),
  policy_version int    NOT NULL CHECK (policy_version >= 1),
  policy         jsonb  NOT NULL CHECK (jsonb_typeof(policy) = 'object'),
  levels_required int   NOT NULL CHECK (levels_required BETWEEN 1 AND 5),
  current_level  int    NOT NULL CHECK (current_level BETWEEN 1 AND 5),
  row_version    int    NOT NULL DEFAULT 1 CHECK (row_version >= 1),
  expires_at     timestamptz,
  business_date  date   NOT NULL,
  created_at     timestamptz NOT NULL DEFAULT now(),
  closed_at      timestamptz,
  closed_by      bigint REFERENCES app.app_user(id),
  close_comment  text   CHECK (length(close_comment) <= 500),
  superseded_by  bigint REFERENCES app.approval_request(id),
  applied_at     timestamptz,
  CHECK (current_level <= levels_required),
  CHECK ((status = 'pending') = (closed_at IS NULL)),
  CHECK (applied_at IS NULL OR status = 'approved')
);
CREATE UNIQUE INDEX approval_request_one_pending ON app.approval_request (subject_type, subject_id) WHERE status = 'pending';
CREATE INDEX approval_request_maker ON app.approval_request (maker_user_id, id DESC);
CREATE INDEX approval_request_status ON app.approval_request (status, id DESC);
CREATE INDEX approval_request_subject ON app.approval_request (subject_type, subject_id, id DESC);
CREATE INDEX approval_request_closed_by ON app.approval_request (closed_by);
CREATE INDEX approval_request_superseded_by ON app.approval_request (superseded_by);

CREATE TABLE app.approval_decision (
  id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  request_id    bigint NOT NULL REFERENCES app.approval_request(id),
  level         int    NOT NULL CHECK (level BETWEEN 1 AND 5),
  decision      text   NOT NULL CHECK (decision IN ('approve', 'reject')),
  decision_uuid uuid   NOT NULL UNIQUE,
  decided_by    bigint NOT NULL REFERENCES app.app_user(id),
  decider_role  text   NOT NULL,
  comment       text   CHECK (length(comment) BETWEEN 1 AND 500),
  decided_at    timestamptz NOT NULL DEFAULT now(),
  business_date date   NOT NULL,
  UNIQUE (request_id, level)
);
CREATE INDEX approval_decision_decided_by ON app.approval_decision (decided_by);

-- ---------- guards ----------
-- The maker never decides their own request, whatever the service does.
CREATE FUNCTION app.approval_decision_guard() RETURNS trigger
LANGUAGE plpgsql
AS $$
DECLARE maker bigint;
BEGIN
  SELECT maker_user_id INTO maker FROM app.approval_request WHERE id = NEW.request_id;
  IF maker IS NOT DISTINCT FROM NEW.decided_by THEN
    RAISE EXCEPTION 'app.approval_decision: the maker of a request cannot decide it (separation of duties)' USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END $$;
COMMENT ON FUNCTION app.approval_decision_guard() IS 'Refuses an approval decision whose decider is the maker of the request (separation of duties, V0250).';
CREATE TRIGGER approval_decision_guard BEFORE INSERT ON app.approval_decision
  FOR EACH ROW EXECUTE FUNCTION app.approval_decision_guard();

-- A closed request is final; what the maker submitted never changes; the level only moves up by one.
CREATE FUNCTION app.approval_request_guard() RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
  -- The one change a closed request takes: a superseded request learns which request replaced it (it is closed first, because only one request per subject may be pending).
  IF OLD.status = 'superseded' AND NEW.status = 'superseded' AND OLD.superseded_by IS NULL AND NEW.superseded_by IS NOT NULL
     AND NEW.closed_at IS NOT DISTINCT FROM OLD.closed_at AND NEW.row_version = OLD.row_version THEN
    RETURN NEW;
  END IF;
  IF OLD.status <> 'pending' THEN
    RAISE EXCEPTION 'app.approval_request: a % request is final', OLD.status USING ERRCODE = 'check_violation';
  END IF;
  IF NEW.request_uuid IS DISTINCT FROM OLD.request_uuid OR NEW.subject_type IS DISTINCT FROM OLD.subject_type OR NEW.subject_id IS DISTINCT FROM OLD.subject_id
     OR NEW.subject_version IS DISTINCT FROM OLD.subject_version OR NEW.payload IS DISTINCT FROM OLD.payload OR NEW.payload_hash IS DISTINCT FROM OLD.payload_hash
     OR NEW.maker_user_id IS DISTINCT FROM OLD.maker_user_id OR NEW.maker_role IS DISTINCT FROM OLD.maker_role OR NEW.reason IS DISTINCT FROM OLD.reason
     OR NEW.policy IS DISTINCT FROM OLD.policy OR NEW.policy_version IS DISTINCT FROM OLD.policy_version OR NEW.levels_required IS DISTINCT FROM OLD.levels_required
     OR NEW.scope_zone_ids IS DISTINCT FROM OLD.scope_zone_ids OR NEW.value_mtk IS DISTINCT FROM OLD.value_mtk OR NEW.created_at IS DISTINCT FROM OLD.created_at
     OR NEW.business_date IS DISTINCT FROM OLD.business_date OR NEW.expires_at IS DISTINCT FROM OLD.expires_at THEN
    RAISE EXCEPTION 'app.approval_request: the submitted content of a request never changes' USING ERRCODE = 'check_violation';
  END IF;
  IF NEW.current_level <> OLD.current_level AND NEW.current_level <> OLD.current_level + 1 THEN
    RAISE EXCEPTION 'app.approval_request: the level moves up by one' USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END $$;
COMMENT ON FUNCTION app.approval_request_guard() IS 'A closed approval request is final, its submitted content never changes and its level moves up by one (V0250).';
CREATE TRIGGER approval_request_guard BEFORE UPDATE ON app.approval_request
  FOR EACH ROW EXECUTE FUNCTION app.approval_request_guard();

CREATE TRIGGER approval_policy_version_append_only BEFORE UPDATE OR DELETE ON app.approval_policy_version FOR EACH ROW EXECUTE FUNCTION app.deny_mutation();
CREATE TRIGGER approval_decision_append_only BEFORE UPDATE OR DELETE ON app.approval_decision FOR EACH ROW EXECUTE FUNCTION app.deny_mutation();
CREATE TRIGGER approval_request_no_delete BEFORE DELETE ON app.approval_request FOR EACH ROW EXECUTE FUNCTION app.deny_mutation();
-- TRUNCATE skips row triggers: a statement trigger and the revoked privilege close it (V0074 pattern).
CREATE TRIGGER approval_policy_version_no_truncate BEFORE TRUNCATE ON app.approval_policy_version FOR EACH STATEMENT EXECUTE FUNCTION app.deny_mutation();
CREATE TRIGGER approval_decision_no_truncate BEFORE TRUNCATE ON app.approval_decision FOR EACH STATEMENT EXECUTE FUNCTION app.deny_mutation();
CREATE TRIGGER approval_request_no_truncate BEFORE TRUNCATE ON app.approval_request FOR EACH STATEMENT EXECUTE FUNCTION app.deny_mutation();
REVOKE UPDATE, DELETE, TRUNCATE ON app.approval_policy_version, app.approval_decision FROM PUBLIC;
REVOKE DELETE, TRUNCATE ON app.approval_request FROM PUBLIC;

UPDATE app.db_role_grant SET except_tables = except_tables || '{approval_policy_version,approval_decision}'::text[]
 WHERE role = 'api_rw' AND schema_name = 'app' AND object = '*/update'
   AND NOT ('approval_policy_version' = ANY (except_tables));

-- ---------- 4. admin module `approvals` ----------
ALTER TABLE app.user_module_grant DROP CONSTRAINT user_module_grant_module_check;   -- widened below: every old value stays allowed
ALTER TABLE app.user_module_grant ADD CONSTRAINT user_module_grant_module_check CHECK (module IN (
  'masterdata', 'routes', 'outlets', 'products', 'prices', 'users', 'targets', 'credentials', 'mdm', 'reports', 'config',
  'data_entry', 'indent', 'leaderboard', 'daily_tracking', 'support', 'discounts', 'loyalty', 'approvals')) NOT VALID;
COMMENT ON COLUMN app.user_module_grant.module IS 'Admin-portal module (contract AdminModule): masterdata, routes, outlets, products, prices, users, targets, credentials, mdm, reports, config, data_entry, indent, leaderboard, daily_tracking, support (the support desk, V0135), discounts (the discount-programme portal, V0154), loyalty (the loyalty-programme portal, V0160) or approvals (the approval inbox and policies, V0250).';

-- ---------- data dictionary ----------
COMMENT ON TABLE app.approval_policy_version IS 'Append-only versions of the approval policy of one subject type (levels, approver roles, value bands, scope rule, fallback approver, expiry), effective-dated. No row for a type = the default policy direct (no approval). A new version is made by a SUPERADMIN in the portal; requests already submitted keep the policy they were submitted under (V0250).
owner: backend:platform | capture: ONLINE | retention: audit | pii: none';
COMMENT ON COLUMN app.approval_policy_version.id IS 'Server surrogate key.';
COMMENT ON COLUMN app.approval_policy_version.subject_type IS 'Subject type key a module registered with the approval engine (for example route_target_commit).';
COMMENT ON COLUMN app.approval_policy_version.version IS 'Version number within the subject type, from 1; the If-Match value of the next change is the latest version (0 when none).';
COMMENT ON COLUMN app.approval_policy_version.mode IS 'direct (no approval, the subject commits as it does today) or maker_checker (a request waits for the levels).';
COMMENT ON COLUMN app.approval_policy_version.levels IS 'Ordered approval levels, each {"roles":[portal levels that may decide it]}; 1 to 5; empty for direct.';
COMMENT ON COLUMN app.approval_policy_version.value_bands IS 'Optional value limit bands [{"up_to_mtk":n,"levels":k}] ascending: a request whose value is up to n needs only the first k levels; above every band, all levels. Empty = all levels always.';
COMMENT ON COLUMN app.approval_policy_version.scope_rule IS 'True: an approver must have reach over the geography of the subject (national reach covers all); false: the role alone decides.';
COMMENT ON COLUMN app.approval_policy_version.distinct_approvers IS 'True (default): one person cannot sign two levels of the same request.';
COMMENT ON COLUMN app.approval_policy_version.fallback_user_id IS 'Optional user who may decide any level besides the listed roles (the guard against the one-Super-Admin deadlock); null when none.';
COMMENT ON COLUMN app.approval_policy_version.expire_after_days IS 'A pending request expires this many days after it was submitted; null = never.';
COMMENT ON COLUMN app.approval_policy_version.effective_from IS 'First business date (Asia/Dhaka) the version applies to requests submitted on or after it.';
COMMENT ON COLUMN app.approval_policy_version.change_reason IS 'Why the policy changed, 10 to 500 characters, mandatory.';
COMMENT ON COLUMN app.approval_policy_version.request_uuid IS 'Client-generated UUID of the save call; a retry of the same call answers the stored version.';
COMMENT ON COLUMN app.approval_policy_version.request_fingerprint IS 'SHA-256 (hex) of the normalised save request; a reused request_uuid with other content is told apart (409).';
COMMENT ON COLUMN app.approval_policy_version.created_by IS 'SUPERADMIN (app.app_user) who saved the version.';
COMMENT ON COLUMN app.approval_policy_version.created_at IS 'UTC instant the version was saved.';
COMMENT ON COLUMN app.approval_policy_version.business_date IS 'Asia/Dhaka business date of the save.';

COMMENT ON TABLE app.approval_request IS 'One maker-checker approval request: a snapshot of what the maker wants to commit (payload and its hash), the policy it was submitted under, the level it waits at and its status. At most one pending request per subject. Closed requests are final (V0250).
owner: backend:platform | capture: ONLINE | retention: audit | pii: none';
COMMENT ON COLUMN app.approval_request.id IS 'Server surrogate key.';
COMMENT ON COLUMN app.approval_request.request_uuid IS 'Client-generated UUID v4 of the submission; the same uuid with the same content answers the stored request (idempotent), other content is 409.';
COMMENT ON COLUMN app.approval_request.subject_type IS 'Subject type key a module registered with the approval engine.';
COMMENT ON COLUMN app.approval_request.subject_id IS 'Id of the subject the module understands (for example a batch uuid), at most 64 characters.';
COMMENT ON COLUMN app.approval_request.subject_version IS 'Version of the subject the request was made against, when the subject has one; null when none.';
COMMENT ON COLUMN app.approval_request.payload IS 'Snapshot of what the final approval applies (module-defined JSON, no personal text); null when the subject keeps its own draft.';
COMMENT ON COLUMN app.approval_request.payload_hash IS 'SHA-256 (hex) of the canonical payload; the decision is refused when the subject no longer matches it.';
COMMENT ON COLUMN app.approval_request.summary IS 'Small JSON object the module supplies for the inbox and the detail page (counts, labels, totals); no personal text.';
COMMENT ON COLUMN app.approval_request.value_mtk IS 'Value of the subject in integer milli-taka for the policy value bands; null when it has none.';
COMMENT ON COLUMN app.approval_request.scope_zone_ids IS 'Zones (app.zone ids) the subject concerns; empty = national or no geography. Used by the scope rule.';
COMMENT ON COLUMN app.approval_request.maker_user_id IS 'User (app.app_user) who submitted the request; never allowed to decide it.';
COMMENT ON COLUMN app.approval_request.maker_role IS 'Role of the maker at submission.';
COMMENT ON COLUMN app.approval_request.reason IS 'Why the maker asks for the change, 10 to 500 characters, mandatory.';
COMMENT ON COLUMN app.approval_request.status IS 'pending, approved, rejected, withdrawn (by the maker), superseded (by a newer request of the same maker for the same subject) or expired.';
COMMENT ON COLUMN app.approval_request.policy_version IS 'Version of the subject type''s policy the request was submitted under (app.approval_policy_version.version).';
COMMENT ON COLUMN app.approval_request.policy IS 'The policy as it was when submitted (levels, roles, scope rule, fallback); later policy changes do not alter this request.';
COMMENT ON COLUMN app.approval_request.levels_required IS 'Number of levels this request needs (all levels, or fewer by a value band).';
COMMENT ON COLUMN app.approval_request.current_level IS 'Level the request waits at, from 1; stays at levels_required once the last level approved.';
COMMENT ON COLUMN app.approval_request.row_version IS 'Optimistic-concurrency version (If-Match); increases with every change of the request.';
COMMENT ON COLUMN app.approval_request.expires_at IS 'UTC instant a pending request expires; null = never.';
COMMENT ON COLUMN app.approval_request.business_date IS 'Asia/Dhaka business date of the submission.';
COMMENT ON COLUMN app.approval_request.created_at IS 'UTC instant of the submission.';
COMMENT ON COLUMN app.approval_request.closed_at IS 'UTC instant the request left pending; null while pending.';
COMMENT ON COLUMN app.approval_request.closed_by IS 'User who closed it (the last decider, the maker on withdraw or supersede); null for expiry.';
COMMENT ON COLUMN app.approval_request.close_comment IS 'Comment given when the request was closed; null when none.';
COMMENT ON COLUMN app.approval_request.superseded_by IS 'The request that replaced this one when its status is superseded.';
COMMENT ON COLUMN app.approval_request.applied_at IS 'UTC instant the subject''s apply ran in the same transaction as the final approval; null otherwise.';

COMMENT ON TABLE app.approval_decision IS 'Append-only decisions of an approval request, at most one per level; the maker never appears as a decider (trigger).
owner: backend:platform | capture: ONLINE | retention: audit | pii: none';
COMMENT ON COLUMN app.approval_decision.id IS 'Server surrogate key.';
COMMENT ON COLUMN app.approval_decision.request_id IS 'Approval request (app.approval_request.id).';
COMMENT ON COLUMN app.approval_decision.level IS 'Level decided, from 1.';
COMMENT ON COLUMN app.approval_decision.decision IS 'approve or reject.';
COMMENT ON COLUMN app.approval_decision.decision_uuid IS 'Client-generated UUID of the decide call; a retry answers the stored decision (idempotent).';
COMMENT ON COLUMN app.approval_decision.decided_by IS 'User (app.app_user) who decided; never the maker.';
COMMENT ON COLUMN app.approval_decision.decider_role IS 'Role of the decider at the time.';
COMMENT ON COLUMN app.approval_decision.comment IS 'Comment of the decider, 1 to 500 characters; null when none (required for a rejection).';
COMMENT ON COLUMN app.approval_decision.decided_at IS 'UTC instant of the decision.';
COMMENT ON COLUMN app.approval_decision.business_date IS 'Asia/Dhaka business date of the decision.';

SELECT app.apply_db_role_grants();
