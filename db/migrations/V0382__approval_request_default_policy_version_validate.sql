-- V0382 validates what V0381 added NOT VALID (separate transaction, squawk rule).
SET lock_timeout = '5s';
ALTER TABLE app.approval_request VALIDATE CONSTRAINT approval_request_policy_version_check;
