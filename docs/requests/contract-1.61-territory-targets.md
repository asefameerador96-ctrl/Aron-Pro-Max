# Contract 1.61.0: the territory target set (lane targets-parity)

Date: 2026-12-05. Lane: `lane/targets-parity`. Source: owner ruling 2 of 2026-12-04 (target upload and approval the way the
existing portal does it). Decisions: D-TARGET-SET-01 to 08 in `DECISIONS.md`. Number 1.61.0 is the one the lead gave this lane
(`docs/` lead merge rules); 1.60.0 belongs to another lane.

## What changes

Additive, under the tag `admin-targets` and the admin module `targets`:

| Operation | Method and path | What |
|---|---|---|
| `listTerritoryTargetSets` | `GET /v1/admin/territory-target-sets` | One row per territory in the caller's reach for a month: the approval panel and the rows of the Target Allocation Report. |
| `putTerritoryTargetSet` | `PUT /v1/admin/territory-target-sets` | `dry_run` preview or the submission of one territory-month (rows read from the filled workbook). |
| `getTerritoryTargetTemplate` | `GET /v1/admin/territory-target-sets/template` | The semi-filled workbook (last month's target and sale, the new month target to type, a real Excel growth formula). |
| `getTargetAllocationReport` | `GET /v1/admin/territory-target-sets/allocation-report` | The Target Allocation Report as a workbook. |

New schemas: `TerritoryTargetSetRow`, `TerritoryTargetSetWrite`, `TerritoryTargetSetRowError`, `TerritoryTargetSetResult`,
`TerritoryTargetAllocationRow`, `TerritoryTargetAllocationList`.

The approval of a submission uses the existing approval operations (`listApprovals`, `getApproval`, `decideApproval`) with the new
subject type `territory_target_set` (`ApprovalSubjectType` is an open string, no schema change).

## The one change to an existing schema

`ApprovalRequestSummary.policy_version` (a response member) goes from `minimum: 1` to `minimum: 0`. 0 means the request was judged
under the built-in default policy of its subject type (here: DMO, then Wing Manager, then the Target Portal Owner) because no
policy version is stored. `ApprovalPolicy.version` already allowed 0 for the built-in default. No phone reads the approval
operations (portal only), so no app in the field is affected. If oasdiff reports this as breaking, this file is the approval
request for it.

## Not changed

No operation, member or enum value is removed or renamed. The route target operations (`listRouteTargets`, `putRouteTargets`)
stay as they are; an approved territory set writes into the same route target table they read.
