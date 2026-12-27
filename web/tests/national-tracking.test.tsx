// Daily Tracking and Performance Leaderboard (lane national-tracking, D-NATTRACK-01..): formats, bands, colours, ordering, URL parsing, menu
// placement and the rendered labels. Dates avoid Friday (the only weekend): 2026-11-29 Sun, 2026-11-30 Mon, 2026-12-03 Thu, 2026-12-05 Sat.
import type { ReactElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it, vi } from "vitest";

vi.mock("next/navigation", () => ({ useRouter: () => ({ push() {}, refresh() {} }) }));

import { BandRow } from "@/components/national/tracking-bands";
import { TrackingBoard } from "@/components/national/tracking-board";
import { ByProduct } from "@/components/leaderboard/lb-by-product";
import { Bars, PerformerCards } from "@/components/leaderboard/lb-sections";
import { I18nProvider } from "@/components/i18n-provider";
import type { Schemas } from "@/contract/types";
import { barScale, barTone, barWidth, bpText, LIST_SIZE, pillText, ranked, sortRows, topBottom, valueOf, volText, type LbNode } from "@/lib/leaderboard/format";
import { lbHref, parseLb } from "@/lib/leaderboard/query";
import { DASHBOARD_MENU } from "@/lib/menu/menu";
import { NATIONAL_TREE } from "@/lib/menu/nav-tree";
import { WEB_REPORTS } from "@/lib/reports/catalog";
import { achText, bandOfBp, packRow, pickBrands, plain, shareText, shareWidth, unpackValues, whole, windowOf } from "@/lib/tracking/format";
import { t } from "@/lib/i18n";
import { parseTracking, trackingSearch } from "@/lib/tracking/query";

const html = (el: ReactElement, locale: "en" | "bn" = "en") => renderToStaticMarkup(<I18nProvider locale={locale}>{el}</I18nProvider>);

describe("tracking format", () => {
  it("bands: 100 and over A, 90 B, 80 C, below or no target D", () => {
    expect([10000, 15000, 9999, 9000, 8999, 8000, 7999, 0, -1, null].map(bandOfBp)).toEqual(["A", "A", "B", "B", "C", "C", "D", "D", "D", "D"]);
  });
  it("Ach. % is tenths of a percent, half up on basis points; no target is a dash", () => {
    expect(achText("en", 8125)).toBe("81.3%");
    expect(achText("en", 15000)).toBe("150.0%");
    expect(achText("en", 10000)).toBe("100.0%");
    expect(achText("en", -1)).toBe("-");
    expect(achText("en", null)).toBe("-");
  });
  it("share pill has two decimals and an empty share reads 0.00%", () => {
    expect(shareText("en", 2500)).toBe("25.00%");
    expect(shareText("en", 3333)).toBe("33.33%");
    expect(shareText("en", null)).toBe("0.00%");
    expect([shareWidth(2500), shareWidth(null), shareWidth(12000)]).toEqual([25, 0, 100]);
  });
  it("numbers carry comma thousands", () => {
    expect(whole("en", 18420)).toBe("18,420");
    expect(whole("en", 1308)).toBe("1,308");
    expect([plain("en", 6953), plain("bn", 6953)]).toEqual(["6953", "৬৯৫৩"]);
    expect([t("en", "nat.f.all_selected", { n: 1054 }), t("bn", "nat.f.all_selected", { n: 1054 })]).toEqual(["All Selected (1054)", "সব নির্বাচিত (১০৫৪)"]); // the filter counts too
  });
  it("keeps the six cells of the chosen brands only", () => {
    const v = Array.from({ length: 18 }, (_, i) => i + 1);
    expect(pickBrands(v, [1])).toEqual([7, 8, 9, 10, 11, 12]);
    expect(pickBrands(v, [0, 2])).toEqual([1, 2, 3, 4, 5, 6, 13, 14, 15, 16, 17, 18]);
  });
  it("virtual window: rows in view plus spare rows, never outside the list", () => {
    expect(windowOf(1000, 0, 400, 42)).toEqual({ first: 0, last: 14 });
    expect(windowOf(100, 4200, 400, 42)).toEqual({ first: 96, last: 100 });
    expect(windowOf(0, 0, 400, 42)).toEqual({ first: 0, last: 0 });
  });
});

