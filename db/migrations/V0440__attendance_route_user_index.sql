-- V0440 (lane portal-parity, D-AGG-SPEED-01): app.attendance_event by route and by user.
-- The rebuild of one route-day reads the check-ins of the route's users. The table had an index on the date alone, so each of the 11,000 route-days of a day read every
-- check-in of the day. The table is not partitioned and holds about 13,000 rows a day; the build took about a second per million rows, and lock_timeout bounds the wait.
-- No data change; forward-only.
SET lock_timeout = '5s';

-- squawk-ignore require-concurrent-index-creation
CREATE INDEX IF NOT EXISTS attendance_event_route_date ON app.attendance_event (route_id, business_date);
-- squawk-ignore require-concurrent-index-creation
CREATE INDEX IF NOT EXISTS attendance_event_user_date ON app.attendance_event (user_id, business_date);
