# Request: absence count for the KPI dashboard warning (manual screen 60)

Lane android-sr-programmes (A-PROG3). Needed for the KPI Dashboard (SR manual screen 60). Not built on the phone until the bundle carries it; the screen is built WITHOUT the warning and the item is listed as not built.

## What the manual's screen shows

Screen 60 (KPI Dashboard) opens with a warning: an SR absent more than 2 days in a month is not considered for that month's KPI bonus. Next to it the month card shows the days (for example 10/30), the assigned KPI, the achieved KPI and its percentage.

## What the phone cannot do alone

The phone knows only its own attendance events, and only those it has recorded or downloaded for the current user. It does not know the days the SR was marked absent by the office or by a supervisor (approved leave, a corrected attendance, an admin mark), so a count from local data could say "not absent" when the server counts the SR absent, and the other way round. The phone must not invent this number.

## The field needed

A new optional member of `RouteSnapshot.kpi` (`RouteKpi`), additive for existing phones:

| Member | Type | Meaning |
|---|---|---|
| `absent_days` | integer, minimum 0, nullable | The number of working days of `month` up to and including `through_date` on which the SR of this route had no accepted check-in, by the same rule the KPI bonus uses. Null when the owner has not defined the rule. |
| `absent_limit_days` | integer, minimum 0, nullable | The limit above which the SR is not considered for the month's KPI bonus (2 in the manual). Null when not defined. |

The figures follow the figures rule of `RouteSnapshot`: the server figure through `through_date`, shown with that date, never added to or subtracted from by the phone. The phone may show its own check-in of today as the separate "today on this phone" line only.

## Where the server can derive it

From attendance (the check-in records of the SR for the route's working days, `calendar` working days of the month up to `through_date`) and the declared leave or admin attendance corrections, using the same working-day calendar that fills `RouteCalendar`. The owner needs to confirm the bonus rule (what counts as absent: no check-in, approved leave, a half day).

## Phone behaviour until it exists

Screen 60 is built without the warning. When `absent_days` and `absent_limit_days` are present and the days exceed the limit, the phone will show the manual's warning text (Bangla and English strings in the programmes resources); when they are null or absent nothing is shown (never an invented zero).

## Update 2026-12-01 (lane sr-target-gaps): the phone side is built

`RouteFigures` now reads `kpi.absent_days` and `kpi.absent_limit_days` leniently (no contract or migration change on the phone side: an unknown member of a JSON object is ignored by older phones, and a missing one is null here). `KpiModel.absence` gives the KPI Dashboard its line above the month card: the manual's warning (strings `pg_kpi_absent_over`) when `absent_days` is MORE than `absent_limit_days`, else the rule with the count (`pg_kpi_absent_ok`); nothing at all when either member is missing, negative or not a number. Several routes of one SR: the count must be on every route (the largest is shown) and the limit the same on every route, else nothing is shown.

What the SERVER must still add (nothing is shown until it does): the two optional integer members of `RouteSnapshot.kpi` in the contract (`contract` change, additive, a new minor version) and the derivation from attendance and approved leave described above, with the owner's confirmation of the bonus rule (what counts as absent).

## Update 2026-12-01 (lane kpi-absence): the server side is built (contract 1.33.0)

The bundle's `RouteSnapshot.kpi` now carries `absent_days` and `absent_limit_days` (details in `docs/requests/contract-1.33-kpi-absence.md`). `absent_days` = working days of the Dhaka month through `through_date` (from the SR's assignment start when later) with no non-voided check-in of the route's SR on the server; `absent_limit_days` = the global setting `cfg.target.kpi_absent_limit_days` (admin portal settings, area target, default 2 from the manual, migration V0215). Not decided by the owner and therefore the literal rule: approved leave and half days do not count as present. A route with no `kpi` object (no KPI data for the month) or no SR carries neither member, so the phone shows nothing there.
