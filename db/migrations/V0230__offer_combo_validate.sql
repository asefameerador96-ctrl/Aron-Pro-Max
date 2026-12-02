-- V0230 validates what V0229 added NOT VALID (separate transaction, squawk rule). Every existing row satisfies both: a version before combo has no `combo`, `per_set` or `max_sets` rule member,
-- and the replaced reward CHECK only gained an alternative (a combo) for a free_qty version with no threshold, which no earlier version is.
SET lock_timeout = '5s';
ALTER TABLE app.offer_version VALIDATE CONSTRAINT offer_version_reward;
ALTER TABLE app.offer_version VALIDATE CONSTRAINT offer_version_combo_shape;
