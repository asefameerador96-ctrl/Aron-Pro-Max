# Contract 1.41.0: sales report keys and the `segment` product level (lane reports-sales)

Request to the lead, answering the oasdiff gate of `tools/ci/contract-breaking.sh` (docs/30 s3). Decision: D-REPORTS-SALES-01. The owner decided on 2026-12-02 (D-OWNER-GAPS-01) to build every gap between the vendor's Aron and ours; the report specs are `docs/reports/02`, `03`, `07` and `11`.

## What changes (additive for every caller that sends; one response enum grows)

1. `ReportKey` gains `std-memo-by-route`, `by-outlet-product`, `cpr-bsr-by-route`, `online-offline-sales`, `online-offline-calls`. The gate flags this as a breaking change because `ReportKey` is also the type of `report_key` in the responses of `GET /v1/reports`, `GET /v1/report-exports` and `GET /v1/report-exports/{export_id}`; a reader that rejects a value it does not know would break.
2. `ReportQuery.product_type` takes the new schema `ReportProductLevel` (the `ProductLevel` values plus `segment`; the web already sent `segment`). A request enum widened: callers that send only the old values are unaffected. `ProductLevel` itself, used by the product admin paths, is unchanged.

## Why no phone in the field can break

- No Android code lists reports: `GET /v1/reports` and the report-export reads are called by the web portal only; the phones read reports through the `runReport` calls of the AMO Report tile, which name their key (`route-memo`, `route-std`, `std-memo`, `sales-summary`) and never receive a key they did not ask for.
- The five new reports are not readable by SR or AMO (`REPORT_ROLES` excludes them) and `GET /v1/reports` filters the list by role, so an AMO or SR token never sees the new keys. The TSO phone reads no report list.
- The web portal is deployed from the same push: its `ReportKey` union and catalogue carry the five keys.

## Not changed

`ReportDefinition.columns` keeps its limit of 120 items (the fixed leading columns); the product columns of a wide report appear only in `ReportResult.columns`, which has no limit. No path, no request member and no error code is added.
