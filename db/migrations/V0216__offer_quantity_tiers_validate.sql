-- V0216 validates what V0215 added NOT VALID (separate transaction, squawk rule). Every existing row satisfies them: a version before the tiers has a flat rate (or a free-goods reward)
-- exactly as the V0003 CHECKs demanded, and no version has a `tiers` rule yet.
SET lock_timeout = '5s';
ALTER TABLE app.offer_version VALIDATE CONSTRAINT offer_version_pct_rate;
ALTER TABLE app.offer_version VALIDATE CONSTRAINT offer_version_per_unit_rate;
ALTER TABLE app.offer_version VALIDATE CONSTRAINT offer_version_reward;
ALTER TABLE app.offer_version VALIDATE CONSTRAINT offer_version_tiers_exclusive;
