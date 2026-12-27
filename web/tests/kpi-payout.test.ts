// SR KPI payout (lane kpi-payout, contract 1.65.0): the digit-only number helpers, the plan and copy shape rules, the lane's strings, the
// module map, and the mock's rule, roles and reach, which the pages and the e2e run against.
import { describe, expect, it } from "vitest";
import type { Problem, ProblemCode, Role, ScopeSummary } from "@/contract/types";
import { blankPlan, bpText, copyRules, deepestArea, defaultPlanName, kpiTakaToMtk, milliText, percentToBp, planRules, runRules, shiftMonth, type KpiEngineRules, type KpiPayoutReport, type KpiPlan, type KpiPlanWrite } from "@/lib/admin/kpi-plans";
import { moduleOfApiPath, moduleOfPage } from "@/lib/admin/modules";
import { tk, tkBn, tkEn } from "@/lib/i18n/messages-kpi-payout";
import { freshKpiPayoutStore, handleKpiPayout, KPI_MOCK_MONTH, mockPayout, type KpiPayoutCtx, type KpiPayoutStore } from "../mock/kpi-payout";

const national: ScopeSummary = { scope_version: 1, nodes: [{ type: "national", id: 0, code: null, name: "National" }] };
const banani: ScopeSummary = { scope_version: 7, nodes: [{ type: "territory", id: 6, code: "T-334", name: "Banani" }] };

async function call(store: KpiPayoutStore, user: { username: string; role: Role; scope?: ScopeSummary }, method: string, target: string, body?: unknown, ifMatch?: string) {
  const url = new URL(`http://mock${target}`);
  let out: { status: number; body: unknown; headers?: Record<string, string> } | null = null;
  const x: KpiPayoutCtx = {
    store, user: { id: 1, username: user.username, role: user.role, scope: user.scope ?? national }, method, path: url.pathname, url, body: async () => body, ifMatch,
    send: (status, b, headers) => void (out = { status, body: b, headers }),
    raw: (status, _type, b, headers) => void (out = { status, body: b, headers }),
    problem: (status: number, code: ProblemCode, extra?: Partial<Problem>) => ({ type: "about:blank", title: code, status, code, request_id: "r", retryable: false, ...extra }) as Problem,
  };
  const handled = await handleKpiPayout(x);
  return { handled, ...(out ?? { status: 0, body: null }) } as { handled: boolean; status: number; body: unknown; headers?: Record<string, string> };
}
const owner = { username: "msuper1", role: "SUPERADMIN" as Role };

const write = (p: KpiPlan, over: Partial<KpiPlanWrite> = {}): KpiPlanWrite => ({
  name: p.name, status: p.status, projection_basis: p.projection_basis, include_today: p.include_today, threshold_bp: p.threshold_bp, cap_bp: p.cap_bp, brand_visible: p.brand_visible,
  change_reason: "A change made by the test", components: p.components, amounts: p.amounts, ...over,
});

describe("number helpers", () => {
  it("print basis points and thousandths by digits and read percent and taka text without floating point", () => {
    expect(bpText(8000)).toBe("80.00");
    expect(bpText(10036)).toBe("100.36");
    expect(bpText(5)).toBe("0.05");
    expect(bpText(null)).toBe("");
    expect(milliText(13_360_000)).toBe("13360.000");
    expect(milliText(7)).toBe("0.007");
    expect(percentToBp("80")).toBe(8000);
    expect(percentToBp("120.5")).toBe(12050);
    expect(percentToBp("২০০")).toBe(20000);
    expect(percentToBp("80.123")).toBeNull();
    expect(percentToBp("-5")).toBeNull();
    expect(kpiTakaToMtk("1,150")).toBe(1_150_000);
    expect(kpiTakaToMtk("501.79")).toBe(501_790);
    expect(kpiTakaToMtk("1.005")).toBeNull();
    expect(kpiTakaToMtk("-1")).toBeNull();
  });

  it("name and step a KPI month", () => {
    expect(defaultPlanName("2026-11")).toBe("SR KPI November 2026");
    expect(shiftMonth("2026-12", 1)).toBe("2027-01");
    expect(shiftMonth("2027-01", -1)).toBe("2026-12");
    expect(blankPlan("2027-02")).toMatchObject({ version: 0, status: "draft", threshold_bp: 8000, cap_bp: 12000, include_today: false, projection_basis: "calendar_days" });
  });
});

