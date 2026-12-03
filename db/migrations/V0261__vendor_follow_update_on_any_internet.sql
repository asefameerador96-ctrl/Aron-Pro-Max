-- V0261 (lane sr-app-day-flow, D-OWNER-FOLLOW-APSIS-01, supersedes V0006): the vendor downloads an app update on any working connection, so
-- cfg.release.update_wifi_only defaults to false (the key stays; a required update downloads on mobile data whatever it says). The screen shows the APK size.
SET lock_timeout = '5s';
UPDATE app.cfg_key SET default_value = 'false'::jsonb, updated_at = now() WHERE key = 'cfg.release.update_wifi_only';
