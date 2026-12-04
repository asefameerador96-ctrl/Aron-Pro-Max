-- V0331 the change log of the target portal knows the kind 'level_target' (lane target-portal-2, D-TARGET-PORTAL-10).
-- A wing, division, territory or zone target written by PUT /v1/admin/targets logs one line per SKU or brand line with this kind. The CHECK is replaced
-- NOT VALID (squawk rule) and validated by V0332; every existing row has one of the old kinds, so it passes.
SET lock_timeout = '5s';

ALTER TABLE app.target_change_log DROP CONSTRAINT target_change_log_kind_check;
ALTER TABLE app.target_change_log ADD CONSTRAINT target_change_log_kind_check CHECK (kind IN ('route_volume', 'route_kpi_brand', 'route_kpi_month', 'route_programme', 'campaign_outlet', 'campaign_outlet_sku', 'supervisor_call', 'sales_plan', 'astha', 'zone_product', 'level_target')) NOT VALID;

COMMENT ON COLUMN app.target_change_log.kind IS 'Kind of target the line is about: route_volume, route_kpi_brand, route_kpi_month, route_programme, campaign_outlet, campaign_outlet_sku, supervisor_call, sales_plan, astha, zone_product or level_target (wing, division, territory or zone target of the portal).';

SELECT app.apply_db_role_grants();
