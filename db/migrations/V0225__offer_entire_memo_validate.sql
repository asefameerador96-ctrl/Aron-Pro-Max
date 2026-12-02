-- V0225 validates what V0224 added NOT VALID (separate transaction, squawk rule). Every existing row satisfies it: no version has a `min_memo_value_mtk` rule member yet.
SET lock_timeout = '5s';
ALTER TABLE app.offer_version VALIDATE CONSTRAINT offer_version_memo_min_shape;
