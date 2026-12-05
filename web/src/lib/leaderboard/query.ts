// The Performance Leaderboard as URL parameters (every view is a shareable link): `m` mode, `from`/`to` the applied window, `pl`/`pc` the
// product level and code, `lv`/`nd` the node being looked at, `tr` the way down to it (`wing:3,division:7`), `bp` the by-product tab, and
// the by-product geography as the comma lists of the Daily Tracking filter. Only known members pass; the server re-checks scope.
import { PRODUCT_LEVELS, type LbMode, type ProductLevel } from "./format";

type Params = Record<string, string | string[] | undefined>;
const first = (v: string | string[] | undefined) => (Array.isArray(v) ? v[0] : v);
const NODE_LEVELS = ["wing", "division", "territory"] as const;
export type NodeLevel = (typeof NODE_LEVELS)[number];
export interface Crumb {
  level: NodeLevel;
  id: number;
}
export interface LbParams {
  mode: LbMode;
  productLevel: ProductLevel;
  productCode: string | undefined;
  level: "national" | NodeLevel;
  nodeId: number | undefined;
  trail: Crumb[];
  tab: "division" | "territory";
}

const isNodeLevel = (s: string): s is NodeLevel => (NODE_LEVELS as readonly string[]).includes(s);
const posInt = (s: string | undefined) => (s !== undefined && /^[0-9]{1,15}$/.test(s) && Number(s) > 0 ? Number(s) : undefined);

export function parseLb(sp: Params): LbParams {
  const m = first(sp.m);
  const mode: LbMode = m === "full" || m === "vol" ? m : "mtd";
  const pl = first(sp.pl);
  const productLevel = (PRODUCT_LEVELS as readonly string[]).includes(pl ?? "") ? (pl as ProductLevel) : "category";
  const pc = first(sp.pc);
  const productCode = pc !== undefined && /^[a-z0-9_-]{1,40}$/i.test(pc) ? pc : undefined;
  const lv = first(sp.lv) ?? "";
  const nodeId = posInt(first(sp.nd));
  const trail: Crumb[] = [];
  for (const part of (first(sp.tr) ?? "").split(",")) {
    const [l, i] = part.split(":");
    const id = posInt(i);
    if (l && isNodeLevel(l) && id !== undefined && trail.length < 3) trail.push({ level: l, id });
  }
  const named = isNodeLevel(lv) && nodeId !== undefined;
  return { mode, productLevel, productCode, level: named ? lv : "national", nodeId: named ? nodeId : undefined, trail: named ? trail : [], tab: first(sp.bp) === "territory" ? "territory" : "division" };
}

/** The link of a view: the applied window and settings of `p`, with `over` replacing members (undefined removes one). */
export function lbHref(base: string, window: { from: string; to: string }, p: LbParams, over: Record<string, string | undefined> = {}, geo: URLSearchParams | null = null): string {
  const cur: Record<string, string | undefined> = {
    from: window.from, to: window.to, m: p.mode === "mtd" ? undefined : p.mode, pl: p.productLevel === "category" ? undefined : p.productLevel, pc: p.productCode,
    lv: p.level === "national" ? undefined : p.level, nd: p.nodeId === undefined ? undefined : String(p.nodeId),
    tr: p.trail.length > 0 ? p.trail.map((c) => `${c.level}:${c.id}`).join(",") : undefined, bp: p.tab === "division" ? undefined : p.tab,
  };
  const q = new URLSearchParams();
  for (const [k, v] of Object.entries({ ...cur, ...over })) if (v !== undefined && v !== "") q.set(k, v);
  if (geo) for (const [k, v] of geo) q.set(k, v);
  return `${base}?${q.toString()}`;
}
