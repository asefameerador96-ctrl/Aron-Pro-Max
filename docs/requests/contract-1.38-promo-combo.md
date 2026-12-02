# Contract 1.38.0: Combo offers (lane promo-combo, D-PROMO-COMBO-01)

Additive only. Migrations V0229 (two CHECK constraints NOT VALID: a new shape CHECK for the combo members, and the free-goods reward CHECK of V0215 replaced so a combo may have no threshold), V0230 (VALIDATE both) and V0231 (a comment only: the stale data-dictionary text of `dw.v_offer_version.rule`); no new column, no view change. The shared vectors `contract/fixtures/promo-mechanics-vectors.json` (made by `tools/ci/promo-mechanics-vectors.py`, an integer-only oracle) gain `combo_cases` and `combo_edit_sequences`, read by the device test and the server test.

## The offer

- A combo is a MEMO-level offer (`level: memo`) whose condition is a list of 2 to 10 items `{sku_id, qty_base}` (one per SKU, quantities in base units, a whole number of packs of the SKU) that must ALL be bought together in ONE memo. New schema `OfferComboItem`; new optional members `combo`, `per_set`, `max_sets` on `Offer` (the bundle `offers` rows too), `OfferVersion`, `OfferWrite` and `OfferPatch`. The server always sends them (`[]`, `false`, `null` for every other offer). They are stored in the existing `rule` jsonb: `{"combo":[{"sku_id":1,"qty_base":20},{"sku_id":2,"qty_base":10}],"per_set":true,"max_sets":3}`.
- Benefit, as for any offer: `pct_discount` (`discount_bp`, a percent of the combo units' payable value), `amount_per_unit` (`discount_mtk_per_unit` is the WHOLE amount off PER SET) or `free_qty` (`reward_sku_id` and `reward_qty_base` per set, valued at the reward SKU's list price; the reward SKU may be one of the items).
- Repeat: ONCE per memo by default. With `per_set: true` the benefit applies once per complete set, sets = the floor of the smallest bought / needed ratio over the items, at most `max_sets` (1 to 1000, required with `per_set`). A partial set earns nothing.
- A combo has no `threshold_qty_base`, no `min_memo_value_mtk`, no `qualifying` products, no `tiers` and no `cross_sku`. Admin refusals (`400` `ERR_VALIDATION`): `requires_memo_level`, `combo_too_few`, `combo_too_many`, `duplicate` (`body.combo[i]`), `not_applicable_with_combo` (`body.threshold_qty_base`, `body.min_memo_value_mtk`, `body.qualifying`, `body.cross_sku`), `required_with_per_set`, `not_applicable_without_per_set`, `out_of_range` (`body.max_sets`), `not_found` (`body.combo[i].sku_id`), `not_a_multiple_of_pack_factor` (`body.combo[i].qty_base`), `not_applicable` (`body.per_set` / `body.max_sets` without a combo).
- Scope: a BRAND user sees a combo (it names no qualifying product) only when one of its SKUs sits under the user's brands; the national roles see it.

## Pricing (shared/rules `Promotions.apply`, the one calculation of phone and server)

- Order: AFTER the line offers (and a stack), in the ONE memo-level slot shared with Entire Memo offers: at most one memo-level offer per memo, the largest value wins, a tie the lowest offer id then version id. The free value of combo free goods competes by its list value.
- The sale lines of an item's SKU give its bought quantity (a free line never counts). base = the sum over the items of `div_half_up(payable_item x sets x needed, bought_item)`, where payable_item = the item's lines' gross less the line OFFER rows already applied to them (the whole payable when the units are all it bought). Percent = `min(div_half_up(base x bp, 10000), base)`, once, half up. Amount = `min(amount x sets, base)`. A value below 1 gives no row. Integer milli-taka throughout, no floating point.
- Rows: percent and amount give ONE memo-level row (no `sku_id`, no `line_no`, `qty_base` = the combo units = sets x the sum of the needed quantities). Free goods give a `free_goods` row naming the reward SKU on the FIRST line of the combo, with a `promo_free` line of the reward SKU at its list price offset by the row (the net is the bought goods only), exactly as cross-SKU free goods; the reward SKU's stock gates the Save. No price for the reward SKU, or free units above the memo line limit (10,000,000): the offer gives nothing.
- Server re-check: unchanged path. The claimed versions are loaded from the tables (`rule` read by `PromoOffers.promoOffer`), the same function runs, any stated row that differs is quarantined `arithmetic_mismatch`.

## Old apps (never mispriced)

- An app that does not know `combo` reads a combo as a memo-level offer with no threshold and no value threshold; the shared rules refuse that shape, so the app SKIPS the offer: its memo claims nothing, is accepted untouched and counted by `promo_not_applied`. A free-goods combo (memo level, `free_qty`) is refused the same way. A memo whose stated row does not recompute (a partial set, a wrong value) is quarantined as for any promotion.

## Not in this contract

- Caps (daily, weekly, monthly, one-time per outlet) wait for the owner's definition. Combos are not checked against each other for overlap (two combos with common SKUs compete for the one memo-level slot, largest value wins).
