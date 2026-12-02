-- V0222 cross-SKU free goods on an offer version (lane promo-mechanics, D-PROMO-MECH-01, contract 1.36.0). Forward-only; no data change, no new column, no view change.
-- A free_qty version may state `{"cross_sku":true}` in the existing app.offer_version.rule jsonb: the reward SKU is a DIFFERENT product from the bought line (buy A, get B free).
-- Absent or false (every version stored before this) keeps the same-SKU rule of D-PROMO-V1-03. The server validates the rest at save and publish; the database only keeps the shape
-- coherent: the member is a JSON boolean, and only a free_qty version carries it (the calculator would ignore it anywhere else, so the database refuses it).
-- A CHECK passes on NULL, so a version with no such member is untouched.
SET lock_timeout = '5s';

ALTER TABLE app.offer_version
  ADD CONSTRAINT offer_version_cross_sku_shape CHECK (
    rule -> 'cross_sku' IS NULL
    OR (COALESCE(jsonb_typeof(rule -> 'cross_sku') = 'boolean', false) AND offer_type = 'free_qty')) NOT VALID;
-- NOT VALID here (squawk: NOT VALID and VALIDATE in one transaction would block reads); V0223 validates it. A NOT VALID CHECK already applies to every new row, and the table is append-only.
