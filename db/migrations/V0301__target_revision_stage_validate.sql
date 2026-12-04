-- V0301 validates what V0300 added NOT VALID (separate transaction, squawk rule). app.target_revision holds no rows, so every constraint passes at once.
SET lock_timeout = '5s';
ALTER TABLE app.target_revision VALIDATE CONSTRAINT target_revision_status_check;
ALTER TABLE app.target_revision VALIDATE CONSTRAINT target_revision_lines_count_check;
ALTER TABLE app.target_revision VALIDATE CONSTRAINT target_revision_scope_summary_check;
ALTER TABLE app.target_revision VALIDATE CONSTRAINT target_revision_approval_request_fk;
