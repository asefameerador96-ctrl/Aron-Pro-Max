-- V0300 target revisions become the staging area of the zone and route product targets (lane target-portal, D-TARGET-PORTAL-04; contract putTargets,
-- listTargetRevisions, decideTargetRevision; the V0005 tables app.target_set, app.target_revision and app.target were empty and unread until now).
-- A write (PUT /v1/admin/targets) stores its validated lines as a revision with status pending_approval, then submits it to the approval engine as the
-- subject `target_revision`; under the direct policy (the default) it is applied in the same transaction. Applying supersedes the live rows of the same
-- key (app.target.superseded_by_revision_id) and inserts the new ones, so history is kept. A revision closed without a decision (withdrawn, expired,
-- replaced) is `superseded`; a rejected one is `rejected`. Additive only: every new column has a default and the table holds no rows. The CHECK and the
-- foreign key are added NOT VALID here and validated by V0301 (separate transaction, squawk rule).
SET lock_timeout = '5s';

ALTER TABLE app.target_revision
  ADD COLUMN status text NOT NULL DEFAULT 'approved',
  ADD COLUMN lines jsonb,
  ADD COLUMN lines_count int NOT NULL DEFAULT 0,
  ADD COLUMN scope_summary text,
  ADD COLUMN approval_request_id bigint,
  ADD COLUMN applied_at timestamptz;
ALTER TABLE app.target_revision
  ADD CONSTRAINT target_revision_status_check CHECK (status IN ('pending_approval', 'approved', 'rejected', 'superseded')) NOT VALID,
  ADD CONSTRAINT target_revision_lines_count_check CHECK (lines_count BETWEEN 0 AND 20000) NOT VALID,
  ADD CONSTRAINT target_revision_scope_summary_check CHECK (length(scope_summary) <= 200) NOT VALID,
  ADD CONSTRAINT target_revision_approval_request_fk FOREIGN KEY (approval_request_id) REFERENCES app.approval_request(id) NOT VALID;
-- The table holds no rows and the migration runs in one transaction (CONCURRENTLY is not possible there); lock_timeout above bounds the wait.
-- squawk-ignore require-concurrent-index-creation
CREATE INDEX target_revision_status ON app.target_revision (status, id DESC);
-- squawk-ignore require-concurrent-index-creation
CREATE INDEX target_revision_request ON app.target_revision (approval_request_id);
-- squawk-ignore require-concurrent-index-creation
CREATE INDEX target_revision_created_by ON app.target_revision (created_by);

COMMENT ON COLUMN app.target_revision.status IS 'pending_approval (waits in the approval engine), approved (applied to app.target), rejected, or superseded (closed without a decision or replaced).';
COMMENT ON COLUMN app.target_revision.lines IS 'The validated lines of the revision as submitted (JSON array); the approval request keeps the same content with its hash.';
COMMENT ON COLUMN app.target_revision.lines_count IS 'Number of lines in the revision.';
COMMENT ON COLUMN app.target_revision.scope_summary IS 'Short text of the scopes the lines touch (for the approval list), at most 200 characters.';
COMMENT ON COLUMN app.target_revision.approval_request_id IS 'Approval request of the revision; null under the direct policy.';
COMMENT ON COLUMN app.target_revision.applied_at IS 'UTC instant the revision was applied to app.target; null until then.';

SELECT app.apply_db_role_grants();
