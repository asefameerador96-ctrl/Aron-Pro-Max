// Mock of the master-data operations that are not plain table CRUD: user scope, sales plans, prices (preview + publish).
import type { IncomingMessage, ServerResponse } from "node:http";
import { createHash } from "node:crypto";
import type { Ctx, Row } from "./tables";

export interface CustomState {
  tables: Record<string, Row[]>;
  scopes: Record<number, { version: number; nodes: { node_type: string; node_id: number; valid_from: string; valid_to: string | null }[] }>;
  salesPlans: Record<number, { valid_from: string; sku_ids: number[] }>;
  /** Wave 4 grants of a user: module levels (ADMIN) and brand ids (BRAND), with the If-Match version. */
  access: Record<number, { version: number; modules: Record<string, string>; brand_ids: number[]; preset_code?: string | null; customised?: boolean }>;
  /** web-admin-2 (contract 1.63.0): the role presets by code. */
  presets: Record<string, MockPreset>;
  /** Wave 4 route monthly targets by route code, SKU code and month; batches seen (idempotent by batch_uuid). */
  routeTargets: { route_code: string; sku_code: string; month: string; qty_base: number }[];
  routeTargetBatches: Map<string, { hash: string; rows: number }>;
  /** Level targets (contract 1.56.0 putTargets): the live rows and the batches seen (idempotent by batch_uuid, with the revision they made). */
  levelTargets: { id: number; scope_type: string; scope_id: number; month: string; product_level: string; product_id: number; std_target: string; std_unit: string; memo_target: number }[];
  levelBatches: Map<string, { hash: string; rows: number; revision_id: number }>;
  outletImportBatches: Map<string, { hash: string; rows: number }>;
  /** KPI targets (contract 1.22.0): stored rows by section, and the batches seen (idempotent by batch_uuid). */
  kpi: { brand: Record<string, unknown>[]; month: Record<string, unknown>[]; programme: Record<string, unknown>[]; campaign: Record<string, unknown>[]; campaignSku: Record<string, unknown>[] };
  kpiBatches: Map<string, { hash: string; rows: number }>;
  priceBatches: Map<string, { hash: string; status: "applied" | "pending_approval" | "published" | "rejected"; valid_from: string; reason?: string; by?: number }>;
  prices: { id: number; sku_id: number; price_type: string; amount_mtk: number; per_base_qty: number; valid_from: string; valid_to: string | null }[];
}

export interface MockLimits { creatable_roles: string[]; assignable_preset_codes: string[]; scope_ceiling: string; daily_create_limit: number | null }
export interface MockPreset { code: string; name_en: string; name_bn: string | null; description: string | null; modules: Record<string, string>; limits: MockLimits; is_system: boolean; status: string; version: number; updated_at: string }
const NO_LIMITS: MockLimits = { creatable_roles: [], assignable_preset_codes: [], scope_ceiling: "wing", daily_create_limit: null };
const LEGACY_LIMITS: MockLimits = { creatable_roles: ["SR", "AMO", "TSO", "DMO", "WM", "BRAND", "NATIONAL"], assignable_preset_codes: [], scope_ceiling: "wing", daily_create_limit: null };
const preset = (code: string, name_en: string, name_bn: string, modules: Record<string, string>, limits: Partial<MockLimits> = {}): MockPreset => ({ code, name_en, name_bn, description: null, modules, limits: { ...NO_LIMITS, ...limits }, is_system: true, status: "active", version: 1, updated_at: "2026-12-01T04:00:00Z" });
function seedPresets(): Record<string, MockPreset> {
  const list = [
    preset("kpi_portal_owner", "KPI Portal Owner", "কেপিআই পোর্টাল ওনার", { kpi: "w", targets: "r", products: "r", approvals: "r", reports: "r" }),
    preset("promotion_portal_owner", "Promotion Portal Owner", "প্রমোশন পোর্টাল ওনার", { discounts: "w", approvals: "r", products: "r", masterdata: "r", reports: "r" }),
    preset("report_viewer", "Report Viewer", "রিপোর্ট ভিউয়ার", { reports: "r", leaderboard: "r", daily_tracking: "r" }),
    preset("target_portal_owner", "Target Portal Owner", "টার্গেট পোর্টাল ওনার", { targets: "w", approvals: "w", routes: "r", products: "r", masterdata: "r", reports: "r" }),
    preset("user_manager", "User Manager", "ইউজার ম্যানেজার", { users: "w", credentials: "w" }, { creatable_roles: ["SR", "AMO", "TSO", "DMO", "WM"], daily_create_limit: 50 }),
  ];
  return Object.fromEntries(list.map((p) => [p.code, p]));
}

export function seedCustom(): Pick<CustomState, "presets" | "scopes" | "salesPlans" | "priceBatches" | "prices" | "access" | "routeTargets" | "routeTargetBatches" | "levelTargets" | "levelBatches" | "outletImportBatches" | "kpi" | "kpiBatches"> {
  return {
    presets: seedPresets(),
    outletImportBatches: new Map(),
    kpi: { brand: [], month: [], programme: [], campaign: [], campaignSku: [] },
    kpiBatches: new Map(),
    routeTargets: [{ route_code: "R-334-01", sku_code: "MaxR-20S", month: thisMonth(), qty_base: 2400 }],
    routeTargetBatches: new Map(),
    levelTargets: [],
    levelBatches: new Map(),
    access: { 3001: { version: 2, modules: { outlets: "w", reports: "r" }, brand_ids: [] }, 5002: { version: 1, modules: {}, brand_ids: [5] } },
    scopes: { 2001: { version: 7, nodes: [{ node_type: "territory", node_id: 6, valid_from: "2026-09-01", valid_to: null }] }, 1001: { version: 1, nodes: [] } },
    salesPlans: { 14: { valid_from: "2026-09-01", sku_ids: [1] } },
    priceBatches: new Map(),
    prices: [
      { id: 1, sku_id: 1, price_type: "outlet", amount_mtk: 1_200_000, per_base_qty: 1, valid_from: "2026-09-01", valid_to: null },
      { id: 2, sku_id: 1, price_type: "cc", amount_mtk: 1_150_000, per_base_qty: 1, valid_from: "2026-09-01", valid_to: null },
      { id: 3, sku_id: 2, price_type: "outlet", amount_mtk: 2_400_000, per_base_qty: 1, valid_from: "2026-09-01", valid_to: null },
    ],
  };
}

const thisMonth = () => new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Dhaka", year: "numeric", month: "2-digit" }).format(new Date()).slice(0, 7);
const today = () => new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Dhaka", year: "numeric", month: "2-digit", day: "2-digit" }).format(new Date());

