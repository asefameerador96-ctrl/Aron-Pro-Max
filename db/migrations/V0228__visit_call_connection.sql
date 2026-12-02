-- V0228: per-call connection facts (lane geo-call-gaps, D-GEOCALL-03; contract 1.37.0).
-- app.visit.call_connection: what the phone knew about its connection when the call closed, cheap facts only (no speed test, no new permission, no sensor):
-- {net_type, online, signal_dbm, printer_connected, print_lat, print_lng, print_accuracy_m}. NULL = an older phone (or a paper entry) sent none.
-- One nullable column, no default: no table rewrite. The shape is judged at ingest (PayloadShapes: members and types), not by a CHECK.
SET lock_timeout = '5s';

ALTER TABLE app.visit ADD COLUMN IF NOT EXISTS call_connection jsonb;

COMMENT ON COLUMN app.visit.call_connection IS 'Connection facts the phone captured at the close of the call (contract 1.37.0 visit_close.connection): net_type (wifi, cellular, ethernet, other, none), online (a validated internet connection), signal_dbm (the active network''s signal strength when Android gives one), printer_connected (a printer was linked), print_lat / print_lng / print_accuracy_m (the position of the fix the call already held, kept when a memo of the call was printed). No speed test. NULL = an older phone sent none.';
