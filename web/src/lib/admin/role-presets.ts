// Role presets (owner ruling 3 of 2026-12-04, D-WEBADMIN-01..06, contract 1.63.0): a named bundle of module grants plus account limits for an
// ADMIN account, such as Promotion Portal Owner. The Super Admin edits them; the server enforces every limit (this file only shapes the form
// and refuses bodies the API would refuse anyway).
import type { Schemas } from "@/contract/types";
import type { MessageKey } from "@/lib/i18n";
import { GRANT_MODULES, PRESET_CODE_RE, type GrantModule } from "./access-grants";

export type RolePreset = Schemas["RolePreset"];
export type AdminLimits = Schemas["AdminLimits"];
export type AdminProfile = Schemas["AdminProfile"];
export type RolePresetUser = Schemas["RolePresetUser"];

/** Roles an ADMIN may be allowed to create, edit and reset, in hierarchy order (contract AdminLimits.creatable_roles). */
export const CREATABLE_ROLES = ["SR", "AMO", "TSO", "DMO", "WM", "BRAND", "NATIONAL", "ADMIN"] as const;
export type CreatableRole = (typeof CREATABLE_ROLES)[number];
/** Area levels from the widest to the narrowest (contract AdminLimits.scope_ceiling). */
export const SCOPE_CEILINGS = ["wing", "division", "territory", "house", "zone"] as const;
export type ScopeCeiling = (typeof SCOPE_CEILINGS)[number];
export const MAX_DAILY_CREATE = 100_000;

export const ceilingKey = (c: string): MessageKey => `preset.ceiling.${(SCOPE_CEILINGS as readonly string[]).includes(c) ? c : "wing"}` as MessageKey;

/** The name to show: Bangla when the reader reads Bangla and the preset has one. */
export const presetName = (p: Pick<RolePreset, "name_en" | "name_bn">, locale: string): string => (locale === "bn" && p.name_bn ? p.name_bn : p.name_en);

/** Module rights of a preset in the fixed module order, for the list: [module, level]. */
export function moduleList(modules: RolePreset["modules"]): [GrantModule, "r" | "w"][] {
  const out: [GrantModule, "r" | "w"][] = [];
  for (const m of GRANT_MODULES) {
    const v = modules[m];
    if (v === "r" || v === "w") out.push([m, v]);
  }
  return out;
}

type Problem = { pointer: string; code: string };
const MEMBERS = { create: ["code", "name_en", "name_bn", "description", "modules", "limits", "status", "change_reason"], update: ["name_en", "name_bn", "description", "modules", "limits", "status", "propagate", "change_reason"] } as const;
const str = (v: unknown, max: number) => typeof v === "string" && Array.from(v).length <= max;

/** Shape rules of createRolePreset and updateRolePreset (the API validates again and owns the cross-preset rules). */
export function rolePresetRules(kind: "create" | "update", body: Record<string, unknown>): Problem[] {
  const out: Problem[] = [];
  for (const k of Object.keys(body)) if (!(MEMBERS[kind] as readonly string[]).includes(k)) out.push({ pointer: `/${k}`, code: "unknown_member" });
  if (kind === "create" && (typeof body.code !== "string" || !PRESET_CODE_RE.test(body.code))) out.push({ pointer: "/code", code: body.code === undefined ? "required" : "invalid" });
  if (kind === "create" && body.name_en === undefined) out.push({ pointer: "/name_en", code: "required" });
  if (body.name_en !== undefined && (!str(body.name_en, 80) || !(body.name_en as string).trim())) out.push({ pointer: "/name_en", code: "invalid" });
  if (body.name_bn !== undefined && body.name_bn !== null && !str(body.name_bn, 80)) out.push({ pointer: "/name_bn", code: "invalid" });
  if (body.description !== undefined && body.description !== null && !str(body.description, 500)) out.push({ pointer: "/description", code: "invalid" });
  if (body.status !== undefined && body.status !== "active" && body.status !== "inactive") out.push({ pointer: "/status", code: "invalid" });
  if (body.propagate !== undefined && typeof body.propagate !== "boolean") out.push({ pointer: "/propagate", code: "invalid" });
  const m = body.modules;
  if (kind === "create" && m === undefined) out.push({ pointer: "/modules", code: "required" });
  if (m !== undefined) {
    if (typeof m !== "object" || m === null || Array.isArray(m)) out.push({ pointer: "/modules", code: "invalid" });
    else
      for (const [k, v] of Object.entries(m)) {
        if (!(GRANT_MODULES as readonly string[]).includes(k)) out.push({ pointer: `/modules/${k}`, code: "unknown_member" });
        else if (v !== "r" && v !== "w") out.push({ pointer: `/modules/${k}`, code: "invalid" });
      }
  }
  if (body.limits !== undefined) out.push(...limitsRules(body.limits));
  return out;
}

/** AdminLimits: known members and values; ADMIN among the creatable roles and the assignable presets go together. */
export function limitsRules(limits: unknown): Problem[] {
  if (typeof limits !== "object" || limits === null || Array.isArray(limits)) return [{ pointer: "/limits", code: "invalid" }];
  const l = limits as Record<string, unknown>;
  const out: Problem[] = [];
  for (const k of Object.keys(l)) if (!["creatable_roles", "assignable_preset_codes", "scope_ceiling", "daily_create_limit"].includes(k)) out.push({ pointer: `/limits/${k}`, code: "unknown_member" });
  const roles = l.creatable_roles;
  const rolesOk = roles === undefined || (Array.isArray(roles) && roles.every((r) => (CREATABLE_ROLES as readonly unknown[]).includes(r)) && new Set(roles).size === roles.length);
  if (!rolesOk) out.push({ pointer: "/limits/creatable_roles", code: "invalid" });
  const codes = l.assignable_preset_codes;
  const codesOk = codes === undefined || (Array.isArray(codes) && codes.length <= 50 && codes.every((c) => typeof c === "string" && PRESET_CODE_RE.test(c)) && new Set(codes).size === codes.length);
  if (!codesOk) out.push({ pointer: "/limits/assignable_preset_codes", code: "invalid" });
  if (rolesOk && codesOk && roles !== undefined && codes !== undefined && (roles as unknown[]).includes("ADMIN") !== (codes as unknown[]).length > 0) out.push({ pointer: "/limits/assignable_preset_codes", code: "invalid" });
  if (l.scope_ceiling !== undefined && !(SCOPE_CEILINGS as readonly unknown[]).includes(l.scope_ceiling)) out.push({ pointer: "/limits/scope_ceiling", code: "invalid" });
  const d = l.daily_create_limit;
  if (d !== undefined && d !== null && !(typeof d === "number" && Number.isSafeInteger(d) && d >= 1 && d <= MAX_DAILY_CREATE)) out.push({ pointer: "/limits/daily_create_limit", code: "invalid" });
  return out;
}
