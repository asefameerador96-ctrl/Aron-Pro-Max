-- V0275 Midnight auto Final Submit is ON by default (D-OWNER-FOLLOW-APSIS-01; vendor logic doc 06, reconcile rows 47, 52, 85).
-- Vendor: a 00:00 job final-submits every zone still open, always on, submitted_by SYSTEM. Our job existed but shipped off (V0134, D-262). The registry
-- default becomes true; an override row (global or wing) still wins, so an owner can switch a wing off from the portal.
SET lock_timeout = '5s';

UPDATE app.cfg_key SET default_value = 'true'::jsonb, description_en =
  'Final-submit every zone that has no Final Submit at 00:00 Asia/Dhaka, whatever kind of routes it has (AutoFinalSubmitJob, D-TSO-MAN-30; on by default since V0275, vendor rule); the zone-day then locks like a manual submit.'
 WHERE key = 'cfg.day.auto_final_submit_enabled';
