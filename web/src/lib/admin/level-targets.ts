// Wing, division, territory and zone targets (lane target-portal-2, D-TARGET-PORTAL-10..13). Pure logic, no I/O: the sheet (CSV or XLSX) parser
// that turns area and product CODES into the ids the API takes, the copy-from-previous-month draft, the proxy's shape rules and the helpers the
// preview and history views share. A target at each level is entered or uploaded, never computed from another level. The server stays the
// authority for scope, units and months (preview, then commit exactly the previewed content: contract 1.56.0 `preview_sha256`).
import type { Schemas } from "@/contract/types";
import { latinDigits } from "./taka";

export const LEVELS = ["wing", "division", "territory", "zone"] as const;
export type Level = (typeof LEVELS)[number];
export const PRODUCT_LEVELS = ["sku", "brand"] as const;
export type ProductLevel = (typeof PRODUCT_LEVELS)[number];
export const UNITS = ["stick", "piece", "dozen"] as const;
export type Unit = (typeof UNITS)[number];

/** `cfg.target.upload_max_rows` default (the server bound is the setting; this is the browser's first line). */
export const MAX_LEVEL_ROWS = 20_000;
export const MAX_MEMO = 1_000_000;

export type LevelTarget = Schemas["LevelTarget"];
export type TargetRevision = Schemas["TargetRevision"];
export type TargetBatchResult = Schemas["TargetBatchResult"];

/** One line as the API takes it (`putTargets` rows). */
export interface LevelRow {
  scope_type: Level;
  scope_id: number;
  product_level: ProductLevel;
  product_id: number;
  /** Decimal string, up to 3 decimals, in `std_unit`. */
  std_target: string;
  std_unit: Unit;
  memo_target: number;
}

/** What the draft shows for a line: the row plus the codes the user typed (the API wants ids). */
export interface DraftLine extends LevelRow {
  scope_code: string;
  product_code: string;
}

export interface Lookups {
  scopes: Record<Level, Record<string, { id: number; name: string }>>;
  skus: Record<string, { id: number; unit: Unit; name: string }>;
  brands: Record<string, { id: number; name: string }>;
}

export const emptyLookups = (): Lookups => ({ scopes: { wing: {}, division: {}, territory: {}, zone: {} }, skus: {}, brands: {} });

export interface SheetIssue {
  row: number;
  column: "level" | "scope" | "product_level" | "product" | "quantity" | "unit" | "memo" | "sheet";
  code: "missing_header" | "required" | "invalid" | "unknown_scope" | "unknown_product" | "duplicate" | "too_many_rows" | "no_rows";
}

export interface ParsedLevelSheet {
  lines: DraftLine[];
  /** Sheet row number (header = 1) of each line, so a server error "row n of the batch" points at the file. */
  sheetRows: number[];
  issues: SheetIssue[];
}

export const HEADERS = { level: "level", scope: "scope_code", product_level: "product_level", product: "product_code", quantity: "quantity_base", unit: "unit", memo: "memo_target" } as const;
const REQUIRED_HEADERS = ["level", "scope", "product_level", "product", "quantity"] as const;

const ALIASES: Record<keyof typeof HEADERS, readonly string[]> = {
  level: ["level", "scope_type", "scope_level"],
  scope: ["scope_code", "scope", "area", "area_code", "code"],
  product_level: ["product_level", "product_type"],
  product: ["product_code", "product", "sku_code", "sku", "brand_code", "brand"],
  quantity: ["quantity_base", "quantity", "qty", "std_target", "target"],
  unit: ["unit", "std_unit"],
  memo: ["memo_target", "memo", "memos"],
};
const norm = (v: unknown) => String(v ?? "").trim().toLowerCase().replace(/[\s-]+/g, "_");
const blank = (v: unknown) => v === undefined || v === null || String(v).trim() === "";
const CODE = /^[A-Za-z0-9][A-Za-z0-9._/-]{0,39}$/;

