# Contract 1.65.0: the SR KPI payout plan and the KPI Report (lane kpi-payout)

Date: 2026-12-05. Lane: `lane/kpi-payout`. Source: owner rulings 4 and 4a of 2026-12-04. Decisions: D-KPI-PAY-01 to 10 in
`DECISIONS.md`. Number 1.65.0 is the one the lead gave this lane (lead merge rules); 1.64.0 belongs to another lane. Migration V0400.

## What changes (additive only)

New tag `admin-kpi-plans`, admin module `kpi` (ADMIN and SUPERADMIN):

| Operation | Method and path | What |
|---|---|---|
| `listKpiPlans` | `GET /v1/admin/kpi-plans` | The plans, newest month first, without component and amount rows. |
| `getKpiPlan` | `GET /v1/admin/kpi-plans/{month}` | One month's plan; the ETag is its version. |
| `putKpiPlan` | `PUT /v1/admin/kpi-plans/{month}` | Save the plan as a whole (`If-Match`, `"0"` creates). |
| `copyKpiPlan` | `POST /v1/admin/kpi-plans/{month}/copy` | A draft copy of another month, every amount multiplied. |

Tag `dashboards` (the dashboard readers, by reach):

| Operation | Method and path | What |
|---|---|---|
| `listKpiPayoutMonths` | `GET /v1/dashboards/kpi-payout/months` | The published KPI months (the KPI Month List). |
| `getKpiPayoutReport` | `GET /v1/dashboards/kpi-payout` | The KPI Report of a month and node, one row per SR. |
| `exportKpiPayoutReport` | `GET /v1/dashboards/kpi-payout/xlsx` | The same rows as the workbook of the current portal. |

New schemas: `KpiPlan`, `KpiPlanWrite`, `KpiPlanSummary`, `KpiPlanList`, `KpiPlanCopy`, `KpiPlanComponent`, `KpiPlanAmount`,
`KpiPayoutMonthList`, `KpiPayoutReport`, `KpiPayoutRow`, `KpiPayoutCell`.

No existing schema, enum or operation changes. No phone-facing schema changes.

## Shared files this lane touched

- `contract/openapi.yaml` (version, changelog line, tag, seven operations, eleven schemas), `contract/slices/**` and
  `web/src/contract/openapi.d.ts` regenerated with `tools/slice-contract.py` and `npm run gen:contract`.
- `docs/24-build-spec.md` Appendix A: one block of seven rows appended at the end of the table.
- `backend/platform/.../AdminModules.kt`: one ROUTES line (`/v1/admin/kpi-plans/**` to `kpi`). `PortalLevels.kt`: the three
  report reads added to the BRAND dashboard list (the service refuses a BRAND user unless the month's plan opens it).
- `backend/app/.../Wiring.kt`: one line. `scope-cases.txt`: seven lines. `scope-blind-baseline.txt`: five lines.
- `web/src/lib/admin/modules.ts` and `web/src/lib/auth/roles.ts`: the two pages and the API prefix.

## If two lanes collide on the version

The lane only needs its operations and schemas; if the merge order makes 1.65.0 land before 1.64.0, the lead may renumber the
`info.version` and the pinned version in `AmoManualContractTest` at merge time. Nothing else in this lane depends on the number.
