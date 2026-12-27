# Contract 1.75.0 request: the GIGO Report (lane portal-parity)

No migration. Decisions: D-PORTAL-PARITY-11 to D-PORTAL-PARITY-13 in `DECISIONS.md`. Spec: `docs/reports/16-gigo.md`.

- `ReportKey` gains `gigo-outlets` (one row per outlet and month), `gigo-summary` (one row per division) and `gigo-workbook` (the eight sheets in one xlsx file, always an export job).
  New values of a response enum. Only web roles are offered them (`GET /v1/reports` lists a report to the roles that may run it), so no phone app receives the values.
- The period of the three is one calendar month from its first day; another period is `400 ERR_REPORT_INVALID_QUERY`.
- `ReportKey` also gains `outlet-approval`: the outlet requests nobody has decided yet, of every date, read only (web roles only, not the Brand User).
- `outlet-requests` with one `request_type` (`new`, `close`, `info`) answers that category's own columns; with `all` its earlier list. An info change shows new and old values.
- `gigo` (the attendance list) is unchanged.
- `by-outlet-product` now follows `std_memo_type` and `sub_channels`. `by-outlet-by-day` follows `category`, `product_type` and `products`; with a `product_type` it answers one row per outlet and one column per day, without one its earlier rows.
