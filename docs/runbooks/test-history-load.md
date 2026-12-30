# Runbook: test history on pre-production (D-TEST-HISTORY-01)

Pre-production needs months of realistic sales before the reports and dashboards can be judged. This loader puts PREPARED test history of past dates into the real
tables (`app.visit`, `app.memo`, `app.memo_line`, `app.route_day`, `app.attendance_event`, `app.final_submit`) and lets the production aggregator build the report
tables from them. It is not the migration of the vendor's history (`docs/runbooks/apsis-load.md`), and it must not run after go-live.

| | |
|---|---|
| Code | `backend/app/.../TestHistoryLoad.kt`, test `TestHistoryLoadTest` |
| Input | gzip TSV files in our own codes, one set per wing, prepared outside the repository. They hold no name, phone number or address, and are never committed |
| Where | the ops-runner job's image, identity and input container (`test-history/<set>/<name>`), started with the main class `com.aktcl.aron.backend.app.TestHistoryLoadKt` |
| Guards | `ARON_TEST_HISTORY=allow`; the target named twice (`AccountsTarget`); Fridays, today and future dates refused; a date is loaded once per set (batch uuid from set and date) |
| Dates | the source dates move by 91 days (13 weeks), so every weekday, visit day and Friday stays in place |
| Output | counts only |

## What a loaded row looks like

* `first_batch_uuid` is `nameUUID("aron-test-history|<set>|<date>")` on every visit, memo, line and attendance event; `route_day.exception_reason` is `test-history:<set>`. That is how the rows are found again.
* Memos are cash sales without discounts: the source has no payment, due, stock or discount line.
* The phase `promotions` (alone, after `load`; file `promos-<date>.tsv.gz`) adds the promotions as `app.memo_discount` rows on offers that are inactive from the start (code `TH_...`), so the Promotion report can be checked. The memo money is not changed. About 0.4 kB a row.
* A route-day that already has a memo keeps its own state and target.

## Upload

`infra/scripts/ops-landing.sh upload-test-history` with the same guards as every other upload (final subscription named, phrase, landing account, folder outside any git
tree); it takes only the loader's own file names. `purge --what input` empties the container again when the load is finished.

## Before and after

1. Note the UTC time before the first apply: the way back is a point-in-time restore of the server (captured rows cannot be deleted, by design).
2. Load, then aggregate; both phases can be repeated. Watch the free space of the server: a national day takes about 1.2 GB with its report rows. The phase `placements` moves the first route placement of every shop back to the FROM date (once, before the first aggregate): without it the geo reports find no shop before the import day. The phase `retime` gives days loaded before 2026-12-30 the real call times, the no-internet flag and the zero-sale reasons (file `calls-<date>.tsv.gz`); aggregate again afterwards. Never deploy while an aggregate runs: it holds the report tables a migration may have to change.
   The phase `efficiency` (alone) refreshes only the SR Efficiency rows of days built before V0433.
3. Compare the counts and sums per date and wing with the control file of the preparation.
4. Before go-live the database starts clean; test history never moves to it.
