// URL search params <-> ReportQuery. One function builds the query for the screen, the Excel export and the print view,
// so "Get Excel runs the same query as the screen" holds by construction (F-WEB-040). Scope is never built here: the geo
// selectors only narrow, and levels at or above the caller's own reach are dropped (F-WEB-041, docs/24 s8.5).
import type { Schemas, ScopeSummary } from "@/contract/types";
import { businessDate } from "@/lib/i18n";
import { hasProductGroup, type WebReport } from "./catalog";

export type ReportQuery = Schemas["ReportQuery"];
export type OutputFormat = ReportQuery["output"]["format"];

export const GEO_LEVELS = ["wing", "division", "territory", "zone", "route"] as const;
export type GeoLevel = (typeof GEO_LEVELS)[number];
/** The levels a report query can name: the five of the scope plus House (contract 1.67.0), which sits between territory and zone. */
export type GeoPick = Partial<Record<GeoLevel | "house", number[]>>;
export const PAGE_SIZES = [10, 20, 25, 50, 100, 500] as const;

type Params = Record<string, string | string[] | undefined>;

/** A real calendar date (2026-02-30 is not), by round trip. */
const validDate = (s: string | undefined): s is string => {
  if (!s || !DATE.test(s)) return false;
  const d = new Date(`${s}T00:00:00Z`);
  return !Number.isNaN(d.getTime()) && d.toISOString().slice(0, 10) === s;
};
const validMonth = (s: string | undefined): s is string => {
  const m = s ? MONTH.exec(s) : null;
  return Boolean(m) && Number(s!.slice(5)) >= 1 && Number(s!.slice(5)) <= 12;
};
const first = (v: string | string[] | undefined): string | undefined => (Array.isArray(v) ? v[0] : v);
const DATE = /^\d{4}-\d{2}-\d{2}$/;
const MONTH = /^\d{4}-\d{2}$/;
const CODE = /^[A-Za-z0-9_.-]{1,32}$/;

function ids(v: string | string[] | undefined, max: number): number[] | undefined {
  // The page passes one string, the export route getAll(): both may carry comma lists, so split either form.
  const raw = (Array.isArray(v) ? v : [v ?? ""]).flatMap((s) => s.split(",")).map((s) => s.trim()).filter(Boolean);
  const out = [...new Set(raw.filter((s) => /^\d{1,10}$/.test(s)).map(Number).filter((n) => n <= 2_147_483_647))].slice(0, max);
  return out.length ? out : undefined;
}

const DEPTH: Record<string, number> = { national: 0, wing: 1, division: 2, territory: 3, zone: 4, route: 5 };
/** An unknown node type fails closed: it is treated as deeper than every level, so every level is locked. */
const depthOf = (type: string): number => DEPTH[type] ?? 99;

export interface GeoBinding {
  /** Levels the filter shows but cannot change: the server has already fixed them from the token. */
  locked: GeoLevel[];
  /** At the shallowest own level: the only ids the user may narrow to (their own nodes). */
  ownIds: Partial<Record<GeoLevel, number[]>>;
}

/** What the caller's scope fixes. National reach locks nothing; one territory locks wing, division and territory. */
export function bindGeo(scope: ScopeSummary | null): GeoBinding {
  const nodes = scope?.nodes ?? [];
  if (nodes.length === 0) return { locked: [...GEO_LEVELS], ownIds: {} };
  const minDepth = Math.min(...nodes.map((n) => depthOf(n.type)));
  const locked: GeoLevel[] = [];
  const ownIds: GeoBinding["ownIds"] = {};
  for (const lvl of GEO_LEVELS) {
    const d = DEPTH[lvl]!;
    if (d < minDepth) locked.push(lvl);
    else {
      const own = nodes.filter((n) => n.type === lvl).map((n) => n.id);
      if (d === minDepth && own.length === 1) locked.push(lvl);
      else if (own.length > 0) ownIds[lvl] = own; // every level that has own nodes only narrows to them
    }
  }
  return { locked, ownIds };
}

