-- V0330 validates what V0329 added NOT VALID (separate transaction, squawk rule). app.target holds no rows, so the constraint passes at once.
SET lock_timeout = '5s';
ALTER TABLE app.target VALIDATE CONSTRAINT target_scope_type_check;
