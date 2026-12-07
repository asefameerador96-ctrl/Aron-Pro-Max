-- V0423 (lane sr-parity): the vendor SR app offers Force Sale at any distance, so the outer limit of a force sale is lifted through its config value
-- (the check stays in code). Default 20,000,000 m (more than the earth's circumference, so nothing is ever beyond it); the bounds widen to match.
-- A limit set on an outlet or a territory later still works. Existing rows keep their values; only the registry default and bounds move.
SET lock_timeout = '5s';

UPDATE app.cfg_key
   SET default_value = '20000000'::jsonb,
       bounds = '{"min": 100, "max": 20000000}'::jsonb
 WHERE key = 'cfg.geo.force_sale_max_distance_m';
