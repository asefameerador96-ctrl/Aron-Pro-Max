// Mock of the outlet audience API (contract 1.57.0: listAudienceMeasures, listAudiences, previewAudience, getAudience, putAudience,
// listAudienceMembers), in memory, reset with /__mock/reset. It models the rules the portal depends on: the `discounts` grant (SUPERADMIN and write
// grants write, a read grant reads and previews, others 403, exactly as the offers mock), a write appends a version and needs If-Match ("0" creates,
// a stale value is 412), a repeat of request_uuid with the same body replays (`replayed: true`) and a different body is 409, and under
// `approvalRequired` (off by default, as the direct policy) a write waits as a request instead of being stored.
//
// The membership run: the real server job computes it a few minutes after the version is written. Here a new version has `run: null` until the job
// is run by hand with POST /__mock/audience-job (runAudienceJob), so a test shows both states without a clock. It is NOT tied to the number of
// reads: one visit of the portal reads an audience several times (the page, its refresh after a save, the prefetch of the edit link).
// The seed holds one audience of each state.
//
// The "sales" the rules are judged on are a small fixed table (base units per month, the same every month except where noted), over the active
// outlets of mock/master-seed.ts (1, 2, 3, 5): it only shows the portal how an answer is drawn. Brand 6 answers `mixed_units` on purpose.
import { createHash } from "node:crypto";
import type { IncomingMessage, ServerResponse } from "node:http";
import type { Schemas } from "../src/contract/types";
import { offerAccess, type OfferCaller } from "./offers";
import type { Ctx } from "./tables";

type Version = Schemas["AudienceVersion"];
type Leaf = Schemas["AudienceLeaf"];
type Tree = Schemas["AudienceTree"];
type Member = Schemas["AudienceMember"];
type Run = Schemas["AudienceRun"];
type OfferRef = Schemas["AudienceOfferRef"];
type Catalogue = Schemas["AudienceMeasureCatalogue"];
type WriteResult = Schemas["AudienceWriteResult"];

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const KEY = /^[a-z][a-z0-9_]{1,39}$/;
const chars = (s: string): number => Array.from(s.trim()).length;
const fp = (o: unknown): string => createHash("sha256").update(JSON.stringify(o)).digest("hex");

const CATALOGUE: Catalogue = {
  measures: [
    { code: "brand_qty", unit: "base_qty", id_kind: "brand", modes: ["every_month", "total"], label_en: "Quantity bought of chosen brands", label_bn: "বাছাই করা ব্র্যান্ডের কেনা পরিমাণ" },
    { code: "sku_qty", unit: "base_qty", id_kind: "sku", modes: ["every_month", "total"], label_en: "Quantity bought of chosen products", label_bn: "বাছাই করা পণ্যের কেনা পরিমাণ" },
  ],
  max_leaves: 4, max_ids: 20, max_lookback_months: 6,
};

/** The fixed sales table: outlet -> SKU -> base units a month. `k` counts months back from the latest one (0 = the latest). Outlet 2 began
 *  buying SKU 2 two months ago, so "every month" and "in total" differ for it on a window of three months or more. */
const ACTIVE_OUTLETS = [1, 2, 3, 5] as const;
const BRAND_SKUS: Record<number, number[]> = { 5: [1, 2] };
const KNOWN_BRANDS = [5, 6];
const KNOWN_SKUS = [1, 2];
function sold(outlet: number, sku: number, k: number): number {
  if (outlet === 1) return sku === 2 ? 200 : 0;
  if (outlet === 2) return sku === 1 ? 60 : sku === 2 ? (k >= 2 ? 0 : 40) : 0;
  if (outlet === 3) return sku === 1 ? 20 : 0;
  return 0;
}

/** First day of the Dhaka month a window ends before: the current month from day 2, 02:00 Dhaka time; the previous month before that. */
function asOfMonth(now: Date = new Date()): string {
  const d = new Date(now.getTime() + 6 * 3_600_000 - (26 * 3_600_000)); // shift so the month turns on day 2 at 02:00 Dhaka time
  return `${d.getUTCFullYear()}-${String(d.getUTCMonth() + 1).padStart(2, "0")}-01`;
}
function monthsBefore(ymd: string, n: number): string {
  const index = Number(ymd.slice(0, 4)) * 12 + (Number(ymd.slice(5, 7)) - 1) - n;
  return `${Math.trunc(index / 12)}-${String((index % 12) + 1).padStart(2, "0")}-01`;
}