describe("planRules and copyRules", () => {
  const seeded = freshKpiPayoutStore().plans.get(KPI_MOCK_MONTH)!;
  it("accept the seeded plan", () => {
    expect(planRules(write(seeded))).toEqual([]);
  });
  it("name every refused value", () => {
    const codes = (over: Partial<KpiPlanWrite>) => planRules(write(seeded, over)).map((e) => `${e.pointer}:${e.code}`);
    expect(codes({ threshold_bp: 13000 })).toContain("/threshold_bp:above_cap");
    expect(codes({ change_reason: "short" })).toContain("/change_reason:too_short");
    expect(codes({ amounts: [{ component_key: "cpr", scope_type: "default", scope_id: 0, amount_mtk: 1005, target_value: null }] })).toContain("/amounts/0/amount_mtk:more_than_two_decimals");
    expect(codes({ amounts: [{ component_key: "nothing", scope_type: "default", scope_id: 0, amount_mtk: 10, target_value: null }] })).toContain("/amounts/0/component_key:unknown_component");
    expect(codes({ amounts: [{ component_key: "cpr", scope_type: "zone", scope_id: 0, amount_mtk: 10, target_value: null }] })).toContain("/amounts/0/scope_id:invalid_value");
    expect(codes({ amounts: [{ component_key: "cpr", scope_type: "default", scope_id: 0, amount_mtk: null, target_value: null }] })).toContain("/amounts/0:empty_row");
    expect(codes({ amounts: [seeded.amounts[0]!, seeded.amounts[0]!] })).toContain("/amounts/1:duplicate_row");
    expect(codes({ components: [{ ...seeded.components[0]!, measure: "cpr" }], amounts: [] })).toContain("/components/0/measure:wrong_section");
    expect(codes({ components: [{ ...seeded.components[0]!, brand_id: null }], amounts: [] })).toContain("/components/0/brand_id:required");
    expect(codes({ components: [seeded.components[0]!, { ...seeded.components[0]! }], amounts: [] })).toContain("/components/1/key:duplicate_key");
    expect(codes({ components: seeded.components.map((c) => ({ ...c, active: false })) })).toContain("/components:nothing_to_pay");
  });
  it("judge a copy request", () => {
    expect(copyRules("2026-12", { from_month: "2026-11", multiplier_bp: 20000, change_reason: "The amounts are doubled" })).toEqual([]);
    expect(copyRules("2026-11", { from_month: "2026-11", multiplier_bp: 0, change_reason: "x" }).map((e) => e.code)).toEqual(["same_month", "invalid_value", "too_short"]);
  });
});

describe("strings and module map", () => {
  it("have both languages for every key and never say configurator", () => {
    for (const k of Object.keys(tkEn) as (keyof typeof tkEn)[]) {
      expect(tkEn[k].trim()).not.toBe("");
      expect(tkBn[k].trim()).not.toBe("");
      expect(`${k} ${tkEn[k]} ${tkBn[k]}`.toLowerCase()).not.toContain("configurator");
    }
    expect(tk("en", "kp.edit.title", { month: "2026-11" })).toBe("KPI plan of 2026-11");
    expect(tk("en", "kr.excel")).toBe("Get Excel");
    expect(tk("en", "kr.month")).toBe("KPI Month List");
  });
  it("puts the plan under module kpi and the report under reports", () => {
    expect(moduleOfApiPath("/v1/admin/kpi-plans")).toBe("kpi");
    expect(moduleOfApiPath("/v1/admin/kpi-plans/2026-11/copy")).toBe("kpi");
    expect(moduleOfPage("/admin/kpi-plans/2026-11")).toBe("kpi");
    expect(moduleOfPage("/admin/kpi-payout")).toBe("reports");
  });
});

describe("the mock rule", () => {
  it("reproduces the golden figures of the shared rule (30-day month, 15 counted days)", () => {
    // 500 x 227,340 / 226,530 = 501.79 from the unrounded ratio
    expect(mockPayout(226_530, 113_670, 500_000, 8000, 12000, true, "effective")).toMatchObject({ projection_milli: 227_340_000, raw_bp: 10036, printed_bp: 10036, earned_mtk: 501_790, status: "earning" });
    // 66.80 % is below the threshold: nothing, and the effective display prints 0
    expect(mockPayout(20_000, 6_680, 1_150_000, 8000, 12000, true, "effective")).toMatchObject({ raw_bp: 6680, printed_bp: 0, earned_mtk: 0, status: "below_threshold" });
    // 134.51 % is capped at 120 %; the raw display prints the real percentage
    expect(mockPayout(226, 152, 1_100_000, 8000, 12000, true, "raw")).toMatchObject({ raw_bp: 13451, printed_bp: 13451, earned_mtk: 1_320_000, status: "capped" });
    // the CPR is not projected: 92.31 % of 90 %
    expect(mockPayout(9_000, 9_231, 600_000, 8000, 12000, false, "raw")).toMatchObject({ projection_milli: null, printed_bp: 10257, earned_mtk: 615_400 });
    expect(mockPayout(0, 5, 600_000, 8000, 12000, true, "raw")).toMatchObject({ earned_mtk: 0, status: "no_target" });
  });
});

