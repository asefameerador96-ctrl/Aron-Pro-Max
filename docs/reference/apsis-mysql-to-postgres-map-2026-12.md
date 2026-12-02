# Apsis MySQL to our PostgreSQL: table and type mapping draft (2026-12-02)

Decision D-OWNER-APSIS-DUMP-02. Built from the real table definitions in `docs/reference/apsis-dump-structure-2026-12.md`
(structure only; no row was read). It replaces the guesses of `docs/reference/apsis-db-inventory-2026-11.md` section "Maps to (ours)"
and is the input the lane `lane/apsis-migration` asked for (its `tools/apsis-migration/mapping/columns.json` was written blind).
Nothing here is loaded anywhere: the owner's rule stands, the dump is migrated in the FINAL account only.

**Not verified here (needs values, so it can only run inside the final account):** time zone of the `datetime` columns, zero dates and
sentinel dates, the meaning of every integer code (`status`, `type`, `user_type`, `location_type`, `category_type`, `pack_type`,
`geo_validation`, `photo_validation`), what the `json` columns hold, duplicates and orphans, and whether one sales row is one memo line.

## 1. What the structure says about the dump as a whole

| Fact (seen in the dump structure) | Consequence for the load |
|---|---|
| MySQL 8.0.28 server, mysqldump 8.0.46, extended INSERTs of about 1 MB, no column lists | Parse by column position from the `CREATE TABLE`; a file with a changed column order would load wrongly, so the loader must compare the definition with this profile before it reads a row |
| Header sets `TIME_ZONE='+00:00'` and `NAMES utf8mb4` (read from 23 of the 26 files; the three largest were not re-read for this line) | `timestamp` columns are written in UTC. `datetime` columns are NOT converted by MySQL: they are whatever the application wrote (assumed Asia/Dhaka wall clock, to be proven) |
| No FOREIGN KEY in any table; one UNIQUE key in the whole dump (`trans_section_summary`) | Orphans and duplicates are possible everywhere. Load to a staging schema without constraints, count orphans and duplicates per table, quarantine, never guess |
| Every relation is by the vendor's integer `id` (`dep_id`, `section_id`, `ff_id`, `outlet_id`, `sku_id`, `promotion_id`, `category_id`); only `outlet_code` is also carried as text | Facts cannot be joined by business code directly. Build a crosswalk per master (vendor id to our row) first; the alias file on `lane/apsis-migration` assumed `route_code` / `user_code` columns that do not exist and must use its `ref` form |
| `AUTO_INCREMENT` counters are far above the row counts (geo rows 89.5 M with next id 233.7 M; attendance 3.26 M with 5.9 M; geo config 0.75 M with 4.29 M) | The files are an extract (a date window or deleted rows), not whole tables. Ids referenced by a fact may be missing from a master: expect orphans |
| The 26 tables hold no memo header, no dues or collection, no stock or lifting, no returns, no survey, no loyalty points or gifts, no device or login log, no final-submit or download/upload log, no web users or roles | Those parts of Apsis history are not in this dump at all (see the gap list). History in our system can only be sales lines, visits/geo, attendance, promotions granted, targets and the route-day summary |
| `sbu_id` on every table (`json` on most masters, `int` on facts and some masters) | Apsis is multi business unit. We have no such column; the load must prove there is one unit (or filter to AKTCL's) before dropping it |
| Mixed charsets: most `utf8mb4` (`0900_ai_ci` and `general_ci` mixed), table defaults `utf8mb3` on `master_category` and `master_clusters`, `latin1` on `master_geo_config` | Read every file as UTF-8 (the dump is written with `NAMES utf8mb4`). Text keys compare case- and accent-insensitively in MySQL but exactly in PostgreSQL: normalise codes (trim, upper) in the crosswalk and report collisions |

## 2. Type conversions that need care

| MySQL (where) | PostgreSQL target | Rule |
|---|---|---|
| `timestamp` (`created_at`, `updated_at`, `deleted_at`) | `timestamptz` | Dumped in UTC: read as UTC. `business_date` is never derived from these when the row has its own `date` / `sales_date` |
| `datetime` (`sales_datetime`, `capture_time`, `start_datetime`, `end_datetime`, some `created_at` / `updated_at`) | `timestamptz` | No zone in the data. Treat as Asia/Dhaka only after a proof on real rows (compare with the same row's UTC `created_at`); until then keep the raw text beside the converted value |
| `date` (`date`, `sales_date`, `start_date`, `end_date`, `effective_startdate`, `effective_enddate`) | `date` | The vendor's `date` on a fact IS the business date (our `business_date`); do not recompute it. Check for `0000-00-00` and for far-future end dates (sentinel for "open"): map sentinel to `NULL` valid_to, refuse zero dates loudly |
| `double(10,4)`, `double(16,4)`, `double(15,6)`, `double(20,4)` (prices, values) | `bigint` milli-taka | Floating point at the source. `round(x * 1000)`; reconcile `sum(total_price)` against `sum(volume * unit_price)` and against `trans_section_summary.total_value`; report every row where the two differ by more than 1 milli-taka |
| `decimal(10,3)` (`master_price_list.price`) | `bigint` milli-taka | Exact: multiply by 1000. What quantity the price is for (stick, pack, piece) is not in the structure: needs `master_sku.pack_size` and a value check |
| `int` volume (`volume`, `total_volume`, `target`) | `bigint qty_base` | Unit is not stated in the structure (sticks or packs). Decide per category from `pack_type` / `pack_size` and prove it with one day's totals against a report |
| `varchar(50)` latitude / longitude / altitude (`live_geo_data_by_outlets`), `double(16,9)`, `decimal(10,8)` | `double precision` | Text coordinates: parse with a guard (empty string, `0`, out of range, swapped lat/lng go to NULL with a reason, not to 0) |
| `tinyint(1)` and `tinyint` flags | `boolean` | Only after checking the distinct values are 0/1/NULL; `status tinyint` is a code, not a flag |
| `int` / `tinyint` codes (`status`, `type`, `user_type`, `location_type`, `category_type`, `field_force_type`, `cluster_type`, `pack_type`, `geo_validation`, `photo_validation`, `reasoning`, `approval_user_type`) | `text` with a CHECK, or a code list | Meanings are in `master_category` (75 rows) or only in vendor code. Two are documented in column comments: geo row `status` 3 = sale position, 4 = outlet position without sale; `reasoning` 1 = internet issue, 2 = location change. The rest must be confirmed by the owner or by a distinct-value count |
| `enum` | `text` with a CHECK | `action_type` (check_in, check_out); `visiting_frequency` ('1' fixed, '2' dynamic by calendar); `frequency_type` (Fixed, Calendar); promotion `category` (Cigarette, Bidi, Lighter, Match) and `type` (Combo, Normal, Entire Memo, Multi Buy, Qps, Pack Redemption, Campaign); target `ff_type` (sr, ss, sm), `product_type` (segment, variant, brand, sku), `target_type` (stt, total, memo, bcp, strike_rate, geo, placement, repeat_memo), `target_method` (daily, weekly, monthly, custom) |
| `json` (`sbu_id`, `active_days`, `skus`, `others_plugin_info`) | `jsonb` in the archive; typed columns where mapped | `active_days` becomes our `visit_days_mask`; `skus` (per-zone SKU list) and `others_plugin_info` have no target |
| `bigint unsigned` (`trans_sales_by_outlet.id`), `int` ids | `bigint` | Kept only as `external_ref` / in the crosswalk; our keys are our own, plus a deterministic UUID from (table, vendor id) so a re-run never doubles a row |
| `varchar(10) ff_id` in `trans_section_summary` and `trans_by_outlet_promotion_data` (it is `int` in the other facts) | `bigint` via the crosswalk | Cast with a guard; non-numeric values are quarantined |
| `text` / `varchar` with Bangla | `text` | UTF-8 as is; no transliteration. `master_promotion` text is the largest non-ASCII holder |
| `password`, `web_password` (`master_field_forces`) | never loaded | CLAUDE.md guardrail: credentials in the dump are data to rotate, never reused. The loader must drop these two columns at staging; `nid`, `contact_no`, `email` go through our PII rules |

## 3. Table by table

Target names are tables of `db/migrations` on the integration branch. "No target yet" means nothing in our schema holds it today.

| Apsis table (rows) | Target in our schema | Care |
|---|---|---|
| master_locations (654) | `app.wing`, `app.division`, `app.territory` (and `*_history`) | One self-referencing table: `location_type` picks the level, `parent_id` the chain. `oneview_enable` has no target |
| master_dep (1,056) | `app.zone` (+ `app.house`) | `parent_location_id` to territory. `tin`, `trade_license_no`, `contact_no` (PII) and `sales_date`, `stock_start_date`, `skus` have **no target yet** (`sales_date` looks like a per-zone "current sales day"; to be confirmed) |
| master_dep_location_mapping (4,216) | `app.zone.territory_id` and `app.zone_history` | One row per (zone, level): pivot to one chain per zone; conflicts are reported |
| master_routes (14,524) | `app.route` | `type` default 41 (looks like the field-force type it serves: maps to our `kind` sr/amo, to confirm). `strike`, `is_multi_route_active` have **no target yet** |
| master_sections (14,524) | `app.route` (`visit_kind`, `visit_days_mask`) and `app.route_history` | A section is a route with its service-day config and effective dates. `section_config_id` to the pattern; `is_pda`, `strike` have no target |
| master_section_configuration (11) | `app.route.visit_kind` + `visit_days_mask` | Ours allows `daily`, `3f`, `2f` with a 7-bit mask. `frequency_type` = Calendar (dynamic by calendar) has **no target yet** if any active section uses it |
| master_ff_route_mapping (23,850) | `app.route_assignment` | `start_date`, `end_date` to valid_from / valid_to (sentinel end dates to NULL). `field_force_type` separates SR, AMO and above |
| master_field_forces (8,078) | `app.app_user` (+ `app.user_history`) | `code` to `employee_code`; `user_type` to our role (code list needed). Flags `sync_enable`, `otp_enable`, `data_backup_enable`, `can_fetch_apps`, `sim_binding_enable`, `visiting_frequency` have **no target yet** (our OTP and device binding are policies, not per-user flags). Passwords are dropped; `deleted_at` to status |
| master_outlets (980,274) | `app.outlet` | `outlet_code` to `code` (our pattern allows 32 chars; vendor up to 20). `contact_number` must pass our `^01[3-9]\d{8}$` check or be nulled with a count. `price_group` to our `price_type`; `platform_code`, `platform_type`, `manufacturer_id`, `cluster_type` have **no target yet**. Our `cluster_id` and `zone_id` are NOT NULL: rows without them need a holding cluster/zone or are quarantined |
| master_outlet_section_mapping (979,981) | `app.outlet.route_id` (+ history) | No dates on the row (only `status` and audit stamps): history of route changes cannot be dated from this table |
| master_outlet_classifications (1,783,319) | `app.outlet.channel`, `sub_channel_id`, `geo_class`, `app.outlet_class_history`, `app.outlet_programme` | About 1.8 rows per outlet: `category_type` says which classification; meanings from `master_category` |
| master_category (75) | `app.code_list`, `app.code_list_item`, `app.sub_channel`, `app.geo_class_def` | Tree (`parent`, `type`); the key to every integer code above |
| master_clusters (130,868) | `app.cluster` (+ history) | Carries `dep_id` and `section_id`: a cluster belongs to a route here |
| master_geo_config (747,816) | `app.outlet.lat/lng` (basis `master`), `app.outlet_location_history`; radius to `app.cfg_value` at outlet scope (`cfg.geo.radius_m`) | Per-outlet `allowable_distance` (default 100), `override_allowed_distance` (default 1000) and `reasoning_check` exist here. We have a per-outlet radius setting; a second "override" distance and the reason switch have **no target yet**. 0.75 M rows for 0.98 M outlets: about a quarter of outlets have no base coordinate |
| master_sku (42) | `app.sku` | `pack_size` to `base_per_pack`; `parent_id` to variant. `material_code` (ERP code), `color_code`, `report_enable`, `shipment_enable`, `oneview_enable` have **no target yet** (`sales_enable` has) |
| master_product_classifications (60) | `app.product_node` (+ history) | Tree by `parent` and `type` (table comment: 1 sku, 2 brand, 3 family, 4 segment) |
| master_price_group (5) | `app.sku_price.price_type` (enum of five: outlet, cc, distributor, reporting, nto) | Five groups against our five fixed types: the match is assumed, names were not read. If a group is not one of our five, a migration is needed |
| master_price_list (308) | `app.sku_price` | `start_datetime` / `end_datetime` to `valid_from` / `valid_to` dates (ours are dates with an exclusion constraint: overlapping vendor rows will be refused and must be resolved, not silently dropped) |
| master_promotion (1,154) | `app.offer`, `app.offer_version`, `app.offer_version_product`, `app.offer_version_scope` for the kinds we have; otherwise archive only | Our `offer_type`: pct_discount, amount_per_unit, free_qty, drp_slide. Vendor `type`: Combo, Normal, Entire Memo, Multi Buy, Qps, Pack Redemption, Campaign. The rule itself is in free text (`modality`, `description`): it cannot be converted mechanically. Capping (`enable_cap`, `global_capping*`, `print_cap`, `cap_reset`), `is_dependency`, `onetime_discount`, memo preview have **no target yet** |
| trans_by_outlet_promotion_data (38,476,448) | archive table (history); `app.memo_discount` only if a memo can be identified | Grain: outlet, date, promotion with `volume` and `value`. No memo id, no SKU |
| master_sr_targe_configuration (2,923) | `app.route_target_batch`, `app.target_set` | Eight target types; we hold volume per SKU per month (`app.route_monthly_target`) and brand KPI targets (`app.route_brand_kpi_target`). `memo`, `bcp`, `strike_rate`, `geo`, `placement`, `repeat_memo` targets, the approval level and daily/weekly/custom methods have **no target yet** |
| master_sr_target_scope (1,043,265) | `app.route_monthly_target` (where `target_type` = stt/total and product is a SKU), `app.route_brand_kpi_target` (brand) | `product_id` + `category_id` say what the number is for; `target` is an int in an unstated unit |
| master_ff_attendance_records (3,264,185) | `app.attendance_event` (+ `app.geo_fix`, purpose attendance_in/out), `dw.fact_attendance` | `sales_date` is the business date; `created_at` (UTC) is the only time of day. Row has no device, accuracy or mock flag |
| trans_sales_by_outlet (122,210,777) | `app.memo` + `app.memo_line` (history, `data_origin = 'apsis'`), `dw.fact_memo_line`, `dw.agg_daily_*` | **No memo number, no discount, no free quantity, no payment or due on the row.** Grain is outlet, SKU, date (with `sales_datetime`). A memo must be synthesised as one per (outlet, ff, date), or the history kept as a line-level fact only. Recommended: line-level history fact, no synthetic memos, so nobody mistakes them for printed memos |
| live_geo_data_by_outlets (89,451,038) | `app.visit` + `app.geo_fix` (history), `dw.fact_visit`, `dw.fact_geo_fix` | One row per outlet per day position. Carries zero-sale flag and reason, mock flag, provider, distance and allowed distance, photo validation and image URL, print-time position, internet speed, connection type, signal bars, printer connected. Our `geo_fix` has no print-time position, signal bars or printer state: those go to the archive. `image_url` points at vendor storage: the pictures are not in the dump |
| trans_section_summary (1,844,255) | `dw.agg_daily_route` (as a reconciliation check, not as truth) | The one table with a unique key (sbu, dep, ff, section, date). Carries `sales_type` Online / Offline and `apps_version` per route-day |

## 4. Order of work when the final account is ready

1. Staging load of all 26 tables as text (no constraints), passwords dropped at the door, definitions checked against this profile.
2. Value profile inside the final account only: code lists, date ranges, zero and sentinel dates, the `datetime` zone proof, duplicates, orphans, units.
3. Crosswalks: locations, zones, routes/sections, field force, outlets, SKUs, promotions.
4. Masters, then history facts into partitioned tables, each row tagged `data_origin = 'apsis'` with a deterministic UUID.
5. Reconcile against `trans_section_summary` and the vendor row counts (all 26 counts of this profile equal the vendor's sheet).
