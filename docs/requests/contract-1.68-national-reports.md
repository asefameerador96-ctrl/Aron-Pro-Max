# Contract 1.68.0 request: national reports (lane national-reports)

No migration (V0412 to V0416 stay unused). Additive.

- `ReportQuery.programme` (programme id of the report's family), `ReportQuery.pick_list` (`report-pick-list` only), `ReportQuery.column_filters` (header search: output column key to text, substring, at most 30).
- `ReportKey`: `report-pick-list`, `trend-setter`, `maxim-trend-setter`, `superstar-reward`, `tri-max-reward`, `outlet-reach`, `match-box-lifting-star`, `unique-memo`, `browse-retailer`. `superstar-campaign` and `campaign-gift-redemption` get handlers.
- `ReportDefinition.filters`: `programme`, `pick_list`, `column_filters`.
- A report may keep a personal column in place with null cells for a caller without the reveal window (Browse Retailer keeps the vendor's 25 positions).
- Pick-lists are served by the report engine (`report-pick-list`), so no new route, no new scope case.
