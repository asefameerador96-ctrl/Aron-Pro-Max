// ADMIN module grants applied to the portal (D-WEB-ADMIN-MENU-01, docs/34 s1): the sidebar, the master-data hub and the write buttons
// mirror the `modules` claim of GET /v1/me. The server stays the authority (AdminModules.kt answers 403 for a route outside the
// grants); this file only hides what would be refused. Module names and the API route -> module map are the backend's
// (backend/platform/.../AdminModules.kt, ROUTES, first match wins): keep them identical.
import { cache } from "react";
import type { Role } from "@/contract/types";
import { rawRequest } from "@/lib/api/raw";
import { GRANT_MODULES, type GrantModule } from "./access-grants";

/** `{module: "r"|"w"}` an ADMIN holds; null = no module filter (any other role, SUPERADMIN, or grants not deployed yet). */
export type ModuleGrants = Partial<Record<GrantModule, "r" | "w">>;
export type ModuleAccess = "none" | "r" | "w";

/** The claim read for the signed-in user: only an ADMIN is judged by modules. */
export function grantsOf(role: Role, modules: Record<string, "r" | "w"> | null | undefined, supportDesk?: boolean): ModuleGrants | null {
  const grants = role === "ADMIN" && modules ? (modules as ModuleGrants) : null;
  // tso-manual W1 (D-TSO-MAN-22, R-F-11): the support module's pages (the "Tickets" menu entry) need `Me.support_desk` on top of
  // any module grant, for every role. `supportDesk` false withholds that one module and leaves the others as they were (an
  // ADMIN's claim, or every module for the roles without a claim); undefined applies no desk filter (callers before 1.10.0).
  if (supportDesk !== false) return grants;
  const base: ModuleGrants = grants ?? (Object.fromEntries(GRANT_MODULES.map((m) => [m, "w"])) as ModuleGrants);
  return Object.fromEntries(Object.entries(base).filter(([m]) => m !== "support")) as ModuleGrants;
}

export function accessOf(grants: ModuleGrants | null, module: GrantModule | null): ModuleAccess {
  if (grants === null || module === null) return "w";
  return grants[module] ?? "none";
}
export const canSee = (grants: ModuleGrants | null, module: GrantModule | null): boolean => accessOf(grants, module) !== "none";
export const canWriteModule = (grants: ModuleGrants | null, module: GrantModule | null): boolean => accessOf(grants, module) === "w";

const compile = (pattern: string): RegExp => new RegExp(`^${pattern.replace(/[.+?^$()|[\]\\]/g, "\\$&").replace(/\{[^}/]+\}/g, "[^/]+").replace(/\/\*\*$/, "(?:/.*)?")}$`);

