-- V0427 a cheaper origin stamp on the report facts (lane portal-parity, D-TEST-HISTORY-02). Forward-only; no data change and the same result for every row.
-- dw.stamp_fact_origin read its source row with a statement built as text, which is planned again for every row over all the monthly partitions (about 0.6 ms a row
-- for each synced memo and visit). The two sources there are, memo and visit, now have a fixed statement whose plan is kept; any other source keeps the old way.
-- app.derive_data_origin no longer looks for users when the row names none.
SET lock_timeout = '5s';

CREATE OR REPLACE FUNCTION app.derive_data_origin(n jsonb, p_parent text DEFAULT NULL, p_child_col text DEFAULT NULL,
    p_parent_col text DEFAULT NULL,
    p_users text[] DEFAULT ARRAY['user_id', 'acting_for_user_id', 'entered_by_user_id', 'assessed_user_id', 'assigned_user_id',
                                 'acting_user_id', 'assignee_user_id', 'submitted_by', 'entered_by', 'chosen_by_user_id'])
RETURNS app.data_origin
LANGUAGE plpgsql STABLE
AS $$
DECLARE
  users bigint[] := ARRAY(SELECT (n ->> k)::bigint FROM unnest(p_users) k WHERE n ->> k IS NOT NULL);
  o     app.data_origin;
  po    app.data_origin;
  uo    app.data_origin;
  puuid uuid;
BEGIN
  IF cardinality(users) > 0 THEN
    SELECT max(u.data_origin) INTO uo FROM app.app_user u WHERE u.id = ANY (users);
  END IF;
  o := GREATEST(uo,
                (SELECT x.data_origin FROM app.outlet x WHERE x.id = (n ->> 'outlet_id')::bigint),
                (SELECT r.data_origin FROM app.route r WHERE r.id = (n ->> 'route_id')::bigint));
  IF p_parent IS NOT NULL AND n ->> p_child_col IS NOT NULL THEN
    puuid := (n ->> p_child_col)::uuid;
    -- The child's business date first (prunes a partitioned parent to one month), then any date (a void on a later day).
    IF n ->> 'business_date' IS NOT NULL THEN
      EXECUTE format('SELECT data_origin FROM app.%I WHERE %I = $1 AND business_date = $2', p_parent, p_parent_col)
        INTO po USING puuid, (n ->> 'business_date')::date;
    END IF;
    IF po IS NULL THEN
      EXECUTE format('SELECT max(data_origin) FROM app.%I WHERE %I = $1', p_parent, p_parent_col) INTO po USING puuid;
    END IF;
    o := GREATEST(o, po);
  END IF;
  RETURN coalesce(o, 'production');
END $$;

CREATE OR REPLACE FUNCTION dw.stamp_fact_origin() RETURNS trigger
LANGUAGE plpgsql
AS $$
DECLARE
  n  jsonb;
  so app.data_origin;
BEGIN
  -- A fact with a source row copies that row's frozen origin, so app and dw counts by origin agree even after a
  -- master is re-tagged without a restamp; only a fact whose source is missing falls back to its keys.
  IF TG_NARGS = 3 AND TG_ARGV[0] = 'memo' AND TG_ARGV[1] = 'memo_client_uuid' AND TG_ARGV[2] = 'client_uuid' THEN
    SELECT s.data_origin INTO so FROM app.memo s WHERE s.client_uuid = NEW.memo_client_uuid AND s.business_date = NEW.business_date;
    NEW.data_origin := coalesce(so, app.derive_data_origin(to_jsonb(NEW)));
  ELSIF TG_NARGS = 3 AND TG_ARGV[0] = 'visit' AND TG_ARGV[1] = 'visit_client_uuid' AND TG_ARGV[2] = 'client_uuid' THEN
    SELECT s.data_origin INTO so FROM app.visit s WHERE s.client_uuid = NEW.visit_client_uuid AND s.business_date = NEW.business_date;
    NEW.data_origin := coalesce(so, app.derive_data_origin(to_jsonb(NEW)));
  ELSIF TG_NARGS = 3 THEN
    n := to_jsonb(NEW);
    EXECUTE format('SELECT data_origin FROM app.%I WHERE %I = $1 AND business_date = $2', TG_ARGV[0], TG_ARGV[2])
      INTO so USING (n ->> TG_ARGV[1])::uuid, (n ->> 'business_date')::date;
    NEW.data_origin := coalesce(so, app.derive_data_origin(n));
  ELSIF TG_NARGS = 1 THEN
    NEW.data_origin := app.derive_data_origin(to_jsonb(NEW), p_users => ARRAY[TG_ARGV[0]]);
  ELSE
    NEW.data_origin := app.derive_data_origin(to_jsonb(NEW));
  END IF;
  RETURN NEW;
END $$;
