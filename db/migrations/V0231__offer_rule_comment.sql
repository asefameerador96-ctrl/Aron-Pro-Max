-- V0231 corrects the stale data-dictionary comment of dw.v_offer_version.rule (lane promo-combo, D-PROMO-COMBO-01). Forward-only; a comment only, no data, column or view change.
-- V0152 described the rule as empty in v1; it has held, since contracts 1.32.0, 1.36.0 and 1.38.0, quantity tiers, the cross-SKU flag, the Entire Memo value threshold and the combo members.
SET lock_timeout = '5s';
COMMENT ON COLUMN dw.v_offer_version.rule IS 'Extra typed parameters of the rule as JSON, an empty object when none: tiers (quantity tiers), cross_sku (free goods of another SKU), min_memo_value_mtk (Entire Memo value threshold), combo, per_set and max_sets (Combo: the SKUs with quantities bought together, once or per complete set up to max_sets). Written by the discount portal API only.';
