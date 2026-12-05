-- V0400 the SR KPI payout plan (lane kpi-payout, D-KPI-PAY-01..10; owner rulings 2026-12-04 sections 4 and 4a; contract 1.65.0).
-- The KPI Portal Owner (an ADMIN holding module `kpi`) sets, PER KPI MONTH: the rule (projection basis, whether today counts, the qualifying
-- threshold, the cap, whether brand users may see SR pay), the components (which sale, memo, category or CPR figure earns), and the KPI amount of
-- each component by scope (company default, wing, division, territory, zone or one SR). Nothing is a constant: the total doubled from November
-- 2026, so a month is copied from the one before with a multiplier (the copy is written by the API; the source month and the multiplier are kept).
-- The earned figure is computed on read by the shared rule (shared/rules KpiPayout) from these rows, the targets and the daily aggregates; no
-- result is stored here. Three new tables, no change to an existing one.
SET lock_timeout = '5s';

CREATE TABLE app.kpi_plan (
  month            date PRIMARY KEY CHECK (extract(day FROM month) = 1),
  name             text NOT NULL CHECK (length(name) BETWEEN 1 AND 80),
  audience_role    text NOT NULL DEFAULT 'SR' CHECK (audience_role IN ('SR')),
  status           text NOT NULL DEFAULT 'draft' CHECK (status IN ('draft','published')),
  projection_basis text NOT NULL DEFAULT 'calendar_days' CHECK (projection_basis IN ('calendar_days','working_days')),
  include_today    boolean NOT NULL DEFAULT false,
  threshold_bp     int NOT NULL DEFAULT 8000 CHECK (threshold_bp BETWEEN 0 AND 20000),
  cap_bp           int NOT NULL DEFAULT 12000 CHECK (cap_bp BETWEEN 10000 AND 100000),
  brand_visible    boolean NOT NULL DEFAULT false,
  copied_from      date CHECK (copied_from IS NULL OR extract(day FROM copied_from) = 1),
  multiplier_bp    int CHECK (multiplier_bp BETWEEN 1 AND 1000000),
  change_reason    text NOT NULL CHECK (length(change_reason) BETWEEN 10 AND 500),
  version          int NOT NULL DEFAULT 1 CHECK (version >= 1),
  created_at       timestamptz NOT NULL DEFAULT now(),
  updated_at       timestamptz NOT NULL DEFAULT now(),
  created_by       bigint REFERENCES app.app_user(id),
  updated_by       bigint REFERENCES app.app_user(id),
  CHECK (threshold_bp <= cap_bp)
);
CREATE INDEX kpi_plan_created_by ON app.kpi_plan (created_by);
CREATE INDEX kpi_plan_updated_by ON app.kpi_plan (updated_by);
CREATE TRIGGER kpi_plan_touch BEFORE UPDATE ON app.kpi_plan FOR EACH ROW EXECUTE FUNCTION app.touch_master();

CREATE TABLE app.kpi_plan_component (
  month          date NOT NULL REFERENCES app.kpi_plan(month),
  component_key  text NOT NULL CHECK (component_key ~ '^[a-z][a-z0-9_]{1,39}$'),
  section        text NOT NULL CHECK (section IN ('cig_sales','cig_memo','blm','cpr')),
  label_en       text NOT NULL CHECK (length(label_en) BETWEEN 1 AND 80),
  label_bn       text CHECK (length(label_bn) <= 160),
  measure        text NOT NULL CHECK (measure IN ('sales_volume_brand','memo_count_brand','sales_volume_category','cpr')),
  brand_id       bigint REFERENCES app.product_node(id),
  category_code  text CHECK (category_code IN ('cigarette','bidi','lighter','match')),
  target_source  text NOT NULL CHECK (target_source IN ('route_targets','route_kpi_upload','plan_upload')),
  threshold_bp   int CHECK (threshold_bp BETWEEN 0 AND 20000),
  cap_bp         int CHECK (cap_bp BETWEEN 10000 AND 100000),
  display        text NOT NULL CHECK (display IN ('effective','raw')),
  display_order  int NOT NULL CHECK (display_order BETWEEN 0 AND 9999),
  active         boolean NOT NULL DEFAULT true,
  PRIMARY KEY (month, component_key),
  CHECK ((measure IN ('sales_volume_brand','memo_count_brand')) = (brand_id IS NOT NULL)),
  CHECK ((measure = 'sales_volume_category') = (category_code IS NOT NULL)),
  CHECK ((measure = 'cpr') = (section = 'cpr'))
);
CREATE INDEX kpi_plan_component_brand ON app.kpi_plan_component (brand_id);

