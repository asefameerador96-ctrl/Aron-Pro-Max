# Lane portal-familiarity (2026-12-05)

Records: D-PORTAL-FAM-01..12 in DECISIONS.md. Contract 1.67.0, no migration (V0409 to V0413 unused). Menu map: `docs/portal-menu-map.md`.

## Built

- Menu per role as the current portal (two trees), its names in both languages, one entry per report name, parents closed until opened.
- Report geography filter: Wing, Division, Territory, House, Zone cascading multi-selects without a page load, then Route; own scope filled in and locked. `ReportQuery.geo.house` in the contract and the report engine.
- Pick-lists by name instead of typed ids: KPI Report area, Promotions offer, Sub Channel, KPI plan scope and SR (server-side search), month pickers on the target pages.
- Target pages: Set Target (grid on screen and one-step Excel upload, no reason needed), Target Allocation Report, Target Approve List (current portal's columns, route lines, approve or reject with a reason), Target Revise List.
- Dates: dashboard, tracking and promotions open on today, on Friday on Thursday. Reports show no data until Get Data.
- KPI Report under Reports with Territory_Code and Zone_Code in the preview.
- Portal-owner landing, descriptive Excel file names, monitoring pages under Administration, language, search and theme in the user menu, Lakh and Cr first on `/targets`.

## Checks

- Local (Windows, no JVM): web `tsc`, `eslint`, `vitest`, the touched Playwright specs against the mock.
- Kotlin and the database tests run only in GitHub CI on the pushed branch; the run id and result are in the lane's final report.

## Not verified

- The House selector, the optional reason and every other Kotlin change were never compiled or run on the laptop; CI is their only proof.
- The geography filter against real master data (the mock's national tree and its report rows use different ids, so a choice in the mock narrows to no rows).
- The SR search for a KPI owner who holds no `users` grant: the API refuses the list, the id box is shown instead.
- The Linux screenshot goldens were re-recorded in CI (workflow web-snapshots); the two phone-width admin shots changed and were looked at as images, the others compare within tolerance.

## Not built

- Astha Gift Choice Panel and Astha Web Entry: `putGiftChoices`, `getAsthaWebEntry` and `saveAsthaWebEntry` are in the contract but the backend does not serve them.
- The Target Allocation Report workbook keeps the name the API gives it.
- The dashboards other than `/targets` already print base units; their cards were not changed.
- The programme reports of the current portal that have no page (see the menu map) belong to the next lane.
