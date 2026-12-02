-- V0236 the stable surface behind the geo and call reports (lane reports-geo, D-GEOREP-01; contract 1.42.0).
-- Reports 01 (Geo Fencing Progression), 10 (By Outlet Geo Capture) and 12 (SR Call Details: Zero Memo Reasoning, No Internet Memo) of docs/reports need three facts no
-- stable view carried: where an outlet was assigned AND active on a date (the historical outlet count), when its base location was set or updated, and the outlet-day
-- call facts (final call of the day, sale status, zero-memo reason, offline flag and connection). Three views, no table, no data change, no write path:
--   dw.v_outlet_route_period  an outlet's route placement intersected with its ACTIVE periods (app.outlet_placement_history x app.outlet_class_history);
--   dw.v_outlet_base_location per outlet: whether an approved base location update exists and the first and last date of one (app.outlet_location_history, no coordinates);
--   dw.v_sr_call              one row per SR device call (dw.fact_visit joined to app.visit and app.memo): sale status, zero call, offline flag, connection, final-of-day flags.
-- dw.view_contract_version() 1.12 -> 1.13 (additive views); the hash line of DwViewContractTest, docs/dw-view-contract.md and docs/data-dictionary.md follow in the same head.
SET lock_timeout = '5s';

CREATE VIEW dw.v_outlet_route_period AS
SELECT p.outlet_id, p.route_id, lower(x.r) AS valid_from, upper(x.r) AS valid_to, o.data_origin, true AS is_effective
  FROM app.outlet_placement_history p
  JOIN app.outlet o ON o.id = p.outlet_id
  JOIN app.outlet_class_history h ON h.outlet_id = p.outlet_id AND h.status = 'active'
   AND daterange(h.valid_from, h.valid_to, '[)') && daterange(p.valid_from, p.valid_to, '[)')
 CROSS JOIN LATERAL (SELECT daterange(p.valid_from, p.valid_to, '[)') * daterange(h.valid_from, h.valid_to, '[)') AS r) x
 WHERE p.route_id IS NOT NULL;

CREATE VIEW dw.v_outlet_base_location AS
SELECT o.id AS outlet_id,
       coalesce(bool_or(h.basis = 'master' AND h.source <> 'migration'), false) AS base_updated,
       min((h.valid_from AT TIME ZONE 'Asia/Dhaka')::date) FILTER (WHERE h.basis = 'master' AND h.source <> 'migration') AS first_update_on,
       max((h.valid_from AT TIME ZONE 'Asia/Dhaka')::date) FILTER (WHERE h.basis = 'master' AND h.source <> 'migration') AS last_update_on,
       o.data_origin, true AS is_effective
  FROM app.outlet o
  LEFT JOIN app.outlet_location_history h ON h.outlet_id = o.id
 GROUP BY o.id, o.data_origin;

