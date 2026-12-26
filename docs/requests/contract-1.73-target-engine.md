# Contract 1.73.0 request: the target grid and its engine (lane portal-parity)

Migration V0425. Decisions: D-TARGET-ENGINE-01 to 05 in `DECISIONS.md`. Rules and layout: `docs/reports/14-territory-target.md`.

New operations (admin-targets):

| Operation | Method and path | Who |
|---|---|---|
| `getTerritoryTargetGrid` | GET `/v1/admin/territory-target-sets/grid` | the readers of the approval panel, inside their reach |
| `deleteTerritoryTargetSet` | DELETE `/v1/admin/territory-target-sets/{set_id}` | the maker while no level has approved; after an approved revise request, whoever may enter targets for the territory |
| `requestTerritoryTargetRevise` | POST `/v1/admin/territory-target-sets/{set_id}/revise` | the TSO of the territory, or a holder of the targets write |
| `listTerritoryTargetRevisions` | GET `/v1/admin/territory-target-sets/revisions` | the readers of the approval panel, inside their reach |

Changed, additive:

- `TerritoryTargetSetWrite.grid_sha256` (optional): without it a submission is judged as before.
- `TerritoryTargetAllocationRow`: `reject_count`, `revise_status`, `can_delete`, `can_revise`, `can_delete_target`.
- `TerritoryTargetSetRowError.route_code`.
- `getTargetAllocationReport`: `from`, `to` (a date range, as the current portal asks it) and `territory_ids`; the workbook has the title in A1 and the columns in row 4, as the portal's own file.
- `ApprovalRole` gains `NATIONAL`: the third level of a territory target is the National level.

Response enums that widen (an old reader must tolerate them): `TerritoryTargetSetRowError.code` gains `missing_route` and `variant_not_in_grid`; `ApprovalRole` gains `NATIONAL`. The web portal is the only reader of both; no phone app reads either.

Changed behaviour: the workbook of `getTerritoryTargetTemplate` has the current portal's layout (sheet `Target Setting Sample`); an approved target is no longer replaced by a new submission (409 `revise_required`): it is revised and deleted first; a pending target that a level has approved is no longer superseded (409 `approval_started`).
