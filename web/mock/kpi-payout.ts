// Mock of the SR KPI payout (lane kpi-payout, contract 1.65.0): the plan of a KPI month (GET, PUT and copy under /v1/admin/kpi-plans) and
// the KPI Report (/v1/dashboards/kpi-payout, its months and its workbook). The real endpoints are the backend's (KpiPayoutApi.kt); this
// serves one published month and three synthetic SRs with the same rule, role and reach checks so the pages run without it. The rule is
// integer arithmetic on BigInt (milli-taka, basis points). The month is fixed at 15 counted days of 30. Registered with one line in mock/server.ts.
import writeExcelFile from "write-excel-file/node";
import type { Problem, ProblemCode, Role, Schemas, ScopeSummary } from "../src/contract/types";
import { copyRules, defaultPlanName, MONTH_RE, planRules, runRules } from "../src/lib/admin/kpi-plans";

type Plan = Schemas["KpiPlan"];
type Cell = Schemas["KpiPayoutCell"];
type Row = Schemas["KpiPayoutRow"];

export interface KpiPayoutStore {
  plans: Map<string, Plan>;
  audit: { action: string; month: string; by: number; reason: string }[];
  /** "Run preparation again" of the mock month: every request is answered at once with a new version. */
  requests: Schemas["KpiRuns"]["requests"];
}

const component = (key: string, section: Plan["components"][number]["section"], label: string, measure: Plan["components"][number]["measure"], brand: number | null, category: string | null, source: Plan["components"][number]["target_source"], display: "effective" | "raw", order: number): Plan["components"][number] =>
  ({ key, section, label_en: label, label_bn: null, measure, brand_id: brand, category_code: category, target_source: source, threshold_bp: null, cap_bp: null, display, display_order: order, active: true });
const amount = (key: string, mtk: number, target: number | null = null): Plan["amounts"][number] => ({ component_key: key, scope_type: "default", scope_id: 0, amount_mtk: mtk, target_value: target });

export const KPI_MOCK_MONTH = "2026-11";
const seedPlan = (): Plan => ({
  month: KPI_MOCK_MONTH, name: defaultPlanName(KPI_MOCK_MONTH), status: "published", projection_basis: "calendar_days", include_today: false, threshold_bp: 8000, cap_bp: 12000, brand_visible: false,
  copied_from: null, multiplier_bp: null, change_reason: "The seeded month of the mock", version: 1, updated_at: "2026-11-01T04:00:00Z",
  components: [
    component("sales_maxim", "cig_sales", "Maxim", "sales_volume_brand", 1, null, "route_targets", "effective", 1),
    component("memo_maxim", "cig_memo", "Maxim", "memo_count_brand", 1, null, "route_kpi_upload", "raw", 1),
    component("bidi", "blm", "Bidi", "sales_volume_category", null, "bidi", "plan_upload", "effective", 1),
    component("cpr", "cpr", "CPR", "cpr", null, null, "route_kpi_upload", "raw", 1),
  ],
  amounts: [amount("sales_maxim", 500_000), amount("memo_maxim", 1_100_000), amount("bidi", 300_000, 1_000), amount("cpr", 600_000)],
});

export const freshKpiPayoutStore = (): KpiPayoutStore => ({ plans: new Map([[KPI_MOCK_MONTH, seedPlan()]]), audit: [], requests: [] });
// One store per mock state (keyed by an object the mock replaces on /__mock/reset), so a reset starts from the seeded month.
const stores = new WeakMap<object, KpiPayoutStore>();
export function kpiPayoutStoreOf(key: object): KpiPayoutStore {
  let s = stores.get(key);
  if (!s) stores.set(key, (s = freshKpiPayoutStore()));
  return s;
}

