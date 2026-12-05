-- V0403 (lane reports-parity-2; D-REPORTS-PARITY-01..03): report settings and role-scoped export limits.
--  1. Five keys of the report area. The defaults are the current portal's behaviour (SR flag at 14 or more calendar days, Fridays counted; the old Geo Fencing
--     daily % beside the new one; subtotal rows in the STD Memo Excel file), each editable as a normal scheduled, approved configuration change.
--  2. The personal-data export limit may be raised up to 2,000,000 rows (one national month of By Outlet is about 610,000 rows); the default stays 5000.
--  3. Role values: the head-office roles get the national monthly files, the field managers a budget of their own area. A value an administrator already set is kept.
SET lock_timeout = '5s';

INSERT INTO app.cfg_key (key, area, kind, value_type, default_value, bounds, bounds_rule, scope_levels, risk_class, risk_rule, effect, delivery, requires_ack, future_dated_only, restrictive_dir, editor_permission, description_en) VALUES
  ('cfg.report.air_flag_rule', 'report', 'S', 'enum', '"min_days"'::jsonb, '{"enum": ["min_days", "share_of_days"]}'::jsonb, NULL, ARRAY['global']::text[], 2, NULL, 'B', 'server', false, false, 'none', 'cfg.edit.ops',
   'SR Efficiency (AIR): when an SR is flagged for late first call, short average call or calls outside the geo-fence. min_days: on at least cfg.report.air_flag_min_days days of the period; share_of_days: on more than half of the days worked.'),
  ('cfg.report.air_flag_min_days', 'report', 'S', 'int', '14'::jsonb, '{"min": 1, "max": 31}'::jsonb, NULL, ARRAY['global']::text[], 2, NULL, 'B', 'server', false, false, 'none', 'cfg.edit.ops',
   'SR Efficiency (AIR): the number of days of the period on which an issue must have happened for the SR to be flagged (rule min_days).'),
  ('cfg.report.air_working_days_only', 'report', 'S', 'bool', 'false'::jsonb, '{}'::jsonb, NULL, ARRAY['global']::text[], 2, NULL, 'B', 'server', false, false, 'none', 'cfg.edit.ops',
   'SR Efficiency (AIR): when true, days that are not working days (Fridays, holidays) are left out of every sheet; when false they count, as in the previous system.'),
  ('cfg.report.geo_progression_layout', 'report', 'S', 'enum', '"both"'::jsonb, '{"enum": ["vendor", "both", "new"]}'::jsonb, NULL, ARRAY['global']::text[], 1, NULL, 'B', 'server', false, false, 'none', 'cfg.edit.ops',
   'Geo Fencing Progression columns. vendor: Total Outlets, Covered and Cover % (covered / total outlets) per day; both: those three, then Scheduled Outlets and Scheduled Cover %; new: the scheduled-basis layout only.'),
  ('cfg.report.std_memo_subtotals', 'report', 'S', 'bool', 'true'::jsonb, '{}'::jsonb, NULL, ARRAY['global']::text[], 1, NULL, 'B', 'server', false, false, 'none', 'cfg.edit.ops',
   'STD Memo Report: write zone, territory, division, wing and grand total rows into the Excel file.')
ON CONFLICT (key) DO NOTHING;

UPDATE app.cfg_key SET bounds = '{"min": 100, "max": 2000000}'::jsonb, updated_at = now() WHERE key = 'cfg.pii.export_rows_per_day';

INSERT INTO app.cfg_version (config_version, kind, committed_by, summary, max_risk_class)
SELECT (SELECT coalesce(max(config_version), 0) + 1 FROM app.cfg_version), 'change', id,
       'V0403: export limits by role (national monthly report files for the head-office roles)', 2
  FROM app.app_user WHERE username = 'aron.system';

INSERT INTO app.cfg_value (key, scope_type, scope_id, value, effective_from, config_version, created_by, reason)
SELECT x.key, 'role', r.ordinal, to_jsonb(x.val), '2026-01-01T00:00:00Z',
       (SELECT max(config_version) FROM app.cfg_version), u.id, 'V0403: export limit of the role (D-REPORTS-PARITY-01)'
  FROM (VALUES
          ('cfg.ops.report_export_max_rows', 'NATIONAL', 1000000), ('cfg.ops.report_export_max_rows', 'ANALYST', 1000000),
          ('cfg.ops.report_export_max_rows', 'ADMIN', 1000000), ('cfg.ops.report_export_max_rows', 'SUPERADMIN', 1000000),
          ('cfg.pii.export_rows_per_day', 'NATIONAL', 2000000), ('cfg.pii.export_rows_per_day', 'ANALYST', 2000000),
          ('cfg.pii.export_rows_per_day', 'ADMIN', 2000000), ('cfg.pii.export_rows_per_day', 'SUPERADMIN', 2000000),
          ('cfg.pii.export_rows_per_day', 'WM', 400000), ('cfg.pii.export_rows_per_day', 'DMO', 100000), ('cfg.pii.export_rows_per_day', 'TSO', 20000)
       ) AS x(key, role, val)
  JOIN app.role_def r ON r.role = x.role
  JOIN app.app_user u ON u.username = 'aron.system'
 WHERE NOT EXISTS (SELECT 1 FROM app.cfg_value v WHERE v.key = x.key AND v.scope_type = 'role' AND v.scope_id = r.ordinal);
