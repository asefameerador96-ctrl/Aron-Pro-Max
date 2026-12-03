// KPI registry (D-OWNER-CONFIG-PORTALS-01): the editor's draft -> request body, the id list parser, the effective month, the op entry and
// the catalogues. Pure logic; the API repeats every rule.
import { describe, expect, it } from "vitest";
import { canOp } from "@/lib/admin/access";
import { draftOf, emptyDraft, kpiBody, nextMonth, parseIds, type KpiDefVersion, type KpiMeasureCatalogue } from "@/lib/admin/kpi-registry";
import { fillPath, OPS } from "@/lib/admin/ops";
import { t } from "@/lib/i18n";

const ROLES = ["SR", "AMO", "TSO", "DMO", "WM", "BRAND", "NATIONAL", "TOP", "SUPPORT", "ADMIN", "SUPERADMIN", "SYSTEM"] as KpiMeasureCatalogue["roles"];
const catalogue: KpiMeasureCatalogue = {
  periods: ["month"],
  roles: ROLES,
  measures: [
    { code: "brand_rows", unit: "mixed", singleton: true, filters: ["brand_ids", "category_codes", "sku_ids"], label_en: "Brand rows", label_bn: "ব্র্যান্ড", categories: ["cigarette"] },
    { code: "category_volume", unit: "base_qty", singleton: true, filters: ["brand_ids", "sku_ids"], label_en: "Category volume", label_bn: "ক্যাটাগরি", categories: ["bidi", "lighter", "match"] },
    { code: "memo_total", unit: "memos", singleton: true, filters: ["brand_ids"], label_en: "Memo total", label_bn: "মেমো", categories: [] },
  ],
};
const filled = (over: Partial<ReturnType<typeof emptyDraft>> = {}) => ({ ...emptyDraft("2026-12-03", ROLES), labelEn: "Memo", labelBn: "মেমো", key: "memo_kpi", reason: "Owner asked for it in the review", ...over });

describe("kpi registry draft", () => {
  it("offers the month after today, across the year end", () => {
    expect(nextMonth("2026-12-03")).toBe("2027-01");
    expect(nextMonth("2026-03-31")).toBe("2026-04");
  });

  it("parses id lists: commas, spaces, duplicates and junk", () => {
    expect(parseIds("", 5)).toEqual([]);
    expect(parseIds("3, 7  9;11", 5)).toEqual([3, 7, 9, 11]);
    expect(parseIds("3,3", 5)).toBeNull();
    expect(parseIds("3,x", 5)).toBeNull();
    expect(parseIds("0", 5)).toBeNull();
    expect(parseIds("1,2,3", 2)).toBeNull();
  });

  it("builds the body from the measure's own unit and only the filters it supports", () => {
    const r = kpiBody(filled({ measure: "memo_total", brandIds: "4, 9", skuIds: "77" }), catalogue, "u-1", true);
    expect(r.ok).toBe(true);
    if (r.ok) {
      expect(r.body).toMatchObject({ measure: "memo_total", unit: "memos", period: "month", effective_month: "2027-01", filters: { brand_ids: [4, 9] }, request_uuid: "u-1", active: true, display_order: 0 });
      expect(r.body.filters.sku_ids).toBeUndefined(); // memo_total has no SKU filter, the typed ids are dropped, not sent
      expect(r.body.roles).toEqual(ROLES);
    }
  });

  it("refuses what the API would: key, labels, category row without a category, no role, bad order, short reason", () => {
    const err = (d: ReturnType<typeof filled>, keyRequired = true) => {
      const r = kpiBody(d, catalogue, "u", keyRequired);
      return r.ok ? null : r.error;
    };
    expect(err(filled({ key: "Bad Key" }))).toBe("key");
    expect(err(filled({ key: "Bad Key" }), false)).toBeNull(); // a revise does not retype the key
    expect(err(filled({ labelBn: " " }))).toBe("labels");
    expect(err(filled({ labelEn: "x".repeat(81) }))).toBe("labels");
    expect(err(filled({ measure: "category_volume", categories: [] }))).toBe("category");
    expect(err(filled({ measure: "category_volume", categories: ["bidi", "match"] }))).toBe("category");
    expect(err(filled({ measure: "category_volume", categories: ["cigarette"] }))).toBe("category");
    expect(err(filled({ measure: "category_volume", categories: ["match"] }))).toBeNull();
    expect(err(filled({ measure: "nope" }))).toBe("measure");
    expect(err(filled({ roles: [] }))).toBe("roles");
    expect(err(filled({ displayOrder: "-1" }))).toBe("order");
    expect(err(filled({ displayOrder: "10000" }))).toBe("order");
    expect(err(filled({ effectiveMonth: "2027-13" }))).toBe("month");
    expect(err(filled({ reason: "too short" }))).toBe("reason");
    expect(err(filled({ brandIds: "a" }))).toBe("ids");
  });

  it("starts a revise from the version read, with the next month and an empty reason", () => {
    const v: KpiDefVersion = {
      key: "blm_bidi", version: 3, effective_from: "2026-11-01", label_en: "Bidi", label_bn: "বিড়ি", measure: "category_volume", unit: "base_qty",
      filters: { category_codes: ["bidi"], brand_ids: [5] }, period: "month", roles: ["SR", "TSO"], display_order: 1, active: false,
    };
    expect(draftOf(v, "2026-12-03")).toMatchObject({ key: "blm_bidi", brandIds: "5", categories: ["bidi"], roles: ["SR", "TSO"], displayOrder: "1", active: false, effectiveMonth: "2027-01", reason: "" });
  });
});

describe("kpi registry op and strings", () => {
  it("is a PUT with If-Match from zero and the reason in change_reason, for the portal admins only", () => {
    expect(OPS["kpi.def.put"]).toMatchObject({ method: "PUT", ifMatch: true, ifMatchFromZero: true, reason: "change_reason" });
    expect(fillPath(OPS["kpi.def.put"].path, { key: "volume_total" })).toBe("/v1/admin/kpi-defs/volume_total");
    expect(canOp("kpi.def.put", "ADMIN")).toBe(true);
    expect(canOp("kpi.def.put", "SUPERADMIN")).toBe(true);
    expect(canOp("kpi.def.put", "NATIONAL")).toBe(false);
    expect(canOp("kpi.def.put", "TSO")).toBe(false);
  });

  it("has English and Bangla for the title, the approval subject and the long error", () => {
    for (const k of ["kreg.title", "appr.subject.kpi_def_commit", "kreg.err.measure_in_use", "menu.admin.kpi_registry"] as const) {
      expect(t("en", k)).not.toBe(t("bn", k));
      expect(t("bn", k).length).toBeGreaterThan(0);
    }
  });
});
