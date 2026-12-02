-- Fixture of the `promotion` report (lane reports-master, docs/reports/09-promotion.md) on top of seed_day.sql (Dhaka business date 2026-10-04). Synthetic only.
-- The seed functions pg_temp.memo and pg_temp.line are still in this session. Categories: cigarette (SKU1, SKU2), lighter (SKU3, brand B3), match (SKU4, brand B4).
INSERT INTO app.product_node (level, code, name) VALUES ('category', 'CAT2', 'Lighters'), ('category', 'CAT3', 'Matches');
INSERT INTO app.product_node (level, code, name, parent_id)
  SELECT 'segment', 'SEG2', 'LSeg', id FROM app.product_node WHERE code = 'CAT2' UNION ALL SELECT 'segment', 'SEG3', 'MSeg', id FROM app.product_node WHERE code = 'CAT3';
INSERT INTO app.product_node (level, code, name, parent_id)
  SELECT 'brand', 'B3', 'BrandThree', id FROM app.product_node WHERE code = 'SEG2' UNION ALL SELECT 'brand', 'B4', 'BrandFour', id FROM app.product_node WHERE code = 'SEG3';
INSERT INTO app.product_node (level, code, name, parent_id)
  SELECT 'variant', 'V3', 'Var3', id FROM app.product_node WHERE code = 'B3' UNION ALL SELECT 'variant', 'V4', 'Var4', id FROM app.product_node WHERE code = 'B4';
INSERT INTO app.sku (code, variant_id, category_code, name, short_name, base_unit, base_per_pack, entry_unit_default)
  SELECT 'SKU3', id, 'lighter', 'Sku Three', 'S3', 'piece', 1, 'piece' FROM app.product_node WHERE code = 'V3'
  UNION ALL SELECT 'SKU4', id, 'match', 'Sku Four', 'S4', 'dozen', 1, 'dozen' FROM app.product_node WHERE code = 'V4';

-- Five offers: a percent offer and a per-unit offer (cash), a same-SKU gift, a cross-SKU free product (buy a lighter, get a match box) and an entire-memo percent offer.
INSERT INTO app.offer (code, group_code, status) VALUES ('P-CASH', 'T', 'active'), ('P-GIFT', 'T', 'active'), ('P-CROSS', 'T', 'active'), ('P-MEMO', 'T', 'active'), ('P-STACK', 'T', 'active');
INSERT INTO app.offer_version (offer_id, version_no, offer_type, level, title_en, valid_from, valid_to, stacking, discount_bp, discount_mtk_per_unit, threshold_qty_base, reward_sku_id, reward_qty_base, rule)
  SELECT o.id, 1, v.t, v.lv, v.title, DATE '2026-01-01', DATE '2026-12-31', 'exclusive', v.bp, v.pu, v.th, (SELECT s.id FROM app.sku s WHERE s.code = v.reward), v.rq, v.rule::jsonb
    FROM (VALUES ('P-CASH', 'pct_discount', 'line', 'Cash offer', 1000, NULL, NULL, NULL, NULL, '{}'),
                 ('P-GIFT', 'free_qty', 'line', 'Gift offer', NULL, NULL, 20, 'SKU1', 2, '{}'),
                 ('P-CROSS', 'free_qty', 'line', 'Lighter with a match box', NULL, NULL, 10, 'SKU4', 1, '{"cross_sku": true}'),
                 ('P-MEMO', 'pct_discount', 'memo', 'Entire memo offer', 500, NULL, 5, NULL, NULL, '{}'),
                 ('P-STACK', 'amount_per_unit', 'line', 'Per stick', NULL, 10, NULL, NULL, NULL, '{}')) v(code, t, lv, title, bp, pu, th, reward, rq, rule)
    JOIN app.offer o ON o.code = v.code;
UPDATE app.offer o SET current_version_id = (SELECT ov.id FROM app.offer_version ov WHERE ov.offer_id = o.id) WHERE o.code LIKE 'P-%';