CREATE TABLE app.kpi_plan_amount (
  month          date NOT NULL,
  component_key  text NOT NULL,
  scope_type     text NOT NULL CHECK (scope_type IN ('default','wing','division','territory','zone','sr')),
  scope_id       bigint NOT NULL DEFAULT 0,
  amount_mtk     bigint CHECK (amount_mtk BETWEEN 0 AND 100000000 AND amount_mtk % 10 = 0),
  target_value   bigint CHECK (target_value BETWEEN 0 AND 1000000000),
  PRIMARY KEY (month, component_key, scope_type, scope_id),
  FOREIGN KEY (month, component_key) REFERENCES app.kpi_plan_component (month, component_key),
  CHECK ((scope_type = 'default') = (scope_id = 0)),
  CHECK (amount_mtk IS NOT NULL OR target_value IS NOT NULL)
);
CREATE INDEX kpi_plan_amount_scope ON app.kpi_plan_amount (scope_type, scope_id);

-- A plan is saved as a whole: the API replaces the month's component and amount rows, so api_rw may delete them (the history is in audit_log).
INSERT INTO app.db_role_grant (role, schema_name, object, privileges, note) VALUES
  ('api_rw', 'app', 'kpi_plan_component', 'DELETE', 'V0400: a KPI plan is saved as a whole; its component rows are replaced (history in audit_log)'),
  ('api_rw', 'app', 'kpi_plan_amount', 'DELETE', 'V0400: a KPI plan is saved as a whole; its amount rows are replaced (history in audit_log)');

COMMENT ON TABLE app.kpi_plan IS 'The SR KPI payout plan of one month: the rule settings the KPI Portal Owner chose for that month. One row per month; the components and amounts hang off it. Only a published plan is used by the KPI Report (V0400).
owner: backend:analytics | capture: ONLINE | retention: master | pii: none';
COMMENT ON COLUMN app.kpi_plan.month IS 'First day of the Asia/Dhaka month the plan pays for (the period).';
COMMENT ON COLUMN app.kpi_plan.name IS 'Name shown in the KPI Month List and in the report file name, for example SR KPI November 2026.';
COMMENT ON COLUMN app.kpi_plan.audience_role IS 'Role the plan pays; only SR for now.';
COMMENT ON COLUMN app.kpi_plan.status IS 'draft (being prepared, not used) or published (used by the KPI Report).';
COMMENT ON COLUMN app.kpi_plan.projection_basis IS 'Day basis of Monthly_Projection: calendar_days (default) or working_days (Friday and the marked days off).';
COMMENT ON COLUMN app.kpi_plan.include_today IS 'Whether today counts as an elapsed day; false by default (elapsed days stop at yesterday).';
COMMENT ON COLUMN app.kpi_plan.threshold_bp IS 'Qualifying threshold in basis points: a component whose achievement is below it earns nothing. Default 8000 (80 percent).';
COMMENT ON COLUMN app.kpi_plan.cap_bp IS 'Cap in basis points: the achievement that is paid is limited to it. Default 12000 (120 percent).';
COMMENT ON COLUMN app.kpi_plan.brand_visible IS 'Whether BRAND users may read the report of this month (cut to the components of their brands); false by default.';
COMMENT ON COLUMN app.kpi_plan.copied_from IS 'Month this plan was copied from; null when it was typed.';
COMMENT ON COLUMN app.kpi_plan.multiplier_bp IS 'Multiplier in basis points applied to every amount when the plan was copied (20000 doubles); null when it was typed.';
COMMENT ON COLUMN app.kpi_plan.change_reason IS 'Why the plan was last written, 10 to 500 characters.';
COMMENT ON COLUMN app.kpi_plan.version IS 'Optimistic-concurrency version (If-Match); the touch trigger increases it with every change.';
COMMENT ON COLUMN app.kpi_plan.created_at IS 'UTC instant the plan was created.';
COMMENT ON COLUMN app.kpi_plan.updated_at IS 'UTC instant of the last change.';
COMMENT ON COLUMN app.kpi_plan.created_by IS 'User (app.app_user) who created the plan.';
COMMENT ON COLUMN app.kpi_plan.updated_by IS 'User (app.app_user) who last wrote the plan.';