describe("tracking url", () => {
  const dflt = "2026-12-03";
  it("opens on the default day; a good window passes", () => {
    expect(parseTracking({}, dflt, "2026-12-05")).toEqual({ from: dflt, to: dflt, geo: {} });
    expect(parseTracking({ from: "2026-11-29", to: "2026-11-30", wing: "2,3", zone: "x,7" }, dflt, "2026-12-05")).toEqual({ from: "2026-11-29", to: "2026-11-30", geo: { wing: [2, 3], zone: [7] } });
  });
  it("a future, reversed, invalid or over-long window falls back", () => {
    for (const sp of [{ from: "2026-11-30", to: "2026-11-29" }, { from: "2026-13-45", to: "2026-11-29" }, { from: "2026-08-29", to: "2026-12-01" }]) {
      expect(parseTracking(sp, dflt, "2026-12-05")).toMatchObject({ from: dflt, to: dflt });
    }
    expect(parseTracking({ from: "2026-11-30", to: "2026-12-06" }, dflt, "2026-12-05")).toMatchObject({ from: "2026-11-30", to: "2026-11-30" }); // a future end reads as one day
    expect(parseTracking({ from: "2026-08-30", to: "2026-11-30" }, dflt, "2026-12-05")).toMatchObject({ from: "2026-08-30", to: "2026-11-30" });
  });
  it("the leaderboard's default first day is the first of the month", () => {
    expect(parseTracking({}, dflt, "2026-12-05", "2026-12-01")).toMatchObject({ from: "2026-12-01", to: dflt });
  });
  it("search keeps only chosen members", () => {
    expect(trackingSearch("2026-11-29", "2026-11-30", { wing: [1], division: [] }, { brands: "" }).toString()).toBe("from=2026-11-29&to=2026-11-30&wing=1");
  });
});

describe("leaderboard format", () => {
  it("L and K with up to two decimals", () => {
    expect(volText("en", 80516000)).toBe("805.16L");
    expect(volText("en", 100000)).toBe("1L");
    expect(volText("en", 150000)).toBe("1.5L");
    expect(volText("en", 45500)).toBe("45.5K");
    expect(volText("en", 1000)).toBe("1K");
    expect(volText("en", 999)).toBe("999");
    expect(volText("en", 0)).toBe("0");
  });
  it("percentages from basis points", () => {
    expect(bpText("en", 4412)).toBe("44.1%");
    expect(bpText("en", 546)).toBe("5.5%");
    expect(bpText("en", 5076, 2)).toBe("50.76%");
    expect(bpText("en", null)).toBe("-");
  });
  it("the by-product pill reads 100%+ at or over 100", () => {
    expect([pillText("en", 10000), pillText("en", 23000), pillText("en", 9950), pillText("en", 8149), pillText("en", null)]).toEqual(["100%+", "100%+", "100%", "81%", "-"]);
  });
  it("bar colours: green from 100, blue from the blue cut-off, amber from the amber one, else red", () => {
    expect([10000, 9999, 8000, 7999, 6000, 5999, null].map((v) => barTone(v, 60, 80))).toEqual(["green", "blue", "blue", "amber", "amber", "red", "red"]);
    expect(barTone(7000, 70, 90)).toBe("amber");
    expect(barTone(6999, 70, 90)).toBe("red");
    expect(barTone(7000, 50, 70)).toBe("blue");
  });
  it("achievement bars stand on 100 % or the highest value above it, share bars on the highest share", () => {
    expect([barScale("mtd", [8660, 90, null]), barScale("full", [11230, 5000]), barScale("vol", [1640, 200]), barScale("mtd", [null, 0])]).toEqual([10000, 11230, 1640, 0]);
  });
  it("bar length is the value over the scale", () => {
    expect([barWidth(5000, 10000), barWidth(10000, 10000), barWidth(null, 10000), barWidth(5, 0)]).toEqual([50, 100, 0, 0]);
  });
  it("list sizes: Wings 2, Divisions 5, Territories 10", () => {
    expect([LIST_SIZE.wing, LIST_SIZE.division, LIST_SIZE.territory]).toEqual([2, 5, 10]);
  });
});