CREATE VIEW dw.v_sr_call AS
WITH c AS (
  SELECT f.business_date, f.visit_client_uuid, f.outlet_id, f.route_id, f.zone_id, f.user_id, f.opened_at, f.ended_at, f.completed, f.within_fence, f.radius_m,
         coalesce(mm.has_sale, false) AS has_sale, coalesce(mm.edited, false) AS edited, f.zero_sale_reason_code, av.captured_offline,
         av.call_connection ->> 'net_type' AS net_type, (av.call_connection ->> 'online')::boolean AS online, f.data_origin
    FROM dw.fact_visit f
    JOIN app.visit av ON av.client_uuid = f.visit_client_uuid AND av.business_date = f.business_date
    LEFT JOIN LATERAL (
      SELECT bool_or(m.status = 'active' AND m.memo_kind = 'sale' AND m.line_count > 0) AS has_sale,
             bool_or((m.status = 'active' AND m.supersedes_client_uuid IS NOT NULL)
                  OR (m.status = 'superseded' AND EXISTS (SELECT 1 FROM app.memo e WHERE e.client_uuid = m.superseded_by_client_uuid AND e.business_date = m.business_date
                                                                AND e.status = 'active' AND e.voided_at IS NULL))) AS edited
        FROM app.memo m
       WHERE m.visit_client_uuid = f.visit_client_uuid AND m.business_date = f.business_date AND m.voided_at IS NULL
    ) mm ON true
   WHERE f.visit_kind = 'sr_call' AND f.entry_source = 'device' AND NOT f.voided
)
SELECT business_date, visit_client_uuid, outlet_id, route_id, zone_id, user_id, opened_at, ended_at, completed, within_fence, radius_m,
       CASE WHEN edited THEN 'edited_sale'
            WHEN has_sale AND coalesce(bool_or(has_sale) OVER (PARTITION BY zone_id, outlet_id, business_date ORDER BY opened_at, visit_client_uuid
                                                                ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING), false) THEN 'repeat_sale'
            ELSE 'new_sale' END AS sale_status,
       has_sale, (completed AND NOT has_sale) AS zero_call, zero_sale_reason_code, captured_offline, net_type, online,
       (completed AND row_number() OVER (PARTITION BY zone_id, outlet_id, business_date, completed
                                         ORDER BY coalesce(ended_at, opened_at) DESC, opened_at DESC, visit_client_uuid DESC) = 1) AS is_final_of_day,
       (completed AND captured_offline AND row_number() OVER (PARTITION BY zone_id, outlet_id, business_date, (completed AND captured_offline)
                                                              ORDER BY coalesce(ended_at, opened_at) DESC, opened_at DESC, visit_client_uuid DESC) = 1) AS is_final_offline_of_day,
       data_origin, true AS is_effective
  FROM c;

COMMENT ON VIEW dw.v_outlet_route_period IS 'Stable view: the periods in which an outlet was assigned to a route AND active (its route placement history intersected with its active status periods), so a count of active outlets of a route on a date is historical, not the current outlet list. valid_to is exclusive; a null bound is open. Outlets that were closed, merged or archived have no period for those dates. is_effective is always true.
owner: backend:masterdata | capture: SERVER | retention: master | pii: none';
COMMENT ON COLUMN dw.v_outlet_route_period.outlet_id IS 'Outlet (app.outlet).';
COMMENT ON COLUMN dw.v_outlet_route_period.route_id IS 'Route (app.route) the outlet was assigned to during the period.';
COMMENT ON COLUMN dw.v_outlet_route_period.valid_from IS 'First Asia/Dhaka date of the period (inclusive); null when it reaches back past the first record.';
COMMENT ON COLUMN dw.v_outlet_route_period.valid_to IS 'First date the period no longer holds (exclusive); null while it is open.';
COMMENT ON COLUMN dw.v_outlet_route_period.data_origin IS 'Origin of the outlet (app.outlet.data_origin).';
COMMENT ON COLUMN dw.v_outlet_route_period.is_effective IS 'Always true: every row is a period in which the outlet was active.';

COMMENT ON VIEW dw.v_outlet_base_location IS 'Stable view: one row per outlet saying whether its base (geo-fence) location was set or updated by a capture, a force-sale location change, a base update, a portal edit or a verification (a history row of basis master that did not come from the migration), and the first and last Asia/Dhaka date of one. No coordinates. An outlet that only carries its migrated location has base_updated false and no dates.
owner: backend:masterdata | capture: SERVER | retention: master | pii: none';
COMMENT ON COLUMN dw.v_outlet_base_location.outlet_id IS 'Outlet (app.outlet).';
COMMENT ON COLUMN dw.v_outlet_base_location.base_updated IS 'True when an approved base location update exists (app.outlet_location_history row of basis master whose source is not migration).';
COMMENT ON COLUMN dw.v_outlet_base_location.first_update_on IS 'Asia/Dhaka date of the first such update; null when none. Calls count as captured only from this date on (report By Outlet Geo Capture).';
COMMENT ON COLUMN dw.v_outlet_base_location.last_update_on IS 'Asia/Dhaka date of the latest such update; null when none.';
COMMENT ON COLUMN dw.v_outlet_base_location.data_origin IS 'Origin of the outlet (app.outlet.data_origin).';
COMMENT ON COLUMN dw.v_outlet_base_location.is_effective IS 'Always true: one row per outlet.';

