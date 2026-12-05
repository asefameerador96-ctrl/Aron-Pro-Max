// Mock of the Daily Tracking grid and the Performance Leaderboard (contract 1.69.0, lane national-tracking). Deterministic figures; the
// scope follows the role (a TSO reads one territory, everyone else the whole tree). A node outside the reach is 403, like the server.
import type { Schemas } from "../src/contract/types";
import type { DashCtx } from "./dash";

type Grid = Schemas["TrackingGrid"];
const BRANDS = [{ id: 1, name: "Maxim" }, { id: 2, name: "Avon" }, { id: 3, name: "Sunmoon" }];
const ROUTES = [
  { id: 10351, territory: "Gulshan", name: "Gulshan Route A", code: "10351", t: 101 },
  { id: 10352, territory: "Gulshan", name: "Gulshan Route B", code: "10352", t: 101 },
  { id: 10353, territory: "Banani", name: "Banani Route A", code: "10353", t: 102 },
  { id: 10354, territory: "Mirpur", name: "Mirpur Route A", code: "10354", t: 103 },
  { id: 10355, territory: "Agrabad", name: "Agrabad Route A", code: "10355", t: 201 },
];
const bp = (a: number, t: number) => (t > 0 ? Math.round((a * 10000) / t) : -1);
const band = (v: number) => (v >= 10000 ? 0 : v >= 9000 ? 1 : v >= 8000 ? 2 : 3);

function gridOf(user: DashCtx["user"], body: Record<string, unknown>): Grid {
  const from = String(body.from), to = String(body.to);
  const keep = (Array.isArray(body.brand_ids) ? (body.brand_ids as number[]) : []).map(Number);
  const brands = keep.length ? BRANDS.filter((b) => keep.includes(b.id)) : BRANDS;
  const filter = (body.filter ?? {}) as Record<string, number[] | undefined>;
  const terrs = filter.territory_ids ?? [];
  const routes = ROUTES.filter((r) => (user.role !== "TSO" || r.t === 101) && (terrs.length === 0 || terrs.includes(r.t)));
  const rows = routes.map((r, ri) => ({
    route_id: r.id, territory: r.territory, route_name: r.name, route_code: r.code,
    v: brands.flatMap((b, bi) => {
      const st = 120 * (bi + 1) + ri * 10, sa = Math.round(st * [1.05, 0.95, 0.85, 0.5, 0][(ri + bi) % 5]!);
      const mt = bi === 2 ? 0 : 3 + ri, ma = Math.round(mt * [1, 0.9, 0.5][(ri + bi) % 3]!);
      return [st, sa, bp(sa, st), mt, ma, bp(ma, mt)];
    }),
  }));
  const total = brands.flatMap((_, bi) => {
    const s = [0, 0, 0, 0].map((_x, k) => rows.reduce((acc, r) => acc + r.v[bi * 6 + [0, 1, 3, 4][k]!]!, 0));
    return [s[0]!, s[1]!, bp(s[1]!, s[0]!), s[2]!, s[3]!, bp(s[3]!, s[2]!)];
  });
  const bands = (off: number) => {
    const counts = [0, 0, 0, 0];
    for (const r of rows) counts[band(r.v[off] ?? -1)]! += 1;
    const n = rows.length;
    return { counts, shares: counts.map((c) => (n === 0 ? null : Math.round((c * 10000) / n))) };
  };
  return { from, to, as_of: new Date().toISOString(), working_days: 2, month_working_days: 26, routes: rows.length, brands, rows, total, sales_bands: bands(2), memo_bands: bands(5) };
}