CREATE FUNCTION pg_temp.disc(p_memo uuid, p_kind text, p_sku text, p_qty int, p_value bigint, p_offer text, p_line int) RETURNS void LANGUAGE sql AS $$
  INSERT INTO app.memo_discount (client_uuid, family_uuid, business_date, user_id, route_id, captured_at, config_version, memo_client_uuid, kind, sku_id, qty_base, value_mtk, offer_id, offer_version_id, line_no)
  SELECT gen_random_uuid(), m.family_uuid, m.business_date, m.user_id, m.route_id, m.captured_at, 1, m.client_uuid, p_kind, (SELECT s.id FROM app.sku s WHERE s.code = p_sku), p_qty, p_value, o.id, o.current_version_id, p_line
    FROM app.memo m, app.offer o WHERE m.client_uuid = p_memo AND o.code = p_offer
$$;

-- b1: SKU1 x20, a percent discount and two free sticks of the same SKU (a gift).
SELECT pg_temp.memo('00000000-0000-4000-8000-0000000000b1', '00000000-0000-4000-8000-000000000001', 'sr001', 'R1', 'O1', 'sr001-261004-101', TIMESTAMPTZ '2026-10-04 04:20Z', 16000, 16000, 1, 'active');
SELECT pg_temp.line('00000000-0000-4000-8000-0000000000b1', 1, 'SKU1', 20, 800, 'sale');
SELECT pg_temp.disc('00000000-0000-4000-8000-0000000000b1', 'offer', 'SKU1', 20, 1600, 'P-CASH', 1);
SELECT pg_temp.disc('00000000-0000-4000-8000-0000000000b1', 'free_goods', 'SKU1', 2, 1600, 'P-GIFT', 1);
-- b2: a lighter bought (SKU3 x10) with ONE match box (SKU4) free: the free row is the reward SKU on the bought line.
SELECT pg_temp.memo('00000000-0000-4000-8000-0000000000b2', '00000000-0000-4000-8000-000000000002', 'sr001', 'R1', 'O2', 'sr001-261004-102', TIMESTAMPTZ '2026-10-04 05:20Z', 5000, 5000, 1, 'active');
SELECT pg_temp.line('00000000-0000-4000-8000-0000000000b2', 1, 'SKU3', 10, 500, 'sale');
SELECT pg_temp.disc('00000000-0000-4000-8000-0000000000b2', 'free_goods', 'SKU4', 1, 3000, 'P-CROSS', 1);
-- b3: two STACKED offers on one line (two rows, both real cost).
SELECT pg_temp.memo('00000000-0000-4000-8000-0000000000b3', '00000000-0000-4000-8000-000000000002', 'sr001', 'R1', 'O2', 'sr001-261004-103', TIMESTAMPTZ '2026-10-04 05:40Z', 16000, 16000, 1, 'active');
SELECT pg_temp.line('00000000-0000-4000-8000-0000000000b3', 1, 'SKU1', 20, 800, 'sale');
SELECT pg_temp.disc('00000000-0000-4000-8000-0000000000b3', 'offer', 'SKU1', 20, 800, 'P-CASH', 1);
SELECT pg_temp.disc('00000000-0000-4000-8000-0000000000b3', 'offer', 'SKU1', 20, 200, 'P-STACK', 1);
-- b4: an ENTIRE-MEMO offer on a memo of cigarettes (8 000) and lighters (15 000): no line, no SKU; the lighter side is the larger.
SELECT pg_temp.memo('00000000-0000-4000-8000-0000000000b4', '00000000-0000-4000-8000-000000000001', 'sr001', 'R1', 'O1', 'sr001-261004-104', TIMESTAMPTZ '2026-10-04 06:00Z', 23000, 23000, 2, 'active');
SELECT pg_temp.line('00000000-0000-4000-8000-0000000000b4', 1, 'SKU1', 10, 800, 'sale');
SELECT pg_temp.line('00000000-0000-4000-8000-0000000000b4', 2, 'SKU3', 30, 500, 'sale');
SELECT pg_temp.disc('00000000-0000-4000-8000-0000000000b4', 'offer', NULL, NULL, 1000, 'P-MEMO', NULL);
-- b5: a VOIDED memo and b7: a memo whose promotion row was data-voided: neither counts.
SELECT pg_temp.memo('00000000-0000-4000-8000-0000000000b5', '00000000-0000-4000-8000-000000000003', 'sr001', 'R1', 'O3', 'sr001-261004-105', TIMESTAMPTZ '2026-10-04 06:10Z', 16000, 16000, 1, 'voided');
SELECT pg_temp.line('00000000-0000-4000-8000-0000000000b5', 1, 'SKU1', 20, 800, 'sale');
SELECT pg_temp.disc('00000000-0000-4000-8000-0000000000b5', 'offer', 'SKU1', 20, 99999, 'P-CASH', 1);
SELECT pg_temp.memo('00000000-0000-4000-8000-0000000000b7', '00000000-0000-4000-8000-000000000001', 'sr001', 'R1', 'O1', 'sr001-261004-107', TIMESTAMPTZ '2026-10-04 06:30Z', 16000, 16000, 1, 'active');
SELECT pg_temp.line('00000000-0000-4000-8000-0000000000b7', 1, 'SKU1', 20, 800, 'sale');
SELECT pg_temp.disc('00000000-0000-4000-8000-0000000000b7', 'offer', 'SKU1', 20, 55555, 'P-CASH', 1);
UPDATE app.memo_discount SET voided_at = TIMESTAMPTZ '2026-10-04 07:00Z' WHERE value_mtk = 55555;
-- b6: zone 2 (route R3), cash 4 000.
SELECT pg_temp.memo('00000000-0000-4000-8000-0000000000b6', '00000000-0000-4000-8000-000000000005', 'sr003', 'R3', 'O5', 'sr003-261004-106', TIMESTAMPTZ '2026-10-04 07:30Z', 16000, 16000, 1, 'active');
SELECT pg_temp.line('00000000-0000-4000-8000-0000000000b6', 1, 'SKU1', 20, 800, 'sale');
SELECT pg_temp.disc('00000000-0000-4000-8000-0000000000b6', 'offer', 'SKU1', 20, 4000, 'P-CASH', 1);

