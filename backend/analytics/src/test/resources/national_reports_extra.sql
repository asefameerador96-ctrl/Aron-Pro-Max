-- Fixture of the national report pages (lane national-reports, contract 1.68.0) on top of seed_day.sql (Dhaka business date 2026-10-04, a Sunday). Synthetic only.
-- Memo of the seed used here: a1 O1 SKU1 x20 (2026-10-04). Zone 1 holds O1 to O4, zone 2 holds O5.
INSERT INTO app.programme (kind, code, name_en, active_from, active_to, status) VALUES
  ('campaign', 'NR-MTS-OCT', 'Maxim Trend Setter (October)', DATE '2026-10-01', DATE '2026-10-31', 'active'),
  ('campaign', 'NR-MTS-NOV', 'Maxim Trend Setter (November)', DATE '2026-11-01', DATE '2026-11-30', 'active'),
  ('superstar', 'NR-SS-SEP', 'Super Star (September)', DATE '2026-09-01', DATE '2026-09-30', 'active');
INSERT INTO app.route_target_batch (batch_uuid, content_sha256, row_count, committed_by)
  SELECT '00000000-0000-4000-8000-0000000000d1', decode(repeat('cd', 32), 'hex'), 3, id FROM app.app_user WHERE username = 'sr001';
INSERT INTO app.outlet_campaign_target (programme_id, month, outlet_id, std_target, memo_target, batch_uuid)
  SELECT p.id, DATE '2026-10-01', o.id, t.std, t.memo, '00000000-0000-4000-8000-0000000000d1'
    FROM (VALUES ('O1', 100, 5), ('O3', 10, 3)) t(oc, std, memo) JOIN app.outlet o ON o.code = t.oc JOIN app.programme p ON p.code = 'NR-MTS-OCT';
INSERT INTO app.outlet_campaign_sku_target (programme_id, month, outlet_id, sku_id, qty_base, batch_uuid)
  SELECT p.id, DATE '2026-10-01', o.id, s.id, 100, '00000000-0000-4000-8000-0000000000d1'
    FROM app.programme p, app.outlet o, app.sku s WHERE p.code = 'NR-MTS-OCT' AND o.code = 'O1' AND s.code = 'SKU1';
INSERT INTO app.programme_enrolment (programme_id, outlet_id, tier_code, base_target, valid_from, created_by)
  SELECT p.id, o.id, t.tier, t.base, DATE '2026-10-01', (SELECT id FROM app.app_user WHERE username = 'sr001')
    FROM (VALUES ('O1', 'gold', 80), ('O2', 'silver', 40), ('O5', 'gold', 60)) t(oc, tier, base) JOIN app.outlet o ON o.code = t.oc JOIN app.programme p ON p.code = 'NR-MTS-OCT';
UPDATE app.outlet SET contact_number = '01700000001', address = 'Synthetic address' WHERE code = 'O1';
-- Match Box Lifting Star: sr001 holds R1 and R2 (one row), R3 has no SR. October 2026 and September 2026 have 26 working days, 3 of October are over on the 4th (Fridays off).
-- Match sales in dozen: R1 + R2 240 in August, 240 in September, 36 in October; R3 360 in September, 48 in October. The voided-free aggregate rows are written directly, on days without memos.
INSERT INTO app.programme (kind, code, name_en, active_from, active_to, status) VALUES ('campaign', 'NR-MB-OCT', 'Match Box Lifting Star (October-2026)', DATE '2026-10-01', DATE '2026-10-31', 'active');
INSERT INTO app.sku (code, variant_id, category_code, name, short_name, base_unit, base_per_pack, entry_unit_default)
  SELECT 'NRM1', id, 'match', 'Nr Match', 'NRM', 'dozen', 1, 'dozen' FROM app.product_node WHERE code = 'V1';
INSERT INTO app.route_assignment (route_id, user_id, kind, valid_from)
  SELECT r.id, u.id, 'primary', DATE '2026-01-01' FROM app.route r, app.app_user u WHERE r.code IN ('R1', 'R2') AND u.username = 'sr001';
-- R4M sells in October only: no base, so it is not in the sheet.
INSERT INTO app.route (code, name, zone_id, kind, visit_kind, visit_days_mask) SELECT 'R4M', 'Route4', id, 'sr', 'daily', 127 FROM app.zone WHERE code = 'Z2';
INSERT INTO dw.agg_daily_route_sku (business_date, route_id, sku_id, sold_qty_base)
  SELECT t.d, r.id, s.id, t.q FROM (VALUES (DATE '2026-08-10', 'R1', 200), (DATE '2026-08-11', 'R2', 40), (DATE '2026-09-10', 'R1', 240), (DATE '2026-10-01', 'R1', 30), (DATE '2026-10-03', 'R2', 6),
    (DATE '2026-09-12', 'R3', 360), (DATE '2026-10-01', 'R3', 48), (DATE '2026-10-01', 'R4M', 60)) t(d, rc, q) JOIN app.route r ON r.code = t.rc JOIN app.sku s ON s.code = 'NRM1';
