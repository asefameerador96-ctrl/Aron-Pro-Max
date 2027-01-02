-- V0439 (lane portal-parity; D-REPORTS-SRAIR-08): in which territories the SR Efficiency report counts memos without bidi, lighter or match is a setting.
-- The previous system fills the figure in a fixed set of territories only. The set is entered on the settings page; an empty list counts every territory.
SET lock_timeout = '5s';

INSERT INTO app.cfg_key (key, area, kind, value_type, default_value, bounds, bounds_rule, scope_levels, risk_class, risk_rule, effect, delivery, requires_ack, future_dated_only, restrictive_dir, editor_permission, description_en) VALUES
  ('cfg.report.no_blm_rule', 'report', 'S', 'enum', '"listed_territories"'::jsonb, '{"enum": ["listed_territories", "all_territories"]}'::jsonb, NULL, ARRAY['global']::text[], 1, NULL, 'B', 'server', false, false, 'none', 'cfg.edit.ops',
   'SR Efficiency (AIR), Memo With No BLM: listed_territories counts it only in the territories of cfg.report.no_blm_territories, as the previous system does; all_territories counts it everywhere.'),
  ('cfg.report.no_blm_territories', 'report', 'S', 'list', '[]'::jsonb, '{"max_items": 1000}'::jsonb, 'territory codes', ARRAY['global']::text[], 1, NULL, 'B', 'server', false, false, 'none', 'cfg.edit.ops',
   'SR Efficiency (AIR): the codes of the territories where Memo With No BLM counts when cfg.report.no_blm_rule is listed_territories, separated by commas. An empty list counts every territory.')
ON CONFLICT (key) DO NOTHING;
