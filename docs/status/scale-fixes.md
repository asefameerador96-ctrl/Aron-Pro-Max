# Lane scale-fixes (2026-12-05)

Records: D-SCALE-01..06 in DECISIONS.md. Migrations V0409, V0410 (V0411 to V0413 unused). No contract change (1.68.0 unused).

## Built

- Phones: a server fault (a `server_error` ack, HTTP 5xx, no network, an unreadable answer) no longer counts toward giving a row up; the delay between automatic runs doubles to the cap while the fault lasts; rows given up earlier are sent again automatically (once a day, three times at most).
- Read indexes on `dw.fact_memo_line`, `dw.fact_memo`, `app.geo_fix`, `dw.fact_geo_fix` (V0409).
- `dw.v_sr_efficiency_day` rebuilt so a date range reaches the fact scans (V0410); the caller's reach inside three report CTEs.
- Fact rows are written only when they changed (visits, memos, geo fixes).
- The national cards are reads for admission control and have a short answer cache (PROD only); the KPI payout sheet reads on the read pool.
- `app.sync_batch` rows past the telemetry keep window are purged by the retention job.

## Checks

- Kotlin, the database tests and the Android unit tests run only in GitHub CI on the pushed branch; the run id is in the lane's final report.

## Not verified

- Nothing was compiled or run on the laptop. No load test was run: the indexes, the view plan and the change-only writes are proven for correctness and plan shape on a small database, not for speed at fleet volume.
- V0409 on a table that already holds months of data: use the by-hand procedure in its header first.
- The phone changes on a real phone against a failing server.

## Not built (remaining before the whole fleet)

- The partition export-and-drop (archive) job; the disk sizing that goes with it.
- The event projection is still one thread; `dw.dim_outlet` is still rewritten in full.
- A national-scope dashboard read still scans the memo lines of the months in its range.
- The stored response bytes of expired `sync_batch` rows are kept until the row is purged (about a year).
- A family the server always answers 5xx to is retried for ever at the capped delay; a full outage answered with plain 500 still costs one run's bisect requests.
