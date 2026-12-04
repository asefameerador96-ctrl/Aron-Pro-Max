# Contract 1.63.0: role presets and the admin module `kpi` (lane web-admin-2)

Date: 2026-12-05. Lane: `lane/web-admin-2`. Source: owner ruling 3 of 2026-12-04 (head-office users: portal owners are ADMIN accounts
with a named preset; Super Admin and Admin accounts assign roles, create accounts and set access levels). Decisions: D-WEBADMIN-01 to
08 in `DECISIONS.md`. Number 1.63.0 is the one the lead gave this lane (lead merge rules); 1.62.0 belongs to another lane.
Migrations V0393 and V0394.

## What changes

New tag `admin-role-presets`, admin module `users` (writes are SUPERADMIN only):

| Operation | Method and path | What |
|---|---|---|
| `listRolePresets` | `GET /v1/admin/role-presets` | Every preset with its module grants, limits and holder counts. |
| `createRolePreset` | `POST /v1/admin/role-presets` | A new preset (SUPERADMIN). |
| `getRolePreset` | `GET /v1/admin/role-presets/{code}` | One preset; the ETag is its version. |
| `updateRolePreset` | `PUT /v1/admin/role-presets/{code}` | Change a preset and, by default, the users bound to it (SUPERADMIN, `If-Match`). |
| `listRolePresetUsers` | `GET /v1/admin/role-presets/{code}/users` | The ADMIN users bound to a preset. |

New schemas: `AdminLimits`, `AdminProfile`, `RolePreset`, `RolePresetWrite`, `RolePresetPatch`, `RolePresetSaveResult`, `RolePresetPage`,
`RolePresetUser`, `RolePresetUserPage`. New parameter `RolePresetCodePath`.

Additive members of existing schemas: `UserAccess.profile` (optional, `AdminProfile` or null); `UserAccessWrite.preset_code` and
`UserAccessWrite.limits` (optional). `putUserAccess` is open to an ADMIN for `preset_code` only, within the presets its own profile
names; everything else stays SUPERADMIN only.

## The one change that a strict reader could call breaking

`AdminModule` (used as the property names of `Me.modules`, `UserAccess.modules` and `UserAccessWrite.modules`) gains the value `kpi`,
placed after `daily_tracking` so the tests that pin the last four values and `discounts` after `support` stay as they are. It is a
response enum widening: `Me.modules` of a SUPERADMIN, and of an ADMIN holding it, now carries `kpi`. Only the web portal reads
`Me.modules` (an ADMIN and a SUPERADMIN have no phone flavour), and the portal is deployed with the server, so no app in the field
is affected. If the breaking-change gate reports the enum value, this file is the approval request for it.

## Behaviour that moves with it

- `/v1/admin/kpi-defs/**` and `/v1/admin/kpi-measures` belong to the module `kpi` (were `targets`). V0393 gives every holder of
  `targets` the same access on `kpi`, so nobody loses reach.
- A token minted before V0393: the migration bumps the scope version of every ADMIN it gives `kpi` to, so the old token answers
  401 `ERR_SCOPE_CHANGED` once and the refreshed token carries `kpi`. A token without `kpi` is refused on the KPI routes (403), never
  served on the old module.
- `createUser`, `updateUser`, `putUserScope` and `manageUserCredentials` enforce the caller's limits: 403
  `ERR_AUTHZ_ROLE_ABOVE_GRANT` for a role outside the creatable roles, 403 `ERR_OUT_OF_SCOPE` for a node above the scope ceiling,
  403 `ERR_FORBIDDEN` with field code `daily_create_limit` over the daily limit. An ADMIN without a profile keeps what it could do.

## Not in 1.63.0

The spec's other members (`Me.nav_layout`, `UserWrite.preset_code`, `brand_memos`, `patchZoneContact`, the served Astha web entry and
the gift choice `PUT`) are not in this version; see `docs/status/web-admin-2.md`.
