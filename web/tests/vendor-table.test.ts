import { describe, expect, it } from "vitest";
import { defaultCategory, productOptions } from "@/lib/reports/product-options";
import { formatVendorCell, type ReportColumn } from "@/lib/reports/format";
import { hasProductGroup, reportBySlug } from "@/lib/reports/catalog";
import { buildReportQuery } from "@/lib/reports/query";
import { vendorColumns } from "@/lib/reports/vendor-table";
import { tv } from "@/lib/i18n/messages-reports-vendor";

const col = (key: string, label_en = key, type: ReportColumn["type"] = "string", unit?: string): ReportColumn => ({ key, label_en, type, ...(unit ? { unit } : {}) });
const yn = { yes: "Yes", no: "No" };

describe("the table of a page that follows the current portal (D-PORTAL-PARITY-05)", () => {
  it("puts each name before its code, heads the download and upload columns, and leaves our route type to the Excel file", () => {
    const got = vendorColumns("download-upload-log", ["wing_code", "wing", "route_code", "route", "download_max", "download_count", "upload_min", "upload_source", "route_type"].map((k) => col(k)))!;
    expect(got.map((h) => h.column.key)).toEqual(["wing", "wing_code", "route", "route_code", "download_max", "download_count", "upload_min", "upload_source"]);
    expect(got.map((h) => h.label)).toEqual(["Wing", "Wing Code", "Route", "Route Code", "MAX", "Count", "MIN", "Source"]);
    expect(got.map((h) => h.group)).toEqual([undefined, undefined, undefined, undefined, "DOWNLOAD", "DOWNLOAD", "UPLOAD", "UPLOAD"]);
  });
  it("heads the Memo and BSR columns with their product", () => {
    const got = vendorColumns("cpr-bsr-by-route", [col("cpr", "CPR", "decimal", "ratio"), col("p5_memo", "Black Diamond Memo", "integer"), col("p5_bsr", "Black Diamond BSR", "decimal", "ratio")])!;
    expect(got.map((h) => [h.group, h.label])).toEqual([[undefined, undefined], ["Black Diamond", "Memo"], ["Black Diamond", "BSR"]]);
  });
  it("heads the grades of the Top Sheet with their figure and their brand, two words in a brand name included", () => {
    const got = vendorColumns("tso-top-sheet", [col("route", "Route"), col("total_routes", "Total Routes", "integer"), col("p0_sales_a", "Total Sales A", "decimal", "ratio"), col("p76_memo_d", "Black Diamond Memo D", "decimal", "ratio")])!;
    expect(got.map((h) => [h.block, h.group, h.label, h.grade])).toEqual([[undefined, undefined, undefined, undefined], [undefined, undefined, undefined, undefined], ["Total", "Sales", "A", "a"], ["Black Diamond", "Memo", "D", "d"]]);
  });
  it("the Top Sheet opens on Total, the route level and the month so far, and takes the brands with or without the Total", () => {
    const r = reportBySlug("tso-top-sheet")!;
    const q = (p: Record<string, string>) => buildReportQuery(r, p, null, "json", "2026-12-27");
    expect(q({})).toMatchObject({ location: "route", period: { from: "2026-12-01", to: "2026-12-27" } });
    expect([q({}).products, q({}).product_type, q({ products: "0" }).products]).toEqual([undefined, undefined, undefined]);
    expect(q({ products: "60,76" })).toMatchObject({ product_type: "brand", products: [60, 76] });
    expect([q({ products: "0,60" }).products, q({ products: "0,60" }).product_type]).toEqual([[60], undefined]);
    expect(q({ location: "outlet" }).location).toBe("route");
  });
  it("leaves every other report alone", () => {
    expect(vendorColumns("dss", [col("a")])).toBeNull();
  });
  it("prints whole numbers without separators and a ratio as a percentage", () => {
    expect(formatVendorCell("en", col("x", "x", "integer"), 13_540, yn)).toBe("13540");
    expect(formatVendorCell("bn", col("x", "x", "integer"), 13_540, yn)).toBe("১৩৫৪০");
    expect(formatVendorCell("en", col("x", "x", "decimal", "ratio"), 0.575, yn)).toBe("57.5%");
    expect(formatVendorCell("en", col("x", "x", "decimal", "ratio"), 0.526316, yn)).toBe("52.63%");
  });
});

