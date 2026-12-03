-- Fixture of the `astha-gift-choice` report (lane money-offers-programmes, D-MONEY-06) on top of seed_day.sql (Dhaka business date 2026-10-04). Synthetic only.
-- An Astha programme with O1 (R1, gold), O4 (R2, silver) and O5 (R3, zone 2, gold) enrolled; O3 is not enrolled. O1 chose a gift (locked by its photo) for 2026-Q4, O5 chose one (not locked),
-- O4 has not chosen. O5 also has a choice for 2026-Q3 (the quarter before: not in an October period).
INSERT INTO app.programme (kind, code, name_en, active_from, active_to, status) VALUES ('astha', 'ASTHA-RG', 'Astha report gifts', DATE '2026-01-01', DATE '2026-12-31', 'active');
INSERT INTO app.gift (programme_id, code, name_en) SELECT id, 'rg_hotpot', 'Hotpot' FROM app.programme WHERE code = 'ASTHA-RG';
INSERT INTO app.gift (programme_id, code, name_en) SELECT id, 'rg_phone', 'Feature Phone' FROM app.programme WHERE code = 'ASTHA-RG';
INSERT INTO app.programme_enrolment (programme_id, outlet_id, tier_code, valid_from)
  SELECT p.id, o.id, t.tier, DATE '2026-01-01' FROM app.programme p, (VALUES ('O1', 'gold'), ('O4', 'silver'), ('O5', 'gold')) t(oc, tier) JOIN app.outlet o ON o.code = t.oc WHERE p.code = 'ASTHA-RG';
INSERT INTO app.gift_assignment (programme_id, quarter, outlet_id, route_id, gift_id, tier_code, chosen_at, locked_at)
  SELECT p.id, a.q, o.id, o.route_id, g.id, a.tier, a.at::timestamptz, a.locked::timestamptz
    FROM app.programme p
    JOIN (VALUES ('2026-Q4', 'O1', 'rg_hotpot', 'gold', '2026-10-03 06:00+00', '2026-10-04 06:00+00'),
                 ('2026-Q4', 'O5', 'rg_phone', 'gold', '2026-10-02 06:00+00', NULL),
                 ('2026-Q3', 'O5', 'rg_hotpot', 'gold', '2026-08-02 06:00+00', NULL)) a(q, oc, gc, tier, at, locked) ON true
    JOIN app.outlet o ON o.code = a.oc JOIN app.gift g ON g.programme_id = p.id AND g.code = a.gc WHERE p.code = 'ASTHA-RG';