// ------------------------------------------------------------------------------------------------------------------ leaderboard
const WINGS = [{ id: 1, name: "Dhaka" }, { id: 2, name: "Chattogram" }];
const DIVS = [{ id: 11, name: "Dhaka North", wing: 1 }, { id: 12, name: "Dhaka South", wing: 1 }, { id: 21, name: "Chattogram North", wing: 2 }];
const TERRS = [{ id: 101, name: "Gulshan", div: 11 }, { id: 102, name: "Banani", div: 11 }, { id: 103, name: "Mirpur", div: 12 }, { id: 201, name: "Agrabad", div: 21 }];
const ZONES = Array.from({ length: 8 }, (_, i) => ({ id: 1001 + i, name: `Zone ${i + 1}`, terr: TERRS[Math.floor(i / 2)]!.id }));
const FACTOR = [110, 95, 85, 70, 50, 102, 90, 62];
const OPTIONS: Record<string, { code: string; name: string }[]> = {
  category: [{ code: "cigarette", name: "Cigarette" }, { code: "bidi", name: "Bidi" }, { code: "lighter", name: "Lighter" }, { code: "match", name: "Match" }],
  brand: [{ code: "maxim", name: "Maxim" }, { code: "avon", name: "Avon" }],
  variant: [{ code: "maxim-prime", name: "Maxim Prime" }],
  sku: [{ code: "max-r-20", name: "Maxim Regular 20s" }],
};
const termOf = (zid: number) => TERRS.find((t) => t.id === ZONES.find((z) => z.id === zid)!.terr)!;
const divOf = (zid: number) => DIVS.find((d) => d.id === termOf(zid).div)!;
const wingOf = (zid: number) => WINGS.find((w) => w.id === divOf(zid).wing)!;

interface Fig { monthly: number; pace: number; actual: number }
const zoneFig = (z: number, scale: number): Fig => {
  const monthly = (100_000 + z * 2000) * scale;
  const pace = Math.trunc((monthly * 10) / 26);
  return { monthly, pace, actual: Math.trunc((pace * FACTOR[(z - 1001) % 8]!) / 100) };
};
const sum = (a: Fig, b: Fig): Fig => ({ monthly: a.monthly + b.monthly, pace: a.pace + b.pace, actual: a.actual + b.actual });

function view(user: DashCtx["user"], body: Record<string, unknown>): Schemas["LeaderboardView"] | null {
  const level = String(body.level ?? "national");
  const nodeId = body.node_id === undefined || body.node_id === null ? 0 : Number(body.node_id);
  const pl = String(body.product_level ?? "category");
  const options = OPTIONS[pl] ?? OPTIONS.category!;
  const code = typeof body.product_code === "string" && body.product_code ? body.product_code : options[0]!.code;
  const scale = 1 + Math.max(0, options.findIndex((o) => o.code === code));
  const reach = ZONES.filter((z) => user.role !== "TSO" || termOf(z.id).id === 101);
  const inNode = (z: (typeof ZONES)[number]) => level === "national" || (level === "wing" && wingOf(z.id).id === nodeId) || (level === "division" && divOf(z.id).id === nodeId) || (level === "territory" && termOf(z.id).id === nodeId);
  const zs = reach.filter(inNode);
  if (level !== "national" && zs.length === 0) return null;
  const elapsed = 10, dim = 31;
  const node = (id: number, name: string, parent: string | null, ws: typeof ZONES, den: number): Schemas["LbNode"] => {
    const f = ws.reduce((a, z) => sum(a, zoneFig(z.id, scale)), { monthly: 0, pace: 0, actual: 0 });
    const w = ws[0] ? wingOf(ws[0].id).name : null, d = ws[0] ? divOf(ws[0].id).name : null, t = ws[0] ? termOf(ws[0].id).name : null;
    return { id, name, parent, wing: level === "wing" || level === "division" || level === "territory" ? w : null, division: level === "division" || level === "territory" ? d : null, territory: level === "territory" ? t : null, monthly_target: f.monthly, pace_target: f.pace, actual: f.actual, projection: Math.round((f.actual * dim) / elapsed), mtd_bp: bp(f.actual, f.pace), full_bp: bp(f.actual, f.monthly), share_bp: den > 0 ? Math.round((f.actual * 10000) / den) : null };
  };
  const den = zs.reduce((a, z) => a + zoneFig(z.id, scale).actual, 0);
  const self = level === "national" ? { ...node(0, "All Wings", null, zs, 0), wing: null, division: null, territory: null } : node(nodeId, level === "wing" ? WINGS.find((w) => w.id === nodeId)!.name : level === "division" ? DIVS.find((d) => d.id === nodeId)!.name : TERRS.find((t) => t.id === nodeId)!.name, null, zs, 0);
  const group = (lv: string) => {
    const key = (z: (typeof ZONES)[number]) => (lv === "wing" ? wingOf(z.id).id : lv === "division" ? divOf(z.id).id : lv === "territory" ? termOf(z.id).id : z.id);
    const ids = [...new Set(zs.map(key))];
    return ids.map((id) => {
      const ws = zs.filter((z) => key(z) === id);
      const z0 = ws[0]!;
      const name = lv === "wing" ? wingOf(z0.id).name : lv === "division" ? divOf(z0.id).name : lv === "territory" ? termOf(z0.id).name : z0.name;
      const parent = lv === "wing" ? null : lv === "division" ? wingOf(z0.id).name : lv === "territory" ? divOf(z0.id).name : termOf(z0.id).name;
      const n = node(id, name, parent, ws, den);
      return { ...n, wing: lv === "wing" ? null : wingOf(z0.id).name, division: lv === "division" || lv === "wing" ? null : divOf(z0.id).name, territory: lv === "territory" || lv === "division" || lv === "wing" ? null : termOf(z0.id).name };
    });
  };
  const order = ["wing", "division", "territory", "zone"];
  const below = level === "national" ? order.slice(0, 3) : order.slice(order.indexOf(level) + 1);
  return {
    from: String(body.from), to: String(body.to), product_level: pl, product_code: code, level, node: self, levels: below.map((lv) => ({ level: lv as "wing", items: group(lv) })), options,
    elapsed_days: elapsed, days_in_month: dim, working_days: 10, month_working_days: 26, amber_from: 60, blue_from: 80, as_of: new Date().toISOString(),
  };
}