/** A quantity cell: a number or digits with at most 3 decimals (Bengali digits accepted, no thousands separators). Returns the decimal string as the API wants it, or null. */
export function quantityOf(cell: unknown): string | null {
  let s: string;
  if (typeof cell === "number") {
    if (!Number.isFinite(cell) || cell < 0 || cell > 999_999_999_999) return null;
    s = String(cell);
    if (/e/i.test(s)) return null;
  } else if (typeof cell === "string") s = latinDigits(cell.trim()).replace(/٫/g, ".");
  else return null;
  const m = /^(\d{1,12})(?:\.(\d{1,3}))?$/.exec(s);
  if (!m) return null;
  return m[2] === undefined ? m[1]! : `${m[1]}.${m[2]}`;
}

/** A whole memo count (a number cell or digits, Bengali digits accepted); a blank cell is 0. */
export function memoOf(cell: unknown): number | null {
  if (blank(cell)) return 0;
  const n = typeof cell === "number" ? cell : /^\d{1,7}$/.test(latinDigits(String(cell).trim())) ? Number(latinDigits(String(cell).trim())) : NaN;
  return Number.isSafeInteger(n) && n >= 0 && n <= MAX_MEMO ? n : null;
}

/** Reads the cells of the first sheet (header row first) and resolves area and product codes with the lookups. A bad line is reported with its sheet row; the lines before and after it still read. */
export function parseLevelSheet(cells: readonly (readonly unknown[])[], lookups: Lookups): ParsedLevelSheet {
  const issues: SheetIssue[] = [];
  const header = (cells[0] ?? []).map(norm);
  const col = {} as Record<keyof typeof HEADERS, number>;
  for (const k of Object.keys(HEADERS) as (keyof typeof HEADERS)[]) col[k] = header.findIndex((h) => ALIASES[k].includes(h));
  for (const k of REQUIRED_HEADERS) if (col[k] < 0) issues.push({ row: 1, column: k, code: "missing_header" });
  if (issues.length) return { lines: [], sheetRows: [], issues };
  const lines: DraftLine[] = [];
  const sheetRows: number[] = [];
  const seen = new Set<string>();
  let used = 0;
  cells.slice(1).forEach((r, i) => {
    const row = i + 2;
    if (!r || r.every(blank)) return;
    if (++used > MAX_LEVEL_ROWS) {
      if (used === MAX_LEVEL_ROWS + 1) issues.push({ row, column: "sheet", code: "too_many_rows" });
      return;
    }
    let bad = false;
    const add = (column: SheetIssue["column"], code: SheetIssue["code"]) => {
      issues.push({ row, column, code });
      bad = true;
    };
    const level = norm(r[col.level]);
    if (blank(r[col.level])) add("level", "required");
    else if (!(LEVELS as readonly string[]).includes(level)) add("level", "invalid");
    const scopeCode = String(r[col.scope] ?? "").trim();
    let scope: { id: number; name: string } | undefined;
    if (scopeCode === "") add("scope", "required");
    else if (!CODE.test(scopeCode)) add("scope", "invalid");
    else if ((LEVELS as readonly string[]).includes(level)) {
      scope = lookups.scopes[level as Level][scopeCode];
      if (!scope) add("scope", "unknown_scope");
    }
    const pl = norm(r[col.product_level]);
    if (blank(r[col.product_level])) add("product_level", "required");
    else if (!(PRODUCT_LEVELS as readonly string[]).includes(pl)) add("product_level", "invalid");
    const productCode = String(r[col.product] ?? "").trim();
    let productId = 0;
    let skuUnit: Unit | null = null;
    if (productCode === "") add("product", "required");
    else if (!CODE.test(productCode)) add("product", "invalid");
    else if (pl === "sku") {
      const s = lookups.skus[productCode];
      if (!s) add("product", "unknown_product");
      else {
        productId = s.id;
        skuUnit = s.unit;
      }
    } else if (pl === "brand") {
      const b = lookups.brands[productCode];
      if (!b) add("product", "unknown_product");
      else productId = b.id;
    }
    const qty = quantityOf(r[col.quantity]);
    if (blank(r[col.quantity])) add("quantity", "required");
    else if (qty === null) add("quantity", "invalid");
    let unit: Unit | null = null;
    if (col.unit >= 0 && !blank(r[col.unit])) {
      const u = norm(r[col.unit]);
      if ((UNITS as readonly string[]).includes(u)) unit = u as Unit;
      else add("unit", "invalid");
    } else unit = skuUnit ?? "stick";
    const memo = col.memo >= 0 ? memoOf(r[col.memo]) : 0;
    if (memo === null) add("memo", "invalid");
    if (bad) return;
    const key = `${level}\u0000${scope!.id}\u0000${pl}\u0000${productId}`;
    if (seen.has(key)) return void issues.push({ row, column: "scope", code: "duplicate" });
    seen.add(key);
    lines.push({ scope_type: level as Level, scope_id: scope!.id, product_level: pl as ProductLevel, product_id: productId, std_target: qty!, std_unit: unit!, memo_target: memo!, scope_code: scopeCode, product_code: productCode });
    sheetRows.push(row);
  });
  if (lines.length === 0 && issues.length === 0) issues.push({ row: 1, column: "sheet", code: "no_rows" });
  return { lines, sheetRows, issues };
}

