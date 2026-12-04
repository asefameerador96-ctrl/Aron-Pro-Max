# Lane promo-engine-2: status

Branch `lane/promo-engine-2`, from the green head of `lane/audience-rules` (`51f92c331`). Decisions: `DECISIONS.md` D-PROMO2-01..21. Contract 1.59.0.

## State

| Part | State |
|---|---|
| PART 1 backend, shared rules, database, contract, report | built; CI result below |
| PART 2 Android (bundle parsing, sale review and memo, Room reads, prize draw, old-bundle compatibility, tests) | built; CI result below. No golden re-recorded (no existing screen state changed) |
| PART 3 web (ladder builder with thirteen shape presets, live preview on the saved offer, offer groups, BFF routes, mock, i18n, vitest, Playwright) | built; CI result below |

## PART 1 by area

- `shared/rules`: `PromoScheme.kt`, `PromoLadder.kt`, `Promotions.kt` (type `ladder`, additive offers, the day context), `PromoTiers.kt`.
- Vectors: `tools/ci/promo-ladder-vectors.py` (independent oracle) and `contract/fixtures/promo-ladder-vectors.json`.
- `db/migrations` V0365 to V0371: offer type and stacking values, `app.offer_group`, re-issue link, the ladder columns of `app.memo_discount`, `dw.v_memo_promotion_tier` (dw view contract 1.16), two settings.
- `backend/platform`: `PromoSchemeJson.kt` (strict reader), one `AdminModules` ROUTES line.
- `backend/sync`: `PromoOffers.kt` (served rule, kill switch), `PromoRecheck.kt` (re-check with the stated priors, soft check), `MemoChecks.kt`, `PayloadShapes.kt` (generated).
- `backend/masterdata`: `AdminOffers.kt` (ladder authoring, offer groups, re-issue, activation setting), `AdminCampaigns.kt` (simulation with named offers, seed and priors).
- `backend/analytics`: `PromotionSpecSql.kt`, `ReportHandlersMasterE.kt` (vendor layout), `ReportOutputs.kt` (sheet layout), `ReportEngine.kt`, `ReportApi.kt`, `ExportJobs.kt`, `ReportModel.kt`.
- Contract: `contract/openapi.yaml` 1.59.0, slices, `web/src/contract/openapi.d.ts`, `WireDtos.MemoDiscountPayload`, `docs/24` Appendix A, `scope-cases.txt`.

## PART 2 by area

- `android/feature-sale`: `PromoBundle.kt` (strict ladder reader, memo labels and gift names, groups), `SaleReview.kt` (day context, seed from the visit UUID, ladder rows, gift rows), `PromoOriginals.kt`, `SaleCommitter.kt`, `SaleFlow.kt`, `PromoDay.kt` (earlier memos of the outlet day), `ui/SaleScreens.kt` and four strings in English and Bangla.
- `android/app-sr`: `RoomSaleReads.kt` (`promoDay`), `SrSaleKit.kt`.
- `android/core-database`: five nullable columns on `memo_discount`, version 14 with an auto-migration, `schemas/14.json`, `RecordMapping`.
- Tests: `PromoLadderVectorsTest` (all 113 vector cases, refused rules and draws on the phone's own reader), `SalePromotionsLadderTest`, `Migration1314Test`.
- AMO and TSO apps: unchanged (they have no promotion source).

## PART 3 by area

- `web/src/lib/admin/offer-scheme.ts` (validation mirror, presets, calculation port), `offer-scheme-view.ts` (rule card lines).
- `web/src/components/admin/offer-ladder-builder.tsx`, `offer-live-preview.tsx`; pages `/admin/discounts/ladder/new`, the ladder branch of `/admin/discounts/{id}/edit`, the rule card and preview on `/admin/discounts/{id}`, a "New ladder" button on the list.
- BFF: `/api/bff/admin/offer-groups` (GET) and `/api/bff/admin/offer-groups/{code}` (PUT); the offer bodies accept `ladder`, `additive` and `rule`; the simulation body accepts `offer_ids`, `memo_uuid`, `day_prior`, `cap_prior`.
- Mock: ladder offers, offer groups, simulation of named ladders. i18n: `messages-promo2.ts`.
- Tests: `web/tests/offer-scheme.test.ts`, `web/e2e/offer-ladder.spec.ts` (four journeys).

## CI

PART 1 code head `61c354321`: run 47410011297 green (third round). Shared, db and backend; backend app tests; backend analytics shards a and b; repository gates (secrets, migrations, contract); container images; web with e2e: success. The Android, release APK, web lint and infra jobs were skipped by the changes filter in that round; they were green on the same Android and web content in run 47406258824 (head `e4500b37a`). Round 1 (47402702696) and round 2 failed on the data dictionary, the dw contract version pins, the config registry, the report filter enum, a cross-scope leak of the offer group list and one vector case; all fixed without loosening a gate.

PART 2: run 47415028728 (head `e14a62e9c`) failed on one test only, the identity hash of the hand-written Room schema 14; run 47417116903 (head `c3c9811ae`, the hash corrected): green (Android debug APKs, unit tests and lint; release APKs and size gate; repository gates; web; backend analytics: success). PART 3 was pushed after that; its run is the last run of the branch.

## NOT verified

- Nothing was compiled or run on the lane machine except the Python oracle, the contract lint, the slice check and the web type check, lint and unit tests. Kotlin and SQL are verified only by CI.
- `cfg.promo.offer_activation` = `checker` has no test.
- The simulation of a ladder (`simulateCampaign` with `offer_ids`, `memo_uuid`, priors) has no test of its own; the engine under it is covered by the vectors.
- The vendor xlsx layout is asserted on the workbook XML (sheet name, merged title, header position), not opened in a spreadsheet program. The vendor's date format inside the file name is not known; ISO dates are used.
- The numeric examples behind the vectors were decoded from the spec text; the cap rule rests on one month of vendor rows.
- Known limit: a memo that gets nothing because the daily cap is used up carries no row and so no stated prior; the server counts it `promo_not_applied` (D-PROMO2-06). The cap is off by default.
- No real phone has computed a ladder: PART 2 is verified by unit tests in CI only (the shared vectors on the phone's reader, review, commit, Room migration). No device walk, no screenshot golden of a ladder row, no Room read test of `promoDay` in `app-sr`.
- The printed memo shows a gift row without its name until the printing lane takes `docs/requests/android-printing-promo-label.md`.
- Priors on the phone come from that phone's own memos only (D-PROMO2-15).
- The portal builder and preview were run only against the portal mock (Playwright); never against a running API. The mock prices every SKU at Tk 1 a base unit.
- The ladder builder has no scope editor, no gift picker and no re-issue screen (D-PROMO2-19, D-PROMO2-21).
- Report figures for ladder rows (`Card`, gift rows, Sales_Volume of a ladder) are covered only through the older offer types of the report fixture; no ladder memo is in that fixture.
