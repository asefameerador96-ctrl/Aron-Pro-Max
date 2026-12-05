-- V0417 (lane national-tracking; D-NATTRACK-04): the colour cut-offs of the Performance Leaderboard bars.
-- The portal capture of 2026-12-05 shows green from 100 %, blue from 80 %, amber at about 60 to 80 % and red below about 60 % (values seen: 83.6 blue,
-- 64.9 amber, 53.9 red; the exact cut-offs between 54 and 65 and between 65 and 84 were not observed). 60 and 80 are INFERRED, so they are settings.
SET lock_timeout = '5s';

INSERT INTO app.cfg_key (key, area, kind, value_type, default_value, bounds, bounds_rule, scope_levels, risk_class, risk_rule, effect, delivery, requires_ack, future_dated_only, restrictive_dir, editor_permission, description_en) VALUES
  ('cfg.leaderboard.bar_amber_from', 'report', 'S', 'int', '60'::jsonb, '{"min": 1, "max": 99}'::jsonb, NULL, ARRAY['global']::text[], 1, NULL, 'B', 'server', false, false, 'none', 'cfg.edit.ops',
   'Performance Leaderboard: a bar below this achievement percent is red; from it up to the next cut-off it is amber. Inferred from the current portal (60), to be confirmed.'),
  ('cfg.leaderboard.bar_blue_from', 'report', 'S', 'int', '80'::jsonb, '{"min": 1, "max": 99}'::jsonb, NULL, ARRAY['global']::text[], 1, NULL, 'B', 'server', false, false, 'none', 'cfg.edit.ops',
   'Performance Leaderboard: a bar from this achievement percent up to 100 is blue, below it amber; 100 and over is green. Inferred from the current portal (80), to be confirmed.')
ON CONFLICT (key) DO NOTHING;
