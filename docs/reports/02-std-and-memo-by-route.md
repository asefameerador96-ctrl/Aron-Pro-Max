# 02 STD & Memo Report (by route, by SKU, by day)

Source: `02 STD and Memo By Route - Logic.docx` (version 2, updated with business answers) and the header row of the sample workbook.

## Purpose

Sales quantity (STD) and number of memos for every product, for every route and SR, for every day. It is the outlet-level memo data (report 03) added up by route. Used at every level of the sales organisation to follow volume and reach by product; the TSO checks it before Final Submit.

## Filters / parameters

| Filter | Options |
|---|---|
| Location | Wing, Division, Territory, House, Zone; multi-select |
| Location level (grain of rows) | Route, Zone, Territory, Division, Wing |
| Product level (grain of columns) | SKU, Variant, Brand, Segment, Category |
| Category / select products | Cigarette, Bidi, Lighter, Match; then products of the chosen level |
| Data grouping | By day, or one total for the period |
| Classification type (channel) | All Channels, or split by GT, Astha, MT, HoReCa, RCC, DCC |
| Report type | STD, Memo, or both |
| Active status | All, Active, Inactive |
| Date range | From and to |

## Grain

In the sample: one row per route, SR and day (every calendar day, Fridays included, zero rows included), plus subtotal rows. Columns: two per product.

## Columns

Header as read from the workbook.

| Column title | Meaning | Derivation | Unit |
|---|---|---|---|
| Wing_Code, Wing | Wing | geography | - |
| Division_Code, Division | Division | geography | - |
| Territory_Code, Territory | Territory | geography | - |
| House_Code, House | Distributor house serving the route | geography | - |
| Zone_Code, Zone | Zone (Final Submit is per zone per day) | geography | - |
| Route_Code, Route | SR route, also called section | geography | - |
| Username, Sr_Name | Login id and name of the SR assigned to the route on the memo date; blank when none | SR-route assignment history | - |
| Date | Sales date (by-day option only) | memo date | date |
| `<SKU> STD` (one per SKU, e.g. `MaxR-10S STD`) | Quantity of that product sold on that date (not a running total) | SUM(quantity) of memo lines; Web Entry replaces app lines for the SKUs it covers | sticks (cigarette, bidi), pieces (lighter), dozens (match) |
| `<SKU> Memo` | Memos that contain that product | COUNT(DISTINCT memo) with a line of the product; for Web Entry the number typed by the TSO | memos |
| Total Cigarette STD, Total Bidi STD, Total Lighter STD, Total Match STD | Sum of the STD of the category's SKUs | sum | category unit |
| Total Cigarette Memo, Total Bidi Memo, Total Lighter Memo, Total Match Memo | Distinct memos with at least one SKU of the category. Not the sum of SKU memo columns | count distinct; for Web Entry typed by the TSO | memos |

The sample header has 15 identifying columns, 42 SKU pairs and 4 category total pairs (107 columns). A row above the header carries the channel label ("All Channels").

Subtotal rows: `ZONE (name) TOTAL`, `TERRITORY ... TOTAL`, `DIVISION ... TOTAL`, `WING ... TOTAL`, `GRAND TOTAL`. They hold the whole period (no date). Data exports should leave them out.

## Business rules and edge cases

