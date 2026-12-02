-- V0259 (lane sr-app-day-flow, D-OWNER-FOLLOW-APSIS-01, supersedes V0009): the vendor home has 15 tiles ending with Match Program, so
-- cfg.flag.superstar_ui defaults to true. Existing explicit cfg_value rows are untouched (a portal "off" still hides the tile).
SET lock_timeout = '5s';
UPDATE app.cfg_key SET default_value = 'true'::jsonb, updated_at = now() WHERE key = 'cfg.flag.superstar_ui';
