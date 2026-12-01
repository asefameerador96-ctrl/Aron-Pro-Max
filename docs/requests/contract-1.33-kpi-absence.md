# Contract 1.33.0: absence figures on the SR KPI (lane kpi-absence, D-KPI-ABSENCE-01)

Additive only. Migration V0217 adds the config key `cfg.target.kpi_absent_limit_days` (global, int 0..31, default 2, area `kpi`, editable in the admin portal settings). Answers `docs/requests/sr-kpi-absence-count.md`.

- `RouteKpi` (`RouteSnapshot.kpi`): optional `absent_days` and `absent_limit_days`. Both are sent only for a route that has a `kpi` object and an SR.
- `absent_days` = working days of the Dhaka month, from the 1st (or the day the SR's assignment to the route began, when later) up to and including `through_date`, on which the SR has no non-voided `check_in` in `app.attendance_event`. Working days come from the same calendar as `RouteCalendar` (weekend, holidays, make-up days at the route's zone path). On the 1st `through_date` is the last day of the previous month, so the window is empty and the count is 0.
- `absent_limit_days` = the setting, read from the database inside the bundle snapshot.
- The phone warns when `absent_days` is MORE than the limit (already built, KpiModel.absence).
- OPEN QUESTION for the owner (the manual gives only the sentence "absent more than 2 days in a month"): approved leave and half days are NOT treated as present, a working day without a check-in is absent. If leave should count as present, say so and the count changes in one place (`SrKpiAbsence.absentDays`).
- Tests: `SrKpiAbsenceTest` (pure rule: Dhaka month boundary, weekend and holiday, make-up day, join date), `SrKpiAbsenceBundleTest` (bundle members, limit setting, scope, voided and other-user check-ins), `SchemaV1aTest` (the key).
