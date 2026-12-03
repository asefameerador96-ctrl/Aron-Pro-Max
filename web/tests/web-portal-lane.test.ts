// D-WEBPORTAL lane: the vendor rules the web carries (category memos, mandatory memo count, classifications, QC source filter, role lists).
import { describe, expect, it } from "vitest";
import { buildEntry, pickedClasses, resolveClasses } from "@/lib/admin/web-entry";
import { OUTLET_REQUEST_ACT_ROLES, SALES_PLAN_ROLES, WHOLESALE_MARK_ROLES } from "@/lib/auth/roles";
import { reportBySlug } from "@/lib/reports/catalog";
import { buildReportQuery } from "@/lib/reports/query";

const row = { sku_id: 1, issue: "10", ret: "2", memos: "3" };
const catOf = { 1: "cigarette", 2: "cigarette", 3: "bidi" };

describe("Web Entry memo rules (D-WEBPORTAL-13)", () => {
  it("a quantity without a memo count is refused", () => {
    const r = buildEntry([{ ...row, memos: "" }], "", 8);
    expect(r.errors).toContainEqual({ row: 0, field: "memos", code: "required_with_quantity" });
  });
  it("a category with a sale needs its total memo; without a sale it does not", () => {
    const sold = buildEntry([row], "", 8, [], catOf, {});
    expect(sold.errors).toContainEqual({ row: null, field: "category", code: "required_for_category", category: "cigarette" });
    const noSale = buildEntry([{ ...row, issue: "5", ret: "5", memos: "" }], "", 8, [], catOf, {});
    expect(noSale.errors.filter((e) => e.field === "category")).toEqual([]);
  });
  it("the category memo may not be below the largest memo count of its lines, and is sent as category_memos", () => {
    const low = buildEntry([row, { sku_id: 2, issue: "4", ret: "0", memos: "6" }], "", 8, [], catOf, { cigarette: "5" });
    expect(low.errors).toContainEqual({ row: null, field: "category", code: "below_line_memos", category: "cigarette" });
    const ok = buildEntry([row, { sku_id: 2, issue: "4", ret: "0", memos: "6" }], "", 8, [], catOf, { cigarette: "7" });
    expect(ok.errors).toEqual([]);
    expect(ok.category_memos).toEqual([{ category_code: "cigarette", memo_count: 7 }]);
  });
  it("a non-numeric category memo is invalid", () => {
    expect(buildEntry([row], "", 8, [], catOf, { cigarette: "x" }).errors).toContainEqual({ row: null, field: "category", code: "invalid", category: "cigarette" });
  });
});

describe("Web Entry classifications (WEB-S-18)", () => {
  const items = [{ id: 11, code: "GT" }, { id: 12, code: "WS" }];
  it("resolves ids and codes, drops unknown values and repeats, keeps the config order", () => {
    expect(resolveClasses(["WS", 11, "gt", "nope", "12"], items)).toEqual([12, 11]);
    expect(resolveClasses("GT", items)).toEqual([]);
  });
  it("picked classes only take offered ids, at most six, and null when absent", () => {
    expect(pickedClasses(undefined, [11, 12])).toBeNull();
    expect(pickedClasses(["11", "99", "12,11"], [11, 12])).toEqual([11, 12]);
    expect(pickedClasses("", [11, 12])).toEqual([]);
  });
});

describe("QC report source filter (D-WEBPORTAL-12)", () => {
  it("is carried only for the QC reports and falls back to all", () => {
    const qc = reportBySlug("qc")!;
    expect(buildReportQuery(qc, { qc: "warehouse" }, null, "json", "2026-10-07").qc_source).toBe("warehouse");
    expect(buildReportQuery(qc, { qc: "bogus" }, null, "json", "2026-10-07").qc_source).toBe("all");
    expect(buildReportQuery(reportBySlug("route-qc")!, {}, null, "json", "2026-10-07").qc_source).toBe("all");
  });
});

describe("portal role lists (D-WEBPORTAL-04, -10, -11)", () => {
  it("the TSO acts on outlet requests, plans sales and marks wholesale; the WM no longer acts", () => {
    expect(OUTLET_REQUEST_ACT_ROLES).toContain("TSO");
    expect(OUTLET_REQUEST_ACT_ROLES).not.toContain("WM");
    expect(SALES_PLAN_ROLES).toContain("TSO");
    expect(WHOLESALE_MARK_ROLES).toEqual(["TSO", "ADMIN", "SUPERADMIN"]);
  });
});