-- R4: a route with a Web Entry only (no memo, so never a promotion row), as in WebEntryReportsTest.
INSERT INTO app.route (code, name, zone_id, kind, visit_kind, visit_days_mask) SELECT 'R4', 'Route4', id, 'sr', 'daily', 127 FROM app.zone WHERE code = 'Z1';
INSERT INTO app.sku_price (sku_id, price_type, amount_mtk, per_base_qty, valid_from)
  SELECT id, 'outlet', CASE code WHEN 'SKU1' THEN 800 ELSE 1000 END, 1, DATE '2026-10-01' FROM app.sku WHERE code IN ('SKU1', 'SKU2');
INSERT INTO app.web_entry_route_day (client_uuid, route_id, business_date, successful_calls, target_outlets, entered_by)
  SELECT '00000000-0000-4000-8000-00000000f001'::uuid, r.id, DATE '2026-10-04', 3, 6, usr.id FROM app.route r, app.app_user usr WHERE r.code = 'R4' AND usr.username = 'sr001';
INSERT INTO app.web_entry_line (entry_client_uuid, route_id, business_date, sku_id, issue_qty_base, return_qty_base, memo_count)
  SELECT '00000000-0000-4000-8000-00000000f001'::uuid, r.id, DATE '2026-10-04', s.id, 100, 20, 4 FROM app.route r, app.sku s WHERE r.code = 'R4' AND s.code = 'SKU1';