/** Synthetic SRs: two in territory 6 (Banani, the reach of the mock TSO) and one outside it. Targets and actuals per component key. */
const SRS = [
  { id: 9001, username: "kpisr1", fullname: "Synthetic SR One", wing: "Dhaka Wing", division: "Dhaka North", division_id: 10, territory_code: "T-334", territory: "Banani", territory_id: 6, zone_code: "Z-14", zone: "Banani Zone", zone_id: 14,
    figures: { sales_maxim: [226_530, 113_670], memo_maxim: [226, 152], bidi: [0, 2_000], cpr: [9_000, 9_231] } },
  { id: 9002, username: "kpisr2", fullname: "Synthetic SR Two", wing: "Dhaka Wing", division: "Dhaka North", division_id: 10, territory_code: "T-334", territory: "Banani", territory_id: 6, zone_code: "Z-14", zone: "Banani Zone", zone_id: 14,
    figures: { sales_maxim: [20_000, 6_680], memo_maxim: [1_312, 644], bidi: [0, 300], cpr: [9_000, 6_951] } },
  { id: 9003, username: "kpisr3", fullname: "Synthetic SR Three", wing: "Outer Wing", division: "Outer Division", division_id: 20, territory_code: "T-999", territory: "Elsewhere", territory_id: 99, zone_code: "Z-99", zone: "Elsewhere Zone", zone_id: 99,
    figures: { sales_maxim: [10_000, 5_000], memo_maxim: [100, 50], bidi: [0, 500], cpr: [9_000, 9_000] } },
] as const;
const DAYS_TOTAL = 30n;
const DAYS_ELAPSED = 15n;

const halfUp = (num: bigint, den: bigint): bigint => (num * 2n + den) / (den * 2n);

/** The payout of one component (the rule of shared/rules KpiPayout.kt, in integers). */
export function mockPayout(target: number, actual: number, amountMtk: number, thresholdBp: number, capBp: number, projected: boolean, display: "effective" | "raw"): Omit<Cell, "key"> {
  const base = { target, actual, amount_mtk: amountMtk };
  if (target <= 0) return { ...base, projection_milli: projected ? Number(halfUp(BigInt(actual) * DAYS_TOTAL * 1000n, DAYS_ELAPSED)) : null, raw_bp: 0, printed_bp: 0, earned_mtk: 0, status: "no_target" };
  const num = BigInt(actual) * (projected ? DAYS_TOTAL : 1n);
  const den = BigInt(target) * (projected ? DAYS_ELAPSED : 1n);
  const raw = Number(halfUp(num * 10_000n, den));
  const projection = projected ? Number(halfUp(BigInt(actual) * DAYS_TOTAL * 1000n, DAYS_ELAPSED)) : null;
  const below = num * 10_000n < BigInt(thresholdBp) * den;
  const capped = num * 10_000n > BigInt(capBp) * den;
  const paisa = below ? 0n : capped ? halfUp(BigInt(amountMtk / 10) * BigInt(capBp), 10_000n) : halfUp(BigInt(amountMtk / 10) * num, den);
  const printed = display === "raw" ? raw : below ? 0 : capped ? capBp : raw;
  return { ...base, projection_milli: projection, raw_bp: raw, printed_bp: printed, earned_mtk: Number(paisa) * 10, status: amountMtk === 0 ? "no_amount" : below ? "below_threshold" : capped ? "capped" : "earning" };
}

function inReach(scope: ScopeSummary, sr: (typeof SRS)[number]): boolean {
  return scope.nodes.some((n) => n.type === "national" || (n.type === "division" && n.id === sr.division_id) || (n.type === "territory" && n.id === sr.territory_id) || (n.type === "zone" && n.id === sr.zone_id));
}

