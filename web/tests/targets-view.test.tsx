// Target versus achievement page (lane portal-target-kpi): the URL query, the drill choices, and the table's use of the server's integers.
import { describe, expect, it } from "vitest";
import { renderToStaticMarkup } from "react-dom/server";
import { dec3, drillChoices, parseTargetQuery, targetHref } from "@/lib/targets/view";
import { TargetTable } from "@/components/targets/target-table";
import { menuFor } from "@/lib/menu/menu";
import { moduleOfPage } from "@/lib/admin/modules";
import type { TargetAchievement } from "@/lib/targets/server";

const opt = (id: number, name: string, parent: number | null) => ({ id, name, parent });
const F = {
  wings: [opt(1, "Dhaka", null), opt(2, "Chattogram", null)],
  divisions: [opt(1, "Dhaka North", 1), opt(3, "Chattogram North", 2)],
  territories: [opt(1, "T1", 1), opt(5, "T5", 3)],
  zones: [opt(1, "Z1", 1), opt(2, "Z2", 1), opt(9, "Z9", 5)],
};

describe("target query", () => {
  it("falls back to the caller's top node for anything malformed", () => {
    expect(parseTargetQuery({}, "2026-11")).toEqual({ month: "2026-11", level: null, nodeId: null });
    expect(parseTargetQuery({ month: "2026-13", level: "house", node_id: "x" }, "2026-11")).toEqual({ month: "2026-11", level: null, nodeId: null });
    expect(parseTargetQuery({ level: "wing" }, "2026-11").level).toBeNull(); // a level without a node id
    expect(parseTargetQuery({ level: "national", node_id: "3" }, "2026-11").nodeId).toBeNull();
  });
  it("keeps a valid month, level and node", () => {
    expect(parseTargetQuery({ month: "2026-10", level: "territory", node_id: "5" }, "2026-11")).toEqual({ month: "2026-10", level: "territory", nodeId: 5 });
  });
  it("links carry only the level and node id, never a list of scope ids", () => {
    expect(targetHref("2026-11", "zone", 9)).toBe("/targets?month=2026-11&level=zone&node_id=9");
    expect(targetHref("2026-11", null, null)).toBe("/targets?month=2026-11");
  });
});

describe("drill choices", () => {
  it("lists the next level below the node, from the options the server already limited", () => {
    expect(drillChoices(F, { type: "national", id: 0 }).map((c) => c.name)).toEqual(["Dhaka", "Chattogram"]);
    expect(drillChoices(F, { type: "wing", id: 1 })).toEqual([{ level: "division", id: 1, name: "Dhaka North" }]);
    expect(drillChoices(F, { type: "division", id: 3 }).map((c) => c.id)).toEqual([5]);
    expect(drillChoices(F, { type: "territory", id: 1 }).map((c) => c.id)).toEqual([1, 2]);
    expect(drillChoices(F, { type: "zone", id: 1 })).toEqual([]);
  });
});

describe("decimal text", () => {
  it("reads Decimal3 only", () => {
    expect(dec3("12.345")).toBe(12.345);
    expect(dec3("1e3")).toBeNull();
    expect(dec3(undefined)).toBeNull();
  });
});

const row = (over: Partial<TargetAchievement["rows"][number]> = {}): TargetAchievement["rows"][number] => ({
  product_level: "category", product_id: 1, name: "Cigarette", unit: "stick", category_code: "cigarette",
  target_qty: "40000.000", achieved_qty: "25000.000", tilldate_target_qty: "18000.000", remaining_qty: "15000.000",
  target_qty_base: 40000, achieved_qty_base: 25000, tilldate_target_qty_base: 18000, remaining_qty_base: 15000, remaining_tilldate_qty_base: 0,
  achievement_pct_bp: 6250, tilldate_achievement_pct_bp: 13889,
  report_unit: "pack", target_qty_report: "2000.000", achieved_qty_report: "1250.000", tilldate_target_qty_report: "900.000", remaining_qty_report: "750.000",
  ...over,
} as TargetAchievement["rows"][number]);

describe("TargetTable", () => {
  it("prints the field unit first, the base units below, and the server's basis points", () => {
    const html = renderToStaticMarkup(<TargetTable locale="en" rows={[row()]} />);
    expect(html).toContain("2,000 packets");
    expect(html).toContain("40,000");
    expect(html).toContain("62.5%");
    expect(html).toContain("138.9%"); // uncapped
  });
  it("shows a dash where the server sends null (no target, no working day)", () => {
    const html = renderToStaticMarkup(<TargetTable locale="en" rows={[row({ achievement_pct_bp: null, tilldate_target_qty_base: null, tilldate_achievement_pct_bp: null })]} />);
    expect(html).toContain("—");
    expect(html).not.toContain("NaN");
  });
  it("is empty-safe and speaks Bangla", () => {
    expect(renderToStaticMarkup(<TargetTable locale="bn" rows={[]} />)).toContain("টার্গেট");
    expect(renderToStaticMarkup(<TargetTable locale="bn" rows={[row()]} />)).toContain("প্যাকেট");
  });
});

describe("menu and module", () => {
  it("every portal role the API allows sees the page; an ADMIN needs the reports module (the API's module for /v1/dashboards)", () => {
    const has = (role: Parameters<typeof menuFor>[0]) => menuFor(role).some((s) => s.items.some((i) => i.href === "/targets"));
    for (const r of ["SUPERADMIN", "ADMIN", "NATIONAL", "WM", "DMO", "TSO"] as const) expect(has(r), r).toBe(true);
    // BRAND is refused by the server (TARGET_ROLES: no brand-filtered target read), so the link is not shown; SUPPORT reads sync health only.
    expect(has("BRAND")).toBe(false);
    expect(has("SUPPORT")).toBe(false);
    expect(moduleOfPage("/targets")).toBe("reports");
  });
});
