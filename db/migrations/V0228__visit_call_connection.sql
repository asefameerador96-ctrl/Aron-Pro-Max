-- V0228: per-call connection facts (lane geo-call-gaps, D-GEOCALL-03; contract 1.37.0).
-- app.visit.call_connection: what the phone knew about its connection when the call closed, cheap facts only (no speed test, no new permission, no sensor):
-- {net_type, online, signal_dbm, printer_connected, print_lat, print_lng, print_accuracy_m}. NULL = an older phone (or a paper entry) sent none.
-- One nullable column, no default: no table rewrite. The shape is judged at ingest (PayloadShapes: members and types), not by a CHECK.
SET lock_timeout = '5s';

ALTER TABLE app.visit ADD COLUMN IF NOT EXISTS call_connection jsonb;

-- visit_immutable names the columns a synced visit row may still change: the close fills call_connection once (write-once '='), like the other close columns of V0173.
-- Recreated with the V0173 list plus the new column (V0173 is history, never edited).
CREATE OR REPLACE TRIGGER visit_immutable BEFORE UPDATE OR DELETE ON app.visit
  FOR EACH ROW EXECUTE FUNCTION app.guard_synced_row('=voided_at', 'server_verdict', 'server_distance_m', 'server_radius_m', 'server_max_accuracy_m', 'server_checked_at', '=close_client_uuid', '=close_received_at', '=close_captured_at', '=outcome_code', '=call_started_at', '=call_declined', '=ended_at', '=is_zero_sale',
    '=zone_id', '=cluster_id', '=outlet_channel', '=outlet_geo_class', '=zero_sale_reason_code', '=call_photo_uuid', '=call_photo_skip_reason_code', '=reason_code_unlisted', '=call_connection', 'data_origin');

COMMENT ON COLUMN app.visit.call_connection IS 'Connection facts the phone captured at the close of the call (contract 1.37.0 visit_close.connection): net_type (wifi, cellular, ethernet, other, none), online (a validated internet connection), signal_dbm (the active network''s signal strength when Android gives one), printer_connected (a printer was linked), print_lat / print_lng / print_accuracy_m (the position of the fix the call already held, kept when a memo of the call was printed). No speed test. NULL = an older phone sent none.';