interface Evaluation { members: Member[]; mixedUnits: boolean }
function evaluate(tree: Tree, n: number): Evaluation {
  if (tree.items.some((l) => l.measure === "brand_qty" && l.ids.includes(6))) return { members: [], mixedUnits: true };
  const members: Member[] = [];
  for (const outlet of ACTIVE_OUTLETS) {
    const leaves = tree.items.map((leaf, i) => {
      const skus = leaf.measure === "sku_qty" ? leaf.ids : leaf.ids.flatMap((b) => BRAND_SKUS[b] ?? []);
      const months = Array.from({ length: n }, (_, j) => skus.reduce((a, sku) => a + sold(outlet, sku, n - 1 - j), 0)); // oldest first
      return { i, months, total: months.reduce((a, b) => a + b, 0) };
    });
    const ok = tree.items.every((leaf, i) => (leaf.mode === "every_month" ? leaves[i]!.months.every((m) => m >= leaf.threshold) : leaves[i]!.total >= leaf.threshold));
    if (ok) members.push({ outlet_id: outlet, evidence: { n, leaves } });
  }
  return { members, mixedUnits: false };
}

interface Row { v: Version; /** True once the membership job has run for the version: readers see its run from then on. */ ready: boolean; members: Member[]; /** A seeded version that stays without a run (the job skips it). */ hold?: boolean }
export interface AudienceStore {
  rows: Row[];
  nextVersionId: number;
  nextApprovalId: number;
  /** Keys with a write waiting for approval (the key may not exist yet). */
  pending: Map<string, number>;
  ops: Map<string, { fp: string; body: WriteResult }>;
  /** True = the approval policy of `audience_publish` is not direct: a write waits as a request. */
  approvalRequired: boolean;
}

function runOf(tree: Tree, n: number, at: string): { run: Run; members: Member[] } {
  const asOf = asOfMonth();
  const base = { as_of_month: asOf, window_from: monthsBefore(asOf, n), window_to: asOf, evaluated_outlets: ACTIVE_OUTLETS.length, watermark_at: at, created_at: at };
  const e = evaluate(tree, n);
  if (e.mixedUnits) return { run: { ...base, status: "refused", refusal_code: "mixed_units", member_count: 0 }, members: [] };
  return { run: { ...base, status: "complete", refusal_code: null, member_count: e.members.length }, members: e.members };
}

export function freshAudienceStore(): AudienceStore {
  const s: AudienceStore = { rows: [], nextVersionId: 1, nextApprovalId: 9001, pending: new Map(), ops: new Map(), approvalRequired: false };
  const seed = (key: string, version: number, label_en: string, label_bn: string | null, leaf: Leaf, n: number, at: string, state: "run" | "hold") => {
    const v: Version = { audience_version_id: s.nextVersionId++, key, version, label_en, label_bn, tree: { op: "all", items: [leaf] }, lookback_months: n, change_reason: "Seed audience for the portal mock", created_by: 1, created_at: at, approval_request_id: null, run: null };
    const row: Row = { v, ready: state === "run", members: [] };
    if (state === "hold") row.hold = true;
    else ({ run: v.run, members: row.members } = runOf(v.tree, n, at));
    s.rows.push(row);
  };
  // complete: outlets 1 and 2 bought at least 60 sticks of Max Royal in each of the last 3 months
  seed("maxr_loyal", 1, "Loyal Max Royal buyers", "ম্যাক্স রয়্যালের নিয়মিত ক্রেতা", { measure: "brand_qty", ids: [5], mode: "every_month", threshold: 60 }, 3, "2026-11-03T05:00:00.000Z", "run");
  // version 1 complete (outlet 1: 30 packets in 3 months), version 2 still waiting for its run
  seed("maxr20_big", 1, "Big Max Royal 20s buyers", null, { measure: "sku_qty", ids: [2], mode: "total", threshold: 400 }, 3, "2026-11-04T05:00:00.000Z", "run");
  seed("maxr20_big", 2, "Big Max Royal 20s buyers", null, { measure: "sku_qty", ids: [2], mode: "total", threshold: 600 }, 3, "2026-11-20T05:00:00.000Z", "hold");
  // refused: the SKUs sold under the brand do not share a base unit
  seed("value_mixed", 1, "Value Gold buyers", "ভ্যালু গোল্ডের ক্রেতা", { measure: "brand_qty", ids: [6], mode: "total", threshold: 100 }, 2, "2026-11-05T05:00:00.000Z", "run");
  return s;
}

