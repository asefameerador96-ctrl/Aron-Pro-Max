-- V0434 dw.dim_outlet (zone_id): the outlet reports of one place (by outlet by product, by outlet by day, retailers) filter the outlet copy by zone and it had
-- its key and a route index only, so a report of one territory read all 739,000 outlets (30 s beside a running load; the page gives up after 25 s).
-- Lock: one small dimension table (about 340 MB, under two seconds to index); lock_timeout bounds the wait for the lock and a refused lock fails the migration
-- cleanly. The table is written by the ten-minute copy only, never by a phone or a page. IF NOT EXISTS: a by-hand CONCURRENTLY build first is fine. No data change; forward-only.
SET lock_timeout = '5s';

-- squawk-ignore require-concurrent-index-creation
CREATE INDEX IF NOT EXISTS dim_outlet_zone ON dw.dim_outlet (zone_id);
