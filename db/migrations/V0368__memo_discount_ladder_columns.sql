-- V0368 ladder members of a memo promotion row (lane promo-engine-2, D-PROMO2-02..06, contract 1.59.0). Forward-only; no data change; every column is nullable with no
-- default (no table rewrite), and a row of an older app or an older offer type leaves them all null.
--   tier_no         the 1-based tier of the ladder that paid the row
--   prize_no        the 1-based entry of the tier's prize list the draw picked (a prize row only)
--   gift_id         the gift a gift row gave (kind free_goods, no SKU, value 0, qty_base = pieces; a gift has no memo line)
--   prior_qty_base  day-total basis: the outlet's earlier qualifying quantity of the business day the phone computed the row with
--   prior_value_mtk daily cap: the cash the outlet already got that day from the offer group, as the phone computed the row with
-- The server re-check recomputes the row from these stated numbers. The CHECK and the foreign key are NOT VALID here (squawk rule) and validated by V0369.
SET lock_timeout = '5s';

ALTER TABLE app.memo_discount ADD COLUMN tier_no smallint;
ALTER TABLE app.memo_discount ADD COLUMN prize_no smallint;
ALTER TABLE app.memo_discount ADD COLUMN gift_id bigint;
ALTER TABLE app.memo_discount ADD COLUMN prior_qty_base bigint;
ALTER TABLE app.memo_discount ADD COLUMN prior_value_mtk bigint;
ALTER TABLE app.memo_discount ADD CONSTRAINT memo_discount_gift_fk FOREIGN KEY (gift_id) REFERENCES app.gift(id) NOT VALID;
ALTER TABLE app.memo_discount
  ADD CONSTRAINT memo_discount_ladder_shape CHECK (
    (tier_no IS NULL OR tier_no BETWEEN 1 AND 20)
    AND (prize_no IS NULL OR (prize_no BETWEEN 1 AND 6 AND tier_no IS NOT NULL))
    AND (gift_id IS NULL OR (kind = 'free_goods' AND sku_id IS NULL AND value_mtk = 0 AND tier_no IS NOT NULL))
    AND (prior_qty_base IS NULL OR (prior_qty_base >= 0 AND tier_no IS NOT NULL))
    AND (prior_value_mtk IS NULL OR (prior_value_mtk >= 0 AND tier_no IS NOT NULL))) NOT VALID;

COMMENT ON COLUMN app.memo_discount.tier_no IS 'Ladder offer: the 1-based tier that paid this row (V0368); null on a row of any other offer type.';
COMMENT ON COLUMN app.memo_discount.prize_no IS 'Ladder offer: the 1-based entry of the tier''s prize list the draw picked (V0368); null when the row is not a prize.';
COMMENT ON COLUMN app.memo_discount.gift_id IS 'Ladder offer: the gift (app.gift) a gift row gave; the row is then free_goods with no SKU, value 0 and qty_base in pieces (V0368).';
COMMENT ON COLUMN app.memo_discount.prior_qty_base IS 'Ladder on the day total: the outlet''s earlier qualifying quantity of the business day, in base units, as the phone computed the row with (V0368).';
COMMENT ON COLUMN app.memo_discount.prior_value_mtk IS 'Capped ladder: the cash in milli-taka the outlet already got that business day from the offer group, as the phone computed the row with (V0368).';

SELECT app.apply_db_role_grants();
