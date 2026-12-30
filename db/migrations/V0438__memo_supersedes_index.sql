-- V0438 (lane portal-parity): the link from an edited memo back to the one it replaced gets an index.
-- Nineteen server reads ask "was this memo replaced?" (NOT EXISTS on supersedes_client_uuid); without an index each one read every memo of every month. With three months of
-- real volume loaded, the Astha part of the SR's route data alone passed the 15 s statement limit and no SR could refresh. Edits are few, so the index is small.
-- forward-only; on the partitioned parent, so every later month gets it too. Building it holds writes to app.memo for the scan (seconds per loaded month).
SET lock_timeout = '5s';

CREATE INDEX memo_supersedes ON app.memo (supersedes_client_uuid) WHERE supersedes_client_uuid IS NOT NULL;
