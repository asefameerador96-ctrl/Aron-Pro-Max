# Menu and catalogue request of lane targets-parity (for lane W)

Date: 2026-12-05. Lane W is the only writer of `web/src/lib/menu/**`, `web/src/app/admin/menu.ts` and the message
catalogues, so this lane changed none of them. Until these lines are added the page is reached by its address only.

## 1. Menu entry

| Field | Value |
|---|---|
| id | `admin-territory-targets` |
| href | `/admin/territory-targets` |
| label key | `menu.admin.territory_targets` ("Territory targets and approval" / "টেরিটরি টার্গেট ও অনুমোদন") |
| roles | `TSO`, `DMO`, `WM`, `NATIONAL`, `SUPPORT`, `ADMIN`, `SUPERADMIN` (the list `TERRITORY_TARGET_ROLES` in `web/src/lib/admin/territory-targets.ts`; the same list is the path rule in `web/src/lib/auth/roles.ts`) |
| group | the targets group, next to "Route targets" |
| module | `targets` (already mapped: `web/src/lib/admin/modules.ts`, page and API path) |

## 2. Catalogue

`web/src/lib/i18n/messages-targets-parity.ts` exports `tpEn` and `tpBn` (every key in English and Bangla). The page reads
them through `tp` and does not need the catalogues. Two keys are needed by code outside the page and should be spread into
`messages-en.ts` and `messages-bn.ts` (one import line and one spread each, as the other lane files):

- `menu.admin.territory_targets`: the menu label above.
- `appr.subject.territory_target_set`: the label of the new approval subject in the approval inbox and the policy page
  ("Territory route-wise target"). Until it is spread, the inbox shows the subject type as text.

## 3. Nothing else

No change is asked for in `catalog.ts`, in the report engine or in the role presets.