/** Sheet rows of the downloadable template: the header and one example line per kind. */
export function templateCells(): string[][] {
  return [Object.values(HEADERS), ["wing", "W-CEN", "sku", "MaxR-20S", "90000", "stick", "300"], ["territory", "T-DHK-N", "brand", "Maxim", "25000.5", "stick", "40"]];
}

export const rowKey = (r: Pick<LevelRow, "scope_type" | "scope_id" | "product_level" | "product_id">) => `${r.scope_type}|${r.scope_id}|${r.product_level}|${r.product_id}`;

/** Draft rows to the request members (ids and numbers only; the codes stay on the page). */
export const toRows = (lines: readonly DraftLine[]): LevelRow[] => lines.map(({ scope_type, scope_id, product_level, product_id, std_target, std_unit, memo_target }) => ({ scope_type, scope_id, product_level, product_id, std_target, std_unit, memo_target }));

export function previousMonth(month: string): string {
  const [y, m] = month.split("-").map(Number) as [number, number];
  return m === 1 ? `${y - 1}-12` : `${y}-${String(m - 1).padStart(2, "0")}`;
}

const INVERSE = (l: Lookups) => {
  const scopes = {} as Record<Level, Map<number, string>>;
  for (const lv of LEVELS) scopes[lv] = new Map(Object.entries(l.scopes[lv]).map(([code, v]) => [v.id, code]));
  return { scopes, skus: new Map(Object.entries(l.skus).map(([c, v]) => [v.id, c])), brands: new Map(Object.entries(l.brands).map(([c, v]) => [v.id, c])) };
};

/** Copy from the previous period: the targets in force become draft lines the maker edits before submitting (nothing is saved). A line whose area or product the lookups no longer know is counted as skipped. */
export function copyFromPrevious(items: readonly LevelTarget[], lookups: Lookups): { lines: DraftLine[]; skipped: number } {
  const inv = INVERSE(lookups);
  const lines: DraftLine[] = [];
  let skipped = 0;
  for (const it of items) {
    const level = it.scope_type as string;
    if (!(LEVELS as readonly string[]).includes(level) || (it.product_level !== "sku" && it.product_level !== "brand")) {
      skipped++;
      continue;
    }
    const scopeCode = inv.scopes[level as Level].get(it.scope_id);
    const productCode = (it.product_level === "sku" ? inv.skus : inv.brands).get(it.product_id);
    if (!scopeCode || !productCode) {
      skipped++;
      continue;
    }
    lines.push({ scope_type: level as Level, scope_id: it.scope_id, product_level: it.product_level, product_id: it.product_id, std_target: it.std_target, std_unit: it.std_unit as Unit, memo_target: it.memo_target, scope_code: scopeCode, product_code: productCode });
  }
  return { lines, skipped };
}

/** The draft as it would be sent, for the "changed since the preview" check. */
export const draftSignature = (lines: readonly DraftLine[]): string => JSON.stringify([...toRows(lines)].sort((a, b) => (rowKey(a) < rowKey(b) ? -1 : 1)));

