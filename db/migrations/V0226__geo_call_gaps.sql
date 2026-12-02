-- V0226: geo and call gaps (lane geo-call-gaps, D-GEOCALL-01..04; contract 1.37.0).
-- 1. cfg.geo.force_sale_max_distance_m: the outer limit of a force sale (the vendor's per-outlet `override_allowed_distance`, default 1000, metres INFERRED
--    from the name). Resolved per outlet through the usual scope chain (an outlet-level row is the per-outlet value), default 1000 at global.
-- 2. cfg.geo.provisional_base_on_first_capture: an outlet with NO base point takes the first good capture as a PROVISIONAL base at once (default ON for the pilot).
-- 3. A force sale beyond the limit is held by the server as `force_sale_too_far` (a quarantine code, like the other holds).
-- 4. The server flag `flag_provisional_base` on the location request that carried the capture (the AMO sees it in the portal queue and verifies it).
-- Plain INSERT ... ON CONFLICT DO NOTHING for the keys; the two widening CHECKs are NOT VALID here and validated by V0227 (squawk rule).
SET lock_timeout = '5s';

INSERT INTO app.cfg_key (key, area, kind, value_type, default_value, bounds, bounds_rule, scope_levels, risk_class, risk_rule, effect, delivery, requires_ack, future_dated_only, editor_permission, description_en) VALUES
  ('cfg.geo.force_sale_max_distance_m', 'geo', 'S', 'int', '1000'::jsonb, '{"min": 100, "max": 50000}'::jsonb, NULL,
   ARRAY['global', 'wing', 'division', 'territory', 'geo_class', 'zone', 'route', 'outlet']::text[], 2, NULL, 'B', 'server', false, false, 'cfg.edit.security',
   'Outer limit of a force sale in metres (default 1000): beyond this distance from the outlet a force sale is refused on the phone and a force sale record that carries it is held for review. Set it on one outlet to give that outlet its own limit. The mock and accuracy rules are not changed by it.'),
  ('cfg.geo.provisional_base_on_first_capture', 'geo', 'S', 'bool', 'true'::jsonb, '{}'::jsonb, NULL,
   ARRAY['global']::text[], 2, NULL, 'B', 'server', false, false, 'cfg.edit.security',
   'When ON (default for the pilot), an outlet with no base point takes the SR''s first good location capture (accuracy and mock checks passed, no hard spoofing signal) as a provisional base at once, flagged for AMO verification, so later calls are geo-validated against it. A provisional point never replaces an approved one.')
ON CONFLICT (key) DO NOTHING;

ALTER TABLE app.sync_quarantine DROP CONSTRAINT sync_quarantine_code_check;
ALTER TABLE app.sync_quarantine ADD CONSTRAINT sync_quarantine_code_check CHECK (code IN (
  'arithmetic_mismatch', 'memo_no_duplicate', 'content_duplicate', 'checkout_too_early', 'payload_conflict',
  'business_date_out_of_window', 'scope_out_of_reach', 'no_assignment_on_date', 'device_integrity_failed',
  'device_not_enrolled', 'user_disabled', 'device_revoked', 'app_version_blocked', 'after_month_close',
  'programme_inactive', 'after_final_submit', 'force_sale_too_far')) NOT VALID;

ALTER TABLE app.outlet_request_event DROP CONSTRAINT IF EXISTS outlet_request_event_event_check;
ALTER TABLE app.outlet_request_event ADD CONSTRAINT outlet_request_event_event_check
  CHECK (event IN ('created','verified','discarded','approved','rejected','lapsed','flag_cluster_dropped','flag_possible_duplicate','flag_provisional_base')) NOT VALID;