function reportOf(plan: Plan, scope: ScopeSummary, level: string | null, nodeId: number | null): { rows: Row[]; sections: Schemas["KpiPayoutReport"]["sections"] } | "out_of_scope" {
  const picked = SRS.filter((s) => level === null || (level === "division" && s.division_id === nodeId) || (level === "territory" && s.territory_id === nodeId) || (level === "zone" && s.zone_id === nodeId));
  if (level !== null && (picked.length === 0 || !picked.every((s) => inReach(scope, s)))) return "out_of_scope";
  const active = [...plan.components].filter((c) => c.active).sort((a, b) => a.display_order - b.display_order);
  const amountOf = (key: string) => plan.amounts.find((a) => a.component_key === key && a.scope_type === "default");
  const rows = picked.filter((s) => inReach(scope, s)).map((s): Row => {
    const cells = active.map((c): Cell => {
      const f = (s.figures as Record<string, readonly [number, number]>)[c.key] ?? [0, 0];
      const a = amountOf(c.key);
      const target = c.target_source === "plan_upload" ? (a?.target_value ?? 0) : f[0];
      return { key: c.key, ...mockPayout(target, f[1], a?.amount_mtk ?? 0, c.threshold_bp ?? plan.threshold_bp, c.cap_bp ?? plan.cap_bp, c.section !== "cpr", c.display) };
    });
    const total = cells.reduce((n, c) => n + c.amount_mtk, 0);
    const earned = cells.reduce((n, c) => n + c.earned_mtk, 0);
    return {
      sr_user_id: s.id, wing: s.wing, division: s.division, territory_code: s.territory_code, territory: s.territory, zone_code: s.zone_code, zone: s.zone, username: s.username, fullname: s.fullname,
      days_total: Number(DAYS_TOTAL), days_elapsed: Number(DAYS_ELAPSED), total_amount_mtk: total, total_earned_mtk: earned, achievement_bp: total === 0 ? null : Number(halfUp(BigInt(earned) * 10_000n, BigInt(total))), components: cells,
    };
  });
  const labels = { cig_sales: "Cigarette Sales", cig_memo: "Cigarette Memo", blm: "BLM", cpr: "CPR" } as const;
  const sections = (["cig_sales", "cig_memo", "blm", "cpr"] as const)
    .map((key) => ({ key, label: labels[key], components: active.filter((c) => c.section === key).map((c) => ({ key: c.key, label_en: c.label_en, label_bn: c.label_bn })) }))
    .filter((s) => s.components.length > 0);
  return { rows, sections };
}

export interface KpiPayoutCtx {
  store: KpiPayoutStore;
  user: { id: number; username: string; role: Role; scope: ScopeSummary };
  method: string;
  path: string;
  url: URL;
  body: () => Promise<unknown>;
  ifMatch: string | undefined;
  send: (status: number, body: unknown, headers?: Record<string, string>) => void;
  raw: (status: number, contentType: string, body: Buffer, headers?: Record<string, string>) => void;
  problem: (status: number, code: ProblemCode, extra?: Partial<Problem>) => Problem;
}

/** r / w / none of the caller on module `kpi` (mgrant1 is the ADMIN without it). */
const kpiAccess = (u: KpiPayoutCtx["user"]): "none" | "w" => (u.role === "SUPERADMIN" || (u.role === "ADMIN" && u.username !== "mgrant1") ? "w" : "none");
const READERS: Role[] = ["TSO", "DMO", "WM", "NATIONAL", "BRAND", "ANALYST", "ADMIN", "SUPERADMIN"];
const summary = (p: Plan): Schemas["KpiPlanSummary"] => {
  const { components, amounts, ...head } = p;
  const active = new Set(components.filter((c) => c.active).map((c) => c.key));
  return { ...head, components: active.size, amount_rows: amounts.length, default_total_mtk: amounts.filter((a) => a.scope_type === "default" && active.has(a.component_key)).reduce((n, a) => n + (a.amount_mtk ?? 0), 0) };
};

