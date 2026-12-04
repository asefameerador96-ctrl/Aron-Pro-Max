# Lane web-admin-2: status

Date 2026-12-05. Branch `lane/web-admin-2`. Decisions: `DECISIONS.md` D-WEBADMIN-01..08. Migrations V0393, V0394. Contract 1.63.0.

## Built

- **Database.** `app.role_preset` (12 seeded presets under the owner's names), `app.user_admin_profile`, the module `kpi` (holders of `targets` carry over, scope version bumped).
- **Backend.** `/v1/admin/role-presets` (list, create, read, change with propagation, holders); preset and limits on `PUT /v1/admin/users/{id}/access`; limits enforced in user create, edit, re-scope and credential reset; audit of every grant change; the KPI registry routes sit on `kpi`.
- **Contract.** 1.63.0, slices and web types regenerated.
- **Web.** Role preset pages for the Super Admin (`/admin/role-presets`, `/new`, `/[code]` with the holders); the preset picker and the limits card on the user access page; the `kpi` module in the grant list and page gates (the KPI registry pages read `kpi`); direct menu entries for the configuration portals; `/admin/territory-targets` wired for lane targets-parity; the login page says "Welcome back", "Login to your account", "Login"; strings in English and Bangla; vitest (`role-presets.test.ts`) and e2e against the mock (`role-presets.spec.ts`).

## CI

See the final report of the lane run for the run id and each job's result.

## Not built (open)

- Astha Web Entry page and Astha Gift Choice Panel (no served API in this lane; V0395 not used).
- The settings keys of V0396, `Me.nav_layout`, the area-settings rule P8.
- `UserWrite.preset_code` (an ADMIN is created first, then given a preset on the access page).
- Brand Data dialog, Sales Plan contact fields, withdraw with `approvals:r`.
- The vendor menu grouping for the TSO (the sidebar keeps the owner tree of `nav-tree.ts`; the `nav.v.*` strings are in the catalogue, unused).
- The preset picker on the user create form (it is on the access page only).

## Not verified

- No Kotlin, JVM or database test was run on the build machine (no Java, no Docker); GitHub CI is the only check.
- Nothing was checked against a deployed environment.
- The web pages were run against the mock only; the mock gives a preset on the Super Admin path, the delegated path of an ADMIN is proven in `RolePresetsTest` on the server only.
