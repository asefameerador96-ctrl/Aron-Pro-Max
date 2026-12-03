-- V0299 target portal configuration (lane target-portal, D-TARGET-PORTAL-03).
-- 1. cfg.target.entry_roles: who may enter targets besides SUPERADMIN (default ADMIN = today's behaviour). A TSO, DMO or WM named here writes only
--    inside their own reach (checked per line on the server, again when a request is applied).
-- 2. cfg.target.upload_max_rows: the default becomes 20000 (the cap the upload code and app.route_target_batch.row_count always had) so that wiring the
--    key changes nothing until an owner lowers it; the bound stays 100..50000 and the code never exceeds 20000 (the batch table's CHECK).
--    Plain default change in the registry; stored values and overrides are untouched.
SET lock_timeout = '5s';

INSERT INTO app.cfg_key (key, area, kind, value_type, default_value, bounds, bounds_rule, scope_levels, risk_class, risk_rule, effect, delivery, requires_ack, future_dated_only, editor_permission, description_en) VALUES
  ('cfg.target.entry_roles', 'target', 'S', 'list', '["ADMIN"]'::jsonb, '{}'::jsonb, 'subset of roles', ARRAY['global']::text[], 2, NULL, 'S', 'server', false, false, 'cfg.edit.programme',
   'Portal roles that may enter route, KPI, supervisor and zone targets besides SUPERADMIN (default ADMIN). TSO, DMO and WM write only inside their own reach.')
ON CONFLICT (key) DO NOTHING;

UPDATE app.cfg_key SET default_value = '20000'::jsonb WHERE key = 'cfg.target.upload_max_rows' AND default_value = '12000'::jsonb;
