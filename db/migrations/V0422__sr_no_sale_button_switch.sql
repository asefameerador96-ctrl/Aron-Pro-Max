-- V0422 (lane sr-parity): SR-only switch for the extra "No sale" button on the Sale flow. The current vendor flow has none: a call with
-- nothing sold is a zero sale with four reasons (Stock Available, Outlet Closed during visit, Absence of owner, Insufficient Cash). Default OFF; code kept.
SET lock_timeout = '5s';

INSERT INTO app.cfg_key (key, area, kind, value_type, default_value, bounds, bounds_rule, scope_levels, risk_class, risk_rule, effect, delivery, requires_ack, future_dated_only, restrictive_dir, editor_permission, description_en) VALUES
  ('cfg.sr.no_sale_button_enabled', 'app', 'S', 'bool', 'false'::jsonb, '{}'::jsonb, NULL, ARRAY['global', 'role', 'user']::text[], 1, NULL, 'B', 'device', false, false, 'none', 'cfg.edit.ops',
   'SR app: show the extra No sale button (five reasons) on the Sale flow. Off by default: the current vendor app records a call with nothing sold as a zero sale with four reasons.')
ON CONFLICT (key) DO NOTHING;
