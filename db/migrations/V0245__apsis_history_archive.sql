-- V0245 (lane apsis-loader; D-OWNER-GAPS-01, D-APSIS-LOAD-01): the archive of the vendor (Apsis) sales history and the crosswalk from the
-- vendor's integer ids to ours. Two NEW schemas, no change to app or dw:
--   apsis_hist  imported history. It is NEVER read by an app query, an aggregate or a dw view, so an imported line can neither be
--               mistaken for an app memo nor be counted twice with one; every row says data_origin = 'apsis_import'.
--   apsis_map   crosswalk vendor id -> deterministic uuid (+ our bigint id where our master has the row) and the operator's overrides.
-- No grant to any application role (api_rw, worker_rw, jobs_rw, web_ro, bi_reader): the loader runs as the operator's own database
-- login in the final account (docs/runbooks/apsis-load.md). The staging schema apsis_stage is created by the loader itself (like mdload).
-- Money is integer milli-taka, quantities base units, dates Asia/Dhaka business dates (the vendor's own `date` column, never derived).
-- Nothing here holds dues, points, memo numbers, discounts or free quantities: the dump has none (docs/reference/apsis-gap-list-2026-12.md).

SET lock_timeout = '5s';

CREATE SCHEMA apsis_hist;
CREATE SCHEMA apsis_map;
COMMENT ON SCHEMA apsis_hist IS 'Imported Apsis sales history (read-only after load, outside app and dw on purpose: never an app memo, never double counted).';
COMMENT ON SCHEMA apsis_map IS 'Crosswalk from the vendor integer ids to our rows (deterministic, idempotent) and the operator overrides.';

-- One row per vendor row of a master table that a history row refers to. row_uuid is the first 128 bits of SHA-256('apsis:<table>:<vendor id>') read as a uuid:
-- the same input always gives the same value, so a re-run changes nothing. our_id is null while we have no matching row (kept, counted).
CREATE TABLE apsis_map.id_map (
  vendor_table text   NOT NULL CHECK (vendor_table IN ('master_dep','master_sections','master_field_forces','master_outlets','master_sku')),
  vendor_id    bigint NOT NULL,
  row_uuid     uuid   NOT NULL,
  our_id       bigint,
  match_basis  text   NOT NULL CHECK (match_basis ~ '^[a-z_]+$'),
  load_run     uuid   NOT NULL,
  PRIMARY KEY (vendor_table, vendor_id)
);
CREATE UNIQUE INDEX id_map_row_uuid ON apsis_map.id_map (row_uuid);
CREATE INDEX id_map_our ON apsis_map.id_map (vendor_table, our_id);

-- The operator's decisions where the automatic match rules cannot know (vendor id -> the code of OUR row). Applied before every other rule.
CREATE TABLE apsis_map.override (
  vendor_table text   NOT NULL CHECK (vendor_table IN ('master_dep','master_sections','master_field_forces','master_outlets','master_sku')),
  vendor_id    bigint NOT NULL,
  our_code     text   NOT NULL CHECK (length(our_code) BETWEEN 1 AND 64),
  PRIMARY KEY (vendor_table, vendor_id)
);

-- One row per vendor sales row (grain outlet x SKU x date: the dump has no memo number, discount, free quantity, payment or due).
CREATE TABLE apsis_hist.sales_line (
  business_date   date    NOT NULL,                       -- the vendor's own `date` (Asia/Dhaka business date), never recomputed
  vendor_id       bigint  NOT NULL,                       -- trans_sales_by_outlet.id
  row_uuid        uuid    NOT NULL,                       -- sha256('apsis:trans_sales_by_outlet:<id>'), first 128 bits, as uuid
  data_origin     text    NOT NULL DEFAULT 'apsis_import' CHECK (data_origin = 'apsis_import'),
  zone_id         bigint  NOT NULL,                       -- hard key: a row without a zone is quarantined
  route_id        bigint,                                 -- null = the section does not resolve (unresolved & 2)
  outlet_id       bigint,                                 -- null = the outlet does not resolve (unresolved & 1)
  sku_id          bigint  NOT NULL,                       -- hard key
  user_id         bigint,                                 -- null = the field force does not resolve (unresolved & 4)
  unresolved      smallint NOT NULL DEFAULT 0 CHECK (unresolved BETWEEN 0 AND 7),
  vendor_dep_id     bigint NOT NULL,
  vendor_section_id bigint NOT NULL,
  vendor_ff_id      bigint NOT NULL,
  vendor_outlet_id  bigint NOT NULL,
  vendor_sku_id     bigint NOT NULL,
  outlet_code     text,                                   -- as the dump has it
  volume_vendor   bigint  NOT NULL,                       -- the vendor's `volume` as dumped (its unit is the owner's decision, runbook)
  qty_base        bigint  NOT NULL,                       -- base units (sticks, pieces, dozens) after the unit rule
  unit_price_mtk  bigint,                                 -- the vendor's unit_price x 1000, per vendor unit
  gross_mtk       bigint  NOT NULL,                       -- integer milli-taka: round(total_price x 1000)
  price_mismatch  boolean NOT NULL DEFAULT false,         -- |gross - round(volume x unit_price x 1000)| > 1 milli-taka
  sold_at         timestamptz,                            -- sales_datetime read in the stated zone (assumption, runbook)
  sold_date_differs boolean NOT NULL DEFAULT false,      -- the local date of sold_at is not business_date (kept as the vendor has it)
  load_run        uuid    NOT NULL,
  PRIMARY KEY (business_date, vendor_id)
) PARTITION BY RANGE (business_date);
CREATE INDEX sales_line_route_day ON apsis_hist.sales_line (route_id, business_date);
CREATE INDEX sales_line_zone_day ON apsis_hist.sales_line (zone_id, business_date);
CREATE INDEX sales_line_outlet ON apsis_hist.sales_line (outlet_id, business_date);

