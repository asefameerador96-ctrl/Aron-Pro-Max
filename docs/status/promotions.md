# S-PROMO1 status: promotions (D-OWNER-PROMO-01, 2026-11-30)

## Handover (2026-12-01)

**State.** Lane `lane/promotions`; integration branch merged in. Slices S1 to S-R4 (calculator, bundle `offers`, server re-check, Android sale/print/day summary, day-close flags) landed as train 146. Promotion report slice (`GET /v1/dashboards/promotions`, `getPromotionReport`, contract 1.30.0, migration V0214 view `dw.v_memo_promotion`, dw view contract 1.11) reviewed PASS at `52c56dede3`, pushed as train 148. CI green on that head (run 46575399143).

**Waiting for the lead's go (ONE push):**
- `flag_counts` should narrow by `offer_id` when one is given (or the contract says plainly it does not).
- Negative tests: an ADMIN without `reports` read, and SR/AMO/SUPPORT, on `/v1/dashboards/promotions`.

**v1 limits (DECISIONS.md D-PROMO-V1-01..07).** Same-SKU free goods; exclusive best single offer per line; whole-quantity slab; scope AND across groups, OR within; slabs after UAT (`rule` member refused at publish, phone skips offers with `rule`/`slabs`); maker is not checker on activation (owner is the only human); went-live rule, date bounds, split-family check, free-line tie, outlet's own route chain, edit keeps original offers, `promo_not_applied` counter, `promo_incomplete` flag, guarded savepoints; `outlet_placement_history` exists but the as-of-day route is a later improvement.

**Open lows.**
- Report: BRAND users get `flag_counts` null (my choice); report window max 92 days; offset cursor.
- `memo_count` per offer group counts a memo in each of its offers; totals count it once (stated in the contract description).
- Data dictionary taken from CI's rendered output, not from a local render.
- Web page for the report is W-TGT1's; it must regenerate `web/src/contract/openapi.d.ts`.
- Slabs: contract and migration not done.

**Never verified.**
- Nothing on a device (sale review, `(free)` lines, print mark on the MP-58N).
- The real bundle endpoint over HTTP with an `offers` section (bundle building is tested at service level only).
- A promotion memo live end to end (phone to server to report) in the dev environment.
- Behaviour on an older app build beyond the unit tests (offer discount 0 accepted).
