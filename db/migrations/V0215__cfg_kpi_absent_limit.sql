-- V0215: the KPI absence limit (lane kpi-absence, D-KPI-ABSENCE-01; SR manual screen 60, docs/requests/sr-kpi-absence-count.md).
-- cfg.target.kpi_absent_limit_days: an SR absent MORE than this many working days of the Dhaka month is not considered for that month's KPI bonus.
-- Default 2 = the manual's warning text ("absent more than 2 days in a month"). Global, editable in the admin portal settings (area target).
-- The bundle's `kpi.absent_limit_days` carries it, `kpi.absent_days` the SR's count (SrKpiAbsence). Plain INSERT ... ON CONFLICT DO NOTHING: nothing here can raise on existing data.
SET lock_timeout = '5s';

INSERT INTO app.cfg_key (key, area, kind, value_type, default_value, bounds, bounds_rule, scope_levels, risk_class, risk_rule, effect, delivery, requires_ack, future_dated_only, editor_permission, description_en) VALUES
  ('cfg.target.kpi_absent_limit_days', 'target', 'S', 'int', '2'::jsonb, '{"min": 0, "max": 31}'::jsonb, NULL, ARRAY['global']::text[], 1, NULL, 'B', 'server', false, false, 'cfg.edit.ops',
   'Working days of a month an SR may be absent before the month is not considered for the KPI bonus (SR manual screen 60: 2). Shown on the SR KPI dashboard warning.')
ON CONFLICT (key) DO NOTHING;
