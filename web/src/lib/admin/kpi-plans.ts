// The SR KPI payout plan and the KPI Report (lane kpi-payout, contract 1.65.0; owner rulings 4 and 4a of 2026-12-04). Pure helpers shared by
// the pages, the BFF and the tests. Money is integer milli-taka and a percentage is integer basis points: nothing here uses floating point.
import type { Role, Schemas } from "@/contract/types";
import { scaledInt, takaToMtk } from "./taka";

export type KpiPlan = Schemas["KpiPlan"];
export type KpiPlanWrite = Schemas["KpiPlanWrite"];
export type KpiPlanSummary = Schemas["KpiPlanSummary"];
export type KpiPlanComponent = Schemas["KpiPlanComponent"];
export type KpiPlanAmount = Schemas["KpiPlanAmount"];
export type KpiPayoutReport = Schemas["KpiPayoutReport"];
export type KpiPayoutRow = Schemas["KpiPayoutRow"];
export type KpiEngineRules = Schemas["KpiEngineRules"];
export type KpiPayoutLines = Schemas["KpiPayoutLines"];
export type KpiPayoutLine = KpiPayoutLines["lines"][number];
export type KpiRuns = Schemas["KpiRuns"];

/** The plan is configured by the KPI Portal Owner: an ADMIN holding module `kpi`, and the Super Admin. */
export const KPI_PLAN_ROLES = ["ADMIN", "SUPERADMIN"] as const satisfies readonly Role[];
/** The readers of the KPI Report (the API decides BRAND per month, and the reach of everyone). */
export const KPI_PAYOUT_ROLES = ["TSO", "DMO", "WM", "NATIONAL", "BRAND", "ANALYST", "ADMIN", "SUPERADMIN"] as const satisfies readonly Role[];

export const MONTH_RE = /^[0-9]{4}-(0[1-9]|1[0-2])$/;
export const KEY_RE = /^[a-z][a-z0-9_]{1,39}$/;
export const SECTIONS = ["cig_sales", "cig_memo", "blm", "cpr"] as const;
export type Section = (typeof SECTIONS)[number];
export const SECTION_MEASURE: Record<Section, KpiPlanComponent["measure"]> = { cig_sales: "sales_volume_brand", cig_memo: "memo_count_brand", blm: "sales_volume_category", cpr: "cpr" };
/** The target sources a section may read; the first is the default. */
export const SECTION_SOURCES: Record<Section, readonly KpiPlanComponent["target_source"][]> = {
  cig_sales: ["route_targets", "plan_upload"],
  cig_memo: ["route_kpi_upload", "plan_upload"],
  blm: ["route_targets", "plan_upload"],
  cpr: ["route_kpi_upload", "plan_upload"],
};
export const SCOPES = ["default", "wing", "division", "territory", "zone", "sr"] as const;
export const BLM_CATEGORIES = ["bidi", "lighter", "match"] as const;
export const REASON_MIN = 10;
export const REASON_MAX = 500;

export const isMonth = (v: string | undefined | null): v is string => typeof v === "string" && MONTH_RE.test(v);

/** The month after (or before, n = -1) `YYYY-MM`. */
export function shiftMonth(month: string, n: number): string {
  const y = Number(month.slice(0, 4));
  const m = Number(month.slice(5, 7)) - 1 + n;
  const d = new Date(Date.UTC(y, m, 1));
  return `${d.getUTCFullYear()}-${String(d.getUTCMonth() + 1).padStart(2, "0")}`;
}

const MONTH_NAMES = ["January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"];
/** The name the KPI Month List shows by default: `SR KPI November 2026`. */
export const defaultPlanName = (month: string): string => `SR KPI ${MONTH_NAMES[Number(month.slice(5, 7)) - 1]} ${month.slice(0, 4)}`;

/** Basis points as percent text with two decimals, by digits only: 8000 is "80.00", 10036 is "100.36". */
export function bpText(bp: number | null | undefined): string {
  if (bp === null || bp === undefined) return "";
  const s = String(bp).padStart(3, "0");
  return `${s.slice(0, -2)}.${s.slice(-2)}`;
}

