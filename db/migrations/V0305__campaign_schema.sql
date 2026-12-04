-- V0305 campaign portal, schema (lane promo-portal, D-PROMO-PORTAL-01..; D-OWNER-CONFIG-PORTALS-01; contract 1.53.0).
-- A campaign is a first-class object that groups offers (app.offer): a name, a period, a geography scope (wing, division, territory, zone,
-- route), an outlet sub-channel set and a product (SKU, variant, brand, category) set. It goes live through the approval engine (subject
-- `campaign_publish`); under the default `direct` policy nothing changes for a standalone offer, which keeps its own draft -> active -> inactive flow.
-- 1. app.campaign: the header, a status (draft, pending, approved, paused, ended) and a row version (If-Match).
-- 2. app.campaign_offer: the member offers; an offer belongs to at most ONE open campaign (partial unique index on released_at IS NULL).
-- 3. app.campaign_scope, app.campaign_product: the declared scope and product set (empty = everywhere, all products).
-- 4. app.campaign_event: the append-only change history (who, what, why, which approval request), idempotent by request_uuid.
-- 5. app.campaign_pause: the business-date intervals a campaign was paused; the bundle leaves a paused campaign's offers out and the server
--    re-check never holds a memo of a paused day against its offer.
-- Nothing in the memo, the print or the phone changes for an offer that is in no campaign.
SET lock_timeout = '5s';

CREATE TABLE app.campaign (
  id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  code          text NOT NULL UNIQUE CHECK (code ~ '^[A-Za-z0-9][A-Za-z0-9_-]{0,39}$'),
  name_en       text NOT NULL CHECK (length(name_en) BETWEEN 1 AND 200),
  name_bn       text CHECK (length(name_bn) BETWEEN 1 AND 200),
  valid_from    date NOT NULL,
  valid_to      date NOT NULL,
  status        text NOT NULL DEFAULT 'draft' CHECK (status IN ('draft', 'pending', 'approved', 'paused', 'ended')),
  version       int  NOT NULL DEFAULT 1 CHECK (version >= 1),
  cloned_from   bigint REFERENCES app.campaign(id),
  created_by    bigint NOT NULL REFERENCES app.app_user(id),
  updated_by    bigint REFERENCES app.app_user(id),
  created_at    timestamptz NOT NULL DEFAULT now(),
  updated_at    timestamptz NOT NULL DEFAULT now(),
  CHECK (valid_to >= valid_from)
);
CREATE INDEX campaign_cloned_from ON app.campaign (cloned_from);
CREATE INDEX campaign_created_by ON app.campaign (created_by);
CREATE INDEX campaign_updated_by ON app.campaign (updated_by);
CREATE INDEX campaign_status_period ON app.campaign (status, valid_from, valid_to);

CREATE TABLE app.campaign_offer (
  campaign_id   bigint NOT NULL REFERENCES app.campaign(id),
  offer_id      bigint NOT NULL REFERENCES app.offer(id),
  added_by      bigint NOT NULL REFERENCES app.app_user(id),
  added_at      timestamptz NOT NULL DEFAULT now(),
  released_at   timestamptz,
  PRIMARY KEY (campaign_id, offer_id)
);
-- squawk-ignore require-concurrent-index-creation
CREATE UNIQUE INDEX campaign_offer_one_open ON app.campaign_offer (offer_id) WHERE released_at IS NULL;
CREATE INDEX campaign_offer_added_by ON app.campaign_offer (added_by);

CREATE TABLE app.campaign_scope (
  campaign_id   bigint NOT NULL REFERENCES app.campaign(id),
  node_type     text NOT NULL CHECK (node_type IN ('wing', 'division', 'territory', 'zone', 'route', 'sub_channel')),
  node_id       bigint NOT NULL CHECK (node_id >= 1),
  PRIMARY KEY (campaign_id, node_type, node_id)
);

CREATE TABLE app.campaign_product (
  campaign_id   bigint NOT NULL REFERENCES app.campaign(id),
  product_level text NOT NULL CHECK (product_level IN ('category', 'brand', 'variant', 'sku')),
  product_id    bigint NOT NULL CHECK (product_id >= 1),
  PRIMARY KEY (campaign_id, product_level, product_id)
);

