# Lane kpi-payout: status

Date: 2026-12-05. Branch `lane/kpi-payout` (from integration head 19d56d79e). Contract 1.65.0. Migration V0400 (V0401 and
V0402 unused). Source: owner rulings 4 and 4a of 2026-12-04. Decisions: D-KPI-PAY-01 to 10 in `DECISIONS.md`.

## What is built

| Area | What | Where |
|---|---|---|
| Shared rule | Projection, achievement, threshold, cap, one rounding, day count, amount multiplier; 40 golden vectors | `shared/rules/.../KpiPayout.kt`, `KpiPayoutTest.kt` |
| Database | `app.kpi_plan`, `app.kpi_plan_component`, `app.kpi_plan_amount` (one plan per KPI month; amounts by scope) | `db/migrations/V0400__kpi_payout_plan.sql`, `docs/data-dictionary.md` |
| Backend | Plan read, save (whole plan, `If-Match`, audit) and copy with a multiplier; the KPI Report computed on read for a node of the caller's reach; the workbook in the vendor layout | `backend/analytics/.../KpiPayoutPlans.kt`, `KpiPayoutReport.kt`, `KpiPayoutXlsx.kt`, `KpiPayoutApi.kt` |
| Contract | 1.65.0: `listKpiPlans`, `getKpiPlan`, `putKpiPlan`, `copyKpiPlan`, `listKpiPayoutMonths`, `getKpiPayoutReport`, `exportKpiPayoutReport`; slices and web types regenerated | `contract/`, `web/src/contract/openapi.d.ts`, `docs/requests/contract-1.65-kpi-payout.md` |
| Web | `/admin/kpi-plans` (months, copy with a multiplier), `/admin/kpi-plans/{month}` (rule, components, amounts by scope, publish), `/admin/kpi-payout` (KPI Month List, preview, Get Excel); two BFF routes; English and Bangla strings | `web/src/app/admin/kpi-plans`, `kpi-payout`, `web/src/components/admin/kpi-plan-editor.tsx`, `web/src/lib/admin/kpi-plans*.ts`, `web/src/lib/i18n/messages-kpi-payout.ts` |
| Tests | JVM: `KpiPayoutTest` (golden report, amount by scope, reach, BRAND rule, validation, version, audit, copy, month over, workbook layout), `AdminModulesTest` (only a `kpi` holder configures), conformance fixtures. Web: `tests/kpi-payout.test.ts` (11), `e2e/kpi-payout.spec.ts` (3) against the mock | `backend/app/src/test/...`, `web/tests`, `web/e2e`, `web/mock/kpi-payout.ts` |

## How it works

1. The KPI Portal Owner opens SR KPI plan, types a month or copies the last one with a multiplier (200 % doubles every amount), checks it and publishes.
2. The KPI Report lists the published months. For a month and an area it shows one row per SR: per component the target, the sale or memo count so far, Monthly_Projection, Achievement, Kpi_Amount and Earned_Kpi, and the totals. Get Excel gives the workbook of the current portal.
3. While the month runs the figures are a projection (calendar days, today not counted, both settings of the plan). Once the month is over the projection is the actual.

## CI

Round 1 (run 47448769488) and round 2 (run 47451160686) failed on this lane only: table metadata lines, a basis-point bound, the data dictionary and the test reading of the workbook; every other job was green in both. Round 3 (run 47453529602): every job green except Backend app tests, where one new assertion of this lane expected a number the CPR block does not print; fixed in round 4, named in the final report.

## What is NOT verified or not built

- Nothing ran on a JVM, a database or Android on the build machine; Kotlin, SQL and the JVM tests are checked only by GitHub CI on the pushed branch.
- The workbook was checked by reading its XML in a test, not by opening it in Excel next to a vendor file. Borders are not written.
- The report is computed on read. There is no stored result, no month close and no freeze: a late memo or a changed target or amount changes a past month until that is built (D-KPI-PAY-07).
- Report speed at fleet size (8,500 SRs) is not measured; the JSON read returns 200 rows by default and the workbook every row.
- An SR who changed route inside the month is not split between routes (D-KPI-PAY-06).
- The SR app KPI dashboard does not read this result; Android is untouched.
- The report page takes the area as a level and an id typed by the user, and the plan editor takes a brand id typed by the user; there is no picker.
- The sidebar has no entry for the two pages until lane W adds them (`docs/requests/menu-kpi-payout.md`).
- Local web checks on Windows: three vitest files fail only because the checkout has CRLF line endings (contrast tokens, CSS contrast, the AdminModule enum reader); they do not involve this lane.
