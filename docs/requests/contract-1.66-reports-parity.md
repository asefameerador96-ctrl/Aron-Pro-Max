# Contract 1.66.0: reports parity (lane reports-parity-2)

Date: 2026-12-05. Records: D-REPORTS-PARITY-01..08. Migration: V0403.

## Change

| # | Where | Change | Kind |
|---|---|---|---|
| 1 | `ReportKey` | new values `sr-efficiency-workbook`, `online-offline-workbook` | response-enum widening (a client that lists `GET /v1/reports` must tolerate unknown keys; the web key list and the mock are updated in the same commit) |
| 2 | `runReport` description | the export row limit and the personal-data day budget are read for the caller's role; a workbook key accepts only `xlsx` and always answers 202 with an `ExportJob` | description only |
| 3 | `info.version` | 1.65.0 to 1.66.0, changelog entry | |

No schema member is added, removed, made required or narrowed. No Android client reads `ReportKey`.

## Behaviour behind it

- A workbook key has `formats: [xlsx]`, `grain: workbook` and no columns in `GET /v1/reports`; `json`, `print` and `pdf` are 400 `ERR_REPORT_INVALID_QUERY` (`body.output.format`, `not_supported`).
- Each sheet above the caller's export row limit refuses the whole file (413 `ERR_REPORT_TOO_LARGE`).
- A BRAND user is 403 on both keys (and on every report that is not cut to the user's brands).
