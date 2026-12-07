-- V0423 (lane sr-parity): the vendor SR app offers Force Sale at any distance, so the outer limit of a force sale is lifted through its config value
-- (the check stays in code). Default 50,000 m (50 km, the contract maximum; no shop is practically beyond it); the bounds widen to match.
-- A limit set on an outlet or a territory later still works. Existing rows keep their values; only the registry default and bounds move.
SET lock_timeout = '5s';

UPDATE app.cfg_key
   SET default_value = '50000'::jsonb,
       bounds = '{"min": 100, "max": 50000}'::jsonb
 WHERE key = 'cfg.geo.force_sale_max_distance_m';
