-- V0353 expiry of a temporary password (lane real-accounts, D-REAL-ACCOUNTS-07).
-- cfg.auth.temp_password_ttl_h was only echoed in the answer of an admin create or reset: nothing refused a temporary password after it. This column makes
-- the lifetime real. It is set wherever a temporary password is issued (the admin create and reset actions, the first-password batch, the SUPERADMIN
-- bootstrap) and cleared when the user changes the password. The login refuses a temporary password (must_change_password) whose expiry has passed exactly
-- like a wrong password. NULL means no expiry: every row that exists before this migration keeps working as it did (nothing is backfilled).
-- Nullable, no default: the ADD COLUMN is a catalogue change only and takes its lock for an instant.
SET lock_timeout = '5s';

ALTER TABLE app.app_user ADD COLUMN temp_password_expires_at timestamptz;

COMMENT ON COLUMN app.app_user.temp_password_expires_at IS 'UTC time after which the temporary password (must_change_password) is refused at login; null means no expiry. Set when a temporary password is issued, cleared when the user changes the password (V0353).';

SELECT app.apply_db_role_grants();
