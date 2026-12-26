// The target grid of one territory and month (lane portal-parity, D-TARGET-ENGINE-03, docs/reports/14-territory-target.md): the column layout
// shared by the page, the preview and the workbook, the totals, and the reader of a filled workbook. The figures come from the API
// (`getTerritoryTargetGrid`); only "Edited By TSO" is typed. The layout must stay equal to the server's TargetGridXlsx.kt.
import type { Schemas } from "@/contract/types";
import { MAX_QTY_BASE, wholeOf, type SetRow } from "./territory-targets";

export type Grid = Schemas["TerritoryTargetGrid"];
export type GridVariant = Schemas["TerritoryTargetGridVariant"];
export type GridRoute = Schemas["TerritoryTargetGridRoute"];
/** The typed text per `cellKey(route code, variant id)`. */
export type Typed = Record<string, string>;

export const cellKey = (routeCode: string, variantId: number) => `${routeCode}|${variantId}`;

/** Positions inside one mother column. */
export const COL = { avg: 3, cont: 4, prefilled: 5, edited: 6, memo: 7, memoTarget: 10 } as const;
export const BLOCK = 11;
export const FIXED = ["Wing", "Division", "Territory", "House", "Zone", "Route_Id", "Route", "Route_Frequency", "Service_Day"] as const;
export const SHEET = "Target Setting Sample";
export const META_SHEET = "Grid";
const CATEGORY: Record<string, string> = { cigarette: "Total Cigarette", bidi: "Total Bidi", lighter: "Total Lighter", match: "Total Match" };

export interface Block {
  title: string;
  /** Index of the variant, or null for a total. */
  variant: number | null;
  /** The variants a total adds up. */
  parts: number[];
}

/** The mother columns: the variants in catalogue order, a total after a brand of several variants, a total after each category. */
export function blocksOf(variants: readonly Pick<GridVariant, "name" | "category" | "brand_id" | "brand">[]): Block[] {
  const out: Block[] = [];
  const at = variants.map((v, i) => ({ v, i }));
  for (const category of [...new Set(variants.map((v) => v.category))]) {
    const inCategory = at.filter((x) => x.v.category === category);
    for (const brand of [...new Set(inCategory.map((x) => x.v.brand_id))]) {
      const mine = inCategory.filter((x) => x.v.brand_id === brand);
      for (const x of mine) out.push({ title: x.v.name, variant: x.i, parts: [x.i] });
      if (mine.length > 1) out.push({ title: `${mine[0]!.v.brand} Total`, variant: null, parts: mine.map((x) => x.i) });
    }
    out.push({ title: CATEGORY[category] ?? `Total ${category.charAt(0).toUpperCase()}${category.slice(1)}`, variant: null, parts: inCategory.map((x) => x.i) });
  }
  return out;
}

const MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];
export const shortMonth = (month: string) => MONTHS[Number(month.slice(5, 7)) - 1] ?? month;

/** The eleven sub headers, in the workbook's words. */
export function subHeaders(g: Pick<Grid, "months" | "month">): string[] {
  const m = g.months.map(shortMonth);
  const target = shortMonth(g.month);
  return [...m, "Avg", "Cont", `Prefilled target for ${target}`, "Edited By TSO", ...m.map((x) => `${x} Memo`), `Memo Target for ${target}`];
}

export interface Zone {
  id: number;
  name: string;
  routes: GridRoute[];
}
export function zonesOf(g: Pick<Grid, "routes">): Zone[] {
  const out: Zone[] = [];
  for (const r of g.routes) {
    const last = out[out.length - 1];
    if (last && last.id === r.zone_id) last.routes.push(r);
    else out.push({ id: r.zone_id, name: r.zone, routes: [r] });
  }
  return out;
}

export const typedOf = (typed: Typed, routeCode: string, variantId: number): number | null => wholeOf(typed[cellKey(routeCode, variantId)] ?? "", MAX_QTY_BASE);

/** The eleven figures of the routes under one mother column, added up; null = no figure. `avgTotal` is the territory's average of the block. */
export function sumOf(g: Grid, routes: readonly GridRoute[], block: Block, typed: Typed, avgTotal: number): (number | null)[] {
  const out: (number | null)[] = Array<number | null>(BLOCK).fill(null);
  const add = (i: number, v: number | null) => {
    if (v !== null) out[i] = (out[i] ?? 0) + v;
  };
  for (const r of routes)
    for (const vi of block.parts) {
      const c = r.cells[vi];
      if (!c) continue;
      c.sales.forEach((v, i) => add(i, v));
      add(COL.avg, c.sales.reduce((a, b) => a + b, 0) / 3);
      add(COL.prefilled, c.prefilled);
      add(COL.edited, typedOf(typed, r.code, g.variants[vi]!.id));
      c.memos.forEach((v, i) => add(COL.memo + i, v));
      add(COL.memoTarget, c.memo_target);
    }
  out[COL.cont] = avgTotal > 0 ? (out[COL.avg] ?? 0) / avgTotal : 0;
  return out;
}