const node = (id: number, name: string, mtd: number | null, o: Partial<LbNode> = {}): LbNode => ({ id, name, parent: null, wing: null, division: null, territory: null, monthly_target: 1000, pace_target: 400, actual: 300, projection: 900, mtd_bp: mtd, full_bp: 3000, share_bp: 2500, ...o });

describe("ranking", () => {
  const items = [node(1, "a", 5000), node(2, "b", 9000), node(3, "c", null), node(4, "d", 9000)];
  it("high to low, no figure last, ties keep the server order", () => {
    expect(ranked("mtd", items).map((n) => n.id)).toEqual([2, 4, 1, 3]);
  });
  it("modes rank by their own figure", () => {
    expect([valueOf("mtd", items[0]!), valueOf("full", items[0]!), valueOf("vol", items[0]!)]).toEqual([5000, 3000, 2500]);
  });
  it("with fewer members than the list size the bottom list is the top list reversed", () => {
    const { top, bottom } = topBottom(ranked("mtd", items), 5);
    expect(top.map((n) => n.id)).toEqual([2, 4, 1, 3]);
    expect(bottom.map((n) => n.id)).toEqual([3, 1, 4, 2]);
    expect(topBottom(ranked("mtd", items), 2)).toMatchObject({ top: [{ id: 2 }, { id: 4 }], bottom: [{ id: 3 }, { id: 1 }] });
  });
  it("by-product rows sort by the chosen product, highest volume first", () => {
    const row = (id: number, a: number, b: number): Schemas["LbProductRow"] => ({ id, name: `n${id}`, parent: null, cells: [{ actual: a, pace_target: 1, mtd_bp: 1 }, { actual: b, pace_target: 1, mtd_bp: 1 }] });
    const rows = [row(1, 10, 5), row(2, 30, 1), row(3, 20, 9)];
    expect(sortRows(rows, 0).map((r) => r.id)).toEqual([2, 3, 1]);
    expect(sortRows(rows, 1).map((r) => r.id)).toEqual([3, 1, 2]);
  });
});

describe("leaderboard url", () => {
  it("defaults to MTD, category, national", () => {
    expect(parseLb({})).toEqual({ mode: "mtd", productLevel: "category", productCode: undefined, level: "national", nodeId: undefined, trail: [], tab: "division" });
  });
  it("reads a drilled view and rejects what is not known", () => {
    const p = parseLb({ m: "vol", pl: "brand", pc: "maxim", lv: "territory", nd: "9", tr: "wing:3,division:7,zone:1", bp: "territory" });
    expect(p).toMatchObject({ mode: "vol", productLevel: "brand", productCode: "maxim", level: "territory", nodeId: 9, tab: "territory", trail: [{ level: "wing", id: 3 }, { level: "division", id: 7 }] });
    expect(parseLb({ m: "x", pl: "y", lv: "zone", nd: "9" })).toMatchObject({ mode: "mtd", productLevel: "category", level: "national", nodeId: undefined });
    expect(parseLb({ lv: "wing", nd: "-3" }).level).toBe("national");
  });
  it("builds links that keep the window and drop defaults", () => {
    const w = { from: "2026-11-29", to: "2026-11-30" };
    expect(lbHref("/leaderboard", w, parseLb({}))).toBe("/leaderboard?from=2026-11-29&to=2026-11-30");
    expect(lbHref("/leaderboard", w, parseLb({ m: "full" }), { m: "vol" })).toContain("m=vol");
    expect(lbHref("/leaderboard", w, parseLb({ lv: "wing", nd: "3" }), { lv: undefined, nd: undefined })).toBe("/leaderboard?from=2026-11-29&to=2026-11-30");
  });
});

describe("menu", () => {
  it("the national tree holds the two new pages and the old leaderboard report left the menu", () => {
    expect(NATIONAL_TREE.some((b) => b.leaves.includes("leaderboard"))).toBe(true);
    expect(NATIONAL_TREE.some((b) => b.leaves.includes("report-leaderboard"))).toBe(false);
    expect(DASHBOARD_MENU.find((i) => i.id === "leaderboard")?.href).toBe("/leaderboard");
    expect(DASHBOARD_MENU.find((i) => i.id === "daily-tracking")?.href).toBe("/daily-tracking");
    expect(WEB_REPORTS.find((r) => r.slug === "leaderboard")?.menu).toBe(false);
  });
});

