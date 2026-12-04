-- V0339 audience as an offer scope node (lane audience-rules, D-AUDIENCE-01, contract 1.57.0).
-- app.offer_version_scope.node_type gains 'audience': the node_id is an audience version (app.audience_def_version.id, V0337) and the offer
-- applies only at the outlets of that version's frozen run (app.audience_member, V0338). Scope groups of different types are ANDed, so an
-- audience node narrows the geography and channel nodes of the same offer version. The CHECK (the unnamed inline CHECK of V0003, which
-- PostgreSQL named offer_version_scope_node_type_check) is replaced NOT VALID (squawk rule) and validated by V0340; every existing row has
-- one of the old types, so it passes.
SET lock_timeout = '5s';

ALTER TABLE app.offer_version_scope DROP CONSTRAINT offer_version_scope_node_type_check;
ALTER TABLE app.offer_version_scope ADD CONSTRAINT offer_version_scope_node_type_check
  CHECK (node_type IN ('wing','division','territory','zone','route','channel','sub_channel','audience')) NOT VALID;

COMMENT ON COLUMN app.offer_version_scope.node_type IS 'Type of the scope node: wing, division, territory, zone, route, channel, sub_channel or audience (V0339: node_id is an app.audience_def_version id).';

SELECT app.apply_db_role_grants();
