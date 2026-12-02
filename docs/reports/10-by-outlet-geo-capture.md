# 10 By Outlet Geo Capture Report

Source: `10 By Outlet Geo Capture - Logic.docx` (updated with business answers) and the header row of the sample workbook. This is the outlet-level detail behind report 01.

## Purpose

For each outlet: on how many days in the period a call was completed inside the outlet's geo-fence, and whether the outlet's base location was updated. Managers use it to find outlets never visited at their location in the month, outlets whose saved location is probably wrong (always sold to by Force Sale), and where the base location was updated.

## Filters / parameters

Wing, Division, Territory, Distribution House, Zone (multi-select) and a date range.

## Grain

One row per outlet. All outlets of the route are listed, including outlets that bought nothing; closed outlets must be listed too (with their status).

## Columns

Header as read from the workbook.

| Column title | Meaning | Derivation | Unit |
|---|---|---|---|
| Wing, Division, Territory_Code, Territory, House, Zone_Code, Zone | Geography | master | - |
| Route_Code, Route | The outlet's route | assignment history | - |
| Outlet_Code, Outlet_Name | The outlet | master | - |
| Capture_Count | Number of visit days in the period with a successful memo or a completed call at the outlet inside its geo-fence, counted only after the base location was set. Several calls on one day count once | COUNT(DISTINCT call date) where within fence and call date >= base location set date | days |
| Is_Base_Update | "Yes" if the outlet's base location has been updated (captured and approved), else "No" | exists an approved location update | yes/no |

## Business rules and edge cases

- Geo-fenced call: completed within the radius (20, 50 or 100 m) of the outlet's saved (base) location. Calls outside are Force Sales.
- Capture_Count is at most the route's visit days in the period.
- A base location update must be approved by **both the AMO and the TSO** before it becomes the outlet's fence point.
- Link to report 01, per route: outlets with Capture_Count > 0 = the month's Geo-Fencing Covered Outlets; SUM(Capture_Count) = the sum of the daily covered outlets.
- Outlet list = all outlets assigned to the route in the period, including outlets closed during it, from the assignment history. Aron leaves closed or moved outlets out; the business rule is to include them.
- Outlet codes should be unique; a handful appear on two routes in the sample and need cleaning.
- Location history reasons named in the source: new outlet, info change, force-sale location change; with photo and approval.

## Source tables in Apsis terms

Illustrative only: call record (as in report 01: outlet, date, completed flag, phone GPS and accuracy, distance, radius applied, within-fence flag); outlet location history (old and new latitude / longitude, changed at, changed by, reason, photo, approval); outlet-route assignment with validity.

## Sample workbook profile

| Sheet | Title rows | Header row | Rows under header |
|---|---|---|---|
| By_Outlet_Geo_Report | row 2: report title with the date range | 5 | 738,279 |

The source document carries shares of never-geo-fenced outlets by wing and the use of base updates; not copied here.

## Status in our rebuild

**Not built.**

- Nearby: `by-route-geo-capture` (`ReportHandlersA.kt`, web `/reports/geo-capture`) is one row per **route** and counts outlets by location state (master, provisional, placeholder, none, confirmed). It does not count calls inside the fence and has no outlet rows.
- Ingredients that exist: `dw.fact_visit` (geo validity and distance per visit), `dw.v_visit`, `dw.v_geo_integrity`, `dw.v_dim_outlet_history`; outlet location basis and confirmation (`db/migrations/V0004__outlets.sql`, `V0044__outlet_location_basis_none_placeholder.sql`); outlet change workflow page `web/src/app/admin/outlet-change/page.tsx`; the sale position page `/v1/dashboards/sale-position/{outlet_id}`.
- Missing: the per-outlet Capture_Count, the Is_Base_Update flag, the outlet listing from the assignment history including closed outlets, the export. Not verified: whether a location change needs both AMO and TSO approval in our workflow.

## Open questions

- None open in the source.
- For us: what "base location set" means for outlets imported with a master location (count from the start of the period, or from the import date).
