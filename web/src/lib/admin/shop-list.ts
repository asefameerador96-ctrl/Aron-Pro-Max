// The two shop lists the portal loads by outlet code (contract 1.78.0, D-CAMPAIGN-SHOPS-01): the shops of a campaign (putProgrammeShops) and the Astha retailers of a
// quarter (putAsthaTargets). The business keeps these lists in its own layouts, so the reader looks for the header row under a title block, takes a two-row header, and
// knows the column names those files use. Pure logic, no I/O; decimals stay text, money is integer milli-taka.
import { dec3Of, MAX_MEMO_TARGET, takaCellToMtk, wholeOf } from "./kpi-targets";
import { monthOf } from "./route-targets";
import type { Parsed, SheetIssue } from "@/components/admin/sheet-import";

export const MAX_SHOPS = 20_000;
export const MAX_ASTHA_ROWS = 50_000;
/** The header is looked for in the first rows only: a title block and a slab table may stand above it. */
const HEADER_WITHIN = 40;
const OUTLET_CODE = /^[^\s\u0000-\u001f]{1,60}$/;
const MONTH = /^\d{4}-(0[1-9]|1[0-2])$/;

type Col = "outlet_code" | "slab" | "base_target" | "std_target" | "memo_target" | "month" | "brand_code" | "value_target_taka";
const NAMES: Record<Col, readonly string[]> = {
  outlet_code: ["outlet_code", "c_code", "ccode", "outletcode", "outlet", "shop_code", "retailer_code", "code"],
  slab: ["slab", "category", "tier", "tier_code", "incentive_slab", "astha_category", "sub_channel", "subchannel"],
  base_target: ["base_target", "base"],
  std_target: ["std_target", "proposed_monthly_target", "monthly_target", "std", "target", "target_std", "stick_target"],
  memo_target: ["memo_target", "memo", "memos", "target_memo"],
  month: ["month", "target_month"],
  brand_code: ["brand_code", "brand"],
  value_target_taka: ["value_target_taka", "value_target", "value_taka"],
};
const norm = (v: unknown): string => String(v ?? "").trim().toLowerCase().replace(/[\s-]+/g, "_");
const blank = (v: unknown): boolean => v === undefined || v === null || String(v).trim() === "";
const at = (names: readonly string[], cells: readonly string[]): number => { for (const n of names) { const i = cells.indexOf(n); if (i >= 0) return i; } return -1; };

/** The header row and the column of each known name. A second header row (sub-titles under a merged title) is read when its outlet cell is empty. */
export function findHeader(cells: readonly (readonly unknown[])[], wanted: readonly Col[]): { first: number; col: Partial<Record<Col, number>> } | null {
  for (let r = 0; r < Math.min(cells.length, HEADER_WITHIN); r++) {
    const top = (cells[r] ?? []).map(norm);
    const outlet = at(NAMES.outlet_code, top);
    if (outlet < 0) continue;
    const below = cells[r + 1] ?? [];
    const two = blank(below[outlet]) && below.some((c) => !blank(c));
    const names = two ? Array.from({ length: Math.max(top.length, below.length) }, (_, i) => (blank(below[i]) ? top[i] ?? "" : norm(below[i]))) : top;
    const col: Partial<Record<Col, number>> = { outlet_code: outlet };
    for (const c of wanted) if (c !== "outlet_code") { const i = at(NAMES[c], names); if (i >= 0) col[c] = i; }
    return { first: r + (two ? 2 : 1), col };
  }
  return null;
}

