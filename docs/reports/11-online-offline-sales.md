# 11 Online / Offline Sales Report

Source: `11 Online Offline Sales - Logic.docx` (updated with business answers) and the header rows of the sample workbook.

## Purpose

How much of the cigarette sales (STD) and how many calls were made while the SR's device was online, and how many offline (no internet, synced later). Users: MIS and IT support (network problem areas), TSO (offline routes to watch, since offline memos can be uploaded late). A high offline share points to poor coverage, or to memos created away from the outlet and uploaded later; both need follow-up.

## Filters / parameters

Location (Wing to Zone) and a date range. One workbook with four sheets. The sales sheets are cigarette only (confirmed: stays cigarette only).

## Grain

- Territory sheets: one row per territory.
- Route sheets: one row per route.

## Columns

Headers as read from the workbook.

### Sales sheets (`Territory Sales(Cigarette)`, `Route Sales(Cigarette)`)

| Column title | Meaning | Derivation | Unit |
|---|---|---|---|
| Wing, Division, Territory, Territory_Code | Geography | master | - |
| House, Zone, Zone_Code, Route, Route_Code (route sheet) | Geography | master | - |
| Sr_Name, Username (route sheet) | The SR assigned to the route | assignment | - |
| Total_Std | Cigarette sticks sold in the period | SUM(cigarette quantity) | sticks |
| Offline_Std | Sticks on memos created while the device was offline | SUM where memo flagged offline | sticks |
| Online_Std | Sticks on memos created while online | SUM where not offline | sticks |
| Offline_Std_Percentage | | Offline_Std / Total_Std, as a fraction (0.0094 = 0.94%) | fraction |
| Online_Std_Percentage | | Online_Std / Total_Std | fraction |

### Call sheets (`Territory Wise Call`, `Route Wise Call`)

Same leading columns, then:

| Column title | Meaning | Derivation | Unit |
|---|---|---|---|
| Total_Call | All completed outlet calls in the period, **including calls with no sale** | COUNT(completed calls) | calls |
| Offline_Call | Calls made while the device was offline | COUNT where flagged offline | calls |
| Online_Call | Calls made while online | COUNT where not offline | calls |
| Offline_Call_Percentage, Online_Call_Percentage | | part / Total_Call | fraction |

## Business rules and edge cases

- Total = Offline + Online in every row; each percentage = part / total.
- Online / offline flag: set by the device at creation, on each call and memo: offline if there was no internet connection at that moment. The memo keeps the flag after it is synced.
- Offline_Call equals `Memo_With_No_Internet` of report 04.
- Total_Call counts all completed calls, so it is higher than Successful Call in report 07 (the difference is the zero-sale calls, report 12).
- Route = all sales and calls on the route, by any user or device (assigned SR, additional SR, or through the AMO device), as in report 02. Aron's route sheet seems to count only the assigned SR's sales; the business rule is the route total, so territory = sum of its routes.
- Territory percentages are recalculated from sums.
- **Sync deadline:** offline memos must be synced before Bikroy Joma (sales submit). After Bikroy Joma no further sale, online or offline, is possible for that day: the app must block new memos and reject any later sync for that date.
- Storing the sync time as well as the creation time shows how late each offline memo reached the server.
- Latest memo version only.

## Source tables in Apsis terms

Illustrative only: call record (route, outlet, SR, call date and time, completed flag, created-offline flag, synced at); memo header and lines with created-offline and synced at.

## Sample workbook profile

| Sheet | Title rows | Header row | Rows under header |
|---|---|---|---|
| Territory Sales(Cigarette) | row 2: sheet title with the date range | 6 | 291 |
| Route Sales(Cigarette) | same | 6 | 11,269 |
| Territory Wise Call | same | 6 | 291 |
| Route Wise Call | same | 6 | 11,269 |

The source document carries the company offline shares and where offline selling is concentrated; not copied here.

## Status in our rebuild

**Partly.**

- Have: `online-offline` report (`ReportHandlersA.kt`), web `/reports/online-offline`: one row per route and period with online memos, offline memos, manual (backfilled) memos, offline %, average and longest sync delay in minutes. `captured_offline` is stored on memos, visits and the other field records (`db/migrations/V0007__field_transactions.sql`) and is in `dw.fact_memo`.
- Missing: the STD split (cigarette sticks online and offline); the call split over **all** completed calls including zero-sale calls (ours counts memos only); the territory sheets; the SR columns; fractions shown as in the workbook.
- Behaviour to check against the rule above: the source says a sync after Bikroy Joma must be rejected. Our design never drops a record (late records are kept and flagged or quarantined). The owner should confirm which applies.

**Update 2026-12-02 (lane reports-sales, D-REPORTS-SALES-01, D-REPORTS-SALES-03).** Built as `online-offline-sales` (cigarette sticks) and `online-offline-calls` (all completed SR calls), per route or territory, with counts and fractions. Web Entry sticks have no device flag and are not in them. The older `online-offline` (memo counts and sync delays) is kept. Open: whether a sync after Bikroy Joma is rejected (the spec) or kept and flagged (our design).

## Open questions

- None open in the source.
- For us: how the device decides "online" at the moment of the call (see report 12: data switched on versus usable connection).
