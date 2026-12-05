# Contract 1.70.0: the device-management state in the login answer and in /v1/me (lane park-devices)

Date: 2026-12-05. Lane: `lane/park-devices`. Source: owner instruction of 2026-12-05 (username and password are enough for the field
apps; enrolment and device management are parked, not deleted). Decision: D-OWNER-PARK-DEVICES-01 in `DECISIONS.md`. Number 1.70.0 is
the one the lead gave this lane (1.68.0 and 1.69.0 belong to other lanes). No migration.

## What changes (additive only)

| Where | Change |
|---|---|
| `LoginResponse.device_management` | New optional boolean. False while enrolment and device management are parked on the server (`ARON_DEVICE_MGMT_ENABLED` not `1`). Absent reads as false. |
| `Me.device_management` | The same boolean for the portal. |

No operation, schema or problem code is removed. While the switch is off the operations listed in the 1.70.0 changelog line of
`contract/openapi.yaml` answer 404 `ERR_NOT_FOUND`, and a field login never answers `bind_required`, `ERR_DEVICE_NOT_ENROLLED`,
`ERR_DEVICE_SUSPENDED` or `ERR_DEVICE_REVOKED`. With the switch on, every operation behaves as in 1.67.0.

## Shared files this lane touched

- `contract/openapi.yaml` (version, changelog line, the two members), `contract/slices/**` and `web/src/contract/openapi.d.ts`
  regenerated with `tools/slice-contract.py` and `npm run gen:contract`.
- `shared/contract/.../WireDtos.kt`: the two members (the generator's other output on this Windows machine was not kept; CI's drift test decides).
- `shared/contract/.../AmoManualContractTest.kt`: the pinned version.
- `web/src/lib/menu/nav-tree.ts` is NOT changed (the parked rows are filtered before the tree is arranged).

## If two lanes collide on the version

Nothing in this lane depends on the number; the lead may renumber `info.version` and the pinned version in `AmoManualContractTest`
at merge time. Full description of the parked features: `docs/parked-enrolment-device-management.md`.
