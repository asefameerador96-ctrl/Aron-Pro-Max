# Contract 1.71.0 request: the Route Wise Live STD Report (lane portal-parity)

No migration. Decision: D-PORTAL-PARITY-05 in `DECISIONS.md`.

- `ReportKey` gains `route-std-live`: one row per route (Wing, Division, Territory, Zone, Route), one quantity column per chosen product, one total per category.
  A new value of a response enum. Only web roles are offered it (`GET /v1/reports` lists a report to the roles that may run it), so no phone app receives the value.
  `route-std` keeps its rows and columns: the AMO app reads them.
- `ReportQuery.active_status` (unchanged in shape) now also narrows the product columns of `std-memo-by-route`, `cpr-bsr-by-route`, `dss-by-route` and `route-std-live`.
  The default `all` gives the same answer as before. In `by-outlet-product` it stays the outlet's status (`docs/reports/03`).
