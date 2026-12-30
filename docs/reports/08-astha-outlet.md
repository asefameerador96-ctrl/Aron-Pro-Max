# 08 Astha Outlet Report (target versus achievement)

Source: `08 Astha Outlet - Logic.docx` (updated with business answers) and the header row of the sample workbook. Title in Aron: "Outlet wise Total Sales & Memo Target vs Actual Sales & Memo (Only Cigarette)". Portal menu: Reports > Astha Report.

## Purpose

For each Astha (partner) outlet: its tier, its target for the period, what it has bought so far, achievement % and what remains, for volume, value and number of memos. Users: the Astha team (programme and gifts), TSO (gift selection in the portal), AMO and SR (outlet follow-up in the app).

## Filters / parameters

Wing, Division, Territory, Distribution House, Zone (multi-select); Year; Quarter; one or more Months of that quarter. The sample is the quarter view for all cigarettes. The app shows the same figures by brand.

## Grain

One row per Astha outlet for the selected period.

## Columns

First-tier header as read from the workbook; the measures under the `Sales` and `Memo` groups are from the document (the second header row was not read).

| Column title | Meaning | Derivation | Unit |
|---|---|---|---|
| SL | Row number | - | - |
| Wing, Division, Territory Code, Territory, Zone | Geography | master | - |
| Route Code, Route | The outlet's route; the Route text also carries the visit days | master | - |
| Route Frequency | Visits per week: 2, 3 or 6 (daily) | route schedule | per week |
| Astha Outlet Name, Outlet Code | The outlet and its unique code | master | - |
| Mobile No | The owner's phone (personal data) | master | - |
| Astha Category | The outlet's tier for the period: Platinum, Diamond, Gold or Silver | target upload | - |
| Sales, Volume: Total Target | Volume target for the selected period | uploaded (sum of monthly targets for a quarter) | sticks |
| Sales, Volume: Till Date Volume | Cigarette sticks bought from the start of the period to the report date | SUM(quantity) of cigarette memo lines | sticks |
| Sales, Volume: Achievement % | | Till Date Volume / Total Target x 100 | % |
| Sales, Volume: Remaining Volume | | MAX(Total Target - Till Date Volume, 0) | sticks |
| Sales, Value: Total Target | Value target | uploaded | taka |
| Sales, Value: Till Date Value | Value achieved | SUM of the memo line value **as shown on the SR's device at the time of sale** | taka |
| Sales, Value: Achievement %, Remaining Value | As for volume | same formulas | %, taka |
| Memo: Total Target | Memos the outlet should have in the period | uploaded | memos |
| Memo: Till Date Memo | Memos containing cigarettes for the outlet so far | COUNT(DISTINCT memo) with cigarettes | memos |
| Memo: Achievement %, Remaining Memo | As for volume | same formulas | %, memos |

## Business rules and edge cases