/** Percent text ("80", "120.5") to basis points; null when it is not a plain percentage with at most two decimals. */
export const percentToBp = (text: string): number | null => {
  const v = scaledInt(text, 100);
  return v === null || v < 0 ? null : v;
};

/** Thousandths as text with three decimals, by digits only (Monthly_Projection): 13360000 is "13360.000". */
export function milliText(v: number | null | undefined): string {
  if (v === null || v === undefined) return "";
  const s = String(v).padStart(4, "0");
  return `${s.slice(0, -3)}.${s.slice(-3)}`;
}

/** Taka text to milli-taka for a KPI amount: a whole number of paisa, not negative; null otherwise. */
export function kpiTakaToMtk(text: string): number | null {
  const v = takaToMtk(text);
  return v === null || v < 0 || v % 10 !== 0 ? null : v;
}

export interface FieldIssue {
  pointer: string;
  code: string;
}

const isObj = (v: unknown): v is Record<string, unknown> => typeof v === "object" && v !== null && !Array.isArray(v);
const isInt = (v: unknown, min: number, max: number): v is number => typeof v === "number" && Number.isSafeInteger(v) && v >= min && v <= max;

/** The shape rules of a plan body, the same the API applies (it judges again and also checks brands and scope ids against its data). */
export function planRules(body: unknown): FieldIssue[] {
  const e: FieldIssue[] = [];
  if (!isObj(body)) return [{ pointer: "/body", code: "invalid_type" }];
  const name = typeof body.name === "string" ? body.name.trim() : "";
  if (name.length < 1 || name.length > 80) e.push({ pointer: "/name", code: "required" });
  if (body.status !== "draft" && body.status !== "published") e.push({ pointer: "/status", code: "invalid_value" });
  if (body.projection_basis !== "calendar_days" && body.projection_basis !== "working_days") e.push({ pointer: "/projection_basis", code: "invalid_value" });
  if (!isInt(body.threshold_bp, 0, 20000)) e.push({ pointer: "/threshold_bp", code: "invalid_value" });
  if (!isInt(body.cap_bp, 10000, 100000)) e.push({ pointer: "/cap_bp", code: "invalid_value" });
  else if (isInt(body.threshold_bp, 0, 20000) && body.threshold_bp > body.cap_bp) e.push({ pointer: "/threshold_bp", code: "above_cap" });
  const reason = typeof body.change_reason === "string" ? [...body.change_reason.trim()].length : 0;
  if (reason < REASON_MIN) e.push({ pointer: "/change_reason", code: "too_short" });
  else if (reason > REASON_MAX) e.push({ pointer: "/change_reason", code: "too_long" });
  const components = Array.isArray(body.components) ? body.components : null;
  const rows = Array.isArray(body.amounts) ? body.amounts : null;
  if (!components) e.push({ pointer: "/components", code: "required" });
  if (!rows) e.push({ pointer: "/amounts", code: "required" });
  const keys = new Set<string>();
  const measures = new Set<string>();
  (components ?? []).forEach((c, i) => {
    const at = `/components/${i}`;
    if (!isObj(c)) return void e.push({ pointer: at, code: "invalid_type" });
    const key = typeof c.key === "string" ? c.key : "";
    if (!KEY_RE.test(key)) e.push({ pointer: `${at}/key`, code: "invalid_value" });
    else if (keys.has(key)) e.push({ pointer: `${at}/key`, code: "duplicate_key" });
    keys.add(key);
    const section = SECTIONS.find((s) => s === c.section);
    if (!section) return void e.push({ pointer: `${at}/section`, code: "invalid_value" });
    if (typeof c.label_en !== "string" || c.label_en.trim().length < 1 || c.label_en.length > 80) e.push({ pointer: `${at}/label_en`, code: "required" });
    if (c.measure !== SECTION_MEASURE[section]) e.push({ pointer: `${at}/measure`, code: "wrong_section" });
    const brand = section === "cig_sales" || section === "cig_memo";
    if (brand !== isInt(c.brand_id, 1, Number.MAX_SAFE_INTEGER)) e.push({ pointer: `${at}/brand_id`, code: brand ? "required" : "not_allowed" });
    const category = typeof c.category_code === "string" && c.category_code !== "";
    if ((section === "blm") !== category) e.push({ pointer: `${at}/category_code`, code: section === "blm" ? "required" : "not_allowed" });
    if (!SECTION_SOURCES[section].some((s) => s === c.target_source)) e.push({ pointer: `${at}/target_source`, code: "invalid_value" });
    if (c.display !== "effective" && c.display !== "raw") e.push({ pointer: `${at}/display`, code: "invalid_value" });
    const m = `${String(c.measure)}|${String(c.brand_id)}|${String(c.category_code)}`;
    if (measures.has(m)) e.push({ pointer: at, code: "duplicate_measure" });
    measures.add(m);
  });
  const seen = new Set<string>();
  (rows ?? []).forEach((a, i) => {
    const at = `/amounts/${i}`;
    if (!isObj(a)) return void e.push({ pointer: at, code: "invalid_type" });
    if (typeof a.component_key !== "string" || !keys.has(a.component_key)) e.push({ pointer: `${at}/component_key`, code: "unknown_component" });
    const scope = SCOPES.find((s) => s === a.scope_type);
    if (!scope) e.push({ pointer: `${at}/scope_type`, code: "invalid_value" });
    if (!isInt(a.scope_id, 0, Number.MAX_SAFE_INTEGER) || (scope === "default") !== (a.scope_id === 0)) e.push({ pointer: `${at}/scope_id`, code: "invalid_value" });
    const paisa = a.amount_mtk === null || (isInt(a.amount_mtk, 0, 100_000_000) && a.amount_mtk % 10 === 0);
    if (!paisa) e.push({ pointer: `${at}/amount_mtk`, code: "more_than_two_decimals" });
    if (a.target_value !== null && !isInt(a.target_value, 0, 1_000_000_000)) e.push({ pointer: `${at}/target_value`, code: "invalid_value" });
    if (a.amount_mtk === null && a.target_value === null) e.push({ pointer: at, code: "empty_row" });
    const k = `${String(a.component_key)}|${String(a.scope_type)}|${String(a.scope_id)}`;
    if (seen.has(k)) e.push({ pointer: at, code: "duplicate_row" });
    seen.add(k);
  });
  if (body.rules !== undefined && body.rules !== null) e.push(...engineRules(body.rules, new Map((components ?? []).filter(isObj).map((c) => [String(c.key), String(c.section)]))));
  if (body.status === "published" && components && !components.some((c) => isObj(c) && c.active === true)) e.push({ pointer: "/components", code: "nothing_to_pay" });
  return e;
}

