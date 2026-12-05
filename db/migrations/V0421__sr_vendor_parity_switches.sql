-- V0421 (lane sr-parity): two SR-only switches for steps the current vendor SR flow does not have. Both default OFF; the code stays.
--  cfg.sr.skip_shop_enabled: the "Skip a shop" control on the Sale page (the vendor records a shop with no sale as a zero sale instead).
--  cfg.sr.location_notice_enabled: the one-time location notice screen after the first login (the vendor goes login, permissions, home).
SET lock_timeout = '5s';

INSERT INTO app.cfg_key (key, area, kind, value_type, default_value, bounds, bounds_rule, scope_levels, risk_class, risk_rule, effect, delivery, requires_ack, future_dated_only, restrictive_dir, editor_permission, description_en) VALUES
  ('cfg.sr.skip_shop_enabled', 'app', 'S', 'bool', 'false'::jsonb, '{}'::jsonb, NULL, ARRAY['global', 'role', 'user']::text[], 1, NULL, 'B', 'device', false, false, 'none', 'cfg.edit.ops',
   'SR app: show the Skip a shop control on the Sale page. Off by default: the current vendor app has none (a shop with no sale is a zero sale with a reason).'),
  ('cfg.sr.location_notice_enabled', 'app', 'S', 'bool', 'false'::jsonb, '{}'::jsonb, NULL, ARRAY['global', 'role', 'user']::text[], 2, NULL, 'B', 'device', false, false, 'none', 'cfg.edit.security',
   'SR app: show the employee-location notice after the first login. Off by default: the current vendor app has no such screen. AMO and TSO are not affected.')
ON CONFLICT (key) DO NOTHING;