/** The backend's AdminModules.ROUTES (path patterns, most specific first). */
const API_ROUTES: readonly (readonly [string, GrantModule])[] = [
  ["/v1/admin/users/{id}/credentials/**", "credentials"], ["/v1/admin/users/{id}/mfa/**", "credentials"], ["/v1/admin/device-otps/**", "credentials"],
  ["/v1/admin/users/**", "users"], ["/v1/leave/**", "users"],
  ["/v1/admin/role-presets/**", "users"], // web-admin-2 (contract 1.63.0): the role presets
  ["/v1/admin/permissions/**", "config"], ["/v1/admin/config/**", "config"], ["/v1/config/**", "config"], ["/v1/admin/audit/**", "config"],
  ["/v1/admin/calendar/**", "masterdata"], ["/v1/admin/geo/**", "masterdata"], ["/v1/admin/clusters/**", "masterdata"], ["/v1/admin/code-lists/**", "masterdata"],
  ["/v1/admin/content/**", "masterdata"], ["/v1/admin/tutorials/**", "masterdata"], ["/v1/admin/surveys/**", "masterdata"], ["/v1/admin/rubrics/**", "masterdata"], ["/v1/admin/print-templates/**", "masterdata"],
  ["/v1/admin/routes/**", "routes"], ["/v1/admin/route-assignments/**", "routes"], ["/v1/routes/**", "routes"], ["/v1/visit-plans/**", "routes"],
  ["/v1/admin/outlets/**", "outlets"], ["/v1/outlets/**", "outlets"], ["/v1/outlet-requests/**", "outlets"],
  ["/v1/admin/skus/**", "products"], ["/v1/admin/product-nodes/**", "products"], ["/v1/admin/assets/**", "products"], ["/v1/sku-images/**", "products"],
  ["/v1/admin/prices/**", "prices"],
  ["/v1/admin/campaigns/**", "discounts"], // promo-portal: a campaign groups offers, so it follows their module
  ["/v1/admin/audiences/**", "discounts"], ["/v1/admin/audience-measures", "discounts"], // audience-rules: an audience is named by an offer, so it follows their module
  ["/v1/admin/offers/**", "discounts"], // portal-discount-web: Lane A moves it off `targets` (brief Q4 default)
  ["/v1/admin/programmes/**", "loyalty"], ["/v1/admin/gifts/**", "loyalty"], ["/v1/programmes/astha/**", "loyalty"], // portal-loyalty-web: the contract 1.13.0 paths (programmes, versions, status, enrolments, gifts), moved off `targets`; the Astha targets are the same module on the server, /v1/programmes/** of the phone stays on targets here
  ["/v1/admin/approvals/**", "approvals"], ["/v1/admin/approval-policies/**", "approvals"], // approval-core: contract 1.46.0
  ["/v1/admin/targets/**", "targets"], ["/v1/admin/route-targets/**", "targets"], ["/v1/admin/territory-target-sets/**", "targets"], ["/v1/admin/route-kpi-targets/**", "targets"], ["/v1/admin/kpi-defs/**", "kpi"], ["/v1/admin/kpi-measures", "kpi"], ["/v1/admin/kpi-plans/**", "kpi"], ["/v1/admin/target-revisions/**", "targets"], ["/v1/admin/supervisor-targets/**", "targets"], ["/v1/admin/sales-plans/**", "targets"],
  ["/v1/admin/devices/**", "mdm"], ["/v1/admin/enrolment-tokens/**", "mdm"], ["/v1/admin/releases/**", "mdm"], ["/v1/admin/mdm/**", "mdm"], ["/v1/admin/notifications/**", "mdm"],
  ["/v1/support/tickets/**", "support"], // tso-manual W1: the support desk routes (R-F-11, B1 AdminModules); before /v1/support/** (first match wins)
  ["/v1/support/**", "mdm"],
  ["/v1/admin/data-entry/**", "data_entry"], ["/v1/admin/data-void/**", "data_entry"], ["/v1/admin/entry-unlocks/**", "data_entry"], ["/v1/admin/dues-adjustments/**", "data_entry"], ["/v1/admin/quarantine/**", "data_entry"], ["/v1/web-entry/**", "data_entry"], ["/v1/day/**", "data_entry"],
  ["/v1/admin/indent/**", "indent"], ["/v1/indent/**", "indent"], ["/v1/leaderboard/**", "leaderboard"],
  ["/v1/dashboards/daily-tracking/**", "daily_tracking"], ["/v1/dashboards/tracking/**", "daily_tracking"], ["/v1/tasks/**", "daily_tracking"], ["/v1/risk-signals/**", "daily_tracking"],
  ["/v1/dashboards/**", "reports"], ["/v1/reports/**", "reports"], ["/v1/report-exports/**", "reports"], ["/v1/team/**", "reports"], ["/v1/memos/**", "reports"], ["/v1/feedback/**", "reports"], ["/v1/media/**", "reports"],
];
const API_COMPILED = API_ROUTES.map(([p, m]) => [compile(p), m] as const);

/** Module of an API path (what the entity tables call); null for a path no module owns. */
export function moduleOfApiPath(path: string): GrantModule | null {
  return API_COMPILED.find(([re]) => re.test(path))?.[1] ?? null;
}