CREATE TABLE app.campaign_event (
  id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  campaign_id   bigint NOT NULL REFERENCES app.campaign(id),
  event         text NOT NULL CHECK (event IN ('create', 'edit', 'submit', 'approve', 'reject', 'withdraw', 'publish', 'pause', 'resume', 'end', 'clone', 'discard')),
  from_status   text CHECK (from_status IN ('draft', 'pending', 'approved', 'paused', 'ended')),
  to_status     text NOT NULL CHECK (to_status IN ('draft', 'pending', 'approved', 'paused', 'ended')),
  actor         bigint NOT NULL REFERENCES app.app_user(id),
  reason        text NOT NULL CHECK (length(reason) BETWEEN 10 AND 500),
  request_uuid  uuid UNIQUE,
  result_row_version int CHECK (result_row_version >= 1),
  approval_request_id bigint REFERENCES app.approval_request(id),
  detail        jsonb NOT NULL DEFAULT '{}'::jsonb CHECK (jsonb_typeof(detail) = 'object'),
  business_date date NOT NULL,
  at            timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX campaign_event_campaign ON app.campaign_event (campaign_id, at);
CREATE INDEX campaign_event_actor ON app.campaign_event (actor);
CREATE INDEX campaign_event_request ON app.campaign_event (approval_request_id);

CREATE TABLE app.campaign_pause (
  id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  campaign_id   bigint NOT NULL REFERENCES app.campaign(id),
  paused_on     date NOT NULL,
  resumed_on    date,
  CHECK (resumed_on IS NULL OR resumed_on >= paused_on)
);
CREATE INDEX campaign_pause_campaign ON app.campaign_pause (campaign_id);
-- squawk-ignore require-concurrent-index-creation
CREATE UNIQUE INDEX campaign_pause_one_open ON app.campaign_pause (campaign_id) WHERE resumed_on IS NULL;

CREATE TRIGGER campaign_event_append_only BEFORE UPDATE OR DELETE ON app.campaign_event FOR EACH ROW EXECUTE FUNCTION app.deny_mutation();
-- TRUNCATE skips row triggers: a statement trigger and the revoked privilege close it (V0074 pattern).
CREATE TRIGGER campaign_event_no_truncate BEFORE TRUNCATE ON app.campaign_event FOR EACH STATEMENT EXECUTE FUNCTION app.deny_mutation();
REVOKE UPDATE, DELETE, TRUNCATE ON app.campaign_event FROM PUBLIC;
UPDATE app.db_role_grant SET except_tables = except_tables || '{campaign_event}'::text[]
 WHERE role = 'api_rw' AND schema_name = 'app' AND object = '*/update'
   AND NOT ('campaign_event' = ANY (except_tables));

-- ---------- data dictionary ----------
COMMENT ON TABLE app.campaign IS 'A campaign groups offers (app.offer) under one name, period, geography scope, sub-channel set and product set. It goes live through the approval engine (subject campaign_publish); under the default direct policy a SUPERADMIN who is not a maker publishes it. Paused is reversible, ended is final (V0305).
owner: backend:masterdata | capture: ONLINE | retention: master | pii: none';
COMMENT ON COLUMN app.campaign.id IS 'Server surrogate key.';
COMMENT ON COLUMN app.campaign.code IS 'Stable business code of the campaign, 1 to 40 characters; unique.';
COMMENT ON COLUMN app.campaign.name_en IS 'English name, 1 to 200 characters.';
COMMENT ON COLUMN app.campaign.name_bn IS 'Bangla name; null when none.';
COMMENT ON COLUMN app.campaign.valid_from IS 'First business date (Asia/Dhaka) of the campaign; every member offer must lie inside the period.';
COMMENT ON COLUMN app.campaign.valid_to IS 'Last business date (Asia/Dhaka, inclusive) of the campaign.';
COMMENT ON COLUMN app.campaign.status IS 'draft (being prepared), pending (an approval request waits), approved (published: its offers are active; before valid_from it is scheduled), paused (reversible: the offers leave the bundle) or ended (final).';
COMMENT ON COLUMN app.campaign.version IS 'Row version (the ETag, If-Match); grows with every change of the header, the scope, the product set, the members or the status.';
COMMENT ON COLUMN app.campaign.cloned_from IS 'Campaign this one was cloned from; null when it was made from scratch.';
COMMENT ON COLUMN app.campaign.created_by IS 'User (app.app_user) who created the campaign; counts as a maker of it.';
COMMENT ON COLUMN app.campaign.updated_by IS 'User who last changed the campaign.';
COMMENT ON COLUMN app.campaign.created_at IS 'UTC instant the campaign was created.';
COMMENT ON COLUMN app.campaign.updated_at IS 'UTC instant the campaign row last changed.';

COMMENT ON TABLE app.campaign_offer IS 'The offers (app.offer) that belong to a campaign. An offer belongs to at most one open campaign (released_at null); a discarded draft campaign releases its offers.
owner: backend:masterdata | capture: ONLINE | retention: master | pii: none';
COMMENT ON COLUMN app.campaign_offer.campaign_id IS 'Campaign (app.campaign).';
COMMENT ON COLUMN app.campaign_offer.offer_id IS 'Member offer (app.offer).';
COMMENT ON COLUMN app.campaign_offer.added_by IS 'User who added the offer to the campaign.';
COMMENT ON COLUMN app.campaign_offer.added_at IS 'UTC instant the offer was added.';
COMMENT ON COLUMN app.campaign_offer.released_at IS 'UTC instant the offer left the campaign (a discarded draft); null while it is a member.';

COMMENT ON TABLE app.campaign_scope IS 'Geography and sub-channel scope declared for a campaign; empty = everywhere. Every member offer must lie inside it.
owner: backend:masterdata | capture: ONLINE | retention: master | pii: none';
COMMENT ON COLUMN app.campaign_scope.campaign_id IS 'Campaign (app.campaign).';
COMMENT ON COLUMN app.campaign_scope.node_type IS 'wing, division, territory, zone, route or sub_channel.';
COMMENT ON COLUMN app.campaign_scope.node_id IS 'Id of the node in its own table (app.wing, app.division, app.territory, app.zone, app.route or app.sub_channel).';

COMMENT ON TABLE app.campaign_product IS 'Product set declared for a campaign (category, brand, variant or SKU); empty = all products. Every member offer must lie inside it.
owner: backend:masterdata | capture: ONLINE | retention: master | pii: none';
COMMENT ON COLUMN app.campaign_product.campaign_id IS 'Campaign (app.campaign).';
COMMENT ON COLUMN app.campaign_product.product_level IS 'category, brand, variant or sku.';
COMMENT ON COLUMN app.campaign_product.product_id IS 'Id in app.product_node (category, brand, variant) or app.sku.';

COMMENT ON TABLE app.campaign_event IS 'Append-only change history of a campaign: what happened, from and to which status, who, why, and the approval request when there was one. The request UUID makes a retried call idempotent.
owner: backend:masterdata | capture: ONLINE | retention: audit | pii: none';
COMMENT ON COLUMN app.campaign_event.id IS 'Server surrogate key.';
COMMENT ON COLUMN app.campaign_event.campaign_id IS 'Campaign (app.campaign).';
COMMENT ON COLUMN app.campaign_event.event IS 'create, edit, submit, approve, reject, withdraw, publish (direct policy), pause, resume, end, clone or discard.';
COMMENT ON COLUMN app.campaign_event.from_status IS 'Status before; null for create.';
COMMENT ON COLUMN app.campaign_event.to_status IS 'Status after.';
COMMENT ON COLUMN app.campaign_event.actor IS 'User (app.app_user) who acted; for approve and reject the checker.';
COMMENT ON COLUMN app.campaign_event.reason IS 'Why, 10 to 500 characters, mandatory.';
COMMENT ON COLUMN app.campaign_event.request_uuid IS 'Client-generated UUID of the call; unique, so a retried call returns this row instead of acting twice; null for events the approval engine caused.';
COMMENT ON COLUMN app.campaign_event.result_row_version IS 'Row version (ETag) the campaign had right after this event; a replay answers with it.';
COMMENT ON COLUMN app.campaign_event.approval_request_id IS 'Approval request (app.approval_request) behind a submit, approve, reject or withdraw; null otherwise.';
COMMENT ON COLUMN app.campaign_event.detail IS 'Small JSON object with the facts of the event (counts, the offers made active or ended); no personal text.';
COMMENT ON COLUMN app.campaign_event.business_date IS 'Asia/Dhaka business date of the event.';
COMMENT ON COLUMN app.campaign_event.at IS 'UTC instant of the event.';

COMMENT ON TABLE app.campaign_pause IS 'The business-date intervals a campaign was paused. The bundle leaves a paused campaign''s offers out; the server re-check does not hold a memo of a paused day against its offer.
owner: backend:masterdata | capture: ONLINE | retention: master | pii: none';
COMMENT ON COLUMN app.campaign_pause.id IS 'Server surrogate key.';
COMMENT ON COLUMN app.campaign_pause.campaign_id IS 'Campaign (app.campaign).';
COMMENT ON COLUMN app.campaign_pause.paused_on IS 'First business date (Asia/Dhaka) of the pause.';
COMMENT ON COLUMN app.campaign_pause.resumed_on IS 'Business date the campaign resumed (the last paused day is inclusive); null while paused.';

SELECT app.apply_db_role_grants();
