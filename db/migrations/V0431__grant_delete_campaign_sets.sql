-- Saving a campaign or a sales plan replaces its rows (the places and products of the campaign, the plan of the month), and the API login could not remove the old ones: the
-- first save of every campaign failed with "permission denied for table campaign_scope". Direct grants, not the full re-apply: nothing else changes and no table is locked.
INSERT INTO app.db_role_grant (role, schema_name, object, privileges, note) VALUES
  ('api_rw', 'app', 'campaign_scope',   'DELETE', 'a save replaces the campaign''s places (V0431)'),
  ('api_rw', 'app', 'campaign_product', 'DELETE', 'a save replaces the campaign''s products (V0431)'),
  ('api_rw', 'app', 'sales_plan',       'DELETE', 'an upload replaces the plan of the month (V0431)');
GRANT DELETE ON app.campaign_scope, app.campaign_product, app.sales_plan TO api_rw;
