-- The API reviews risk signals (status) and an upload that raises the same signal again merges it (severity, score, evidence); its login could only add rows, so both failed with
-- "permission denied for table risk_signal". Only the columns the code writes. A direct grant: nothing else changes and no table is locked.
INSERT INTO app.db_role_grant (role, schema_name, object, privileges, only_columns, note) VALUES
  ('api_rw', 'app', 'risk_signal', 'UPDATE', '{status,subject_id,severity,score,evidence,updated_at}', 'review of a signal, and the merge of a repeated one (V0432)');
GRANT UPDATE (status, subject_id, severity, score, evidence, updated_at) ON app.risk_signal TO api_rw;
