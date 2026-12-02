# Runbook: loading the Apsis dump (history only)

Decision D-OWNER-GAPS-01 (build every gap), D-OWNER-APSIS-DUMP-02, D-APSIS-LOAD-01. Built from the structure profile
(`docs/reference/apsis-dump-structure-2026-12.md`), the type map (`docs/reference/apsis-mysql-to-postgres-map-2026-12.md`) and the gap list
(`docs/reference/apsis-gap-list-2026-12.md`). **Nothing in this runbook has been run against the vendor's dump.** The loader was proved on SYNTHETIC
mysqldump files only (`backend/masterdata/src/test/.../apsis/`); the vendor's dump, rows and totals were never available to the lane that built it.

## What it is and what it is not

| | |
|---|---|
| Code | `backend/masterdata/.../apsis/` (`MysqlDumpReader`, `ApsisProfile`, `ApsisSql`, `ApsisLoader`, `ApsisTarget`, `ApsisReport`); command line `backend/app/.../ApsisLoadCli.kt`, Gradle task `:backend:app:apsisLoad` |
| Database | migration **V0245**: schemas `apsis_hist` (history) and `apsis_map` (crosswalk). The loader itself creates `apsis_stage` (staging, checkpoints, SQL helper functions) |
| Who runs it | the owner's operator, in the **final account**, on a machine that can read the dump and reach the database. **Never** a lane, CI or the test account |
| What it loads | the vendor's **sales history** (grain outlet x SKU x date) as imported history, plus the crosswalk from vendor ids to ours |
| What it never creates | memos, memo numbers, discounts, free quantities, payments, **opening dues, Astha or loyalty points** (D-OWNER-DUES-POINTS-01: both sides are zero; the dump has none of them anyway), stock, returns, web users |
| What it never keeps | `master_field_forces.password` and `web_password` (dropped at the door), every name, phone, e-mail, NID, TIN, trade licence and address, every coordinate |

Imported history cannot be mistaken for an app memo or counted twice with one: it sits in its own schema (`apsis_hist`), every row says
`data_origin = 'apsis_import'`, and no query of the app, no aggregate and no `dw` view reads it. Reading it in a dashboard is a later, deliberate step (a `dw` view with its own contract version).

## Guards (same pattern as the first-password batch, tighter)

* `--env` and `--db-host` are required and must equal `ARON_ENV` and the host of `ARON_DB_URL` from the process environment; nothing is assumed. Credentials come from `ARON_DB_USER` and `ARON_DB_PASSWORD`, never from arguments.
* `prod` needs `--allow-prod`. `dev` (the test account) is **refused** unless `--synthetic-rehearsal` says the files are hand-made. The loader refuses to start when `GITHUB_ACTIONS` is set.
* The dump directory must be outside any git working tree (the repository is public).
* One load at a time (a PostgreSQL advisory lock); a second start is refused.
* The definition of every table file is compared with the profile **column by column** before one row is read. INSERT statements carry no column list, so a changed column order would load wrongly: the loader refuses instead.
* Output on standard output is **counts only**. Errors name a table, a position or a count, never a value of the dump. Money sums and per-day figures are written to `apsis_hist.recon_day` and (optionally) to `--report-file`, not to the screen.

## Before the first run

1. Apply migration V0245 (normal deploy). The database role that runs the loader needs `CREATE` on the database (it creates `apsis_stage` and the month partitions of `apsis_hist.sales_line`); no application role has a grant on the three schemas.
2. Load the owner's master-data workbook first (cutover step A1, `docs/reference/master-data-loader.md`). **The loader does not create masters**: zones, routes, outlets, SKUs and SR accounts come from the workbook, and the loader only resolves the vendor ids to them (see "How a vendor id finds our row"). A sale whose zone or SKU has no counterpart is quarantined, never invented.
3. Put the 26 `.sql` files in one directory outside the repository. Plan disk: the staged sales table holds about 122 M rows (text columns); keep roughly the size of the sales file again free in the database, plus its indexes. The staging schema can be dropped after the reconciliation passes.
4. Decide, with the owner, the three things the dump does not say (next section), and write them into the command.

