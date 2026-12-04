// Mock of the campaign API (contract 1.53.0: listCampaigns, getCampaign, listCampaignEvents, createCampaign, updateCampaign, submitCampaign, pauseCampaign,
// resumeCampaign, endCampaign, cloneCampaign, simulateCampaign), in memory, reset with /__mock/reset. It models the rules the portal depends on: the
// `discounts` grant (SUPERADMIN and write grants write, others 403, exactly as the offers mock), a campaign is created as a draft (row version 1), an edit
// is a draft only and needs If-Match (a wrong one is 412), a repeat of request_uuid with the same body replays and a different body is 409, the lifecycle
// draft -> approved (publish by a SUPERADMIN who is not the maker) -> paused -> approved -> ended, a refused move is 409 `campaign_state`, and the caps are
// stored with `enforced` always false. The preview prices a line at 1000 mtk per base unit: it only shows the portal how an answer is drawn; the real
// numbers come from the shared rules module on the server (backend AdminCampaignsTest proves them).
import { createHash } from "node:crypto";
import type { IncomingMessage, ServerResponse } from "node:http";
import type { Schemas } from "../src/contract/types";
import { offerAccess, type OfferCaller, type OfferStore } from "./offers";
import { applyLadders, type LadderOffer, type Ref } from "../src/lib/admin/offer-scheme"; // promo-engine-2
import type { Ctx } from "./tables";

type Campaign = Schemas["Campaign"];
type Event = Schemas["CampaignEvent"];
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const CODE = /^[A-Za-z0-9][A-Za-z0-9_-]{0,39}$/;
const DAY = /^\d{4}-\d{2}-\d{2}$/;
const dhakaToday = (): string => new Date(Date.now() + 6 * 3_600_000).toISOString().slice(0, 10);
const chars = (s: string): number => Array.from(s.trim()).length;
const fp = (o: unknown): string => createHash("sha256").update(JSON.stringify(o)).digest("hex");

interface Row { c: Campaign; makers: Set<string>; events: Event[] }
export interface CampaignStore { rows: Row[]; nextId: number; nextEvent: number; ops: Map<string, { fp: string; status: number; body: unknown }> }
export const freshCampaignStore = (): CampaignStore => ({ rows: [], nextId: 1, nextEvent: 1, ops: new Map() });

const NO_LIMITS: Campaign["limits"] = { cap_kind: null, cap_value: null, cap_reset: null, budget_mtk: null, budget_qty_base: null, enforced: false };
type Body = Record<string, unknown>;

function phase(c: Campaign, today: string): Campaign["phase"] {
  if (c.status === "approved") return today < c.valid_from ? "scheduled" : today > c.valid_to ? "ended" : "live";
  return c.status === "pending" ? "pending" : c.status;
}

