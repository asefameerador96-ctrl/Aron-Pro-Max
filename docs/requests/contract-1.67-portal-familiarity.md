# Contract 1.67.0: House in the report filter, target upload without a reason (lane portal-familiarity)

Date: 2026-12-05. Lane: `lane/portal-familiarity`. Source: spec H-portal-familiarity (the portal as its users know it). Decisions:
D-PORTAL-FAM-05 and D-PORTAL-FAM-06 in `DECISIONS.md`. Number 1.67.0 is the one the lead gave this lane. No migration.

## What changes (additive only)

| Where | Change |
|---|---|
| `ReportQuery.geo` | New optional member `house` (array of ids, at most 1100): the House level of the report filter (Wing, Division, Territory, House, Zone, Route). The ids are the ones `getNationalFilterOptions` lists. It narrows to the zones the houses serve in the current structure and is intersected with the other selectors and the caller's reach. An unknown id, or a house with no zone inside the reach, is 403 `ERR_FORBIDDEN`, the same answer for both. |
| `TerritoryTargetSetWrite.change_reason` | Optional and nullable on the commit (`dry_run: false`). Absent or null records the fixed text `Monthly target submitted for approval` on the set and its approval request. A reason that is sent is still 10 to 500 characters. |

No operation is added or removed, no enum changes, no response schema changes, no phone-facing schema changes. A client that sends
`change_reason` as before is unaffected; a client that never sends `geo.house` is unaffected.

## Shared files this lane touched

- `contract/openapi.yaml` (version, changelog line, the two members above), `contract/slices/**` and `web/src/contract/openapi.d.ts`
  regenerated with `tools/slice-contract.py` and `npm run gen:contract`.
- `shared/contract/.../AmoManualContractTest.kt`: the pinned version.
- `backend/analytics/.../ReportModel.kt` and `ReportEngine.kt` (the selector), `backend/masterdata/.../TerritoryTargetSetsApi.kt`
  (the reason). No route was added, so `scope-cases.txt`, `scope-blind-baseline.txt` and `AdminModules.kt` are unchanged.

## If two lanes collide on the version

Nothing in this lane depends on the number; the lead may renumber `info.version` and the pinned version in
`AmoManualContractTest` at merge time.