interface Sheet { rows: unknown[]; sheetRows: number[]; issues: SheetIssue[] }
function read(cells: readonly (readonly unknown[])[], wanted: readonly Col[], need: readonly Col[], max: number, row: (get: (c: Col) => unknown, issue: (c: Col, code: string) => void) => Record<string, unknown>[], key: (o: Record<string, unknown>) => string): Parsed {
  const out: Sheet = { rows: [], sheetRows: [], issues: [] };
  const h = findHeader(cells, wanted);
  if (!h) return { ...out, issues: [{ row: 1, column: "outlet_code", code: "missing_header" }] };
  for (const c of need) if (h.col[c] === undefined) out.issues.push({ row: h.first, column: c, code: "missing_header" });
  if (out.issues.length) return out;
  const seen = new Set<string>();
  for (let i = h.first; i < cells.length; i++) {
    const r = cells[i] ?? [];
    const get = (c: Col): unknown => (h.col[c] === undefined ? undefined : r[h.col[c]!]);
    // A line without an outlet and without a figure is a gap, a sub-total or a note under the list.
    if (blank(get("outlet_code")) && blank(get("std_target"))) continue;
    let bad = false;
    const made = row(get, (c, code) => { bad = true; out.issues.push({ row: i + 1, column: c, code }); });
    if (bad) continue;
    if (made.some((o) => seen.has(key(o)))) { out.issues.push({ row: i + 1, column: "outlet_code", code: "duplicate" }); continue; }
    for (const o of made) { seen.add(key(o)); out.rows.push(o); out.sheetRows.push(i + 1); }
    if (out.rows.length > max) return { rows: [], sheetRows: [], issues: [{ row: i + 1, column: "sheet", code: "too_many_rows" }] };
  }
  if (out.rows.length === 0 && out.issues.length === 0) out.issues.push({ row: 1, column: "sheet", code: "no_rows" });
  return out;
}

const codeOf = (v: unknown): string | null => { const s = String(v ?? "").trim(); return OUTLET_CODE.test(s) ? s : null; };

export interface ShopListOptions {
  /** Whole number for every shop, used where the list has no memo target. */
  memoTarget: string;
  /** Leave the slab of the list out: the server takes the slab the target reaches. */
  slabFromTarget: boolean;
}

/** The shops of a campaign. Only the outlet code is needed; a stick target needs a memo target, from the list or from the form. */
export function parseShopList(cells: readonly (readonly unknown[])[], o: ShopListOptions): Parsed {
  const every = wholeOf(o.memoTarget, MAX_MEMO_TARGET);
  return read(cells, ["slab", "base_target", "std_target", "memo_target", "month"], [], MAX_SHOPS, (get, issue) => {
    const out: Record<string, unknown> = {};
    const code = codeOf(get("outlet_code"));
    if (code === null) issue("outlet_code", blank(get("outlet_code")) ? "required" : "invalid"); else out.outlet_code = code;
    if (!o.slabFromTarget && !blank(get("slab"))) out.slab = String(get("slab")).trim().slice(0, 80);
    const dec = (c: "base_target" | "std_target") => { if (blank(get(c))) return undefined; const v = dec3Of(get(c)); if (v === null) issue(c, "invalid"); return v ?? undefined; };
    const std = dec("std_target"); const base = dec("base_target") ?? std; // the vendor's lists show one figure for both
    if (std !== undefined) {
      const memo = blank(get("memo_target")) ? every : wholeOf(get("memo_target"), MAX_MEMO_TARGET);
      if (memo === null) issue("memo_target", blank(get("memo_target")) ? "memo_needed" : "invalid");
      out.std_target = std; out.memo_target = memo;
    }
    if (base !== undefined) out.base_target = base;
    if (!blank(get("month"))) { const m = monthOf(get("month")); if (m === null) issue("month", "invalid"); else out.month = m; }
    return [out];
  }, (x) => `${String(x.outlet_code)} ${String(x.month ?? "")}`);
}

/** The three months of a calendar quarter ("2026-Q4"). */
export function monthsOfQuarter(quarter: string): string[] {
  const m = /^(\d{4})-Q([1-4])$/.exec(quarter);
  return m ? [1, 2, 3].map((n) => `${m[1]}-${String((Number(m[2]) - 1) * 3 + n).padStart(2, "0")}`) : [];
}
/** The quarter of a business date. */
export const quarterOf = (day: string): string => `${day.slice(0, 4)}-Q${Math.ceil(Number(day.slice(5, 7)) / 3)}`;

