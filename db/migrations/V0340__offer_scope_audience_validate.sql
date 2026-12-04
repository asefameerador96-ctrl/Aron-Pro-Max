-- V0340 validates what V0339 added NOT VALID (separate transaction, squawk rule).
SET lock_timeout = '5s';
ALTER TABLE app.offer_version_scope VALIDATE CONSTRAINT offer_version_scope_node_type_check;

SELECT app.apply_db_role_grants();