describe("the mock endpoints", () => {
  it("let only a kpi module holder read and write the plan, with If-Match and an audit row", async () => {
    const store = freshKpiPayoutStore();
    expect((await call(store, { username: "mgrant1", role: "ADMIN" }, "GET", "/v1/admin/kpi-plans")).status).toBe(403);
    expect((await call(store, { username: "mtso1", role: "TSO" }, "GET", `/v1/admin/kpi-plans/${KPI_MOCK_MONTH}`)).status).toBe(403);
    const list = await call(store, owner, "GET", "/v1/admin/kpi-plans");
    expect((list.body as { items: { month: string; default_total_mtk: number }[] }).items).toMatchObject([{ month: KPI_MOCK_MONTH, default_total_mtk: 2_500_000 }]);
    const plan = (await call(store, owner, "GET", `/v1/admin/kpi-plans/${KPI_MOCK_MONTH}`)).body as KpiPlan;
    expect((await call(store, owner, "PUT", `/v1/admin/kpi-plans/${KPI_MOCK_MONTH}`, write(plan), '"9"')).status).toBe(412);
    expect((await call(store, owner, "PUT", `/v1/admin/kpi-plans/${KPI_MOCK_MONTH}`, write(plan, { threshold_bp: 13000 }), '"1"')).status).toBe(400);
    const saved = await call(store, owner, "PUT", `/v1/admin/kpi-plans/${KPI_MOCK_MONTH}`, write(plan, { threshold_bp: 7500 }), '"1"');
    expect(saved.status).toBe(200);
    expect(saved.body).toMatchObject({ version: 2, threshold_bp: 7500 });
    expect(store.audit).toMatchObject([{ action: "update", month: KPI_MOCK_MONTH }]);
    expect((await call(store, owner, "PUT", "/v1/admin/kpi-plans/2027-03", write(plan, { status: "draft" }), '"0"')).body).toMatchObject({ version: 1, month: "2027-03" });
  });

  it("copy a month with a multiplier as a draft, once", async () => {
    const store = freshKpiPayoutStore();
    const body = { from_month: KPI_MOCK_MONTH, multiplier_bp: 20000, change_reason: "The amounts are doubled from this month" };
    const copy = await call(store, owner, "POST", "/v1/admin/kpi-plans/2026-12/copy", body);
    expect(copy.status).toBe(200);
    const plan = copy.body as KpiPlan;
    expect(plan).toMatchObject({ status: "draft", copied_from: KPI_MOCK_MONTH, multiplier_bp: 20000, name: "SR KPI December 2026" });
    expect(plan.amounts.map((a) => a.amount_mtk)).toEqual([1_000_000, 2_200_000, 600_000, 1_200_000]);
    expect(plan.amounts[2]!.target_value).toBe(1_000);
    expect((await call(store, owner, "POST", "/v1/admin/kpi-plans/2026-12/copy", body)).status).toBe(409);
    expect((await call(store, owner, "POST", "/v1/admin/kpi-plans/2027-01/copy", { ...body, from_month: "2025-01" })).status).toBe(404);
    // a draft is not in the KPI Month List
    expect(((await call(store, { username: "mnat", role: "NATIONAL" }, "GET", "/v1/dashboards/kpi-payout/months")).body as { items: unknown[] }).items).toHaveLength(1);
  });

  it("report by reach, refuse a node outside it and a BRAND user unless the plan opens the month", async () => {
    const store = freshKpiPayoutStore();
    const q = `/v1/dashboards/kpi-payout?month=${KPI_MOCK_MONTH}`;
    const all = (await call(store, { username: "mnat", role: "NATIONAL" }, "GET", q)).body as KpiPayoutReport;
    expect(all.rows.map((r) => r.username)).toEqual(["kpisr1", "kpisr2", "kpisr3"]);
    expect(all.file_name).toBe("KPI Report List(SR KPI November 2026).xlsx");
    const one = all.rows[0]!;
    expect(one.components.map((c) => c.earned_mtk)).toEqual([501_790, 1_320_000, 360_000, 615_400]);
    expect(one.total_earned_mtk).toBe(2_797_190);
    expect(one.total_amount_mtk).toBe(2_500_000);
    const tso = (await call(store, { username: "mtso1", role: "TSO", scope: banani }, "GET", q)).body as KpiPayoutReport;
    expect(tso.rows.map((r) => r.username)).toEqual(["kpisr1", "kpisr2"]);
    expect((await call(store, { username: "mtso1", role: "TSO", scope: banani }, "GET", `${q}&area_level=territory&area_id=99`)).status).toBe(403);
    expect((await call(store, { username: "mtso1", role: "TSO", scope: banani }, "GET", `/v1/dashboards/kpi-payout/xlsx?month=${KPI_MOCK_MONTH}&area_level=territory&area_id=99`)).status).toBe(403);
    expect((await call(store, { username: "sr1", role: "SR" }, "GET", q)).status).toBe(403);
    expect((await call(store, { username: "mbrand", role: "BRAND" }, "GET", q)).status).toBe(403);
    expect(((await call(store, { username: "mbrand", role: "BRAND" }, "GET", "/v1/dashboards/kpi-payout/months")).body as { items: unknown[] }).items).toHaveLength(0);
    store.plans.get(KPI_MOCK_MONTH)!.brand_visible = true;
    expect((await call(store, { username: "mbrand", role: "BRAND" }, "GET", q)).status).toBe(200);
    expect((await call(store, { username: "mnat", role: "NATIONAL" }, "GET", "/v1/dashboards/kpi-payout?month=2031-01")).status).toBe(404);
    const book = await call(store, { username: "mnat", role: "NATIONAL" }, "GET", `/v1/dashboards/kpi-payout/xlsx?month=${KPI_MOCK_MONTH}`);
    expect(book.status).toBe(200);
    expect(book.headers?.["Content-Disposition"]).toBe('attachment; filename="KPI Report List(SR KPI November 2026).xlsx"');
  });
});

