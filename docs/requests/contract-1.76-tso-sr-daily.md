# Contract 1.76.0 request: the TSO SR Daily Dashboard Report (lane portal-parity)

No migration. Decision: D-PORTAL-PARITY-14 in `DECISIONS.md`. Spec: `docs/reports/17-tso-sr-daily.md`.

- `ReportKey` gains `tso-sr-daily` (one row per territory), `tso-sr-daily-missed` (one row per outlet below a target) and `tso-sr-daily-workbook` (one xlsx file, always an export job).
  New values of a response enum. Only web roles are offered them (`GET /v1/reports` lists a report to the roles that may run it), so no phone app receives the values.
- The period is one day; a longer one is `400 ERR_REPORT_INVALID_QUERY`. `tso-sr-daily-missed` takes `product_type` brand with exactly one product, `product_type` category without products (all cigarettes), or neither (everything).
- `ReportQuery.classification` (`total` default, `channel`, `sub_channel`): the Classification Type of `std-memo-by-route` (D-PORTAL-PARITY-15). Any other report with it is `400 ERR_REPORT_INVALID_QUERY`. Request side only.
