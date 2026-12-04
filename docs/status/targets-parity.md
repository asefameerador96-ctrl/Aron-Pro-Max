# Lane targets-parity: status

Date: 2026-12-05. Branch `lane/targets-parity` (from train candidate 1abb9cb79). Contract 1.61.0. Migrations V0380 to V0382.
Source: owner ruling 2 of 2026-12-04. Decisions: D-TARGET-SET-01 to 10 in `DECISIONS.md`.

## What is built

| Area | What | Where |
|---|---|---|
| Database | `app.territory_target_set` (one revision of one territory-month, lines as JSON, state); `approval_request.policy_version` may be 0 | `db/migrations/V0380`, `V0381`, `V0382`; `docs/data-dictionary.md` |
| Backend | Workbook download with a real Excel growth formula; upload preview and submission (one territory-month, named as the vendor names it); three-step approval through the existing approval engine with server-side reach; the Target Allocation Report as a list and as Excel; the final approval writes the existing route target table | `backend/masterdata/.../TerritoryTargetSetsApi.kt`, `backend/platform/.../approval/` (default policy of a subject), `Wiring.kt`, `AdminModules.kt` |
| Contract | 1.61.0: `listTerritoryTargetSets`, `putTerritoryTargetSet`, `getTerritoryTargetTemplate`, `getTargetAllocationReport`; slices and web types regenerated | `contract/`, `web/src/contract/openapi.d.ts`, `docs/requests/contract-1.61-territory-targets.md`, `docs/24` Appendix A |
| Web | Page `/admin/territory-targets` (report table with the ten columns, month and geography filters, Excel export, workbook download, upload with preview and submit for the TSO, link into the approval of each submission); three BFF routes; strings in English and Bangla | `web/src/app/admin/territory-targets/`, `web/src/app/api/bff/territory-targets/`, `web/src/components/admin/territory-target-upload.tsx`, `web/src/lib/admin/territory-targets*.ts`, `web/src/lib/i18n/messages-targets-parity.ts` |
| Tests | JVM: `TerritoryTargetSetsTest` (workbook and formula, a TSO cannot upload another territory, preview and replay, the chain and a DMO of another division, rejection). Web: `tests/territory-targets.test.ts`, `e2e/territory-targets.spec.ts` against the mock | as named |

## How the flow works

1. The TSO opens the page, downloads the workbook of his territory and month (routes, SRs, variants, last month's target and sale), types New Month Target; Growth % is an Excel formula.
2. He uploads the file. The browser reads it, the server previews it (errors by row), he gives a reason and submits. One submission is one territory-month.
3. The DMO of the division, then the Wing Manager of the wing, then the Target Portal Owner (an ADMIN with the approvals module and the targets module at write, or the SUPERADMIN) decide it on the existing approval pages. The maker cannot approve his own submission. A rejection at any level needs a reason and returns the set to the TSO, who can submit again.
4. On the final approval the lines become the route targets of the month that dashboards and apps read.
5. The Target Allocation Report shows every territory in the caller's reach with the status and time of each level, and exports to Excel.

## CI

See the lane's final report for the last run id and each job's result. Kotlin, JVM and database tests run only in GitHub CI (this machine has no Java, Docker or psql).

## What is NOT verified

- Nothing was run against a real database or a deployed environment outside GitHub CI. No pilot user has used the flow.
- The workbook was not opened in Microsoft Excel by a person; the JVM test reads the generated file and checks the formula cell.
- The web page was run against the mock only (`web/mock/territory-targets.ts`), not against the real backend. The mock repeats the role, reach and chain rules but is not the backend.
- The approval decision in the e2e goes through the portal's whitelisted proxy (`/api/bff/team-op`), not through clicks on the approval detail page; that page is covered by its own existing tests for other subjects.
- Three local vitest files fail on this Windows machine because of line endings (`contrast-tokens`, `css-contrast`, one case of `tso-integration-web`); they are not touched by this lane and are judged by CI on Linux.
- `next build` printed a Next.js security advisory locally and asked for an upgrade; no upgrade was done in this lane.

## What is not built

- Till-date target with "include today" (G-30) and the daily divisor (G-31).
- Variant target rows in the SR bundle; any Android change.
- A typing grid in the portal (the target is entered in the workbook only).
- The vendor's `report_factor` unit conversion: quantities are base units (sticks, pieces, dozens).
- Spreading a variant target over the SKUs of the variant: it is written on one carrier SKU (D-TARGET-SET-02).
- A new settings page for the chain: the existing approval policy page is used (SUPERADMIN only).
- The menu entry and two catalogue keys: requested from lane W in `docs/requests/menu-targets-parity.md`.
