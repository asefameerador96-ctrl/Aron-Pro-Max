-- V0370 dw.v_memo_promotion_tier: the ladder members of a memo promotion row (lane promo-engine-2, contract 1.59.0). An ADDITIVE view (dw.v_memo_promotion is unchanged: a
-- stable view never gains a column in the middle and must end with is_effective): one row per row of dw.v_memo_promotion, joined on discount_id, with the tier, the prize
-- entry, the gift, the quantity the offer was measured on and the stated priors. Every ladder member is null on a row of an older offer type. No names (dw carries none).
-- forward-only; a VIEW only. dw.view_contract_version() 1.15 -> 1.16; the hash line of DwViewContractTest and docs/dw-view-contract.md follow in the same head.
SET lock_timeout = '5s';

CREATE VIEW dw.v_memo_promotion_tier AS
SELECT d.id AS discount_id, d.tier_no, d.prize_no, d.gift_id, d.basis_qty_base, d.prior_qty_base, d.prior_value_mtk,
       m.data_origin, (m.status = 'active' AND m.voided_at IS NULL AND d.voided_at IS NULL) AS is_effective
  FROM app.memo_discount d
  JOIN app.memo m ON m.client_uuid = d.memo_client_uuid AND m.business_date = d.business_date
 WHERE d.kind IN ('offer', 'free_goods');

COMMENT ON VIEW dw.v_memo_promotion_tier IS 'Stable view: the ladder members of each promotion row of a memo (join dw.v_memo_promotion on discount_id): tier, prize entry, gift, measured quantity and the stated priors; all null on a row of an older offer type.
owner: worker | capture: SERVER | retention: event_fact | pii: none';
COMMENT ON COLUMN dw.v_memo_promotion_tier.discount_id IS 'Row (app.memo_discount id); the key of dw.v_memo_promotion.';
COMMENT ON COLUMN dw.v_memo_promotion_tier.tier_no IS '1-based tier of the ladder offer that paid the row; null for another offer type.';
COMMENT ON COLUMN dw.v_memo_promotion_tier.prize_no IS '1-based entry of the tier''s prize list the draw picked; null when the row is not a prize.';
COMMENT ON COLUMN dw.v_memo_promotion_tier.gift_id IS 'Gift (app.gift) a gift row gave; null otherwise.';
COMMENT ON COLUMN dw.v_memo_promotion_tier.basis_qty_base IS 'Bought quantity in base units the offer was measured on for this row.';
COMMENT ON COLUMN dw.v_memo_promotion_tier.prior_qty_base IS 'Day-total ladder: the outlet''s earlier qualifying quantity of the day, as stated by the phone; null otherwise.';
COMMENT ON COLUMN dw.v_memo_promotion_tier.prior_value_mtk IS 'Capped ladder: the cash in milli-taka the outlet already got that day from the offer group, as stated by the phone; null otherwise.';
COMMENT ON COLUMN dw.v_memo_promotion_tier.data_origin IS 'Origin of the memo (app.memo.data_origin, stamped at capture).';
COMMENT ON COLUMN dw.v_memo_promotion_tier.is_effective IS 'True when the row counts: the memo is active and not data-voided and the row itself is not voided.';

CREATE OR REPLACE FUNCTION dw.view_contract_version() RETURNS text
LANGUAGE sql IMMUTABLE
AS $$ SELECT '1.16' $$;

SELECT app.apply_db_role_grants();
