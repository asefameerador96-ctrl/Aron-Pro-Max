// reports-geo (docs/reports/01, 10, 12; contract 1.42.0): the four geo and call reports in the catalogue, the location levels of the progression report, scope
// and the wide column layout (one block per day) as the mock serves them.
import { describe, expect, it } from "vitest";
import type { ScopeSummary } from "@/contract/types";
import { REPORT_KEYS } from "@/lib/admin/report-keys";
import { WEB_REPORTS, canSeeReport, reportBySlug } from "@/lib/reports/catalog";
import { buildReportQuery } from "@/lib/reports/query";
import { runReportJson } from "@/lib/reports/server";
import { t } from "@/lib/i18n";
import { setupMock } from "./helpers/harness";
import { SEED_DATE } from "../mock/seed";

setupMock();
const KEYS = ["geo-fencing-progression", "by-outlet-geo-capture", "by-outlet-zero-memo-reasoning", "by-outlet-no-internet-memo"] as const;
async function login(u: string, p: string) {
  const b = (await (await fetch(`${process.env.ARON_API_BASE_URL}/v1/auth/login`, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ username: u, password: p, client: "web" }) })).json()) as { access_token: string; scope: ScopeSummary };
  return { at: b.access_token, scope: b.scope };
}
const run = async (key: (typeof KEYS)[number], params: Record<string, string> = {}, who: [string, string] = ["tso334", "tso-pass-1"]) => {
  const u = await login(...who);
  const rep = WEB_REPORTS.find((r) => r.key === key)!;
  const r = await runReportJson(u.at, key, buildReportQuery(rep, { from: SEED_DATE, to: SEED_DATE, ...params }, u.scope, "json", SEED_DATE));
  if (!r.ok) throw new Error(r.problem.code);
  return r.data;
};

describe("catalogue", () => {
  it("lists the four reports under their contract keys, titled in English and Bangla", () => {
    for (const k of KEYS) {
      const rep = WEB_REPORTS.find((r) => r.key === k);
      expect(rep, k).toBeTruthy();
      expect((REPORT_KEYS as readonly string[]).includes(k)).toBe(true);
      expect(t("bn", rep!.titleKey)).not.toBe(t("en", rep!.titleKey));
    }
    expect(WEB_REPORTS.find((r) => r.key === "by-outlet-zero-memo-reasoning")!.slug).toBe("zero-memo-reasoning");
  });
  it("is closed to BRAND (outlet-level call facts cannot be cut by brand) and to SUPPORT, open to the other portal levels", () => {
    for (const k of KEYS) {
      const rep = WEB_REPORTS.find((r) => r.key === k)!;
      expect(canSeeReport(rep, "BRAND"), k).toBe(false);
      expect(canSeeReport(rep, "SUPPORT"), k).toBe(false);
      for (const role of ["TSO", "DMO", "WM", "NATIONAL", "ANALYST", "ADMIN", "SUPERADMIN"] as const) expect(canSeeReport(rep, role), `${k} ${role}`).toBe(true);
    }
  });
  it("offers the progression report two location levels only and keeps any other out of the query", () => {
    const rep = reportBySlug("geo-progression")!;
    expect(rep.locations).toEqual(["route", "territory"]);
    expect(buildReportQuery(rep, { location: "territory" }, null, "json", SEED_DATE).location).toBe("territory");
    expect(buildReportQuery(rep, { location: "wing" }, null, "json", SEED_DATE).location).toBeUndefined();
    // another report keeps the full list
    expect(buildReportQuery(reportBySlug("dss")!, { location: "wing" }, null, "json", SEED_DATE).location).toBe("wing");
  });
});

describe("the reports as the mock serves them", () => {
  it("progression: identifying columns first, then a block per day, then the Total block and the flag; scope follows the token", async () => {
    const d = await run("geo-fencing-progression");
    const keys = d.columns.map((c) => c.key);
    expect(keys.slice(0, 12)).toEqual(["wing_code", "wing", "division_code", "division", "territory_code", "territory", "house_code", "house", "zone_code", "zone", "route_code", "route"]);
    // D-REPORTS-PARITY-07: the default layout `both` (the old daily % beside the scheduled-basis one, the vendor Total block, AMO Visit)
    expect(keys.slice(12, 17)).toEqual(["d20261007_total_outlets", "d20261007_covered_outlets", "d20261007_total_cover_pct", "d20261007_scheduled_outlets", "d20261007_cover_pct"]);
    expect(keys.slice(17)).toEqual(["tot_total_outlets", "tot_any_time", "tot_any_cover_pct", "tot_covered", "amo_visit", "flag"]);
    expect(d.total_rows).toBe(3);
    expect(JSON.stringify(d.rows)).not.toContain("Gulshan");
    expect((await run("geo-fencing-progression", {}, ["tso999", "tso-pass-3"])).rows).toEqual([]);
  });
  it("progression by territory sums its routes and has no route columns", async () => {
    const d = await run("geo-fencing-progression", { location: "territory" });
    expect(d.rows).toHaveLength(1);
    expect(d.columns.map((c) => c.key)).not.toContain("route_code");
    const route = await run("geo-fencing-progression");
    expect(d.rows[0]!.tot_total_outlets).toBe(route.rows.reduce((s, r) => s + Number(r.tot_total_outlets), 0));
  });
  it("by-outlet geo capture: one row per outlet with Capture_Count and Is_Base_Update", async () => {
    const d = await run("by-outlet-geo-capture");
    expect(d.columns.map((c) => c.key).slice(9)).toEqual(["outlet_code", "outlet_name", "capture_count", "is_base_update", "outlet_status"]);
    expect(d.total_rows).toBeGreaterThan(0);
    expect(new Set(d.rows.map((r) => r.is_base_update))).toEqual(new Set(["Yes", "No"]));
    expect(JSON.stringify(d.rows)).not.toContain("Gulshan");
  });
  it("the call reports keep the owner's name out unless the caller may see personal data, and carry a block per day", async () => {
    for (const k of ["by-outlet-zero-memo-reasoning", "by-outlet-no-internet-memo"] as const) {
      const d = await run(k);
      const keys = d.columns.map((c) => c.key);
      expect(keys.slice(0, 10)).toEqual(["wing", "division", "territory_code", "territory", "zone", "route_code", "route", "sr_id", "outlet_code", "outlet_name"]);
      expect(keys).not.toContain("owner_name");
      expect(d.rows.every((r) => !("owner_name" in r))).toBe(true);
    }
    expect((await run("by-outlet-zero-memo-reasoning")).columns.slice(-2).map((c) => c.key)).toEqual(["d20261007_sales_status", "d20261007_reason"]);
    expect((await run("by-outlet-no-internet-memo")).columns.slice(-4).map((c) => c.key)).toEqual(["d20261007_sale_status", "d20261007_internet_speed", "d20261007_data_connection", "d20261007_zero_sale"]);
  });
});