describe("the product filter group", () => {
  const nodes = [
    { id: 2, level: "category", parent_id: null, name: "Bidi", sort: 2 }, { id: 1, level: "category", parent_id: null, name: "Cigarette", sort: 1 },
    { id: 11, level: "segment", parent_id: 1, name: "Low" }, { id: 12, level: "segment", parent_id: 2, name: "Bidi" },
    { id: 21, level: "brand", parent_id: 11, name: "A" }, { id: 22, level: "brand", parent_id: 12, name: "B" }, { id: 23, level: "brand", parent_id: 11, name: "No SKU" },
    { id: 31, level: "variant", parent_id: 21, name: "A1" }, { id: 32, level: "variant", parent_id: 22, name: "B1" },
  ];
  const skus = [
    { id: 1, code: "a", short_name: "A 20s", variant_id: 31, status: "inactive" }, { id: 2, code: "a10", short_name: "A 10s", variant_id: 31, status: "active" },
    { id: 3, code: "b", short_name: "B 25s", variant_id: 32, status: "inactive" }, { id: 4, code: "lost", short_name: "Lost", variant_id: 99, status: "active" },
  ];
  it("lists every product with its category and whether it still sells", () => {
    const o = productOptions(nodes, skus);
    expect(o.category.map((x) => [x.name, x.active])).toEqual([["Cigarette", true], ["Bidi", false]]);
    expect(o.brand).toEqual([{ id: 21, name: "A", category: 1, active: true }, { id: 22, name: "B", category: 2, active: false }]);
    expect(o.sku.map((x) => x.id)).toEqual([1, 2, 3]);
    expect(defaultCategory(o)).toBe("1");
  });
  it("is on the three pages the current portal has it on, and they read by category when nothing is chosen", () => {
    for (const slug of ["route-std", "cpr-bsr-by-route", "std-memo-by-route"]) {
      const r = reportBySlug(slug)!;
      expect(hasProductGroup(r), slug).toBe(true);
      expect(buildReportQuery(r, {}, null).product_type, slug).toBe("category");
      expect(buildReportQuery(r, { product_type: "sku", status: "active", category: "1,2" }, null)).toMatchObject({ product_type: "sku", active_status: "active", category: [1, 2] });
    }
    // the two by-outlet reports have the group too, with the outlet's own status and the two Report Type boxes
    for (const slug of ["by-outlet-product", "by-outlet-by-day"]) expect(buildReportQuery(reportBySlug(slug)!, { status: "inactive", sub_channels: "3" }, null), slug).toMatchObject({ product_type: "category", active_status: "inactive", sub_channels: [3] });
    expect(["1", "2", "1,2", ""].map((smtype) => buildReportQuery(reportBySlug("by-outlet-product")!, { smtype }, null).std_memo_type)).toEqual(["std", "memo", "std_memo", "std_memo"]);
    expect(buildReportQuery(reportBySlug("cpr-bsr-by-route")!, {}, null).location).toBe("route");
    expect(buildReportQuery(reportBySlug("std-memo-by-route")!, {}, null).location).toBe("wing");
  });
  it("STD Memo takes the current portal's groupings, the Distribution House and one kind of column", () => {
    const r = reportBySlug("std-memo-by-route")!;
    expect(buildReportQuery(r, {}, null)).toMatchObject({ date_grouping: "total", std_memo_type: "std_memo" });
    expect(buildReportQuery(r, { group: "year", location: "house", smtype: "memo" }, null)).toMatchObject({ date_grouping: "year", location: "house", std_memo_type: "memo" });
    expect(buildReportQuery(reportBySlug("std-memo")!, { group: "year" }, null).date_grouping).not.toBe("year");
  });
  it("has its words in both languages", () => {
    expect(tv("en", "rv.active_status.active")).toBe("Currently Active");
    expect(tv("bn", "rv.products")).toBe("পণ্য নির্বাচন করুন");
  });
});
