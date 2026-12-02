-- V0257 (lane sr-app-day-flow, D-OWNER-FOLLOW-APSIS-01, supersedes V0173 "shipped off"): the vendor opens the camera after Yes on every call, so
-- cfg.sale.call_photo_required defaults to true. The Android train that sends the call photo (call_photo_uuid / call_photo_skip_reason_code on
-- visit_close, media purpose outlet_call) ships with this; the skip-with-reason path stays so a broken camera never blocks a sale. Existing explicit
-- cfg_value rows are untouched.
SET lock_timeout = '5s';
UPDATE app.cfg_key SET default_value = 'true'::jsonb, updated_at = now() WHERE key = 'cfg.sale.call_photo_required';
