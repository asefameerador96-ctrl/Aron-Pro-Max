// The portal's reader of the target workbook (lane portal-parity, D-TARGET-ENGINE-03) against the file the server writes: target-grid.xlsx is
// checked byte for byte in backend/masterdata TargetGridXlsxTest, so the two column layouts cannot drift.
import { readFileSync } from "node:fs";
import { join } from "node:path";
import { readSheet } from "read-excel-file/universal";
import { beforeAll, describe, expect, it } from "vitest";
import { blocksOf, brandSummary, cellKey, columnLetter, META_SHEET, readBook, rowsToSend, sumOf, averageOf, typedFromSet, zonesOf, type Grid } from "@/lib/admin/target-grid";

const dir = join(__dirname, "../../backend/masterdata/src/test/resources");
const grid = { ...JSON.parse(readFileSync(join(dir, "target-grid.json"), "utf8")), territory: { id: 334, code: "T-334", name: "Banani" }, division: "Dhaka North", wing: "Dhaka Wing", month: "2026-12", grid_sha256: "a".repeat(64), can_submit: true } as Grid;
let sheet: unknown[][];
let meta: unknown[][];
beforeAll(async () => {
  const file = new Blob([new Uint8Array(readFileSync(join(dir, "target-grid.xlsx")))]);
  sheet = (await readSheet(file)) as unknown[][];
  meta = (await readSheet(file, META_SHEET)) as unknown[][];
});
const edited = (change: (s: unknown[][]) => void) => {
  const s = sheet.map((r) => [...r]);
  change(s);
  return readBook(s, meta, grid);
};
// R-1 is sheet row 12; MaxR starts at column K (index 10), so its "Edited By TSO" is Q (index 16).
const R1 = 11;

describe("readBook", () => {
  it("accepts the server's own file and reads only the typed targets", () => {
    const b = readBook(sheet, meta, grid);
    expect(b.issues).toEqual([]);
    expect(b.typed).toEqual({ [cellKey("R-1", 11)]: "700", [cellKey("R-3", 13)]: "9" });
  });
  it("names the row and the column of a changed locked cell and of a text in a target cell", () => {
    expect(edited((s) => (s[R1]![10] = 101)).issues).toEqual([{ code: "locked_changed", row: 12, column: "MaxR / Sep (K)" }]);
    expect(edited((s) => (s[R1]![20] = 1)).issues).toEqual([{ code: "locked_changed", row: 12, column: "MaxR / Memo Target for Dec (U)" }]);
    expect(edited((s) => (s[R1]![16] = "many")).issues).toEqual([{ code: "text_in_target", row: 12, column: "MaxR / Edited By TSO (Q)" }]);
    expect(edited((s) => (s[R1]![16] = 1.5)).issues[0]).toMatchObject({ code: "text_in_target", row: 12 });
  });
  it("names a removed and a moved column and reads nothing below", () => {
    const gone = edited((s) => (s[9]![21] = null));
    expect(gone.issues).toEqual([{ code: "column_missing", column: "MaxB (V)" }]);
    expect(gone.typed).toEqual({});
    const moved = edited((s) => {
      const r = s[10]!;
      [r[10], r[11]] = [r[11], r[10]];
    });
    expect(moved.issues.map((i) => i.code)).toEqual(["column_moved", "column_moved"]);
  });
  it("a removed route, a route twice and a foreign route are named", () => {
    expect(edited((s) => s.splice(12, 1)).issues).toEqual([{ code: "row_missing", column: "Banani Two (R-2)" }]);
    expect(edited((s) => s.push([...s[R1]!])).issues[0]).toMatchObject({ code: "row_twice", column: "R-1" });
    expect(edited((s) => (s[12]![6] = "R-9")).issues[0]).toMatchObject({ code: "row_unknown", row: 13, column: "R-9" });
  });
  it("empty head lines, another file, another territory and an old grid", () => {
    const e = edited((s) => {
      s[4]![3] = s[6]![3] = s[6]![9] = s[6]![13] = null;
    });
    expect(e.issues.map((i) => i.code)).toEqual(["config_name", "criteria", "grouping", "modality"]);
    expect(readBook(sheet, [], grid).issues).toEqual([{ code: "other_file" }]);
    expect(readBook(sheet, meta, { ...grid, month: "2027-01" }).issues).toEqual([{ code: "other_territory" }]);
    expect(readBook(sheet, meta, { ...grid, grid_sha256: "b".repeat(64) }).issues).toEqual([{ code: "old_grid" }]);
    expect(edited((s) => (s[R1]![16] = s[14]![10 + 4 * 11 + 6] = null)).issues).toEqual([{ code: "no_target" }]);
  });
});

describe("layout and totals", () => {
  it("a brand total only for several variants, a total per category", () => {
    expect(blocksOf(grid.variants).map((b) => b.title)).toEqual(["MaxR", "MaxB", "Maxim Total", "Total Cigarette", "Aster", "Total Lighter"]);
    expect([columnLetter(0), columnLetter(25), columnLetter(26), columnLetter(701), columnLetter(702)]).toEqual(["A", "Z", "AA", "ZZ", "AAA"]);
  });
  it("zone totals add the routes and the contribution is against the territory", () => {
    const [zone] = zonesOf(grid);
    const block = blocksOf(grid.variants)[0]!;
    const total = averageOf(grid.routes, block);
    expect(total).toBe(300);
    expect(sumOf(grid, zone!.routes, block, { "R-1|11": "700" }, total)).toEqual([200, 300, 400, 300, 1, 1000, 700, 20, 30, 40, 44]);
    const lighter = blocksOf(grid.variants)[4]!;
    expect(sumOf(grid, zone!.routes, lighter, {}, 0)[4]).toBe(0); // no division by a zero total
  });
  it("sends every route and variant, an empty cell as 0, and refuses text", () => {
    const { rows, issues } = rowsToSend(grid, { "R-1|11": "700" });
    expect(rows).toHaveLength(9);
    expect(rows[0]).toEqual({ route_code: "R-1", variant_id: 11, qty_base: 700 });
    expect(rows.filter((r) => r.qty_base === 0)).toHaveLength(8);
    expect(issues).toEqual([]);
    expect(rowsToSend(grid, { "R-1|11": "abc" }).issues).toEqual([{ row: "Banani Daily", column: "MaxR / Edited By TSO", code: "not_whole" }]);
  });
  it("brand summary and the values of the saved set", () => {
    expect(brandSummary(grid, { "R-1|11": "700", "R-3|13": "9" })).toEqual([{ brand: "Maxim", lastMonth: 400, target: 700 }, { brand: "Aster", lastMonth: 1, target: 9 }]);
    expect(typedFromSet({ routes: grid.routes, set: { lines: [{ route_id: 3, variant_id: 13, qty_base: 9 }] } as Grid["set"] })).toEqual({ "R-3|13": "9" });
  });
});
