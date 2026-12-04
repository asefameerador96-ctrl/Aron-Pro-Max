-- V0313 (lane kpi-registry, D-KPI-REG-01, owner decision D-OWNER-CONFIG-PORTALS-01): the KPI registry, a versioned and effective-dated
-- definition of what the SR KPI bundle, the KPI dashboard and the KPI reports show. Before this the definitions were code (SrKpi.kt, DashboardKpi.kt).
-- 1. app.kpi_def: one row per KPI key (the stable identity; never deleted, a KPI is retired by a new version with active = false).
-- 2. app.kpi_def_version: one row per version, never edited. A reader takes, for a business date, the version with the greatest effective_from not
--    after the date, and among versions of the same month the latest written (a scheduled version is replaced by writing another one for
--    the same or a later month; the API refuses an earlier month than the latest version's). effective_from is always the first day of a month (the targets are monthly, so a month is never computed under two definitions).
--    The source measure is chosen from a FIXED catalogue of server measures (the CHECK below and KpiMeasures in backend/platform); the filters are
--    data (brand, SKU and category lists) and never an expression. Nothing here is free-form SQL.
-- Versions are written by the admin API (PUT /v1/admin/kpi-defs/{key}) either at once (direct approval policy, the default) or by the final
-- approval of the approval engine (subject kpi_def_commit). V0314 seeds the definitions so the figures are exactly what the code produced before.
SET lock_timeout = '5s';

CREATE TABLE app.kpi_def (
  id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  def_key    text NOT NULL UNIQUE CHECK (def_key ~ '^[a-z][a-z0-9_]{1,39}$'),
  created_at timestamptz NOT NULL DEFAULT now(),
  created_by bigint REFERENCES app.app_user(id)
);
CREATE INDEX kpi_def_created_by ON app.kpi_def (created_by);

CREATE TABLE app.kpi_def_version (
  kpi_def_id          bigint NOT NULL REFERENCES app.kpi_def(id),
  version             int    NOT NULL CHECK (version >= 1),
  effective_from      date   NOT NULL CHECK (extract(day FROM effective_from) = 1),
  label_en            text   NOT NULL CHECK (char_length(label_en) BETWEEN 1 AND 80),
  label_bn            text   NOT NULL CHECK (char_length(label_bn) BETWEEN 1 AND 160),
  measure_code        text   NOT NULL CHECK (measure_code IN ('brand_rows','volume_total','memo_total','category_volume','month_allocation','cpr_block')),
  unit                text   NOT NULL CHECK (unit IN ('base_qty','memos','mtk','bp','mixed')),
  filters             jsonb  NOT NULL DEFAULT '{}'::jsonb CHECK (jsonb_typeof(filters) = 'object'),
  period              text   NOT NULL CHECK (period = 'month'),
  roles               text[] NOT NULL CHECK (cardinality(roles) BETWEEN 1 AND 12),
  display_order       int    NOT NULL CHECK (display_order BETWEEN 0 AND 9999),
  active              boolean NOT NULL,
  change_reason       text   NOT NULL CHECK (char_length(change_reason) BETWEEN 10 AND 500),
  request_uuid        uuid   NOT NULL UNIQUE,
  content_sha256      bytea  NOT NULL,
  approval_request_id bigint,
  created_by          bigint REFERENCES app.app_user(id),
  created_at          timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (kpi_def_id, version)
);
CREATE INDEX kpi_def_version_effective ON app.kpi_def_version (effective_from);
CREATE INDEX kpi_def_version_created_by ON app.kpi_def_version (created_by);
CREATE INDEX kpi_def_version_approval ON app.kpi_def_version (approval_request_id);

COMMENT ON TABLE app.kpi_def IS 'Identity of a KPI definition (the registry key). Versions are in app.kpi_def_version; a KPI is never deleted, it is retired by a version with active = false (D-KPI-REG-01).
owner: backend:admin | capture: ONLINE | retention: master | pii: none';
COMMENT ON COLUMN app.kpi_def.id IS 'Surrogate key.';
COMMENT ON COLUMN app.kpi_def.def_key IS 'Stable key, lower case letters, digits and underscore, 2 to 40 characters.';
COMMENT ON COLUMN app.kpi_def.created_at IS 'UTC instant the key was first created.';
COMMENT ON COLUMN app.kpi_def.created_by IS 'User who created the key (the maker when the creation went through approval); null for the seeded definitions.';
COMMENT ON TABLE app.kpi_def_version IS 'One version of a KPI definition: labels, whitelisted source measure, filters, role visibility, order and active flag, effective from the first day of a month. A reader takes the version with the greatest effective_from not after the business date (D-KPI-REG-01).
owner: backend:admin | capture: ONLINE | retention: master | pii: none';
COMMENT ON COLUMN app.kpi_def_version.kpi_def_id IS 'The KPI (app.kpi_def).';
COMMENT ON COLUMN app.kpi_def_version.version IS 'Version number, 1 upwards; the effective_from of a later version is the same or later (the API refuses an earlier one).';
COMMENT ON COLUMN app.kpi_def_version.effective_from IS 'First day of the Asia/Dhaka month the version takes effect (a month is never computed under two definitions).';
COMMENT ON COLUMN app.kpi_def_version.label_en IS 'English label shown on the KPI screens.';
COMMENT ON COLUMN app.kpi_def_version.label_bn IS 'Bangla label shown on the KPI screens.';
COMMENT ON COLUMN app.kpi_def_version.measure_code IS 'Source measure, one of the fixed catalogue of server measures (KpiMeasures); never an expression.';
COMMENT ON COLUMN app.kpi_def_version.unit IS 'Unit of the figure: base_qty (sticks, pieces or dozens), memos, mtk (integer milli-taka), bp (basis points) or mixed.';
COMMENT ON COLUMN app.kpi_def_version.filters IS 'Whitelisted filters of the measure as a JSON object: brand_ids, category_codes, sku_ids (arrays); an absent key is no filter.';
COMMENT ON COLUMN app.kpi_def_version.period IS 'Period of the figure; month only (the targets are monthly).';
COMMENT ON COLUMN app.kpi_def_version.roles IS 'Roles (Role wire names) that see the KPI.';
COMMENT ON COLUMN app.kpi_def_version.display_order IS 'Order on the screens, ascending.';
COMMENT ON COLUMN app.kpi_def_version.active IS 'False retires the KPI from the effective date; the figure is no longer shown or computed.';
COMMENT ON COLUMN app.kpi_def_version.change_reason IS 'Why the version was made (10 to 500 characters), as the maker gave it.';
COMMENT ON COLUMN app.kpi_def_version.request_uuid IS 'Idempotency key: the client request uuid, which is also the approval request subject id when the change went through approval.';
COMMENT ON COLUMN app.kpi_def_version.content_sha256 IS 'SHA-256 of the canonical content of the request; the same uuid with other content is a conflict.';
COMMENT ON COLUMN app.kpi_def_version.approval_request_id IS 'The approval request whose final approval wrote the version; null for a direct commit and for the seeded versions.';
COMMENT ON COLUMN app.kpi_def_version.created_by IS 'The maker (the user who submitted the change); null for the seeded versions.';
COMMENT ON COLUMN app.kpi_def_version.created_at IS 'UTC instant the version was written.';
SELECT app.apply_db_role_grants();