export async function handleCustom(st: CustomState, ctx: Ctx, canWrite: boolean, method: string, url: URL, req: IncomingMessage, res: ServerResponse, role = "", userId = 0): Promise<boolean> {
  const path = url.pathname;
  const reasonOk = (r: unknown) => typeof r === "string" && Array.from(r).length >= 10 && Array.from(r).length <= 500;

  // web-admin-2 (contract 1.63.0): the role presets. Read by ADMIN and SUPERADMIN, written by SUPERADMIN only; a change reaches the holders
  // that were not adjusted by hand (propagate, default true).
  const holders = (code: string) => Object.entries(st.access).filter(([, a]) => a.preset_code === code);
  const presetOut = (p: MockPreset) => ({ ...p, user_count: holders(p.code).length, customised_count: holders(p.code).filter(([, a]) => a.customised).length });
  const modulesOk = (m: unknown) => typeof m === "object" && m !== null && !Array.isArray(m) && Object.values(m).every((v) => v === "r" || v === "w");
  const limitsOf = (l: Partial<MockLimits> | undefined, base: MockLimits): MockLimits => ({ ...base, ...(l ?? {}) });
  const limitsBad = (l: MockLimits) => l.creatable_roles.includes("ADMIN") !== l.assignable_preset_codes.length > 0 || l.assignable_preset_codes.some((c) => !st.presets[c]);
  if (path === "/v1/admin/role-presets") {
    if (!canWrite) return ctx.send(res, 403, ctx.problem(403, "ERR_FORBIDDEN")), true;
    if (method === "GET") return ctx.send(res, 200, { items: Object.values(st.presets).sort((a, b) => a.code.localeCompare(b.code)).map(presetOut), next_cursor: null }), true;
    if (method === "POST") {
      if (role !== "SUPERADMIN") return ctx.send(res, 403, ctx.problem(403, "ERR_FORBIDDEN")), true;
      const b = (await ctx.readJson(req)) as (Partial<MockPreset> & { change_reason?: string }) | undefined;
      if (!b || typeof b.code !== "string" || !/^[a-z][a-z0-9_]{2,39}$/.test(b.code) || typeof b.name_en !== "string" || !b.name_en.trim() || !modulesOk(b.modules) || !reasonOk(b.change_reason)) return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION")), true;
      if (st.presets[b.code]) return ctx.send(res, 409, ctx.problem(409, "ERR_MASTER_DUPLICATE_CODE")), true;
      const limits = limitsOf(b.limits, NO_LIMITS);
      if (limitsBad(limits)) return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION", { errors: [{ pointer: "/limits/assignable_preset_codes", code: "invalid" }] })), true;
      const p: MockPreset = { code: b.code, name_en: b.name_en.trim(), name_bn: b.name_bn ?? null, description: b.description ?? null, modules: { ...b.modules }, limits, is_system: false, status: b.status ?? "active", version: 1, updated_at: new Date().toISOString() };
      st.presets[p.code] = p;
      ctx.audit("role_preset", 0, "role_preset.create", {}, { code: p.code, modules: JSON.stringify(p.modules) }, b.change_reason!);
      return ctx.send(res, 201, presetOut(p), { ETag: `"1"` }), true;
    }
  }
  const pre = /^\/v1\/admin\/role-presets\/([a-z][a-z0-9_]{2,39})(\/users)?$/.exec(path);
  if (pre) {
    if (!canWrite) return ctx.send(res, 403, ctx.problem(403, "ERR_FORBIDDEN")), true;
    const cur = st.presets[pre[1]!];
    if (!cur) return ctx.send(res, 404, ctx.problem(404, "ERR_NOT_FOUND")), true;
    if (pre[2] && method === "GET") {
      const items = holders(cur.code).map(([id, a]) => {
        const u = st.tables.users!.find((x) => x.id === Number(id));
        return { user_id: Number(id), username: String(u?.username ?? `user${id}`), full_name: String(u?.full_name ?? ""), status: "active", customised: Boolean(a.customised) };
      });
      return ctx.send(res, 200, { items, next_cursor: null }), true;
    }
    if (!pre[2] && method === "GET") return ctx.send(res, 200, presetOut(cur), { ETag: `"${cur.version}"` }), true;
    if (!pre[2] && method === "PUT") {
      if (role !== "SUPERADMIN") return ctx.send(res, 403, ctx.problem(403, "ERR_FORBIDDEN")), true;
      if (req.headers["if-match"] !== `"${cur.version}"`) return ctx.send(res, 412, ctx.problem(412, "ERR_PRECONDITION_FAILED")), true;
      const b = (await ctx.readJson(req)) as (Partial<MockPreset> & { change_reason?: string; propagate?: boolean }) | undefined;
      if (!b || !reasonOk(b.change_reason) || (b.modules !== undefined && !modulesOk(b.modules)) || (b.name_en !== undefined && !String(b.name_en).trim())) return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION")), true;
      const limits = limitsOf(b.limits, cur.limits);
      if (limitsBad(limits) || limits.assignable_preset_codes.includes(cur.code)) return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION", { errors: [{ pointer: "/limits/assignable_preset_codes", code: "invalid" }] })), true;
      const next: MockPreset = { ...cur, name_en: b.name_en ?? cur.name_en, name_bn: b.name_bn === undefined ? cur.name_bn : b.name_bn, description: b.description === undefined ? cur.description : b.description, modules: b.modules ? { ...b.modules } : cur.modules, limits, status: b.status ?? cur.status, version: cur.version + 1, updated_at: new Date().toISOString() };
      st.presets[cur.code] = next;
      const done: number[] = [];
      const skipped: number[] = [];
      if (b.propagate !== false) {
        for (const [id, a] of holders(cur.code)) {
          if (a.customised) skipped.push(Number(id));
          else {
            a.modules = { ...next.modules };
            a.version++;
            done.push(Number(id));
          }
        }
      }
      ctx.audit("role_preset", 0, "role_preset.update", { code: cur.code, modules: JSON.stringify(cur.modules) }, { code: cur.code, modules: JSON.stringify(next.modules), propagated: done.length }, b.change_reason!);
      return ctx.send(res, 200, { preset: presetOut(next), propagated_user_ids: done, skipped_customised_user_ids: skipped }, { ETag: `"${next.version}"` }), true;
    }
  }

  const scope = /^\/v1\/admin\/users\/(\d+)\/scope$/.exec(path);
  if (scope) {
    const id = Number(scope[1]);
    const user = st.tables.users!.find((u) => u.id === id);
    if (!user) return ctx.send(res, 404, ctx.problem(404, "ERR_NOT_FOUND")), true;
    const cur = st.scopes[id] ?? { version: 1, nodes: [] };
    if (method === "GET") return ctx.send(res, 200, { user_id: id, scope_version: cur.version, nodes: cur.nodes }), true;
    if (method === "PUT") {
      if (!canWrite) return ctx.send(res, 403, ctx.problem(403, "ERR_FORBIDDEN")), true;
      const b = (await ctx.readJson(req)) as { valid_from?: string; nodes?: { node_type: string; node_id: number; valid_to?: string | null }[]; change_reason?: string } | undefined;
      if (!b || !Array.isArray(b.nodes) || typeof b.valid_from !== "string" || !reasonOk(b.change_reason)) return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION")), true;
      if (b.nodes.some((n) => n.valid_to != null && n.valid_to <= b.valid_from!)) return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION", { errors: [{ pointer: "/nodes", code: "invalid" }] })), true;
      st.scopes[id] = { version: cur.version + 1, nodes: b.nodes.map((n) => ({ node_type: n.node_type, node_id: n.node_id, valid_from: b.valid_from!, valid_to: n.valid_to ?? null })) };
      ctx.audit("user_scope", id, "user_scope.put", { nodes: cur.nodes.length }, { nodes: b.nodes.length, valid_from: b.valid_from }, b.change_reason!);
      return ctx.send(res, 200, { user_id: id, scope_version: st.scopes[id]!.version, nodes: st.scopes[id]!.nodes }), true;
    }
  }

  const acc = /^\/v1\/admin\/users\/(\d+)\/access$/.exec(path);
  if (acc) {
    const id = Number(acc[1]);
    const user = st.tables.users!.find((u) => u.id === id);
    if (!user) return ctx.send(res, 404, ctx.problem(404, "ERR_NOT_FOUND")), true;
    const cur = st.access[id] ?? { version: 1, modules: {}, brand_ids: [] };
    const role = String(user.role);
    const profileOf = (a: typeof cur) => (role !== "ADMIN" ? null : { preset_code: a.preset_code ?? null, customised: Boolean(a.customised), limits: a.preset_code && st.presets[a.preset_code] ? st.presets[a.preset_code]!.limits : LEGACY_LIMITS, legacy: !a.preset_code });
    if (method === "GET") return ctx.send(res, 200, { user_id: id, role, version: cur.version, modules: cur.modules, brand_ids: cur.brand_ids, profile: profileOf(cur) }, { ETag: `"${cur.version}"` }), true;
    if (method === "PUT") {
      if (!canWrite) return ctx.send(res, 403, ctx.problem(403, "ERR_FORBIDDEN")), true;
      if (req.headers["if-match"] !== `"${cur.version}"`) return ctx.send(res, 412, ctx.problem(412, "ERR_PRECONDITION_FAILED")), true;
      const b = (await ctx.readJson(req)) as { modules?: Record<string, string>; brand_ids?: number[]; preset_code?: string; change_reason?: string } | undefined;
      if (!b || !reasonOk(b.change_reason)) return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION")), true;
      if (b.preset_code !== undefined) {
        // web-admin-2: a preset replaces the modules in one step. The mock keeps the Super Admin path only (the delegated path of an ADMIN is proven on the server, RolePresetsTest).
        const p = st.presets[b.preset_code];
        if (role !== "ADMIN" || b.modules !== undefined || b.brand_ids !== undefined) return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION", { errors: [{ pointer: "/preset_code", code: "role_mismatch" }] })), true;
        if (!p || p.status !== "active") return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION", { errors: [{ pointer: "/preset_code", code: "unknown" }] })), true;
        const nextP = { version: cur.version + 1, modules: { ...p.modules }, brand_ids: cur.brand_ids, preset_code: p.code, customised: false };
        st.access[id] = nextP;
        ctx.audit("user_access", id, "user_access.apply_preset", { preset_code: cur.preset_code ?? "", modules: JSON.stringify(cur.modules) }, { preset_code: p.code, modules: JSON.stringify(nextP.modules) }, b.change_reason!);
        return ctx.send(res, 200, { user_id: id, role, version: nextP.version, modules: nextP.modules, brand_ids: nextP.brand_ids, profile: profileOf(nextP) }, { ETag: `"${nextP.version}"` }), true;
      }
      // The server decides what a role may hold: modules for ADMIN, brands for BRAND, nothing else (and no write for SR and AMO).
      const wantsModules = b.modules !== undefined;
      const wantsBrands = b.brand_ids !== undefined;
      if ((wantsModules && role !== "ADMIN") || (wantsBrands && role !== "BRAND") || wantsModules === wantsBrands) return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION", { errors: [{ pointer: wantsModules ? "/modules" : "/brand_ids", code: "role_mismatch" }] })), true;
      const brands = new Set(st.tables.product!.filter((n) => n.level === "brand").map((n) => Number(n.id)));
      if (wantsBrands && (b.brand_ids!.length === 0 || b.brand_ids!.some((x) => !brands.has(x)))) return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION", { errors: [{ pointer: "/brand_ids", code: b.brand_ids!.length === 0 ? "required" : "unknown" }] })), true;
      const next = { version: cur.version + 1, modules: wantsModules ? { ...b.modules } : cur.modules, brand_ids: wantsBrands ? [...b.brand_ids!] : cur.brand_ids, preset_code: cur.preset_code ?? null, customised: wantsModules && Boolean(cur.preset_code) ? true : Boolean(cur.customised) };
      st.access[id] = next;
      ctx.audit("user_access", id, "user_access.put", { modules: JSON.stringify(cur.modules), brand_ids: JSON.stringify(cur.brand_ids) }, { modules: JSON.stringify(next.modules), brand_ids: JSON.stringify(next.brand_ids) }, b.change_reason!);
      return ctx.send(res, 200, { user_id: id, role, version: next.version, modules: next.modules, brand_ids: next.brand_ids, profile: profileOf(next) }, { ETag: `"${next.version}"` }), true;
    }
  }

  // Level targets (contract 1.56.0 putTargets / listTargets): preview with a content hash, commit exactly the previewed content, replay by batch_uuid.
  if (path === "/v1/admin/targets") {
    if (method === "GET") {
      const month = url.searchParams.get("month") ?? thisMonth();
      return ctx.send(res, 200, { items: st.levelTargets.filter((r) => r.month === month).map((r) => ({ ...r, source: "admin", updated_at: "2026-10-24T09:00:00Z" })), next_cursor: null }), true;
    }
    if (method === "PUT") {
      if (!canWrite) return ctx.send(res, 403, ctx.problem(403, "ERR_FORBIDDEN")), true;
      const b = (await ctx.readJson(req)) as { batch_uuid?: string; month?: string; rows?: { scope_type: string; scope_id: number; product_level: string; product_id: number; std_target: string; std_unit: string; memo_target: number }[]; dry_run?: boolean; preview_sha256?: string; change_reason?: string } | undefined;
      if (!b || typeof b.batch_uuid !== "string" || typeof b.month !== "string" || !Array.isArray(b.rows) || b.rows.length < 1) return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION")), true;
      const rows = b.rows;
      const key = (r: (typeof rows)[number]) => `${r.scope_type}|${r.scope_id}|${r.product_level}|${r.product_id}`;
      const hash = createHash("sha256").update(JSON.stringify([b.month, ...[...rows].sort((x, y) => (key(x) < key(y) ? -1 : 1))])).digest("hex");
      const errors: { row: number; column: string; code: string }[] = [];
      rows.forEach((r, i) => {
        if (r.product_level === "sku" && !st.tables.skus!.some((x) => Number(x.id) === r.product_id)) errors.push({ row: i + 1, column: "product", code: "unknown_product" });
        if (b.month! < thisMonth()) errors.push({ row: i + 1, column: "month", code: "past_month" });
      });
      const live = st.levelTargets.filter((t) => t.month === b.month);
      const same = (t: (typeof live)[number], r: (typeof rows)[number]) => t.scope_type === r.scope_type && t.scope_id === r.scope_id && t.product_level === r.product_level && t.product_id === r.product_id;
      const unchanged = rows.filter((r) => live.some((t) => same(t, r) && t.std_target === r.std_target && t.memo_target === r.memo_target)).length;
      const updated = rows.filter((r) => live.some((t) => same(t, r) && (t.std_target !== r.std_target || t.memo_target !== r.memo_target))).length;
      const warnings = rows.flatMap((r, i) => (live.some((t) => same(t, r)) ? [{ row: i + 1, column: "quantity", code: "replaces_live" }] : []));
      if (b.dry_run) return ctx.send(res, 200, { batch_uuid: b.batch_uuid, dry_run: true, rows: rows.length, inserted: rows.length - unchanged - updated, updated, unchanged, errors, errors_truncated: false, warnings, warnings_truncated: false, content_sha256: hash }), true;
      if (!reasonOk(b.change_reason)) return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION", { errors: [{ pointer: "/change_reason", code: "too_short" }] })), true;
      const seen = st.levelBatches.get(b.batch_uuid);
      if (seen) return seen.hash === hash ? (ctx.send(res, 200, { batch_uuid: b.batch_uuid, inserted: seen.rows, updated: 0, unchanged: 0, revision_id: seen.revision_id, revision_status: "approved" }), true) : (ctx.send(res, 409, ctx.problem(409, "ERR_CONFLICT")), true);
      if (b.preview_sha256 !== undefined && b.preview_sha256 !== hash) return ctx.send(res, 409, ctx.problem(409, "ERR_CONFLICT", { errors: [{ pointer: "body.preview_sha256", code: "preview_mismatch" }] })), true;
      if (errors.length) return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION", { errors: errors.map((e) => ({ pointer: `body.rows/${e.row - 1}/product_id`, code: e.code })) })), true;
      const revisionId = st.levelBatches.size + 1;
      st.levelBatches.set(b.batch_uuid, { hash, rows: rows.length, revision_id: revisionId });
      for (const r of rows) {
        const cur = live.find((t) => same(t, r));
        if (cur) Object.assign(cur, { std_target: r.std_target, std_unit: r.std_unit, memo_target: r.memo_target });
        else st.levelTargets.push({ id: st.levelTargets.length + 1, month: b.month, ...r });
      }
      ctx.audit("target_revision", String(revisionId), "target_revision.apply", {}, { rows: rows.length, batch_uuid: b.batch_uuid }, b.change_reason!);
      return ctx.send(res, 200, { batch_uuid: b.batch_uuid, inserted: rows.length - updated - unchanged, updated, unchanged, revision_id: revisionId, revision_status: "approved" }), true;
    }
  }

  if (path === "/v1/admin/route-targets") {
    if (method === "GET") {
      const month = url.searchParams.get("month");
      const routes = st.tables.routes!;
      let items = st.routeTargets.filter((r) => !month || r.month === month);
      items = [...items].sort((a, b) => (a.route_code + a.sku_code).localeCompare(b.route_code + b.sku_code));
      return ctx.send(res, 200, { items: items.map((r) => ({ ...r, route_name: String(routes.find((x) => x.code === r.route_code)?.name ?? "") })), next_cursor: null }), true;
    }
    if (method === "PUT") {
      if (!canWrite) return ctx.send(res, 403, ctx.problem(403, "ERR_FORBIDDEN")), true;
      const b = (await ctx.readJson(req)) as { batch_uuid?: string; rows?: { route_code: string; sku_code: string; month: string; qty_base: number }[]; dry_run?: boolean; change_reason?: string } | undefined;
      if (!b || typeof b.batch_uuid !== "string" || !Array.isArray(b.rows) || b.rows.length < 1 || typeof b.dry_run !== "boolean") return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION")), true;
      if (!b.dry_run && !reasonOk(b.change_reason)) return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION", { errors: [{ pointer: "/change_reason", code: "too_short" }] })), true;
      const routes = st.tables.routes!;
      const skus = st.tables.skus!;
      const errors: { row: number; column: string; code: string }[] = [];
      b.rows.forEach((r, i) => {
        const route = routes.find((x) => x.code === r.route_code);
        if (!route) errors.push({ row: i + 1, column: "route", code: "unknown_route" });
        else if (route.kind !== "sr") errors.push({ row: i + 1, column: "route", code: "not_selling_route" });
        if (!skus.some((x) => x.code === r.sku_code && x.status !== "inactive")) errors.push({ row: i + 1, column: "sku", code: "unknown_sku" });
        if (r.month < thisMonth()) errors.push({ row: i + 1, column: "month", code: "past_month" });
      });
      const months = [...new Set(b.rows.map((r) => r.month))].sort();
      const replaces = st.routeTargets.filter((t) => months.includes(t.month) && b.rows!.some((r) => r.route_code === t.route_code && r.sku_code === t.sku_code && r.month === t.month)).length;
      const summary = { batch_uuid: b.batch_uuid, rows: b.rows.length, routes: new Set(b.rows.map((r) => r.route_code)).size, skus: new Set(b.rows.map((r) => r.sku_code)).size, months, total_qty_base: b.rows.reduce((a, r) => a + r.qty_base, 0), replaces, errors, errors_truncated: false };
      if (b.dry_run) return ctx.send(res, 200, summary), true;
      if (errors.length) return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION", { errors: errors.map((e) => ({ pointer: `body.rows/${e.row - 1}/${({ route: "route_code", sku: "sku_code", month: "month", quantity: "qty_base" } as Record<string, string>)[e.column] ?? e.column}`, code: e.code })) })), true;
      const hash = JSON.stringify(b.rows);
      const seen = st.routeTargetBatches.get(b.batch_uuid);
      if (seen) return seen.hash === hash ? (ctx.send(res, 200, { batch_uuid: b.batch_uuid, rows: seen.rows, replayed: true }), true) : (ctx.send(res, 409, ctx.problem(409, "ERR_CONFLICT")), true);
      st.routeTargetBatches.set(b.batch_uuid, { hash, rows: b.rows.length });
      for (const r of b.rows) {
        const cur = st.routeTargets.find((t) => t.route_code === r.route_code && t.sku_code === r.sku_code && t.month === r.month);
        if (cur) cur.qty_base = r.qty_base;
        else st.routeTargets.push({ ...r });
      }
      ctx.audit("route_target", b.batch_uuid, "route_target.commit", { replaced: replaces }, { rows: b.rows.length, total_qty_base: summary.total_qty_base }, b.change_reason!);
      return ctx.send(res, 200, { batch_uuid: b.batch_uuid, rows: b.rows.length, replayed: false }), true;
    }
  }

  // KPI targets (contract 1.22.0 putRouteKpiTargets / listRouteKpiTargets): one array per request section, errors name the section and the row.
  if (path === "/v1/admin/route-kpi-targets") {
    const programmes: Record<string, { name: string; kind: "superstar" | "campaign" }> = { MBLS: { name: "Match Box Lifting Star", kind: "superstar" }, "CAMP-NOV": { name: "Super Star Low", kind: "campaign" } };
    if (method === "GET") {
      const route = url.searchParams.get("route_code") ?? "";
      const month = url.searchParams.get("month") ?? thisMonth();
      if (!route || !/^\d{4}-(0[1-9]|1[0-2])$/.test(month)) return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION")), true;
      const brands = st.tables.product!.filter((n) => n.level === "brand");
      const brandName = (code: string) => String(brands.find((b) => b.code === code)?.name ?? code);
      const routeRow = st.tables.routes!.find((x) => x.code === route);
      const ofRoute = new Set((st.tables.outlets ?? []).filter((o) => routeRow && o.route_id === routeRow.id).map((o) => String(o.code))); // outlets of the route
      const mine = (rows: Record<string, unknown>[]) => rows.filter((r) => r.route_code === route && r.month === month);
      const mrow = mine(st.kpi.month)[0];
      return ctx.send(res, 200, {
        route_code: route,
        month,
        brand_rows: mine(st.kpi.brand).map((r) => ({ brand_code: r.brand_code, brand_name: brandName(String(r.brand_code)), memo_target: r.memo_target, kpi_alloc_mtk: r.kpi_alloc_mtk ?? 0 })),
        programme_rows: mine(st.kpi.programme).map((r) => ({ programme_code: r.programme_code, programme_name: programmes[String(r.programme_code)]?.name ?? String(r.programme_code), target_qty: r.target_qty })),
        campaign_rows: st.kpi.campaign.filter((r) => ofRoute.has(String(r.outlet_code)) && r.month === month).map((r) => ({ outlet_code: r.outlet_code, programme_code: r.programme_code, programme_name: programmes[String(r.programme_code)]?.name ?? String(r.programme_code), std_target: r.std_target, memo_target: r.memo_target })),
        campaign_sku_rows: st.kpi.campaignSku.filter((r) => ofRoute.has(String(r.outlet_code)) && r.month === month).map((r) => ({ outlet_code: r.outlet_code, programme_code: r.programme_code, sku_code: r.sku_code, qty_base: r.qty_base })),
        month_row: mrow ? { kpi_alloc_mtk: mrow.kpi_alloc_mtk, cpr_target_bp: mrow.cpr_target_bp ?? null, cpr_alloc_mtk: mrow.cpr_alloc_mtk ?? null } : null,
      }), true;
    }
    if (method === "PUT") {
      if (!canWrite) return ctx.send(res, 403, ctx.problem(403, "ERR_FORBIDDEN")), true;
      const b = (await ctx.readJson(req)) as Record<string, unknown> | undefined;
      const sections = ["brand_rows", "month_rows", "programme_rows", "campaign_rows", "campaign_sku_rows"] as const;
      if (!b || typeof b.batch_uuid !== "string" || typeof b.dry_run !== "boolean" || !sections.some((k) => Array.isArray(b[k]))) return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION")), true;
      if (!b.dry_run && !reasonOk(b.change_reason)) return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION", { errors: [{ pointer: "/change_reason", code: "too_short" }] })), true;
      const routes = st.tables.routes!;
      const brands = st.tables.product!.filter((n) => n.level === "brand");
      const skus = st.tables.skus!;
      const outlets = st.tables.outlets ?? [];
      const errors: { section: string; row: number; column: string; code: string }[] = [];
      const rowsOf = (k: (typeof sections)[number]) => (Array.isArray(b[k]) ? (b[k] as Record<string, unknown>[]) : []);
      const err = (section: string, i: number, column: string, code: string) => errors.push({ section, row: i + 1, column, code });
      const checkMonth = (section: string, i: number, r: Record<string, unknown>) => {
        if (typeof r.month !== "string" || !/^\d{4}-(0[1-9]|1[0-2])$/.test(r.month)) err(section, i, "month", "invalid_month");
        else if (r.month < thisMonth()) err(section, i, "month", "past_month");
      };
      const checkRoute = (section: string, i: number, r: Record<string, unknown>) => {
        const route = routes.find((x) => x.code === r.route_code);
        if (!route) err(section, i, "route_code", "unknown_route");
        else if (route.kind !== "sr") err(section, i, "route_code", "not_selling_route");
      };
      const seen = new Set<string>();
      const dup = (section: string, i: number, key: string, column: string) => {
        if (seen.has(`${section}|${key}`)) err(section, i, column, "duplicate_row");
        seen.add(`${section}|${key}`);
      };
      rowsOf("brand_rows").forEach((r, i) => {
        checkRoute("brand_rows", i, r);
        if (!brands.some((x) => x.code === r.brand_code)) err("brand_rows", i, "brand_code", "unknown_brand");
        checkMonth("brand_rows", i, r);
        dup("brand_rows", i, `${r.route_code}|${r.brand_code}|${r.month}`, "route_code");
      });
      rowsOf("month_rows").forEach((r, i) => {
        checkRoute("month_rows", i, r);
        checkMonth("month_rows", i, r);
        dup("month_rows", i, `${r.route_code}|${r.month}`, "route_code");
      });
      rowsOf("programme_rows").forEach((r, i) => {
        checkRoute("programme_rows", i, r);
        if (programmes[String(r.programme_code)]?.kind !== "superstar") err("programme_rows", i, "programme_code", "unknown_programme");
        checkMonth("programme_rows", i, r);
        dup("programme_rows", i, `${r.route_code}|${r.programme_code}|${r.month}`, "route_code");
      });
      rowsOf("campaign_rows").forEach((r, i) => {
        if (!outlets.some((x) => x.code === r.outlet_code)) err("campaign_rows", i, "outlet_code", "unknown_outlet");
        if (programmes[String(r.programme_code)]?.kind !== "campaign") err("campaign_rows", i, "programme_code", "unknown_programme");
        checkMonth("campaign_rows", i, r);
        dup("campaign_rows", i, `${r.outlet_code}|${r.programme_code}|${r.month}`, "outlet_code");
      });
      rowsOf("campaign_sku_rows").forEach((r, i) => {
        if (!outlets.some((x) => x.code === r.outlet_code)) err("campaign_sku_rows", i, "outlet_code", "unknown_outlet");
        if (programmes[String(r.programme_code)]?.kind !== "campaign") err("campaign_sku_rows", i, "programme_code", "unknown_programme");
        if (!skus.some((x) => x.code === r.sku_code && x.status !== "inactive")) err("campaign_sku_rows", i, "sku_code", "unknown_sku");
        checkMonth("campaign_sku_rows", i, r);
        dup("campaign_sku_rows", i, `${r.outlet_code}|${r.programme_code}|${r.month}|${r.sku_code}`, "outlet_code");
      });
      rowsOf("campaign_sku_rows").forEach((r, i) => {
        const has = rowsOf("campaign_rows").some((c) => c.outlet_code === r.outlet_code && c.programme_code === r.programme_code && c.month === r.month) || st.kpi.campaign.some((c) => c.outlet_code === r.outlet_code && c.programme_code === r.programme_code && c.month === r.month);
        if (!has && !errors.some((e) => e.section === "campaign_sku_rows" && e.row === i + 1)) err("campaign_sku_rows", i, "outlet_code", "campaign_row_missing");
      });
      const counts = { brand_rows: rowsOf("brand_rows").length, month_rows: rowsOf("month_rows").length, programme_rows: rowsOf("programme_rows").length, campaign_rows: rowsOf("campaign_rows").length, campaign_sku_rows: rowsOf("campaign_sku_rows").length };
      // a campaign row with no SKU row (in the batch or stored) is accepted with a warning
      const warnings = rowsOf("campaign_rows").flatMap((r, i) => {
        const has = rowsOf("campaign_sku_rows").some((k) => k.outlet_code === r.outlet_code && k.programme_code === r.programme_code && k.month === r.month) || st.kpi.campaignSku.some((k) => k.outlet_code === r.outlet_code && k.programme_code === r.programme_code && k.month === r.month);
        return has ? [] : [{ section: "campaign_rows", row: i + 1, column: "outlet_code", code: "campaign_without_skus" }];
      });
      if (b.dry_run) return ctx.send(res, 200, { batch_uuid: b.batch_uuid, ...counts, errors, errors_truncated: false, warnings, warnings_truncated: false }), true;
      if (errors.length) return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION", { errors: errors.map((e) => ({ pointer: `body.${e.section}/${e.row - 1}/${e.column}`, code: e.code })) })), true;
      const total = Object.values(counts).reduce((a, n) => a + n, 0);
      const hash = JSON.stringify(sections.map((k) => b[k] ?? null));
      const prior = st.kpiBatches.get(b.batch_uuid);
      if (prior) return prior.hash === hash ? (ctx.send(res, 200, { batch_uuid: b.batch_uuid, rows: prior.rows, replayed: true }), true) : (ctx.send(res, 409, ctx.problem(409, "ERR_CONFLICT")), true);
      st.kpiBatches.set(b.batch_uuid, { hash, rows: total });
      const upsert = (store: Record<string, unknown>[], keys: string[], r: Record<string, unknown>) => {
        const cur = store.find((x) => keys.every((k) => x[k] === r[k]));
        if (cur) Object.assign(cur, r);
        else store.push({ ...r });
      };
      rowsOf("brand_rows").forEach((r) => upsert(st.kpi.brand, ["route_code", "brand_code", "month"], { ...(st.kpi.brand.some((x) => x.route_code === r.route_code && x.brand_code === r.brand_code && x.month === r.month) ? {} : { kpi_alloc_mtk: 0 }), ...r })); // a member left out keeps the stored value
      rowsOf("month_rows").forEach((r) => upsert(st.kpi.month, ["route_code", "month"], r));
      rowsOf("programme_rows").forEach((r) => upsert(st.kpi.programme, ["route_code", "programme_code", "month"], r));
      rowsOf("campaign_rows").forEach((r) => upsert(st.kpi.campaign, ["outlet_code", "programme_code", "month"], r));
      rowsOf("campaign_sku_rows").forEach((r) => upsert(st.kpi.campaignSku, ["outlet_code", "programme_code", "month", "sku_code"], r));
      ctx.audit("route_kpi_target", b.batch_uuid, "route_kpi_target.commit", {}, { rows: total, ...counts }, String(b.change_reason));
      return ctx.send(res, 200, { batch_uuid: b.batch_uuid, rows: total, replayed: false }), true;
    }
  }

  // Houses of one territory whose names match after case, spacing and punctuation (listHouseDuplicates) and their merge (mergeHouses).
  if (path === "/v1/admin/geo/house/duplicates" && method === "GET") {
    const key = (n: string) => n.normalize("NFKC").toLowerCase().replace(/[^\p{L}\p{M}\p{N}]+/gu, "");
    const by = new Map<string, Row[]>();
    for (const r of st.tables.geo!.filter((g) => g.level === "house")) {
      const k = `${r.parent_id}\u0000${key(String(r.name))}`;
      if (key(String(r.name)) !== "") by.set(k, [...(by.get(k) ?? []), r]);
    }
    const groups = [...by.values()].filter((m) => m.length > 1).map((m) => {
      const houses = [...m].sort((a, b) => Number(a.id) - Number(b.id));
      return {
        territory_id: Number(houses[0]!.parent_id),
        name_key: key(String(houses[0]!.name)),
        houses: houses.map((h) => ({ id: Number(h.id), code: String(h.code), name: String(h.name), status: h.status, is_active: h.status === "active", zone_count: st.tables.geo!.filter((z) => z.level === "zone" && z.parent_id === h.id).length })),
      };
    });
    return ctx.send(res, 200, { groups }), true;
  }
  if (path === "/v1/admin/geo/house/merge" && method === "POST") {
    if (!canWrite) return ctx.send(res, 403, ctx.problem(403, "ERR_FORBIDDEN")), true;
    const b = (await ctx.readJson(req)) as { keep_id?: number; merge_ids?: number[]; change_reason?: string } | undefined;
    if (!b || !Number.isSafeInteger(b.keep_id) || !Array.isArray(b.merge_ids) || b.merge_ids.length < 1 || b.merge_ids.length > 20 || !reasonOk(b.change_reason)) return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION")), true;
    const houses = st.tables.geo!.filter((g) => g.level === "house");
    const keep = houses.find((h) => h.id === b.keep_id);
    const others = b.merge_ids.map((id) => houses.find((h) => h.id === id));
    if (!keep || others.some((h) => !h)) return ctx.send(res, 404, ctx.problem(404, "ERR_NOT_FOUND")), true;
    if (String(req.headers["if-match"] ?? "").replace(/"/g, "") !== String(keep.version)) return ctx.send(res, 412, ctx.problem(412, "ERR_PRECONDITION_FAILED")), true;
    const key = (n: string) => n.normalize("NFKC").toLowerCase().replace(/[^\p{L}\p{M}\p{N}]+/gu, "");
    if (b.merge_ids.includes(keep.id as number) || others.some((h) => h!.parent_id !== keep.parent_id || key(String(h!.name)) !== key(String(keep.name)))) return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION", { errors: [{ pointer: "/merge_ids", code: "not_duplicates" }] })), true;
    const item = (h: Row) => ({ id: Number(h.id), code: String(h.code), name: String(h.name), status: h.status, is_active: h.status === "active", zone_count: st.tables.geo!.filter((z) => z.level === "zone" && z.parent_id === h.id).length });
    const merged = others.map((h) => {
      const zones = st.tables.geo!.filter((z) => z.level === "zone" && z.parent_id === h!.id);
      for (const z of zones) z.parent_id = keep.id;
      h!.status = "inactive";
      h!.version = Number(h!.version) + 1;
      return { house_id: Number(h!.id), zones_moved: zones.length };
    });
    keep.version = Number(keep.version) + 1;
    ctx.audit("geo_house", Number(keep.id), "geo_house.merge", { merged: b.merge_ids.join(",") }, { kept: String(keep.id) }, b.change_reason!);
    return ctx.send(res, 200, { kept: item(keep), merged }), true;
  }

  if (path === "/v1/admin/outlets/import" && method === "POST") {
    // Mirrors the server's answer (OutletImportApi, push 1b): the same members (creates, updates, unchanged, skipped, errors, warnings, warnings_by_code), the GT
    // default on CREATE only, a blank channel keeps the stored one, the phone repaired here (the portal sends the raw text), identical rows unchanged.
    if (!canWrite) return ctx.send(res, 403, ctx.problem(403, "ERR_FORBIDDEN")), true;
    type R = { code: string | null; name: string; owner_name: string; zone_code: string; cluster: string; channel?: string | null; outlet_kind: string; route_code: string | null; lat: number | null; lng: number | null; contact_number: string | null; address: string | null; sub_channel?: string | null };
    const b = (await ctx.readJson(req)) as { batch_uuid?: string; rows?: R[]; dry_run?: boolean; change_reason?: string; location_confirmed?: boolean; on_row_error?: string } | undefined;
    if (!b || typeof b.batch_uuid !== "string" || !Array.isArray(b.rows) || b.rows.length < 1 || typeof b.dry_run !== "boolean") return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION")), true;
    if (!b.dry_run && !reasonOk(b.change_reason)) return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION", { errors: [{ pointer: "/change_reason", code: "too_short" }] })), true;
    const skip = b.on_row_error === "skip_rows";
    const channels = ["GT", "DCC", "Astha", "RCC", "MT", "HoReCa"];
    const errors: { row: number; column: string; code: string }[] = [];
    const warnings: { row: number; column: string; code: string }[] = [];
    const info = new Set(["phone_repaired", "coordinates_rounded", "channel_derived", "astha_without_tier", "tier_source_kept", "phone_source_kept"]);
    const phoneOf = (raw: string | null): { value: string | null; code?: string } => {
      const t = (raw ?? "").trim();
      if (t === "") return { value: null };
      let d = t.replace(/[\s\-().+]/g, "");
      if (!/^\d+$/.test(d)) return { value: null, code: "phone_unusable" };
      if (d.startsWith("00880")) d = d.slice(2);
      if (d.startsWith("880") && d.length === 13) d = d.slice(2);
      if (d.length === 10 && d.startsWith("1")) d = "0" + d;
      return /^01[3-9]\d{8}$/.test(d) ? { value: d, code: d !== t ? "phone_repaired" : undefined } : { value: null, code: "phone_unusable" };
    };
    const genCode = (r: R) => "gen." + [...`${r.zone_code}|${r.route_code ?? ""}|${r.cluster}|${r.name}|${r.owner_name}`.toLowerCase()].reduce((h, c) => (h * 31 + c.charCodeAt(0)) >>> 0, 7).toString(16).padStart(20, "0");
    const plans: { r: R; fields: Record<string, unknown>; existing: Record<string, unknown> | undefined; changed: boolean }[] = [];
    const bad = new Set<number>();
    const by_channel: Record<string, number> = Object.fromEntries(channels.map((c) => [c, 0]));
    b.rows.forEach((r, i) => {
      const row = i + 1;
      const n = errors.length;
      const code = r.code ?? genCode(r);
      const zone = st.tables.geo!.find((g) => g.level === "zone" && g.code === r.zone_code && g.status === "active");
      if (!zone) errors.push({ row, column: "zone_code", code: "unknown_zone" });
      const cluster = zone ? st.tables.clusters!.find((c) => c.zone_id === zone.id && c.name === r.cluster) : undefined;
      if (zone && !cluster) errors.push({ row, column: "cluster", code: "unknown_cluster" });
      const route = zone && r.route_code ? st.tables.routes!.find((x) => x.code === r.route_code && x.zone_id === zone.id) : null;
      if (zone && r.route_code && !route) errors.push({ row, column: "route_code", code: "unknown_route" });
      const existing = st.tables.outlets!.find((o) => o.code === code);
      if (existing && zone && existing.zone_id !== zone.id) errors.push({ row, column: "code", code: "code_taken" });
      const label = (r.channel ?? "").trim();
      let channel: string | undefined;
      if (label === "") {
        if (existing) channel = String(existing.channel);
        else { channel = "GT"; warnings.push({ row, column: "channel", code: "channel_defaulted" }); }
      } else {
        channel = channels.find((c) => c.toLowerCase() === label.toLowerCase().replace(/[^a-z0-9]/g, "").replace(/channel$/, ""));
        if (!channel) errors.push({ row, column: "channel", code: "unknown_channel" });
      }
      const ph = phoneOf(r.contact_number);
      if (ph.code) warnings.push({ row, column: "contact_number", code: ph.code });
      if (ph.code === "phone_unusable") warnings.push({ row, column: "contact_number", code: "phone_source_kept" });
      if (errors.length > n || !channel || !zone || !cluster) return void bad.add(i);
      by_channel[channel] = (by_channel[channel] ?? 0) + 1;
      const fields: Record<string, unknown> = { code, name: r.name, owner_name: r.owner_name, zone_id: Number(zone.id), cluster_id: Number(cluster.id), channel, outlet_kind: r.outlet_kind };
      if (route || !existing) fields.route_id = route ? Number(route.id) : null;
      if (ph.value || !existing) fields.contact_number = ph.value;
      if (r.address || !existing) fields.address = r.address;
      if (r.lat !== null && r.lng !== null) { fields.lat = r.lat; fields.lng = r.lng; } else if (!existing) { fields.lat = null; fields.lng = null; }
      const changed = !existing || Object.entries(fields).some(([k, v]) => existing[k] !== v);
      plans.push({ r, fields, existing, changed });
    });
    const creates = plans.filter((x) => !x.existing).length;
    const updates = plans.filter((x) => x.existing && x.changed).length;
    const unchanged = plans.length - creates - updates;
    const warnings_by_code: Record<string, number> = {};
    for (const w of warnings) warnings_by_code[w.code] = (warnings_by_code[w.code] ?? 0) + 1;
    const report = { creates, updates, unchanged, skipped: bad.size, by_channel, errors, errors_truncated: false, warnings: warnings.filter((w) => !info.has(w.code)), warnings_truncated: false, warnings_by_code };
    if (b.dry_run) return ctx.send(res, 200, { batch_uuid: b.batch_uuid, rows: b.rows.length, ...report }), true;
    const hash = JSON.stringify([b.rows, b.location_confirmed ?? false, skip]);
    const seen = st.outletImportBatches.get(b.batch_uuid);
    if (seen) return seen.hash === hash ? (ctx.send(res, 200, { batch_uuid: b.batch_uuid, rows: seen.rows, replayed: true }), true) : (ctx.send(res, 409, ctx.problem(409, "ERR_SYNC_BATCH_UUID_REUSED")), true);
    if (errors.length && !skip) return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION", { errors: errors.map((e) => ({ pointer: `body.rows/${e.row - 1}/${e.column}`, code: e.code })) })), true;
    st.outletImportBatches.set(b.batch_uuid, { hash, rows: b.rows.length });
    const now = new Date().toISOString();
    let nextId = Math.max(0, ...st.tables.outlets!.map((o) => Number(o.id))) + 1;
    for (const { r, fields, existing, changed } of plans) {
      if (existing) {
        if (!changed) continue;
        Object.assign(existing, fields);
        existing.version = Number(existing.version) + 1;
        existing.updated_at = now;
      } else st.tables.outlets!.push({ id: nextId++, version: 1, created_at: now, updated_at: now, status: "active", name_bn: null, sub_channel_id: null, geo_class: null, location_confirmed: Boolean(b.location_confirmed) && r.lat !== null, price_type: "outlet", visit_sequence: null, external_ref: null, ...fields });
    }
    ctx.audit("outlet_import", b.batch_uuid, "outlet_import.commit", { rows: 0 }, { rows: b.rows.length, creates, updates, unchanged, skipped: bad.size }, b.change_reason!);
    return ctx.send(res, 200, { batch_uuid: b.batch_uuid, rows: b.rows.length, replayed: false, ...report }), true;
  }

  const plan = /^\/v1\/admin\/sales-plans\/(\d+)$/.exec(path);
  if (plan) {
    const zone = Number(plan[1]);
    if (!st.tables.geo!.some((g) => g.id === zone && g.level === "zone")) return ctx.send(res, 404, ctx.problem(404, "ERR_NOT_FOUND")), true;
    const cur = st.salesPlans[zone] ?? { valid_from: "2026-01-01", sku_ids: [] };
    if (method === "GET") return ctx.send(res, 200, { zone_id: zone, valid_from: cur.valid_from, valid_to: null, sku_ids: cur.sku_ids }), true;
    if (method === "PUT") {
      if (!canWrite) return ctx.send(res, 403, ctx.problem(403, "ERR_FORBIDDEN")), true;
      const b = (await ctx.readJson(req)) as { valid_from?: string; sku_ids?: number[]; change_reason?: string } | undefined;
      if (!b || !Array.isArray(b.sku_ids) || typeof b.valid_from !== "string" || !reasonOk(b.change_reason)) return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION")), true;
      if (b.valid_from < today()) return ctx.send(res, 400, ctx.problem(400, "ERR_MASTER_EFFECTIVE_DATE_PAST")), true;
      if (b.sku_ids.some((s) => !st.tables.skus!.some((k) => k.id === s))) return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION", { errors: [{ pointer: "/sku_ids", code: "unknown" }] })), true;
      st.salesPlans[zone] = { valid_from: b.valid_from, sku_ids: [...b.sku_ids] };
      ctx.audit("sales_plan", zone, "sales_plan.put", { skus: cur.sku_ids.length }, { skus: b.sku_ids.length, valid_from: b.valid_from }, b.change_reason!);
      return ctx.send(res, 200, { zone_id: zone, valid_from: b.valid_from, valid_to: null, sku_ids: b.sku_ids }), true;
    }
  }

  if (path === "/v1/admin/prices" && method === "GET") {
    const q = url.searchParams;
    const on = q.get("valid_on");
    // valid_on: the rows in force that day (valid_to is exclusive); without it, the open rows.
    let items = on ? st.prices.filter((p) => p.valid_from <= on && (p.valid_to === null || p.valid_to > on)) : st.prices.filter((p) => !p.valid_to);
    if (q.get("sku_id")) items = items.filter((p) => p.sku_id === Number(q.get("sku_id")));
    if (q.get("price_type")) items = items.filter((p) => p.price_type === q.get("price_type"));
    return ctx.send(res, 200, { items, next_cursor: null }), true;
  }
  if (path === "/v1/admin/prices/batches" && method === "GET") {
    if (!canWrite) return ctx.send(res, 403, ctx.problem(403, "ERR_FORBIDDEN")), true;
    const want = url.searchParams.get("status") ?? "pending_approval";
    const items = [...st.priceBatches].filter(([, b]) => b.status === want).map(([id, b]) => {
      const [, prices] = JSON.parse(b.hash) as [string, { sku_id: number; price_type: string; amount_mtk: number; per_base_qty?: number }[]];
      return {
        batch_uuid: id, status: b.status, valid_from: b.valid_from, rows: prices.length, max_change_pct: 25, change_reason: b.reason ?? null, submitted_by_user_id: b.by ?? null, submitted_by_name: "Maker Admin",
        submitted_at: "2026-10-24T05:00:00Z", decided_by_user_id: null, decided_by_name: null, decided_at: null, decision_note: null,
        prices: prices.map((p) => {
          const sku = st.tables.skus!.find((k) => k.id === p.sku_id);
          const cur = st.prices.find((x) => x.sku_id === p.sku_id && x.price_type === p.price_type && !x.valid_to);
          return { sku_id: p.sku_id, sku_code: String(sku?.code ?? p.sku_id), sku_name: String(sku?.name ?? ""), price_type: p.price_type, amount_mtk: p.amount_mtk, per_base_qty: p.per_base_qty ?? 1, current_amount_mtk: cur?.amount_mtk ?? null, current_per_base_qty: cur?.per_base_qty ?? null };
        }),
      };
    });
    return ctx.send(res, 200, { items }), true;
  }
  const decision = /^\/v1\/admin\/prices\/batches\/([0-9a-f-]{36})\/decision$/.exec(path);
  if (decision && method === "POST") {
    if (role !== "SUPERADMIN") return ctx.send(res, 403, ctx.problem(403, "ERR_FORBIDDEN")), true;
    const b = st.priceBatches.get(decision[1]!);
    const d = (await ctx.readJson(req)) as { decision?: string; note?: string } | undefined;
    if (!b) return ctx.send(res, 404, ctx.problem(404, "ERR_NOT_FOUND")), true;
    if (!d || (d.decision !== "approve" && d.decision !== "reject")) return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION")), true;
    if (b.status !== "pending_approval") return ctx.send(res, 409, ctx.problem(409, "ERR_REQUEST_STATE")), true;
    if (b.by === userId) return ctx.send(res, 409, ctx.problem(409, "ERR_SEPARATION_OF_DUTIES")), true;
    b.status = d.decision === "approve" ? "published" : "rejected";
    if (b.status === "published") {
      const [, prices] = JSON.parse(b.hash) as [string, { sku_id: number; price_type: string; amount_mtk: number; per_base_qty?: number }[]];
      for (const p of prices) {
        for (const old of st.prices.filter((x) => x.sku_id === p.sku_id && x.price_type === p.price_type && !x.valid_to)) old.valid_to = b.valid_from;
        st.prices.push({ id: st.prices.length + 1, sku_id: p.sku_id, price_type: p.price_type, amount_mtk: p.amount_mtk, per_base_qty: p.per_base_qty ?? 1, valid_from: b.valid_from, valid_to: null });
      }
    }
    ctx.audit("price_batch", decision[1]!, `price_batch.${d.decision}`, { status: "pending_approval" }, { status: b.status }, d.note ?? "");
    return ctx.send(res, 200, { batch_uuid: decision[1], status: b.status, valid_from: b.valid_from, rows: 1 }), true;
  }
  if ((path === "/v1/admin/prices/preview" || path === "/v1/admin/prices") && method === "POST") {
    if (!canWrite) return ctx.send(res, 403, ctx.problem(403, "ERR_FORBIDDEN")), true;
    const b = (await ctx.readJson(req)) as { batch_uuid?: string; valid_from?: string; prices?: { sku_id: number; price_type: string; amount_mtk: number; per_base_qty?: number }[]; change_reason?: string } | undefined;
    if (!b || !b.batch_uuid || !Array.isArray(b.prices) || b.prices.length < 1 || typeof b.valid_from !== "string" || !reasonOk(b.change_reason)) return ctx.send(res, 400, ctx.problem(400, "ERR_VALIDATION")), true;
    if (b.valid_from < today()) return ctx.send(res, 400, ctx.problem(400, "ERR_MASTER_EFFECTIVE_DATE_PAST")), true;
    const changes = b.prices.map((p) => {
      const cur = st.prices.find((x) => x.sku_id === p.sku_id && x.price_type === p.price_type && !x.valid_to);
      return cur ? (cur.amount_mtk === 0 ? (p.amount_mtk === 0 ? 0 : 1) : Math.abs(p.amount_mtk - cur.amount_mtk) / cur.amount_mtk) : 0;
    });
    const maxPct = Math.round(Math.max(0, ...changes) * 10000) / 100;
    if (path.endsWith("/preview")) {
      return ctx.send(res, 200, { batch_uuid: b.batch_uuid, skus_affected: new Set(b.prices.map((p) => p.sku_id)).size, price_types: [...new Set(b.prices.map((p) => p.price_type))], outlets_affected: 120, devices_affected: 8, max_change_pct: maxPct, approval_required: maxPct > 10 }), true;
    }
    const hash = JSON.stringify([b.valid_from, b.prices]);
    const seen = st.priceBatches.get(b.batch_uuid);
    // A retry of the same batch answers the same result; the same id with other prices is a conflict (contract: 409).
    if (seen) return seen.hash === hash ? (ctx.send(res, 201, { items: [], price_list_version: st.priceBatches.size, batch_uuid: b.batch_uuid, status: seen.status, replayed: true }), true) : (ctx.send(res, 409, ctx.problem(409, "ERR_CONFLICT")), true);
    const status = maxPct > 10 ? "pending_approval" : "applied";
    st.priceBatches.set(b.batch_uuid, { hash, status, valid_from: b.valid_from, reason: b.change_reason, by: userId });
    const before: Record<string, number> = {};
    const after: Record<string, number> = {};
    const created: CustomState["prices"] = [];
    for (const p of b.prices) {
      const k = `${p.sku_id}:${p.price_type}`;
      const cur = st.prices.find((x) => x.sku_id === p.sku_id && x.price_type === p.price_type && !x.valid_to);
      if (cur) before[k] = cur.amount_mtk;
      after[k] = p.amount_mtk;
      if (status === "pending_approval") continue; // waits for a second approver: nothing is in force yet
      for (const old of st.prices.filter((x) => x.sku_id === p.sku_id && x.price_type === p.price_type && !x.valid_to)) old.valid_to = b.valid_from;
      const row = { id: st.prices.length + 1, sku_id: p.sku_id, price_type: p.price_type, amount_mtk: p.amount_mtk, per_base_qty: p.per_base_qty ?? 1, valid_from: b.valid_from, valid_to: null };
      st.prices.push(row);
      created.push(row);
    }
    ctx.audit("price_batch", b.batch_uuid, "price_batch.publish", { ...before, status: "none" }, { ...after, status, valid_from: b.valid_from }, b.change_reason!);
    return ctx.send(res, 201, { items: created, price_list_version: st.priceBatches.size, batch_uuid: b.batch_uuid, status, replayed: false }), true;
  }
  return false;
}
