-- V0426 the FF-KPI engine (lane portal-parity, D-KPI-ENGINE-01..08; docs/reports/15-ff-kpi.md). Forward-only.
-- app.kpi_plan_engine: the engine rules of a plan month (working days, the brand pairs, the least sales, the halving limit, the CPR bands). A plan with a row here is an ENGINE
-- plan: it applies from its month until the next engine plan, and the KPI report reads stored results. A plan without one keeps the calculation on read of V0400.
-- The engine writes, per KPI month: app.kpi_preparation (one version per run, the earlier ones kept), the territory decisions, the SRs with their routes, the SR targets, and one
-- result per SR and line, written again every day until the month is closed. app.kpi_calculation logs every daily run; app.kpi_run_request is the "Run preparation again" button.
SET lock_timeout = '5s';

CREATE TABLE app.kpi_plan_engine (
  month      date  NOT NULL PRIMARY KEY REFERENCES app.kpi_plan(month),
  rules      jsonb NOT NULL CHECK (jsonb_typeof(rules) = 'object'),
  updated_at timestamptz NOT NULL DEFAULT now()
);
COMMENT ON TABLE app.kpi_plan_engine IS 'The engine rules of a KPI plan month; the plan applies from its month until the next plan that has a row here.
owner: backend:analytics | capture: ONLINE | retention: master | pii: none';
COMMENT ON COLUMN app.kpi_plan_engine.month IS 'The plan month, as its first day (app.kpi_plan).';
COMMENT ON COLUMN app.kpi_plan_engine.rules IS 'The rules as JSON: working_days, leading_pair, leading_halve_below, kept_pair, min_sales, memo_pair and cpr (contract KpiEngineRules).';
COMMENT ON COLUMN app.kpi_plan_engine.updated_at IS 'UTC instant of the last write.';

CREATE TABLE app.kpi_preparation (
  id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  month        date   NOT NULL CHECK (extract(day FROM month) = 1),
  version      int    NOT NULL CHECK (version >= 1),
  is_current   boolean NOT NULL DEFAULT true,
  plan_month   date   NOT NULL REFERENCES app.kpi_plan(month),
  plan_version int    NOT NULL,
  plan         jsonb  NOT NULL CHECK (jsonb_typeof(plan) = 'object'),
  days_total   int    NOT NULL CHECK (days_total BETWEEN 1 AND 31),
  sr_count     int    NOT NULL DEFAULT 0,
  prepared_at  timestamptz NOT NULL DEFAULT now(),
  prepared_by  bigint REFERENCES app.app_user(id),
  closed_at    timestamptz,
  UNIQUE (month, version)
);
CREATE UNIQUE INDEX kpi_preparation_current ON app.kpi_preparation (month) WHERE is_current;
CREATE INDEX kpi_preparation_plan ON app.kpi_preparation (plan_month);
CREATE INDEX kpi_preparation_by ON app.kpi_preparation (prepared_by);
COMMENT ON TABLE app.kpi_preparation IS 'One row is one monthly preparation of the KPI engine: the version of the decisions and targets a month is calculated with. The latest is current; the earlier ones are kept.
owner: backend:analytics | capture: SERVER | retention: master | pii: none';
COMMENT ON COLUMN app.kpi_preparation.id IS 'Surrogate key.';
COMMENT ON COLUMN app.kpi_preparation.month IS 'The KPI month, as its first day.';
COMMENT ON COLUMN app.kpi_preparation.version IS 'Version of the month, from 1; running the preparation again writes the next one.';
COMMENT ON COLUMN app.kpi_preparation.is_current IS 'True for the version the daily calculation and every reader use.';
COMMENT ON COLUMN app.kpi_preparation.plan_month IS 'The plan the version was made from (app.kpi_plan): the latest engine plan at or before the month.';
COMMENT ON COLUMN app.kpi_preparation.plan_version IS 'The version of that plan when it was read.';
COMMENT ON COLUMN app.kpi_preparation.plan IS 'The plan as it was then (lines, amounts and rules), so a later change of the plan does not alter a prepared month.';
COMMENT ON COLUMN app.kpi_preparation.days_total IS 'Total working days of the month.';
COMMENT ON COLUMN app.kpi_preparation.sr_count IS 'Number of SRs prepared.';
COMMENT ON COLUMN app.kpi_preparation.prepared_at IS 'UTC instant of the run.';
COMMENT ON COLUMN app.kpi_preparation.prepared_by IS 'User who asked for the run (app.app_user id); null for the scheduled job.';
COMMENT ON COLUMN app.kpi_preparation.closed_at IS 'UTC instant the month was finalised and locked; null while it is open.';

