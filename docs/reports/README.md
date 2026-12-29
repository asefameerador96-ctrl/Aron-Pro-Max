# Report specifications (from the owner's report explanation documents)

Sanitised specs of the reports the current Aron portal produces, written from the owner's report-logic documents and from the **header rows only** of the sample workbooks (rule 16 of `CLAUDE.md`). Written 2026-12-02.

## How these were made, and what they do not contain

- The logic documents (14 `.docx`, converted to text) were read in full.
- From each sample workbook only the sheet names, the title rows above the header, the header row and the `<dimension>` (row count) were read, with a streaming script. No data row was opened, printed or copied.
- No person names, phone numbers, login IDs, outlet names or addresses are in these files. Examples in the source that used real people or outlets were dropped or replaced by synthetic ones.
- Company sales totals, cashback totals and the "acceptance check" figures of the source documents are **not** copied here (the repository is public). They stay in the source documents; each spec says which checks exist.
- Several workbooks have a two-row header (a product or date name on the first row, sub-columns such as `std` / `memo` under it). Only the first header row was read; the sub-columns are taken from the logic document and marked so.
- "Rows" below is the number of sheet rows under the header row, from the sheet dimension. Where the header has a second tier, one of those rows is the sub-header.

## Index

| No | Report | Spec | Source logic document | Sample workbook (size) | Sheets | Rows under header | Status in our rebuild |
|---|---|---|---|---|---|---|---|
| 00 | Product Master | [00-product-master.md](00-product-master.md) | none (workbook has its own Guide sheet) | `00 Product Master - Report.xlsx` (42 KB) | Guide, Product Master, Categories, Segments, Brands, Variants, Product Tree, Price Types, Data Issues | 42 (Product Master) | built as nine reports (lane reports-master, contract 1.44.0); see the spec's status section |
| 01 | Geo Fencing Progression | [01-geo-fencing-progression.md](01-geo-fencing-progression.md) | `01 Geo Fencing Progression - Logic.docx` + `... (user notes).docx` | `01 Geo Fencing Progression - Report.xlsx` (0.5 MB) | Territory_Progression, Route_Progression | 34; 1,326 | built (see docs/requests/contract-1.42-geo-call-reports.md) |
| 02 | STD and Memo By Route | [02-std-and-memo-by-route.md](02-std-and-memo-by-route.md) | `02 STD and Memo By Route - Logic.docx` | `02 STD and Memo By Route - Report.xlsx` (119 MB) | STD & Memo Report | 403,882 | partly (new key `std-memo-by-route` built to the spec; channel split missing) |
| 03 | By Outlet STD and Memo | [03-by-outlet-std-and-memo.md](03-by-outlet-std-and-memo.md) | `03 By Outlet STD and Memo - Logic.docx` | `03 By Outlet STD and Memo - Report.xlsx` (207 MB) | By outlet by sku | 609,778 | partly (new key `by-outlet-product` built, By SKU layout; By Day layout and as-of-memo-date placement missing) |
| 04 | SR Efficiency | [04-sr-efficiency.md](04-sr-efficiency.md) | `04 SR Efficiency - Logic.docx` | `04 SR Efficiency - Report.xlsx` (84 MB) | 13 sheets (Summary, 4 Top sheets, 7 exception sheets, Raw Data) | 339,870 (Raw Data) | built (13 sheets as keys `sr-air-*`; ours stays as `sr-efficiency`, "SR Productivity by Route") |
| 05 | Download and Upload Log | [05-download-and-upload-log.md](05-download-and-upload-log.md) | `05 Download and Upload Log - Logic.docx` | `05 Download and Upload Log - Report.xlsx` (0.9 MB) | Sheet1 | 10,074 | built (`download-upload-log`, per route) |
| 06 | Final Submit Log | [06-final-submit-log.md](06-final-submit-log.md) | `06 Final Submit Log - Logic.docx` | `06 Final Submit Log - Report.xlsx` (76 KB) | Sheet1 | 1,046 | built (`final-submit-zone-log`, per zone) |
| 07 | CPR and BSR | [07-cpr-and-bsr.md](07-cpr-and-bsr.md) | `07 CPR and BSR - Logic.docx` | `07 CPR and BSR - Report.xlsx` (4.6 MB) | Route wise BSR & CPR | 11,306 | built as `cpr-bsr-by-route` (BSR = memos / Target Outlets); the older `route-bsr-cpr` keeps its call/memo ratio |
| 08 | Astha Outlet | [08-astha-outlet.md](08-astha-outlet.md) | `08 Astha Outlet - Logic.docx` | `08 Astha Outlet - Report.xlsx` (11.5 MB) | All_Cigarette | 75,788 | built (key `astha`, lane reports-master); the per-brand reach list and gift eligibility are not |
| 09 | Promotion | [09-promotion.md](09-promotion.md) | `09 Promotion - Logic.docx` | `09a` Cigarette (32 MB), `09b` Bidi (0.3 MB), `09c` Lighter (5.9 MB), `09d` Match (4.6 MB) | Promotion report (each) | 560,989; 4,160; 102,102; 77,978 | built (key `promotion`, lane reports-master); Card and non-product gifts are not |
| 10 | By Outlet Geo Capture | [10-by-outlet-geo-capture.md](10-by-outlet-geo-capture.md) | `10 By Outlet Geo Capture - Logic.docx` | `10 By Outlet Geo Capture - Report.xlsx` (42 MB) | By_Outlet_Geo_Report | 738,279 | built (see docs/requests/contract-1.42-geo-call-reports.md) |
| 11 | Online Offline Sales | [11-online-offline-sales.md](11-online-offline-sales.md) | `11 Online Offline Sales - Logic.docx` | `11 Online Offline Sales - Report.xlsx` (1.9 MB) | Territory Sales(Cigarette), Route Sales(Cigarette), Territory Wise Call, Route Wise Call | 291; 11,269; 291; 11,269 | built as `online-offline-sales` and `online-offline-calls` (Web Entry has no flag, left out); the older `online-offline` stays |
| 12 | SR Call Details | [12-sr-call-details.md](12-sr-call-details.md) | `12 SR Call Details - Logic.docx` | `12a` Zero Memo Reasoning (53 MB), `12b` No Internet Memo (12.5 MB) | By Outlet Zero Memo Reasoning; By Outlet No Internet Memo | 254,842; 37,124 | built (see docs/requests/contract-1.42-geo-call-reports.md) |
| 13 | Web Portal Dashboard | [13-web-portal-dashboard.md](13-web-portal-dashboard.md) | `13 Web Portal Dashboard - Logic.docx` | none (screenshots inside the document) | - | - | built (every card has an endpoint and a page; look not re-checked here) |
| 14 | Territory target | [14-territory-target.md](14-territory-target.md) | the owner's target process | the owner's route-wise target sheet | Target Setting Sample | - | built (Target Engine, V0425) |
| 15 | FF-KPI | [15-ff-kpi.md](15-ff-kpi.md) | the owner's KPI module document and KPI sheet | none | KPI Report | - | built (KPI engine, V0426) |
| 16 | GIGO | [16-gigo.md](16-gigo.md) | one exported month of the current portal (headings and counts) | none | `/reports/gigo` | - | built (`gigo-workbook`) |
| 17 | TSO SR Daily Dashboard | [17-tso-sr-daily.md](17-tso-sr-daily.md) | one exported day of the current portal (sheet names and headings) | none | `/reports/tso-sr-daily` | - | built (`tso-sr-daily-workbook`) |
| 18 | Campaign rewards | [18-campaign-rewards.md](18-campaign-rewards.md) | the vendor's Superstar Reward and Maxim files | none | Maxim Trend Setter, Superstar Campaign, Superstar Reward | - | built |