/** The membership job (POST /__mock/audience-job): every version that waits for its run gets it, except a seeded one on hold. Returns how many. */
export function runAudienceJob(s: AudienceStore): number {
  const waiting = s.rows.filter((r) => !r.ready && !r.hold);
  for (const r of waiting) r.ready = true;
  return waiting.length;
}

/** Scope errors of an offer write that names audiences (AdminOffers): one audience at most, and its run must be complete. */
export function audienceScopeErrors(s: AudienceStore, scope: unknown): { pointer: string; code: string }[] {
  if (!Array.isArray(scope)) return [];
  const errs: { pointer: string; code: string }[] = [];
  let seen = 0;
  scope.forEach((node, i) => {
    const n = node as { node_type?: unknown; node_id?: unknown };
    if (n.node_type !== "audience") return;
    seen += 1;
    const row = s.rows.find((r) => r.v.audience_version_id === n.node_id);
    if (seen > 1) errs.push({ pointer: `body.scope[${i}]`, code: "one_audience_only" });
    else if (!row) errs.push({ pointer: `body.scope[${i}]`, code: "not_found" });
    else if (!row.ready || row.v.run?.status !== "complete") errs.push({ pointer: `body.scope[${i}]`, code: "audience_not_ready" });
  });
  return errs;
}

type Body = Record<string, unknown>;
type Err = { pointer: string; code: string };

function treeErrors(tree: unknown, lookback: unknown): Err[] {
  const errs: Err[] = [];
  if (!Number.isInteger(lookback) || (lookback as number) < 1 || (lookback as number) > CATALOGUE.max_lookback_months) errs.push({ pointer: "body.lookback_months", code: "out_of_range" });
  const t = tree as { op?: unknown; items?: unknown } | null;
  if (!t || typeof t !== "object" || Object.keys(t).some((k) => k !== "op" && k !== "items") || t.op !== "all" || !Array.isArray(t.items) || t.items.length < 1 || t.items.length > CATALOGUE.max_leaves) {
    errs.push({ pointer: "body.tree", code: "invalid" });
    return errs;
  }
  t.items.forEach((raw, i) => {
    const leaf = raw as Body | null;
    const at = `body.tree.items[${i}]`;
    if (!leaf || typeof leaf !== "object" || Object.keys(leaf).some((k) => !["measure", "ids", "mode", "threshold"].includes(k))) return void errs.push({ pointer: at, code: "invalid" });
    if (leaf.measure !== "brand_qty" && leaf.measure !== "sku_qty") errs.push({ pointer: `${at}.measure`, code: "invalid" });
    if (leaf.mode !== "every_month" && leaf.mode !== "total") errs.push({ pointer: `${at}.mode`, code: "invalid" });
    if (!Number.isInteger(leaf.threshold) || (leaf.threshold as number) < 1) errs.push({ pointer: `${at}.threshold`, code: "out_of_range" });
    const ids = leaf.ids;
    if (!Array.isArray(ids) || ids.length < 1 || ids.length > CATALOGUE.max_ids || ids.some((x) => !Number.isInteger(x) || x < 1) || new Set(ids).size !== ids.length) errs.push({ pointer: `${at}.ids`, code: "invalid" });
    else if (ids.some((x) => !(leaf.measure === "sku_qty" ? KNOWN_SKUS : KNOWN_BRANDS).includes(x as number))) errs.push({ pointer: `${at}.ids`, code: "not_found" });
  });
  return errs;
}

