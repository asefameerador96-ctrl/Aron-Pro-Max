// web-admin-2 (owner ruling 3 of 2026-12-04, D-WEBADMIN-01..06, contract 1.63.0): the role presets through the whitelisted operations, against
// the mock. The server-side proof (limits, scope ceiling, delegation, negative access of a portal owner) is in the JVM tests
// (RolePresetsTest, ModuleGrantsTest); here: the browser can only send what the contract allows, and only the Super Admin changes a preset.
import { describe, expect, it } from "vitest";
import { opRules } from "@/lib/admin/op-rules";
import { OPS } from "@/lib/admin/ops";
import { limitsRules, moduleList, presetName, rolePresetRules } from "@/lib/admin/role-presets";
import { madmin, op, setupMock, superadmin, support } from "./helpers/harness";

setupMock();
const REASON = "Preset change for the portal owner review";
const MOCK_BASE = () => process.env.ARON_API_BASE_URL!;
const state = async () => (await fetch(`${MOCK_BASE()}/__mock/state`)).json();

describe("role preset rules", () => {
  it("accepts a full create and a partial update", () => {
    expect(rolePresetRules("create", { code: "night_desk", name_en: "Night Desk", modules: { reports: "r" }, limits: { creatable_roles: ["SR"], assignable_preset_codes: [], scope_ceiling: "territory", daily_create_limit: 20 }, change_reason: REASON })).toEqual([]);
    expect(rolePresetRules("update", { description: null, propagate: false })).toEqual([]);
  });
  it("refuses a bad code, a missing name, an unknown module or level, an unknown member and a code on update", () => {
    expect(rolePresetRules("create", { code: "Bad Code", name_en: "x", modules: {} })).toContainEqual({ pointer: "/code", code: "invalid" });
    expect(rolePresetRules("create", { code: "abc", modules: {} })).toContainEqual({ pointer: "/name_en", code: "required" });
    expect(rolePresetRules("create", { code: "abc", name_en: "  ", modules: {} })).toContainEqual({ pointer: "/name_en", code: "invalid" });
    expect(rolePresetRules("create", { code: "abc", name_en: "x" })).toContainEqual({ pointer: "/modules", code: "required" });
    expect(rolePresetRules("update", { modules: { nope: "r" } })).toContainEqual({ pointer: "/modules/nope", code: "unknown_member" });
    expect(rolePresetRules("update", { modules: { kpi: "x" } })).toContainEqual({ pointer: "/modules/kpi", code: "invalid" });
    expect(rolePresetRules("update", { code: "abc" })).toContainEqual({ pointer: "/code", code: "unknown_member" });
    expect(rolePresetRules("update", { is_system: false })).toContainEqual({ pointer: "/is_system", code: "unknown_member" });
  });
  it("limits: known roles and levels; ADMIN among the roles and the presets to give go together; no role above ADMIN", () => {
    expect(limitsRules({ creatable_roles: ["SR", "ADMIN"], assignable_preset_codes: ["report_viewer"] })).toEqual([]);
    expect(limitsRules({ creatable_roles: ["ADMIN"], assignable_preset_codes: [] })).toContainEqual({ pointer: "/limits/assignable_preset_codes", code: "invalid" });
    expect(limitsRules({ creatable_roles: ["SR"], assignable_preset_codes: ["report_viewer"] })).toContainEqual({ pointer: "/limits/assignable_preset_codes", code: "invalid" });
    expect(limitsRules({ creatable_roles: ["SUPERADMIN"] })).toContainEqual({ pointer: "/limits/creatable_roles", code: "invalid" });
    expect(limitsRules({ creatable_roles: ["SUPPORT"] })).toContainEqual({ pointer: "/limits/creatable_roles", code: "invalid" });
    expect(limitsRules({ scope_ceiling: "national" })).toContainEqual({ pointer: "/limits/scope_ceiling", code: "invalid" });
    expect(limitsRules({ scope_ceiling: "house" })).toEqual([]);
    expect(limitsRules({ daily_create_limit: 0 })).toContainEqual({ pointer: "/limits/daily_create_limit", code: "invalid" });
    expect(limitsRules({ daily_create_limit: null })).toEqual([]);
    expect(limitsRules({ modules: {} })).toContainEqual({ pointer: "/limits/modules", code: "unknown_member" });
  });
  it("the preset operation of the access page carries a preset code and nothing else", () => {
    expect(opRules("user-access.preset", { preset_code: "report_viewer", change_reason: REASON })).toEqual([]);
    expect(opRules("user-access.preset", { preset_code: "report_viewer", modules: { users: "w" } })).toContainEqual({ pointer: "/modules", code: "unknown_member" });
    expect(opRules("user-access.preset", { preset_code: "report_viewer", limits: {} })).toContainEqual({ pointer: "/limits", code: "unknown_member" });
    expect(opRules("user-access.preset", {})).toContainEqual({ pointer: "/preset_code", code: "required" });
    expect(opRules("user-access.preset", { preset_code: "../x" })).toContainEqual({ pointer: "/preset_code", code: "invalid" });
  });
  it("names and module lists read in the fixed order", () => {
    expect(presetName({ name_en: "KPI Portal Owner", name_bn: "কেপিআই পোর্টাল ওনার" }, "bn")).toBe("কেপিআই পোর্টাল ওনার");
    expect(presetName({ name_en: "KPI Portal Owner", name_bn: null }, "bn")).toBe("KPI Portal Owner");
    expect(moduleList({ reports: "r", kpi: "w" })).toEqual([["reports", "r"], ["kpi", "w"]]);
  });
});

