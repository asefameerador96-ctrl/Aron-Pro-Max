-- V0381 an approval request may be recorded under the built-in default policy of its subject (lane targets-parity, D-TARGET-SET-03).
-- A subject can now ship a default chain (territory_target_set: DMO, Wing Manager, Target Portal Owner) that is in force until the portal stores a policy version;
-- such a request stores policy_version 0 with the policy snapshot, as every request does. The CHECK is replaced NOT VALID (squawk rule) and validated by V0382;
-- every existing row has a version of 1 or more, so it passes.
SET lock_timeout = '5s';

ALTER TABLE app.approval_request DROP CONSTRAINT approval_request_policy_version_check;
ALTER TABLE app.approval_request ADD CONSTRAINT approval_request_policy_version_check CHECK (policy_version >= 0) NOT VALID;

COMMENT ON COLUMN app.approval_request.policy_version IS 'Version of the policy the request was submitted under (app.approval_policy_version.version); 0 = the built-in default policy of the subject type (no stored version yet).';

SELECT app.apply_db_role_grants();
