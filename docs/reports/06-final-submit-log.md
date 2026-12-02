# 06 Final Submit Log

Source: `06 Final Submit Log - Logic.docx` (updated with business answers) and the header row of the sample workbook. Portal menu in Aron: Reports > Final Submit Log Report.

## Purpose

For each zone and one date: whether the TSO has final-submitted the day's sales, at what time, and how many times. Users: TSO (own zones), DMO and Wing Manager (which zones are still open), MIS (day-close status before reports are shared).

## Filters / parameters

Wing, Division, Territory, Distribution House, Zone (multi-select), **one date**, and Submit Status (Done / Not Done).

## Grain

One row per zone for the date.

## Columns

Header as read from the workbook.

| Column title | Meaning | Derivation | Unit |
|---|---|---|---|
| WING CODE, WING, DIVISION CODE, DIVISION, TERRITORY CODE, TERRITORY, HOUSE CODE, HOUSE | Geography above the zone | master | - |
| ZONE CODE, ZONE | The zone | master | - |
| SUBMIT STATUS | "Done" if at least one Final Submit exists for the zone and date, else "Not Done" | existence | - |
| MAX TIME | Time of the last Final Submit that day | MAX | hh:mm:ss |
| MIN TIME | Time of the first Final Submit | MIN | hh:mm:ss |
| COUNT | Number of Final Submit actions. In the new system 1 for a submitted zone, more only after a backend re-open | COUNT | events |

Recommended new column: SUBMIT TYPE = Manual, Auto (midnight), or Re-opened and resubmitted.

## Business rules and edge cases

- Final Submit is the last step of the daily cycle: SR upload (report 05) > TSO checks the DSS report (route-wise sales summary) for the zone and corrects by Web Entry where needed (Web Entry replaces app figures only for the SKUs entered; BR and Institutional Sales are entered here) > Final Submit in the portal (Data Entry > Final Submit) or the TSO app > lock.
- The submit screen lists the zone's routes with SR and upload status and reminds the TSO to check the DSS report first.
- Lock: once a zone-date is Done, app uploads, memo edits and Web Entry for that zone-date are blocked.
- Second submit: ignored. It shows an "already submitted" alert and changes nothing (no new event, times unchanged). In Aron the count can be more than 1.
- Re-opening: not allowed in normal operation. Only the backend developer can re-open a zone-date, on special request; every re-open is logged (who requested, who did it, when, why).
- Routes not uploaded: Final Submit is allowed, but the TSO is warned with the list of routes that downloaded and did not upload, and must confirm.
- Deadline: 12:00 midnight. Zones still open at midnight are submitted automatically (submitted by SYSTEM). The report should show auto-submitted zones apart.
- Zones listed: all active zones, including zones with no SR routes (only AMO, BR and Institutional Sales). Aron appears to omit such zones.
- In the sample every Final Submit came after the zone's last SR upload.

## Source tables in Apsis terms

Illustrative only: final submit event (zone, sales date, submitted by user or SYSTEM, submitted at, channel portal / TSO app / auto, routes uploaded and not uploaded at that moment, warning acknowledged); re-open log (zone, date, requested by, approved by, done by, done at, reason); zone and route master (route type, active dates); upload log from report 05.

## Sample workbook profile

| Sheet | Title rows | Header row | Rows under header |
|---|---|---|---|
| Sheet1 | row 3: report title with the date | 7 | 1,046 |

## Status in our rebuild

**Built (lane reports-sr, contract 1.43.0)** as the new key `final-submit-zone-log` (web `/reports/final-submit-zone-log`, one date), over `dw.v_final_submit_log` (no new view). One row per ACTIVE zone, including a zone with no routes; columns built: all of the spec in its order (SUBMIT STATUS Done / Not Done, MAX TIME, MIN TIME, COUNT) and SUBMIT TYPE (extra, last: Manual, Auto, Re-opened and resubmitted, Re-opened); the Submit Status filter is the new `ReportQuery.submit_status`. The earlier per-route report keeps its key `final-submit-log`, now titled "Final Submit Log by Route" (the day-control page and the SR app read it).

Not built or not verified: who re-opened and why (the re-open log is not in this report); geography is the zone's current place in the hierarchy, not as it was on the date; the second-submit-is-ignored rule, the not-uploaded warning and the upload block after the lock are behaviour, not report, and were not re-checked here.

## Open questions

- None open in the source.
- For us: the memory note for the TSO build says late sales are "accept and flag"; the source says uploads for a locked zone-date are blocked. The two need to be reconciled by the owner.
