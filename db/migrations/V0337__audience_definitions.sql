-- V0337 audience definitions (lane audience-rules, D-AUDIENCE-01..06, contract 1.57.0).
-- An audience is a named rule that picks outlets by what they bought: "at least X base units of brand Y in each of the last N months".
-- An offer version is limited to an audience through a scope node ('audience', app.audience_def_version.id), added by V0339.
-- 1. app.audience_def: one row per audience key (the stable identity; never deleted).
-- 2. app.audience_def_version: one row per published version, never edited. A row is written only by a direct apply or by the final approval
--    of the approval engine (subject audience_publish), so every stored version is published (the app.kpi_def_version pattern, V0313).
--    The rule is a typed condition tree over a FIXED catalogue of server measures (AudienceMeasures in backend/platform); the ids and thresholds
--    are data and never an expression. Nothing here is free-form SQL.
-- The membership of a version is computed once and frozen (app.audience_run, app.audience_member, V0338).
-- Both tables are insert-only: row and TRUNCATE triggers on app.deny_mutation(), the privileges revoked, and api_rw's '*/update' row excludes them.
SET lock_timeout = '5s';

CREATE TABLE app.audience_def (
  id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  def_key    text NOT NULL UNIQUE CHECK (def_key ~ '^[a-z][a-z0-9_]{1,39}$'),
  created_at timestamptz NOT NULL DEFAULT now(),
  created_by bigint REFERENCES app.app_user(id)
);
CREATE INDEX audience_def_created_by ON app.audience_def (created_by);

CREATE TABLE app.audience_def_version (
  id                  bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  audience_def_id     bigint NOT NULL REFERENCES app.audience_def(id),
  version             int    NOT NULL CHECK (version >= 1),
  label_en            text   NOT NULL CHECK (char_length(label_en) BETWEEN 1 AND 80),
  label_bn            text   CHECK (char_length(label_bn) BETWEEN 1 AND 80),
  tree                jsonb  NOT NULL CHECK (jsonb_typeof(tree) = 'object'),
  lookback_months     smallint NOT NULL CHECK (lookback_months BETWEEN 1 AND 6),
  content_sha256      bytea  NOT NULL,
  change_reason       text   NOT NULL CHECK (char_length(change_reason) BETWEEN 10 AND 500),
  request_uuid        uuid   NOT NULL UNIQUE,
  approval_request_id bigint REFERENCES app.approval_request(id),
  created_by          bigint REFERENCES app.app_user(id),
  created_at          timestamptz NOT NULL DEFAULT now(),
  UNIQUE (audience_def_id, version)
);
CREATE INDEX audience_def_version_approval ON app.audience_def_version (approval_request_id);
CREATE INDEX audience_def_version_created_by ON app.audience_def_version (created_by);

CREATE TRIGGER audience_def_immutable BEFORE UPDATE OR DELETE ON app.audience_def FOR EACH ROW EXECUTE FUNCTION app.deny_mutation();
-- TRUNCATE skips row triggers: a statement trigger and the revoked privilege close it (V0074 pattern).
CREATE TRIGGER audience_def_no_truncate BEFORE TRUNCATE ON app.audience_def FOR EACH STATEMENT EXECUTE FUNCTION app.deny_mutation();
REVOKE UPDATE, DELETE, TRUNCATE ON app.audience_def FROM PUBLIC;
UPDATE app.db_role_grant SET except_tables = except_tables || '{audience_def}'::text[]
 WHERE role = 'api_rw' AND schema_name = 'app' AND object = '*/update'
   AND NOT ('audience_def' = ANY (except_tables));

CREATE TRIGGER audience_def_version_immutable BEFORE UPDATE OR DELETE ON app.audience_def_version FOR EACH ROW EXECUTE FUNCTION app.deny_mutation();
CREATE TRIGGER audience_def_version_no_truncate BEFORE TRUNCATE ON app.audience_def_version FOR EACH STATEMENT EXECUTE FUNCTION app.deny_mutation();
REVOKE UPDATE, DELETE, TRUNCATE ON app.audience_def_version FROM PUBLIC;
UPDATE app.db_role_grant SET except_tables = except_tables || '{audience_def_version}'::text[]
 WHERE role = 'api_rw' AND schema_name = 'app' AND object = '*/update'
   AND NOT ('audience_def_version' = ANY (except_tables));

-- ---------- data dictionary ----------
COMMENT ON TABLE app.audience_def IS 'Identity of an audience (the key). An audience is a named rule that picks outlets by what they bought; its versions are in app.audience_def_version. A row is never changed or deleted (V0337).
owner: backend:masterdata | capture: ONLINE | retention: master | pii: none';
COMMENT ON COLUMN app.audience_def.id IS 'Server surrogate key.';
COMMENT ON COLUMN app.audience_def.def_key IS 'Stable key, lower case letters, digits and underscore, 2 to 40 characters; unique.';
COMMENT ON COLUMN app.audience_def.created_at IS 'UTC instant the key was first created.';
COMMENT ON COLUMN app.audience_def.created_by IS 'User (app.app_user) who created the key (the maker when the creation went through approval).';

COMMENT ON TABLE app.audience_def_version IS 'One published version of an audience: labels, the condition tree over the fixed measure catalogue and the lookback in months. Written once, by a direct apply or by the final approval (subject audience_publish), and never edited. Its id is the node_id of an offer scope node of type audience; its outlets are frozen in app.audience_run and app.audience_member (V0337).
owner: backend:masterdata | capture: ONLINE | retention: master | pii: none';
COMMENT ON COLUMN app.audience_def_version.id IS 'Server surrogate key; the node_id of an app.offer_version_scope row with node_type audience.';
COMMENT ON COLUMN app.audience_def_version.audience_def_id IS 'The audience (app.audience_def).';
COMMENT ON COLUMN app.audience_def_version.version IS 'Version number of the audience, 1 upwards; unique per audience.';
COMMENT ON COLUMN app.audience_def_version.label_en IS 'English label, 1 to 80 characters.';
COMMENT ON COLUMN app.audience_def_version.label_bn IS 'Bangla label, 1 to 80 characters; null when none.';
COMMENT ON COLUMN app.audience_def_version.tree IS 'Condition tree as a JSON object {op: all, items: [leaf]}, 1 to 4 leaves, all of which must hold. A leaf is {measure, ids, mode, threshold}: a measure of the fixed catalogue (brand_qty, sku_qty), the brand or SKU ids, every_month or total, and the least quantity in base units. Never an expression.';
COMMENT ON COLUMN app.audience_def_version.lookback_months IS 'Number of complete Asia/Dhaka months before the as-of month the rule looks at, 1 to 6.';
COMMENT ON COLUMN app.audience_def_version.content_sha256 IS 'SHA-256 of the canonical content of the request; the same request uuid with other content is a conflict.';
COMMENT ON COLUMN app.audience_def_version.change_reason IS 'Why the version was made (10 to 500 characters), as the maker gave it.';
COMMENT ON COLUMN app.audience_def_version.request_uuid IS 'Idempotency key: the client request uuid; unique, so a retried call returns this version instead of writing another.';
COMMENT ON COLUMN app.audience_def_version.approval_request_id IS 'Approval request (app.approval_request) whose final approval wrote the version; null for a direct commit.';
COMMENT ON COLUMN app.audience_def_version.created_by IS 'The maker (the user who submitted the version).';
COMMENT ON COLUMN app.audience_def_version.created_at IS 'UTC instant the version was written.';

SELECT app.apply_db_role_grants();
