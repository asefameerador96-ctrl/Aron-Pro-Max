// KPI dashboard page (lane portal-target-kpi, contract 1.29.0): the server's integers are printed as they come, a BRAND-shaped answer shows the note
// instead of totals it does not have, and the menu and module follow the API.
import { describe, expect, it } from "vitest";
import { renderToStaticMarkup } from "react-dom/server";
import { KpiView } from "@/components/kpi/kpi-view";
import type { DashboardKpi } from "@/lib/kpi/server";
import { menuFor } from "@/lib/menu/menu";
import { moduleOfPage } from "@/lib/admin/modules";
import { nodeHref } from "@/lib/targets/view";

const kpi = (over: Partial<DashboardKpi> = {}): DashboardKpi => ({
  month: "2027-01", through_date: "2027-01-02", as_of: "2027-01-03T01:00:00.000Z",
  node: { type: "national", id: 0, code: null, name: "National" }, routes: 4, routes_with_kpi: 3,
  allocated_mtk: 5_700_000, achieved_mtk: null, achievement_bp: null,
  volume: { target: 26800, achieved: 4388, bp: 1637 }, memo: { target: 265, achieved: 161, bp: 6075 }, cpr_alloc_mtk: 600_000,
  brands: [{ brand_id: 7, name: "Black Diamond", name_bn: "ব্ল্যাক ডায়মন্ড", volume_target: 10800, volume_achieved: 2367, volume_bp: 2192, memo_target: 119, memo_achieved: 90, memo_bp: 7563, kpi_alloc_mtk: 2_000_000, kpi_today_mtk: null, by_pack: [] }],
  categories: [{ category_code: "bidi", volume_target: 500, volume_achieved: 100, volume_bp: 2000, by_pack: [] }, { category_code: "match", volume_target: 100, volume_achieved: 50, volume_bp: 5000, by_pack: [] }],
  children: [{ node: { type: "wing", id: 1, code: null, name: "Dhaka" }, routes: 2, allocated_mtk: 100_000, achieved_mtk: null, achievement_bp: null, volume: null, memo: { target: 10, achieved: 0, bp: 0 }, cpr_alloc_mtk: null }],
  children_truncated: false, ...over,
} as DashboardKpi);

describe("KpiView", () => {
  it("prints the screenshot's brand percentages from the server's basis points", () => {
    const html = renderToStaticMarkup(<KpiView locale="en" d={kpi()} month="2027-01" />);
    expect(html).toContain("75.63%"); // 90 of 119
    expect(html).toContain("21.92%");
    expect(html).toContain("60.75%"); // memo total 161 of 265
    expect(html).toContain("Achievement through 2027-01-02");
    expect(html).toContain("Achieved KPI money is not defined yet.");
  });
  it("a bidi category row has a name in English and Bangla (F-KPI-WEB-BIDI), never an empty header", () => {
    const en = renderToStaticMarkup(<KpiView locale="en" d={kpi()} month="2027-01" />);
    expect(en).toContain('data-testid="kpi-cat-bidi"');
    expect(en).toMatch(/data-testid="kpi-cat-bidi"[^>]*><th[^>]*>Bidi<\/th>/);
    expect(en).toContain("Bidi, lighter and match");
    expect(renderToStaticMarkup(<KpiView locale="bn" d={kpi()} month="2027-01" />)).toMatch(/data-testid="kpi-cat-bidi"[^>]*><th[^>]*>বিড়ি<\/th>/);
  });
  it("links a child node to its own page with only the level and id", () => {
    const html = renderToStaticMarkup(<KpiView locale="en" d={kpi()} month="2027-01" />);
    expect(html).toContain('href="/kpi?month=2027-01&amp;level=wing&amp;node_id=1"');
    expect(nodeHref("/kpi", "2027-01", null, null)).toBe("/kpi?month=2027-01");
  });
  it("a route child is not a link and shows the SR", () => {
    const d = kpi({ node: { type: "zone", id: 3, code: null, name: "Zone 3" }, children: [{ node: { type: "route", id: 9, code: "R-9", name: "Route 9" }, sr_name: "Rahim", routes: 1, allocated_mtk: null, achieved_mtk: null, achievement_bp: null, volume: null, memo: { target: 0, achieved: 0, bp: null }, cpr_alloc_mtk: null }] });
    const html = renderToStaticMarkup(<KpiView locale="en" d={d} month="2027-01" />);
    expect(html).toContain("Rahim");
    expect(html).not.toContain("level=route");
  });
  it("a BRAND-shaped answer (no totals) shows the note and dashes, never a made-up total", () => {
    const html = renderToStaticMarkup(<KpiView locale="en" d={kpi({ allocated_mtk: null, volume: null, cpr_alloc_mtk: null, categories: [] })} month="2027-01" />);
    expect(html).toContain("limited to your own brands");
    expect(html).not.toContain("NaN");
  });
  it("a null percentage prints a dash and the first of the month says there is no closed day", () => {
    const html = renderToStaticMarkup(<KpiView locale="en" d={kpi({ through_date: "2026-12-31", memo: { target: 0, achieved: 0, bp: null } })} month="2027-01" />);
    expect(html).toContain("No closed day in this month yet");
    expect(html).toContain("—");
  });
  it("speaks Bangla and uses the Bangla brand name", () => {
    const html = renderToStaticMarkup(<KpiView locale="bn" d={kpi()} month="2027-01" />);
    expect(html).toContain("ব্ল্যাক ডায়মন্ড");
    expect(html).toContain("মেমো");
  });
  it("an area without any KPI data says so", () => {
    expect(renderToStaticMarkup(<KpiView locale="en" d={kpi({ routes_with_kpi: 0, brands: [], children: [] })} month="2027-01" />)).toContain("No KPI targets or sales");
  });
});

describe("menu and module", () => {
  it("every dashboard role sees the KPI page, BRAND included (own brands); SUPPORT does not; an ADMIN needs the reports module", () => {
    const has = (r: Parameters<typeof menuFor>[0]) => menuFor(r).some((s) => s.items.some((i) => i.href === "/kpi"));
    for (const r of ["SUPERADMIN", "ADMIN", "NATIONAL", "BRAND", "WM", "DMO", "TSO"] as const) expect(has(r), r).toBe(true);
    expect(has("SUPPORT")).toBe(false);
    expect(moduleOfPage("/kpi")).toBe("reports");
  });
});