export async function handleKpiPayout(x: KpiPayoutCtx): Promise<boolean> {
  const { path, method, send, problem, store, user } = x;
  const forbidden = () => (send(403, problem(403, "ERR_FORBIDDEN")), true);
  const invalid = (errors: { pointer: string; code: string }[]) => (send(400, problem(400, "ERR_VALIDATION", { errors })), true);

  if (path === "/v1/admin/kpi-plans" && method === "GET") {
    if (kpiAccess(user) === "none") return forbidden();
    return send(200, { items: [...store.plans.values()].sort((a, b) => b.month.localeCompare(a.month)).map(summary) }), true;
  }
  const one = /^\/v1\/admin\/kpi-plans\/([^/]+)(\/copy|\/runs)?$/.exec(path);
  if (one) {
    if (kpiAccess(user) === "none") return forbidden();
    const month = one[1]!;
    if (!MONTH_RE.test(month)) return invalid([{ pointer: "path.month", code: "invalid_value" }]);
    const current = store.plans.get(month);
    if (one[2] === "/runs") {
      if (method === "POST") {
        const body = (await x.body()) as Schemas["KpiRunWrite"] | null;
        const errors = runRules(body);
        if (errors.length || !body) return invalid(errors);
        if (!store.requests.some((r) => r.request_uuid === body.request_uuid))
          store.requests.unshift({ request_uuid: body.request_uuid, reason: body.reason, requested_by: user.username, requested_at: "2026-11-16T04:00:00Z", outcome: "done", finished_at: "2026-11-16T04:01:00Z" });
      } else if (method !== "GET") return false;
      const calculation = { through_date: `${month}-15`, days_elapsed: Number(DAYS_ELAPSED), days_total: Number(DAYS_TOTAL), rows: 12, duration_ms: 40, finished_at: "2026-11-16T04:01:00Z" };
      const preparations = month !== KPI_MOCK_MONTH ? [] : [...store.requests.map((r) => r.requested_by as string | null).reverse(), null].reverse().map((by, i) => (
        { version: i + 1, current: i === store.requests.length, plan_month: month, plan_version: current?.version ?? 1, sr_count: SRS.length, prepared_at: "2026-11-01T20:00:00Z", prepared_by: by, closed_at: null, calculation })).reverse();
      return send(method === "POST" ? 202 : 200, { month, preparations, requests: month === KPI_MOCK_MONTH ? store.requests : [] } satisfies Schemas["KpiRuns"]), true;
    }
    if (!one[2] && method === "GET") {
      if (!current) return send(404, problem(404, "ERR_NOT_FOUND")), true;
      return send(200, current, { ETag: `"${current.version}"` }), true;
    }
    if (!one[2] && method === "PUT") {
      const body = (await x.body()) as Schemas["KpiPlanWrite"] | null;
      const errors = planRules(body);
      if (errors.length || !body) return invalid(errors);
      if (x.ifMatch !== `"${current?.version ?? 0}"`) return send(412, problem(412, "ERR_PRECONDITION_FAILED")), true;
      const { change_reason, ...rest } = body;
      const saved: Plan = { ...rest, month, change_reason, copied_from: current?.copied_from ?? null, multiplier_bp: current?.multiplier_bp ?? null, version: (current?.version ?? 0) + 1, updated_at: new Date().toISOString() };
      store.plans.set(month, saved);
      store.audit.push({ action: current ? "update" : "create", month, by: user.id, reason: change_reason });
      return send(200, saved, { ETag: `"${saved.version}"` }), true;
    }
    if (one[2] && method === "POST") {
      const body = (await x.body()) as Schemas["KpiPlanCopy"] | null;
      const errors = copyRules(month, body);
      if (errors.length || !body) return invalid(errors);
      if (current) return send(409, problem(409, "ERR_CONFLICT")), true;
      const source = store.plans.get(body.from_month);
      if (!source) return send(404, problem(404, "ERR_NOT_FOUND")), true;
      const scale = (mtk: number | null) => (mtk === null ? null : Number(halfUp(BigInt(mtk / 10) * BigInt(body.multiplier_bp), 10_000n)) * 10);
      const copy: Plan = { ...source, month, name: body.name ?? defaultPlanName(month), status: "draft", copied_from: body.from_month, multiplier_bp: body.multiplier_bp, change_reason: body.change_reason, version: 1, updated_at: new Date().toISOString(), components: source.components.map((c) => ({ ...c })), amounts: source.amounts.map((a) => ({ ...a, amount_mtk: scale(a.amount_mtk) })) };
      store.plans.set(month, copy);
      store.audit.push({ action: "copy", month, by: user.id, reason: body.change_reason });
      return send(200, copy, { ETag: '"1"' }), true;
    }
    return false;
  }

  if (!path.startsWith("/v1/dashboards/kpi-payout") || method !== "GET") return false;
  if (!READERS.includes(user.role)) return forbidden();
  const published = [...store.plans.values()].filter((p) => p.status === "published" && (user.role !== "BRAND" || p.brand_visible)).sort((a, b) => b.month.localeCompare(a.month));
  if (path === "/v1/dashboards/kpi-payout/months") return send(200, { items: published.map((p) => ({ month: p.month, name: p.name })) }), true;
  const lines = /^\/v1\/dashboards\/kpi-payout\/srs\/([0-9]+)$/.exec(path);
  if (lines) {
    if (user.role === "BRAND") return forbidden();
    const m = x.url.searchParams.get("month") ?? "";
    const p = store.plans.get(m);
    const s = SRS.find((q) => q.id === Number(lines[1]) && inReach(user.scope, q));
    if (!p || p.status !== "published" || !s) return send(404, problem(404, "ERR_NOT_FOUND")), true;
    const report = reportOf(p, user.scope, null, null);
    const row = report === "out_of_scope" ? undefined : report.rows.find((r) => r.sr_user_id === s.id);
    if (!row) return send(404, problem(404, "ERR_NOT_FOUND")), true;
    return send(200, {
      month: m, name: p.name, sr_user_id: s.id, username: s.username, fullname: s.fullname, zone: s.zone, territory: s.territory, version: store.requests.length + 1, prepared_at: "2026-11-01T20:00:00Z", closed_at: null,
      through_date: `${m}-15`, days_total: Number(DAYS_TOTAL), days_elapsed: Number(DAYS_ELAPSED), previous_cpr_bp: 9_100,
      lines: p.components.filter((c) => c.active).map((c) => {
        const cell = row.components.find((q) => q.key === c.key)!;
        return { ...cell, section: c.section, label_en: c.label_en, label_bn: c.label_bn, reason: c.section === "cig_sales" ? "leading" as const : "eligible" as const, previous_sales: c.section.startsWith("cig") ? 640_000 : null, bonus_mtk: 0, threshold_bp: c.threshold_bp ?? p.threshold_bp, cap_bp: c.cap_bp ?? p.cap_bp };
      }),
    } satisfies Schemas["KpiPayoutLines"]), true;
  }
  if (path !== "/v1/dashboards/kpi-payout" && path !== "/v1/dashboards/kpi-payout/xlsx") return false;
  const month = x.url.searchParams.get("month") ?? "";
  if (!MONTH_RE.test(month)) return invalid([{ pointer: "query.month", code: month === "" ? "required" : "invalid_value" }]);
  const plan = store.plans.get(month);
  if (!plan || plan.status !== "published") return send(404, problem(404, "ERR_NOT_FOUND")), true;
  if (user.role === "BRAND" && !plan.brand_visible) return forbidden();
  const level = x.url.searchParams.get("area_level");
  const ids = (x.url.searchParams.get("area_ids") ?? x.url.searchParams.get("area_id") ?? "").split(",").map(Number);
  const node = ids[0] ?? 0;
  const r = reportOf(plan, user.scope, level, level === null ? null : node);
  if (r === "out_of_scope") return send(403, problem(403, "ERR_OUT_OF_SCOPE")), true;
  const fileName = `KPI Report List(${plan.name}).xlsx`;
  if (path.endsWith("/xlsx")) {
    const head = ["Wing", "Division", "Territory_Code", "Territory", "Zone_Code", "Zone", "Username", "Fullname", ...r.sections.flatMap((s) => s.components.map((c) => `${s.label} ${c.label_en} Earned_Kpi`)), "Total KPI Amount", "Total Earned KPI"];
    const taka = (mtk: number) => { const t = String(mtk).padStart(4, "0"); return `${t.slice(0, -3)}.${t.slice(-3)}`; };
    const lines: string[][] = [head, ...r.rows.map((row) => [row.wing, row.division, row.territory_code, row.territory, row.zone_code, row.zone, row.username, row.fullname, ...row.components.map((c) => taka(c.earned_mtk)), taka(row.total_amount_mtk), taka(row.total_earned_mtk)])];
    const buffer = (await writeExcelFile(lines.map((line) => line.map((value) => ({ value })))).toBuffer()) as Buffer;
    return x.raw(200, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", buffer, { "Content-Disposition": `attachment; filename="${fileName}"` }), true;
  }
  const top = user.scope.nodes[0];
  const body: Schemas["KpiPayoutReport"] = {
    month, name: plan.name, file_name: fileName, node: level === null ? { type: top?.type ?? "national", id: top?.id ?? 0, name: top?.name ?? null } : { type: level as Schemas["ReachLevel"], id: node, name: null },
    projection_basis: plan.projection_basis, include_today: plan.include_today, threshold_bp: plan.threshold_bp, cap_bp: plan.cap_bp, through_date: `${month}-15`, days_total: Number(DAYS_TOTAL), days_elapsed: Number(DAYS_ELAPSED), final: false,
    sections: r.sections, row_count: r.rows.length, truncated: false, total_amount_mtk: r.rows.reduce((n, row) => n + row.total_amount_mtk, 0), total_earned_mtk: r.rows.reduce((n, row) => n + row.total_earned_mtk, 0), rows: r.rows,
  };
  return send(200, body), true;
}