CREATE TABLE app.kpi_territory_decision (
  preparation_id bigint NOT NULL REFERENCES app.kpi_preparation(id),
  territory_id   bigint NOT NULL REFERENCES app.territory(id),
  component_key  text   NOT NULL,
  previous_sales bigint NOT NULL,
  amount_mtk     bigint NOT NULL CHECK (amount_mtk >= 0),
  bonus_mtk      bigint NOT NULL CHECK (bonus_mtk BETWEEN 0 AND amount_mtk),
  reason         text   NOT NULL CHECK (reason IN ('eligible', 'not_eligible', 'removed', 'leading', 'halved')),
  PRIMARY KEY (preparation_id, territory_id, component_key)
);
CREATE INDEX kpi_territory_decision_territory ON app.kpi_territory_decision (territory_id);
COMMENT ON TABLE app.kpi_territory_decision IS 'One row is the decision for one brand line of a territory in a KPI month, from the previous month''s sales; it does not change during the month.
owner: backend:analytics | capture: SERVER | retention: master | pii: none';
COMMENT ON COLUMN app.kpi_territory_decision.preparation_id IS 'The preparation (app.kpi_preparation id).';
COMMENT ON COLUMN app.kpi_territory_decision.territory_id IS 'The territory (app.territory id).';
COMMENT ON COLUMN app.kpi_territory_decision.component_key IS 'The line of the plan (component key).';
COMMENT ON COLUMN app.kpi_territory_decision.previous_sales IS 'Sales of the brand in the territory in the previous calendar month, base units.';
COMMENT ON COLUMN app.kpi_territory_decision.amount_mtk IS 'KPI amount per SR in milli-taka, halving and bonus included.';
COMMENT ON COLUMN app.kpi_territory_decision.bonus_mtk IS 'The part of the amount that came from brands that were not eligible.';
COMMENT ON COLUMN app.kpi_territory_decision.reason IS 'eligible, not_eligible (amount 0), removed (not shown), leading, or halved (leading with sales below the limit).';

CREATE TABLE app.kpi_prepared_sr (
  preparation_id  bigint   NOT NULL REFERENCES app.kpi_preparation(id),
  user_id         bigint   NOT NULL REFERENCES app.app_user(id),
  zone_id         bigint   NOT NULL REFERENCES app.zone(id),
  territory_id    bigint   NOT NULL REFERENCES app.territory(id),
  route_ids       bigint[] NOT NULL CHECK (cardinality(route_ids) > 0),
  previous_cpr_bp int,
  PRIMARY KEY (preparation_id, user_id)
);
CREATE INDEX kpi_prepared_sr_user ON app.kpi_prepared_sr (user_id);
CREATE INDEX kpi_prepared_sr_zone ON app.kpi_prepared_sr (zone_id);
CREATE INDEX kpi_prepared_sr_territory ON app.kpi_prepared_sr (territory_id);
COMMENT ON TABLE app.kpi_prepared_sr IS 'One row is one active SR of a preparation with the routes its KPI counts; a later change of assignment needs a new preparation.
owner: backend:analytics | capture: SERVER | retention: master | pii: none';
COMMENT ON COLUMN app.kpi_prepared_sr.preparation_id IS 'The preparation (app.kpi_preparation id).';
COMMENT ON COLUMN app.kpi_prepared_sr.user_id IS 'The SR (app.app_user id).';
COMMENT ON COLUMN app.kpi_prepared_sr.zone_id IS 'The zone that holds most of the SR''s routes (app.zone id).';
COMMENT ON COLUMN app.kpi_prepared_sr.territory_id IS 'The territory of that zone (app.territory id): its decisions apply to the SR.';
COMMENT ON COLUMN app.kpi_prepared_sr.route_ids IS 'The routes the SR holds as primary SR (app.route ids).';
COMMENT ON COLUMN app.kpi_prepared_sr.previous_cpr_bp IS 'CPR of the previous month in basis points; null without call records (then there is no CPR KPI).';