const grid: Schemas["TrackingGrid"] = {
  from: "2026-11-29", to: "2026-11-30", as_of: "2026-11-30T10:00:00Z", working_days: 2, month_working_days: 26, routes: 2,
  brands: [{ id: 1, name: "Maxim" }, { id: 2, name: "Avon" }],
  rows: [
    { route_id: 11, territory: "Gulshan", route_name: "R-A", route_code: "10351", v: [123, 100, 8125, 2, 3, 15000, 385, 10, 260, 0, 0, -1] },
    { route_id: 12, territory: "Banani", route_name: "R-B", route_code: "10352", v: [800, 50, 625, 1, 1, 10000, 0, 0, -1, 0, 0, -1] },
  ],
  total: [923, 150, 1625, 3, 4, 13333, 385, 10, 260, 0, 0, -1],
  sales_bands: { counts: [0, 0, 0, 2], shares: [0, 0, 0, 10000] }, memo_bands: { counts: [2, 0, 0, 0], shares: [10000, 0, 0, 0] },
};

describe("packed rows", () => {
  it("give back every number and drop the brands without a figure", () => {
    for (const row of grid.rows) expect(unpackValues(packRow(row)[4], 2)).toEqual(row.v);
    expect(packRow(grid.rows[1]!)[4]).toBe("0:800,50,625,1,1,10000");
    expect(unpackValues("", 2)).toEqual([0, 0, -1, 0, 0, -1, 0, 0, -1, 0, 0, -1]);
  });
});

describe("rendered labels", () => {
  it("band cards: four per section with count, Routes and a two-decimal share", () => {
    const h = html(<BandRow locale="en" id="sales" title="SALES" bands={grid.sales_bands} />);
    for (const s of ["&gt;=100% Achievement", "90% - &lt;100% Achievement", "80% - &lt;90% Achievement", "Below 80% Achievement", "100.00%", "0.00%"]) expect(h).toContain(s);
    expect(h.match(/data-band-card=/g)?.length).toBe(4);
    expect(h.match(/>Routes</g)?.length).toBe(4);
  });
  it("grid: three-level header, frozen columns, dash for no target, D dot with its hint, pinned TOTAL, legend", () => {
    const h = html(<TrackingBoard grid={grid} rows={grid.rows.map(packRow)} excelQuery="from=2026-11-29&to=2026-11-30" />);
    for (const s of ["Territory", "Route Name", "Route Code", "Maxim", "Avon", "Sales", "Memo", "Target", "Achievement", "Ach. %", "TOTAL", "ROUTE WISE SALES &amp; MEMO PERFORMANCE", "All Brands", "81.3%", "150.0%", "6.3%", "Below 80% achievement: needs improvement", "(Excellent)", "(Needs Improvement)", 'href="/api/bff/tracking/xlsx?from=2026-11-29&amp;to=2026-11-30"']) expect(h, s).toContain(s);
    expect(h).toContain(">-<"); // a cell without a target
    expect(h).toContain('data-testid="trk-total"');
    expect(h.match(/role="row"/g)?.length).toBeGreaterThanOrEqual(6);
  });
  it("grid in Bangla keeps the numbers readable and uses the Bangla labels", () => {
    const h = html(<TrackingBoard grid={grid} rows={grid.rows.map(packRow)} excelQuery="x=1" />, "bn");
    expect(h).toContain("রুট কোড");
    expect(h).toContain("মোট");
  });
  it("grid with no routes says so and still shows the legend", () => {
    const h = html(<TrackingBoard grid={grid} rows={[]} excelQuery="x=1" />);
    expect(h).toContain('data-testid="trk-empty"');
    expect(h).toContain('data-testid="trk-legend"');
  });
});

