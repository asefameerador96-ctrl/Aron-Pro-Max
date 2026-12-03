-- V0321 (lane programme-rules; D-PROGRAMME-RULES-01, D-OWNER-CONFIG-PORTALS-01): the Match Box Lifting Star ladder limits become settings.
-- Until now the server read at most 6 slabs (slab1..6_*) and 4 status lines (status1..4_*) of a superstar programme by literal key (SrStar). These two keys
-- hold those limits. The defaults are the old constants (6 and 4), so nothing changes until an administrator edits them (which is a scheduled, approved
-- configuration change like any other cfg key). The slab and status VALUES stay what they were: versioned programme rules, edited in the portal.
SET lock_timeout = '5s';

INSERT INTO app.cfg_key (key, area, kind, value_type, default_value, bounds, bounds_rule, scope_levels, risk_class, risk_rule, effect, delivery, requires_ack, future_dated_only, restrictive_dir, editor_permission, description_en) VALUES
  ('cfg.programme.star_max_slabs', 'loyalty', 'S', 'int', '6'::jsonb, '{"min": 1, "max": 30}'::jsonb, NULL, ARRAY['global']::text[], 2, NULL, 'B', 'server', false, false, 'none', 'cfg.edit.programme',
   'How many payout slabs (slab1_* to slabN_*) of a Match Box Lifting Star programme the server reads. The six registered slabs stay the default; a higher number reads further slabs when the programme defines them.'),
  ('cfg.programme.star_max_status_bands', 'loyalty', 'S', 'int', '4'::jsonb, '{"min": 1, "max": 12}'::jsonb, NULL, ARRAY['global']::text[], 1, NULL, 'B', 'server', false, false, 'none', 'cfg.edit.programme',
   'How many status lines (status1_* to statusN_*) of a Match Box Lifting Star programme the server reads. The four registered lines stay the default.')
ON CONFLICT (key) DO NOTHING;