CREATE TABLE app.kpi_sr_result (
  preparation_id   bigint NOT NULL REFERENCES app.kpi_preparation(id),
  user_id          bigint NOT NULL REFERENCES app.app_user(id),
  component_key    text   NOT NULL,
  month            date   NOT NULL,
  target           bigint NOT NULL CHECK (target >= 0),
  amount_mtk       bigint NOT NULL CHECK (amount_mtk >= 0),
  bonus_mtk        bigint NOT NULL CHECK (bonus_mtk >= 0),
  reason           text   NOT NULL CHECK (reason IN ('eligible', 'not_eligible', 'leading', 'halved')),
  actual           bigint NOT NULL DEFAULT 0 CHECK (actual >= 0),
  projection_milli bigint,
  raw_bp           bigint NOT NULL DEFAULT 0,
  printed_bp       bigint NOT NULL DEFAULT 0,
  earned_mtk       bigint NOT NULL DEFAULT 0 CHECK (earned_mtk >= 0),
  status           text   NOT NULL DEFAULT 'not_started',
  through_date     date,
  calculated_at    timestamptz,
  PRIMARY KEY (preparation_id, user_id, component_key)
);
CREATE INDEX kpi_sr_result_user ON app.kpi_sr_result (user_id, month);
COMMENT ON TABLE app.kpi_sr_result IS 'One row is the KPI result of one SR and line in a month under one preparation: the target and amount the preparation gave, and the figures of the last daily calculation. The report, the workbook, the dashboard and the SR app read it.
owner: backend:analytics | capture: SERVER | retention: master | pii: none';
COMMENT ON COLUMN app.kpi_sr_result.preparation_id IS 'The preparation (app.kpi_preparation id).';
COMMENT ON COLUMN app.kpi_sr_result.user_id IS 'The SR (app.app_user id).';
COMMENT ON COLUMN app.kpi_sr_result.component_key IS 'The line of the plan (component key).';
COMMENT ON COLUMN app.kpi_sr_result.month IS 'The KPI month, as its first day.';
COMMENT ON COLUMN app.kpi_sr_result.target IS 'Target of the line: base units, memos, or basis points for the CPR.';
COMMENT ON COLUMN app.kpi_sr_result.amount_mtk IS 'KPI amount at 100 per cent in milli-taka, bonus included.';
COMMENT ON COLUMN app.kpi_sr_result.bonus_mtk IS 'The part of the amount that came from brands that were not eligible.';
COMMENT ON COLUMN app.kpi_sr_result.reason IS 'The territory decision behind the amount: eligible, not_eligible, leading or halved.';
COMMENT ON COLUMN app.kpi_sr_result.actual IS 'Actual to the through date: base units, memos, or basis points for the CPR.';
COMMENT ON COLUMN app.kpi_sr_result.projection_milli IS 'Projection for the whole month in thousandths of the unit; null for the CPR.';
COMMENT ON COLUMN app.kpi_sr_result.raw_bp IS 'Achievement before floor and cap, basis points.';
COMMENT ON COLUMN app.kpi_sr_result.printed_bp IS 'Achievement as shown: adjusted for cigarette and BLM sales, calculated for memo and CPR.';
COMMENT ON COLUMN app.kpi_sr_result.earned_mtk IS 'Payout (PFP) in milli-taka, two decimals of a taka.';
COMMENT ON COLUMN app.kpi_sr_result.status IS 'no_target, not_started, no_amount, below_threshold, earning or capped.';
COMMENT ON COLUMN app.kpi_sr_result.through_date IS 'Last counted Asia/Dhaka date; null before the first calculation.';
COMMENT ON COLUMN app.kpi_sr_result.calculated_at IS 'UTC instant of the last calculation; null before the first.';