/** The shape rules of the engine rules (contract 1.74.0): every pair and every least-sales entry names a line of its own section. */
function engineRules(rules: unknown, sections: ReadonlyMap<string, string>): FieldIssue[] {
  const e: FieldIssue[] = [];
  if (!isObj(rules)) return [{ pointer: "/rules", code: "invalid_type" }];
  if (rules.working_days !== null && !isInt(rules.working_days, 1, 31)) e.push({ pointer: "/rules/working_days", code: "invalid_value" });
  if (!isInt(rules.leading_halve_below, 0, Number.MAX_SAFE_INTEGER)) e.push({ pointer: "/rules/leading_halve_below", code: "invalid_value" });
  for (const [name, section] of [["leading_pair", "cig_sales"], ["kept_pair", "cig_sales"], ["memo_pair", "cig_memo"]] as const) {
    const pair = rules[name];
    if (pair === null) continue;
    if (!Array.isArray(pair) || pair.length !== 2 || pair[0] === pair[1] || pair.some((k) => sections.get(String(k)) !== section)) e.push({ pointer: `/rules/${name}`, code: "invalid_value" });
  }
  if (!Array.isArray(rules.min_sales)) e.push({ pointer: "/rules/min_sales", code: "required" });
  else
    rules.min_sales.forEach((m, i) => {
      if (!isObj(m) || sections.get(String(m.component_key)) !== "cig_sales") e.push({ pointer: `/rules/min_sales/${i}/component_key`, code: "unknown_component" });
      else if (!isInt(m.min_sales, 0, Number.MAX_SAFE_INTEGER)) e.push({ pointer: `/rules/min_sales/${i}/min_sales`, code: "invalid_value" });
    });
  const cpr = isObj(rules.cpr) ? rules.cpr : null;
  if (!cpr) return [...e, { pointer: "/rules/cpr", code: "required" }];
  for (const k of ["floor_bp", "raise_bp", "keep_above_bp", "cap_bp"] as const) if (!isInt(cpr[k], k === "cap_bp" ? 1 : 0, 10_000)) e.push({ pointer: `/rules/cpr/${k}`, code: "invalid_value" });
  if (isInt(cpr.floor_bp, 0, 10_000) && isInt(cpr.cap_bp, 1, 10_000) && cpr.floor_bp > cpr.cap_bp) e.push({ pointer: "/rules/cpr/floor_bp", code: "above_cap" });
  return e;
}