- Astha is the channel; the Astha Category (Platinum, Diamond, Gold, Silver) is the sub-channel. Targets are set by sub-channel.
- The Astha team sets a **quarterly** target per outlet: a cigarette volume target and a cigarette memo target. The quarter is divided into monthly targets only to make it easier to follow; achievement is judged per quarter.
- Up to Q3 2026 the volume target is for total cigarettes. **From Q4 2026 it is set by brand**, and outlet reach is counted by brand: an outlet has reached a brand when its actual for the brand is at least its target for the brand. The report must then show reach per brand (outlets reached / outlets with a target for that brand) as well as per outlet. The memo target stays per outlet, not per brand.
- No Astha targets for Bidi, Lighter or Match. The memo count is cigarette memos only.
- Gift eligibility (quarter): volume achievement >= 100% (total cigarettes to Q3; each brand from Q4) AND memo achievement >= 100%.
- Reward flow: the TSO selects the gift in the portal (Astha Gift Choice Panel); the SR photographs the hand-over in the app (Astha Photo Capture).
- Which sales count: all memos for the outlet, whoever made them (SR, additional SR or AMO), latest version of each memo.
- **Value achieved ("achieved" money):** the value shown on the SR device at each sale, i.e. after any discount or offer, summed. It is not quantity times a list price. (The previous system's own file does not follow this note: it counts the sales at their price without taking offers off. See Built.) The value target comes from the upload.
- Tier and target are per period. Store the tier with the targets, and update the outlet master (channel Astha, sub-channel = tier) from the upload so the two never disagree. In the current system they disagree for most outlets.
- Memo target in the sample follows visit frequency, regardless of tier.
- Data quality: many invalid mobile numbers; some Astha outlets have no sales in the quarter.

## Source tables in Apsis terms

Illustrative only: Astha target upload (outlet, month, tier, brand, volume target, value target if kept, memo target, uploaded by / at); memo header and lines (latest version); outlet master; gift tables (gift list, gift chosen per outlet and period by the TSO, hand-over photo and date by the SR).

## Sample workbook profile

| Sheet | Title rows | Header row | Rows under header |
|---|---|---|---|
| All_Cigarette | row 2: report title | 7 | 75,788 (includes the second header row; the document says 75,786 outlets) |

First-tier header: SL, Wing, Division, Territory Code, Territory, Zone, Route Code, Route, Route Frequency, Astha Outlet Name, Outlet Code, Mobile No, Astha Category, Sales (group, 8 columns), Memo (group, 4 columns).

## Status in our rebuild

**Partly: the data and the app screens exist, the portal report does not.**

- Have: `/v1/programmes/astha/targets` (`listAsthaTargets`) with `AsthaTargetRow` per route / outlet / brand / month: STD target and achieved, memo target and achieved, value target and achieved, achievement per pack size; `/v1/programmes/astha/gift-choices`; gift choice and gift photo records (`contract/openapi.yaml`; `db/migrations/V0180__astha_value_target_batch.sql`, `V0181__astha_target_one_row_per_outlet.sql`, `V0192__gift_choice_record.sql`, `V0193__gift_photo_first_wins.sql`, `V0199__astha_tiers_cluster_types.sql`); admin pages `web/src/app/admin/loyalty/` (programmes, gifts).
- Not built: a report handler. The contract enum `ReportKey` lists `astha` and `astha-gift-choice`, but no handler is registered (`ReportHandlers.all` in `ReportHandlersA.kt`; `ReportHandlersB.kt` says programme reports stay out), and `web/src/lib/reports/catalog.ts` has no Astha page.
- Missing for this report: the quarter view (sum of the months), achievement % and remaining for the three measures in one row per outlet, tier, route frequency, the filters year / quarter / months, brand reach from Q4, gift eligibility.
- **Difference to check:** our `value_achieved_mtk` is documented as the **gross** of sale lines with the offer line at zero; the source says value is what the device showed at sale, after discounts and offers. With promotions now in scope the two differ.

## Open questions

- Whether a value target is kept at all ("value target (if kept)" in the source).
- Target per pack size is not defined (our contract notes this as an owner question).
- Unclear in source: how "Till Date" is cut for a past quarter (the reference logic uses the earlier of period end and report date).

### Update (lane reports-master, 2026-12-02, contract 1.44.0)

**Built:** report key `astha` (`AsthaOutletReport`, `ReportHandlersE.kt`): one row per Astha outlet that has a target in the months of the period, in the vendor's column order (SL, geography, route and frequency, outlet, Mobile No as a personal column, Astha Category, then Sales Volume, Sales Value and Memo as Total Target, Till Date, Achievement % and Remaining). Targets of every month the period touches are summed; the till-date figures count the memos of the period's own days. Volume and memo count only cigarette memos (latest version, whoever made them); value is the cigarette lines' gross at the price of the sale, as the previous system counts it (D-ASTHA-VALUE-01); with `cfg.kpi.value_net_of_discount` on, it is that less the offers priced on those lines and the memo-level (Entire Memo) offers (all of it for a cigarette-only memo, pro rata by gross for a mixed memo), which is what the device showed, not quantity times a list price. Two trailing columns count the brands with a target and the brands reached (from Q4 2026 the volume target is by brand). Not for BRAND.

**Still missing:** the per-brand reach list (outlets reached per brand); gift eligibility; the tier is the outlet's sub-channel today, not stored with the target; year, quarter and month are the report's period (a quarter is `from` and `to`), there is no separate quarter selector.
