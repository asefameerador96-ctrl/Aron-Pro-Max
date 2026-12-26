# Contract 1.72.0 request: the choices of the STD Memo Report (lane portal-parity)

No migration, request side only. Decision: D-PORTAL-PARITY-06 in `DECISIONS.md`.

- `ReportQuery.date_grouping` gains `year` (`std-memo-by-route` only; any other report answers 400). `week` and `month`, which the report took and answered as `total`, now group.
- `ReportQuery.location` = `house` is served by `std-memo-by-route` as well as `promotion`.
- `ReportQuery.std_memo_type`: `std_memo` (default, the answer of before), `std` or `memo`.