-- Rows that could not be loaded, by reason. Counted in the report and never dropped silently; the full row stays in apsis_stage.
CREATE TABLE apsis_hist.quarantine (
  vendor_table text   NOT NULL,
  vendor_id    bigint NOT NULL,
  reason       text   NOT NULL CHECK (reason ~ '^[a-z_]+$'),
  vendor_date  text,                                      -- the date text as dumped (may be a zero or impossible date)
  volume       bigint NOT NULL DEFAULT 0,
  gross_mtk    bigint NOT NULL DEFAULT 0,
  load_run     uuid   NOT NULL,
  PRIMARY KEY (vendor_table, vendor_id)
);
CREATE INDEX quarantine_reason ON apsis_hist.quarantine (vendor_table, reason);

-- The reportable aggregate: one row per day, zone, route and SKU, rebuilt per month by the loader (delete then insert, so a re-run is identical).
CREATE TABLE apsis_hist.sales_day (
  business_date date   NOT NULL,
  zone_id       bigint NOT NULL,
  route_id      bigint,
  sku_id        bigint NOT NULL,
  data_origin   text   NOT NULL DEFAULT 'apsis_import' CHECK (data_origin = 'apsis_import'),
  lines         bigint NOT NULL,
  outlets       bigint NOT NULL,
  qty_base      bigint NOT NULL,
  gross_mtk     bigint NOT NULL,
  load_run      uuid   NOT NULL
);
CREATE UNIQUE INDEX sales_day_key ON apsis_hist.sales_day (business_date, zone_id, COALESCE(route_id, 0), sku_id);

-- Reconciliation, staging against target, per vendor date text (a bad date is its own key): counts and sums, no personal data.
CREATE TABLE apsis_hist.recon_day (
  load_run          uuid   NOT NULL,
  vendor_date       text   NOT NULL,
  staged_rows       bigint NOT NULL,
  staged_volume     bigint NOT NULL,
  staged_gross_mtk  bigint NOT NULL,
  loaded_rows       bigint NOT NULL,
  loaded_volume     bigint NOT NULL,
  loaded_gross_mtk  bigint NOT NULL,
  quarantined_rows  bigint NOT NULL,
  quarantined_volume bigint NOT NULL,
  quarantined_gross_mtk bigint NOT NULL,
  summary_volume    bigint,                               -- trans_section_summary.total_volume for the day (the vendor's own figure), null = no summary rows
  summary_gross_mtk bigint,
  ok                boolean NOT NULL,                     -- staged = loaded + quarantined in rows, volume and money
  PRIMARY KEY (load_run, vendor_date)
);

CREATE TABLE apsis_hist.recon_table (
  load_run     uuid NOT NULL,
  vendor_table text NOT NULL,
  parsed_rows  bigint NOT NULL,                           -- tuples the reader parsed from the dump file
  staged_rows  bigint NOT NULL,                           -- rows in apsis_stage
  ok           boolean NOT NULL,
  PRIMARY KEY (load_run, vendor_table)
);