function byProduct(user: DashCtx["user"], body: Record<string, unknown>): Schemas["LbByProduct"] {
  const level = body.level === "territory" ? "territory" : "division";
  const filter = (body.filter ?? {}) as Record<string, number[] | undefined>;
  const nodes = (level === "division" ? DIVS : TERRS).filter((n) => user.role !== "TSO" || ("div" in n ? n.id === 101 : n.id === 11));
  const picked = (level === "division" ? filter.division_ids : filter.territory_ids) ?? [];
  const shown = picked.length ? nodes.filter((n) => picked.includes(n.id)) : nodes;
  const items = shown.map((n, i) => ({
    id: n.id, name: n.name, parent: "wing" in n ? WINGS.find((w) => w.id === n.wing)!.name : DIVS.find((d) => d.id === (n as (typeof TERRS)[number]).div)!.name,
    cells: [1, 2, 3, 4].map((s) => {
      const pace = 100_000 * s * (i + 1), actual = Math.round(pace * [1.2, 0.9, 0.7, 1.0][(i + s) % 4]!);
      return { actual, pace_target: pace, mtd_bp: bp(actual, pace) };
    }),
  }));
  return { from: String(body.from), to: String(body.to), level, total: nodes.length, selected: picked.length, categories: ["cigarette", "bidi", "lighter", "match"], items, as_of: new Date().toISOString() };
}

const XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

export async function handleTracking(x: DashCtx): Promise<boolean> {
  const { path, method, user, send, problem } = x;
  const grid = path === "/v1/dashboards/tracking/route-brand-grid";
  const xlsx = path === "/v1/dashboards/tracking/route-brand-grid/xlsx";
  const lb = path === "/v1/leaderboard/performance";
  const bpd = path === "/v1/leaderboard/by-product";
  if (!(grid || xlsx || lb || bpd) || method !== "POST") return false;
  if (user.role === "BRAND") return send(403, problem(403, "ERR_FORBIDDEN")), true;
  const body = ((await x.body()) as Record<string, unknown> | null) ?? {};
  if (typeof body.from !== "string" || typeof body.to !== "string" || body.from > body.to) return send(400, problem(400, "ERR_VALIDATION")), true;
  if (grid) return send(200, gridOf(user, body)), true;
  if (xlsx) return x.raw(200, XLSX, Buffer.from("PK\u0003\u0004mock"), { "Content-Disposition": `attachment; filename="Daily-Tracking-Dashboard-(${body.from}-to-${body.to}).xlsx"` }), true;
  if (bpd) return send(200, byProduct(user, body)), true;
  const v = view(user, body);
  return v ? (send(200, v), true) : (send(403, problem(403, "ERR_FORBIDDEN")), true);
}
