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