export const averageOf = (routes: readonly GridRoute[], block: Block): number =>
  routes.reduce((a, r) => a + block.parts.reduce((b, vi) => b + (r.cells[vi]?.sales.reduce((x, y) => x + y, 0) ?? 0) / 3, 0), 0);

/** What the current set of the territory holds, as typed text. */
export function typedFromSet(g: Pick<Grid, "set" | "routes">): Typed {
  const code = new Map(g.routes.map((r) => [r.id, r.code]));
  const out: Typed = {};
  for (const l of g.set?.lines ?? []) {
    const c = code.get(l.route_id);
    if (c) out[cellKey(c, l.variant_id)] = String(l.qty_base);
  }
  return out;
}

export interface CellIssue {
  /** Route name (or the sheet row when the row names no route). */
  row: string;
  column: string;
  code: "not_whole" | "text_in_target";
}

/** Every route x variant of the grid as rows to send; an empty cell is 0. Cells that are not whole numbers come back as issues. */
export function rowsToSend(g: Grid, typed: Typed): { rows: SetRow[]; issues: CellIssue[] } {
  const rows: SetRow[] = [];
  const issues: CellIssue[] = [];
  for (const r of g.routes)
    for (const v of g.variants) {
      const raw = (typed[cellKey(r.code, v.id)] ?? "").trim();
      const qty = raw === "" ? 0 : wholeOf(raw, MAX_QTY_BASE);
      if (qty === null) issues.push({ row: r.name, column: `${v.name} / Edited By TSO`, code: "not_whole" });
      else rows.push({ route_code: r.code, variant_id: v.id, qty_base: qty });
    }
  return { rows, issues };
}

export interface BrandLine {
  brand: string;
  lastMonth: number;
  target: number;
}
/** "Brandwise Target Summary": last month's sale and the target per brand. */
export function brandSummary(g: Grid, typed: Typed): BrandLine[] {
  const out = new Map<number, BrandLine>();
  g.variants.forEach((v, vi) => {
    const line = out.get(v.brand_id) ?? { brand: v.brand, lastMonth: 0, target: 0 };
    for (const r of g.routes) {
      line.lastMonth += r.cells[vi]?.sales[2] ?? 0;
      line.target += typedOf(typed, r.code, v.id) ?? 0;
    }
    out.set(v.brand_id, line);
  });
  return [...out.values()];
}

/** One problem of a filled workbook. `code` picks the sentence; `row` is the sheet row, `column` the column as the workbook names it. */
export interface BookIssue {
  code: "other_file" | "other_territory" | "old_grid" | "config_name" | "criteria" | "grouping" | "modality" | "column_missing" | "column_moved" | "row_unknown" | "row_twice" | "row_missing" | "locked_changed" | "text_in_target" | "no_target";
  row?: number;
  column?: string;
}
export interface Book {
  typed: Typed;
  issues: BookIssue[];
}

/** 0 = A, 26 = AA. */
export function columnLetter(col: number): string {
  let s = "";
  for (let n = col; n >= 0; n = Math.floor(n / 26) - 1) s = String.fromCharCode(65 + (n % 26)) + s;
  return s;
}

type Cells = readonly (readonly unknown[])[];
const text = (v: unknown) => String(v ?? "").replace(/\s+/g, " ").trim();
const FIRST_COL = 1;
const MAX_ISSUES = 200;
const near = (a: unknown, b: number, slack: number) => typeof a === "number" && Math.abs(a - b) <= slack;

