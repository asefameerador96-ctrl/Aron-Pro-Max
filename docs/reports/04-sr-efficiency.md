# 04 SR Efficiency Report (AIR % and grade)

Source: `04 SR Efficiency - Logic.docx` (updated with business answers) and the header rows of the sample workbook. The source uses two named people as worked examples; they are replaced here by synthetic ones.

## Purpose

Flags SR behaviour that lowers sales quality and ranks every level of the organisation by it. Users: AMO and TSO (coaching SRs), DMO and Wing Manager (ranking zones, territories, divisions). There is no fixed rule to flag an SR: units and SRs are ranked by AIR %, and where it is high the manager opens the SR's raw rows to see which indicator caused it.

Five inefficiency indicators are averaged into one score, the Average Inefficiency Rate (AIR %). Lower is better.

## Filters / parameters

Wing, Division, Territory, Distribution House, Zone (multi-select) and a date range. The output is always the full workbook for the selected scope.

## Grain

Raw Data: one row per route, SR and calendar day. For each SR only the route worked that day has values; the SR's other routes show "--". The other sheets are filters or roll-ups of Raw Data.

## Columns

### Raw Data and the seven exception sheets (same header, as read)

| Column title | Meaning | Derivation | Unit |
|---|---|---|---|
| Date | Working date | - | date |
| Wing_Code, Wing, Division_Code, Division, Territory_Code, Territory, House_Code, House, Zone_Code, Zone, Route_Code, Route | Geography | master | - |
| Username, Sr_Name | SR login id and name | master | - |
| Service_Start_Time | Time the SR started the day in the app (check-in / app start) | attendance | hh:mm AM/PM |
| First_Call_Time | Time of the first outlet call of the day | MIN(call start) | time |
| Min_Call_Duration, Max_Call_Duration | Shortest and longest call with a sale (opening the outlet to completing the memo); actual times | per call | hh:mm:ss |
| Avg_Call_Duration | Average call length, each call capped at 10 minutes before averaging | AVG(LEAST(duration, 600 s)) | hh:mm:ss |
| Successfull_Call | Completed calls with a memo that day, any category | count | calls |
| Memo_With_1_Sku(Cigarette) | Memos with exactly one cigarette SKU | count | memos |
| Memo_With_2_Sku(Cigarette) | Memos with exactly two cigarette SKUs | count | memos |
| Memo_With_No_Blm | Memos with no Bidi, Lighter or Match item (cigarette-only memos) | count | memos |
| Memo_With_No_Internet | Memos created while the device was offline | count | memos |
| Call_Done_Under_1_Min | Calls shorter than one minute | count | calls |
| Memo_9_11_Am, Memo_11_01_Pm, Memo_01_03_Pm, Memo_03_05_Pm | Memos created in each two-hour window; memos before 9 AM or after 5 PM are in none | count | memos |
| Sr_Inactive_More_Than_2_Hour | Yes when at least one of the four two-hour windows has no memo (exact on every row of a full month of the previous portal; V0433) | derived | yes/no |
| Outside_Geo_Sales | Calls completed outside the geo-fence radius (Force Sale) | count | calls |

### Other sheets (headers as read)

| Sheet | Header | Content |
|---|---|---|
| Summary | Head, SR, Call Number, % | Company totals: SR and call counts, the five indicator percentages, AIR % and grade |
| Top Division | Wing, Division, AIR % | Sorted from lowest (best) AIR |
| Top Territory | Wing, Division, Territory Name, AIR % | Same sort |
| Top Zone | Wing, Division, Territory Name, Zone, AIR % | Same sort |
| Top SR | Wing, Division, Territory Name, Zone, SR Name, AIR % | Same sort |
| First Call After 10am | Raw Data header | Raw rows with First_Call_Time later than 10:00 AM |
| Memo With 1 SKU(Cigarette) | Raw Data header | Raw rows with that count > 0 |
| Memo With 2 SKU(Cigarette) | Raw Data header | Raw rows with that count > 0 (not used in AIR) |
| Memo With No BLM | Raw Data header | Raw rows with that count > 0 |
| Memo With No Internet | Raw Data header | Raw rows with that count > 0 (not used in AIR) |
| Avg Call < 3 Min | Raw Data header | Raw rows with Avg_Call_Duration under 3 minutes |
| Outside Geo > 10 Calls | Raw Data header | Raw rows with Outside_Geo_Sales > 10 |

## Business rules and edge cases

### The five indicators

| Indicator | Basis | Rule per route-day |
|---|---|---|
| First call after 10 AM | SR | First_Call_Time > 10:00 AM (first outlet call, not service start) |
| Memo with 1 SKU (cigarette) | Call | count of such memos |
| Memo with no BLM | Call | count of such memos |
| Average call time below 3 minutes | SR | Avg_Call_Duration < 00:03:00 |
| Outside geo more than 10 calls | SR | Outside_Geo_Sales > 10 |

Not in AIR (information only): memo with 2 SKU, memo with no internet, calls under 1 minute, the time windows, inactivity.

### AIR and grade

