// Lane reports-parity-2 (contract 1.66.0): the one-file workbooks are offered from their sheets' pages, and the vendor's names and "no data" text are in both languages.
import { describe, expect, it } from "vitest";
import { REPORT_KEYS } from "@/lib/admin/report-keys";
import { t } from "@/lib/i18n";
import { WEB_REPORTS } from "@/lib/reports/catalog";

describe("reports-parity-2", () => {
  it("every sheet of the SR Efficiency and Online Offline reports offers its workbook, and no other report does", () => {
    const withBook = WEB_REPORTS.filter((r) => r.workbook);
    expect(withBook.filter((r) => r.workbook === "sr-efficiency-workbook").map((r) => r.family)).toEqual(Array(13).fill("sr-air"));
    expect(withBook.filter((r) => r.workbook === "online-offline-workbook").map((r) => r.key)).toEqual(["online-offline-sales", "online-offline-calls"]);
    expect(withBook).toHaveLength(15);
    for (const r of withBook) expect(REPORT_KEYS).toContain(r.workbook);
    // a workbook is a download, never a page of its own
    expect(WEB_REPORTS.some((r) => r.key === "sr-efficiency-workbook" || r.key === "online-offline-workbook")).toBe(false);
  });
  it("names and the empty state are the current portal's, in English and Bangla", () => {
    expect(t("en", "report.std_memo_by_route")).toBe("STD Memo Report");
    expect(t("en", "report.cpr_bsr_by_route")).toBe("CPR & BSR Report");
    expect(t("en", "report.online_offline_sales")).toBe("Online Offline Sales");
    expect(t("en", "report.empty")).toBe("No data found on your selected Date");
    for (const k of ["report.empty", "report.get_workbook", "report.std_memo_by_route", "menu.admin.kpi_plans", "menu.admin.kpi_payout"] as const) expect(t("bn", k)).not.toBe(t("en", k));
  });
});
