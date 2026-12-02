# 03 By Outlet Report (by outlet, by SKU, by day)

Source: `03 By Outlet STD and Memo - Logic.docx` and the header row of the sample workbook.

## Purpose

The lowest level of sales data: what each outlet bought. Report 02 is this report added up by route; CPR and BSR are built from the same outlet-level memos. Used to answer: which outlets bought a brand or SKU this month and how much; which outlets on a route bought nothing; on which day an outlet bought and whether that was the route's visit day.

## Filters / parameters

| Filter | Options |
|---|---|
| Location | Wing, Division, Territory, Distribution House, Zone; multi-select |
| Category | Cigarette, Bidi, Lighter, Match |
| Product type | SKU, Variant, Brand, Segment, Category, or Total |
| Select products | One or more products of the chosen level |
| Active status | All, Active, Inactive outlets |
| Sub-channel / Channel | GT, Astha tiers (Diamond, Gold, Platinum), RCC, DCC, MT, HoReCa |
| Report type (layout) | By SKU (period totals, STD and Memo per product) or By Day (one column per day) |
| Date range | From and to |
| STD criteria ('000) and Memo criteria | Show only outlets whose STD or Memo is greater than the value entered |
| Outlet code | One outlet |

## Grain

One row per outlet. By SKU layout: two columns per product (std, memo) for the period. By Day layout: one column per date holding the STD of the selected product.

## Columns

Header as read from the workbook (By SKU layout).

| Column title | Meaning | Derivation | Unit |
|---|---|---|---|
| Wing Code, Wing; Division Code, Division; Territory Code, Territory; House Code, House | Geography | master | - |
| Zone Code, Zone | Zone. Zone Code is not always filled in the current system | master | - |
| Route Code, Route | Route (section) | master | - |
| Visit Frequency | Visits per week (3, or 6 for daily; 2 also occurs) | route schedule | per week |
| Visit Day | Scheduled weekdays, as text | route schedule | - |
| Sales_Rep_Id, Sales_Rep_Name | SR assigned to the route. "Vacant" when none | assignment | - |
| Phone_No | The SR's phone number (personal data) | SR master | - |
| Status | Outlet status: Active or Inactive | outlet master | - |
| Latitude, Longitude | Outlet's saved location, used for geo-fencing | outlet master | degrees |
| Outlet Code | Unique outlet id. Two formats: numeric, and route-based for outlets created on the SR device | outlet master | - |
| Outlet Name | Shop name | outlet master | - |
| Cluster | Local market or area of the outlet | outlet master | - |
| Cluster Type | Classification of the cluster (Transit Hub, Residential and a few others); almost unused | outlet master | - |
| Sub-Channel | GT, Diamond, Gold, Platinum, RCC, DCC, MT, HoReCa | outlet master | - |
| Channel | GT, Astha, RCC, DCC, MT, HoReCa | outlet master | - |
| `<SKU>` block, sub-column std | Quantity of the SKU sold to the outlet in the period | SUM(quantity) of memo lines | sticks / pieces / dozens |
| `<SKU>` block, sub-column memo | Memos to the outlet containing the SKU; in practice the number of days the outlet bought it | COUNT(DISTINCT memo) | memos |

By Day layout (from the document, no workbook sample): one column per date (titled like "1st september") with the STD of the selected product; memo is not shown; a non-zero cell means one memo that day.

## Business rules and edge cases

- Latest memo version only (an edited memo is the final memo).
- At Brand or Category level a memo with several SKUs of that brand counts once.
- Route figures = sum of the outlet rows of the route.
- Strike = an outlet with memo > 0. (This document states CPR and BSR over "total outlets"; report 07 gives the confirmed denominator, Target Outlets.)
- Criteria filters (STD > x, Memo > y) apply after the outlet totals are calculated, never to single memos.
- Outlet attributes (route, SR, channel, status) are taken as they were on the memo date, so a moved outlet's past sales stay with the old route.
- To list every outlet including zero rows, start from the outlet master; to list only buying outlets, start from the memos. Aron does the second when a criteria filter is set.
- Vacant routes: covered by an additional SR, or the AMO uses the route's device, or an SR sells through the AMO device. The sales always belong to the route. The new system should store the route on each memo and, separately, the user and device that created it.
- Matches: sold in dozens, but campaign quantities are given in pieces and stored today as a fraction of a dozen (pieces / 12). The outlet report rounds these down per outlet, the route report does not, so route STD is higher than the sum of outlets. The new system must store match quantity in pieces and convert to dozens (with decimals) only for display.
- Web Entry sales (BR, Institutional Sales, manual hill routes) have no outlet, so they can never appear at outlet level; this is the main difference between reports 02 and 03.
- No outlet is served on Friday; Friday (or any non-working day) in a route schedule is an input error and must be blocked.
- Outlet codes are unique; both formats stay. Stray leading characters in some codes should be prevented by input validation.
- Closed outlets are part of the outlet report data (confirmed in report 10).
- There is no "BCC" channel. RCC = route wholesale; DCC = wholesale outlets.
- Size: one month at outlet x SKU level is a very large Excel file; the new system should offer CSV export or a database view at this level.
- Data quality notes: some outlets have no sub-channel, some have latitude and longitude 0 (cannot be geo-fenced), phone number blank for many rows.

## Source tables in Apsis terms

Illustrative only: memo header, memo line, outlet master (code, name, lat/long, cluster, cluster type, sub-channel, channel, status, created and closed dates), outlet-route assignment history, route master (visit frequency, visit days), SR master and SR-route assignment, product master.

## Sample workbook profile

| Sheet | Title rows | Header row | Rows under header |
|---|---|---|---|
| By outlet by sku | row 2: report title with the date range | 7 | 609,778 (one of them the std / memo sub-header; the document says 609,777 outlets) |

Header: 26 identifying columns, then 42 SKU blocks of two columns. The sub-header row was not read.

## Status in our rebuild

**Partly.**

- Have: `by-outlet` and `by-outlet-by-day` reports (`ReportHandlersA.kt`, `outletSpec`): outlet code, name, route, channel, memos, quantity sold per **category** (cigarette, bidi, lighter, match), net, due, dues collected; filters period, geo, outlet code, active status, sub-channels. Web pages `/reports/by-outlet`, `/reports/by-outlet-by-day`. Sources for more: `dw.agg_daily_outlet_sku`, `dw.v_outlet_sku_daily`, `dw.v_dim_outlet_history`.
- Missing: per-product std and memo columns (any product level), visit frequency and visit day, SR columns, status, latitude and longitude, cluster, cluster type, sub-channel as columns; STD and memo criteria; the by-day pivot for a selected product; zero-row listing from the outlet master. Our outlet rows start from activity (memo, visit or due collection), not from the master.

**Update 2026-12-02 (lane reports-sales, D-REPORTS-SALES-01).** Built as the new key `by-outlet-product` (By SKU layout): the 26 leading columns of the spec, STD and Memo per product of the chosen level, every outlet of the master in reach (zero rows) unless a criterion is set, STD criterion in thousands, memo criterion, outlet code, active status. Still missing: the By Day layout (one column per date), channel/sub-channel filter, placement, route and SR as they were on the memo date (today's are shown), the Cluster Type and Sub-Channel are today's labels. `by-outlet` and `by-outlet-by-day` are unchanged.

## Open questions

- None open in the source (business answers confirmed).
- For us: lighter and bidi field units versus the base units of this report (rule 5 in `CLAUDE.md` says the dashboard shows base units).
