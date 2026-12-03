-- V0306 campaign caps and budgets: GENERIC STORAGE ONLY, inactive (lane promo-portal, D-PROMO-PORTAL-03; contract 1.53.0).
-- The vendor rule for an offer cap or a budget is not stated (docs/reference/apsis-calculation-logic-2026-12.md), so nothing is enforced:
-- the portal stores the fields a business user enters, shows them as "not active", and no phone, bundle, memo or server re-check reads them.
-- `enforced` is pinned to false by a CHECK: turning a cap on needs a later migration and the owner's rule, never a data change.
SET lock_timeout = '5s';

CREATE TABLE app.campaign_limit (
  campaign_id      bigint PRIMARY KEY REFERENCES app.campaign(id),
  cap_kind         text CHECK (cap_kind IN ('uses_per_outlet', 'value_per_outlet', 'once_per_outlet')),
  cap_value        bigint CHECK (cap_value >= 1),
  cap_reset        text CHECK (cap_reset IN ('daily', 'weekly', 'monthly')),
  budget_mtk       bigint CHECK (budget_mtk >= 1),
  budget_qty_base  bigint CHECK (budget_qty_base >= 1),
  enforced         boolean NOT NULL DEFAULT false CHECK (enforced = false),
  updated_by       bigint REFERENCES app.app_user(id),
  updated_at       timestamptz NOT NULL DEFAULT now(),
  CHECK (cap_kind IS NOT NULL OR (cap_value IS NULL AND cap_reset IS NULL)),
  CHECK (cap_kind IS NULL OR cap_kind = 'once_per_outlet' OR cap_value IS NOT NULL)
);
CREATE INDEX campaign_limit_updated_by ON app.campaign_limit (updated_by);

COMMENT ON TABLE app.campaign_limit IS 'Cap and budget fields of a campaign, stored but NOT enforced (the vendor rule is not stated, V0306): no phone, bundle, memo or server check reads them. enforced is pinned to false.
owner: backend:masterdata | capture: ONLINE | retention: master | pii: none';
COMMENT ON COLUMN app.campaign_limit.campaign_id IS 'Campaign (app.campaign); one row per campaign.';
COMMENT ON COLUMN app.campaign_limit.cap_kind IS 'Per-outlet cap kind: uses_per_outlet (number of uses), value_per_outlet (milli-taka) or once_per_outlet; null = no cap entered.';
COMMENT ON COLUMN app.campaign_limit.cap_value IS 'Cap size: a count for uses_per_outlet, integer milli-taka for value_per_outlet; null for once_per_outlet or no cap.';
COMMENT ON COLUMN app.campaign_limit.cap_reset IS 'How often the per-outlet cap resets: daily, weekly or monthly; null = never.';
COMMENT ON COLUMN app.campaign_limit.budget_mtk IS 'Overall budget of the campaign in integer milli-taka; null = none entered.';
COMMENT ON COLUMN app.campaign_limit.budget_qty_base IS 'Overall budget of the campaign in base units; null = none entered.';
COMMENT ON COLUMN app.campaign_limit.enforced IS 'Always false: the values are stored for the owner''s later rule and nothing enforces them.';
COMMENT ON COLUMN app.campaign_limit.updated_by IS 'User who last saved the fields.';
COMMENT ON COLUMN app.campaign_limit.updated_at IS 'UTC instant the fields were last saved.';

SELECT app.apply_db_role_grants();
