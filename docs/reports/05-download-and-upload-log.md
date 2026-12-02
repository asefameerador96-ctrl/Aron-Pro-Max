# 05 Download and Upload Log

Source: `05 Download and Upload Log - Logic.docx` (updated with business answers) and the header rows of the sample workbook. Portal menu in Aron: Reports > Data Entry Log.

## Purpose

For each route and one date: when the device downloaded the day's data in the morning, when the day's sales were uploaded (Bikroy Joma) in the evening, and how many times each happened. Users: TSO and AMO (who has not started, who has not submitted), the support team (sync problems). It feeds the TSO app's "Not Logged In" and "Not Uploaded" lists.

## Filters / parameters

Wing, Division, Territory, Distribution House, Zone (multi-select) and **one date**. The report is daily.

## Grain

One row per route for the date. Three kinds of route appear: SR routes, AMO routes, and the dummy routes "BR" and "Institutional Sales" (one of each per zone).

## Columns

Header as read from the workbook. Row 6 holds the two group labels DOWNLOAD and UPLOAD; row 7 the titles.

| Column title | Meaning | Derivation | Unit |
|---|---|---|---|
| WING CODE, WING, DIVISION CODE, DIVISION, TERRITORY CODE, TERRITORY, HOUSE CODE, HOUSE, ZONE CODE, ZONE | Geography | master | - |
| ROUTE CODE, ROUTE | The route | master | - |
| DOWNLOAD: MAX | Time of the last download that day | MAX(download event time) | hh:mm:ss |
| DOWNLOAD: MIN | Time of the first download that day; the start-of-day time | MIN | hh:mm:ss |
| DOWNLOAD: COUNT | Number of downloads that day; 1 is normal, more means a re-login, reinstall or data problem | COUNT | events |
| DOWNLOAD: SOURCE | "app"; blank if no download | event source | - |
| UPLOAD: MAX | Time of the last upload that day; the effective submit time | MAX(upload event time) | hh:mm:ss |
| UPLOAD: MIN | Time of the first upload | MIN | hh:mm:ss |
| UPLOAD: COUNT | Number of uploads; more than 1 means sales were submitted again (sync error, memo edit) | COUNT | events |
| UPLOAD: SOURCE | "app" for Bikroy Joma from the device, "webentry" for sales entered in the portal, both when the TSO corrected some SKUs by Web Entry on a day the SR also uploaded; blank if none | event sources | - |

When COUNT is 1, MIN and MAX are equal.

## Business rules and edge cases

- Download: when the SR or AMO logs in, the app syncs the day's data: route, outlets, products, prices, stock, targets and programmes. Without it the SR cannot sell.
- Upload: at the end of the day the SR syncs and presses Bikroy Joma, which sends the day's memos. A Web Entry save is logged as an upload with source "webentry".
- Working hours are flexible; there is no deadline. Times are for information. Late starts are controlled through report 04 (first call after 10:00 AM).
- "Not Logged In" = route with no download on the date. "Not Uploaded" = route with a download and no upload.
- AMO routes are included in both lists, like SR routes.
- BR and Institutional Sales are not field routes: sales are entered by the TSO in Web Entry, they never download, their upload source is always webentry, and they are excluded from download compliance.
- App upload and Web Entry on the same route-day: the final Web Entry counts, only for the SKUs the TSO entered; other SKUs keep the app data. Made before Final Submit.
- Only successful syncs are logged; failed attempts are not shown.
- An upload without a download on the same day is a Web Entry submission.
- Recommended: log the user and the device (and app version) on each event, not only the route, so support can see which phone caused a failed or repeated sync.

## Source tables in Apsis terms

Illustrative only: sync event log (user, device, route, event type download / upload, source app / webentry, event time on device and server, app version, number of memos uploaded, result); route master (route type SR, AMO or dummy; hierarchy; visit days; active dates); user and device (user-route assignment, registered device).

## Sample workbook profile

| Sheet | Title rows | Header row | Rows under header |
|---|---|---|---|
| Sheet1 | row 3: report title with the date; row 6: DOWNLOAD / UPLOAD group labels | 7 | 10,074 |

The source document describes the distribution of start and end times and of repeated syncs for the sample day; not copied here.

## Status in our rebuild

**Built (lane reports-sr, contract 1.43.0)** as the new key `download-upload-log` (web `/reports/download-upload-log`, one date), from the stable view `dw.v_route_sync_day` (V0240). One row per active route that is planned for the date or has an event of that date, plus the dummy routes; AMO routes included. Columns built: all of the spec in its order (times as hh:mm:ss Dhaka time, DOWNLOAD MAX, MIN, COUNT, SOURCE; UPLOAD MAX, MIN, COUNT, SOURCE app / webentry / app, webentry) and ROUTE TYPE (extra, last). UPLOAD COUNT is Sales Submit presses plus Web Entry saves, not sync batches (the owner question below is answered that way, as the spec defines it). The earlier per-user report keeps its key `data-entry-log`, now titled "Data Entry Log by User"; the national login/submit card and its lists are unchanged.

Not built: the user, device and app version of each event (recommended by the spec; the sync event log keeps no per-route-day event for downloads, only the count and the first and last time); a row for a route with no assignment, no plan and no event on the date.

## Open questions

- None open in the source.
- For us: whether "upload count" should count Bikroy Joma presses (sales submits) or sync batches. The offline-first app uploads in batches through the day, so the two differ.