/** Reads a filled workbook against the grid it must have come from. Formula cells without a stored result are read as empty and not judged. */
export function readBook(sheet: Cells, meta: Cells, g: Grid): Book {
  const issues: BookIssue[] = [];
  const typed: Typed = {};
  const metaOf = (k: string) => text(meta.find((r) => text(r[0]) === k)?.[1]);
  if (metaOf("grid_sha256") === "") return { typed, issues: [{ code: "other_file" }] };
  if (metaOf("territory_id") !== String(g.territory.id) || metaOf("month") !== g.month) return { typed, issues: [{ code: "other_territory" }] };
  if (metaOf("grid_sha256") !== g.grid_sha256) return { typed, issues: [{ code: "old_grid" }] };

  const cell = (r: number, c: number) => sheet[r]?.[c];
  if (text(cell(4, 3)) === "") issues.push({ code: "config_name" });
  if (text(cell(6, 3)) === "") issues.push({ code: "criteria" });
  if (text(cell(6, 9)) === "") issues.push({ code: "grouping" });
  if (text(cell(6, 13)) === "") issues.push({ code: "modality" });

  // The header must stand where the sample has it: a column that is gone or elsewhere is named and nothing below is read.
  const blocks = blocksOf(g.variants);
  const subs = subHeaders(g);
  const first = FIRST_COL + FIXED.length;
  const mother = (c: number) => text(cell(9, c));
  const headers = new Set((sheet[9] ?? []).map(text));
  const wrong = (name: string, c: number) => void issues.push({ code: headers.has(name) ? "column_moved" : "column_missing", column: `${name} (${columnLetter(c)})` });
  FIXED.forEach((name, i) => {
    if (mother(FIRST_COL + i) !== name) wrong(name, FIRST_COL + i);
  });
  blocks.forEach((b, bi) => {
    const c = first + bi * BLOCK;
    if (mother(c) !== text(b.title)) return wrong(b.title, c);
    subs.forEach((s, i) => {
      if (text(cell(10, c + i)) === text(s)) return;
      const here = Array.from({ length: BLOCK }, (_, k) => text(cell(10, c + k)));
      issues.push({ code: here.includes(text(s)) ? "column_moved" : "column_missing", column: `${b.title} / ${s} (${columnLetter(c + i)})` });
    });
  });
  if (issues.some((i) => i.code === "column_missing" || i.code === "column_moved")) return { typed, issues: issues.slice(0, MAX_ISSUES) };

  const routes = new Map(g.routes.map((r) => [r.code, r]));
  const seen = new Set<string>();
  const avg = blocks.map((b) => averageOf(g.routes, b));
  for (let ri = 11; ri < sheet.length; ri++) {
    const code = text(cell(ri, FIRST_COL + 5));
    if (code === "") continue; // a subtotal, the total or an empty row
    const row = ri + 1;
    const route = routes.get(code);
    if (!route) {
      issues.push({ code: "row_unknown", row, column: code });
      continue;
    }
    if (seen.has(code)) {
      issues.push({ code: "row_twice", row, column: code });
      continue;
    }
    seen.add(code);
    const locked = (c: number, name: string, same: boolean) => {
      if (!same) issues.push({ code: "locked_changed", row, column: `${name} (${columnLetter(c)})` });
    };
    [g.wing, g.division, g.territory.name, route.house, route.zone, route.code, route.name, String(route.frequency), route.service_day].forEach((want, i) => locked(FIRST_COL + i, FIXED[i]!, text(cell(ri, FIRST_COL + i)) === text(want)));
    blocks.forEach((b, bi) => {
      if (b.variant === null) return; // totals are formulas over the variants
      const c = first + bi * BLOCK;
      const x = route.cells[b.variant]!;
      const name = (i: number) => `${b.title} / ${subs[i]}`;
      const mean = x.sales.reduce((a, v) => a + v, 0) / 3;
      x.sales.forEach((v, i) => locked(c + i, name(i), cell(ri, c + i) === v));
      const shownAvg = cell(ri, c + COL.avg);
      const shownCont = cell(ri, c + COL.cont);
      locked(c + COL.avg, name(COL.avg), shownAvg === null || shownAvg === undefined || near(shownAvg, mean, 0.01));
      locked(c + COL.cont, name(COL.cont), shownCont === null || shownCont === undefined || near(shownCont, avg[bi]! > 0 ? mean / avg[bi]! : 0, 0.0001));
      locked(c + COL.prefilled, name(COL.prefilled), x.prefilled === null ? text(cell(ri, c + COL.prefilled)) === "" : cell(ri, c + COL.prefilled) === x.prefilled);
      x.memos.forEach((v, i) => locked(c + COL.memo + i, name(COL.memo + i), cell(ri, c + COL.memo + i) === v));
      locked(c + COL.memoTarget, name(COL.memoTarget), cell(ri, c + COL.memoTarget) === x.memo_target);
      const raw = cell(ri, c + COL.edited);
      if (text(raw) === "") return;
      const qty = wholeOf(raw, MAX_QTY_BASE);
      typed[cellKey(code, g.variants[b.variant]!.id)] = qty === null ? text(raw) : String(qty);
      if (qty === null) issues.push({ code: "text_in_target", row, column: `${name(COL.edited)} (${columnLetter(c + COL.edited)})` });
    });
  }
  for (const r of g.routes) if (!seen.has(r.code)) issues.push({ code: "row_missing", column: `${r.name} (${r.code})` });
  if (issues.length === 0 && !Object.values(typed).some((v) => Number(v) > 0)) issues.push({ code: "no_target" });
  return { typed, issues: issues.slice(0, MAX_ISSUES) };
}
