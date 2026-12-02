-- V0240 dw.v_route_sync_day: the stable surface of the vendor "Download and Upload Log" report (docs/reports/05-download-and-upload-log.md, D-OWNER-GAPS-01, lane reports-sr, contract 1.43.0).
-- One row per route and business date that has at least one download or upload event, with the morning download (the full bundle download of the day: first time, last time, count)
-- and the evening upload (Bikroy Joma, the day's Sales Submit: first time, last time, count, and how many came from the phone and how many from the portal's Web Entry):
--   download = app.route_day.bundle_count / last_bundle_at (V0065: a full bundle that carried the route-day; a 304 answer or a delta page is not one); first = target_frozen_at;
--   upload (app) = the non-voided day_submit events of the route-day (a Sales Submit from the phone or the online Sales Submit; the supervisor-day submit has no route);
--   upload (web) = the non-voided Web Entry saves of the route-day (app.web_entry_route_day: a save is logged as an upload with source webentry, a re-save is another one);
--   times are the capture time of the event (the phone's trusted clock, else the server's), UTC.
-- Only successful syncs are logged, so a failed attempt is in none of it. The count is the number of Bikroy Joma presses and Web Entry saves, NOT the number of sync batches
-- (the offline-first app uploads in batches through the day; batches are in app.sync_batch and the sync-health report).
-- forward-only; a VIEW only, no table, no data change. dw.view_contract_version() 1.13 -> 1.14 (additive view).
SET lock_timeout = '5s';

CREATE VIEW dw.v_route_sync_day AS
WITH dl AS (
  SELECT rd.business_date, rd.route_id, rd.bundle_count AS n, coalesce(rd.target_frozen_at, rd.last_bundle_at) AS first_at, coalesce(rd.last_bundle_at, rd.target_frozen_at) AS last_at
    FROM app.route_day rd WHERE rd.bundle_count > 0
),
ap AS (
  SELECT e.business_date, e.route_id, count(*)::int AS n, min(e.captured_at) AS first_at, max(e.captured_at) AS last_at
    FROM app.route_day_event e
   WHERE e.kind = 'day_submit' AND e.route_id IS NOT NULL AND e.voided_at IS NULL AND (e.scope IS NULL OR e.scope = 'route_day')
   GROUP BY e.business_date, e.route_id
),
wb AS (
  SELECT w.business_date, w.route_id, count(*)::int AS n, min(w.entered_at) AS first_at, max(w.entered_at) AS last_at
    FROM app.web_entry_route_day w WHERE w.voided_at IS NULL
   GROUP BY w.business_date, w.route_id
),
k AS (
  SELECT business_date, route_id FROM dl UNION SELECT business_date, route_id FROM ap UNION SELECT business_date, route_id FROM wb
)
SELECT k.business_date, k.route_id,
       coalesce(dl.n, 0)::int AS download_count, dl.first_at AS download_first_at, dl.last_at AS download_last_at,
       (coalesce(ap.n, 0) + coalesce(wb.n, 0))::int AS upload_count, least(ap.first_at, wb.first_at) AS upload_first_at, greatest(ap.last_at, wb.last_at) AS upload_last_at,
       coalesce(ap.n, 0)::int AS upload_app_count, coalesce(wb.n, 0)::int AS upload_web_count,
       r.data_origin, true AS is_effective
  FROM k
  JOIN app.route r ON r.id = k.route_id
  LEFT JOIN dl ON dl.business_date = k.business_date AND dl.route_id = k.route_id
  LEFT JOIN ap ON ap.business_date = k.business_date AND ap.route_id = k.route_id
  LEFT JOIN wb ON wb.business_date = k.business_date AND wb.route_id = k.route_id;

COMMENT ON VIEW dw.v_route_sync_day IS 'Stable view: one row per route and business date with a download or upload event: the morning full bundle downloads (count, first, last) and the evening Sales Submit (Bikroy Joma) and Web Entry uploads (count, first, last, and the split by source). Only successful syncs; the count is Sales Submit presses and Web Entry saves, not sync batches.
owner: worker | capture: SERVER | retention: transaction | pii: none';
COMMENT ON COLUMN dw.v_route_sync_day.business_date IS 'Asia/Dhaka business date of the route-day.';
COMMENT ON COLUMN dw.v_route_sync_day.route_id IS 'Route (app.route) of the route-day.';
COMMENT ON COLUMN dw.v_route_sync_day.download_count IS 'Number of full bundle downloads that carried the route-day (app.route_day.bundle_count); 0 when none.';
COMMENT ON COLUMN dw.v_route_sync_day.download_first_at IS 'UTC time of the first full bundle download of the route-day (the start-of-day time); null when none.';
COMMENT ON COLUMN dw.v_route_sync_day.download_last_at IS 'UTC time of the last full bundle download of the route-day; null when none.';
COMMENT ON COLUMN dw.v_route_sync_day.upload_count IS 'Number of uploads of the route-day: Sales Submit (Bikroy Joma) events from the phone or the online Sales Submit plus Web Entry saves; more than 1 means sales were submitted again.';
COMMENT ON COLUMN dw.v_route_sync_day.upload_first_at IS 'UTC capture time of the first upload of the route-day; null when none.';
COMMENT ON COLUMN dw.v_route_sync_day.upload_last_at IS 'UTC capture time of the last upload of the route-day (the effective submit time); null when none.';
COMMENT ON COLUMN dw.v_route_sync_day.upload_app_count IS 'Uploads that were a Sales Submit (Bikroy Joma) event of the app.';
COMMENT ON COLUMN dw.v_route_sync_day.upload_web_count IS 'Uploads that were a Web Entry save of the portal (source webentry).';
COMMENT ON COLUMN dw.v_route_sync_day.data_origin IS 'Origin of the route (production, pilot, test, seed): app.route.data_origin.';
COMMENT ON COLUMN dw.v_route_sync_day.is_effective IS 'Always true: the row is an aggregate built from events that stand (not voided) only.';

CREATE OR REPLACE FUNCTION dw.view_contract_version() RETURNS text
LANGUAGE sql IMMUTABLE
AS $$ SELECT '1.14' $$;

SELECT app.apply_db_role_grants();