CREATE TABLE app.kpi_calculation (
  id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  preparation_id bigint NOT NULL REFERENCES app.kpi_preparation(id),
  through_date   date   NOT NULL,
  days_total     int    NOT NULL,
  days_elapsed   int    NOT NULL CHECK (days_elapsed BETWEEN 0 AND days_total),
  sr_count       int    NOT NULL,
  row_count      int    NOT NULL,
  duration_ms    int    NOT NULL CHECK (duration_ms >= 0),
  finished_at    timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX kpi_calculation_preparation ON app.kpi_calculation (preparation_id, id DESC);
COMMENT ON TABLE app.kpi_calculation IS 'One row is one daily calculation of the KPI engine: what it counted and how long it took.
owner: backend:analytics | capture: SERVER | retention: master | pii: none';
COMMENT ON COLUMN app.kpi_calculation.id IS 'Surrogate key.';
COMMENT ON COLUMN app.kpi_calculation.preparation_id IS 'The preparation it calculated with (app.kpi_preparation id).';
COMMENT ON COLUMN app.kpi_calculation.through_date IS 'Last counted Asia/Dhaka date.';
COMMENT ON COLUMN app.kpi_calculation.days_total IS 'Total working days of the month.';
COMMENT ON COLUMN app.kpi_calculation.days_elapsed IS 'Company days with a sale up to the through date, Fridays left out, never above the total.';
COMMENT ON COLUMN app.kpi_calculation.sr_count IS 'SRs calculated.';
COMMENT ON COLUMN app.kpi_calculation.row_count IS 'Result rows written.';
COMMENT ON COLUMN app.kpi_calculation.duration_ms IS 'Run time in milliseconds.';
COMMENT ON COLUMN app.kpi_calculation.finished_at IS 'UTC instant it finished.';

CREATE TABLE app.kpi_run_request (
  request_uuid   uuid   NOT NULL PRIMARY KEY,
  month          date   NOT NULL CHECK (extract(day FROM month) = 1),
  reason         text   NOT NULL CHECK (length(reason) BETWEEN 10 AND 500),
  requested_by   bigint NOT NULL REFERENCES app.app_user(id),
  requested_at   timestamptz NOT NULL DEFAULT now(),
  outcome        text   CHECK (outcome IN ('done', 'no_plan', 'closed', 'failed')),
  preparation_id bigint REFERENCES app.kpi_preparation(id),
  finished_at    timestamptz,
  CHECK ((outcome IS NULL) = (finished_at IS NULL))
);
CREATE INDEX kpi_run_request_open ON app.kpi_run_request (requested_at) WHERE outcome IS NULL;
CREATE INDEX kpi_run_request_by ON app.kpi_run_request (requested_by);
CREATE INDEX kpi_run_request_preparation ON app.kpi_run_request (preparation_id);
COMMENT ON TABLE app.kpi_run_request IS 'One row is one press of "Run preparation again"; the worker prepares and calculates the month and writes the outcome.
owner: backend:analytics | capture: ONLINE | retention: master | pii: none';
COMMENT ON COLUMN app.kpi_run_request.request_uuid IS 'Client-generated id of the request (idempotency key).';
COMMENT ON COLUMN app.kpi_run_request.month IS 'The KPI month to prepare again, as its first day.';
COMMENT ON COLUMN app.kpi_run_request.reason IS 'Why it is run again, 10 to 500 characters.';
COMMENT ON COLUMN app.kpi_run_request.requested_by IS 'User who asked (app.app_user id).';
COMMENT ON COLUMN app.kpi_run_request.requested_at IS 'When it was asked for (UTC).';
COMMENT ON COLUMN app.kpi_run_request.outcome IS 'done, no_plan (no engine plan for the month), closed (the month is locked) or failed; null while it waits.';
COMMENT ON COLUMN app.kpi_run_request.preparation_id IS 'The preparation the run wrote (app.kpi_preparation id).';
COMMENT ON COLUMN app.kpi_run_request.finished_at IS 'UTC instant the run ended; null while it waits.';

-- A closed month is locked: no result of its preparation is written again, whoever asks.
CREATE FUNCTION app.kpi_result_locked() RETURNS trigger LANGUAGE plpgsql SET search_path = pg_catalog, app AS $$
BEGIN
  IF EXISTS (SELECT 1 FROM app.kpi_preparation p WHERE p.id = NEW.preparation_id AND p.closed_at IS NOT NULL) THEN
    RAISE EXCEPTION 'the KPI month % is closed', NEW.month USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER kpi_sr_result_locked BEFORE INSERT OR UPDATE ON app.kpi_sr_result FOR EACH ROW EXECUTE FUNCTION app.kpi_result_locked();

-- The owner's KPI sheet, effective November 2026, as an engine plan. The brands are found by name, so an account that does not hold all of them yet is left alone; an existing plan
-- of the month is never touched. Answers true when it wrote the plan. The migration calls it once; the tests call it for their own month.
CREATE FUNCTION app.seed_kpi_engine_plan(p_month date) RETURNS boolean LANGUAGE plpgsql SET search_path = pg_catalog, app AS $$
DECLARE
  v_missing int;
BEGIN
  IF EXISTS (SELECT 1 FROM app.kpi_plan WHERE month = p_month) THEN RETURN false; END IF;
  SELECT count(*) INTO v_missing FROM unnest(ARRAY['maxim','avon','aris','marise','black diamond','sunmoon','supreme','esse']) n
   WHERE (SELECT count(*) FROM app.product_node p WHERE p.level = 'brand' AND lower(p.name) = n) <> 1;
  IF v_missing > 0 THEN RETURN false; END IF;
  INSERT INTO app.kpi_plan (month, name, status, threshold_bp, cap_bp, change_reason)
  VALUES (p_month, 'SR KPI ' || to_char(p_month, 'FMMonth YYYY'), 'published', 8950, 12000, 'Owner KPI sheet for SR, CSR and MSR, effective November 2026');
  INSERT INTO app.kpi_plan_component (month, component_key, section, label_en, measure, brand_id, category_code, target_source, threshold_bp, display, display_order)
  SELECT p_month, v.k, v.s, v.l, v.m, (SELECT p.id FROM app.product_node p WHERE p.level = 'brand' AND lower(p.name) = v.b), v.c, v.src, v.th, v.d, v.o
    FROM (VALUES
      ('sales_maxim', 'cig_sales', 'Maxim', 'sales_volume_brand', 'maxim', NULL, 'route_targets', 8950, 'effective', 1),
      ('sales_avon', 'cig_sales', 'Avon', 'sales_volume_brand', 'avon', NULL, 'route_targets', 8950, 'effective', 2),
      ('sales_aris', 'cig_sales', 'ARIS', 'sales_volume_brand', 'aris', NULL, 'route_targets', 8950, 'effective', 3),
      ('sales_marise', 'cig_sales', 'Marise', 'sales_volume_brand', 'marise', NULL, 'route_targets', 8950, 'effective', 4),
      ('sales_black_diamond', 'cig_sales', 'Black Diamond', 'sales_volume_brand', 'black diamond', NULL, 'route_targets', 8950, 'effective', 5),
      ('sales_sunmoon', 'cig_sales', 'Sunmoon', 'sales_volume_brand', 'sunmoon', NULL, 'route_targets', 8950, 'effective', 6),
      ('sales_supreme', 'cig_sales', 'Supreme', 'sales_volume_brand', 'supreme', NULL, 'route_targets', 8950, 'effective', 7),
      ('sales_esse', 'cig_sales', 'ESSE', 'sales_volume_brand', 'esse', NULL, 'route_targets', 8950, 'effective', 8),
      ('memo_maxim', 'cig_memo', 'Maxim', 'memo_count_brand', 'maxim', NULL, 'route_kpi_upload', 9000, 'raw', 1),
      ('memo_avon', 'cig_memo', 'Avon', 'memo_count_brand', 'avon', NULL, 'route_kpi_upload', 9000, 'raw', 2),
      ('memo_aris', 'cig_memo', 'ARIS', 'memo_count_brand', 'aris', NULL, 'route_kpi_upload', 9000, 'raw', 3),
      ('memo_marise', 'cig_memo', 'Marise', 'memo_count_brand', 'marise', NULL, 'route_kpi_upload', 9000, 'raw', 4),
      ('memo_black_diamond', 'cig_memo', 'Black Diamond', 'memo_count_brand', 'black diamond', NULL, 'route_kpi_upload', 9000, 'raw', 5),
      ('bidi', 'blm', 'Bidi', 'sales_volume_category', NULL, 'bidi', 'route_targets', 8950, 'effective', 1),
      ('lighter', 'blm', 'Lighter', 'sales_volume_category', NULL, 'lighter', 'route_targets', 8950, 'effective', 2),
      ('match', 'blm', 'Match', 'sales_volume_category', NULL, 'match', 'route_targets', 8950, 'effective', 3),
      ('cpr', 'cpr', 'CPR', 'cpr', NULL, NULL, 'route_kpi_upload', 9000, 'raw', 1)
    ) AS v(k, s, l, m, b, c, src, th, d, o);
  INSERT INTO app.kpi_plan_amount (month, component_key, scope_type, scope_id, amount_mtk)
  SELECT p_month, v.k, 'default', 0, v.a
    FROM (VALUES
      ('sales_maxim', 1150000), ('sales_avon', 300000), ('sales_aris', 300000), ('sales_marise', 500000), ('sales_black_diamond', 500000), ('sales_sunmoon', 150000), ('sales_supreme', 150000), ('sales_esse', 0),
      ('memo_maxim', 1100000), ('memo_avon', 350000), ('memo_aris', 350000), ('memo_marise', 600000), ('memo_black_diamond', 600000),
      ('bidi', 300000), ('lighter', 150000), ('match', 150000), ('cpr', 600000)
    ) AS v(k, a);
  INSERT INTO app.kpi_plan_engine (month, rules) VALUES (p_month, jsonb_build_object(
    'working_days', NULL,
    'leading_pair', jsonb_build_array('sales_marise', 'sales_black_diamond'), 'leading_halve_below', 500000,
    'kept_pair', jsonb_build_array('sales_sunmoon', 'sales_supreme'),
    'min_sales', jsonb_build_array(
      jsonb_build_object('component_key', 'sales_maxim', 'min_sales', 1), jsonb_build_object('component_key', 'sales_esse', 'min_sales', 1),
      jsonb_build_object('component_key', 'sales_avon', 'min_sales', 30000), jsonb_build_object('component_key', 'sales_aris', 'min_sales', 20000)),
    'memo_pair', jsonb_build_array('memo_black_diamond', 'memo_marise'),
    'cpr', jsonb_build_object('floor_bp', 5000, 'raise_bp', 1000, 'keep_above_bp', 8000, 'cap_bp', 9000)));
  RETURN true;
END $$;
REVOKE EXECUTE ON FUNCTION app.seed_kpi_engine_plan(date) FROM PUBLIC;
SELECT app.seed_kpi_engine_plan(DATE '2026-11-01');

INSERT INTO app.cfg_key (key, area, kind, value_type, default_value, bounds, bounds_rule, scope_levels, risk_class, risk_rule, effect, delivery, requires_ack, future_dated_only, editor_permission, description_en) VALUES
  ('cfg.kpi.engine_hour', 'kpi', 'S', 'int', '2'::jsonb, '{"min": 0, "max": 23}'::jsonb, NULL, ARRAY['global']::text[], 1, NULL, 'B', 'server', false, false, 'cfg.edit.programme',
   'Hour of the Dhaka day from which the KPI engine calculates the month up to yesterday (once a day).')
ON CONFLICT (key) DO NOTHING;

-- The engine runs in the worker. The API reads its tables and writes only the plan rules and the run requests.
INSERT INTO app.db_role_grant (role, schema_name, object, privileges, note) VALUES
  ('api_rw', 'app', 'kpi_plan_engine', 'DELETE', 'V0426: a KPI plan is saved as a whole; its rules row is replaced (history in audit_log)'),
  ('worker_rw', 'app', 'kpi_preparation', 'INSERT, UPDATE', 'V0426: the KPI engine prepares and closes a month'),
  ('worker_rw', 'app', 'kpi_territory_decision', 'INSERT', 'V0426: the KPI engine stores its territory decisions'),
  ('worker_rw', 'app', 'kpi_prepared_sr', 'INSERT', 'V0426: the KPI engine stores the SRs of a preparation'),
  ('worker_rw', 'app', 'kpi_sr_result', 'INSERT, UPDATE', 'V0426: the KPI engine stores the result of every SR and line'),
  ('worker_rw', 'app', 'kpi_calculation', 'INSERT', 'V0426: the KPI engine logs every calculation'),
  ('worker_rw', 'app', 'kpi_run_request', 'UPDATE', 'V0426: the KPI engine answers a run request');
UPDATE app.db_role_grant SET except_tables = except_tables || ARRAY['kpi_preparation', 'kpi_territory_decision', 'kpi_prepared_sr', 'kpi_sr_result', 'kpi_calculation', 'kpi_run_request']
 WHERE role = 'api_rw' AND schema_name = 'app' AND object = '*/update';

SELECT app.apply_db_role_grants();
