-- D-WEBPORTAL-10 (reconcile rows 53, 68, 93): the vendor's TSO verifies and decides the same outlet request, so the table check that the decider differs from the
-- verifier (V0007) is relaxed. The requester is still never the verifier or the decider; the API keeps verifier <> decider for every role except the TSO.
SET lock_timeout = '5s';

DO $$
DECLARE c text;
BEGIN
  FOR c IN SELECT conname FROM pg_constraint
            WHERE conrelid = 'app.outlet_change_request'::regclass AND contype = 'c'
              AND pg_get_constraintdef(oid) LIKE '%decided_by%' AND pg_get_constraintdef(oid) LIKE '%verified_by%' LOOP
    EXECUTE format('ALTER TABLE app.outlet_change_request DROP CONSTRAINT %I', c);
  END LOOP;
END $$;
-- app.outlet_change_request holds a few thousand rows at most: the scan of one cheap CHECK inside the lock_timeout is the cheapest correct form.
-- squawk-ignore constraint-missing-not-valid
ALTER TABLE app.outlet_change_request ADD CONSTRAINT outlet_change_request_decider_not_requester
  CHECK (decided_by IS NULL OR decided_by <> user_id);
