-- A device that fails its integrity check raises DEVICE_INTEGRITY_FAIL (s11.4: severity 4, weight 30) at the moment of the upload or the status report, also when a weaker row of the
-- same device and date exists. The API login may not change risk signals (docs/16: status is derived by the worker, scores by the risk rules), so its INSERT ... ON CONFLICT DO UPDATE was
-- refused with "permission denied for table risk_signal" and the signal was lost. This function is the only change the API can make: it adds that one signal or raises it while it is
-- open. It never lowers a score, never touches a status, another code or a reviewed signal. Owner rights, fixed search path with pg_temp last (V0035); only the server logins may call it (api_rw; worker_rw by the general grant).
SET lock_timeout = '5s';

CREATE FUNCTION app.raise_device_integrity(p_date date, p_device text, p_user bigint, p_route bigint, p_evidence jsonb, p_config_version bigint, p_once_key text DEFAULT NULL) RETURNS void
LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog, app, pg_temp
AS $$
  INSERT INTO app.risk_signal AS s (code, severity, business_date, subject_type, subject_id, user_id, route_id, score, evidence, config_version)
  VALUES ('DEVICE_INTEGRITY_FAIL', 4, p_date, 'device', p_device, p_user, p_route, 30, p_evidence, p_config_version)
  ON CONFLICT (code, subject_type, subject_id, business_date) DO UPDATE
     SET severity = GREATEST(s.severity, EXCLUDED.severity), score = GREATEST(s.score, EXCLUDED.score), evidence = s.evidence || EXCLUDED.evidence, updated_at = now()
   WHERE s.status = 'open' AND (p_once_key IS NULL OR s.severity < EXCLUDED.severity OR s.evidence ->> p_once_key IS NULL)
$$;
COMMENT ON FUNCTION app.raise_device_integrity(date, text, bigint, bigint, jsonb, bigint, text) IS
  'Adds or raises the open DEVICE_INTEGRITY_FAIL signal of a device and date; with p_once_key an equal signal that already has that evidence key stays as it is. The only way api_rw changes a risk signal.';
REVOKE ALL ON FUNCTION app.raise_device_integrity(date, text, bigint, bigint, jsonb, bigint, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION app.raise_device_integrity(date, text, bigint, bigint, jsonb, bigint, text) TO api_rw;
