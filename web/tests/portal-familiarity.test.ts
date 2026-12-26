// Lane portal-familiarity: the pure rules behind the vendor-familiar portal (geography cascade, default dates, owner landing,
// file names, target grid and approval words). Dates here are working days; Friday is the weekly day off and is only ever
// reached by counting weekdays, never written down.
import { describe, expect, it } from "vitest";
import { defaultWorkDate } from "@/lib/dates";
import { en } from "@/lib/i18n/messages-en";
import { bn } from "@/lib/i18n/messages-bn";
import { pfBn, pfEn } from "@/lib/i18n/messages-portal";
import { ownerLanding } from "@/lib/menu/landing";
import { reportBySlug } from "@/lib/reports/catalog";
import { excelFileName } from "@/lib/reports/file-name";
import { cascade, type GeoTree } from "@/lib/reports/geo-cascade";
import { bindGeo, boundGeo, buildReportQuery, geoFromParams } from "@/lib/reports/query";
import type { ScopeSummary } from "@/contract/types";

const tree: GeoTree = {
  wing: [{ id: 1, name: "W1", parent: null }, { id: 2, name: "W2", parent: null }],
  division: [{ id: 11, name: "D11", parent: 1 }, { id: 12, name: "D12", parent: 1 }, { id: 21, name: "D21", parent: 2 }],
  territory: [{ id: 111, name: "T111", parent: 11 }, { id: 121, name: "T121", parent: 12 }, { id: 211, name: "T211", parent: 21 }],
  house: [{ id: 5, name: "H5", parent: 111 }, { id: 6, name: "H6", parent: 111 }, { id: 7, name: "H7", parent: 211 }],
  zone: [{ id: 1001, name: "Z1", parent: 111, house: 5 }, { id: 1002, name: "Z2", parent: 111, house: 6 }, { id: 1003, name: "Z3", parent: 121, house: null }, { id: 2001, name: "Z4", parent: 211, house: 7 }],
};
const ids = (o: { id: number }[]) => o.map((x) => x.id);

describe("the geography filter cascades Wing, Division, Territory, House, Zone", () => {
  it("lists everything when nothing is chosen", () => {
    const c = cascade(tree, {});
    expect(ids(c.options.zone)).toEqual([1001, 1002, 1003, 2001]);
    expect(c.selection).toEqual({ wing: [], division: [], territory: [], house: [], zone: [] });
  });
  it("a wing narrows every level under it", () => {
    const c = cascade(tree, { wing: [1] });
    expect(ids(c.options.division)).toEqual([11, 12]);
    expect(ids(c.options.territory)).toEqual([111, 121]);
    expect(ids(c.options.house)).toEqual([5, 6]);
    expect(ids(c.options.zone)).toEqual([1001, 1002, 1003]);
  });
  it("a house narrows the zones to the ones it serves", () => {
    expect(ids(cascade(tree, { territory: [111], house: [6] }).options.zone)).toEqual([1002]);
    expect(ids(cascade(tree, { house: [5, 7] }).options.zone)).toEqual([1001, 2001]);
  });
  it("drops a choice that no longer lies under the choices above it", () => {
    const c = cascade(tree, { wing: [2], division: [11], territory: [111], house: [5], zone: [1001] });
    expect(c.selection).toEqual({ wing: [2], division: [], territory: [], house: [], zone: [] });
    expect(ids(c.options.zone)).toEqual([2001]);
  });
  it("several choices at one level add up", () => {
    expect(ids(cascade(tree, { division: [11, 21] }).options.territory)).toEqual([111, 211]);
  });
  it("a caller whose reach starts below the wing still gets his levels (no wing node in reach)", () => {
    const own: GeoTree = { wing: [], division: [], territory: [tree.territory[0]!], house: tree.house.slice(0, 2), zone: tree.zone.slice(0, 2) };
    const c = cascade(own, { house: [5] });
    expect(ids(c.options.territory)).toEqual([111]);
    expect(ids(c.options.zone)).toEqual([1001]);
  });
});

describe("House in the report query", () => {
  const national: ScopeSummary = { nodes: [{ type: "national", id: 0, name: "National" }] } as unknown as ScopeSummary;
  const oneZone: ScopeSummary = { nodes: [{ type: "zone", id: 1001, name: "Z1" }] } as unknown as ScopeSummary;
  const territory: ScopeSummary = { nodes: [{ type: "territory", id: 111, name: "T111" }] } as unknown as ScopeSummary;
  it("is read from the address as a comma list and sent to the report", () => {
    expect(geoFromParams({ house: "5,6", zone: "1001" })).toEqual({ house: [5, 6], zone: [1001] });
    expect(boundGeo(national, { house: [5, 6] })).toEqual({ house: [5, 6] });
    const report = reportBySlug("route-std")!;
    expect(buildReportQuery(report, { house: "5", wing: "1,2" }, national, "json", "2026-10-04").geo).toEqual({ wing: [1, 2], house: [5] });
  });
  it("a territory user may choose a house; a user bound to one zone has nothing to choose", () => {
    expect(bindGeo(territory).locked).toEqual(["wing", "division", "territory"]);
    expect(boundGeo(territory, { wing: [9], house: [5] })).toEqual({ house: [5] });
    expect(boundGeo(oneZone, { house: [5] })).toBeUndefined();
  });
});

