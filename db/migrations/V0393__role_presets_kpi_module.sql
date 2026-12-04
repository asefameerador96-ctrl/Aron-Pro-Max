-- V0393 role presets and the admin module `kpi` (lane web-admin, D-WEBADMIN-01..08; owner ruling 2026-12-04 no. 3; contract 1.63.0).
-- 1. app.role_preset: a named, editable set of module grants and account-management limits for ADMIN users, managed by the Super Admin in the
--    portal. The owner's portal owners are presets: Target Portal Owner, KPI Portal Owner, Promotion Portal Owner, Loyalty Portal Owner,
--    Master Data Owner, User Manager, Report Viewer (and five more). A preset is never deleted: status inactive stops new use.
-- 2. app.user_admin_profile: the preset an ADMIN user is bound to and the limits that hold for that user (which roles it may create or reset,
--    which presets it may give, the highest scope level it may give, accounts per day). NO row is seeded: an ADMIN without a row keeps exactly
--    the reach it has today (every existing account works as before).
-- 3. app.user_module_grant gains the module `kpi` (CHECK widened NOT VALID here, validated by V0394; the V0160 and V0250 pattern). The KPI
--    registry routes (/v1/admin/kpi-defs/**, /v1/admin/kpi-measures) move from `targets` to `kpi`, so the KPI Portal Owner does not also write
--    every target. Today's reach is kept: every ADMIN that holds `targets` gets `kpi` with the same access (r stays r, w stays w), and its
--    scope_version is bumped so the token it holds now answers 401 ERR_SCOPE_CHANGED once and the refreshed token carries `kpi`.
SET lock_timeout = '5s';

CREATE TABLE app.role_preset (
  id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  code          text NOT NULL UNIQUE CHECK (code ~ '^[a-z][a-z0-9_]{2,39}$'),
  name_en       text NOT NULL CHECK (length(name_en) BETWEEN 1 AND 80),
  name_bn       text CHECK (length(name_bn) <= 80),
  description   text CHECK (length(description) <= 500),
  modules       jsonb NOT NULL DEFAULT '{}'::jsonb CHECK (jsonb_typeof(modules) = 'object'),
  creatable_roles text[] NOT NULL DEFAULT '{}'
    CHECK (creatable_roles <@ ARRAY['SR','AMO','TSO','DMO','WM','BRAND','NATIONAL','ADMIN']::text[]),
  assignable_preset_codes text[] NOT NULL DEFAULT '{}',
  scope_ceiling text NOT NULL DEFAULT 'wing' CHECK (scope_ceiling IN ('wing','division','territory','house','zone')),
  daily_create_limit int CHECK (daily_create_limit BETWEEN 1 AND 100000),
  is_system     boolean NOT NULL DEFAULT false,
  status        text NOT NULL DEFAULT 'active' CHECK (status IN ('active','inactive')),
  version       int NOT NULL DEFAULT 1 CHECK (version >= 1),
  created_at    timestamptz NOT NULL DEFAULT now(),
  updated_at    timestamptz NOT NULL DEFAULT now(),
  created_by    bigint REFERENCES app.app_user(id),
  updated_by    bigint REFERENCES app.app_user(id),
  CHECK (cardinality(assignable_preset_codes) = 0 OR 'ADMIN' = ANY (creatable_roles))
);
CREATE INDEX role_preset_created_by ON app.role_preset (created_by);
CREATE INDEX role_preset_updated_by ON app.role_preset (updated_by);
CREATE TRIGGER role_preset_touch BEFORE UPDATE ON app.role_preset FOR EACH ROW EXECUTE FUNCTION app.touch_master();

CREATE TABLE app.user_admin_profile (
  user_id       bigint PRIMARY KEY REFERENCES app.app_user(id),
  preset_id     bigint REFERENCES app.role_preset(id),
  customised    boolean NOT NULL DEFAULT false,
  creatable_roles text[] NOT NULL DEFAULT '{}'
    CHECK (creatable_roles <@ ARRAY['SR','AMO','TSO','DMO','WM','BRAND','NATIONAL','ADMIN']::text[]),
  assignable_preset_codes text[] NOT NULL DEFAULT '{}',
  scope_ceiling text NOT NULL DEFAULT 'wing' CHECK (scope_ceiling IN ('wing','division','territory','house','zone')),
  daily_create_limit int CHECK (daily_create_limit BETWEEN 1 AND 100000),
  updated_at    timestamptz NOT NULL DEFAULT now(),
  updated_by    bigint REFERENCES app.app_user(id),
  CHECK (cardinality(assignable_preset_codes) = 0 OR 'ADMIN' = ANY (creatable_roles))
);
CREATE INDEX user_admin_profile_preset ON app.user_admin_profile (preset_id);
CREATE INDEX user_admin_profile_updated_by ON app.user_admin_profile (updated_by);

-- api_rw reads, inserts and updates through its app '*' rows; a profile is dropped by DELETE when the user's role changes.
INSERT INTO app.db_role_grant (role, schema_name, object, privileges, note) VALUES
  ('api_rw', 'app', 'user_admin_profile', 'DELETE', 'V0393: the admin profile is dropped when the user leaves the ADMIN role (history in audit_log)');

-- ---------- admin module `kpi` ----------
ALTER TABLE app.user_module_grant DROP CONSTRAINT user_module_grant_module_check;   -- widened below: every old value stays allowed
ALTER TABLE app.user_module_grant ADD CONSTRAINT user_module_grant_module_check CHECK (module IN (
  'masterdata', 'routes', 'outlets', 'products', 'prices', 'users', 'targets', 'credentials', 'mdm', 'reports', 'config',
  'data_entry', 'indent', 'leaderboard', 'daily_tracking', 'kpi', 'support', 'discounts', 'loyalty', 'approvals')) NOT VALID;
COMMENT ON COLUMN app.user_module_grant.module IS 'Admin-portal module (contract AdminModule): masterdata, routes, outlets, products, prices, users, targets, credentials, mdm, reports, config, data_entry, indent, leaderboard, daily_tracking, support (the support desk, V0135), discounts (the discount-programme portal, V0154), loyalty (the loyalty-programme portal, V0160) or approvals (the approval inbox and policies, V0250); since V0393 also kpi (the KPI portal: KPI definitions and measures, moved off targets).';

-- Today's reach is kept. The bump comes first and names exactly the users the INSERT below gives a new row to (idempotent: a second run
-- finds every `targets` holder already holding `kpi`, so nothing is bumped and nothing is inserted).
UPDATE app.app_user u SET scope_version = u.scope_version + 1
 WHERE EXISTS (SELECT 1 FROM app.user_module_grant g WHERE g.user_id = u.id AND g.module = 'targets')
   AND NOT EXISTS (SELECT 1 FROM app.user_module_grant k WHERE k.user_id = u.id AND k.module = 'kpi');
INSERT INTO app.user_module_grant (user_id, module, access)
SELECT g.user_id, 'kpi', g.access FROM app.user_module_grant g WHERE g.module = 'targets'
ON CONFLICT (user_id, module) DO NOTHING;

-- ---------- seeded presets (system presets: editable, never deleted) ----------
INSERT INTO app.role_preset (code, name_en, name_bn, description, modules, creatable_roles, scope_ceiling, is_system) VALUES
  ('promotion_portal_owner', 'Promotion Portal Owner', 'প্রমোশন পোর্টাল ওনার', 'Configures promotions, campaigns and outlet audiences; reads approvals, products, master data and reports.',
     '{"discounts":"w","approvals":"r","products":"r","masterdata":"r","reports":"r"}'::jsonb, '{}', 'wing', true),
  ('target_portal_owner', 'Target Portal Owner', 'টার্গেট পোর্টাল ওনার', 'Configures targets and gives the final target approval; reads routes, products, master data and reports.',
     '{"targets":"w","approvals":"w","routes":"r","products":"r","masterdata":"r","reports":"r"}'::jsonb, '{}', 'wing', true),
  ('kpi_portal_owner', 'KPI Portal Owner', 'কেপিআই পোর্টাল ওনার', 'Configures KPI definitions and the KPI payout rule; reads targets, products, approvals and reports.',
     '{"kpi":"w","targets":"r","products":"r","approvals":"r","reports":"r"}'::jsonb, '{}', 'wing', true),
  ('loyalty_portal_owner', 'Loyalty Portal Owner', 'লয়্যালটি পোর্টাল ওনার', 'Configures loyalty programmes and gifts; reads approvals, outlets, products, master data and reports.',
     '{"loyalty":"w","approvals":"r","outlets":"r","products":"r","masterdata":"r","reports":"r"}'::jsonb, '{}', 'wing', true),
  ('master_data_owner', 'Master Data Owner', 'মাস্টার ডেটা ওনার', 'Maintains geography, routes, outlets and products; reads approvals.',
     '{"masterdata":"w","routes":"w","outlets":"w","products":"w","approvals":"r"}'::jsonb, '{}', 'wing', true),
  ('price_manager', 'Price Manager', 'প্রাইস ম্যানেজার', 'Maintains prices; reads products and approvals.',
     '{"prices":"w","products":"r","approvals":"r"}'::jsonb, '{}', 'wing', true),
  ('user_manager', 'User Manager', 'ইউজার ম্যানেজার', 'Creates accounts and resets passwords for SR, AMO, TSO, DMO and Wing Manager logins, up to wing scope.',
     '{"users":"w","credentials":"w"}'::jsonb, '{SR,AMO,TSO,DMO,WM}', 'wing', true),
  ('report_viewer', 'Report Viewer', 'রিপোর্ট ভিউয়ার', 'Reads reports, the leaderboard and daily tracking; changes nothing.',
     '{"reports":"r","leaderboard":"r","daily_tracking":"r"}'::jsonb, '{}', 'wing', true),
  ('data_entry_operator', 'Data Entry Operator', 'ডেটা এন্ট্রি অপারেটর', 'Enters back-office data; reads outlets, products, routes and reports.',
     '{"data_entry":"w","outlets":"r","products":"r","routes":"r","reports":"r"}'::jsonb, '{}', 'wing', true),
  ('device_manager', 'Device Manager', 'ডিভাইস ম্যানেজার', 'Manages phones, app releases and field notifications.',
     '{"mdm":"w"}'::jsonb, '{}', 'wing', true),
  ('settings_manager', 'Settings Manager', 'সেটিংস ম্যানেজার', 'Changes system settings.',
     '{"config":"w"}'::jsonb, '{}', 'wing', true),
  ('approver', 'Approver', 'অনুমোদনকারী', 'Decides approval requests where the policy names the ADMIN level; reads reports.',
     '{"approvals":"w","reports":"r"}'::jsonb, '{}', 'wing', true)
ON CONFLICT (code) DO NOTHING;

-- ---------- data dictionary ----------
COMMENT ON TABLE app.role_preset IS 'A named set of admin-portal module grants and account-management limits for ADMIN users (the portal owners: Target, KPI, Promotion and Loyalty Portal Owner, Master Data Owner, User Manager, Report Viewer and others). Created and edited by the Super Admin in the portal; never deleted (status inactive stops new use). Applying a preset copies its modules and limits to the user (V0393).
owner: backend:masterdata | capture: ONLINE | retention: master | pii: none';
COMMENT ON COLUMN app.role_preset.id IS 'Server surrogate key.';
COMMENT ON COLUMN app.role_preset.code IS 'Stable key of the preset, lower case letters, digits and underscore; never changes.';
COMMENT ON COLUMN app.role_preset.name_en IS 'English name shown in the portal, 1 to 80 characters.';
COMMENT ON COLUMN app.role_preset.name_bn IS 'Bangla name shown in the portal; null when none.';
COMMENT ON COLUMN app.role_preset.description IS 'What the preset is for, at most 500 characters; null when none.';
COMMENT ON COLUMN app.role_preset.modules IS 'Module grants of the preset as a JSON object {module: "r" or "w"} over the contract AdminModule list.';
COMMENT ON COLUMN app.role_preset.creatable_roles IS 'Roles a holder may create, edit, re-scope and reset the password of (SR, AMO, TSO, DMO, WM, BRAND, NATIONAL, ADMIN); empty = none.';
COMMENT ON COLUMN app.role_preset.assignable_preset_codes IS 'Presets (app.role_preset.code) a holder may give to an ADMIN user it creates or manages; needs ADMIN in creatable_roles. A preset listed here may not itself create ADMIN users.';
COMMENT ON COLUMN app.role_preset.scope_ceiling IS 'Highest geography level a holder may give as scope: wing, division, territory, house or zone (national is the Super Admin''s to give).';
COMMENT ON COLUMN app.role_preset.daily_create_limit IS 'Accounts a holder may create per Asia/Dhaka day; null = no limit.';
COMMENT ON COLUMN app.role_preset.is_system IS 'True for the presets seeded by a migration; they are edited like any other and cannot be removed.';
COMMENT ON COLUMN app.role_preset.status IS 'active or inactive; an inactive preset is not given to anyone new, its holders keep what they have.';
COMMENT ON COLUMN app.role_preset.version IS 'Optimistic-concurrency version (If-Match); the touch trigger increases it with every change.';
COMMENT ON COLUMN app.role_preset.created_at IS 'UTC instant the preset was created.';
COMMENT ON COLUMN app.role_preset.updated_at IS 'UTC instant of the last change.';
COMMENT ON COLUMN app.role_preset.created_by IS 'Super Admin (app.app_user) who created the preset; null for a seeded preset.';
COMMENT ON COLUMN app.role_preset.updated_by IS 'Super Admin (app.app_user) who last changed the preset; null for an unchanged seeded preset.';

COMMENT ON TABLE app.user_admin_profile IS 'The role preset an ADMIN user is bound to and the account-management limits that hold for that user. No row = the limits ADMIN users had before V0393 (every role below ADMIN, no ADMIN users, up to wing scope, no daily limit). Dropped when the user leaves the ADMIN role (V0393).
owner: backend:masterdata | capture: ONLINE | retention: master | pii: none';
COMMENT ON COLUMN app.user_admin_profile.user_id IS 'ADMIN user (app.app_user) the profile belongs to.';
COMMENT ON COLUMN app.user_admin_profile.preset_id IS 'Preset (app.role_preset) the user is bound to; null when the limits were set by hand without a preset.';
COMMENT ON COLUMN app.user_admin_profile.customised IS 'True when the user''s modules or limits were changed by hand and no longer equal the preset; such a user is skipped when the preset is propagated.';
COMMENT ON COLUMN app.user_admin_profile.creatable_roles IS 'Roles this user may create, edit, re-scope and reset the password of; empty = none.';
COMMENT ON COLUMN app.user_admin_profile.assignable_preset_codes IS 'Presets (app.role_preset.code) this user may give to an ADMIN user it creates or manages.';
COMMENT ON COLUMN app.user_admin_profile.scope_ceiling IS 'Highest geography level this user may give as scope: wing, division, territory, house or zone.';
COMMENT ON COLUMN app.user_admin_profile.daily_create_limit IS 'Accounts this user may create per Asia/Dhaka day; null = no limit.';
COMMENT ON COLUMN app.user_admin_profile.updated_at IS 'UTC instant the profile was last written.';
COMMENT ON COLUMN app.user_admin_profile.updated_by IS 'User (app.app_user) who last wrote the profile.';

SELECT app.apply_db_role_grants();
