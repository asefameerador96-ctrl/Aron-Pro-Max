# Contract 1.72.0 request: the choices of the STD Memo Report (lane portal-parity)

No migration, request side only. Decision: D-PORTAL-PARITY-06 in `DECISIONS.md`.

- `ReportQuery.date_grouping` gains `year` (`std-memo-by-route` only; any other report answers 400). `week` and `month`, which the report took and answered as `total`, now group.
- `ReportQuery.location` = `house` is served by `std-memo-by-route` as well as `promotion`.
- `ReportQuery.std_memo_type`: `std_memo` (default, the answer of before), `std` or `memo`.
- `ReportQuery.output.page_size` gains `20`: the current portal offers 10, 20, 50 and 100 a page.
- No shape change, but new columns: `sku-list` (product, short name, pack size, pack type, sort, C&c price) and `free-sample` (one row per route, one column per SKU). No phone app reads either.