COMMENT ON TABLE app.kpi_plan_component IS 'One earning component of a month''s KPI plan: a brand''s cigarette sales or memos, a category''s sales (bidi, lighter, match) or the CPR. The report prints one block per component, by section and order (V0400).
owner: backend:analytics | capture: ONLINE | retention: master | pii: none';
COMMENT ON COLUMN app.kpi_plan_component.month IS 'Month of the plan (app.kpi_plan).';
COMMENT ON COLUMN app.kpi_plan_component.component_key IS 'Stable key of the component inside the plan, lower case letters, digits and underscore.';
COMMENT ON COLUMN app.kpi_plan_component.section IS 'Report section: cig_sales (Cigarette Sales), cig_memo (Cigarette Memo), blm (BLM) or cpr (CPR).';
COMMENT ON COLUMN app.kpi_plan_component.label_en IS 'English label printed above the block, for example the brand name.';
COMMENT ON COLUMN app.kpi_plan_component.label_bn IS 'Bangla label; null when none.';
COMMENT ON COLUMN app.kpi_plan_component.measure IS 'What is measured: sales_volume_brand, memo_count_brand, sales_volume_category or cpr (a fixed catalogue; nothing is an expression).';
COMMENT ON COLUMN app.kpi_plan_component.brand_id IS 'Brand (app.product_node) of a brand measure; null otherwise.';
COMMENT ON COLUMN app.kpi_plan_component.category_code IS 'Category of a category measure (cigarette, bidi, lighter, match); null otherwise.';
COMMENT ON COLUMN app.kpi_plan_component.target_source IS 'Where the target comes from: route_targets (the route sales targets), route_kpi_upload (the KPI targets upload: memo target, CPR target) or plan_upload (typed in this plan''s amount rows).';
COMMENT ON COLUMN app.kpi_plan_component.threshold_bp IS 'The component''s own qualifying threshold in basis points; null = the plan''s.';
COMMENT ON COLUMN app.kpi_plan_component.cap_bp IS 'The component''s own cap in basis points; null = the plan''s.';
COMMENT ON COLUMN app.kpi_plan_component.display IS 'What the Achievement cell prints: effective (0 when nothing is earned, else limited to the cap) or raw (the real percentage).';
COMMENT ON COLUMN app.kpi_plan_component.display_order IS 'Order of the block inside its section.';
COMMENT ON COLUMN app.kpi_plan_component.active IS 'False = kept in the plan but not computed or printed.';

COMMENT ON TABLE app.kpi_plan_amount IS 'KPI amount (and, for a plan_upload component, the target) of a component by scope. The most specific row wins for an SR: sr, zone, territory, division, wing, default. No row = amount 0 (V0400).
owner: backend:analytics | capture: ONLINE | retention: master | pii: none';
COMMENT ON COLUMN app.kpi_plan_amount.month IS 'Month of the plan (app.kpi_plan).';
COMMENT ON COLUMN app.kpi_plan_amount.component_key IS 'Component of the plan (app.kpi_plan_component).';
COMMENT ON COLUMN app.kpi_plan_amount.scope_type IS 'default (the whole company), wing, division, territory, zone or sr.';
COMMENT ON COLUMN app.kpi_plan_amount.scope_id IS 'Id of the wing, division, territory, zone or SR user by scope_type; 0 for default.';
COMMENT ON COLUMN app.kpi_plan_amount.amount_mtk IS 'KPI amount in integer milli-taka (a multiple of 10: two decimals of a taka); null = this row sets only a target.';
COMMENT ON COLUMN app.kpi_plan_amount.target_value IS 'Target of a plan_upload component in the measure''s unit (base units, memos, or basis points for CPR); null = this row sets only an amount.';

SELECT app.apply_db_role_grants();
