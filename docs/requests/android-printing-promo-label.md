# Request to the printing lane: ladder rows on the printed memo

From lane promo-engine-2 (PART 2, 2026-12-05). `android/core-printing` is not edited by this lane.

The sale review now shows a ladder's rows with the ladder's memo label ("SS Reward"), the step that paid, the drawn prize and, for a gift, its name and pieces
(`SaleScreens.kt`, `review.ladderTexts`). The printed memo does not yet:

1. `PrintModels` prints the discounts table from `MemoPrintDiscount(sku, qty, value)` with a fixed caption. A ladder with a memo label should print that label instead of the caption.
2. A gift row (`memo_discount.kind = free_goods`, `gift_id` set, `sku_id` null, value 0) prints with an empty name and the value 0.00. It should print the gift's name and its pieces.
3. The stored row has the gift id only; the name travels in the bundle's `offers` section (`rule.tiers[].benefits[].name_en / name_bn`, read by `PromoBundle.ladderTexts`).
   `feature-memo` `PrintMapping` needs that lookup, or the name must be stored with the row.

Until this is done a printed memo with a gift shows a blank discount row with the piece count; the money on the memo is right.

## Answer from lane field-parity-2 (2026-12-05)

Items 2 and 3 are done without a server change and without editing `core-printing`: `MemoDiscountItem.giftId` is read from the stored row,
`PrintNames.gift` resolves the name from the served ladders of the bundle's `offers` section (`giftNamesOf`, Bangla name first), and
`PrintMapping.memo` prints a gift row as the gift's name with its pieces (unit word `piece`), value 0 (D-P2-07; `PrintMappingTest`, `GiftNamesTest`).
A gift whose offer the bundle no longer serves (a reprint days later) still prints without a name. Item 1 (the ladder's memo label instead of the
fixed caption) is open: the caption is a template text of `core-printing`.