describe("POST /api/bff/admin-op role presets", () => {
  it("only the Super Admin may create or change a preset; an ADMIN may send a preset (and only a preset) to the access operation", () => {
    expect([...OPS["role-preset.create"].roles]).toEqual(["SUPERADMIN"]);
    expect([...OPS["role-preset.update"].roles]).toEqual(["SUPERADMIN"]);
    expect(OPS["role-preset.update"]).toMatchObject({ method: "PUT", path: "/v1/admin/role-presets/{code}", reason: "change_reason", ifMatch: true });
    expect([...OPS["user-access.preset"].roles]).toEqual(["ADMIN", "SUPERADMIN"]);
    expect([...OPS["user-access.put"].roles]).toEqual(["SUPERADMIN"]);
  });

  it("Super Admin creates a preset; a second one with the same code is refused; the change is audited", async () => {
    const c = await superadmin();
    const body = { code: "night_desk", name_en: "Night Desk", modules: { reports: "r" } };
    expect((await op(c, { op: "role-preset.create", body, reason: REASON })).status).toBe(201);
    expect((await op(c, { op: "role-preset.create", body, reason: REASON })).status).toBe(409);
    const s = await state();
    expect(s.custom.presets.night_desk).toMatchObject({ name_en: "Night Desk", is_system: false, version: 1, modules: { reports: "r" } });
    expect(s.audit.at(-1)).toMatchObject({ entity: "role_preset", reason: REASON });
  });

  it("an ADMIN and SUPPORT cannot create or change a preset; a bad body never leaves the portal", async () => {
    const body = { code: "night_desk", name_en: "Night Desk", modules: { reports: "r" } };
    expect((await op(await madmin(), { op: "role-preset.create", body, reason: REASON })).status).toBe(403);
    expect((await op(await support(), { op: "role-preset.create", body, reason: REASON })).status).toBe(403);
    expect((await op(await madmin(), { op: "role-preset.update", params: { code: "report_viewer" }, body: { modules: { users: "w" } }, reason: REASON, version: 1 })).status).toBe(403);
    const c = await superadmin();
    expect((await op(c, { op: "role-preset.create", body: { ...body, code: "Bad Code" }, reason: REASON })).status).toBe(400);
    expect((await op(c, { op: "role-preset.create", body, reason: "short" })).status).toBe(400);
    expect((await state()).custom.presets.night_desk).toBeUndefined();
  });

  it("a preset change needs the current version and reaches the users who hold it, except the ones adjusted by hand", async () => {
    const c = await superadmin();
    // 3001 takes Report Viewer
    expect((await op(c, { op: "user-access.preset", params: { id: 3001 }, body: { preset_code: "report_viewer" }, reason: REASON, version: 2 })).status).toBe(200);
    expect((await state()).custom.access["3001"]).toMatchObject({ preset_code: "report_viewer", customised: false, modules: { reports: "r", leaderboard: "r", daily_tracking: "r" } });
    // stale version
    expect((await op(c, { op: "role-preset.update", params: { code: "report_viewer" }, body: { modules: { reports: "r" } }, reason: REASON, version: 9 })).status).toBe(412);
    const res = await op(c, { op: "role-preset.update", params: { code: "report_viewer" }, body: { modules: { reports: "r" } }, reason: REASON, version: 1 });
    expect(res.status).toBe(200);
    expect(await res.json()).toMatchObject({ data: { propagated_user_ids: [3001], skipped_customised_user_ids: [] } });
    let s = await state();
    expect(s.custom.access["3001"].modules).toEqual({ reports: "r" });
    // adjusted by hand: the next preset change leaves this user alone
    expect((await op(c, { op: "user-access.put", params: { id: 3001 }, body: { modules: { reports: "r", outlets: "r" } }, reason: REASON, version: s.custom.access["3001"].version })).status).toBe(200);
    const res2 = await op(c, { op: "role-preset.update", params: { code: "report_viewer" }, body: { modules: { reports: "r", leaderboard: "r" } }, reason: REASON, version: 2 });
    expect(await res2.json()).toMatchObject({ data: { propagated_user_ids: [], skipped_customised_user_ids: [3001] } });
    s = await state();
    expect(s.custom.access["3001"]).toMatchObject({ customised: true, modules: { reports: "r", outlets: "r" } });
  });

  it("a preset is for an ADMIN only, must exist, and comes alone", async () => {
    const c = await superadmin();
    expect((await op(c, { op: "user-access.preset", params: { id: 5002 }, body: { preset_code: "report_viewer" }, reason: REASON, version: 1 })).status).toBe(400); // a BRAND user
    expect((await op(c, { op: "user-access.preset", params: { id: 3001 }, body: { preset_code: "no_such_preset" }, reason: REASON, version: 2 })).status).toBe(400);
    expect((await op(c, { op: "user-access.preset", params: { id: 3001 }, body: { preset_code: "report_viewer", modules: { users: "w" } }, reason: REASON, version: 2 })).status).toBe(400);
    expect((await op(await support(), { op: "user-access.preset", params: { id: 3001 }, body: { preset_code: "report_viewer" }, reason: REASON, version: 2 })).status).toBe(403);
  });
});
