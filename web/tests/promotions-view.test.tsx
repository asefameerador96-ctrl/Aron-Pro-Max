// Promotion report page (lane portal-promo-report, contract 1.30.0): the URL query, the links, the server read and the rendering of the server's integers.
import { describe, expect, it, vi } from "vitest";
import { renderToStaticMarkup } from "react-dom/server";

const calls: { path: string; query?: Record<string, unknown> }[] = [];
vi.mock("@/lib/api/raw", () => ({ rawRequest: vi.fn(async (r: { path: string; query?: Record<string, unknown> }) => { calls.push(r); return { ok: true, status: 200, data: {} }; }) }));
const { parsePromoQuery, promoHref, flaggedLinkFor, getPromotionReport, PROMO_PAGE_SIZE } = await import("@/lib/promotions/view");
const { PromotionView } = await import("@/components/promotions/promotion-view");
const { menuFor } = await import("@/lib/menu/menu");
const { moduleOfPage } = await import("@/lib/admin/modules");
import type { PromotionReport } from "@/lib/promotions/view";

const TODAY = "2026-12-01";

describe("promotion query", () => {
  it("falls back to today, the offer grouping and the caller's top node for anything malformed", () => {
    expect(parsePromoQuery({}, TODAY)).toEqual({ from: TODAY, to: TODAY, group: "offer", offerId: null, level: null, nodeId: null, cursor: undefined, rangeError: null });
    const q = parsePromoQuery({ from: "x", to: "2026-13-40", group_by: "nope", offer_id: "-3", level: "house", node_id: "9" }, TODAY);
    expect(q).toMatchObject({ from: TODAY, to: TODAY, group: "offer", offerId: null, level: null, nodeId: null });
  });
  it("keeps a valid range, group, offer and node; national and a level without a node id drop the node", () => {
    expect(parsePromoQuery({ from: "2026-11-01", to: "2026-11-30", group_by: "day", offer_id: "12", level: "wing", node_id: "2", cursor: "abc" }, TODAY))
      .toMatchObject({ from: "2026-11-01", to: "2026-11-30", group: "day", offerId: 12, level: "wing", nodeId: 2, cursor: "abc", rangeError: null });
    expect(parsePromoQuery({ level: "national", node_id: "3" }, TODAY)).toMatchObject({ level: null, nodeId: null });
    expect(parsePromoQuery({ level: "wing" }, TODAY)).toMatchObject({ level: null, nodeId: null });
  });
  it("refuses a range the server would refuse: end before start, and more than 92 days", () => {
    expect(parsePromoQuery({ from: "2026-11-10", to: "2026-11-01" }, TODAY).rangeError).toBe("order");
    expect(parsePromoQuery({ from: "2026-01-01", to: "2026-04-04" }, TODAY).rangeError).toBe("too_long"); // 93 days apart
    expect(parsePromoQuery({ from: "2026-01-01", to: "2026-04-03" }, TODAY).rangeError).toBeNull(); // 92 days apart is the last allowed
  });
  it("links carry only the range, grouping, offer, level and node id, and a changed filter starts on the first page", () => {
    const q = parsePromoQuery({ from: "2026-11-01", to: "2026-11-30", group_by: "day", offer_id: "12", level: "zone", node_id: "5", cursor: "c1" }, TODAY);
    expect(promoHref(q)).toBe("/promotions?from=2026-11-01&to=2026-11-30&group_by=day&offer_id=12&level=zone&node_id=5");
    expect(promoHref(q, { cursor: "c2" })).toContain("cursor=c2");
    expect(promoHref(q, { level: null, nodeId: null, offerId: null, group: "offer" })).toBe("/promotions?from=2026-11-01&to=2026-11-30");
    expect(flaggedLinkFor(q, "promo_mismatch")).toBe("/flagged-memos?from=2026-11-01&to=2026-11-30&flag=promo_mismatch&zone=5");
    expect(flaggedLinkFor({ from: "a", to: "b", level: null, nodeId: null }, "promo_incomplete")).toBe("/flagged-memos?from=a&to=b&flag=promo_incomplete");
  });
  it("asks the server with the query members only, never a scope list", async () => {
    calls.length = 0;
    await getPromotionReport("tok", parsePromoQuery({ from: "2026-11-01", to: "2026-11-02", level: "division", node_id: "4", offer_id: "11" }, TODAY));
    expect(calls[0]).toMatchObject({ path: "/v1/dashboards/promotions", query: { from: "2026-11-01", to: "2026-11-02", group_by: "offer", offer_id: 11, level: "division", node_id: 4, limit: PROMO_PAGE_SIZE } });
    expect(Object.keys(calls[0]!.query!).filter((k) => /zone|wing|territory|brand|ids/.test(k))).toEqual([]);
  });
});

