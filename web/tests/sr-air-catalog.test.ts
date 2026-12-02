// The vendor SR Efficiency (AIR) report in the web catalogue (lane reports-sr, docs/reports/04): thirteen sheets, one family, one menu entry, both languages.
import { describe, expect, it } from "vitest";
import { MENU } from "@/lib/menu/menu";
import { REPORT_KEYS } from "@/lib/admin/report-keys";
import { en } from "@/lib/i18n/messages-en";
import { bn } from "@/lib/i18n/messages-bn";
import { WEB_REPORTS } from "@/lib/reports/catalog";

const AIR = WEB_REPORTS.filter((r) => r.family === "sr-air");

describe("SR Efficiency (AIR) sheets", () => {
  it("has the thirteen sheets of the vendor workbook, the page slug is the report key", () => {
    expect(AIR.map((r) => r.key)).toEqual([
      "sr-air-summary", "sr-air-top-division", "sr-air-top-territory", "sr-air-top-zone", "sr-air-top-sr", "sr-air-raw", "sr-air-first-call",
      "sr-air-memo-one-sku", "sr-air-memo-two-sku", "sr-air-memo-no-blm", "sr-air-memo-no-internet", "sr-air-short-calls", "sr-air-outside-geo",
    ]);
    for (const r of AIR) {
      expect(r.slug).toBe(r.key);
      expect(r.singleDate).toBeFalsy(); // a period report (the AIR flag rule runs over a month)
      expect(REPORT_KEYS as readonly string[]).toContain(r.key);
    }
  });

  it("only the Summary is a menu entry; the other sheets are reached by the tabs", () => {
    const ids = MENU.filter((m) => m.id.startsWith("report-sr-air")).map((m) => m.id);
    expect(ids).toEqual(["report-sr-air-summary"]);
  });

  it("every sheet has an English and a Bangla title, and the vendor name is no longer on our productivity report", () => {
    for (const r of AIR) {
      expect(en[r.titleKey as keyof typeof en], r.key).toBeTruthy();
      expect(bn[r.titleKey as keyof typeof bn], r.key).toBeTruthy();
    }
    expect(en["report.sr_efficiency"]).toBe("SR Productivity by Route");
    expect(WEB_REPORTS.find((r) => r.key === "sr-efficiency")?.family).toBeUndefined(); // still its own report under its own key
  });
});
