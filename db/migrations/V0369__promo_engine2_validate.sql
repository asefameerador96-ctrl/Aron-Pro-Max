-- V0369 validates what V0367 and V0368 added NOT VALID (separate transaction, squawk rule).
SET lock_timeout = '5s';
ALTER TABLE app.offer VALIDATE CONSTRAINT offer_reissued_from_fk;
ALTER TABLE app.memo_discount VALIDATE CONSTRAINT memo_discount_gift_fk;
ALTER TABLE app.memo_discount VALIDATE CONSTRAINT memo_discount_ladder_shape;

SELECT app.apply_db_role_grants();
