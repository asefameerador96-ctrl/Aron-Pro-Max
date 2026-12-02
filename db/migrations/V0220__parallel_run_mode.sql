-- V0220: parallel-run mode (lane cutover-tools, D-CUT-PARALLEL-01; D-152, docs/11 s7.2 item 4, docs/16 s5.7, docs/19 s3.2.5).
-- (1) cfg.flag.parallel_run_mode: off | capture_only | print_test_watermark, default off, scope global (the wave) down to zone,
--     delivered to the phones (they print the test watermark) and read by the server at ingest.
-- (2) app.due_collection.parallel: true when the collection was captured while the mode, resolved for the collector at the capture
--     instant, was not off. The SERVER decides it (never the phone's claim); DuesLedger posts nothing to the balance for such a row.
-- Plain INSERT ... ON CONFLICT DO NOTHING and one ADD COLUMN with a constant default: nothing here can raise on existing data.
SET lock_timeout = '5s';

INSERT INTO app.cfg_key (key, area, kind, value_type, default_value, bounds, bounds_rule, scope_levels, risk_class, risk_rule, effect, delivery, requires_ack, future_dated_only, editor_permission, description_en) VALUES
  ('cfg.flag.parallel_run_mode', 'flag', 'S', 'enum', '"off"'::jsonb, '{"enum": ["off", "capture_only", "print_test_watermark"]}'::jsonb, NULL,
   ARRAY['global', 'wing', 'division', 'territory', 'zone']::text[], 3, NULL, 'B', 'both', false, false, 'cfg.edit.release',
   'Pilot parallel run beside the vendor app: capture_only keeps the new app''s dues out of balances, print_test_watermark also prints the test memo (not a receipt, no previous-due line). off is normal selling (D-152).')
ON CONFLICT (key) DO NOTHING;

ALTER TABLE app.due_collection
  ADD COLUMN parallel boolean NOT NULL DEFAULT false;

COMMENT ON COLUMN app.due_collection.parallel IS 'True when cfg.flag.parallel_run_mode was not off for the collector at the capture instant (set by the server at ingest, D-152); such a collection never reaches the outlet balance (app.due_ledger) but still counts in the daily route aggregates the parallel comparison reads.';
