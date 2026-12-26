import { describe, expect, it } from "vitest";
import { pageWindow } from "@/components/reports/report-pager";
import { WEB_REPORTS, reportBySlug } from "@/lib/reports/catalog";
import { excelFileName, safeFileName } from "@/lib/reports/file-name";
import { asthaPeriod, buildReportQuery, columnFiltersFromParams } from "@/lib/reports/query";

// Lane national-reports (contract 1.68.0): the query a national page sends, the pager, the file names and the catalogue rows of the pages.
const TODAY = "2026-12-06"; // a Sunday: Friday is the weekly day off and has no sales
const report = (slug: string) => reportBySlug(slug)!;

describe("the national pages are in the catalogue as captured", () => {
  it("has every page with the filters and footer the vendor draws", () => {
    expect(report("trend-setter").filters).toEqual(["period", "geo"]);
    expect(report("trend-setter").pager).toBeUndefined();
    expect(report("maxim-trend-setter").filters).toEqual(["period", "geo", "programme"]);
    expect(report("maxim-trend-setter").pager).toBe("items");
    expect(report("superstar-campaign").filters).toEqual(["period", "geo", "programme"]); // the page has the five geography lists too (captured 2026-12-04)
    expect(report("outlet-reach").pager).toBe("pages");
    expect(report("browse-retailer").pager).toBe("count");
    expect(report("browse-retailer").outletCount && report("browse-retailer").headerSearch && report("browse-retailer").editAction).toBe(true);
  });
  it("makes the Excel-only pages Excel only, and keeps the campaign pick-list default rule", () => {
    for (const s of ["campaign-gift-redemption", "match-box-lifting-star", "unique-memo", "superstar-reward", "tri-max-reward", "promotion", "astha-outlet", "geo-fencing"]) {
      expect(report(s).excelOnly, s).toBe(true);
    }
    expect(report("campaign-gift-redemption").campaign?.none).toBe(true); // no default option
    expect(report("superstar-campaign").campaign?.none).toBeUndefined(); // the first option is the default
    expect(report("unique-memo").locationDefault).toBe("wing");
    expect(report("promotion").locations).toEqual(["wing", "division", "territory", "house", "route"]);
  });
  it("offers none of the programme pages to a brand user and no Diamond League page", () => {
    for (const r of WEB_REPORTS.filter((x) => x.row.startsWith("NAT-"))) expect(r.roles ?? [], r.slug).not.toContain("BRAND");
    expect(WEB_REPORTS.some((r) => /diamond/.test(`${r.key} ${r.slug}`))).toBe(false);
  });
});

describe("the query of a national page", () => {
  it("sends the chosen programme and no invented default (the server picks the first)", () => {
    const q = buildReportQuery(report("maxim-trend-setter"), { from: "2026-12-06", to: "2026-12-06", programme: "42" }, null, "json", TODAY);
    expect(q.programme).toBe(42);
    expect(buildReportQuery(report("maxim-trend-setter"), {}, null, "json", TODAY).programme).toBeUndefined();
    expect(buildReportQuery(report("maxim-trend-setter"), { programme: "abc" }, null, "json", TODAY).programme).toBeUndefined();
  });
  it("opens the footer pages on 10 a page and pins the page-numbers pager to 10", () => {
    expect(buildReportQuery(report("maxim-trend-setter"), {}, null, "json", TODAY).output.page_size).toBe(10);
    expect(buildReportQuery(report("maxim-trend-setter"), { size: "100" }, null, "json", TODAY).output.page_size).toBe(100);
    expect(buildReportQuery(report("outlet-reach"), { size: "100" }, null, "json", TODAY).output.page_size).toBe(10);
    expect(buildReportQuery(report("std-memo"), {}, null, "json", TODAY).output.page_size).toBe(50);
  });
  it("turns the header searches into column_filters (at most 30, 80 characters, a real column key)", () => {
    const q = buildReportQuery(report("browse-retailer"), { cf_outlet_name: " Star ", cf_zone_name: "", "cf_Bad-Key": "x", other: "y" }, null, "json", TODAY);
    expect(q.column_filters).toEqual({ outlet_name: "Star" });
    expect(columnFiltersFromParams({ cf_a: "x".repeat(81) })).toEqual({});
    const many = Object.fromEntries(Array.from({ length: 40 }, (_, i) => [`cf_c${i}`, "x"]));
    expect(Object.keys(columnFiltersFromParams(many))).toHaveLength(30);
    expect(buildReportQuery(report("trend-setter"), { cf_outlet_name: "x" }, null, "json", TODAY).column_filters).toBeUndefined();
  });
  it("keeps the Unique Memo location on Wing unless another level is chosen, and refuses a level it does not offer", () => {
    expect(buildReportQuery(report("unique-memo"), {}, null, "json", TODAY).location).toBe("wing");
    expect(buildReportQuery(report("unique-memo"), { location: "zone" }, null, "json", TODAY).location).toBe("zone");
    expect(buildReportQuery(report("unique-memo"), { location: "house" }, null, "json", TODAY).location).toBe("wing");
  });
  it("sends the Discount Report's Promotion, Location Type (with House) and Date Grouping", () => {
    const q = buildReportQuery(report("promotion"), { from: "2026-12-06", to: "2026-12-06", category: "7", promotion: "9", location: "house", group: "total" }, null, "json", TODAY);
    expect([q.category, q.promotion, q.location, q.date_grouping]).toEqual([[7], 9, "house", "total"]);
    expect(buildReportQuery(report("promotion"), {}, null, "json", TODAY).date_grouping).toBe("day"); // By Date is the default
  });
});

