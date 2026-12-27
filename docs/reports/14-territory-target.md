# 14. Territory target: the grid, its engine and its approval

Source: the owner's description of the target process and sample workbook (kept outside the repository). This is the sanitised rule book; names in examples are invented.

## Grid

One grid per territory and month M. A row is an active selling route, grouped by zone in route order, with a subtotal per zone and a total for the territory. Fixed columns: Wing, Division, Territory, House, Zone, Route_Id, Route, Route_Frequency (visit days a week, Friday excluded), Service_Day. Then one mother column per active variant in product-tree order, a total for a brand with more than one variant, and a total per category.

| Sub column | Rule |
|---|---|
| M-3, M-2, M-1 | sales of the variant on the route, base units (sticks, pieces, dozens); a month without sales is 0 |
| Avg | mean of the three months |
| Cont | route Avg / territory Avg of the variant; 0 when the territory sold nothing |
| Prefilled target | Cont x the territory's target of the variant from the level above, whole units; the rounding remainder goes to the largest route, so the routes add up to the territory target. Empty when the level above has no figure in the variant's base unit |
| Edited By TSO | the only typed column; empty at first |
| M-3, M-2, M-1 memo | memos with at least one line of the variant |
| Memo target | highest of the three months, plus `cfg.target.memo_uplift_pct` (10), never above `cfg.target.memo_cap_pct` (90) of the planned visits (active outlets x visit days of the month, less Fridays and holidays), rounded half to even |

Worked example: averages 200 and 100, territory target 1,000: Cont 0.6667 and 0.3333, prefilled 667 and 333. Memos 10, 20, 30: 33.

The grid is stored once with a hash (`app.territory_target_grid`). The page, the workbook and the check of a submission read the same stored grid.

## Workbook

Sheet `Target Setting Sample`: title in row 2, `Configuration Name :` in row 5, criteria and grouping in row 7, the territory targets in row 9, mother headers in row 10, sub headers in row 11, routes from row 12, a yellow subtotal row per zone (`Zone:NAME`) and an orange territory row. Avg, Cont, subtotals and totals are formulas; the prefilled target is the engine's figure, because a formula cannot carry the rounding remainder. A hidden sheet names the territory, the month and the hash. The portal refuses a file with a missing or moved column, a changed locked cell or text in a target cell, and names the row and the column.

## Submission and approval

TSO, then DMO, Wing Manager and National, each inside the reach the server derives. The last approval writes, in one transaction, the sales targets (`app.route_monthly_target`), the memo targets per variant (`app.route_variant_memo_target`) and their sums per brand (`app.route_brand_kpi_target`).

- The TSO may delete or replace the target while no level has approved it.
- After all three approvals the TSO asks for a revision. The request goes through the same three levels; a rejection ends it. When all have approved, the TSO deletes the target (its rows become 0) and enters it again as the next revision.
