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

**Built** (lane reports-geo, 2026-12-02, contract 1.42.0, V0236; report key `by-outlet-geo-capture`, portal page `/reports/by-outlet-geo-capture`).

Built: all 13 columns in the spec's order (Wing, Division, Territory_Code, Territory, House, Zone_Code, Zone, Route_Code, Route, Outlet_Code, Outlet_Name, Capture_Count, Is_Base_Update) plus one column of ours at the end, `Outlet_Status` (the spec asks that closed outlets be listed with their status). One row per outlet assigned to a route of the reach at any time in the period while active, from the placement history (an outlet that closed during the period is listed; one closed before it is not); Route is the outlet's latest assignment in the period. Capture_Count = distinct non-Friday dates with a completed, non-voided phone call inside the radius applied, counted from the date of the first approved base update; Is_Base_Update = an approved base location update exists (`dw.v_outlet_base_location`). Streamed export through the shared export job. Every portal level except BRAND, scope from the token.

Missing, said plainly: the check that a location change was approved by BOTH the AMO and the TSO (our pipeline is AMO verification then portal approval, not verified here); duplicate outlet codes across routes are not cleaned (the code is unique in our master). For an outlet that only carries its migrated location (no approved update) calls count from the start of the period (decision D-GEOREP-03). Not verified against any real data.

## Open questions

- None open in the source.
- For us: what "base location set" means for outlets imported with a master location (count from the start of the period, or from the import date).