const view: Schemas["LeaderboardView"] = {
  from: "2026-11-01", to: "2026-11-30", product_level: "category", product_code: "cigarette", level: "national",
  node: node(0, "All Wings", 9310), options: [{ code: "cigarette", name: "Cigarette" }],
  levels: [
    { level: "wing", items: [node(1, "Dhaka", 8360), node(2, "Chattogram", 6490)] },
    { level: "division", items: [node(11, "North", 10100, { parent: "Dhaka" }), node(12, "South", 5300, { parent: "Dhaka" }), node(21, "CN", 7000, { parent: "Chattogram" })] },
  ],
  elapsed_days: 29, days_in_month: 30, working_days: 25, month_working_days: 26, amber_from: 60, blue_from: 80, as_of: "2026-11-30T10:00:00Z",
};
const hrefOf = (n: LbNode, level: string) => `/leaderboard?lv=${level}&nd=${n.id}`;

describe("leaderboard rendering", () => {
  it("bars: titled by the child level, sorted, link per bar, tone by cut-off", () => {
    const h = html(<Bars locale="en" view={view} mode="mtd" hrefOf={hrefOf} />);
    expect(h).toContain("Achievement % by Wing");
    expect(h.indexOf("Dhaka")).toBeLessThan(h.indexOf("Chattogram"));
    expect(h).toContain('data-tone="blue"');
    expect(h).toContain('data-tone="amber"');
    expect(h).toContain("83.6%");
    expect(h).toContain('href="/leaderboard?lv=wing&amp;nd=1"');
    expect(html(<Bars locale="en" view={view} mode="vol" hrefOf={hrefOf} />)).toContain("Volume Contribution % by Wing");
  });
  it("zone bars are not links", () => {
    const zoneView = { ...view, level: "territory", levels: [{ level: "zone" as const, items: [node(7, "Z1", 9000)] }] };
    expect(html(<Bars locale="en" view={zoneView} mode="mtd" hrefOf={hrefOf} />)).not.toContain("<a ");
  });
  it("cards: Wings and Divisions at the root with top and bottom lists and a View button on each row", () => {
    const h = html(<PerformerCards locale="en" view={view} mode="mtd" hrefOf={hrefOf} />);
    for (const s of ["Wings", "Enterprise overview", "Divisions", "All divisions overview", "TOP PERFORMERS", "BOTTOM PERFORMERS", "View MTD details for Dhaka"]) expect(h, s).toContain(s);
    expect(h.match(/data-row="1"/g)?.length).toBe(2); // Dhaka in both lists of the Wings card
    expect(h).not.toContain("dev toggle");
  });
  it("volume mode renames the lists, shows L volume and has no View buttons", () => {
    const h = html(<PerformerCards locale="en" view={view} mode="vol" hrefOf={hrefOf} />);
    expect(h).toContain("HIGHEST CONTRIBUTORS");
    expect(h).toContain("LOWEST CONTRIBUTORS");
    expect(h).toContain("vol.");
    expect(h).not.toContain("View MTD details");
  });
  it("a zone card has no View button", () => {
    const zv = { ...view, level: "territory", node: node(9, "T", 9000), levels: [{ level: "zone" as const, items: [node(7, "Z1", 9000, { parent: "T" })] }] };
    const h = html(<PerformerCards locale="en" view={zv} mode="mtd" hrefOf={hrefOf} />);
    expect(h).toContain("Under T");
    expect(h).not.toContain("View MTD details");
  });
  it("by-product: tabs with counter, sortable headers with the default arrow, volume with the percentage pill", () => {
    const data: Schemas["LbByProduct"] = {
      from: "2026-11-01", to: "2026-11-30", level: "division", total: 50, selected: 0, categories: ["cigarette", "bidi", "lighter", "match"], as_of: "2026-11-30T10:00:00Z",
      items: [{ id: 1, name: "North", parent: "Dhaka", cells: [{ actual: 80516000, pace_target: 1, mtd_bp: 12000 }, { actual: 45500, pace_target: 1, mtd_bp: 9000 }, { actual: 999, pace_target: 1, mtd_bp: null }, { actual: 0, pace_target: 0, mtd_bp: null }] }],
    };
    const h = html(<ByProduct data={{ ...data, selected: 2 }} tabHref={{ division: "/a", territory: "/b" }} filter={null} />);
    for (const s of ["By-Product Leaderboard", "Division", "Territory", "2/50", "Cigarette", "Bidi", "Lighter", "Match", "805.16L", "100%+", "45.5K", "90%", "▼", "⇅"]) expect(h, s).toContain(s);
  });
});
