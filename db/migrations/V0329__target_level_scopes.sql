-- V0329 level targets and the replay record of the supervisor batch (lane target-portal-2, D-TARGET-PORTAL-10, -12).
-- 1. app.target.scope_type accepts wing, division and territory besides route and zone: the portal enters or uploads a target at each level of the tree
--    (PUT /v1/admin/targets). Nothing is derived from another level: the vendor's wing/division split rule is not known (D-TARGET-PORTAL-08), so a level
--    holds exactly the numbers somebody entered or uploaded. The table is empty and unread, the new CHECK is added NOT VALID and validated by V0330 (squawk rule).
-- 2. app.route_target_batch.result keeps the counts the first answer of a batch had (inserted, updated, unchanged), so a replay of a committed supervisor
--    batch answers those counts and not zeros. Nullable: rows written before this column have none and a replay of them answers as it always did.
SET lock_timeout = '5s';

ALTER TABLE app.target DROP CONSTRAINT target_scope_type_check;
ALTER TABLE app.target ADD CONSTRAINT target_scope_type_check CHECK (scope_type IN ('route', 'zone', 'territory', 'division', 'wing')) NOT VALID;

ALTER TABLE app.route_target_batch ADD COLUMN result jsonb;

COMMENT ON COLUMN app.target.scope_type IS 'Level of the scope: wing, division, territory, zone or route (the levels the target portal enters; the other levels of the original design are not used).';
COMMENT ON COLUMN app.route_target_batch.result IS 'Counts of the first answer of the batch as JSON {inserted, updated, unchanged} (supervisor batches); a replay answers them. Null for batches written before V0329 and for route and KPI batches.';

SELECT app.apply_db_role_grants();
