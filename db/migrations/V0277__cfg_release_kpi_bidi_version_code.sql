-- V0277 The gate for the bidi row of the SR KPI categories (D-VENDOR-KPI-FOLLOW-19).
-- An SR build before D-VENDOR-KPI-FOLLOW-16 shows every KPI category that is not match as a lighter row, so a bidi row (sticks) would read as lighter pieces.
-- Until this key names the first SR build that carries the bidi row (> 0), the bundle and its delta leave the bidi entry out of every route's kpi.categories.
SET lock_timeout = '5s';

INSERT INTO app.cfg_key (key, area, kind, value_type, default_value, bounds, bounds_rule, scope_levels, risk_class, risk_rule, effect, delivery, requires_ack, future_dated_only, restrictive_dir, editor_permission, description_en) VALUES
  ('cfg.release.kpi_bidi_version_code', 'release', 'S', 'int', '0'::jsonb, '{"min": 0, "max": 2000000000}'::jsonb, NULL, ARRAY['global']::text[], 3, NULL, 'S', 'server', false, false, 'none', 'cfg.edit.release',
   'First SR app version code whose KPI Dashboard and Brand-wise KPI know a bidi category row. 0 = none yet: the bundle leaves the bidi row out of kpi.categories for every build. Set it to the version code of the first SR release that contains D-VENDOR-KPI-FOLLOW-16.')
ON CONFLICT (key) DO NOTHING;
