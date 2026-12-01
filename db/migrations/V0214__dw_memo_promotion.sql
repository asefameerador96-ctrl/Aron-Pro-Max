-- V0214 dw.v_memo_promotion: the stable surface of the promotions applied on memos (D-OWNER-PROMO-01, lane S-PROMO1, contract 1.30.0 `getPromotionReport`).
-- One row per memo_discount row of kind `offer` or `free_goods` (the offer discount of a line and the free goods an offer gave), with the memo's scope keys frozen the same way
-- as dw.v_memo_flags (the memo's own route and zone, else the outlet's placement on the business date), the SKU's brand and the offer version applied. Voided, superseded and
-- data-voided rows stay with their status; is_effective is true only for a row of an ACTIVE, non-voided memo whose own row is not voided (an ordinary total counts these).
-- No names and no memo number (dw carries no personal data): the endpoint resolves offer titles itself. forward-only; a VIEW only, no table, no data change.
-- dw.view_contract_version() 1.10 -> 1.11 (additive view); the hash line of DwViewContractTest and docs/dw-view-contract.md follow in the same head.
SET lock_timeout = '5s';

CREATE VIEW dw.v_memo_promotion AS
SELECT d.id AS discount_id, m.id AS memo_id, m.client_uuid AS memo_client_uuid, m.business_date, m.status, m.user_id, m.outlet_id,
       s.route_id, z.id AS zone_id, z.territory_id, t.division_id, dv.wing_id,
       d.kind, d.offer_id, d.offer_version_id, d.sku_id, b.id AS brand_id, d.qty_base, d.value_mtk, d.line_no,
       m.data_origin, (m.status = 'active' AND m.voided_at IS NULL AND d.voided_at IS NULL) AS is_effective
  FROM app.memo_discount d
  JOIN app.memo m ON m.client_uuid = d.memo_client_uuid AND m.business_date = d.business_date
  JOIN app.outlet o ON o.id = m.outlet_id
  LEFT JOIN LATERAL (
    SELECT coalesce(m.route_id, p.route_id, o.route_id) AS route_id,
           coalesce(m.zone_id,
                    app.route_zone_on(p.route_id, m.business_date),
                    (SELECT r.zone_id FROM app.route r WHERE r.id = p.route_id),
                    o.zone_id) AS zone_id
      FROM (SELECT (SELECT h.route_id FROM app.outlet_placement_history h
                     WHERE m.route_id IS NULL AND h.outlet_id = m.outlet_id AND h.valid_from <= m.business_date
                       AND (h.valid_to IS NULL OR h.valid_to > m.business_date)) AS route_id) p
  ) s ON true
  LEFT JOIN app.zone z ON z.id = s.zone_id
  LEFT JOIN app.territory t ON t.id = z.territory_id
  LEFT JOIN app.division dv ON dv.id = t.division_id
  LEFT JOIN app.sku k ON k.id = d.sku_id
  LEFT JOIN app.product_node pv ON pv.id = k.variant_id
  LEFT JOIN app.product_node b ON b.id = pv.parent_id
 WHERE d.kind IN ('offer', 'free_goods');

COMMENT ON VIEW dw.v_memo_promotion IS 'Stable view: one row per promotion row of a memo (an offer discount of a line, or the free goods an offer gave), with the memo scope keys, the SKU brand and the offer version applied; voided and superseded rows stay with their status (an ordinary total counts is_effective rows).
owner: worker | capture: SERVER | retention: event_fact | pii: none';
COMMENT ON COLUMN dw.v_memo_promotion.discount_id IS 'Row (app.memo_discount id).';
COMMENT ON COLUMN dw.v_memo_promotion.memo_id IS 'Memo (app.memo id; with business_date the memo''s key).';
COMMENT ON COLUMN dw.v_memo_promotion.memo_client_uuid IS 'Client-generated UUID of the memo (idempotency key).';
COMMENT ON COLUMN dw.v_memo_promotion.business_date IS 'Asia/Dhaka business date of the memo.';
COMMENT ON COLUMN dw.v_memo_promotion.status IS 'Memo status: active, voided (by a memo void) or superseded (by an edit).';
COMMENT ON COLUMN dw.v_memo_promotion.user_id IS 'User who captured the memo (app.app_user); names are resolved by the API, not in dw.';
COMMENT ON COLUMN dw.v_memo_promotion.outlet_id IS 'Outlet (app.outlet).';
COMMENT ON COLUMN dw.v_memo_promotion.route_id IS 'Route of the memo (its own, else the outlet''s placement on the business date).';
COMMENT ON COLUMN dw.v_memo_promotion.zone_id IS 'Zone of the memo, frozen at the business date as in dw.v_memo_flags.';
COMMENT ON COLUMN dw.v_memo_promotion.territory_id IS 'Territory of the zone (current hierarchy).';
COMMENT ON COLUMN dw.v_memo_promotion.division_id IS 'Division of the territory (current hierarchy).';
COMMENT ON COLUMN dw.v_memo_promotion.wing_id IS 'Wing of the division (current hierarchy).';
COMMENT ON COLUMN dw.v_memo_promotion.kind IS 'offer (the discount of a line) or free_goods (the free units an offer gave, valued at list price and offset by their free line).';
COMMENT ON COLUMN dw.v_memo_promotion.offer_id IS 'Offer (app.offer) applied.';
COMMENT ON COLUMN dw.v_memo_promotion.offer_version_id IS 'Offer version (app.offer_version) applied; immutable, so an old memo always names the exact rule it was priced with.';
COMMENT ON COLUMN dw.v_memo_promotion.sku_id IS 'SKU of the line the offer applied to.';
COMMENT ON COLUMN dw.v_memo_promotion.brand_id IS 'Brand of that SKU (app.product_node); null when the SKU has none.';
COMMENT ON COLUMN dw.v_memo_promotion.qty_base IS 'Quantity in base units: the line quantity for an offer row, the free units for a free_goods row.';
COMMENT ON COLUMN dw.v_memo_promotion.value_mtk IS 'Value in milli-taka: the discount for an offer row, the list value of the free units for a free_goods row.';
COMMENT ON COLUMN dw.v_memo_promotion.line_no IS 'Memo line the row belongs to, when the phone stated it.';
COMMENT ON COLUMN dw.v_memo_promotion.data_origin IS 'Origin of the memo (app.memo.data_origin, stamped at capture).';
COMMENT ON COLUMN dw.v_memo_promotion.is_effective IS 'True when the row counts: the memo is active and not data-voided and the row itself is not voided.';

CREATE OR REPLACE FUNCTION dw.view_contract_version() RETURNS text
LANGUAGE sql IMMUTABLE
AS $$ SELECT '1.11' $$;

SELECT app.apply_db_role_grants();