describe("the Astha Report's Year, Quarter and Month", () => {
  it("opens on 2026 Q-1 with all three months", () => {
    expect(asthaPeriod({})).toEqual({ from: "2026-01-01", to: "2026-03-31", year: 2026, quarter: 1, months: [1, 2, 3] });
  });
  it("turns the chosen months into the first and last day of the earliest and latest", () => {
    expect(asthaPeriod({ year: "2028", quarter: "2", months: ["5", "6"] })).toMatchObject({ from: "2028-05-01", to: "2028-06-30", months: [5, 6] });
    expect(asthaPeriod({ year: "2028", quarter: "1", months: "2" })).toMatchObject({ from: "2028-02-01", to: "2028-02-29" }); // a leap year
    expect(asthaPeriod({ quarter: "4", months: ["1"] }).months).toEqual([10, 11, 12]); // a month outside the quarter is ignored
    expect(asthaPeriod({ year: "1999" }).year).toBe(2026);
  });
  it("sets the period of the query", () => {
    const q = buildReportQuery(report("astha-outlet"), { year: "2026", quarter: "4" }, null, "json", TODAY);
    expect(q.period).toEqual({ from: "2026-10-01", to: "2026-12-31" });
  });
});

describe("the pager", () => {
  it("draws the first, the last and two either side of the current page", () => {
    expect(pageWindow(1, 1)).toEqual([1]);
    expect(pageWindow(1, 5)).toEqual([1, 2, 3, "gap", 5]);
    expect(pageWindow(10, 20)).toEqual([1, "gap", 8, 9, 10, 11, 12, "gap", 20]);
    expect(pageWindow(66, 66)).toEqual([1, "gap", 64, 65, 66]);
  });
});

describe("download names", () => {
  it("takes the server's name for the pages whose sheet carries the campaign, location or promotion, made safe", () => {
    expect(safeFileName("SR Wise Match Box Lifting Star (October-2026).xlsx")).toBe("SR Wise Match Box Lifting Star (October-2026).xlsx");
    expect(safeFileName("Superstar Reward-(Super Star (September))")).toBe("Superstar Reward-(Super Star (September)).xlsx");
    expect(safeFileName('a/b:"c"')).not.toMatch(/[/:"]/); // path characters never reach the header
  });
  it("names the other national pages by their title and period", () => {
    const q = buildReportQuery(report("trend-setter"), { from: "2026-12-06", to: "2026-12-06" }, null, "xlsx", TODAY);
    expect(excelFileName(report("trend-setter"), q, TODAY)).toBe("Trend Setter (2026-12-06).xlsx");
  });
});