/** Apply the binding to requested geo ids: drop locked levels and anything outside the user's own nodes. */
export function boundGeo(scope: ScopeSummary | null, requested: GeoPick): NonNullable<ReportQuery["geo"]> | undefined {
  const b = bindGeo(scope);
  const out: GeoPick = {};
  // A house is fixed with the zone: a caller bound to one zone (or to routes) has nothing to choose there.
  if (requested.house?.length && !b.locked.includes("zone")) out.house = requested.house;
  for (const lvl of GEO_LEVELS) {
    if (b.locked.includes(lvl)) continue;
    let v = requested[lvl];
    const own = b.ownIds[lvl];
    if (v && own) v = v.filter((id) => own.includes(id));
    if (v?.length) out[lvl] = v;
  }
  return Object.keys(out).length ? out : undefined;
}

export function geoFromParams(params: Params): GeoPick {
  const out: GeoPick = {};
  const house = ids(params.house, 1100);
  if (house) out.house = house;
  const max: Record<GeoLevel, number> = { wing: 50, division: 100, territory: 300, zone: 1100, route: 2000 };
  for (const lvl of GEO_LEVELS) {
    const v = ids(params[lvl], max[lvl]);
    if (v) out[lvl] = v;
  }
  return out;
}

/** The quarters of the Astha Report, by the start month of each (cfg.astha.quarter_start_month defaults to January: Q-1 is Jan-Mar). */
export const ASTHA_QUARTERS = [
  { id: 1, label: "Q-1 (Jan-Mar)", months: [1, 2, 3] },
  { id: 2, label: "Q-2 (Apr-Jun)", months: [4, 5, 6] },
  { id: 3, label: "Q-3 (Jul-Sep)", months: [7, 8, 9] },
  { id: 4, label: "Q-4 (Oct-Dec)", months: [10, 11, 12] },
] as const;
export const ASTHA_YEARS = [2026, 2027, 2028, 2029, 2030] as const;
export const ASTHA_TYPES = ["all", "day", "brand"] as const;

const pad = (n: number) => String(n).padStart(2, "0");

/** Year, Quarter and the chosen months as the period of the query: the first day of the earliest month to the last day of the latest one. */
export function asthaPeriod(params: Params): { from: string; to: string; year: number; quarter: number; months: number[] } {
  const y = Number(first(params.year));
  const year = (ASTHA_YEARS as readonly number[]).includes(y) ? y : ASTHA_YEARS[0];
  const qn = Number(first(params.quarter));
  const quarter = ASTHA_QUARTERS.find((q) => q.id === qn) ?? ASTHA_QUARTERS[0];
  const raw = (Array.isArray(params.months) ? params.months : [params.months ?? ""]).flatMap((m) => String(m).split(",")).map(Number);
  const chosen = quarter.months.filter((m) => raw.includes(m));
  const months = chosen.length ? chosen : [...quarter.months];
  const lo = Math.min(...months);
  const hi = Math.max(...months);
  const last = new Date(Date.UTC(year, hi, 0)).getUTCDate();
  return { from: `${year}-${pad(lo)}-01`, to: `${year}-${pad(hi)}-${pad(last)}`, year, quarter: quarter.id, months };
}

/** `cf_<column>` search params of the header search (Browse Retailer) as the contract's `column_filters`: at most 30 entries, text up to 80 characters. */
export function columnFiltersFromParams(params: Params): Record<string, string> {
  const out: Record<string, string> = {};
  for (const [k, v] of Object.entries(params)) {
    if (!k.startsWith("cf_")) continue;
    const key = k.slice(3);
    const text = (first(v) ?? "").trim();
    if (/^[a-z][a-z0-9_]{0,63}$/.test(key) && text && text.length <= 80 && Object.keys(out).length < 30) out[key] = text;
  }
  return out;
}