describe("the engine rules, the run request and the area of the report (contract 1.74.0)", () => {
  const plan = freshKpiPayoutStore().plans.get(KPI_MOCK_MONTH)!;
  const rules: KpiEngineRules = { working_days: 26, leading_pair: null, leading_halve_below: 500_000, kept_pair: null, memo_pair: null, min_sales: [{ component_key: "sales_maxim", min_sales: 30_000 }], cpr: { floor_bp: 5000, raise_bp: 1000, keep_above_bp: 8000, cap_bp: 9000 } };
  const codes = (r: unknown) => planRules({ ...write(plan), rules: r as KpiEngineRules }).map((e) => `${e.pointer} ${e.code}`);
  it("judge the rules against the lines of the plan", () => {
    expect(codes(rules)).toEqual([]);
    expect(codes(null)).toEqual([]);
    expect(codes({ ...rules, working_days: 32 })).toEqual(["/rules/working_days invalid_value"]);
    expect(codes({ ...rules, leading_pair: ["sales_maxim", "memo_maxim"] })).toEqual(["/rules/leading_pair invalid_value"]);
    expect(codes({ ...rules, min_sales: [{ component_key: "bidi", min_sales: 1 }] })).toEqual(["/rules/min_sales/0/component_key unknown_component"]);
    expect(codes({ ...rules, cpr: { ...rules.cpr, floor_bp: 9500 } })).toEqual(["/rules/cpr/floor_bp above_cap"]);
  });
  it("want a uuid and a reason for a run", () => {
    expect(runRules({ request_uuid: "0b6f0f4e-6c38-4d2a-9f0e-2f6c1a3b5d7e", reason: "Targets were changed" })).toEqual([]);
    expect(runRules({ request_uuid: "x", reason: "short" }).map((e) => e.pointer)).toEqual(["/request_uuid", "/reason"]);
  });
  it("take the deepest chosen level and refuse an id that is none", () => {
    const of = (q: string) => deepestArea((k) => new URLSearchParams(q).get(k));
    expect(of("")).toBeNull();
    expect(of("wing=1&division=2,3")).toEqual({ level: "division", ids: "2,3" });
    expect(of("territory=6&house=4&zone=")).toEqual({ level: "house", ids: "4" });
    expect(of("zone=1,x")).toBeUndefined();
  });
  it("prepare again as a new version, once per request id", async () => {
    const store = freshKpiPayoutStore();
    const body = { request_uuid: "0b6f0f4e-6c38-4d2a-9f0e-2f6c1a3b5d7e", reason: "Targets were changed" };
    for (let i = 0; i < 2; i++) expect((await call(store, owner, "POST", "/v1/admin/kpi-plans/2026-11/runs", body)).status).toBe(202);
    const runs = (await call(store, owner, "GET", "/v1/admin/kpi-plans/2026-11/runs")).body as { preparations: { version: number; current: boolean }[]; requests: unknown[] };
    expect(runs.requests).toHaveLength(1);
    expect(runs.preparations.map((p) => [p.version, p.current])).toEqual([[2, true], [1, false]]);
  });
  it("show the lines of an SR inside the reach only", async () => {
    const store = freshKpiPayoutStore();
    const tso = { username: "mtso1", role: "TSO" as Role, scope: banani };
    expect((await call(store, tso, "GET", "/v1/dashboards/kpi-payout/srs/9001?month=2026-11")).status).toBe(200);
    expect((await call(store, tso, "GET", "/v1/dashboards/kpi-payout/srs/9003?month=2026-11")).status).toBe(404);
  });
});
