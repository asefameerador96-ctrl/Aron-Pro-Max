-- V0424 (lane sr-parity, owner ruling 2026-12-07): a normal in-range call at an outlet already in the retailer list takes no outlet photo; "Yes" on the
-- call question goes straight to the sale list. Only a force sale takes a photo (cfg.sale.force_requires_photo, as proof of the shop). This supersedes
-- V0257 (default true): cfg.sale.call_photo_required defaults to false again. Only the SR app reads this key. Forward only: an explicit cfg_value row an
-- admin set is untouched, so a deployment that wants the photo on every call can still switch it on in the portal; the phone code and the visit_close
-- contract are unchanged (call_photo_uuid and call_photo_skip_reason_code stay optional).
SET lock_timeout = '5s';
UPDATE app.cfg_key SET default_value = 'false'::jsonb, updated_at = now() WHERE key = 'cfg.sale.call_photo_required';
