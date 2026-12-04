-- V0371 settings of lane promo-engine-2 (D-PROMO2-08). Forward-only; two registry rows, no value rows.
--   cfg.promo.engine2_enabled   the kill switch: off = no ladder offer is served to the phones (older offer types are not affected). Default on.
--   cfg.promo.offer_activation  who may activate an offer: superadmin (as before this lane) or checker (any second user with write on the discounts module who did
--                               not make the last change; the maker is never the checker). Default superadmin.
SET lock_timeout = '5s';

INSERT INTO app.cfg_key (key, area, kind, value_type, default_value, bounds, bounds_rule, scope_levels, risk_class, risk_rule, effect, delivery, requires_ack, future_dated_only, editor_permission, description_en)
VALUES ('cfg.promo.engine2_enabled', 'promo', 'S', 'bool', 'true'::jsonb, '{}'::jsonb, NULL, ARRAY['global']::text[], 2, NULL, 'B', 'server', false, false, 'cfg.edit.programme',
        'Ladder promotions (tiers, gifts, prizes) are served to the phones. Off: no ladder offer is served; the older offer types are not affected.')
ON CONFLICT (key) DO NOTHING;
INSERT INTO app.cfg_key (key, area, kind, value_type, default_value, bounds, bounds_rule, scope_levels, risk_class, risk_rule, effect, delivery, requires_ack, future_dated_only, editor_permission, description_en)
VALUES ('cfg.promo.offer_activation', 'promo', 'S', 'enum', '"superadmin"'::jsonb, '{"enum": ["superadmin", "checker"]}'::jsonb, NULL, ARRAY['global']::text[], 2, NULL, 'B', 'server', false, false, 'cfg.edit.programme',
        'Who may activate an offer: superadmin (only the Super Admin) or checker (a second user with write on the discounts module who did not make the last change).')
ON CONFLICT (key) DO NOTHING;

SELECT app.apply_db_role_grants();