const fig = (n: number) => ({ memo_count: n, applied_rows: n * 2, discount_value_mtk: n * 12_500, free_goods_qty_base: n * 4, free_goods_value_mtk: n * 6000 });
const report = (over: Partial<PromotionReport> = {}): PromotionReport => ({
  as_of: "2026-12-01T05:00:00.000Z", from: "2026-11-01", to: "2026-11-30", group_by: "offer", node: { type: "national", id: 0, code: null, name: "National" },
  totals: fig(30), flag_counts: { promo_mismatch: 4, promo_not_applied: 2, promo_incomplete: 1 },
  items: [{ offer_id: 11, offer_code: "PCT-5", offer_title_en: "Five percent off", offer_title_bn: "পাঁচ শতাংশ ছাড়", day: null, route_id: null, figures: fig(20) }, { offer_id: 12, offer_code: null, offer_title_en: null, offer_title_bn: null, day: null, route_id: null, figures: fig(15) }],
  next_cursor: "NEXT", ...over,
} as PromotionReport);
const q = parsePromoQuery({ from: "2026-11-01", to: "2026-11-30" }, TODAY);

describe("PromotionView", () => {
  it("prints the server's integers: counts, money in taka, quantities in base units", () => {
    const html = renderToStaticMarkup(<PromotionView locale="en" q={q} d={report()} drill={[]} />);
    expect(html).toContain("PCT-5 · Five percent off");
    expect(html).toContain("375"); // 30 memos x 12,500 mtk = Tk 375
    expect(html).toContain("Applied rows");
    expect(html).toContain("A memo with two programmes counts in both rows");
  });
  it("links each flag count to the flagged memos of the same range and a programme row to its days", () => {
    const html = renderToStaticMarkup(<PromotionView locale="en" q={q} d={report()} drill={[]} />);
    expect(html).toContain('href="/flagged-memos?from=2026-11-01&amp;to=2026-11-30&amp;flag=promo_mismatch"');
    expect(html).toContain('href="/promotions?from=2026-11-01&amp;to=2026-11-30&amp;group_by=day&amp;offer_id=11"');
    expect(html).toContain('data-testid="promo-flag-promo_incomplete"');
  });
  it("shows no flag counts for a brand view (null) and says why", () => {
    const html = renderToStaticMarkup(<PromotionView locale="en" q={q} d={report({ flag_counts: null })} drill={[]} />);
    expect(html).toContain("promo-flags-hidden");
    expect(html).not.toContain("promo-flag-promo_mismatch");
  });
  it("groups by day and by route, pages by cursor and offers the next level", () => {
    const day = report({ group_by: "day", items: [{ offer_id: null, offer_code: null, offer_title_en: null, offer_title_bn: null, day: "2026-11-03", route_id: null, figures: fig(2) }] });
    expect(renderToStaticMarkup(<PromotionView locale="en" q={q} d={day} drill={[]} />)).toContain("2026-11-03");
    const route = report({ group_by: "route", items: [{ offer_id: null, offer_code: null, offer_title_en: null, offer_title_bn: null, day: null, route_id: 77, figures: fig(2) }], next_cursor: null });
    const html = renderToStaticMarkup(<PromotionView locale="en" q={{ ...q, cursor: "c1" }} d={route} drill={[{ level: "wing", id: 2, name: "Dhaka" }]} />);
    expect(html).toContain("Route 77");
    expect(html).toContain('data-testid="promo-first"');
    expect(html).not.toContain('data-testid="promo-next"');
    expect(html).toContain('href="/promotions?from=2026-11-01&amp;to=2026-11-30&amp;level=wing&amp;node_id=2"');
    expect(renderToStaticMarkup(<PromotionView locale="en" q={q} d={report()} drill={[]} />)).toContain('data-testid="promo-next"');
  });
  it("is empty-safe and speaks Bangla with the Bangla programme title", () => {
    expect(renderToStaticMarkup(<PromotionView locale="en" q={q} d={report({ items: [], next_cursor: null })} drill={[]} />)).toContain("No promotion was applied");
    const bn = renderToStaticMarkup(<PromotionView locale="bn" q={q} d={report()} drill={[]} />);
    expect(bn).toContain("পাঁচ শতাংশ ছাড়");
    expect(bn).toContain("মেমো");
  });
});

describe("menu and module", () => {
  it("every dashboard role sees the page, BRAND included; SUPPORT does not; an ADMIN needs the reports module", () => {
    const has = (r: Parameters<typeof menuFor>[0]) => menuFor(r).some((s) => s.items.some((i) => i.href === "/promotions"));
    for (const r of ["SUPERADMIN", "ADMIN", "NATIONAL", "BRAND", "WM", "DMO", "TSO"] as const) expect(has(r), r).toBe(true);
    expect(has("SUPPORT")).toBe(false);
    expect(moduleOfPage("/promotions")).toBe("reports");
  });
});
