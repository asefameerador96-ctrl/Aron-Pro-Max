-- Fixture of the `astha` report (lane reports-master, docs/reports/08-astha-outlet.md) on top of seed_day.sql (Dhaka business date 2026-10-04). Synthetic only.
-- Memos of the seed: a1 O1 SKU1 x20 at 800 (16 000); a2 O2 (not an Astha outlet here); a3 O3 voided; a6 O3 zero sale; a4 O4 (R2) SKU2 x5 at 1 000; a5 O5 (R3, zone 2) SKU1 x30 at 800.
INSERT INTO app.product_node (level, code, name) VALUES ('category', 'CAT2', 'Lighters');
INSERT INTO app.product_node (level, code, name, parent_id) SELECT 'segment', 'SEG2', 'LSeg', id FROM app.product_node WHERE code = 'CAT2';
INSERT INTO app.product_node (level, code, name, parent_id) SELECT 'brand', 'B3', 'BrandThree', id FROM app.product_node WHERE code = 'SEG2';
INSERT INTO app.product_node (level, code, name, parent_id) SELECT 'variant', 'V3', 'Var3', id FROM app.product_node WHERE code = 'B3';
INSERT INTO app.sku (code, variant_id, category_code, name, short_name, base_unit, base_per_pack, entry_unit_default)
  SELECT 'SKU3', id, 'lighter', 'Sku Three', 'S3', 'piece', 1, 'piece' FROM app.product_node WHERE code = 'V3';
UPDATE app.outlet SET contact_number = '01700000001' WHERE code = 'O1';

-- Targets of the month: O1 has a brand target for B1 (100 sticks, 1 000 000 mtk) and B2 (50) and a memo target of 5; O3 a brand target and a memo target but no valid sale; O4 B2 10 and 2 memos;
-- O5 (zone 2) B1 30 and 1 memo. The all-brand row (brand null) carries the memo target.
INSERT INTO app.astha_target (month, route_id, outlet_id, brand_id, std_target, memo_target, value_target_mtk)
  SELECT DATE '2026-10-01', r.id, o.id, b.id, t.std, t.memo, t.val
    FROM (VALUES ('R1', 'O1', 'B1', 100, 0, 1000000), ('R1', 'O1', 'B2', 50, 0, 0), ('R1', 'O1', NULL, 0, 5, 0),
                 ('R1', 'O3', 'B2', 10, 0, 0), ('R1', 'O3', NULL, 0, 3, 0),
                 ('R2', 'O4', 'B2', 10, 0, 0), ('R2', 'O4', NULL, 0, 2, 0),
                 ('R3', 'O5', 'B1', 30, 0, 0), ('R3', 'O5', NULL, 0, 1, 0)) t(rc, oc, bc, std, memo, val)
    JOIN app.route r ON r.code = t.rc JOIN app.outlet o ON o.code = t.oc LEFT JOIN app.product_node b ON b.code = t.bc AND b.level = 'brand';

-- A lighter-only memo at O1 (not a cigarette: no volume, no value, no memo for the Astha figures).
SELECT pg_temp.memo('00000000-0000-4000-8000-0000000000c1', '00000000-0000-4000-8000-000000000001', 'sr001', 'R1', 'O1', 'sr001-261004-201', TIMESTAMPTZ '2026-10-04 06:40Z', 5000, 5000, 1, 'active');
SELECT pg_temp.line('00000000-0000-4000-8000-0000000000c1', 1, 'SKU3', 10, 500, 'sale');

-- An offer on the cigarette line of a1: 1 600 off the line (14 400 after it), and an entire-memo offer of 500 that is on no line (a cigarette-only memo, so all of it comes off the cigarette value: 13 900).
INSERT INTO app.offer (code, group_code, status) VALUES ('A-OFF', 'T', 'active'), ('A-MEMO', 'T', 'active');
INSERT INTO app.offer_version (offer_id, version_no, offer_type, level, title_en, valid_from, valid_to, stacking, discount_bp, threshold_qty_base)
  SELECT o.id, 1, 'pct_discount', v.lv, v.title, DATE '2026-01-01', DATE '2026-12-31', 'exclusive', 1000, v.th FROM (VALUES ('A-OFF', 'line', 'Line offer', NULL), ('A-MEMO', 'memo', 'Memo offer', 5)) v(code, lv, title, th) JOIN app.offer o ON o.code = v.code;
UPDATE app.offer o SET current_version_id = (SELECT ov.id FROM app.offer_version ov WHERE ov.offer_id = o.id) WHERE o.code LIKE 'A-%';
INSERT INTO app.memo_discount (client_uuid, family_uuid, business_date, user_id, route_id, captured_at, config_version, memo_client_uuid, kind, sku_id, qty_base, value_mtk, offer_id, offer_version_id, line_no)
  SELECT gen_random_uuid(), m.family_uuid, m.business_date, m.user_id, m.route_id, m.captured_at, 1, m.client_uuid, 'offer', s.id, 20, 1600, o.id, o.current_version_id, 1
    FROM app.memo m, app.sku s, app.offer o WHERE m.client_uuid = '00000000-0000-4000-8000-0000000000a1' AND s.code = 'SKU1' AND o.code = 'A-OFF';
INSERT INTO app.memo_discount (client_uuid, family_uuid, business_date, user_id, route_id, captured_at, config_version, memo_client_uuid, kind, sku_id, qty_base, value_mtk, offer_id, offer_version_id, line_no)
  SELECT gen_random_uuid(), m.family_uuid, m.business_date, m.user_id, m.route_id, m.captured_at, 1, m.client_uuid, 'offer', NULL, NULL, 500, o.id, o.current_version_id, NULL
    FROM app.memo m, app.offer o WHERE m.client_uuid = '00000000-0000-4000-8000-0000000000a1' AND o.code = 'A-MEMO';

-- A mixed memo at O4 (a4): a lighter line of 5 000 beside the cigarette line of 5 000 and an entire-memo offer of 1 000: pro rata by gross, the cigarette lines carry 500 (value 4 500).
SELECT pg_temp.line('00000000-0000-4000-8000-0000000000a4', 2, 'SKU3', 5, 1000, 'sale');
INSERT INTO app.memo_discount (client_uuid, family_uuid, business_date, user_id, route_id, captured_at, config_version, memo_client_uuid, kind, sku_id, qty_base, value_mtk, offer_id, offer_version_id, line_no)
  SELECT gen_random_uuid(), m.family_uuid, m.business_date, m.user_id, m.route_id, m.captured_at, 1, m.client_uuid, 'offer', NULL, NULL, 1000, o.id, o.current_version_id, NULL
    FROM app.memo m, app.offer o WHERE m.client_uuid = '00000000-0000-4000-8000-0000000000a4' AND o.code = 'A-MEMO';