/** The day the date range of a report opens on. */
export const periodStart = (report: WebReport, today: string): string => (report.monthToDate ? `${today.slice(0, 8)}01` : today);

export function buildReportQuery(report: WebReport, params: Params, scope: ScopeSummary | null, format: OutputFormat = "json", today: string = businessDate()): ReportQuery {
  const has = (f: string) => report.filters.includes(f as never);
  const q: ReportQuery = { period: {}, date_grouping: "total", active_status: "all", field_force_type: "all", submit_status: "all", std_memo_type: "std_memo", classification: "total", report_type: "detail", report_by: "date", request_type: "all", request_status: "all", qc_source: "all", gift_status: "all", output: { format, page: 1, page_size: 50 } };

  if (has("period")) {
    const pick = (k: string) => (validDate(first(params[k])) ? first(params[k]) : undefined);
    const from = pick("from");
    const to = pick("to");
    const date = pick("date");
    const m = first(params.month);
    const month = validMonth(m) ? m : undefined;
    if (report.monthPicker) q.period = { month: month ?? today.slice(0, 7) };
    else if (report.singleDate) q.period = { date: date ?? today };
    else if (month) q.period = { month };
    else q.period = { from: from ?? periodStart(report, today), to: to ?? from ?? today };
    if (q.period.from && q.period.to && q.period.from > q.period.to) q.period = { from: q.period.to, to: q.period.from };
  } else {
    q.period = { date: today };
  }
  if (report.astha) {
    const a = asthaPeriod(params);
    q.period = { from: a.from, to: a.to };
  }
  if (has("geo")) {
    const g = boundGeo(scope, geoFromParams(params));
    if (g) q.geo = g;
  }
  if (has("date_grouping")) {
    const g = first(params.group);
    q.date_grouping = g === "day" || g === "week" || g === "month" || g === "total" || (g === "year" && has("std_memo_type")) ? g : (report.grouping ?? "total");
  }
  if (has("location")) {
    const levels = report.locations ?? ["wing", "division", "territory", "zone", "route", "outlet", "user"];
    const l = first(params.location);
    if (l && levels.includes(l as never)) q.location = l as NonNullable<ReportQuery["location"]>;
    else if (report.locationDefault) q.location = report.locationDefault;
  }
  if (has("promotion")) {
    const p = first(params.promotion);
    if (p && /^[1-9][0-9]{0,17}$/.test(p)) q.promotion = Number(p);
  }
  if (has("programme")) {
    const p = first(params.programme);
    if (p && /^[1-9][0-9]{0,17}$/.test(p)) q.programme = Number(p);
  }
  if (has("column_filters")) {
    const cf = columnFiltersFromParams(params);
    if (Object.keys(cf).length) q.column_filters = cf;
  }
  if (has("category")) {
    const c = ids(params.category, 10);
    if (c) q.category = c;
  }
  if (has("product_type")) {
    const p = first(params.product_type);
    if (p && ["category", "segment", "brand", "variant", "sku"].includes(p)) q.product_type = p as NonNullable<ReportQuery["product_type"]>;
    else if (hasProductGroup(report)) q.product_type = "category"; // the current portal opens on Category
  }
  if (has("products")) {
    const p = ids(params.products, report.brandChoice ? 31 : 500);
    if (report.brandChoice) {
      // "Total" travels as 0: the brands alone, the Total before the brands, or the Total only (also when nothing is chosen).
      const brands = p?.filter((id) => id > 0).slice(0, 30) ?? [];
      if (brands.length) q.products = brands;
      if (brands.length && !p?.includes(0)) q.product_type = "brand";
    } else if (p) q.products = p;
  }
  if (has("active_status")) {
    const s = first(params.status);
    q.active_status = s === "active" || s === "inactive" ? s : "all";
  }
  if (has("submit_status")) {
    const s = first(params.submit);
    q.submit_status = s === "done" || s === "not_done" ? s : "all";
  }
  if (has("std_memo_type")) {
    const s = first(params.smtype);
    // 1 and 2 are the two boxes of the By Outlet Report; both or none is both columns
    q.std_memo_type = s === "std" || s === "1" ? "std" : s === "memo" || s === "2" ? "memo" : "std_memo";
  }
  if (report.classification) {
    const c = first(params.cls);
    if (c === "channel" || c === "sub_channel") q.classification = c;
  }
  if (has("report_type")) q.report_type = first(params.rtype) === "summary" ? "summary" : "detail";
  if (has("report_by")) q.report_by = first(params.by) === "month" ? "month" : "date";
  if (has("user_id")) {
    const u = first(params.amo);
    if (u && /^[1-9][0-9]{0,17}$/.test(u)) q.user_id = Number(u);
  }
  if (has("request_type")) {
    const s = first(params.reqtype);
    q.request_type = s === "new" || s === "close" || s === "info" ? s : "all";
  }
  if (has("request_status")) {
    const s = first(params.rstatus);
    q.request_status = s === "pending" || s === "verified" || s === "approved" || s === "rejected" || s === "lapsed" || s === "discarded" ? s : "all";
  }
  if (has("qc_source")) {
    const s = first(params.qc);
    q.qc_source = s === "market" || s === "warehouse" ? s : "all";
  }
  if (has("gift_status")) {
    const g = first(params.gift);
    q.gift_status = g === "no" || g === "all" ? g : "yes"; // the current portal opens on Yes and has no All; a link may still ask for all
  }
  if (has("sub_channels")) {
    const s = ids(params.sub_channels, 20);
    if (s) q.sub_channels = s;
  }
  if (has("field_force_type")) {
    const f = first(params.ff);
    q.field_force_type = f === "sr" || f === "amo" ? f : "all";
  }
  for (const [key, param] of [["std_criteria", "std"], ["memo_criteria", "memo"]] as const) {
    if (!has(key)) continue;
    const combined = first(params[param]) || `${first(params[`${param}_op`]) ?? ""}${first(params[`${param}_val`]) ?? ""}`;
    const m = /^(>=|<=|>|<|=)(-?\d+(?:\.\d+)?)$/.exec(combined);
    if (m && Number.isFinite(Number(m[2]))) q[key] = { op: m[1] as "<", value: Number(m[2]) };
  }
  if (has("outlet_code")) {
    const c = first(params.outlet_code);
    if (c && CODE.test(c)) q.outlet_code = c;
  }
  const ps = Number(first(params.size));
  // The national pages with a footer open on 10 a page (the vendor's "10 / page"); the page-numbers-only pager is fixed at 10.
  const dflt = report.size ?? (report.pager || report.cards ? 10 : 50);
  const sort = report.cards ? /^([a-z][a-z0-9_]{0,40})\.(asc|desc)$/.exec(first(params.sort) ?? "") : null;
  if (sort) q.output.sort = [{ col: sort[1]!, dir: sort[2] as "asc" | "desc" }];
  if (report.openList) q.output.sort = [{ col: report.openList.sort, dir: "asc" }];
  q.output.page_size = report.openList ? report.openList.size : report.pager === "pages" ? 10 : (PAGE_SIZES as readonly number[]).includes(ps) ? (ps as (typeof PAGE_SIZES)[number]) : dflt;
  const page = Number(first(params.page));
  q.output.page = Number.isInteger(page) && page >= 1 && page <= 100_000 ? page : 1;
  return q;
}

/** The same query for another output format, keeping every filter (the Excel and Print links). */
export function withFormat(q: ReportQuery, format: OutputFormat): ReportQuery {
  // Page and page size are required by the contract's type but ignored for xlsx, pdf and print (the whole result is exported).
  return { ...q, output: { ...q.output, format, page: 1, page_size: 500 } };
}