## The three decisions the loader will not guess

| Option | Question | Why it matters |
|---|---|---|
| `--volume-unit base\|pack` | Does `trans_sales_by_outlet.volume` count base units (sticks, pieces, dozens) or packs? | `pack` multiplies by our `app.sku.base_per_pack`. A wrong answer misstates every quantity by 10 or 20 times. Prove it on one day: one route's `sum(volume)` against the vendor's own report. **The run refuses without it.** |
| `--sbu <id>` | The dump carries `sbu_id` on every table (the vendor is multi business unit). Which unit is AKTCL's? | Required when the staged sales hold more than one `sbu_id`; rows of another unit are quarantined as `other_sbu`. |
| `--datetime-zone` (default `Asia/Dhaka`) | In which zone was the `DATETIME` column `sales_datetime` written? | MySQL does not convert `datetime`. The default is an **assumption**. The business date is never derived from it (the vendor's own `date` column is the business date); only `sold_at` and the counter `sold_date_differs` use it. If the counter shows a large share of rows on another local date, the zone is wrong. |

When `--max-date` is not given, the default (Dhaka tomorrow on the day the history started) is pinned in the history checkpoint and reused on every resume, so a run stopped before midnight Dhaka resumes the next day with the same command. Changing any of these (or `--min-date`, or an explicit `--max-date`) after a history was loaded needs `--reset-history`; the loader refuses otherwise.

## Commands

```
# 1. Dry run: parses every file (definition check, tuple count), writes nothing.
./gradlew :backend:app:apsisLoad --args="--env prod --allow-prod --db-host <host> --dump-dir <dir> --dry-run --volume-unit base"

# 2. Real run, all phases (stage, crosswalk, history, rollup, reconcile). Safe to repeat: every phase resumes or is idempotent.
./gradlew :backend:app:apsisLoad --args="--env prod --allow-prod --db-host <host> --dump-dir <dir> --volume-unit base --sbu <id> --overrides <file> --report-file <new file outside the repository>"

# One phase at a time (the first one is the long one):
#   --phases stage            streams the files into apsis_stage
#   --phases crosswalk        vendor ids -> ours
#   --phases history,rollup,reconcile
```

A dry run after a real stage phase also previews the crosswalk and the history rules (what would load, what would be quarantined and why) inside a transaction that is rolled back. Exit codes: 0 ok, 1 failed (run the same command again: it resumes), 2 refused (a guard or an option), 3 loaded but the reconciliation shows a difference (do not start a wave on it).

## How it works (and how it survives 261 million rows)

1. **Stage.** Each loaded table file is streamed (constant memory: one 1 MB statement at a time) and copied with `COPY` into `apsis_stage.<table>`; 25 INSERT statements (about 200,000 rows) per transaction, and the checkpoint (`apsis_stage.progress`: statements done, rows parsed) is committed in the **same** transaction as its rows. A killed run resumes after the last committed statement; the file is identified by its size and the hash of its first 64 KB (another file is refused). Integer columns are staged as `bigint`, everything else as `text` (cast later with guarded functions, so one odd value cannot stop 122 M rows). Each staged table has the vendor `id` as primary key: a duplicate id in the dump is **refused**, not merged.
2. **Crosswalk.** One row per vendor master row in `apsis_map.id_map`: the vendor id, a deterministic uuid (the first 128 bits of `sha256('apsis:<table>:<id>')` read as a uuid, not an RFC 4122 v5: the same input always gives the same value), our row's id where there is a match, and the rule that matched (`match_basis`). Unmatched rows are kept with `unmatched`.
3. **History.** Staged sales are classified and copied in id ranges of 200,000 rows, one transaction per range (delete the range's earlier result, insert the new one, advance the checkpoint). Base units, integer milli-taka (`round(total_price x 1000)`), the vendor's `date` as the Asia/Dhaka business date. Rows that cannot be loaded go to `apsis_hist.quarantine` with a reason; the full row stays in staging.
4. **Rollup.** `apsis_hist.sales_day` (day x zone x route x SKU) is rebuilt per month, delete then insert.
5. **Reconcile.** Per vendor date text (a zero date is its own key): staged rows, volume and money against loaded plus quarantined, and against the vendor's own `trans_section_summary` totals (informational: the vendor's figure may differ for reasons of its own). Per table: tuples parsed from the file against rows staged.

### Quarantine reasons (a row is never dropped silently)

`bad_date` (zero or impossible date such as `0000-00-00`, `2023-02-30`), `date_out_of_window` (before `--min-date`, default 2019-01-01, or after `--max-date`, default Dhaka tomorrow), `other_sbu`, `bad_amount` (no usable total or unit price), `orphan_dep` / `unmapped_dep` (the vendor zone is not in the dump / is in the dump but has no zone of ours), `orphan_sku` / `unmapped_sku` (same for the SKU). A **hard** key (zone, SKU, date, amount) missing means quarantine. A **soft** key (outlet, route, field force) missing means the row is loaded with the id empty and a flag (`unresolved`: 1 outlet, 2 route, 4 field force) and is counted in the report: a departed SR or a closed outlet must not remove its sales from the company totals.

### How a vendor id finds our row (the match rules; first hit wins; every one is a documented guess until proved on real rows)

| Vendor table | Our table | 1. operator override | 2. our `external_ref` | 3. then by |
|---|---|---|---|---|
| `master_dep` (zone) | `app.zone` | `--overrides` (our code) | `apsis:dep:<id>` | `master_dep.code` = `zone.code` |
| `master_sections` (route) | `app.route` | same | `apsis:section:<id>` | `master_routes.slug` = `route.code`, else `master_routes.code`, else `master_sections.section_code` |
| `master_field_forces` | `app.app_user` | same (our username) | `apsis:ff:<id>` | `master_field_forces.code` = `employee_code` |
| `master_outlets` | `app.outlet` | same | `apsis:outlet:<id>` | `outlet_code` = `outlet.code` (exact; the vendor compares case-insensitively, we do not) |
| `master_sku` | `app.sku` | same | `apsis:sku:<id>` | `material_code` = `sku.code`, else `short_name` = `sku.code` |

`--overrides` is a CSV `vendor_table,vendor_id,our_code` (header allowed, `#` comments allowed); it replaces the previous list each run. The report shows, per vendor table, the vendor rows, the matched and unmatched counts, the count per rule and how many vendor rows landed on one of ours (a sign that two vendor rows describe one of our rows).

## What the owner (or his operator) checks after a run

* the report: `reconciliation: N dates, N equal, 0 differ` and `tables: 8 of 8 parsed counts equal the staged counts`;
* the quarantine counts by reason: a large `unmapped_*` count means the match rules above are wrong for the real codes: fix by `--overrides` or by setting `external_ref` and run again (the history is rewritten for the changed rows; nothing needs a reset unless an option changed);
* one day and one route against the vendor's own report (rows, quantity, value);
* `sold_date_differs` and `price mismatches` shares: a large `sold_date_differs` means `--datetime-zone` is wrong; many price mismatches mean `total_price` is not `volume x unit_price` in the unit chosen.

## Tables of the dump

**Loaded (8).** `master_dep`, `master_routes`, `master_sections`, `master_field_forces` (id, code, dep_id, user_type, status, deleted_at only), `master_outlets` (id, outlet_code, status only), `master_sku` (id, sbu_id, short_name, material_code, pack_size, sales_enable, status), `trans_sales_by_outlet` (all but `updated_at`), `trans_section_summary` (reconciliation only).

**Skipped (18) and why.**

| Table | Why |
|---|---|
| `live_geo_data_by_outlets` (89 M rows) | visit positions, not sales; coordinates are personal location data; a later slice |
| `master_ff_attendance_records` | attendance with coordinates, not sales; a later slice |
| `master_locations`, `master_dep_location_mapping` | wing, division and territory come from the workbook (A1); a sales row carries `dep_id`, which resolves to a zone directly |
| `master_ff_route_mapping` | a sales row carries its own `ff_id`; assignment history is ours (A1) |
| `master_geo_config` | outlet coordinates and radii: the workbook and the app own them |
| `master_outlet_classifications`, `master_category` | channel and class codes are unconfirmed; outlets are resolved by code |
| `master_outlet_section_mapping` | no dates on the row; a sales row carries its own `section_id` |
| `master_clusters`, `master_product_classifications`, `master_price_group`, `master_price_list`, `master_section_configuration` | masters of ours (A1, price publish, visit plans) |
| `master_promotion`, `trans_by_outlet_promotion_data` | discount and promotion programmes deferred (docs/27) |
| `master_sr_targe_configuration`, `master_sr_target_scope` | target programme deferred (docs/27) |

## Columns whose meaning is still a guess

| Column | Guess in the loader | Needs |
|---|---|---|
| `trans_sales_by_outlet.volume` | none: `--volume-unit` is mandatory | the owner, then one day against a vendor report |
| `trans_sales_by_outlet.unit_price` | stored as the vendor's number x 1000, **per vendor unit**; not converted | the unit of `volume` |
| `trans_sales_by_outlet.total_price` | the line value in Tk (x 1000 = milli-taka); a missing total falls back to `volume x unit_price` | one day against a vendor report |
| `trans_sales_by_outlet.sales_datetime` | Asia/Dhaka wall clock (`--datetime-zone`) | proof on rows that also carry a UTC `created_at` |
| `trans_sales_by_outlet.date` | the Dhaka business date (map doc); nothing derived from other columns | counts of rows whose time-of-day falls on another date |
| `master_dep.code` | our zone code | a sample of both code lists, or `--overrides` |
| `master_routes.slug` / `code` / `master_sections.section_code` | our route code | same |
| `master_field_forces.code` | our `employee_code` | same; `user_type` is not read |
| `master_outlets.outlet_code` | our outlet code, exact | same; case collisions are not detected |
| `master_sku.material_code` / `short_name` | our SKU code | same, or `--overrides` (the table has about 40 rows) |
| `sbu_id` | one business unit is AKTCL's | the owner (`--sbu`) |
| `status`, `deleted_at` on every master | staged, **not used** to filter (a closed outlet's old sales still count) | whether the owner wants inactive vendor rows excluded |
| `trans_section_summary` columns | informational comparison of day totals only | whether the vendor figure is a fair control total |

## Dry-run, resume and rollback

* `--dry-run` writes nothing (the staging, crosswalk and history are untouched); see above for what it previews.
* A killed or failed run is resumed by running **the same command**. A resumed stage prints `resumed after statement N`.
* `--reset-history` empties `apsis_hist.sales_line`, `sales_day`, `quarantine` and `recon_day` and the history checkpoint (not staging, not the crosswalk).
* To start over completely: `DROP SCHEMA apsis_stage CASCADE; TRUNCATE apsis_hist.sales_line, apsis_hist.sales_day, apsis_hist.quarantine, apsis_hist.recon_day, apsis_hist.recon_table, apsis_map.id_map;` (the staging contains the rows of the dump, so drop it when the reconciliation passes).
* Nothing here writes to `app` or `dw`, so a rollback of the load never touches live data.

## What is not built (and is not hidden)

* No `dw` view reads `apsis_hist` yet, so the imported history appears in no dashboard or report. That is deliberate until the owner decides how history and live figures are shown side by side.
* Visits, attendance, promotions and targets are not loaded (table above).
* The loader has never been run at 261 M rows; the batch sizes (25 statements per staging transaction, 200,000 rows per history transaction) are design values, not measurements. The first run in the final account reports its own timings through the checkpoints' `updated_at`.
* The match rules, the unit and the datetime zone are assumptions until proved on real rows (tables above).
