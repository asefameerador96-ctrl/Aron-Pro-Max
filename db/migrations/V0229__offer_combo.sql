-- V0229 Combo offers (lane promo-combo, D-PROMO-COMBO-01, contract 1.38.0). Forward-only; no data change, no new column, no view change.
-- A combo is a memo-level offer (app.offer_version.level = 'memo') whose condition is a list of SKUs with quantities that must ALL be bought together in one memo. The list and its two
-- optional parameters are stored in the existing rule jsonb:
--   {"combo":[{"sku_id":1,"qty_base":20},{"sku_id":2,"qty_base":10}], "per_set":true, "max_sets":3}
-- (2 to 10 items; `per_set` true = the benefit applies once per complete set, bounded by `max_sets`; both absent = once). The benefit is the usual percent (discount_bp), amount per set
-- (discount_mtk_per_unit) or free goods (reward_sku_id and reward_qty_base per set). The server validates the rest at save and publish (distinct SKUs, no threshold, no qualifying products);
-- the database keeps the shape coherent: a combo is an array of 2 to 10 items on a memo-level version with no quantity threshold, and per_set / max_sets only exist beside a combo.
-- A free-goods combo has no `threshold_qty_base` (the V0215 CHECK demanded one on every free_qty version), so that CHECK is replaced by one that accepts a combo instead.
-- A CHECK passes on NULL, so a version with none of these members is untouched.
SET lock_timeout = '5s';

ALTER TABLE app.offer_version DROP CONSTRAINT offer_version_reward;

ALTER TABLE app.offer_version
  ADD CONSTRAINT offer_version_reward CHECK (
    offer_type NOT IN ('free_qty', 'drp_slide')
    OR (reward_sku_id IS NOT NULL
        AND (threshold_qty_base IS NOT NULL OR (offer_type = 'free_qty' AND COALESCE(jsonb_typeof(rule -> 'combo') = 'array', false)))
        AND (reward_qty_base IS NOT NULL OR COALESCE(jsonb_typeof(rule -> 'tiers') = 'array', false)))) NOT VALID,
  ADD CONSTRAINT offer_version_combo_shape CHECK (
    (rule -> 'combo' IS NULL AND rule -> 'per_set' IS NULL AND rule -> 'max_sets' IS NULL)
    OR COALESCE(
         jsonb_typeof(rule -> 'combo') = 'array'
         AND jsonb_array_length(rule -> 'combo') BETWEEN 2 AND 10
         AND level = 'memo'
         AND threshold_qty_base IS NULL
         AND (rule -> 'per_set' IS NULL OR jsonb_typeof(rule -> 'per_set') = 'boolean')
         AND (rule -> 'max_sets' IS NULL OR jsonb_typeof(rule -> 'max_sets') = 'number'),
         false)) NOT VALID;
-- NOT VALID here (squawk: NOT VALID and VALIDATE in one transaction would block reads); V0230 validates both. A NOT VALID CHECK already applies to every new row, and the table is append-only.
