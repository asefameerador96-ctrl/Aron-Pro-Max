# 07 Route-wise CPR & BSR Report

Source: `07 CPR and BSR - Logic.docx` (updated with business answers) and the header row of the sample workbook. Portal menu in Aron: Reports > Route Wise BSR & CPR Report.

## Purpose

For each route: how many outlet visits were planned (Target Outlets), how many produced a memo (Successful Call), the strike rate (CPR), and for every product the number of memos and the Brand Strike Rate (BSR). CPR shows coverage (did the SR sell at all); BSR shows reach (did the SR sell the key products). Users: AMO and TSO (route coverage and product reach), DMO and Wing Manager (comparison across routes).

## Filters / parameters

| Filter | Options |
|---|---|
| Location | Wing, Division, Territory, Distribution House, Zone; multi-select |
| Date range | From and to |
| Category | Cigarette, Bidi, Lighter, Match |
| Product type | SKU, Variant, Brand, Segment, Category |
| Active status / select products | Outlet status; which products to show |

## Grain

One row per route (SR routes only). Two columns per product.

## Columns

Header as read from the workbook (first tier); the Memo / BSR sub-columns are from the document.

| Column title | Meaning | Derivation | Unit |
|---|---|---|---|
| Wing, Division, Territory_Code, Territory, Zone | Geography | master | - |
| Route_Code, Route | The SR route | master | - |
| Target Outlets | Planned outlet visits in the period | SUM over scheduled visit days d in the period of (active outlets assigned to the route on day d) | outlet-visits |
| Successful Call | Outlet visits that produced a memo in the period, any category | COUNT(DISTINCT memo) | calls |
| CPR | Strike rate | Successful Call / Target Outlets | ratio |
| `<product>` block: Memo | Memos containing the product in the period; same as the Memo of report 02 | COUNT(DISTINCT memo) with the product | memos |
| `<product>` block: BSR | Brand Strike Rate | `<product>` Memo / Target Outlets | ratio |

## Business rules and edge cases

- Target Outlets is counted day by day, so outlets added or closed during the month change it. A route visited three days a week has 13 visit days in a 30-day month with 4 Fridays; two days a week 8 or 9; daily 26. Synthetic example: 50 outlets x 13 visit days = 650 target outlets; 520 successful calls gives CPR 80%; 455 memos with a product gives BSR 70%.
- Visit days come from the route schedule. Fridays and holidays are not visit days.
- An SR cannot visit a route on a day it is not scheduled (the app does not allow it), so successful calls always fall on scheduled days and CPR cannot exceed 100%.
- Memo per product is a distinct count. At Brand, Variant, Segment or Category level a memo with several SKUs of that product counts once, so BSR for a brand is **not** the sum of its SKU BSRs.
- Higher levels: sum Target Outlets, Successful Calls and Memos over the routes, then divide. Never average route percentages.
- Web Entry: successful calls and memos entered by Web Entry (per SKU) count the same way; where Web Entry replaces app data for a SKU, its memos replace the app memos for that SKU.
- Not included: BR and Institutional Sales routes, and manual routes (no internet coverage; the TSO enters their sales by Web Entry, so they have no outlet-level calls). The new system needs a route attribute "Manual (no internet)" rather than relying on missing data.
- Report 02 also defines "Call/Memo ratio by brand" = brand memos / total memos (the share of buying outlets that took the brand). That is a different measure from BSR.

## Source tables in Apsis terms

Illustrative only: route schedule (visit weekdays with validity); outlet-route assignment and outlet status with validity; working-day calendar (Fridays and public holidays marked); memo header and lines; Web Entry.

## Sample workbook profile

| Sheet | Title rows | Header row | Rows under header |
|---|---|---|---|
| Route wise BSR & CPR | row 2: report title with the date range | 6 | 11,306 (one of them the Memo / BSR sub-header; the document says 11,305 routes) |

Header: 10 leading columns, then 42 product blocks of two columns. The sub-header row was not read. The source document carries company and wing CPR figures and the highest BSRs; not copied here.

## Status in our rebuild

**Partly, and the BSR formula differs.**

- Have: `route-bsr-cpr` report (`ReportHandlersA.kt`), web `/reports/cpr-bsr`: one row per route x **brand** with target outlets, successful calls, CPR % (= successful calls / target outlets on planned route-days), active memos, memos with the brand, BSR %. Also `sales-summary` (AMO app) with the same route x brand figures (`ReportHandlersB.kt`), and the national cards `/v1/dashboards/national/cpr` and `/v1/dashboards/national/brand-cpr`.
- **Difference:** our `bsr_pct` is `brand memos / active memos of the route` (`round(100.0 * br.bm / nullif(rt.memos, 0), 2)`). The source defines BSR as `memos with the product / Target Outlets`. What we compute is the source's "Call/Memo ratio by brand". The national brand card has a configurable denominator (`cfg.kpi.brand_cpr_denominator.tso`: successful calls by default, or target outlets; `NationalDashboard.kt`).
- Missing: product levels other than brand (SKU, variant, segment, category); the wide one-row-per-route layout; the "manual route" attribute and its exclusion; Web Entry calls and memos in the counts (not verified).
- Not verified: that our target outlets are counted day by day from the outlet history in the same way.

**Update 2026-12-02 (lane reports-sales, D-REPORTS-SALES-01, D-REPORTS-SALES-02).** Built as the new key `cpr-bsr-by-route`: BSR = memos containing the product / Target Outlets, CPR = successful calls / Target Outlets, summed then divided at higher levels, normal planned SR route-days only (manual, dummy and AMO routes left out), any product level. The older `route-bsr-cpr` and `sales-summary` keep `bsr_pct` = memos with the brand / the route's active memos (the spec's call/memo ratio); that figure was NOT changed. Update (D-REPORTS-SALES-06): Web Entry successful calls and targets now count (the greater of app and web per route-day, never the sum), and a planned route-day with no frozen target (no bundle downloaded: absent SR, Web Entry day) takes the route's active outlets as Target Outlets, so numerator and denominator cover the same route-days. Still missing: Target Outlets as of each day from the outlet history (the fallback uses today's active outlets).

## Open questions

- None open in the source.
- For us: which BSR the owner wants on each screen (per Target Outlets as in this report, or per memo as our report does today).