/** The shape rules of a "Run preparation again" request. */
export function runRules(body: unknown): FieldIssue[] {
  if (!isObj(body)) return [{ pointer: "/body", code: "invalid_type" }];
  const e: FieldIssue[] = [];
  if (typeof body.request_uuid !== "string" || !/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(body.request_uuid)) e.push({ pointer: "/request_uuid", code: "invalid_value" });
  const reason = typeof body.reason === "string" ? [...body.reason.trim()].length : 0;
  if (reason < REASON_MIN) e.push({ pointer: "/reason", code: "too_short" });
  else if (reason > REASON_MAX) e.push({ pointer: "/reason", code: "too_long" });
  return e;
}

/** The deepest geography level a query names, as the area of the KPI Report; null when it names none, undefined when an id is not one. */
export function deepestArea(get: (name: string) => string | null): { level: string; ids: string } | null | undefined {
  for (const level of ["zone", "house", "territory", "division", "wing"]) {
    const v = get(level);
    if (v === null || v === "") continue;
    return /^[1-9][0-9]{0,14}(,[1-9][0-9]{0,14}){0,199}$/.test(v) ? { level, ids: v } : undefined;
  }
  return null;
}

/** The shape rules of a copy request. */
export function copyRules(month: unknown, body: unknown): FieldIssue[] {
  const e: FieldIssue[] = [];
  if (typeof month !== "string" || !MONTH_RE.test(month)) e.push({ pointer: "/month", code: "invalid_value" });
  if (!isObj(body)) return [...e, { pointer: "/body", code: "invalid_type" }];
  if (typeof body.from_month !== "string" || !MONTH_RE.test(body.from_month)) e.push({ pointer: "/from_month", code: "invalid_value" });
  else if (body.from_month === month) e.push({ pointer: "/from_month", code: "same_month" });
  if (!isInt(body.multiplier_bp, 1, 1_000_000)) e.push({ pointer: "/multiplier_bp", code: "invalid_value" });
  const reason = typeof body.change_reason === "string" ? [...body.change_reason.trim()].length : 0;
  if (reason < REASON_MIN) e.push({ pointer: "/change_reason", code: "too_short" });
  else if (reason > REASON_MAX) e.push({ pointer: "/change_reason", code: "too_long" });
  return e;
}

/** An empty draft for a month that has no plan yet: the owner's rule values, no component. */
export const blankPlan = (month: string): KpiPlan => ({
  month, name: defaultPlanName(month), status: "draft", projection_basis: "calendar_days", include_today: false, threshold_bp: 8000, cap_bp: 12000, brand_visible: false,
  copied_from: null, multiplier_bp: null, change_reason: "", version: 0, updated_at: null, components: [], amounts: [],
});
