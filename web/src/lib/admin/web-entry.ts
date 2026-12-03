// Web Entry grid rules (F-WEB-050): integer quantities in the SKU's base unit, sale = issue - return (read-only), calls <= targets.
import type { WebEntryCategoryMemo, WebEntryLine } from "./types";

export interface EntryRow {
  sku_id: number;
  issue: string;
  ret: string;
  memos: string;
  /** Sale split by web-entry class (cfg.web.entry_classes), sub-channel id to typed quantity. */
  cls?: Record<string, string>;
}
export type EntryError = {
  row: number | null;
  field: "issue" | "ret" | "memos" | "calls" | "classes" | "category";
  code: "invalid" | "return_exceeds_issue" | "too_big" | "class_sum" | "required_with_quantity" | "required_for_category" | "below_line_memos";
  /** The category a `category` error is about. */
  category?: string;
};

const INT = /^\d{1,8}$/;
export const MAX_QTY = 10_000_000;
export const MAX_MEMOS = 100_000;

export const saleOf = (r: EntryRow): number | null => {
  if (!INT.test(r.issue || "0") || !INT.test(r.ret || "0")) return null;
  const s = Number(r.issue || "0") - Number(r.ret || "0");
  return s < 0 ? null : s;
};

/** Validate rows and the successful-calls figure; returns the lines to send (rows with any quantity) or the errors. */
/**
 * Vendor rule (D-WEBPORTAL-13): a memo count is mandatory when a quantity is entered, and the TSO types "Total [Category] Memo" per category: one row for a category with
 * a sale, never below the largest memo count of its lines. `catOf` maps a SKU to its category code, `catMemos` the typed category memos; the rows to send come back as
 * `category_memos` (categories with a line that has a quantity or a memo count).
 */
export function buildEntry(
  rows: readonly EntryRow[], calls: string, targetOutlets: number, classes: readonly number[] = [], catOf: Readonly<Record<number, string>> = {}, catMemos: Readonly<Record<string, string>> = {},
): { lines: WebEntryLine[]; errors: EntryError[]; category_memos: WebEntryCategoryMemo[] } {
  const errors: EntryError[] = [];
  const lines: WebEntryLine[] = [];
  rows.forEach((r, i) => {
    const issue = r.issue === "" ? "0" : r.issue;
    const ret = r.ret === "" ? "0" : r.ret;
    const memos = r.memos === "" ? "0" : r.memos;
    let bad = false;
    const check = (field: "issue" | "ret" | "memos", value: string, max: number) => {
      if (INT.test(value) && Number(value) <= max) return;
      errors.push({ row: i, field, code: INT.test(value) ? "too_big" : "invalid" });
      bad = true;
    };
    check("issue", issue, MAX_QTY);
    check("ret", ret, MAX_QTY);
    check("memos", memos, MAX_MEMOS);
    if (!bad && Number(ret) > Number(issue)) errors.push({ row: i, field: "ret", code: "return_exceeds_issue" });
    if (!bad && (Number(issue) > 0 || Number(ret) > 0 || Number(memos) > 0)) {
      const line: WebEntryLine = { sku_id: r.sku_id, issue_qty_base: Number(issue), return_qty_base: Number(ret), memo_count: Number(memos) };
      const sale = Number(issue) - Number(ret);
      if (classes.length === 1) {
        line.class_qty_base = { [String(classes[0])]: sale }; // one class: the whole sale belongs to it
      } else if (classes.length > 1) {
        const typed = classes.map((c) => [String(c), (r.cls?.[String(c)] ?? "") === "" ? "0" : r.cls![String(c)]!] as const);
        if (typed.some(([, v]) => !INT.test(v))) errors.push({ row: i, field: "classes", code: "invalid" });
        else {
          const sum = typed.reduce((a, [, v]) => a + Number(v), 0);
          if (sum > 0 && sum !== sale) errors.push({ row: i, field: "classes", code: "class_sum" });
          if (sum > 0) line.class_qty_base = Object.fromEntries(typed.map(([k, v]) => [k, Number(v)]));
        }
      }
      if (sale > 0 && Number(memos) < 1) errors.push({ row: i, field: "memos", code: "required_with_quantity" });
      lines.push(line);
    }
  });
  const category_memos: WebEntryCategoryMemo[] = [];
  const cats = [...new Set(lines.map((l) => catOf[l.sku_id]).filter((c): c is string => !!c))];
  for (const cat of cats) {
    const own = lines.filter((l) => catOf[l.sku_id] === cat);
    const sold = own.some((l) => l.issue_qty_base - l.return_qty_base > 0);
    const raw = catMemos[cat] ?? "";
    if (raw === "") {
      if (sold) errors.push({ row: null, field: "category", code: "required_for_category", category: cat });
      continue;
    }
    if (!INT.test(raw) || Number(raw) > MAX_MEMOS) { errors.push({ row: null, field: "category", code: INT.test(raw) ? "too_big" : "invalid", category: cat }); continue; }
    const n = Number(raw);
    if (n < Math.max(...own.map((l) => l.memo_count))) errors.push({ row: null, field: "category", code: "below_line_memos", category: cat });
    else if (sold && n < 1) errors.push({ row: null, field: "category", code: "required_with_quantity", category: cat });
    else category_memos.push({ category_code: cat, memo_count: n });
  }
  const c = calls === "" ? "0" : calls;
  if (!/^\d{1,6}$/.test(c)) errors.push({ row: null, field: "calls", code: "invalid" });
  else if (Number(c) > targetOutlets) errors.push({ row: null, field: "calls", code: "too_big" });
  return { lines, errors, category_memos };
}

export interface ClassItem {
  id?: number;
  code: string;
}

/**
 * The classifications of a Web Entry (cfg.web.entry_classes, WEB-S-18): each configured value is a sub-channel id or a sub-channel code (the shipped default is ["GT"]), resolved against
 * the sub-channel list; an unknown value is dropped. The result is in the config's order, without repeats.
 */
export function resolveClasses(value: unknown, items: readonly ClassItem[]): number[] {
  if (!Array.isArray(value)) return [];
  const out: number[] = [];
  for (const v of value) {
    const hit = typeof v === "number" || (typeof v === "string" && /^[1-9]\d{0,14}$/.test(v))
      ? items.find((i) => i.id === Number(v))
      : typeof v === "string" ? items.find((i) => i.code.toLowerCase() === v.trim().toLowerCase()) : undefined;
    if (hit?.id !== undefined && !out.includes(hit.id)) out.push(hit.id);
  }
  return out;
}

/** The picked classifications of the address (`cls`, repeated or comma separated): only ids of the offered sub-channels, at most [max]; null when none was sent (the configured ones apply). */
export function pickedClasses(raw: string | string[] | undefined, offered: readonly number[], max = 6): number[] | null {
  if (raw === undefined) return null;
  const ids = (Array.isArray(raw) ? raw : [raw]).flatMap((x) => x.split(",")).map((x) => Number(x.trim())).filter((n) => Number.isSafeInteger(n) && offered.includes(n));
  return [...new Set(ids)].slice(0, max);
}
