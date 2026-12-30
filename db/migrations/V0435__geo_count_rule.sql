-- V0435 (lane portal-parity; D-GEO-COUNT-01): which calls the Geo Fencing Progression and By Outlet Geo Capture reports count as captured is a setting.
-- Checked on September 2026: the previous system counts every completed call with a position (736,073 of 738,279 shops equal), not only those inside the radius (709,381).
SET lock_timeout = '5s';

INSERT INTO app.cfg_key (key, area, kind, value_type, default_value, bounds, bounds_rule, scope_levels, risk_class, risk_rule, effect, delivery, requires_ack, future_dated_only, restrictive_dir, editor_permission, description_en) VALUES
  ('cfg.report.geo_count_rule', 'report', 'S', 'enum', '"any_location"'::jsonb, '{"enum": ["any_location", "in_radius"]}'::jsonb, NULL, ARRAY['global']::text[], 1, NULL, 'B', 'server', false, false, 'none', 'cfg.edit.ops',
   'Geo Fencing Progression and By Outlet Geo Capture: any_location counts every completed call with a real position, as the previous system does; in_radius counts only calls inside the radius of the shop.')
ON CONFLICT (key) DO NOTHING;
