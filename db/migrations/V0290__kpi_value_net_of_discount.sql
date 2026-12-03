-- V0290: the switch of value net of offer discount (lane money-offers-programmes, D-MONEY-05, rows 45 and 58 of the Apsis gap list).
-- cfg.kpi.value_net_of_discount (bool, default false, global, admin portal settings): when ON, the VALUE of the programme and KPI figures is what the SR's device showed at the sale, the line's gross
-- LESS the offers priced on that line (a memo-level offer belongs to no line and is left out); OFF (the default) every figure is byte-identical to before. The bundle carries the key (delivery both),
-- so the phone mirrors it only when the bundle says it is on. Plain INSERT ... ON CONFLICT DO NOTHING: nothing here can raise on existing data.
SET lock_timeout = '5s';

INSERT INTO app.cfg_key (key, area, kind, value_type, default_value, bounds, bounds_rule, scope_levels, risk_class, risk_rule, effect, delivery, requires_ack, future_dated_only, editor_permission, description_en) VALUES
  ('cfg.kpi.value_net_of_discount', 'kpi', 'S', 'bool', 'false'::jsonb, '{}'::jsonb, NULL, ARRAY['global']::text[], 2, NULL, 'B', 'both', false, false, 'cfg.edit.programme',
   'Value achieved in programme and KPI figures net of the offer discount on the line (what the SR device showed at the sale) instead of the gross. Off = gross, as before. A memo-level offer is left out of the line figures.')
ON CONFLICT (key) DO NOTHING;