COMMENT ON VIEW dw.v_sr_call IS 'Stable view: one row per SR call entered on the phone (visit kind sr_call, entry source device, not voided) with its memo outcome and connection facts: sale status (new_sale, edited_sale, or repeat_sale when an earlier call of the day at the outlet sold; a consumer that has the repeat-sale rule off reads repeat_sale as new_sale), zero call (completed with no active sale memo), the zero-sale reason, the offline flag, the connection facts of the close, and the final-of-day flags (the last completed call of the outlet that day, and the last completed offline one). The final-of-day windows are partitioned by zone, outlet and day. No coordinates, no personal data.
owner: worker | capture: OFFLINE | retention: event_fact | pii: none';
COMMENT ON COLUMN dw.v_sr_call.business_date IS 'Asia/Dhaka business date of the call.';
COMMENT ON COLUMN dw.v_sr_call.visit_client_uuid IS 'Client-generated UUID of the visit (idempotency key).';
COMMENT ON COLUMN dw.v_sr_call.outlet_id IS 'Outlet called on (app.outlet).';
COMMENT ON COLUMN dw.v_sr_call.route_id IS 'Route the SR worked at the call; null on a visit with none.';
COMMENT ON COLUMN dw.v_sr_call.zone_id IS 'Zone of the call, frozen at capture.';
COMMENT ON COLUMN dw.v_sr_call.user_id IS 'User who made the call (app.app_user); names are resolved by the API.';
COMMENT ON COLUMN dw.v_sr_call.opened_at IS 'Instant the call was opened.';
COMMENT ON COLUMN dw.v_sr_call.ended_at IS 'Instant the call was closed; null while open.';
COMMENT ON COLUMN dw.v_sr_call.completed IS 'True for a call closed with an outcome other than abandoned or not_reached (dw.fact_visit.completed).';
COMMENT ON COLUMN dw.v_sr_call.within_fence IS 'True when the server verdict, else the device verdict, is in_range (geo-valid call; dw.fact_visit.within_fence).';
COMMENT ON COLUMN dw.v_sr_call.radius_m IS 'Geo-fence radius applied at the call, metres.';
COMMENT ON COLUMN dw.v_sr_call.sale_status IS 'new_sale, edited_sale (a memo of the call was superseded by an edit) or repeat_sale (a sale after an earlier selling call of the same outlet that day); also used for a call with no memo.';
COMMENT ON COLUMN dw.v_sr_call.has_sale IS 'True when the call has an active, non-voided sale memo with at least one line.';
COMMENT ON COLUMN dw.v_sr_call.zero_call IS 'True for a completed call with no active sale memo (never made, or edited down to zero).';
COMMENT ON COLUMN dw.v_sr_call.zero_sale_reason_code IS 'Code of the reason chosen for a zero-sale call (code list zero_sale_reason); null when none was chosen.';
COMMENT ON COLUMN dw.v_sr_call.captured_offline IS 'True when the call was created while the phone had no internet; the flag stays after sync.';
COMMENT ON COLUMN dw.v_sr_call.net_type IS 'Transport of the active network when the call closed (wifi, cellular, ethernet, other, none); null when the phone sent none.';
COMMENT ON COLUMN dw.v_sr_call.online IS 'True when the active network had validated internet when the call closed; null when the phone sent none.';
COMMENT ON COLUMN dw.v_sr_call.is_final_of_day IS 'True for the last completed call of the outlet that day (by close time).';
COMMENT ON COLUMN dw.v_sr_call.is_final_offline_of_day IS 'True for the last completed offline call of the outlet that day.';
COMMENT ON COLUMN dw.v_sr_call.data_origin IS 'Origin of the visit (stamped at capture).';
COMMENT ON COLUMN dw.v_sr_call.is_effective IS 'Always true: voided calls are not in the view.';

CREATE OR REPLACE FUNCTION dw.view_contract_version() RETURNS text
LANGUAGE sql IMMUTABLE
AS $$ SELECT '1.13' $$;

SELECT app.apply_db_role_grants();
