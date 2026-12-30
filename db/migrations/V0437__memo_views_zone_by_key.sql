-- V0437 (lane portal-parity): dw.v_memo_flags and dw.v_memo_promotion find the zone of a memo by its key. Same columns, same rows, same figures.
-- The lateral that works out a memo's route and zone was folded into the join with app.zone, so a query for one wing compared every memo with every zone of the wing (a
-- promotion report of one wing and month: over 2 minutes). OFFSET 0 keeps the lateral a step of its own, and the zone join is an equality again (13 seconds).
-- forward-only; views only; the column list is unchanged, so dw.view_contract_version() stays.
SET lock_timeout = '5s';

CREATE OR REPLACE VIEW dw.v_memo_flags AS
 SELECT m.id AS memo_id,
    m.client_uuid AS memo_client_uuid,
    m.family_uuid AS memo_family_uuid,
    m.memo_no,
    m.business_date,
    m.status,
    m.user_id,
    m.outlet_id,
    o.code AS outlet_code,
    o.name AS outlet_name,
    s.route_id,
    z.id AS zone_id,
    z.territory_id,
    t.division_id,
    d.wing_id,
    m.gross_mtk,
    m.server_flags AS flags,
    m.received_at AS stored_at,
    m.voided_at,
    m.data_origin,
    m.status = 'active'::text AND m.voided_at IS NULL AND m.line_count > 0 AS is_effective
   FROM app.memo m
     JOIN app.outlet o ON o.id = m.outlet_id
     LEFT JOIN LATERAL ( SELECT COALESCE(m.route_id, p.route_id, o.route_id) AS route_id,
            COALESCE(m.zone_id, app.route_zone_on(p.route_id, m.business_date), ( SELECT r.zone_id
                   FROM app.route r
                  WHERE r.id = p.route_id), o.zone_id) AS zone_id
           FROM ( SELECT ( SELECT h.route_id
                           FROM app.outlet_placement_history h
                          WHERE m.route_id IS NULL AND h.outlet_id = m.outlet_id AND h.valid_from <= m.business_date AND (h.valid_to IS NULL OR h.valid_to > m.business_date)) AS route_id) p
          OFFSET 0) s ON true
     LEFT JOIN app.zone z ON z.id = s.zone_id
     LEFT JOIN app.territory t ON t.id = z.territory_id
     LEFT JOIN app.division d ON d.id = t.division_id
  WHERE m.server_flags <> '{}'::text[];

CREATE OR REPLACE VIEW dw.v_memo_promotion AS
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
    OFFSET 0
  ) s ON true
  LEFT JOIN app.zone z ON z.id = s.zone_id
  LEFT JOIN app.territory t ON t.id = z.territory_id
  LEFT JOIN app.division dv ON dv.id = t.division_id
  LEFT JOIN app.sku k ON k.id = d.sku_id
  LEFT JOIN app.product_node pv ON pv.id = k.variant_id
  LEFT JOIN app.product_node b ON b.id = pv.parent_id
 WHERE d.kind IN ('offer', 'free_goods');
