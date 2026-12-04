-- V0338 audience runs and members (lane audience-rules, D-AUDIENCE-01..06, contract 1.57.0).
-- The membership of an audience version (app.audience_def_version, V0337) is computed ONCE by the materialise job and then frozen:
-- 1. app.audience_run: exactly one row per audience version (UNIQUE audience_version_id): the as-of month, the window, the outcome
--    (complete or refused, with the refusal code), the counts, the hash of the member ids and the freshness watermark of the aggregate read.
--    A refused run is final for its version; a new version is published instead. There is no re-roll and no date dimension, so a past
--    memo is never judged against another membership.
-- 2. app.audience_member: the outlets of a complete run, each with the monthly figures that made it a member (evidence).
-- An offer may name only a version whose run is complete; the bundle and the server re-check read the same frozen rows.
-- Both tables are insert-only: row and TRUNCATE triggers on app.deny_mutation(), the privileges revoked, and api_rw's '*/update' row excludes them.
-- Grants: api_rw already holds SELECT and INSERT on every app table; the worker (worker_rw, and so jobs_rw) gets INSERT on both tables for
-- the materialise job (V0149 pattern; WorkerGrantsTest lists them).
SET lock_timeout = '5s';

CREATE TABLE app.audience_run (
  id                  bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  audience_version_id bigint NOT NULL UNIQUE REFERENCES app.audience_def_version(id),
  as_of_month         date   NOT NULL CHECK (extract(day FROM as_of_month) = 1),
  window_from         date   NOT NULL,
  window_to           date   NOT NULL,
  status              text   NOT NULL CHECK (status IN ('complete', 'refused')),
  refusal_code        text,
  member_count        int    NOT NULL CHECK (member_count >= 0),
  evaluated_outlets   int    NOT NULL,
  members_sha256      bytea  NOT NULL,
  watermark_at        timestamptz,
  created_at          timestamptz NOT NULL DEFAULT now(),
  CHECK ((status = 'refused') = (refusal_code IS NOT NULL))
);

CREATE TABLE app.audience_member (
  run_id    bigint NOT NULL REFERENCES app.audience_run(id),
  outlet_id bigint NOT NULL REFERENCES app.outlet(id),
  evidence  jsonb  NOT NULL,
  PRIMARY KEY (run_id, outlet_id)
);
CREATE INDEX audience_member_outlet ON app.audience_member (outlet_id, run_id);

CREATE TRIGGER audience_run_immutable BEFORE UPDATE OR DELETE ON app.audience_run FOR EACH ROW EXECUTE FUNCTION app.deny_mutation();
-- TRUNCATE skips row triggers: a statement trigger and the revoked privilege close it (V0074 pattern).
CREATE TRIGGER audience_run_no_truncate BEFORE TRUNCATE ON app.audience_run FOR EACH STATEMENT EXECUTE FUNCTION app.deny_mutation();
REVOKE UPDATE, DELETE, TRUNCATE ON app.audience_run FROM PUBLIC;
UPDATE app.db_role_grant SET except_tables = except_tables || '{audience_run}'::text[]
 WHERE role = 'api_rw' AND schema_name = 'app' AND object = '*/update'
   AND NOT ('audience_run' = ANY (except_tables));

CREATE TRIGGER audience_member_immutable BEFORE UPDATE OR DELETE ON app.audience_member FOR EACH ROW EXECUTE FUNCTION app.deny_mutation();
CREATE TRIGGER audience_member_no_truncate BEFORE TRUNCATE ON app.audience_member FOR EACH STATEMENT EXECUTE FUNCTION app.deny_mutation();
REVOKE UPDATE, DELETE, TRUNCATE ON app.audience_member FROM PUBLIC;
UPDATE app.db_role_grant SET except_tables = except_tables || '{audience_member}'::text[]
 WHERE role = 'api_rw' AND schema_name = 'app' AND object = '*/update'
   AND NOT ('audience_member' = ANY (except_tables));

INSERT INTO app.db_role_grant (role, schema_name, object, privileges, except_tables, note) VALUES
  ('worker_rw', 'app', 'audience_run', 'INSERT', '{}', 'the audience materialise job writes the one run of an audience version (V0338)'),
  ('worker_rw', 'app', 'audience_member', 'INSERT', '{}', 'the audience materialise job writes the members of a run (V0338)');

-- ---------- data dictionary ----------
COMMENT ON TABLE app.audience_run IS 'The one evaluation of an audience version (app.audience_def_version): as-of month, window, outcome, counts and the freshness of the data read. Written once by the materialise job and never changed, so the membership of a version is frozen; a refused run is final and a new version is published instead (V0338).
owner: backend:sync | capture: SERVER | retention: master | pii: none';
COMMENT ON COLUMN app.audience_run.id IS 'Server surrogate key.';
COMMENT ON COLUMN app.audience_run.audience_version_id IS 'Audience version (app.audience_def_version) the run evaluated; unique, one run per version.';
COMMENT ON COLUMN app.audience_run.as_of_month IS 'First day of the Asia/Dhaka month the run was evaluated as of; the window is the complete months before it.';
COMMENT ON COLUMN app.audience_run.window_from IS 'First business date (Asia/Dhaka) of the window: the first day of the earliest month looked at.';
COMMENT ON COLUMN app.audience_run.window_to IS 'Business date (Asia/Dhaka) the window ends before (exclusive): the first day of the as-of month.';
COMMENT ON COLUMN app.audience_run.status IS 'complete (the members are in app.audience_member; an offer may name the version) or refused (no members; see refusal_code).';
COMMENT ON COLUMN app.audience_run.refusal_code IS 'Why the run was refused, for example mixed_units, aggregates_not_ready or too_many_members; null for a complete run.';
COMMENT ON COLUMN app.audience_run.member_count IS 'Number of member outlets; 0 for a refused run.';
COMMENT ON COLUMN app.audience_run.evaluated_outlets IS 'Number of active outlets (app.outlet) the rule was evaluated over.';
COMMENT ON COLUMN app.audience_run.members_sha256 IS 'SHA-256 of the sorted member outlet ids (of the empty string when there are none).';
COMMENT ON COLUMN app.audience_run.watermark_at IS 'Freshness of the aggregate read (dw.summary_freshness.last_updated_at of agg_daily_outlet_sku) at the run; null when no freshness row existed.';
COMMENT ON COLUMN app.audience_run.created_at IS 'UTC instant the run was written.';

COMMENT ON TABLE app.audience_member IS 'The outlets of a complete audience run (app.audience_run), each with the figures that made it a member. Written once with the run and never changed; the bundle and the server re-check of an offer limited to the audience read these rows (V0338).
owner: backend:sync | capture: SERVER | retention: master | pii: none';
COMMENT ON COLUMN app.audience_member.run_id IS 'Run (app.audience_run) the outlet is a member of.';
COMMENT ON COLUMN app.audience_member.outlet_id IS 'Member outlet (app.outlet).';
COMMENT ON COLUMN app.audience_member.evidence IS 'Figures behind the membership as JSON {n, leaves: [{i, months: [..], total}]}: the lookback n, and per leaf i of the tree the quantity in base units of each month of the window and their total. No personal text.';

SELECT app.apply_db_role_grants();
