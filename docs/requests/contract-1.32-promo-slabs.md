# Contract 1.32.0: quantity tiers (slabs) on a promotion (lane promo-slabs, D-PROMO-SLAB-01)

Additive only. Migrations V0215 (constraints NOT VALID) and V0216 (VALIDATE); no new column, no view change. Replaces the v1 limit "a slab offer is refused at publish" (D-PROMO-V1-04 item 1).

- New schema `OfferTier` and the optional member `tiers` on `Offer` (the bundle `offers` rows too), `OfferVersion`, `OfferWrite` and `OfferPatch`. The server always sends `tiers` (an empty list for a flat offer).
- A `pct_discount`, `amount_per_unit` or same-SKU `free_qty` offer may carry 1 to 20 tiers by quantity in BASE units: `from_qty_base`, `to_qty_base` (null on the last, open-ended tier) and exactly one benefit (`discount_bp`, `discount_mtk_per_unit` or `reward_qty_base`).
- Exactly one tier applies to a line, by the line's bought quantity, both ends inclusive; its benefit applies to the WHOLE line quantity (not marginal).
- Validity, judged on the server at save and publish (`400` `ERR_VALIDATION`, field errors `body.tiers` / `body.tiers[i].<member>`): ascending; no overlap; no gap after the first threshold (each tier starts at the previous `to_qty_base` + 1); the last tier is open-ended; one benefit per tier of the offer's type; whole packs for `sku`-level qualifying products; a tiered version carries no flat `discount_bp`, `discount_mtk_per_unit`, `reward_qty_base` or (percent and per-unit) `threshold_qty_base`.
- Free goods: `threshold_qty_base` is the block size; a tier's `reward_qty_base` is the free units per block (at most one block, never more free than bought); the first tier starts at or above the block.
- Pricing: integer milli-taka, half up, once per line, identical on the phone and the server (`shared/rules` `Promotions` and `PromoTiers`); the shared vectors `contract/fixtures/promo-tier-vectors.json` (made by `tools/ci/promo-tier-vectors.py`) are read by the device test, the shared test and the server tests.
- Old apps: a tiered offer has no flat rate, so an app that does not know `tiers` fails to build it and skips it; the memo is then accepted untouched and counted by `promo_not_applied`.
- Stored in `app.offer_version.rule` as `{"tiers":[...]}`; V0215 replaces the three V0003 "rate not null" CHECKs by ones that accept the tier list, and adds `offer_version_tiers_exclusive` (a tiered version has no flat rate member).
- Tests: `PromoTiersTest`, `PromoTierVectorsServerTest`, `AdminOfferTiersTest`, `AdminOffersTest` (tiers save, refusals, edit, DB checks), the device `PromoTierVectorsTest`.
