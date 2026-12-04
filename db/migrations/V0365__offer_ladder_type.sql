-- V0365 ladder offers (lane promo-engine-2, D-PROMO2-01, contract 1.59.0). Forward-only; no data change.
-- app.offer_version gains the offer type 'ladder' (a ladder of quantity tiers, each paid once or per whole block, each with one to three benefits: cash, free units of a SKU,
-- gift pieces or a prize drawn from a weighted list) and the stacking 'additive' ("always adds": given on top of whatever else applies, never below what the memo costs).
-- A ladder is stored in the existing rule jsonb as {"scheme": {...}} (the contract's LadderRule); the server validates the scheme at save and publish with the shared rules
-- (PromoSchemes.validate). The database only keeps the row coherent: a ladder has a scheme object with a tiers array and none of the typed rate columns, is stored at memo
-- level and is exclusive or additive; no other type carries a scheme; an additive offer of an old type is a line offer.
-- The two unnamed inline CHECKs of V0003 (PostgreSQL named them offer_version_offer_type_check and offer_version_stacking_check) are replaced NOT VALID (squawk rule) and
-- validated by V0366; every existing row has an old type and an old stacking, so it passes.
SET lock_timeout = '5s';

ALTER TABLE app.offer_version DROP CONSTRAINT offer_version_offer_type_check;
ALTER TABLE app.offer_version ADD CONSTRAINT offer_version_offer_type_check
  CHECK (offer_type IN ('pct_discount','amount_per_unit','free_qty','drp_slide','ladder')) NOT VALID;
ALTER TABLE app.offer_version DROP CONSTRAINT offer_version_stacking_check;
ALTER TABLE app.offer_version ADD CONSTRAINT offer_version_stacking_check
  CHECK (stacking IN ('exclusive','stackable','additive')) NOT VALID;
ALTER TABLE app.offer_version
  ADD CONSTRAINT offer_version_ladder_shape CHECK (
    (offer_type = 'ladder') = COALESCE(jsonb_typeof(rule -> 'scheme') = 'object', false)
    AND (offer_type <> 'ladder'
         OR (level = 'memo' AND stacking IN ('exclusive', 'additive') AND threshold_qty_base IS NULL AND discount_bp IS NULL AND discount_mtk_per_unit IS NULL
             AND reward_sku_id IS NULL AND reward_qty_base IS NULL AND COALESCE(jsonb_typeof(rule #> '{scheme,tiers}') = 'array', false)))
    AND (stacking <> 'additive' OR offer_type = 'ladder' OR level = 'line')) NOT VALID;

COMMENT ON COLUMN app.offer_version.offer_type IS 'Type of the offer: pct_discount, amount_per_unit, free_qty, drp_slide, or ladder (V0365: a ladder of quantity tiers held in rule -> scheme).';
COMMENT ON COLUMN app.offer_version.stacking IS 'How the offer combines with others: exclusive (the best one applies), stackable (memo-level, beside line offers) or additive (V0365: always added, never below what the memo costs).';

SELECT app.apply_db_role_grants();
