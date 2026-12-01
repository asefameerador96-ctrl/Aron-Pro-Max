# Lane portal-target-kpi (W-TGT1): status and handover (2026-12-01)

Owner decision D-OWNER-PROMO-01: target and KPI portal in scope. Lead: the session that assigned the lane (changed during the lane; the current lead rules on proposals).

## HANDOVER (read first)
State of the branches (all on origin):
- `lane/portal-target-kpi` at 7db680377: slice A (4637f2c47, landed as train 143) and B1 (contract 1.29.0, `GET /v1/dashboards/kpi`). Independent review PASS. Rides train 145. DO NOT push to it until the lead says B1 landed.
- `lane/portal-target-kpi-b2` at d5a340789 (on 7db680377): B2 tests and wording. Rides the train after 145. Not CI-run yet.
- `lane/portal-promo-web` (on B2): promotion setup web gaps (v1 server field codes, pointer mapping, "activation is final", promo flags in flagged memos) plus this file. Lands WITH S-PROMO1's server train, not before (the activation text says the apps get an active programme with the next bundle).

Built (web, plus the one server read):
- `/targets` (target vs achievement by level, drill, zone cards; BRAND refused like the API) and `/kpi` (month card, brand KPI, match and lighter rows, drill to route and SR) under the existing dashboard shell; menu entries for the dashboard roles; i18n `messages-targets.ts`, `messages-kpi.ts`.
- `/admin/route-targets`: one-row edit (check by dry run, save with reason, idempotent by batch uuid) and the audit panel (hidden for an ADMIN without `config`, the audit read's module).
- Server: `backend/analytics/.../DashboardKpi.kt` sums the SR bundle's `SrKpi.load` over the routes of the node; scope from the token (`resolveScopedNode`); BRAND cut to the token's `brands`.
- Tests: `tests/targets-view.test.tsx`, `tests/kpi-view.test.tsx`, `tests/offers-server-codes.test.ts`, `e2e/targets.spec.ts`; backend `DashboardKpiTest`, `TargetKpiLevelsScopeTest` (one scope case per portal level on the real routes), rows in `AuthzAuditTest`, `PortalLevelsTest`, `scope-cases.txt`.

Promotion report (branch `lane/portal-promo-report`, on integration 287f28f4f1): `/promotions` in the dashboards group, from the lead's brief: range (max 92 days), group by programme/day/route, programme filter, totals, the three flag counts linking into `/flagged-memos?flag=`, level/node drill, cursor paging, en+bn, mock + unit + e2e (`tests/promotions-view.test.tsx`, `e2e/promotions.spec.ts`). Web only; no server or contract change.

Open items:
1. Promotion REPORT page: no endpoint yet (S-PROMO1 plans it, contract 1.28.0 after its round). Build the page when the lead sends the shape.
2. KPI read cost: a national read runs `SrKpi.load` for every route and sums in the JVM. Measure at the pilot; then SQL-side aggregation or a cache (docs/28, "KPI dashboard read"). No fleet claim is made.
3. "Achieved KPI money" stays null on the wire and blank on the page until the owner defines it (docs/reviews/sr-targets-server-2026-11-18.md Q-F).
4. A targets-scoped audit read (so an ADMIN with `targets` but not `config` sees the route-target audit) would be a contract change; not asked for.
5. Dashboards read `dw.dim_geo`, which the aggregator refreshes (not live): a new route shows after the next refresh.
6. Not verified: any device or Bangla visual check; real data volumes; the promotion pages against S-PROMO1's server (their branch `lane/promotions`).

Local notes: `npm ci` then `npm run build` once, then `CI= npx playwright test e2e/targets.spec.ts --trace off` works against the built standalone server and the mock; rebuild after web changes. `./gradlew :backend:app:compileTestKotlin` compiles the backend tests (DB tests run in lane CI only). Regenerate after a contract edit: `python3 tools/slice-contract.py` and `cd web && npx openapi-typescript ../contract/openapi.yaml -o src/contract/openapi.d.ts`.
