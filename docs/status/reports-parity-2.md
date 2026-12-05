# Lane reports-parity-2 (2026-12-05)

Records: D-REPORTS-PARITY-01..08 in DECISIONS.md. Contract 1.66.0, migration V0403 (V0404 to V0408 unused).

## Built

- Backend: per-role export limits (V0403, `ReportLimits`), file-streamed export jobs, BSR over Target Outlets, SR Efficiency settings (flag rule, 14 days, calendar days), Geo Fencing Progression layouts (`both`, `vendor`, `new`), product master column order, STD Memo subtotal rows and vendor sheet layout, the two one-file workbooks, BRAND refused on every report that is not brand-cut.
- Web: portal names, "No data found on your selected Date", the one-file workbook link on the SR Efficiency and Online Offline pages, the geo mock on the default layout, the two KPI menu entries.

## Checks

- Local (Windows, no JVM): web `tsc`, `eslint`, `vitest` (three test files fail locally on a CRLF checkout, with or without this lane: contrast-tokens, css-contrast, tso-integration-web), the touched Playwright specs against the mock.
- Kotlin, the migration and the database tests run only in GitHub CI on the pushed branch; the run id and result are in the lane's final report.

## Not verified

- `AzureBlobSasIssuer.putFile` (final account only; CI uses the in-memory store).
- The workbooks opened in Excel itself (CI checks the sheet names inside the zip, not Excel's rendering).
- Memory use of a national month export (designed: 1,000-row flushes to a temp file; not load-tested).
- The product column order on real master data (`app.sku.sort`, `external_ref`): the fixtures have one category and no sort values.

## Not built

- Astha web entries in totals: the base stores no Astha Web Entry (D-WEBADMIN-07), nothing to total.
- Report menu grouping as the portal (menu files belong to lane W); SR Efficiency Summary in the vendor's format and Top SR as one row per SR; By Outlet by-day layout; STD Memo measure options; two-row headers; a dedicated settings page for `cfg.report.*`.
- BRAND users reach only `promotion` (already brand-cut); no other report was opened to them.