/** The Astha retailers of a quarter: a row with a month is that month's target; a list without months gives every month of the quarter the same target. */
export function parseAsthaList(cells: readonly (readonly unknown[])[], quarter: string): Parsed {
  const months = monthsOfQuarter(quarter);
  return read(cells, ["slab", "brand_code", "month", "std_target", "memo_target", "value_target_taka"], ["std_target", "memo_target"], MAX_ASTHA_ROWS, (get, issue) => {
    const out: Record<string, unknown> = {};
    const code = codeOf(get("outlet_code"));
    if (code === null) issue("outlet_code", blank(get("outlet_code")) ? "required" : "invalid"); else out.outlet_code = code;
    if (!blank(get("brand_code"))) { const b = codeOf(get("brand_code")); if (b === null) issue("brand_code", "invalid"); else out.brand_code = b; }
    if (!blank(get("slab"))) out.tier = String(get("slab")).trim().slice(0, 60);
    const std = dec3Of(get("std_target")); if (std === null) issue("std_target", blank(get("std_target")) ? "required" : "invalid"); else out.std_target = std;
    const memo = blank(get("memo_target")) ? null : wholeOf(get("memo_target"), MAX_MEMO_TARGET); if (memo === null) issue("memo_target", blank(get("memo_target")) ? "required" : "invalid"); else out.memo_target = memo;
    if (!blank(get("value_target_taka"))) { const v = takaCellToMtk(get("value_target_taka")); if (v === null) issue("value_target_taka", "invalid"); else out.value_target_mtk = String(v); }
    if (blank(get("month"))) return months.map((month) => ({ ...out, month }));
    const m = monthOf(get("month"));
    if (m === null) issue("month", "invalid"); else if (!months.includes(m)) issue("month", "other_quarter");
    return [{ ...out, month: m }];
  }, (x) => `${String(x.outlet_code)} ${String(x.brand_code ?? "")} ${String(x.month)}`);
}

export const shopTemplate = (month: string, slab: string): string[][] => [["outlet_code", "slab", "std_target", "memo_target", "month"], ["DHK-334-001", slab, "2000", "14", month]];
export const asthaTemplate = (quarter: string): string[][] => [["outlet_code", "category", "month", "std_target", "memo_target"], ...monthsOfQuarter(quarter).map((m) => ["DHK-334-001", "Gold", m, "5000", "12"])];

const UUID4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
type Problem = { pointer: string; code: string };
const rowsRule = (body: Record<string, unknown>, members: readonly string[], rowMembers: readonly string[], max: number): Problem[] => {
  const out: Problem[] = [];
  for (const k of Object.keys(body)) if (!members.includes(k)) out.push({ pointer: `/${k}`, code: "unknown_member" });
  if (typeof body.batch_uuid !== "string" || !UUID4.test(body.batch_uuid)) out.push({ pointer: "/batch_uuid", code: "invalid" });
  if (!Array.isArray(body.rows) || body.rows.length < 1 || body.rows.length > max) return [...out, { pointer: "/rows", code: "invalid" }];
  const i = body.rows.findIndex((r) => typeof r !== "object" || r === null || Array.isArray(r) || Object.keys(r).some((k) => !rowMembers.includes(k)) || typeof (r as { outlet_code?: unknown }).outlet_code !== "string");
  if (i >= 0) out.push({ pointer: `/rows/${i}`, code: "invalid" });
  return out;
};
/** Shape rules of the proxy; the API judges every row. */
export const shopListRules = (dry: boolean, body: Record<string, unknown>): Problem[] => [
  ...rowsRule(body, ["batch_uuid", "rows", "dry_run", "skip_errors", "change_reason"], ["outlet_code", "slab", "base_target", "std_target", "memo_target", "month"], MAX_SHOPS),
  ...(body.dry_run === dry ? [] : [{ pointer: "/dry_run", code: "invalid" }]),
];
export const asthaListRules = (body: Record<string, unknown>): Problem[] => [
  ...rowsRule(body, ["batch_uuid", "rows", "quarter", "change_reason"], ["outlet_code", "brand_code", "month", "std_target", "memo_target", "value_target_mtk", "tier"], MAX_ASTHA_ROWS),
  ...(typeof body.quarter === "string" && monthsOfQuarter(body.quarter).every((m) => MONTH.test(m)) && monthsOfQuarter(body.quarter).length === 3 ? [] : [{ pointer: "/quarter", code: "invalid" }]),
];
