-- PostgreSQL never analyzes a partitioned table by itself: autovacuum takes the statistics of the single months only. Without statistics of the whole table the planner guesses the size
-- of every join between months of memos, lines and visits, and picks plans that run for minutes. The worker's maintenance job calls this function once a day for each partitioned table.
-- Only the owner may ANALYZE, so the function has owner rights; it accepts a partitioned table of the schemas app and dw and nothing else, and it changes statistics only.
SET lock_timeout = '5s';

CREATE FUNCTION app.analyze_partitioned(p_table text) RETURNS boolean
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
  t regclass;
BEGIN
  -- apply_db_role_grants() gives every app function to api_rw and auth_rw; this one is for the worker and the jobs only (V0051, default_partition_rows).
  IF NOT (pg_has_role(session_user, 'worker_rw', 'MEMBER') OR pg_has_role(session_user, 'jobs_rw', 'MEMBER')) THEN
    RAISE EXCEPTION 'app.analyze_partitioned is for the worker and the jobs only' USING ERRCODE = '42501';
  END IF;
  SELECT c.oid::regclass INTO t FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
   WHERE c.relkind = 'p' AND n.nspname IN ('app', 'dw') AND n.nspname || '.' || c.relname = p_table;
  IF t IS NULL THEN
    RAISE EXCEPTION '% is not a partitioned table of app or dw', p_table USING ERRCODE = '42P01';
  END IF;
  -- Two worker replicas never take the same table at once; the second one skips it.
  IF NOT pg_try_advisory_xact_lock(hashtext('app.analyze_partitioned'), hashtext(p_table)) THEN RETURN false; END IF;
  EXECUTE format('ANALYZE %s', t);
  RETURN true;
END $$;
COMMENT ON FUNCTION app.analyze_partitioned(text) IS 'Takes the statistics of one partitioned table of app or dw with owner rights; false when another session is doing it. Called daily by the worker (RetentionJob).';
REVOKE ALL ON FUNCTION app.analyze_partitioned(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION app.analyze_partitioned(text) TO worker_rw, jobs_rw;
