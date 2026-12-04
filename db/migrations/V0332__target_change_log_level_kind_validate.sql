-- V0332 validates what V0331 added NOT VALID (separate transaction, squawk rule).
SET lock_timeout = '5s';
ALTER TABLE app.target_change_log VALIDATE CONSTRAINT target_change_log_kind_check;
