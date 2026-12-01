# Contract 1.30.0: the promotion report (lane S-PROMO1, D-OWNER-PROMO-01)

Additive only; nothing existing changes (no breaking change for oasdiff). Approved by the lead (S-PROMO1 proposal "promotion report endpoint", contract 1.30.0, migration V0214, view only; 1.28.0 stays unused).

- New operation `getPromotionReport`: `GET /v1/dashboards/promotions` (query: `from`, `to`, `level`, `node_id`, `group_by` = offer | day | route, `offer_id`, `limit`, `cursor`).
- New schemas `PromotionReport`, `PromotionFigures`, `PromotionRow`, `PromotionFlagCounts`.
- Source: the new stable view `dw.v_memo_promotion` (migration V0214, a view only, no table, no data change); dw view contract 1.10 -> 1.11 (additive view).
- Scope and callers: the same server-side reach as the other dashboards; ADMIN under the existing `/v1/dashboards/**` rule (module `reports`), no second module rule. BRAND reads it with EVERY figure cut to its own brands (totals included); `flag_counts` is null for BRAND (a flag is memo-level). A BRAND user without brands gets 403 or an empty answer.
- `memo_count` per group counts the distinct memos in that group (a memo with two offers is in both offer rows); `totals.memo_count` counts every memo once: stated in the operation description.
- Tests: `PromotionReportApiTest` (scope per level, outside node 403, BRAND cut, flag counts, groupings add up, validation, paging), `DwViewContractTest` (hash of 1.11).
