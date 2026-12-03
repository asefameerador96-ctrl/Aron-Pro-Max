// WEB-S-37 AMO Call Report (D-AMO-CALLREPORT-01, contract 1.48.0): the filters of the page become the report_type, report_by and user_id members of the query.
import { describe, expect, it } from "vitest";
import { en } from "@/lib/i18n/messages-en";
import { bn } from "@/lib/i18n/messages-bn";
import { reportBySlug } from "@/lib/reports/catalog";
import { buildReportQuery } from "@/lib/reports/query";

const report = reportBySlug("amo-call")!;
const build = (p: Record<string, string>) => buildReportQuery(report, p, null, "json", "2026-10-04");

describe("amo-call query", () => {
  it("offers the AMO, report type and report-by filters and the field force filter", () => {
    expect(report.filters).toEqual(expect.arrayContaining(["period", "geo", "field_force_type", "user_id", "report_type", "report_by"]));
  });
  it("defaults to the detail rows (old links keep their answer)", () => {
    const q = build({});
    expect(q.report_type).toBe("detail");
    expect(q.report_by).toBe("date");
    expect(q.user_id).toBeUndefined();
  });
  it("builds the summary by month for one AMO", () => {
    const q = build({ rtype: "summary", by: "month", amo: "42", ff: "amo" });
    expect(q).toMatchObject({ report_type: "summary", report_by: "month", user_id: 42, field_force_type: "amo" });
  });
  it("drops what is not a report type, a grouping or a plain id", () => {
    const q = build({ rtype: "weekly", by: "year", amo: "0; drop" });
    expect(q.report_type).toBe("detail");
    expect(q.report_by).toBe("date");
    expect(q.user_id).toBeUndefined();
  });
  it("has the filter labels in both languages", () => {
    for (const k of ["filter.report_type", "filter.report_type.detail", "filter.report_type.summary", "filter.report_by", "filter.report_by.date", "filter.report_by.month", "filter.amo"]) {
      expect((en as Record<string, string>)[k], k).toBeTruthy();
      expect((bn as Record<string, string>)[k], k).toBeTruthy();
    }
  });
});
