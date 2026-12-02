-- V0260 (lane sr-app-day-flow, D-OWNER-FOLLOW-APSIS-01, supersedes V0006): the vendor's out-of-range screen shows Force Sale and Refresh together with zero refreshes
-- needed, so cfg.geo.refresh_max may be 0 (bounds 0..5) and defaults to 0. An explicit value keeps its meaning for NO_FIX / low accuracy; for an out-of-range
-- fix refreshes are offered, never required. No fix and low accuracy stay refresh-first on the phone.
SET lock_timeout = '5s';
UPDATE app.cfg_key SET default_value = '0'::jsonb, bounds = '{"min": 0, "max": 5}'::jsonb, updated_at = now() WHERE key = 'cfg.geo.refresh_max';
