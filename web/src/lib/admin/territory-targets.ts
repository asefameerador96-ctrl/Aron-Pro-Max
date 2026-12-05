// Territory target set (lane targets-parity, contract 1.61.0, owner ruling 2 of 2026-12-04): a TSO downloads the semi-filled
// workbook of his territory and month, types the new month target, uploads it and submits it; the DMO, the Wing Manager and the
// Target Portal Owner approve it. The browser reads the filled sheet and checks its shape; the server checks routes, variants
// and reach (preview, then submission). Quantities are BASE units (sticks, pieces, dozens). Wire types come from the contract.
import type { Role, Schemas } from "@/contract/types";
import { latinDigits } from "./taka";

export type AllocationRow = Schemas["TerritoryTargetAllocationRow"];
export type AllocationList = Schemas["TerritoryTargetAllocationList"];
export type SetRow = Schemas["TerritoryTargetSetRow"];
export type SetResult = Schemas["TerritoryTargetSetResult"];

/** Who opens the page (the API repeats the check and judges the reach). */
export const TERRITORY_TARGET_ROLES = ["TSO", "DMO", "WM", "NATIONAL", "SUPPORT", "ADMIN", "SUPERADMIN"] as const satisfies readonly Role[];
/** Who may upload and submit (a TSO for his territory; the portal admins for any). */
export const TERRITORY_TARGET_SUBMIT_ROLES = ["TSO", "ADMIN", "SUPERADMIN"] as const satisfies readonly Role[];

/** Who has Target Approve List in the menu: the TSO follows his own set, the DMO, the Wing Manager and the Target Portal Owner decide (the API judges each row). */
export const TARGET_APPROVE_ROLES = ["TSO", "DMO", "WM", "ADMIN", "SUPERADMIN"] as const satisfies readonly Role[];
/** Who has Target Revise List in the menu: the head-office levels, as in the vendor portal (the TSO menu there has no revise list). */
export const TARGET_REVISE_ROLES = ["DMO", "WM", "NATIONAL", "SUPPORT", "ADMIN", "SUPERADMIN"] as const satisfies readonly Role[];

export const MAX_SET_ROWS = 20_000;
export const MAX_QTY_BASE = 1_000_000_000;
export const MONTH_RE = /^\d{4}-(0[1-9]|1[0-2])$/;
export const UUID_V4_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const ROUTE_CODE = /^[A-Za-z0-9][A-Za-z0-9._/-]{0,39}$/;

/** The three columns the upload reads; every other column of the workbook (names, last month, growth %) is ignored. */
const ALIASES = {
  route: ["route_code"],
  variant: ["variant_id"],
  quantity: ["new_month_target"],
} as const;
export type SheetColumn = keyof typeof ALIASES | "sheet";
const norm = (v: unknown) => String(v ?? "").trim().toLowerCase().replace(/[\s-]+/g, "_");
const blank = (c: unknown) => c === null || c === undefined || String(c).trim() === "";

export interface SheetIssue {
  /** Sheet row (header = 1). */
  row: number;
  column: SheetColumn;
  code: "missing_header" | "required" | "invalid" | "duplicate" | "too_many_rows" | "no_rows";
}
export interface ParsedSet {
  rows: SetRow[];
  /** Sheet row number of each entry of `rows`, so a server error "row n" points at the sheet. */
  sheetRows: number[];
  issues: SheetIssue[];
}

/** A whole number of base units, 0 to 1,000,000,000: an integer cell or digits (Bengali digits accepted); no decimals. */
export function wholeOf(cell: unknown, max: number): number | null {
  if (typeof cell === "number") return Number.isSafeInteger(cell) && cell >= 0 && cell <= max ? cell : null;
  if (typeof cell !== "string") return null;
  const s = latinDigits(cell.trim());
  if (!/^\d{1,10}$/.test(s)) return null;
  const n = Number(s);
  return n <= max ? n : null;
}

/**
 * Reads the cells of the sheet `Target` (header row first). A row whose New Month Target is empty is NOT a target and is left out
 * (the workbook lists every route and variant; the TSO fills the ones he sets). A typed 0 is sent: it clears the cell.
 */
