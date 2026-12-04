# Lane promo-engine-2: status

Branch `lane/promo-engine-2`, from the green head of `lane/audience-rules` (`51f92c331`). Decisions: `DECISIONS.md` D-PROMO2-01..12. Contract 1.59.0.

## State

| Part | State |
|---|---|
| PART 1 backend, shared rules, database, contract, report | built; CI result below |
| PART 2 Android (bundle parsing, sale review and memo, Room reads, prize draw, old-bundle compatibility, tests, goldens) | NOT started |
| PART 3 web (ladder builder with presets and live preview, BFF routes, e2e) | NOT started; only the generated types and three label keys (`messages-promo2.ts`) so the portal compiles and names a ladder |

## PART 1 by area

- `shared/rules`: `PromoScheme.kt`, `PromoLadder.kt`, `Promotions.kt` (type `ladder`, additive offers, the day context), `PromoTiers.kt`.
- Vectors: `tools/ci/promo-ladder-vectors.py` (independent oracle) and `contract/fixtures/promo-ladder-vectors.json`.
- `db/migrations` V0365 to V0371: offer type and stacking values, `app.offer_group`, re-issue link, the ladder columns of `app.memo_discount`, `dw.v_memo_promotion_tier` (dw view contract 1.16), two settings.
- `backend/platform`: `PromoSchemeJson.kt` (strict reader), one `AdminModules` ROUTES line.
- `backend/sync`: `PromoOffers.kt` (served rule, kill switch), `PromoRecheck.kt` (re-check with the stated priors, soft check), `MemoChecks.kt`, `PayloadShapes.kt` (generated).
- `backend/masterdata`: `AdminOffers.kt` (ladder authoring, offer groups, re-issue, activation setting), `AdminCampaigns.kt` (simulation with named offers, seed and priors).
- `backend/analytics`: `PromotionSpecSql.kt`, `ReportHandlersMasterE.kt` (vendor layout), `ReportOutputs.kt` (sheet layout), `ReportEngine.kt`, `ReportApi.kt`, `ExportJobs.kt`, `ReportModel.kt`.
- Contract: `contract/openapi.yaml` 1.59.0, slices, `web/src/contract/openapi.d.ts`, `WireDtos.MemoDiscountPayload`, `docs/24` Appendix A, `scope-cases.txt`.

## CI

PART 1 code head `61c354321`: run 47410011297 green (third round). Shared, db and backend; backend app tests; backend analytics shards a and b; repository gates (secrets, migrations, contract); container images; web with e2e: success. The Android, release APK, web lint and infra jobs were skipped by the changes filter in that round; they were green on the same Android and web content in run 47406258824 (head `e4500b37a`). Round 1 (47402702696) and round 2 failed on the data dictionary, the dw contract version pins, the config registry, the report filter enum, a cross-scope leak of the offer group list and one vector case; all fixed without loosening a gate.

## NOT verified

- Nothing was compiled or run on the lane machine except the Python oracle, the contract lint, the slice check and the web type check, lint and unit tests. Kotlin and SQL are verified only by CI.
- `cfg.promo.offer_activation` = `checker` has no test.
- The simulation of a ladder (`simulateCampaign` with `offer_ids`, `memo_uuid`, priors) has no test of its own; the engine under it is covered by the vectors.
- The vendor xlsx layout is asserted on the workbook XML (sheet name, merged title, header position), not opened in a spreadsheet program. The vendor's date format inside the file name is not known; ISO dates are used.
- The numeric examples behind the vectors were decoded from the spec text; the cap rule rests on one month of vendor rows.
- Known limit: a memo that gets nothing because the daily cap is used up carries no row and so no stated prior; the server counts it `promo_not_applied` (D-PROMO2-06). The cap is off by default.
- No phone has computed a ladder: the Android side is PART 2. Until then a ladder that is activated reaches no memo (older builds skip it).
- Report figures for ladder rows (`Card`, gift rows, Sales_Volume of a ladder) are covered only through the older offer types of the report fixture; no ladder memo is in that fixture.
