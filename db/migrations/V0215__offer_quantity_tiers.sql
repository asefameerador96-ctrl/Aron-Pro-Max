-- V0215 quantity tiers on an offer version (lane promo-slabs, D-PROMO-SLAB-01, contract 1.32.0). Forward-only; no data change, no new column, no view change.
-- A percent, per-unit or same-SKU free-goods offer may carry ordered quantity tiers, stored in the existing app.offer_version.rule jsonb as
--   {"tiers":[{"from_qty_base":10,"to_qty_base":49,"discount_bp":100}, ..., {"from_qty_base":100,"to_qty_base":null,"discount_bp":500}]}
-- (each tier carries exactly the one benefit its offer type uses). The tiers are validated by the server at save and publish (overlap, gap, order, open top tier); the
-- database only keeps the shape coherent. A tiered version has NO flat rate: the V0003 CHECKs that demanded discount_bp, discount_mtk_per_unit or reward_qty_base on every
-- version are replaced by ones that accept the tier list instead, and a version with tiers must leave its flat rate members empty (the calculator ignores a version that
-- mixes them, so the database refuses it rather than let it be stored and never apply).
SET lock_timeout = '5s';

DO $$
DECLARE c record; dropped int := 0;
BEGIN
  FOR c IN
    SELECT conname FROM pg_constraint
     WHERE conrelid = 'app.offer_version'::regclass AND contype = 'c'
       AND (pg_get_constraintdef(oid) LIKE '%discount_bp IS NOT NULL%'
         OR pg_get_constraintdef(oid) LIKE '%discount_mtk_per_unit IS NOT NULL%'
         OR pg_get_constraintdef(oid) LIKE '%reward_sku_id IS NOT NULL%')
  LOOP
    EXECUTE format('ALTER TABLE app.offer_version DROP CONSTRAINT %I', c.conname);
    dropped := dropped + 1;
  END LOOP;
  IF dropped <> 3 THEN
    RAISE EXCEPTION 'V0215 expected to replace the 3 V0003 rate CHECKs of app.offer_version, found %', dropped;
  END IF;
END $$;

-- A CHECK passes on NULL, and `jsonb_typeof(rule -> 'tiers')` is NULL when there are no tiers, so each test of it is wrapped in COALESCE(.., false).
ALTER TABLE app.offer_version
  ADD CONSTRAINT offer_version_pct_rate CHECK (offer_type <> 'pct_discount' OR discount_bp IS NOT NULL OR COALESCE(jsonb_typeof(rule -> 'tiers') = 'array', false)) NOT VALID,
  ADD CONSTRAINT offer_version_per_unit_rate CHECK (offer_type <> 'amount_per_unit' OR discount_mtk_per_unit IS NOT NULL OR COALESCE(jsonb_typeof(rule -> 'tiers') = 'array', false)) NOT VALID,
  ADD CONSTRAINT offer_version_reward CHECK (
    offer_type NOT IN ('free_qty', 'drp_slide')
    OR (reward_sku_id IS NOT NULL AND threshold_qty_base IS NOT NULL AND (reward_qty_base IS NOT NULL OR COALESCE(jsonb_typeof(rule -> 'tiers') = 'array', false)))) NOT VALID,
  ADD CONSTRAINT offer_version_tiers_exclusive CHECK (
    rule -> 'tiers' IS NULL
    OR (CASE WHEN jsonb_typeof(rule -> 'tiers') = 'array' THEN jsonb_array_length(rule -> 'tiers') BETWEEN 1 AND 20 ELSE false END
        AND discount_bp IS NULL AND discount_mtk_per_unit IS NULL AND reward_qty_base IS NULL)) NOT VALID;

-- The four constraints are NOT VALID here (squawk: NOT VALID and VALIDATE in one transaction would block reads); V0216 validates them. A NOT VALID CHECK already
-- applies to every new and changed row, and the table is append-only, so nothing can slip in between.
