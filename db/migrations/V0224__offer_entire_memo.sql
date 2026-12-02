-- V0224 Entire Memo offers (lane promo-mechanics, D-PROMO-MECH-01, contract 1.36.0). Forward-only; no data change, no new column, no view change.
-- A memo-level offer (app.offer_version.level = 'memo', already allowed since V0003) is a percent (discount_bp) or an amount off the whole memo (discount_mtk_per_unit, at memo level
-- the whole amount off) once a memo QUANTITY (threshold_qty_base) and/or a memo VALUE is met. The value threshold is stored in the existing rule jsonb:
--   {"min_memo_value_mtk": 1000000}     (integer milli-taka; only on a memo-level version)
-- The server validates the rest at save and publish (type, no tiers, at least one threshold); the database only keeps the member coherent: a JSON number, memo level only.
-- A CHECK passes on NULL, so a version with no such member is untouched.
SET lock_timeout = '5s';

ALTER TABLE app.offer_version
  ADD CONSTRAINT offer_version_memo_min_shape CHECK (
    rule -> 'min_memo_value_mtk' IS NULL
    OR (COALESCE(jsonb_typeof(rule -> 'min_memo_value_mtk') = 'number', false) AND level = 'memo')) NOT VALID;
-- NOT VALID here (squawk: NOT VALID and VALIDATE in one transaction would block reads); V0225 validates it. A NOT VALID CHECK already applies to every new row, and the table is append-only.