export async function handleAudiences(s: AudienceStore, ctx: Ctx, me: OfferCaller, method: string, url: URL, req: IncomingMessage, res: ServerResponse, offersNaming: (versionId: number) => OfferRef[] = () => []): Promise<boolean> {
  const m = /^\/v1\/admin\/(?:audience-measures|audiences(?:\/([a-z][a-z0-9_]{1,39}))?(?:\/versions\/(\d+)\/members)?)$/.exec(url.pathname);
  if (!m) return false;
  const { send, problem } = ctx;
  const done = (status: number, body: unknown, headers?: Record<string, string>): true => { send(res, status, body, headers); return true; };
  const bad = (errors: Err[]) => done(400, problem(400, "ERR_VALIDATION", { errors } as never));
  const access = offerAccess(me);
  const key = m[1] ?? null;
  const memberVersion = m[2] ? Number(m[2]) : null;
  const preview = key === "preview" && method === "POST" && memberVersion === null;
  // every level outside the admin portal is refused (members and volumes are not reach-filtered); a write needs the write grant, the preview reads
  if (access === "none" || (method !== "GET" && !preview && access !== "w")) return done(403, problem(403, "ERR_FORBIDDEN"));
  const limitOf = (): number => Math.min(Math.max(Number(url.searchParams.get("limit") ?? 50) || 50, 1), 200);
  const startOf = (): number => Number((url.searchParams.get("cursor") ?? "c0").replace(/^c/, "")) || 0;
  const versionsOf = (k: string): Row[] => s.rows.filter((r) => r.v.key === k).sort((a, b) => b.v.version - a.v.version);
  /** The run a reader sees: none while the version waits for the job (see the header). */
  const shown = (r: Row): Version => ({ ...r.v, run: r.ready ? r.v.run : null });

  if (url.pathname === "/v1/admin/audience-measures") return method === "GET" ? done(200, CATALOGUE) : done(405, problem(405 as never, "ERR_NOT_FOUND"));

  if (preview) {
    const b = (await ctx.readJson(req)) as Body | undefined;
    if (!b || typeof b !== "object" || Object.keys(b).some((k) => k !== "tree" && k !== "lookback_months")) return bad([{ pointer: "body", code: "malformed" }]);
    const errs = treeErrors(b.tree, b.lookback_months);
    if (errs.length) return bad(errs);
    const e = evaluate(b.tree as Tree, b.lookback_months as number);
    if (e.mixedUnits) return bad([{ pointer: "body.tree", code: "mixed_units" }]);
    return done(200, { as_of_month: asOfMonth(), member_count: e.members.length, evaluated_outlets: ACTIVE_OUTLETS.length, watermark_at: new Date().toISOString(), sample: e.members.slice(0, 50) });
  }

  if (key === null) {
    if (method !== "GET") return done(405, problem(405 as never, "ERR_NOT_FOUND"));
    const versionId = url.searchParams.get("version_id");
    if (versionId !== null) {
      const row = s.rows.find((r) => String(r.v.audience_version_id) === versionId);
      const items = row ? [{ key: row.v.key, latest_version: versionsOf(row.v.key)[0]!.v.version, version: shown(row), pending_approval_request_id: s.pending.get(row.v.key) ?? null }] : [];
      return done(200, { items, next_cursor: null, approval_required: s.approvalRequired });
    }
    const keys = [...new Set(s.rows.map((r) => r.v.key))].sort();
    const start = startOf();
    const limit = limitOf();
    const items = keys.slice(start, start + limit).map((k) => {
      const latest = versionsOf(k)[0]!;
      return { key: k, latest_version: latest.v.version, version: shown(latest), pending_approval_request_id: s.pending.get(k) ?? null };
    });
    return done(200, { items, next_cursor: start + limit < keys.length ? `c${start + limit}` : null, approval_required: s.approvalRequired });
  }

  const versions = versionsOf(key);

  if (memberVersion !== null) {
    if (method !== "GET") return done(405, problem(405 as never, "ERR_NOT_FOUND"));
    const row = versions.find((r) => r.v.version === memberVersion);
    if (!row) return done(404, problem(404, "ERR_NOT_FOUND"));
    const all = shown(row).run?.status === "complete" ? row.members : [];
    const start = startOf();
    const limit = limitOf();
    return done(200, { items: all.slice(start, start + limit), next_cursor: start + limit < all.length ? `c${start + limit}` : null });
  }

  if (method === "GET") {
    if (versions.length === 0) return done(404, problem(404, "ERR_NOT_FOUND"));
    const latest = versions[0]!.v.version;
    return done(200, { key, latest_version: latest, pending_approval_request_id: s.pending.get(key) ?? null, approval_required: s.approvalRequired, versions: versions.map((r) => ({ ...shown(r), offers: offersNaming(r.v.audience_version_id) })) }, { ETag: `"${latest}"` });
  }

  if (method !== "PUT") return done(405, problem(405 as never, "ERR_NOT_FOUND"));
  const b = (await ctx.readJson(req)) as Body | undefined;
  if (!b || typeof b !== "object") return bad([{ pointer: "body", code: "malformed" }]);
  const errs: Err[] = [];
  if (Object.keys(b).some((k) => !["request_uuid", "label_en", "label_bn", "tree", "lookback_months", "change_reason"].includes(k))) errs.push({ pointer: "body", code: "unknown_member" });
  if (!KEY.test(key)) errs.push({ pointer: "path.key", code: "pattern" });
  if (typeof b.request_uuid !== "string" || !UUID.test(b.request_uuid)) errs.push({ pointer: "body.request_uuid", code: "pattern" });
  if (typeof b.label_en !== "string" || chars(b.label_en) < 1 || chars(b.label_en) > 80) errs.push({ pointer: "body.label_en", code: "length" });
  if (b.label_bn != null && (typeof b.label_bn !== "string" || chars(b.label_bn) < 1 || chars(b.label_bn) > 80)) errs.push({ pointer: "body.label_bn", code: "length" });
  if (typeof b.change_reason !== "string" || chars(b.change_reason) < 10 || chars(b.change_reason) > 500) errs.push({ pointer: "body.change_reason", code: "length" });
  errs.push(...treeErrors(b.tree, b.lookback_months));
  if (errs.length) return bad(errs);
  const opKey = b.request_uuid as string;
  const print = fp({ ...b, request_uuid: undefined, key, maker: me.username });
  const seen = s.ops.get(opKey);
  if (seen) return seen.fp === print ? done(200, { ...seen.body, replayed: true }) : done(409, problem(409, "ERR_CONFLICT"));
  const latest = versions[0]?.v.version ?? 0;
  const ifMatch = req.headers["if-match"];
  if (typeof ifMatch !== "string" || !/^"[0-9]{1,10}"$/.test(ifMatch)) return bad([{ pointer: "header.If-Match", code: "required" }]);
  if (ifMatch !== `"${latest}"`) return done(412, problem(412, "ERR_PRECONDITION_FAILED"));
  const tree = b.tree as Tree;
  const n = b.lookback_months as number;
  if (evaluate(tree, n).mixedUnits) return bad([{ pointer: "body.tree", code: "mixed_units" }]); // the server counts the members once for the summary
  let out: WriteResult;
  if (s.approvalRequired) {
    const approval = s.nextApprovalId++;
    s.pending.set(key, approval);
    out = { status: "pending_approval", version: null, audience_version_id: null, approval_request_id: approval, replayed: false };
  } else {
    const at = new Date().toISOString();
    const v: Version = { audience_version_id: s.nextVersionId++, key, version: latest + 1, label_en: String(b.label_en).trim(), label_bn: typeof b.label_bn === "string" ? b.label_bn.trim() : null, tree, lookback_months: n, change_reason: String(b.change_reason).trim(), created_by: 1, created_at: at, approval_request_id: null, run: null };
    const computed = runOf(tree, n, at);
    v.run = computed.run;
    s.rows.push({ v, ready: false, members: computed.members });
    ctx.audit("audience_def", key, latest === 0 ? "create" : "revise", { version: latest }, { version: v.version }, v.change_reason);
    out = { status: "committed", version: v.version, audience_version_id: v.audience_version_id, approval_request_id: null, replayed: false };
  }
  s.ops.set(opKey, { fp: print, body: out });
  return done(200, out);
}
