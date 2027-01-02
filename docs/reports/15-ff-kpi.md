# 15. FF-KPI: the KPI of an SR, its engine and its report

Source: the owner's KPI module document and KPI sheet for SR, CSR and MSR, effective November 2026 (kept outside the repository). This is the sanitised rule book; names in examples are invented.

Four KPIs, shown as separate blocks and never added up on the page: cigarette sales, BLM sales (bidi, lighter, match), CPR and brand-wise memo. Every amount, limit and percentage is a setting of the KPI plan of a month (`app.kpi_plan` with `app.kpi_plan_engine`), typed on the KPI plan page; a plan applies until the next one. V0426 writes the owner's sheet as the plan of November 2026.

## Common rules

| Figure | Rule |
|---|---|
| KPI month | the calendar month that holds yesterday; on the 1st the month before is counted with its last day and locked, once the daily totals of all its days are finished (at the latest on the 3rd) |
| Total working days | the plan's setting, 26 when empty |
| Days worked | dates of the month with any sale in the company, Fridays left out; one figure for everybody, never above the total |
| Projection | actual / days worked x total working days; 0 before the first day; none for the CPR |
| Achievement | projection / target (CPR: actual / target); no target pays nothing |
| Payout | amount x achievement, from the exact ratio, rounded once half up to two decimals of a taka; nothing below the floor, the cap above it |
| Floor and cap | 89.5 and 120 per cent for cigarette and BLM; 90 and 120 for CPR and memo |
| Shown percentage | cigarette and BLM: 0 below the floor and 120 above the cap; CPR and memo: as calculated |

An SR counts when active and holding an active route as its primary SR. An SR is listed under the zone of most of its routes; that zone's territory decides.

## Territory decisions (once a month, from the sales of the whole previous month)

Cigarette sales:

- No cigarette sold in the territory: no cigarette KPI.
- Marise or Black Diamond: the higher seller leads (a tie: Marise), the other is removed with its amount. Leading sales below 500,000: its own amount is halved, rounded down to a whole taka.
- Sunmoon or Supreme: the higher seller stays (a tie: Sunmoon), the other is removed.
- Eligible: Maxim and ESSE with any sale, Avon from 30,000, ARIS from 20,000. A brand that is not eligible is shown with target 0 and amount 0, and its amount goes to the leading brand as a bonus.

Memo: Maxim, Avon and ARIS carry their amount. Marise carries the shared amount only when it sold more than Black Diamond (a tie: Black Diamond); the other shows 0. No halving, no bonus.

## Targets

- Cigarette and BLM: the SR's approved route targets of the month, added up over the SR's routes.
- Memo: the month's memo target per route and brand (`app.route_brand_kpi_target`: written by the Target Engine, [14-territory-target.md](14-territory-target.md), as the sum of the brand's variants, or by the admin's KPI target upload), added up over the SR's routes; never calculated a second time.
- CPR (successful calls / planned visits), from the SR's CPR of the previous month: below 50 it is 50; from 50 to 80 the CPR plus a tenth of itself; above 80 the same; never above 90. No call record in the previous month: no CPR KPI.

Worked example: CPR 66.66 last month gives the target 73.33. 70.00 this month is 95.46 per cent and pays 572.75 of 600.

## Engine

The worker runs it once a day from `cfg.kpi.engine_hour` (2, Dhaka).

1. **Preparation**, once a month: the decisions, the SRs with their routes, and target and amount per SR and line, as a new version; earlier versions are kept. A later change of a target, an amount or an assignment counts after "Run preparation again" on the KPI plan page, which needs a reason and is in the audit log.
2. **Calculation**, every day, the whole month to yesterday, from the daily aggregates: one row per SR and line in `app.kpi_sr_result`. Running it twice stores the same rows.
3. **Closing** on the 1st: the last day is counted and the month is locked; the database refuses a later write. While route-days of the month still wait for their totals, closing and the next month's preparation wait too, at most until the 3rd.
4. **Late targets**: when an SR was prepared without any sales or memo target and such a target is approved later, the next daily run prepares the month again by itself.

The KPI Report, its workbook, the KPI dashboard and the SR app read the stored rows. The page shows for one SR every line with target, actual, days, projection, achievement, amount, bonus and reason (`eligible`, `not_eligible`, `removed`, `leading`, `halved`, `no_calls`).

A plan without engine rules keeps the older calculation on read (V0400).

## Where the two sources differ

The document is followed; see D-KPI-ENGINE-01 to 04 in `DECISIONS.md`: the floor of 89.5 (the sheet: 90), ESSE with amount 0 (the sheet has no such line), the edges of the CPR bands, and the two ties.
