-- V0366 validates what V0365 added NOT VALID (separate transaction, squawk rule).
SET lock_timeout = '5s';
ALTER TABLE app.offer_version VALIDATE CONSTRAINT offer_version_offer_type_check;
ALTER TABLE app.offer_version VALIDATE CONSTRAINT offer_version_stacking_check;
ALTER TABLE app.offer_version VALIDATE CONSTRAINT offer_version_ladder_shape;

SELECT app.apply_db_role_grants();
