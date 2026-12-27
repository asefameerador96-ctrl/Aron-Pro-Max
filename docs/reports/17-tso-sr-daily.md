# 17. TSO SR Daily Dashboard Report

Menu: Reports, TSO Daily Tracking Report Dashboard. Page `/reports/tso-sr-daily`. Filters: Wing, Division, Territory, House, Zone and one Date. One button, Get Excel. Nothing is shown on the page.

File `SR Daily Dashboard Report (<date>).xlsx`:

| Sheet | Rows | Columns |
|---|---|---|
| Summary | one per territory | Territory Code, Territory Name, Outlets, then per brand and for Total: Sales Target Achieved, Memo Target Achieved (shares, 0 to 1) |
| `<Brand>` Target Missed Outlets, one per brand | one per outlet below a target | Territory Code, Territory Name, Zone, Route Code, Route, Outlet Code, Outlet Name, Sales Target, Sales Achievement, Memo Target, Memo Achievement |
| Cigarette Target Missed Outlets | the same over all cigarette brands | the same |
| Total | the same over every product | the same |

A sheet name is cut at Excel's 31 characters. Brands stand in the order of the product tree.

## Definitions

The sheet names and the Summary headings are the current portal's. How it sets an outlet's target and the columns of the missed sheets are not known, so these are ours (D-PORTAL-PARITY-14):

- Outlets: active outlets of SR routes in the caller's reach.
- An outlet's sales target of the day = the route's month target of the brand / working days of the month / active outlets of the route.
- An outlet's memo target of the day = the same share of the route's memo target, never more than 1.
- Reached: sold quantity, or number of memos with the brand, at or above that target. A route without a target for the brand has no outlet that reached it, and none on the missed sheet.
- Missed: below the sales target or below the memo target.
- A weekly holiday has no working day, so no targets: the Summary shows 0 and the missed sheets are empty.
