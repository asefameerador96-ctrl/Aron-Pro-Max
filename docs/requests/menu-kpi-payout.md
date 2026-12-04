# Menu and catalogue request of lane kpi-payout (for lane W)

Date: 2026-12-05. Lane W is the only writer of `web/src/lib/menu/**`, `web/src/app/admin/menu.ts` and the message
catalogues, so this lane changed none of them. Until these lines are added the two pages are reached by their address only.

## 1. Menu entries

| Field | SR KPI plan | KPI Report |
|---|---|---|
| id | `admin-kpi-plans` | `admin-kpi-payout` |
| href | `/admin/kpi-plans` | `/admin/kpi-payout` |
| label key | `menu.admin.kpi_plans` ("SR KPI plan" / "এসআর কেপিআই প্ল্যান") | `menu.admin.kpi_payout` ("KPI Report" / "কেপিআই রিপোর্ট") |
| roles | `ADMIN`, `SUPERADMIN` (`KPI_PLAN_ROLES` in `web/src/lib/admin/kpi-plans.ts`) | `TSO`, `DMO`, `WM`, `NATIONAL`, `BRAND`, `ANALYST`, `ADMIN`, `SUPERADMIN` (`KPI_PAYOUT_ROLES`; the same list is the path rule in `web/src/lib/auth/roles.ts`) |
| group | next to "KPI registry" (`admin-kpi-registry`) | the reports group, as the current portal lists "KPI Report" |
| module | `kpi` (already mapped in `web/src/lib/admin/modules.ts`, page and API path) | `reports` (already mapped) |

A BRAND user sees the KPI Report entry but gets an empty KPI Month List unless a month's plan is opened to brand users.

## 2. Catalogue

`web/src/lib/i18n/messages-kpi-payout.ts` exports `tkEn` and `tkBn` (every key in English and Bangla). The pages read them
through `tk` and do not need the catalogues. Only the two menu label keys above are needed outside the pages and should be
spread into `messages-en.ts` and `messages-bn.ts` (one import line and one spread each, as the other lane files).

## 3. Nothing else

No change is asked for in `catalog.ts` (the KPI Report is its own operation, not a key of the report engine, D-KPI-PAY-09) or
in the role presets (the KPI Portal Owner preset already holds module `kpi`).