/** Module of a portal page, longest prefix first. Pages of no module (the admin home, tutorial) stay visible. */
const PAGES: readonly (readonly [string, GrantModule])[] = [
  ["/admin/team", "credentials"], ["/admin/device-otps", "credentials"], ["/credentials", "credentials"],
  ["/admin/user-access", "users"], ["/admin/users", "users"], ["/admin/role-presets", "users"], ["/admin/kpi-registry", "kpi"], ["/admin/kpi-plans", "kpi"], ["/admin/kpi-payout", "reports"], ["/admin/sr-lifecycle", "routes"], ["/admin/sr-transfer", "routes"], ["/admin/routes", "routes"], ["/admin/route-assignments", "routes"], ["/routes", "routes"],
  ["/admin/outlet-requests", "outlets"], ["/admin/outlet-change", "outlets"], ["/admin/outlet-import", "outlets"], ["/admin/outlets", "outlets"], ["/admin/wholesale-marking", "outlets"],
  ["/admin/prices", "prices"], ["/admin/discounts", "discounts"], ["/admin/campaigns", "discounts"], ["/admin/audiences", "discounts"], ["/admin/loyalty", "loyalty"], ["/admin/approvals", "approvals"], ["/admin/products", "products"], ["/admin/skus", "products"], ["/admin/categories", "products"], ["/admin/segments", "products"], ["/admin/brands", "products"], ["/admin/variants", "products"], ["/products", "products"],
  ["/admin/route-targets", "targets"], ["/admin/territory-targets", "targets"], ["/admin/level-targets", "targets"], ["/admin/kpi-targets", "targets"], ["/admin/supervisor-targets", "targets"], ["/admin/sales-plan", "targets"],
  ["/admin/mdm", "mdm"], ["/admin/devices", "mdm"], ["/admin/releases", "mdm"], ["/admin/enrolment", "mdm"],
  ["/admin/data-entry", "data_entry"], ["/admin/entry-unlocks", "data_entry"], ["/admin/dues", "data_entry"], ["/admin/quarantine", "data_entry"], ["/admin/config/day", "data_entry"], ["/entry", "data_entry"], ["/final-submit/submit", "data_entry"],
  ["/admin/config", "config"], ["/admin/permissions", "config"], ["/admin/audit", "config"],
  ["/admin/master-data", "masterdata"], ["/admin/calendar", "masterdata"], ["/admin/house-dedupe", "masterdata"], ["/admin/code-lists", "masterdata"], ["/admin/print-templates", "masterdata"], ["/admin/tutorials", "masterdata"], ["/admin/surveys", "masterdata"], ["/admin/rubrics", "masterdata"], ["/admin/content", "masterdata"], ["/admin/clusters", "masterdata"],
  ["/admin/export-log", "reports"], ["/reports", "reports"],
  ["/admin/tickets", "support"], // tso-manual W1 (R-F-11)
  ["/daily-tracking", "daily_tracking"], ["/leaderboard", "leaderboard"], ["/tso-daily-tracking", "daily_tracking"], ["/leave", "users"],
  ["/targets", "reports"], ["/kpi", "reports"], ["/promotions", "reports"], ["/", "reports"], ["/exceptions", "reports"], ["/flagged-memos", "reports"], ["/calls", "reports"], ["/sync-health", "reports"], ["/final-submit", "reports"],
];
const PAGES_SORTED = [...PAGES].sort((a, b) => b[0].length - a[0].length);

export function moduleOfPage(href: string): GrantModule | null {
  const path = href.split("?")[0]!;
  for (const [prefix, m] of PAGES_SORTED) if (prefix === "/" ? path === "/" : path === prefix || path.startsWith(`${prefix}/`)) return m;
  return null;
}

/** The signed-in user's grants, read once per request. */
export const loadGrants = cache(async (token: string, role: Role): Promise<ModuleGrants | null> => {
  if (role !== "ADMIN") return null;
  const r = await rawRequest<{ modules?: Record<string, "r" | "w"> | null }>({ method: "GET", path: "/v1/me", token });
  return r.ok ? grantsOf(role, r.data.modules) : null;
});