- Company level: `P1 = late-start SRs / total SRs`, `P2 = SUM(Memo_With_1_Sku) / SUM(Successfull_Call)`, `P3 = SUM(Memo_With_No_Blm) / SUM(Successfull_Call)`, `P4 = short-call SRs / total SRs`, `P5 = outside-geo SRs / total SRs`; `AIR = (P1 + P2 + P3 + P4 + P5) / 5`.
- SR level: P2 and P3 are the SR's own ratios; F1, F4, F5 are 1 when the issue happened on 14 or more days of the period, else 0; `SR AIR = (P2 + P3 + F1 + F4 + F5) / 5`.
- Zone, territory, division: P2 and P3 pooled over the unit; `F = (SRs counted for first call + average call + outside geo) / SRs in the unit`; `Unit AIR = (P2 + P3 + F) / 5`.
- Synthetic example (SR level): 1,000 successful calls, 250 one-SKU memos, 100 no-BLM memos, late on 15 days, no other flag: AIR = (0.25 + 0.10 + 1 + 0 + 0) / 5 = 27% (grade B).
- Grade: the business states A for 1 to 20%, B for 21 to 40%, C above 40%. Proposed for the new system: A if AIR <= 20%, B if 20% < AIR <= 40%, C if AIR > 40% (0% is A).
- Aron uses two rules. The Top SR sheet: 14 or more days. The Summary and the unit sheets (found 2026-12-31 on a full month of raw data): per indicator, SR-days with the issue / working days of the period, rounded to a whole number with a half to the even one; F is the sum of the three over the SRs of the unit. It gives the previous system's own figure for all three Summary counts, 45 of 50 divisions, 273 of 291 territories and 1,025 of 1,049 zones (14 or more days: 1, 44 and 526). Built as `cfg.report.air_flag_rule` = `min_days`. The document asks for one rule at every level (more than half of the SR's working days): the value `share_of_days`.
- Memo with no BLM: Aron fills it in 58 of 291 territories and leaves it empty in the others, whole territories at a time (found 2027-01-02; where it is filled the count is the written rule). No formula over products sold, targets or product mix gives the same territories (the best, bidi's share of the lines, agrees on 269 of 291), so it is a list: `cfg.report.no_blm_rule` and `cfg.report.no_blm_territories`. The calls of every territory stay in the division of P3.
- Period: the full month, working days only. Fridays and public holidays are excluded from every count and threshold (Aron wrongly includes Fridays as days).
- Days with negative or impossible times are excluded from the indicators (in Aron a negative duration wrongly makes "average call < 3 min" true).
- Two SR counts exist in Aron: the Summary denominator includes SRs with no calls, the ranking does not.
- Settings to keep configurable: first-call cut-off (10:00 AM), short-call limit (3 min), outside-geo limit (10), flag day threshold, 10-minute cap, grade bands.
- Web Entry calls are not in this report (the likely reason its successful-call total is slightly below report 07).

## Source tables in Apsis terms

Illustrative only: call record (SR, route, outlet, start time, memo completion time, has memo, force-sale / outside-fence flag, distance and radius, created-offline flag, synced time); memo lines (to count cigarette SKUs per memo and detect BLM items); attendance (check-in time and GPS, check-out); SR, route and geography masters with validity; settings.

## Sample workbook profile

| Sheet | Header row | Rows under header |
|---|---|---|
| Summary | 4 | 12 |
| Top Division | 4 | 50 |
| Top Territory | 4 | 291 |
| Top Zone | 4 | 1,049 |
| Top SR | 4 | 6,881 |
| First Call After 10am | 3 | 18,012 |
| Memo With 1 SKU(Cigarette) | 3 | 70,211 |
| Memo With 2 SKU(Cigarette) | 3 | 171,836 |
| Memo With No BLM | 3 | 23,493 |
| Memo With No Internet | 3 | 12,974 |
| Avg Call < 3 Min | 3 | 30,776 |
| Outside Geo > 10 Calls | 3 | 1,086 |
| Raw Data | 3 | 339,870 |

The Summary and Top sheets have a "Duration:" title row with the date range. The source document carries acceptance figures (SR count, call count, indicator percentages, company AIR and grade, best and worst units); not copied here.

## Status in our rebuild

**Built (lane reports-sr, contract 1.43.0).** All 13 sheets, one report key each (the engine serves one table per report): `sr-air-summary`, `sr-air-top-division`, `sr-air-top-territory`, `sr-air-top-zone`, `sr-air-top-sr`, `sr-air-raw` and the seven exception sheets `sr-air-first-call`, `sr-air-memo-one-sku`, `sr-air-memo-two-sku`, `sr-air-memo-no-blm`, `sr-air-memo-no-internet`, `sr-air-short-calls`, `sr-air-outside-geo`; web `/reports/sr-air-*` with tabs between the sheets (menu entry: the Summary). Figures come from the stable view `dw.v_sr_efficiency_day` (V0239). The earlier report of ours with this name keeps its key `sr-efficiency` and is titled "SR Productivity by Route".

Columns built: every column of Raw Data and the exception sheets, in the spec's order (Service_Start_Time and First_Call_Time as text in Dhaka time, durations as hh:mm:ss, the personal `Sr_Name` masked without the pii claim); Summary (Head, SR, Call Number, %; plus No and Grade, and three information-only rows); Top Division, Territory, Zone, SR (plus `Username` after AIR % on Top SR), sorted from the lowest AIR. Rules: working days only in every sheet, one flag rule (more than half of the SR's days worked in the unit), negative durations left out, Web Entry never counted, Brand User and AMO refused.

Not built: one workbook with 13 sheets in a single file (each sheet exports on its own); the settings of the thresholds (10:00, 3 minutes, 10 calls, half of the days, grade bands) as admin-portal config keys (constants in `SrAirSettings`); the Summary's separate "SR count including SRs with no calls" (the ranking count is used: SRs with at least one call or memo on a working day); the "Duration:" title rows above the header.

## Open questions

- Grade bands at the edges (the proposal above needs approval).
- Holiday calendar: who maintains it, and is it the same for all wings.
- The SR flag threshold (proposed: more than half of working days) needs approval by Sales.
