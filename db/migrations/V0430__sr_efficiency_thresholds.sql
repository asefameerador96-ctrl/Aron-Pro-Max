-- V0430 (lane portal-parity; D-REPORTS-SRAIR-CONFIG-01): the cut-offs and grade bands of the SR Efficiency report become settings an administrator can change.
-- The defaults are the values the report has used so far (first call 10:00, average call 3 minutes, 10 calls outside the geo-fence, grade A to 20 %, B to 40 %).
SET lock_timeout = '5s';

INSERT INTO app.cfg_key (key, area, kind, value_type, default_value, bounds, bounds_rule, scope_levels, risk_class, risk_rule, effect, delivery, requires_ack, future_dated_only, restrictive_dir, editor_permission, description_en) VALUES
  ('cfg.report.air_first_call_cutoff', 'report', 'S', 'time', '"10:00"'::jsonb, '{}'::jsonb, '06:00..16:00', ARRAY['global']::text[], 2, NULL, 'B', 'server', false, false, 'none', 'cfg.edit.ops',
   'SR Efficiency (AIR): a first call later than this time of the day (Dhaka) counts as a late first call.'),
  ('cfg.report.air_short_call_seconds', 'report', 'S', 'int', '180'::jsonb, '{"min": 10, "max": 1800}'::jsonb, NULL, ARRAY['global']::text[], 2, NULL, 'B', 'server', false, false, 'none', 'cfg.edit.ops',
   'SR Efficiency (AIR): a day whose average call is shorter than this many seconds counts as a day of short calls.'),
  ('cfg.report.air_outside_geo_calls', 'report', 'S', 'int', '10'::jsonb, '{"min": 0, "max": 200}'::jsonb, NULL, ARRAY['global']::text[], 2, NULL, 'B', 'server', false, false, 'none', 'cfg.edit.ops',
   'SR Efficiency (AIR): a day with more than this many calls outside the geo-fence counts as an outside-geo day.'),
  ('cfg.report.air_grade_a_max_pct', 'report', 'S', 'int', '20'::jsonb, '{"min": 0, "max": 100}'::jsonb, NULL, ARRAY['global']::text[], 2, NULL, 'B', 'server', false, false, 'none', 'cfg.edit.ops',
   'SR Efficiency (AIR): grade A up to this AIR percentage.'),
  ('cfg.report.air_grade_b_max_pct', 'report', 'S', 'int', '40'::jsonb, '{"min": 0, "max": 100}'::jsonb, NULL, ARRAY['global']::text[], 2, NULL, 'B', 'server', false, false, 'none', 'cfg.edit.ops',
   'SR Efficiency (AIR): grade B up to this AIR percentage, grade C above it. Never lower than the grade A limit.')
ON CONFLICT (key) DO NOTHING;