"Status" is strict: "built" only where an endpoint or page that produces the report's grain and columns was seen in the code. Evidence paths are in each spec.

## Shared definitions (used by several reports)

| Term | Definition in the source documents |
|---|---|
| STD | "Sales Till Date": quantity sold in the period (or on the day, in a by-day layout). Sticks for cigarettes and bidi, pieces for lighters, dozens for matches. Never a running total inside a by-day layout. |
| Memo | The order the SR takes at one outlet on one visit. Never cancelled. If edited, the latest version is the final memo and replaces the original. In practice one memo per outlet per visit day. A memo count is a distinct count and is re-counted at every product level. |
| Successful call (strike) | An outlet visit that produced a memo with quantity above 0. A zero sale is a call but not a strike. |
| Total call | Every completed outlet call, with or without a sale. |
| Zero memo call | A completed call with no memo (or a memo edited down to zero). The SR must pick one of four fixed reasons. |
| Target Outlets | Sum over the scheduled visit days of the period of the active outlets assigned to the route on that day. |
| CPR | Successful calls / Target Outlets. |
| BSR | Memos containing the product / Target Outlets. |
| Geo-fenced call | A call completed with the phone within the radius (20, 50 or 100 m) of the outlet's saved location; straight-line distance. Otherwise it is a Force Sale (allowed, with a reason and a photo). |
| Download | The morning sync of the day's data to the device at login. |
| Upload / Bikroy Joma | The SR's end-of-day sales submit. After it no further sale is possible for the day. |
| Web Entry | Sales typed into the portal by the TSO for a route and date: per SKU Issue, Return and Memos (sales = Issue minus Return), no outlet. Replaces app figures only for the SKUs entered. |
| Final Submit | The TSO's lock of a zone for a date. Automatic at midnight for zones still open. |
| Offline memo | A memo created while the device had no internet; the flag stays after sync. |
| Working day | Every day except Friday and public holidays. |
| Dummy routes | "BR" and "Institutional Sales": one of each per zone, Web Entry only, never download. |
| Manual route | A route without internet coverage, entered by Web Entry; left out of CPR and BSR. |