/** Issue code (client or server) to its message key; a code without a message shows the generic text. */
export function problemKey(code: string): string {
  return `ltg.problem.${PROBLEM_CODES.has(code) ? code : "other"}`;
}
export function warningKey(code: string): string {
  return `ltg.warning.${["unchanged", "replaces_live", "zero_target"].includes(code) ? code : "other"}`;
}
const PROBLEM_CODES = new Set([
  "missing_header", "required", "invalid", "unknown_scope", "unknown_product", "duplicate", "duplicate_row", "too_many_rows", "no_rows", "invalid_scope_type", "use_route_targets", "invalid_scope",
  "inactive_scope", "out_of_scope", "invalid_product_level", "invalid_product", "inactive_product", "unit_not_base", "invalid_quantity", "invalid_unit", "invalid_memo", "past_month",
]);

/** Server preview member (`TargetRowIssue.column`) to the draft's column label key. */
export const COLUMN_KEYS: Record<string, string> = { scope: "ltg.col.scope", product: "ltg.col.product", quantity: "ltg.col.quantity", unit: "ltg.col.unit", memo: "ltg.col.memo", level: "ltg.col.level", product_level: "ltg.col.product", month: "ltg.month" };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const MEMBERS = ["batch_uuid", "month", "rows", "dry_run", "preview_sha256", "change_reason"];
const ROW_MEMBERS = ["scope_type", "scope_id", "product_level", "product_id", "std_target", "std_unit", "memo_target"];

/** Shape rules the proxy applies before calling the API (the API validates scope, products, units and months again). A preview sends `dry_run: true`; a commit sends no `dry_run` (or false) and may carry the preview hash. */
export function levelTargetRules(op: "validate" | "commit", body: Record<string, unknown>): { pointer: string; code: string }[] {
  const out: { pointer: string; code: string }[] = [];
  for (const k of Object.keys(body)) if (!MEMBERS.includes(k)) out.push({ pointer: `/${k}`, code: "unknown_member" });
  if (typeof body.batch_uuid !== "string" || !UUID.test(body.batch_uuid)) out.push({ pointer: "/batch_uuid", code: "invalid" });
  if (typeof body.month !== "string" || !/^\d{4}-(0[1-9]|1[0-2])$/.test(body.month)) out.push({ pointer: "/month", code: "invalid" });
  if (op === "validate" ? body.dry_run !== true : body.dry_run !== undefined && body.dry_run !== false) out.push({ pointer: "/dry_run", code: "invalid" });
  if (body.preview_sha256 !== undefined && (op === "validate" || typeof body.preview_sha256 !== "string" || !/^[0-9a-f]{64}$/.test(body.preview_sha256))) out.push({ pointer: "/preview_sha256", code: "invalid" });
  const rows = body.rows;
  if (!Array.isArray(rows) || rows.length < 1 || rows.length > MAX_LEVEL_ROWS) out.push({ pointer: "/rows", code: "invalid" });
  else {
    const seen = new Set<string>();
    for (let i = 0; i < rows.length; i++) {
      const r = rows[i] as Record<string, unknown> | null;
      const ok =
        typeof r === "object" && r !== null && Object.keys(r).every((k) => ROW_MEMBERS.includes(k)) &&
        (LEVELS as readonly string[]).includes(String(r.scope_type)) && Number.isSafeInteger(r.scope_id) && (r.scope_id as number) >= 1 &&
        (PRODUCT_LEVELS as readonly string[]).includes(String(r.product_level)) && Number.isSafeInteger(r.product_id) && (r.product_id as number) >= 1 &&
        typeof r.std_target === "string" && quantityOf(r.std_target) !== null && (UNITS as readonly string[]).includes(String(r.std_unit)) &&
        Number.isSafeInteger(r.memo_target) && (r.memo_target as number) >= 0 && (r.memo_target as number) <= MAX_MEMO;
      if (!ok) {
        out.push({ pointer: `/rows/${i}`, code: "invalid" });
        break; // one bad row is enough to refuse; the report comes from the preview
      }
      const k = rowKey(r as unknown as LevelRow);
      if (seen.has(k)) {
        out.push({ pointer: `/rows/${i}`, code: "duplicate" });
        break;
      }
      seen.add(k);
    }
  }
  return out;
}