export function parseTerritorySheet(cells: readonly (readonly unknown[])[]): ParsedSet {
  const issues: SheetIssue[] = [];
  const header = (cells[0] ?? []).map(norm);
  const col = {} as Record<keyof typeof ALIASES, number>;
  for (const k of Object.keys(ALIASES) as (keyof typeof ALIASES)[]) {
    col[k] = header.findIndex((h) => (ALIASES[k] as readonly string[]).includes(h));
    if (col[k] < 0) issues.push({ row: 1, column: k, code: "missing_header" });
  }
  if (issues.length) return { rows: [], sheetRows: [], issues };
  const rows: SetRow[] = [];
  const sheetRows: number[] = [];
  const seen = new Set<string>();
  cells.slice(1).forEach((r, i) => {
    const row = i + 2;
    if (!r || r.every(blank) || blank(r[col.quantity])) return;
    if (rows.length >= MAX_SET_ROWS) {
      if (!issues.some((x) => x.code === "too_many_rows")) issues.push({ row, column: "sheet", code: "too_many_rows" });
      return;
    }
    const route = String(r[col.route] ?? "").trim();
    const variant = wholeOf(r[col.variant], Number.MAX_SAFE_INTEGER);
    const qty = wholeOf(r[col.quantity], MAX_QTY_BASE);
    let bad = false;
    const add = (column: SheetColumn, code: SheetIssue["code"]) => {
      issues.push({ row, column, code });
      bad = true;
    };
    if (route === "") add("route", "required");
    else if (!ROUTE_CODE.test(route)) add("route", "invalid");
    if (blank(r[col.variant])) add("variant", "required");
    else if (variant === null || variant < 1) add("variant", "invalid");
    if (qty === null) add("quantity", "invalid");
    if (bad) return;
    const key = `${route}\u0000${variant}`;
    if (seen.has(key)) return void issues.push({ row, column: "route", code: "duplicate" });
    seen.add(key);
    rows.push({ route_code: route, variant_id: variant!, qty_base: qty! });
    sheetRows.push(row);
  });
  if (rows.length === 0 && issues.length === 0) issues.push({ row: 1, column: "sheet", code: "no_rows" });
  return { rows, sheetRows, issues };
}

/** Shape rules the proxy applies before calling the API (the API validates routes, variants, reach and state again). */
export function territoryTargetRules(op: "validate" | "commit", body: Record<string, unknown>): { pointer: string; code: string }[] {
  const out: { pointer: string; code: string }[] = [];
  for (const k of Object.keys(body)) if (!["batch_uuid", "territory_id", "month", "rows", "preview_sha256"].includes(k)) out.push({ pointer: `/${k}`, code: "unknown_member" });
  if (typeof body.batch_uuid !== "string" || !UUID_V4_RE.test(body.batch_uuid)) out.push({ pointer: "/batch_uuid", code: "invalid" });
  if (typeof body.territory_id !== "number" || !Number.isSafeInteger(body.territory_id) || body.territory_id < 1) out.push({ pointer: "/territory_id", code: "invalid" });
  if (typeof body.month !== "string" || !MONTH_RE.test(body.month)) out.push({ pointer: "/month", code: "invalid" });
  if (body.preview_sha256 !== undefined && (op !== "commit" || typeof body.preview_sha256 !== "string" || !/^[0-9a-f]{64}$/.test(body.preview_sha256))) out.push({ pointer: "/preview_sha256", code: "invalid" });
  const rows = body.rows;
  if (!Array.isArray(rows) || rows.length < 1 || rows.length > MAX_SET_ROWS) out.push({ pointer: "/rows", code: "invalid" });
  else {
    for (let i = 0; i < rows.length; i++) {
      const r = rows[i] as Record<string, unknown> | null;
      const ok =
        typeof r === "object" && r !== null && Object.keys(r).every((k) => ["route_code", "variant_id", "qty_base"].includes(k)) &&
        typeof r.route_code === "string" && ROUTE_CODE.test(r.route_code) &&
        typeof r.variant_id === "number" && Number.isSafeInteger(r.variant_id) && r.variant_id >= 1 &&
        typeof r.qty_base === "number" && Number.isSafeInteger(r.qty_base) && r.qty_base >= 0 && r.qty_base <= MAX_QTY_BASE;
      if (!ok) {
        out.push({ pointer: `/rows/${i}`, code: "invalid" });
        break; // one bad row is enough to refuse; the report comes from the preview
      }
    }
  }
  return out;
}

/** The month of a query value, or the current Dhaka month. */
export function monthOr(value: string | undefined, current: string): string {
  return value && MONTH_RE.test(value) ? value : current;
}

/** A positive id of a query value (wing, division, territory), or undefined. */
export function idOf(value: string | null | undefined): number | undefined {
  if (!value || !/^[1-9]\d{0,14}$/.test(value)) return undefined;
  return Number(value);
}

/** Colour class of a status cell of the report (`approved (...)`, `rejected (...)`, `pending`, `-` or empty). */
export function statusTone(cell: string): "ok" | "bad" | "wait" | "none" {
  if (cell.startsWith("approved")) return "ok";
  if (cell.startsWith("rejected")) return "bad";
  if (cell === "pending") return "wait";
  return "none";
}

/** The Approval Status of a row as the current portal words it: the level a pending set waits at ("WMO approval pending"), or how it ended. */
export function approvalStatusKey(r: Pick<AllocationRow, "status" | "current_level">): "pending_1" | "pending_2" | "pending_3" | "pending_n" | "approved" | "rejected" | "superseded" | "not_uploaded" {
  if (r.status !== "pending_approval") return r.status;
  return r.current_level === 1 ? "pending_1" : r.current_level === 2 ? "pending_2" : r.current_level === 3 ? "pending_3" : "pending_n";
}

/** Growth of a new target over last month in hundredths of a percent, or null when there was no target last month. */
export function growthBp(newQty: number, lastQty: number): number | null {
  return lastQty > 0 ? Math.round(((newQty - lastQty) * 10000) / lastQty) : null;
}
