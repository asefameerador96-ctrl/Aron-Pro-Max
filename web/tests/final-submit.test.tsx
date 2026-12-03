// F-WEB-051 Web Final Submit.
import { describe, expect, it, vi } from "vitest";
import { FinalSubmitView, type FinalSubmitViewProps } from "@/components/admin/config/final-submit-view";
import { formatMtk } from "@/lib/admin/money";
import type { FinalSubmitPreview } from "@/lib/admin/types";
import { html, text } from "./helpers/render";

vi.mock("next/navigation", () => ({ useRouter: () => ({ refresh() {}, push() {} }) }));

const route = (id: number, over: Partial<FinalSubmitPreview["routes"][number]> = {}) => ({ route_id: id, route_code: `R-${id}`, route_name: `Route ${id}`, kind: "sr" as const, state: "sales_submitted" as const, had_data: true, web_entry: true, memo_count: 12, net_mtk: 1_234_567, ff_user_id: 5, ff_user_name: "Rahim", pending_rows_reported: 0, ...over });
const preview = (over: Partial<FinalSubmitPreview> = {}): FinalSubmitPreview => ({ zone_id: 334, business_date: "2026-10-06", already_submitted: false, routes: [route(1), route(2, { state: "in_field", pending_rows_reported: 3, ff_user_id: null, ff_user_name: null })], warnings: ["routes_not_sales_submitted"], submitted_at: null, submitted_by: null, ...over });
const base: FinalSubmitViewProps = { locale: "en", options: { wing: [], division: [], territory: [], house: [], zone: [] }, selection: { zone: "334" }, date: "2026-10-06", today: "2026-10-06", preview: preview(), canSubmit: true, canVoid: true };

describe("money", () => {
  it("formats milli-taka with integer arithmetic", () => {
    expect(formatMtk("en", 1_234_567)).toBe("1,234.57");
    expect(formatMtk("en", 999)).toBe("1.00");
    expect(formatMtk("en", -5_000)).toBe("-5.00");
    expect(formatMtk("en", 0)).toBe("0.00");
    expect(formatMtk("bn", 1_234_567)).toBe("১,২৩৪.৫৭");
  });
});

describe("FinalSubmitView", () => {
  it("lists routes with state, memos and net sales; SR Not Set for a route without a rep", () => {
    const m = text(html(<FinalSubmitView {...base} />));
    expect(m).toContain("R-1 · Route 1");
    expect(m).toContain("1,234.57");
    expect(m).toContain("SR Not Set");
    expect(m).toContain("In the field");
  });
  it("shows the DSS advisory with the server warnings, and Delete Section Data per route with data, and the submit form", () => {
    const m = html(<FinalSubmitView {...base} />);
    expect(m).toContain('data-testid="dss-advisory"');
    expect(text(m)).toContain("Some routes have not done Sales Submit");
    expect(m).toContain("void-1");
    expect(m).toContain("void-2");
    expect(m).toContain('data-testid="final-submit-form"');
  });
  it("shows the back-date banner only for an earlier day", () => {
    expect(html(<FinalSubmitView {...base} />)).not.toContain("backdate-banner");
    expect(html(<FinalSubmitView {...base} date="2026-10-04" />)).toContain("backdate-banner");
  });
  it("after Final Submit: alert, no submit, no delete", () => {
    const m = html(<FinalSubmitView {...base} preview={preview({ already_submitted: true, submitted_by: "Karim", submitted_at: "2026-10-06T12:00:00.000Z" })} />);
    expect(m).toContain("already-submitted");
    expect(text(m)).toContain("Karim");
    expect(m).not.toContain("final-submit-form");
    expect(m).not.toContain("void-1");
  });
  it("a role without the right gets neither action; routes without data cannot be voided", () => {
    const m = html(<FinalSubmitView {...base} canSubmit={false} canVoid={false} />);
    expect(m).not.toContain("final-submit-form");
    expect(m).not.toContain("void-1");
    expect(html(<FinalSubmitView {...base} preview={preview({ routes: [route(3, { had_data: false, web_entry: false })] })} />)).not.toContain("void-3");
  });
  it("Delete Section Data follows the Web Entry, not the app data (WEB-S-19, D-WEBPORTAL-07)", () => {
    // app data only: nothing for the void to remove, no button; a live Web Entry (even without app data): the button
    expect(html(<FinalSubmitView {...base} preview={preview({ routes: [route(5, { had_data: true, web_entry: false })] })} />)).not.toContain("void-5");
    expect(html(<FinalSubmitView {...base} preview={preview({ routes: [route(6, { had_data: false, web_entry: true })] })} />)).toContain("void-6");
    expect(html(<FinalSubmitView {...base} preview={preview({ routes: [route(7, { had_data: true, web_entry: undefined })] })} />)).not.toContain("void-7");
  });
  it("the cut-off banner is always shown, with the date, in both languages (WEB-S-19, D-WEBPORTAL-08)", () => {
    const today = html(<FinalSubmitView {...base} />);
    expect(today).toContain("cutoff-banner"); expect(today).not.toContain("backdate-banner");
    const earlier = html(<FinalSubmitView {...base} date="2026-10-04" />);
    expect(earlier).toContain("cutoff-banner"); expect(earlier).toContain("backdate-banner");
    expect(text(html(<FinalSubmitView {...base} locale="bn" />))).toContain("ফাইনাল সাবমিট জোনের");
  });
  it("asks for a zone first", () => {
    expect(text(html(<FinalSubmitView {...base} preview={null} selection={{}} />))).toContain("Choose a zone");
  });
  it("Bangla labels", () => {
    expect(text(html(<FinalSubmitView {...base} locale="bn" />))).toContain("ফাইনাল সাবমিট");
  });
  describe("not due routes (D-BC-PREVIEW-01)", () => {
    const rows = (over: Partial<FinalSubmitPreview["routes"][number]>) => preview({ routes: [route(7, { state: "not_started", had_data: false, web_entry: false, memo_count: 0, net_mtk: 0, pending_rows_reported: 4, ...over })] });
    it("planned false and no data: grey row, status text not due, no pending figure", () => {
      const m = html(<FinalSubmitView {...base} preview={rows({ planned: false })} />);
      expect(m).toContain('data-row-state="not-due"');
      expect(text(m)).toContain("Not due");
      expect(text(m)).not.toContain("Not started");
      expect(m).not.toContain("void-7");
    });
    it("planned true, planned null and planned absent keep the ordinary row", () => {
      for (const planned of [true, null, undefined]) {
        const m = html(<FinalSubmitView {...base} preview={rows({ planned })} />);
        expect(m).not.toContain("data-row-state");
        expect(text(m)).toContain("Not started");
        expect(text(m)).not.toContain("Not due");
      }
    });
    it("planned false with data stays an ordinary row (the work happened)", () => {
      const m = html(<FinalSubmitView {...base} preview={rows({ planned: false, had_data: true, web_entry: true, state: "in_field" })} />);
      expect(m).not.toContain("data-row-state");
      expect(text(m)).toContain("In the field");
      expect(m).toContain("void-7");
    });
    it("Bangla and a very long route name: the row renders, wraps in the scroll region and stays marked", () => {
      const long = "বিশাল দীর্ঘ রুটের নাম ".repeat(20);
      const m = html(<FinalSubmitView {...base} locale="bn" preview={rows({ planned: false, route_name: long })} />, "bn");
      expect(m).toContain('data-row-state="not-due"');
      expect(text(m)).toContain("আজ নির্ধারিত নয়");
      expect(text(m)).toContain(long.trim());
      expect(m).toContain("break-words");
    });
  });
});
