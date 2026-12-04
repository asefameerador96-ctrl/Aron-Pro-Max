-- V0367 offer groups and re-issue (lane promo-engine-2, D-PROMO2-07, contract 1.59.0). Forward-only; no data change.
-- app.offer_group names an offer group (app.offer.group_code, free text since V0003): the name the Promotion Report prints in its Brand column and the memo prints for the
-- group. A group with no row here is shown by its code. One row per code, edited in place by the Promotion Portal Owner (audited by the API).
-- app.offer.reissued_from_offer_id: the offer this one was re-issued from (the same rule for a new period); null for an offer made from scratch. The foreign key is added
-- NOT VALID (squawk rule) and validated by V0369.
SET lock_timeout = '5s';

CREATE TABLE app.offer_group (
  group_code  text PRIMARY KEY CHECK (length(group_code) BETWEEN 1 AND 40),
  name_en     text NOT NULL CHECK (length(name_en) BETWEEN 1 AND 120),
  name_bn     text CHECK (length(name_bn) BETWEEN 1 AND 120),
  version     int NOT NULL DEFAULT 1 CHECK (version >= 1),
  created_at  timestamptz NOT NULL DEFAULT now(),
  updated_at  timestamptz NOT NULL DEFAULT now(),
  created_by  bigint,
  updated_by  bigint
);

COMMENT ON TABLE app.offer_group IS 'Display name of an offer group (app.offer.group_code): the Brand column of the Promotion Report and the group name on the memo; a group with no row is shown by its code.
owner: backend:masterdata | capture: ONLINE | retention: master | pii: none';
COMMENT ON COLUMN app.offer_group.group_code IS 'The group code, as written on app.offer.group_code.';
COMMENT ON COLUMN app.offer_group.name_en IS 'English name of the group (a brand, product or promotion name).';
COMMENT ON COLUMN app.offer_group.name_bn IS 'Bangla name of the group; null when none was entered.';
COMMENT ON COLUMN app.offer_group.version IS 'Optimistic-lock row version; rises by one on every change.';
COMMENT ON COLUMN app.offer_group.created_at IS 'When the row was created (UTC).';
COMMENT ON COLUMN app.offer_group.updated_at IS 'When the row was last changed (UTC).';
COMMENT ON COLUMN app.offer_group.created_by IS 'User who created the row (app.app_user id).';
COMMENT ON COLUMN app.offer_group.updated_by IS 'User who last changed the row (app.app_user id).';

ALTER TABLE app.offer ADD COLUMN reissued_from_offer_id bigint;
ALTER TABLE app.offer ADD CONSTRAINT offer_reissued_from_fk FOREIGN KEY (reissued_from_offer_id) REFERENCES app.offer(id) NOT VALID;
COMMENT ON COLUMN app.offer.reissued_from_offer_id IS 'The offer this one was re-issued from (the same rule for a new period, V0367); null for an offer made from scratch.';

SELECT app.apply_db_role_grants();
