// Lane reports-master (D-OWNER-GAPS-01, contract 1.44.0): the promotion page's category filter and discount-type grouping, and the catalogue entries of the promotion, Astha and product master reports.
import { describe, expect, it, vi } from "vitest";
import { renderToStaticMarkup } from "react-dom/server";

const calls: { path: string; query?: Record<string, unknown> }[] = [];
vi.mock("@/lib/api/raw", () => ({ rawRequest: vi.fn(async (r: { path: string; query?: Record<string, unknown> }) => { calls.push(r); return { ok: true, status: 200, data: {} }; }) }));
const { parsePromoQuery, promoHref, getPromotionReport } = await import("@/lib/promotions/view");
const { PromotionView } = await import("@/components/promotions/promotion-view");
const { WEB_REPORTS, canSeeReport, reportBySlug } = await import("@/lib/reports/catalog");
import type { PromotionReport } from "@/lib/promotions/view";

const TODAY = "2026-12-01";
const fig = (n: number) => ({ memo_count: n, applied_rows: n * 2, discount_value_mtk: n * 12_500, free_goods_qty_base: n * 4, free_goods_value_mtk: n * 6000 });

describe("promotion page: category and discount type", () => {
  it("keeps a known category and drops an unknown one", () => {
    expect(parsePromoQuery({ category: "lighter" }, TODAY).category).toBe("lighter");
    expect(parsePromoQuery({ category: "cheese" }, TODAY).category).toBeUndefined();
    expect(parsePromoQuery({ group_by: "discount_type" }, TODAY).group).toBe("discount_type");
  });
  it("the category survives a link and goes to the server as one member", async () => {
    const q = parsePromoQuery({ from: "2026-11-01", to: "2026-11-02", category: "match", group_by: "discount_type" }, TODAY);
    expect(promoHref(q)).toBe("/promotions?from=2026-11-01&to=2026-11-02&group_by=discount_type&category=match");
    expect(promoHref(q, { category: undefined })).not.toContain("category");
    calls.length = 0;
    await getPromotionReport("tok", q);
    expect(calls[0]).toMatchObject({ path: "/v1/dashboards/promotions", query: { group_by: "discount_type", category: "match" } });
  });
  it("shows one row per discount type with the server's integers and a link to the spec-grain export", () => {
    const d = {
      as_of: "2026-12-01T05:00:00.000Z", from: "2026-11-01", to: "2026-11-30", group_by: "discount_type", node: { type: "national", id: 0, code: null, name: "National" },
      totals: fig(30), flag_counts: null,
      items: [
        { offer_id: null, offer_code: null, offer_title_en: null, offer_title_bn: null, day: null, route_id: null, discount_type: "Absolute Cash", figures: fig(20) },
        { offer_id: null, offer_code: null, offer_title_en: null, offer_title_bn: null, day: null, route_id: null, discount_type: "Product Discount", figures: fig(10) },
      ],
      next_cursor: null,
    } as PromotionReport;
    const q = parsePromoQuery({ from: "2026-11-01", to: "2026-11-30", group_by: "discount_type" }, TODAY);
    const en = renderToStaticMarkup(<PromotionView locale="en" q={q} d={d} drill={[]} />);
    expect(en).toContain("Absolute cash");
    expect(en).toContain("Product discount");
    expect(en).toContain('href="/reports/promotion?from=2026-11-01&amp;to=2026-11-30"');
    const bn = renderToStaticMarkup(<PromotionView locale="bn" q={q} d={d} drill={[]} />);
    expect(bn).toContain("নগদ ছাড়");
  });
});

describe("catalogue entries of the reports of this lane", () => {
  it("promotion is open to a brand user (the server cuts it to its brands); the Astha report and the product sheets are not", () => {
    expect(canSeeReport(reportBySlug("promotion")!, "BRAND")).toBe(true);
    expect(canSeeReport(reportBySlug("promotion")!, "TSO")).toBe(true);
    for (const slug of ["astha-outlet", "product-master", "product-tree", "product-data-issues"]) {
      expect(canSeeReport(reportBySlug(slug)!, "BRAND"), slug).toBe(false);
      expect(canSeeReport(reportBySlug(slug)!, "TSO"), slug).toBe(true);
      expect(canSeeReport(reportBySlug(slug)!, "SUPPORT"), slug).toBe(false);
    }
  });
  it("the Astha Gift Choice report (WEB-S-46) is in the catalogue with the Gift Status filter, for the web roles but not a brand user or support", () => {
    const r = reportBySlug("astha-gift-choice")!;
    expect(r.key).toBe("astha-gift-choice");
    expect(r.filters).toContain("gift_status");
    expect(canSeeReport(r, "TSO")).toBe(true);
    expect(canSeeReport(r, "BRAND")).toBe(false);
    expect(canSeeReport(r, "SUPPORT")).toBe(false);
  });
  it("lists the nine product master sheets, the promotion report and the Astha report once each", () => {
    const keys = WEB_REPORTS.map((r) => r.key);
    for (const k of ["promotion", "astha", "product-guide", "product-master", "product-categories", "product-segments", "product-brands", "product-variants", "product-tree", "product-price-types", "product-data-issues"]) expect(keys.filter((x) => x === k)).toHaveLength(1);
  });
});