describe("the date a dashboard opens on", () => {
  const day = (ymd: string, n: number) => new Date(Date.parse(`${ymd}T00:00:00Z`) + n * 86_400_000).toISOString().slice(0, 10);
  const sunday = "2026-10-04";
  it("is today on a working day and the Thursday before on the weekly day off", () => {
    for (let i = 0; i < 14; i++) {
      const d = day(sunday, i);
      const weekday = new Date(`${d}T00:00:00Z`).getUTCDay();
      expect(defaultWorkDate(d), d).toBe(weekday === 5 ? day(d, -1) : d);
    }
  });
  it("leaves a value that is no date alone", () => {
    expect(defaultWorkDate("not-a-date")).toBe("not-a-date");
  });
});

describe("where a portal owner lands", () => {
  it("the Target owner opens the Target Approve List, the KPI owner the KPI plans, the Promotion owner the promotions", () => {
    expect(ownerLanding("ADMIN", { targets: "w", approvals: "w" })).toBe("/admin/territory-targets/approve");
    expect(ownerLanding("ADMIN", { kpi: "w" })).toBe("/admin/kpi-plans");
    expect(ownerLanding("ADMIN", { discounts: "w" })).toBe("/admin/discounts");
  });
  it("an owner of another module opens the first page of his own menu, never the dashboard", () => {
    const own = ownerLanding("ADMIN", { users: "w" });
    expect(own).not.toBeNull();
    expect(own).not.toBe("/");
  });
  it("an ADMIN with the reports grant, an ADMIN without a module claim and every other role keep the dashboard", () => {
    expect(ownerLanding("ADMIN", { reports: "r", targets: "w" })).toBeNull();
    expect(ownerLanding("ADMIN", null)).toBeNull();
    expect(ownerLanding("SUPERADMIN", null)).toBeNull();
    expect(ownerLanding("TSO", null)).toBeNull();
  });
  it("an ADMIN with no module at all is sent to a page that needs no grant, not left on the banner", () => {
    expect(ownerLanding("ADMIN", {})).not.toBe("/");
    expect(ownerLanding("ADMIN", {})).not.toBeNull();
  });
});

describe("the name of a downloaded workbook", () => {
  const q = (period: Record<string, string>) => ({ period, output: { format: "xlsx", page: 1, page_size: 500 } }) as Parameters<typeof excelFileName>[1];
  it("is the report name and its period", () => {
    const r = reportBySlug("route-std")!;
    expect(excelFileName(r, q({ from: "2026-12-01", to: "2026-12-03" }), "2026-12-05")).toBe(`${en[r.titleKey]} (2026-12-01 - 2026-12-03).xlsx`);
    expect(excelFileName(r, q({ date: "2026-12-03" }), "2026-12-05")).toBe(`${en[r.titleKey]} (2026-12-03).xlsx`);
  });
  it("follows the current portal where it has its own form", () => {
    expect(excelFileName(reportBySlug("online-offline-sales")!, q({ from: "2026-12-01", to: "2026-12-03" }), "2026-12-05")).toBe("Online Offline Sales Report (2026-12-01 to 2026-12-03).xlsx");
    expect(excelFileName(reportBySlug("geo-progression")!, q({ from: "2026-12-01", to: "2026-12-03" }), "2026-12-05")).toBe("Geo Fencing Progression Report 2026-12-01 - 2026-12-03.xlsx");
    expect(excelFileName(reportBySlug("sr-air-summary")!, q({ from: "2026-12-01", to: "2026-12-03" }), "2026-12-05", true)).toBe("SR Efficiency Report from (2026-12-01-2026-12-03).xlsx");
  });
  it("holds only characters a file name and a response header may carry", () => {
    for (const slug of ["retailers", "cpr-bsr", "by-outlet", "promotion", "gigo"]) {
      const name = excelFileName(reportBySlug(slug)!, q({ from: "2026-12-01", to: "2026-12-03" }), "2026-12-05");
      expect(name, slug).toMatch(/^[\x20-\x7E]+\.xlsx$/);
      expect(name, slug).not.toMatch(/["\\/:*?<>|]/);
    }
  });
});

describe("the lane's strings", () => {
  it("exist in both languages with the same placeholders, Bangla in Bangla script", () => {
    for (const k of Object.keys(pfEn) as (keyof typeof pfEn)[]) {
      expect(en[k], k).toBe(pfEn[k]);
      expect(bn[k], k).toBe(pfBn[k]);
      expect(pfBn[k], k).toMatch(/[ঀ-৿]/);
      expect((pfBn[k].match(/\{\w+\}/g) ?? []).sort(), k).toEqual((pfEn[k].match(/\{\w+\}/g) ?? []).sort());
    }
  });
});