- Data flow of the day: stock issue to the SR in the morning (SRs are van sellers) > outlet calls, one memo per outlet per call, printed > memo edits > sales submit (Bikroy Joma) > Web Entry as the exception > Final Submit per zone > report.
- Memos are never cancelled. An SR can edit a memo only inside the geo-fence, with a reason, and not if QC was entered. The edited memo is the final memo. After Final Submit no memo can be edited. Credit (baki) and later collection do not change quantity.
- Calls outside the radius are allowed as Force Sale with a reason.
- Web Entry: when the app is not used, the TSO enters for a route and date the successful calls and, per SKU, Issue, Return and Memos. Sales = Issue minus Return. No outlet, no memo lines. Also used for the BR and Institutional Sales routes and to correct a route before Final Submit. The final Web Entry replaces the app figures **for the SKUs entered** on that route and date; the other SKUs keep the app data.
- Web Entry category memo count is typed by the TSO (it cannot be counted from per-SKU entries); the Web Entry screen needs a category memo field. Memo count should be mandatory when a quantity is entered.
- STD can be added freely across products of one category and across locations.
- Memo must be recounted at each product level; across locations it can be added (a memo belongs to one route).
- Route and SR: the route on the memo and the SR assigned to that route on the memo date (history, not the current assignment).
- Channel split: the channel of the outlet on the memo date. Channels: GT, Astha (sub-channels Diamond, Gold, Platinum), MT, HoReCa, RCC (route wholesale), DCC (wholesale outlets).
- Percentages built on this report (CPR, BSR, achievement) are recalculated from summed counts, never averaged.
- Friday rows exist and are always zero. To list every route and day including zeros, start from a route x calendar table.
- Day lock: after Final Submit for a zone and date the figures must not change.
- Units confirmed by the data: cigarette quantities are multiples of 10; 25s bidi multiples of 25.
- No value (taka) version is wanted; the report stays in quantity.
- Zero-quantity memos (all lines edited to zero) should be excluded from memo counts.
- Routes with no SR can still show sales (SR left mid-month); use the assignment valid on the memo date.

## Source tables in Apsis terms

Illustrative names in the document, not Apsis table names: memo header (id, version, latest-version flag, date and time, outlet, route, SR, edit reason, force-sale flag, GPS, synced time); memo line (SKU, quantity, unit price, line value); Web Entry (route, SR, date, SKU, issue, return, memo count, successful calls, entered by / at); Final Submit log; outlet master history (route, channel, sub-channel, status, validity); route and geography master with visit days and validity; SR-route assignment; product master.

## Sample workbook profile

| Sheet | Title rows | Header row | Rows under header |
|---|---|---|---|
| STD & Memo Report | row 2: report title with the date range; row 8: channel label | 9 | 403,882 (the document says 402,480 data rows + 1,402 subtotal rows) |

The source document carries acceptance totals per category and reconciliation checks against report 03; not copied here.

## Status in our rebuild

**Partly.**

- Have: `route-std` (route x SKU for the period: sold, free, gross, memos; filters period, geo, category, product type, products) and `route-memo` (route x period memo counts and money) in `backend/analytics/src/main/kotlin/com/aktcl/aron/backend/analytics/ReportHandlersA.kt`; web pages `/reports/route-std`, `/reports/route-memo` (`web/src/lib/reports/catalog.ts`); aggregates `dw.agg_daily_route_sku`, `dw.agg_daily_route_brand`, `dw.agg_daily_route_variant`, `dw.agg_daily_route_segment`; channel view `dw.v_route_day_channel`; Web Entry tables and API (`db/migrations/V0039__web_entry_tables.sql`, `/v1/web-entry/route-day`, `/v1/web-entry/outlet-sku`, `backend/masterdata/.../WebEntry.kt`).
- Note: our report key `std-memo` is a different thing (one row per memo).
- Missing: the by-day grain for route x SKU; SR columns; the wide layout (two columns per product) with distinct category memo totals; choice of location level and product level; channel split; zero rows for every route-day; subtotal handling. Not checked: whether our Web Entry replaces app figures per SKU as described, and whether it has a category memo field.

**Update 2026-12-02 (lane reports-sales, D-REPORTS-SALES-01).** Built as the new key `std-memo-by-route`: location level (wing, division, territory, zone or route), product level (category, segment, brand, variant or SKU), by day or period, STD and Memo per product (two columns each), category totals with distinct memos, the SR of the day, Web Entry per SKU. Still missing: the channel split (no per-SKU-per-channel aggregate exists), the STD/Memo/both selector (always both), the active-status filter, a category memo field on the Web Entry (the web memo count of a category is the largest count of a counted line), subtotal rows (data exports leave them out), zero rows for a period total (only by day). `route-std` and `route-memo` are unchanged.

## Open questions

- None listed as open by the source (business answers confirmed).
- For us: whether the wide Excel layout is required or a long (row per route-day-product) export is acceptable.

**Update 2026-12-27 (D-PORTAL-PARITY-15).** `classification` = `channel` or `sub_channel` gives one row more per class of the outlets, with the column `classification` after the place. Quantity without an outlet (Web Entry) or without a sub channel is "Not classified"; the rows add up to Total. No subtotal rows in that layout.
