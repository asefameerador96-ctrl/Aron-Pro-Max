-- V0260 (lane sr-app-day-flow, D-OWNER-FOLLOW-APSIS-01, supersedes V0006 bounds only): the vendor's out-of-range screen shows Force Sale and Refresh together with zero
-- refreshes needed, so cfg.geo.refresh_max may be 0 (bounds 0..5). The default stays 3: out of range no longer reads this key, but no fix and low accuracy
-- (no vendor rule, anti-spoofing gate) stay refresh-first with the same three refreshes as before in every zone without an explicit value.
SET lock_timeout = '5s';
UPDATE app.cfg_key SET bounds = '{"min": 0, "max": 5}'::jsonb, updated_at = now() WHERE key = 'cfg.geo.refresh_max';
