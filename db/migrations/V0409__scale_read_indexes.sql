-- V0409 scale audit, findings 3 and 4 (lane scale-fixes, D-SCALE-02): four indexes for reads that had none.
--
--  1. dw.fact_memo_line (route_id, business_date): the dashboard summary counts memos per category for the routes in the caller's reach and a date
--     range (DashboardApi "categoryMemos"); the table had its key and (memo_client_uuid, business_date) only, so a zone, territory or division user's
--     dashboard read every line of every month partition in the range. A national read still scans the months of its range (it has no route filter to use).
--  2. dw.fact_memo (user_id, business_date): the sync-health page takes the 95th percentile of the upload delay per user and day (OpsApi "p95");
--     dw.fact_memo was indexed by route, outlet and zone only, so that subquery scanned the day's memos once per listed user.
--  3. app.geo_fix (route_id, business_date, captured_at DESC): the route-day rebuild reads the route-day's fixes (Aggregator.rebuildGeoFixes);
--     the only index was (user_id, business_date, captured_at), so every rebuild scanned the month partition.
--  4. dw.fact_geo_fix (route_id, business_date): the geo dashboards and the risk rules read the fixes of a route-day; the only index was (user_id, business_date).
--
-- Build. The four tables are range-partitioned by month, and an index on a partitioned table cannot be built CONCURRENTLY, so each statement is marked for
-- squawk (the house style of V0036 and V0120). The tables are small today (pilot size; empty in a new account), so the build is short; lock_timeout bounds the
-- wait for the lock, and a refused lock fails the migration cleanly (Flyway runs it again at the next deploy).
-- ON A LARGE TABLE (the fleet account, once it holds months of data) build each index BY HAND first, without blocking writes, then deploy: for each index
--     CREATE INDEX <name> ON ONLY <parent> (...);                                  -- the parent's index, invalid until every partition is attached
--     CREATE INDEX CONCURRENTLY <name>_<partition> ON <partition> (...);          -- once per partition, outside a transaction
--     ALTER INDEX <name> ATTACH PARTITION <name>_<partition>;                      -- once per partition; the parent index turns valid after the last one
-- IF NOT EXISTS then makes this migration a no-op for that index. The names below are fixed for that reason. Partitions created later
-- (app.ensure_partitions) get the index from their parent. No data change; forward-only.
SET lock_timeout = '5s';

-- squawk-ignore require-concurrent-index-creation
CREATE INDEX IF NOT EXISTS fact_memo_line_route_date ON dw.fact_memo_line (route_id, business_date);
-- squawk-ignore require-concurrent-index-creation
CREATE INDEX IF NOT EXISTS fact_memo_user_date ON dw.fact_memo (user_id, business_date);
-- squawk-ignore require-concurrent-index-creation
CREATE INDEX IF NOT EXISTS geo_fix_route_date_captured ON app.geo_fix (route_id, business_date, captured_at DESC);
-- squawk-ignore require-concurrent-index-creation
CREATE INDEX IF NOT EXISTS fact_geo_fix_route_date ON dw.fact_geo_fix (route_id, business_date);
