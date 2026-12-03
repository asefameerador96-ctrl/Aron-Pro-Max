-- V0258 (lane sr-app-day-flow, D-OWNER-FOLLOW-APSIS-01, supersedes V0009): PDA to Support sends on any working internet (the vendor: one tap, "data file sent").
-- The phone sends under 5 MB over mobile data and waits for Wi-Fi for a bigger file (2 GB/day pack, docs/04). Existing explicit cfg_value rows are untouched.
SET lock_timeout = '5s';
UPDATE app.cfg_key SET default_value = 'false'::jsonb, updated_at = now() WHERE key = 'cfg.support.pda_upload_wifi_only';
