# 01 Geo-Fencing Progression (by route and by territory)

Sources: `01 Geo Fencing Progression - Logic.docx` (status in the document: draft, with items still to confirm) and `01 Geo Fencing Progression - Logic (user notes).docx` (a short note by the business, merged below), plus the header rows of the sample workbook.

## Purpose

Shows how many outlets the SRs actually called on while standing at the outlet. Users: TSO and AMO for daily follow-up; DMO, Wing Manager and NSM for roll-up. Decisions: which routes and territories complete calls away from the outlet, and which outlets are not visited at all.

It answers two questions: day by day, how many outlets on each route were called inside the radius; over the month, what share of outlets were called inside the radius at least once.

## Filters / parameters

Date range and location. The sample is one month, one wing. Unclear in source whether other filters exist.

## Grain

- `Route_Progression`: one row per route.
- `Territory_Progression`: one row per territory (equals the sum of its routes in every cell of the sample).
- Columns: one block of three measures per working day (no Friday block), then one Total block.

## Columns

Header row as read from the workbook (first tier). The three sub-columns of each date block are from the logic document.

| Column title | Meaning | Derivation | Unit |
|---|---|---|---|
| Wing_Code, Wing | Wing code and name | geography | - |
| Division_Code, Division | Division code and name | geography | - |
| Territory_Code, Territory | Territory code and name (owned by a TSO) | geography | - |
| House_Code, House (route view) | Distributor house | geography | - |
| Zone_Code, Zone (route view) | Zone: a group of routes under one house | geography | - |
| Route_Code, Route (route view) | The SR route | geography | - |
| `<date>` block, e.g. `01-Sep-26`: Total Outlets | Today in Aron: the route's current outlet count, the same on every day. Wanted: active outlets assigned to the route on that date | see rules | outlets |
| `<date>` block: Geo-Fencing Covered Outlets | Distinct outlets with at least one completed call that day with distance <= radius applied | count distinct | outlets |
| `<date>` block: Geo-Fencing Cover % | Today: Covered / Total Outlets. Wanted: Covered / Scheduled Outlets | ratio | % |
| Total: Total Outlets | Distinct outlets assigned to the route and active on the last day of the period | month-end snapshot | outlets |
| Total: Geo-Fencing Covered Outlets | Distinct outlets geo-fenced at least once in the period AND still active on the last day | count distinct | outlets |
| Total: Geo-Fencing Cover % | month-end covered / month-end total | ratio | % |
| AMO Visit (route view, last column) | Empty in every row of the sample; meaning not defined | open | - |

New measures the documents ask for (not in the current report):

- **Scheduled Outlets** per day: active outlets on routes scheduled for a visit that day; the denominator of the daily %.
- **Geo-fenced at any time in the period**: distinct outlets geo-fenced at least once in the period, closed ones included; shown apart and never used for the month-end %.

## Business rules and edge cases

- Geo-fenced call: completed while the phone is within the radius of the outlet's saved location.
- Radius is 20, 50 or 100 m. The radius in force at the time of the call is stored on the call, so a later change does not alter past reports. What decides the radius (outlet, outlet type, route or area) is to be confirmed.
- Distance: straight-line (haversine) metres between the phone position at call completion and the outlet's saved position.
- Only completed calls count.
- Working days: Friday is the weekly holiday and has no block. Public holidays: to be confirmed.
- Route schedule: fixed weekdays (three a week, two a week, daily, and some irregular).
- Active outlet on a date: created on or before it and not closed on or before it.
- Route assignment: an outlet counts under the route it was assigned to on that date, not its current route.
- Month total is a distinct count: an outlet visited inside the radius on several days counts once. It is never the sum of the daily columns; it lies between the best single day and the sum of all days.
- Roll-up: territory = sum of routes (each outlet is on one route at a time). Percentages are recalculated from summed counts, never averaged.
- User note: count the month-end figure from outlet-level records (unique outlet id, creation date, closure date or status, geo-fencing status and ideally completion date, territory or route assignment) so closed outlets do not inflate month-end coverage.
- Issues in the current report: outlet count is not historical; daily % understates coverage because unscheduled routes are in the denominator; AMO Visit is empty; routes with zero outlets should be flagged and left out of %; routes with outlets and no geo-fenced call all month belong in an exceptions list for the TSO and DMO (in the sample several of these turned out to be manual, Web Entry routes; see report 07).

## Source tables in Apsis terms

The document gives illustrative names only ("table and column names are illustrative"), not Apsis table names:

- Call record: call id, outlet, SR, route, start and completion time (device and server), status, device lat/lng, GPS accuracy, outlet lat/lng copied at call time, distance, radius applied, within-fence flag, mock-location flag.
- Outlet master: id, saved location, location captured date, outlet type, created and closed dates, status.
- Outlet-to-route assignment history (valid from / to).
- Route master and schedule (visit weekdays, valid dates) with the geography hierarchy.
- Geo-fence radius rule.

## Sample workbook profile

| Sheet | Header row | Rows under header | Header |
|---|---|---|---|
| Territory_Progression | 3 | 34 | 6 identifying columns, 26 date blocks (`01-Sep-26` ... `30-Sep-26`, no Fridays), Total |
| Route_Progression | 3 | 1,326 | 12 identifying columns, 26 date blocks, Total, AMO Visit |

Each date block spans three columns; the sub-header row under row 3 was not read. One of the rows under the header is that sub-header.

The source document carries acceptance figures for the sample month (routes, territories, outlets, covered outlets, month cover %); not copied here.

## Status in our rebuild

**Built** (lane reports-geo, 2026-12-02, contract 1.42.0, V0236; report key `geo-fencing-progression`, portal page `/reports/geo-progression`, `POST /v1/reports/geo-fencing-progression/query`). Route layout by default, territory layout with `location` = `territory` (the sum of its routes, percentages recomputed from the sums).

Built: the 12 (route) or 6 (territory) identifying columns; per non-Friday day Total Outlets (active and assigned that date, historical), Scheduled Outlets (the route's visit days from `app.route_planned`, else the route mask), Geo-Fencing Covered Outlets (distinct, completed, inside the radius applied, under the route the outlet was assigned to that day), Cover % (Covered / Scheduled); the Total block (month-end Total Outlets, covered = a distinct count of those with a geo-fenced call in the period, Cover %, and "geo-fenced at any time in the period" shown apart); a route-view `flag` (`no_outlets`, `manual_route`, `never_geo_fenced`) as the exceptions list. Streamed export through the shared export job (xlsx), role levels: every portal level except BRAND, scope from the token, period at most 62 days.

Missing, said plainly: the `AMO Visit` column (empty and undefined in the source); the old daily % (Covered / all route outlets) beside the new one (open question below); public holidays are not excluded (only Fridays); the sample workbook's 3-column blocks are 4 columns here (Scheduled Outlets is the new measure the logic document asks for). Not verified against any real data.

## Open questions

- Public holidays: are they excluded like Fridays, and who keeps the list.
- What decides the radius of a call.
- Meaning of the AMO Visit column.
- Whether the old daily % (all route outlets as denominator) should be kept beside the new one.
- Section 9 of the source document (items to confirm) is missing from the converted text; only its heading position is visible. Unclear in source.
