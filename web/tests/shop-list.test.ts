// The shop lists by outlet code (D-CAMPAIGN-SHOPS-01): the header is found under a title block, one or two header rows, the column names the business uses, and what the proxy lets through.
import { describe, expect, it } from "vitest";
import { asthaListRules, asthaTemplate, findHeader, monthsOfQuarter, parseAsthaList, parseShopList, quarterOf, shopListRules, shopTemplate } from "@/lib/admin/shop-list";

const U = "0b6d6c0e-8a5b-4d56-9f0a-000000000001";
const o = { memoTarget: "14", slabFromTarget: false };
/** The layout of a brand department's list: a title, a slab table, then a header over two rows. */
const BUSINESS = [
  ["Campaign outlets"], ["Brand Dept."], ["Category", "Slab", "Rewards"], ["Silver", "2000 - 2480 Sticks", "3000 TK"], [],
  ["SL", "Wing", "Outlets Name", "C Code", "Frequency", "Maxim", null, null],
  [null, null, null, null, null, "Present Monthly Sales", "Proposed Monthly Target", "Category"],
  [1, "W", "Shop A", "A-1", 2, 1200, 2000, "Silver"],
  [2, "W", "Shop B", "A-2", 2, 1500, 2500, "Gold"],
  [null, null, "Total", null, null, 2700, null, null],
];

describe("shops of a campaign", () => {
  it("reads the business's own list: title block, two header rows, C Code, Proposed Monthly Target, Category", () => {
    expect(findHeader(BUSINESS, ["slab", "std_target"])).toEqual({ first: 7, col: { outlet_code: 3, slab: 7, std_target: 6 } });
    const p = parseShopList(BUSINESS, o);
    expect(p.issues).toEqual([]);
    expect(p.sheetRows).toEqual([8, 9]);
    expect(p.rows).toEqual([
      { outlet_code: "A-1", slab: "Silver", std_target: "2000.000", memo_target: 14, base_target: "2000.000" },
      { outlet_code: "A-2", slab: "Gold", std_target: "2500.000", memo_target: 14, base_target: "2500.000" },
    ]);
  });
  it("leaves the slab to the server when asked", () => { expect(parseShopList(BUSINESS, { ...o, slabFromTarget: true }).rows[0]).not.toHaveProperty("slab"); });
  it("a stick target without any memo target is named, never guessed", () => {
    expect(parseShopList(BUSINESS, { ...o, memoTarget: "" }).issues).toEqual([{ row: 8, column: "memo_target", code: "memo_needed" }, { row: 9, column: "memo_target", code: "memo_needed" }]);
  });
  it("a list of codes alone enrols; the same shop twice, a missing code and a bad figure are reported with their row", () => {
    expect(parseShopList([["outlet_code"], ["X1"], ["X2"]], { ...o, memoTarget: "" })).toMatchObject({ rows: [{ outlet_code: "X1" }, { outlet_code: "X2" }], issues: [] });
    const p = parseShopList([["outlet_code", "std_target", "memo_target", "month"], ["X1", 10, 2, "2026-12"], ["X1", 10, 2, "2026-12"], ["", 5, 2, ""], ["X3", "ten", 2, ""], ["X1", 10, 2, "2027-01"], ["X4", 5, 2, "12/2026"]], o);
    expect(p.rows).toHaveLength(2);
    expect(p.issues).toEqual([{ row: 3, column: "outlet_code", code: "duplicate" }, { row: 4, column: "outlet_code", code: "required" }, { row: 5, column: "std_target", code: "invalid" }, { row: 7, column: "month", code: "invalid" }]);
  });
  it("no header and no rows", () => {
    expect(parseShopList([["a", "b"]], o).issues).toEqual([{ row: 1, column: "outlet_code", code: "missing_header" }]);
    expect(parseShopList([["outlet_code"]], o).issues).toEqual([{ row: 1, column: "sheet", code: "no_rows" }]);
  });
  it("its own template reads back", () => { expect(parseShopList(shopTemplate("2026-12", "Gold"), o)).toMatchObject({ issues: [], rows: [{ slab: "Gold", month: "2026-12", memo_target: 14 }] }); });
});

describe("Astha retailers of a quarter", () => {
  it("quarters", () => {
    expect(monthsOfQuarter("2026-Q4")).toEqual(["2026-10", "2026-11", "2026-12"]);
    expect(monthsOfQuarter("2026-Q5")).toEqual([]);
    expect([quarterOf("2026-12-29"), quarterOf("2027-01-01"), quarterOf("2026-06-30")]).toEqual(["2026-Q4", "2027-Q1", "2026-Q2"]);
  });
  it("a list without months counts for each month of the quarter; money becomes milli-taka", () => {
    const p = parseAsthaList([["C Code", "std_target", "memo_target", "value_target_taka"], ["X1", 5000, 12, "1500.5"]], "2026-Q4");
    expect(p.issues).toEqual([]);
    expect(p.rows).toEqual(["2026-10", "2026-11", "2026-12"].map((month) => ({ outlet_code: "X1", month, std_target: "5000.000", memo_target: 12, value_target_mtk: "1500500" })));
    expect(p.sheetRows).toEqual([2, 2, 2]);
  });
  it("the category of a shop travels with every month", () => {
    const p = parseAsthaList([["C Code", "Astha Category", "std_target", "memo_target"], ["X1", "Gold ", 5000, 12], ["X2", null, 5, 1]], "2026-Q4");
    expect(p.rows.map((r) => (r as { tier?: string }).tier)).toEqual(["Gold", "Gold", "Gold", undefined, undefined, undefined]);
    expect(asthaListRules({ batch_uuid: U, rows: p.rows, quarter: "2026-Q4" })).toEqual([]);
  });
  it("a month outside the quarter, a missing target column and the template", () => {
    expect(parseAsthaList([["outlet_code", "month", "std_target", "memo_target"], ["X1", "2027-01", 5, 1]], "2026-Q4").issues).toEqual([{ row: 2, column: "month", code: "other_quarter" }]);
    expect(parseAsthaList([["outlet_code"], ["X1"]], "2026-Q4").issues.map((i) => i.column)).toEqual(["std_target", "memo_target"]);
    expect(parseAsthaList(asthaTemplate("2027-Q1"), "2027-Q1")).toMatchObject({ issues: [], rows: [{ month: "2027-01" }, { month: "2027-02" }, { month: "2027-03" }] });
  });
});

describe("what the proxy lets through", () => {
  const rows = [{ outlet_code: "X1" }];
  it("shop list", () => {
    expect(shopListRules(true, { batch_uuid: U, rows, dry_run: true })).toEqual([]);
    expect(shopListRules(false, { batch_uuid: U, rows, dry_run: true, change_reason: "x" })).toEqual([{ pointer: "/dry_run", code: "invalid" }]);
    expect(shopListRules(true, { batch_uuid: U, rows: [{ outlet_id: 1 }], dry_run: true, zone: 1 })).toEqual([{ pointer: "/zone", code: "unknown_member" }, { pointer: "/rows/0", code: "invalid" }]);
  });
  it("Astha list", () => {
    expect(asthaListRules({ batch_uuid: U, rows, quarter: "2026-Q4" })).toEqual([]);
    expect(asthaListRules({ batch_uuid: "x", rows: [], quarter: "Q4" }).map((e) => e.pointer)).toEqual(["/batch_uuid", "/rows", "/quarter"]);
  });
});
