-- V0314 (lane kpi-registry, D-KPI-REG-02): seed of the KPI registry with exactly the behaviour that was code before (SrKpi.kt):
--   brand_rows        the brand rows of the KPI screens (all brands);
--   volume_total      the volume total counts the CIGARETTE SKUs only;
--   memo_total        the memo total is the sum of the brand rows' memo counts;
--   blm_bidi, blm_lighter, blm_match   the category rows, in the alphabetical order the bundle always had;
--   month_allocation  the month card's allocated KPI money;
--   cpr               the CPR target block.
-- All effective from 2000-01-01 and visible to every role, so no figure changes. Keys are inserted once (ON CONFLICT DO NOTHING).
SET lock_timeout = '5s';

INSERT INTO app.kpi_def (def_key) VALUES
  ('brand_rows'), ('volume_total'), ('memo_total'), ('blm_bidi'), ('blm_lighter'), ('blm_match'), ('month_allocation'), ('cpr')
ON CONFLICT (def_key) DO NOTHING;

INSERT INTO app.kpi_def_version (kpi_def_id, version, effective_from, label_en, label_bn, measure_code, unit, filters, period, roles, display_order, active, change_reason, request_uuid, content_sha256)
SELECT d.id, 1, DATE '2000-01-01', s.label_en, s.label_bn, s.measure, s.unit, s.filters::jsonb, 'month',
       ARRAY['SR','AMO','TSO','DMO','WM','TOP','NATIONAL','BRAND','ANALYST','SUPPORT','ADMIN','SUPERADMIN']::text[], s.ord, true,
       'Seed: the behaviour that was code before the registry (D-KPI-REG-02)', md5('kpi-seed-' || s.key)::uuid, sha256(convert_to('seed:' || s.key, 'UTF8'))
  FROM (VALUES
    ('brand_rows',       'Brand-wise KPI',         'ব্র্যান্ডভিত্তিক কেপিআই',   'brand_rows',       'mixed',    '{}',                                   10),
    ('volume_total',     'Volume (cigarettes)',    'ভলিউম (সিগারেট)',          'volume_total',     'base_qty', '{"category_codes":["cigarette"]}',     20),
    ('memo_total',       'Memo',                   'মেমো',                     'memo_total',       'memos',    '{}',                                   30),
    ('blm_bidi',         'Bidi',                   'বিড়ি',                    'category_volume',  'base_qty', '{"category_codes":["bidi"]}',          1),
    ('blm_lighter',      'Lighter',                'লাইটার',                   'category_volume',  'base_qty', '{"category_codes":["lighter"]}',       2),
    ('blm_match',        'Match',                  'ম্যাচ',                    'category_volume',  'base_qty', '{"category_codes":["match"]}',         3),
    ('month_allocation', 'Month KPI allocation',   'মাসের কেপিআই বরাদ্দ',       'month_allocation', 'mtk',      '{}',                                   40),
    ('cpr',              'CPR',                    'সিপিআর',                   'cpr_block',        'bp',       '{}',                                   50)
  ) AS s(key, label_en, label_bn, measure, unit, filters, ord)
  JOIN app.kpi_def d ON d.def_key = s.key
ON CONFLICT (kpi_def_id, version) DO NOTHING;