export async function handleCampaigns(s: CampaignStore, ctx: Ctx, me: OfferCaller, method: string, url: URL, req: IncomingMessage, res: ServerResponse, offers?: OfferStore): Promise<boolean> {
  const m = /^\/v1\/admin\/campaigns(?:\/(simulate|\d+))?(?:\/(events|submit|pause|resume|end|clone))?$/.exec(url.pathname);
  if (!m) return false;
  const { send, problem } = ctx;
  const done = (status: number, body: unknown, headers?: Record<string, string>): true => { send(res, status, body, headers); return true; };
  const bad = (errors: { pointer: string; code: string }[]) => done(400, problem(400, "ERR_VALIDATION", { errors } as never));
  const access = offerAccess(me);
  const sim = m[1] === "simulate";
  const id = m[1] && !sim ? Number(m[1]) : null;
  const sub = m[2] ?? null;
  if (access === "none" || (method !== "GET" && !sim && access !== "w")) return done(403, problem(403, "ERR_FORBIDDEN"));
  const today = dhakaToday();
  const view = (r: Row): Campaign => ({ ...r.c, phase: phase(r.c, today), made_by_you: r.makers.has(me.username) });
  const reasonOk = (v: unknown): boolean => typeof v === "string" && chars(v) >= 10 && chars(v) <= 500;
  const replay = (key: string, print: string): true | null => {
    const seen = s.ops.get(key);
    if (!seen) return null;
    return seen.fp === print ? done(seen.status, seen.body) : done(409, problem(409, "ERR_CONFLICT"));
  };
  const event = (r: Row, kind: Event["event"], from: Event["from_status"], to: Event["to_status"], reason: string) => {
    r.events.unshift({ id: s.nextEvent++, event: kind, from_status: from, to_status: to, actor_id: 1, actor_username: me.username, reason, approval_request_id: null, detail: {}, business_date: today, at: new Date().toISOString() });
  };

  if (sim) {
    if (method !== "POST") return done(405, problem(405 as never, "ERR_NOT_FOUND"));
    const b = (await ctx.readJson(req)) as Body | undefined;
    if (!b || typeof b !== "object") return bad([{ pointer: "", code: "malformed" }]);
    if ((b.outlet_id == null) === (b.route_id == null)) return bad([{ pointer: "body.outlet_id", code: "one_of_outlet_or_route" }]);
    const named = Array.isArray(b.offer_ids) ? (b.offer_ids as number[]) : [];
    if (b.campaign_id == null && b.include_active !== true && named.length === 0) return bad([{ pointer: "body.campaign_id", code: "campaign_or_include_active" }]);
    const lines = Array.isArray(b.lines) ? (b.lines as { sku_id: number; qty_base: number }[]) : [];
    if (lines.length < 1) return bad([{ pointer: "body.lines", code: "out_of_range" }]);
    const rows = lines.map((l) => ({ sku_id: l.sku_id, qty_base: l.qty_base, unit_price_mtk: 1000, price_per_qty: 1, gross_mtk: l.qty_base * 1000, free: false }));
    const gross = rows.reduce((a, l) => a + l.gross_mtk, 0);
    // contract 1.59.0: saved offers named by id (a draft too). The mock prices the LADDERS among them with the portal's port of the shared rule (the golden
    // vectors hold that port to the server's numbers); every mock SKU costs 1.000 taka a base unit and belongs to brand 1.
    const found = named.map((oid) => offers?.rows.find((r) => r.id === oid));
    if (found.some((r) => !r)) return bad([{ pointer: "body.offer_ids", code: "unknown_offer" }]);
    const ladders: LadderOffer[] = found.flatMap((r) => { const v = r!.versions[0]!; return v.offer_type === "ladder" && v.rule ? [{ offerId: r!.id, offerVersionId: v.offer_version_id, groupCode: r!.group_code, additive: v.stacking === "additive", qualifying: v.qualifying as Ref[], rule: v.rule }] : []; });
    const got = applyLadders(ladders, rows.map((l) => ({ skuId: l.sku_id, qtyBase: l.qty_base, grossMtk: l.gross_mtk, refs: [{ product_level: "sku", product_id: l.sku_id }, { product_level: "brand", product_id: 1 }] })), {
      seed: typeof b.memo_uuid === "string" ? b.memo_uuid : null,
      dayPriorQty: Object.fromEntries((Array.isArray(b.day_prior) ? (b.day_prior as { offer_id: number; qty_base: number }[]) : []).flatMap((p) => { const r = offers?.rows.find((x) => x.id === p.offer_id); return r ? [[r.versions[0]!.offer_version_id, p.qty_base]] : []; })),
      capPriorMtk: Object.fromEntries((Array.isArray(b.cap_prior) ? (b.cap_prior as { group_code: string; value_mtk: number }[]) : []).map((p) => [p.group_code, p.value_mtk])),
      prices: Object.fromEntries([1, 2, 3, 4, 5, 6, 7, 8, 9].map((id) => [id, { unitPriceMtk: 1000, pricePerQty: 1 }])),
    });
    const cash = got.filter((r) => r.kind === "offer").reduce((a, r) => a + r.valueMtk, 0);
    const free = got.filter((r) => r.kind === "free_goods").reduce((a, r) => a + r.valueMtk, 0);
    return done(200, {
      date: typeof b.date === "string" ? b.date : today, price_type: b.price_type, lines: rows,
      applied: got.map((r) => ({ line_index: r.lineIndex, offer_id: r.offerId, offer_code: found.find((x) => x!.id === r.offerId)!.code, offer_version_id: r.offerVersionId, kind: r.kind, sku_id: r.skuId ?? 0, qty_base: r.qtyBase, value_mtk: r.valueMtk, basis_qty_base: r.basisQtyBase, tier_no: r.tierNo, prize_no: r.prizeNo, gift_id: r.giftId })),
      totals: { sale_gross_mtk: gross, free_goods_value_mtk: free, cash_discount_mtk: 0, offer_discount_mtk: cash, gross_mtk: gross, raw_mtk: gross - cash, net_mtk: gross - cash, round_adj_mtk: 0 },
      offers_considered: found.map((r) => ({ offer_id: r!.id, code: r!.code, status: r!.status, offer_version_id: r!.versions[0]!.offer_version_id, source: "named", eligible: true })), warnings: [],
    });
  }

  if (id === null) {
    if (method === "GET") {
      const status = url.searchParams.get("status");
      const items = [...s.rows].reverse().filter((r) => !status || r.c.status === status).map(view);
      return done(200, { items, next_cursor: null });
    }
    if (method !== "POST") return done(405, problem(405 as never, "ERR_NOT_FOUND"));
    const b = (await ctx.readJson(req)) as Body | undefined;
    if (!b || typeof b !== "object") return bad([{ pointer: "", code: "malformed" }]);
    const errs: { pointer: string; code: string }[] = [];
    if (typeof b.code !== "string" || !CODE.test(b.code)) errs.push({ pointer: "body.code", code: "pattern" });
    if (typeof b.name_en !== "string" || b.name_en.trim().length < 1) errs.push({ pointer: "body.name_en", code: "required" });
    if (typeof b.valid_from !== "string" || !DAY.test(b.valid_from)) errs.push({ pointer: "body.valid_from", code: "required" });
    if (typeof b.valid_to !== "string" || !DAY.test(b.valid_to)) errs.push({ pointer: "body.valid_to", code: "required" });
    else if (typeof b.valid_from === "string" && b.valid_to < b.valid_from) errs.push({ pointer: "body.valid_to", code: "before_valid_from" });
    if (!reasonOk(b.change_reason)) errs.push({ pointer: "body.change_reason", code: "length" });
    if (typeof b.request_uuid !== "string" || !UUID.test(b.request_uuid)) errs.push({ pointer: "body.request_uuid", code: "pattern" });
    if (errs.length) return bad(errs);
    const key = `create:${b.request_uuid as string}`;
    const hit = replay(key, fp({ ...b, request_uuid: undefined }));
    if (hit) return hit;
    if (s.rows.some((r) => r.c.code === b.code)) return bad([{ pointer: "body.code", code: "duplicate" }]);
    const at = new Date().toISOString();
    const c: Campaign = {
      id: s.nextId++, code: String(b.code), name_en: String(b.name_en), name_bn: (b.name_bn as string | null | undefined) ?? null, valid_from: String(b.valid_from), valid_to: String(b.valid_to),
      status: "draft", phase: "draft", version: 1, cloned_from: null, scope: (b.scope as Campaign["scope"] | undefined) ?? [], products: (b.products as Campaign["products"] | undefined) ?? [], offers: [],
      limits: b.limits ? ({ ...NO_LIMITS, ...(b.limits as object), enforced: false } as Campaign["limits"]) : NO_LIMITS, approval_request_id: null, made_by_you: true, created_at: at, updated_at: at,
    };
    const r: Row = { c, makers: new Set([me.username]), events: [] };
    s.rows.push(r);
    event(r, "create", null, "draft", String(b.change_reason));
    const out = view(r);
    s.ops.set(key, { fp: fp({ ...b, request_uuid: undefined }), status: 201, body: out });
    return done(201, out);
  }

  const row = s.rows.find((r) => r.c.id === id);
  if (!row) return done(404, problem(404, "ERR_NOT_FOUND"));
  if (sub === "events" && method === "GET") return done(200, { items: row.events, next_cursor: null });
  if (sub === null && method === "GET") return done(200, view(row), { ETag: `"${row.c.version}"` });

  if (sub === null && method === "PATCH") {
    const b = (await ctx.readJson(req)) as Body | undefined;
    if (!b || typeof b !== "object") return bad([{ pointer: "", code: "malformed" }]);
    if (!reasonOk(b.change_reason)) return bad([{ pointer: "body.change_reason", code: "length" }]);
    if (typeof b.request_uuid !== "string" || !UUID.test(b.request_uuid)) return bad([{ pointer: "body.request_uuid", code: "pattern" }]);
    const key = `update:${b.request_uuid}`;
    const hit = replay(key, fp({ ...b, request_uuid: undefined, id }));
    if (hit) return hit;
    if (req.headers["if-match"] !== `"${row.c.version}"`) return done(412, problem(412, "ERR_PRECONDITION_FAILED"));
    if (row.c.status !== "draft") return done(409, problem(409, "ERR_REQUEST_STATE", { errors: [{ pointer: "path.id", code: "campaign_not_draft" }] } as never));
    const keys = ["code", "name_en", "name_bn", "valid_from", "valid_to", "scope", "products", "limits"] as const;
    if (!keys.some((k) => b[k] !== undefined)) return bad([{ pointer: "body", code: "no_change" }]);
    for (const k of keys) if (b[k] !== undefined) (row.c as unknown as Body)[k] = k === "limits" ? { ...NO_LIMITS, ...((b[k] as object | null) ?? {}), enforced: false } : b[k];
    row.c.version += 1;
    row.c.updated_at = new Date().toISOString();
    row.makers.add(me.username);
    event(row, "edit", "draft", "draft", String(b.change_reason));
    const out = view(row);
    s.ops.set(key, { fp: fp({ ...b, request_uuid: undefined, id }), status: 200, body: out });
    return done(200, out);
  }

  if (sub && method === "POST") {
    const b = (await ctx.readJson(req)) as Body | undefined;
    if (!b || typeof b !== "object") return bad([{ pointer: "", code: "malformed" }]);
    const reason = b.reason;
    if (!reasonOk(reason)) return bad([{ pointer: "body.reason", code: "length" }]);
    if (typeof b.request_uuid !== "string" || !UUID.test(b.request_uuid)) return bad([{ pointer: "body.request_uuid", code: "pattern" }]);
    const key = `${sub}:${b.request_uuid}`;
    const print = fp({ ...b, request_uuid: undefined, id });
    const hit = replay(key, print);
    if (hit) return hit;
    const from = row.c.status;
    const stateRefusal = () => done(409, problem(409, "ERR_REQUEST_STATE", { errors: [{ pointer: "path.id", code: "campaign_state" }] } as never));
    if (sub === "clone") {
      if (typeof b.code !== "string" || !CODE.test(b.code) || typeof b.valid_from !== "string" || typeof b.valid_to !== "string") return bad([{ pointer: "body.code", code: "pattern" }]);
      if (s.rows.some((r) => r.c.code === b.code)) return bad([{ pointer: "body.code", code: "duplicate" }]);
      const at = new Date().toISOString();
      const c: Campaign = { ...row.c, id: s.nextId++, code: b.code, name_en: typeof b.name_en === "string" ? b.name_en : row.c.name_en, valid_from: b.valid_from, valid_to: b.valid_to, status: "draft", phase: "draft", version: 1, cloned_from: row.c.id, offers: [], approval_request_id: null, created_at: at, updated_at: at };
      const copy: Row = { c, makers: new Set([me.username]), events: [] };
      s.rows.push(copy);
      event(copy, "clone", null, "draft", String(reason));
      const out = view(copy);
      s.ops.set(key, { fp: print, status: 201, body: out });
      return done(201, out);
    }
    let to: Campaign["status"] | null = null;
    if (sub === "submit" && from === "draft") {
      if (me.role !== "SUPERADMIN" || row.makers.has(me.username)) return done(403, problem(403, "ERR_FORBIDDEN", { errors: [{ pointer: "body.reason", code: "maker_is_checker" }] } as never));
      to = "approved";
    } else if (sub === "pause" && from === "approved") to = "paused";
    else if (sub === "resume" && from === "paused") to = "approved";
    else if (sub === "end" && (from === "approved" || from === "paused" || from === "draft")) to = "ended";
    if (!to) return stateRefusal();
    row.c.status = to;
    row.c.version += 1;
    row.c.updated_at = new Date().toISOString();
    event(row, sub === "submit" ? "publish" : sub === "end" && from === "draft" ? "discard" : (sub as Event["event"]), from, to, String(reason));
    const out = view(row);
    s.ops.set(key, { fp: print, status: 200, body: out });
    return done(200, out);
  }
  return done(405, problem(405 as never, "ERR_NOT_FOUND"));
}
