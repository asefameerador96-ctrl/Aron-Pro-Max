-- V0227 validates the two V0226 constraints (added NOT VALID; separate transaction, squawk rule).

SET lock_timeout = '5s';

ALTER TABLE app.sync_quarantine VALIDATE CONSTRAINT sync_quarantine_code_check;
ALTER TABLE app.outlet_request_event VALIDATE CONSTRAINT outlet_request_event_event_check;
