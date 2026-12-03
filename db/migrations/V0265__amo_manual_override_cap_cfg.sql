-- V0265 (lane amo-app; D-AMO-OVERRIDE-CAP-01, D-OWNER-FOLLOW-APSIS-01): registers cfg.amo.manual_override_max_per_day so the admin GUI can change
-- the AMO's daily Manual Override limit (rule 4: every setting in the GUI). The phone has read this key since D-AMO-CALLS-02 and falls back to 10
-- when the registry lacks it; the default here is the same 10, so nothing changes until an admin edits it. The vendor states no daily limit (MQ-14
-- stays an owner question). The range is the one the phone accepts (0..100).
SET lock_timeout = '5s';

INSERT INTO app.cfg_key (key, area, kind, value_type, default_value, bounds, bounds_rule, scope_levels, risk_class, risk_rule, effect, delivery, requires_ack, future_dated_only, restrictive_dir, editor_permission, description_en) VALUES
  ('cfg.amo.manual_override_max_per_day', 'amo', 'S', 'int', '10'::jsonb, '{"min": 0, "max": 100}'::jsonb, NULL, ARRAY['global', 'territory', 'zone']::text[], 1, NULL, 'B', 'device', false, false, 'none', 'cfg.edit.field',
   'How many Manual Overrides (Control Call, Joint Call and force sales on the Sales path) one AMO may make in a Dhaka day. 0 blocks them. The phone checks it offline and fails closed.')
ON CONFLICT (key) DO NOTHING;
