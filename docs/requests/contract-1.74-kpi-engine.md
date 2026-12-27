# Contract 1.74.0 request: the KPI engine (lane portal-parity)

Migration V0426. Decisions: D-KPI-ENGINE-01 to 08 in `DECISIONS.md`. Rules: `docs/reports/15-ff-kpi.md`.

New operations:

| Operation | Method and path | Who |
|---|---|---|
| `listKpiRuns` | GET `/v1/admin/kpi-plans/{month}/runs` | ADMIN with module `kpi`, SUPERADMIN |
| `requestKpiRun` | POST `/v1/admin/kpi-plans/{month}/runs` (202, idempotent by `request_uuid`) | ADMIN with module `kpi` (write), SUPERADMIN |
| `getKpiPayoutLines` | GET `/v1/dashboards/kpi-payout/srs/{user_id}?month=` | the readers of the KPI Report inside their reach, not BRAND |

Changed, additive:

- `KpiPlan.rules` and `KpiPlanWrite.rules` (optional, nullable, `KpiEngineRules`). A plan without rules is calculated on read, as before.
- `getKpiPayoutReport`, `listKpiPayoutMonths` and `exportKpiPayoutReport` show the stored results of a month the engine prepared.
- `getKpiPayoutReport` and `exportKpiPayoutReport` take `area_ids`: several nodes of `area_level`, instead of `area_id`.
- Same shape, now with values in a month the engine calculated: `DashboardKpi` and its children `allocated_mtk`, `achieved_mtk`, `achievement_bp`; the SR bundle's `kpi` object `achieved_mtk`,
  `achievement_bp`, `cpr.achieved_bp` and `kpi_today_mtk` of a brand row. An SR's money belongs to the SR and not to a route: the bundle carries it on the SR's first route (lowest id) and nothing on the
  others, so a phone that adds its routes up shows the right total.

No response enum widens. New enums are in new schemas only.
