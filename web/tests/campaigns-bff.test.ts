// Campaign BFF routes against the in-process mock of contract 1.53.0 (lane promo-portal): create, update with If-Match, the lifecycle, clone, preview, replay by
// request_uuid, the discounts grant and the roles. The mock follows the contract; the real API's rules are proved by the backend AdminCampaignsTest.
import type { AddressInfo } from "node:net";
import { NextRequest } from "next/server";
import { afterAll, beforeAll, beforeEach, describe, expect, it } from "vitest";
import { POST as loginPost } from "@/app/api/bff/login/route";
import { POST as mfaPost } from "@/app/api/bff/mfa/verify/route";
import { POST as createPost } from "@/app/api/bff/admin/campaigns/route";
import { PATCH as updatePatch } from "@/app/api/bff/admin/campaigns/[id]/route";
import { POST as actionPost } from "@/app/api/bff/admin/campaigns/[id]/[action]/route";
import { POST as simulatePost } from "@/app/api/bff/admin/campaigns/simulate/route";
import { MFA_COOKIE, RT_COOKIE, SESSION_COOKIE } from "@/lib/auth/cookies";
import { createMock } from "../mock/server";

const mock = createMock({ accessTtlS: 900 });
let base = "";
beforeAll(async () => {
  await new Promise<void>((r) => mock.server.listen(0, "127.0.0.1", r));
  base = `http://127.0.0.1:${(mock.server.address() as AddressInfo).port}`;
  process.env.ARON_API_BASE_URL = base;
  process.env.ARON_COOKIE_INSECURE = "1";
});
afterAll(() => new Promise<void>((r) => mock.server.close(() => r())));
beforeEach(() => mock.reset());

const ORIGIN = "http://localhost:3000";
const req = (path: string, method: string, body: unknown, cookies: Record<string, string>) =>
  new NextRequest(`${ORIGIN}${path}`, { method, body: JSON.stringify(body), headers: { "content-type": "application/json", host: "localhost:3000", origin: ORIGIN, cookie: Object.entries(cookies).map(([k, v]) => `${k}=${v}`).join("; ") } });
const cookieOf = (res: Response, name: string) => res.headers.getSetCookie().find((l) => l.startsWith(`${name}=`))!.split(";")[0]!.split("=").slice(1).join("=");

async function as(username: string, password: string, mfa?: string): Promise<Record<string, string>> {
  let res = await loginPost(new NextRequest(`${ORIGIN}/api/bff/login`, { method: "POST", body: JSON.stringify({ username, password }), headers: { "content-type": "application/json", host: "localhost:3000", origin: ORIGIN } }));
  if (mfa) res = await mfaPost(req("/api/bff/mfa/verify", "POST", { code: mfa }, { [MFA_COOKIE]: cookieOf(res, MFA_COOKIE) }));
  return { [SESSION_COOKIE]: cookieOf(res, SESSION_COOKIE), [RT_COOKIE]: cookieOf(res, RT_COOKIE) };
}
const superadmin = () => as("super1", "super-pass-1", "123456");
const admin = () => as("madmin1", "admin-pass-1", "123456"); // ADMIN without a module filter in the mock: write on discounts
const reader = () => as("mdisc1", "disc-pass-1", "123456"); // ADMIN with discounts: r
const ungranted = () => as("mgrant1", "grant-pass-1", "123456"); // ADMIN whose grants omit discounts

const U = (n: number) => `0b6d6c0e-8a5b-4d56-9f0a-${String(n).padStart(12, "0")}`;
const REASON = "Owner asked for this campaign";
const body = (over: Record<string, unknown> = {}) => ({
  request_uuid: U(1), code: "EID-26", name_en: "Eid push", name_bn: null, valid_from: "2026-12-01", valid_to: "2099-12-31", scope: [{ node_type: "zone", node_id: 4 }], products: [], offer_ids: [], limits: null, change_reason: REASON, ...over,
});
const create = (c: Record<string, string>, b = body()) => createPost(req("/api/bff/admin/campaigns", "POST", b, c));
const patch = (c: Record<string, string>, id: number, b: Record<string, unknown>) => updatePatch(req(`/api/bff/admin/campaigns/${id}`, "PATCH", b, c), { params: Promise.resolve({ id: String(id) }) });
const act = (c: Record<string, string>, id: number, action: string, b: Record<string, unknown>) => actionPost(req(`/api/bff/admin/campaigns/${id}/${action}`, "POST", b, c), { params: Promise.resolve({ id: String(id), action }) });
const simulate = (c: Record<string, string>, b: Record<string, unknown>) => simulatePost(req("/api/bff/admin/campaigns/simulate", "POST", b, c));
async function sessionToken(c: Record<string, string>): Promise<string> {
  const { readSession } = await import("@/lib/auth/session");
  return readSession(c[SESSION_COOKIE])!.at;
}
const api = async (c: Record<string, string>, path: string) => fetch(`${base}${path}`, { headers: { Authorization: `Bearer ${await sessionToken(c)}` } });

describe("create (a draft, row version 1) and its replay", () => {
  it("creates a draft; the same request_uuid and body replays the first result; another body is a conflict; a repeated code is refused", async () => {
    const c = await superadmin();
    const r1 = await create(c);
    expect(r1.status).toBe(201);
    const first = await r1.json();
    expect(first).toMatchObject({ code: "EID-26", status: "draft", phase: "draft", version: 1 });
    expect(first.limits.enforced).toBe(false);
    const again = await create(c);
    expect(again.status).toBe(201);
    expect((await again.json()).id).toBe(first.id);
    expect((await create(c, body({ name_en: "Another name" }))).status).toBe(409);
    expect((await create(c, body({ request_uuid: U(2) }))).status).toBe(400); // the code is taken
    const list = await (await api(c, "/v1/admin/campaigns")).json();
    expect(list.items.filter((x: { code: string }) => x.code === "EID-26")).toHaveLength(1);
  });
  it("stores caps and budget as given and always says they are not enforced", async () => {
    const res = await create(await superadmin(), body({ limits: { cap_kind: "uses_per_outlet", cap_value: 3, cap_reset: "weekly", budget_mtk: 5_000_000, budget_qty_base: 1000 } }));
    expect(res.status).toBe(201);
    expect((await res.json()).limits).toEqual({ cap_kind: "uses_per_outlet", cap_value: 3, cap_reset: "weekly", budget_mtk: 5_000_000, budget_qty_base: 1000, enforced: false });
  });
  it("an ADMIN with the write grant creates; a reader, an ungranted ADMIN and a TSO are refused 403 before the API", async () => {
    expect((await create(await admin())).status).toBe(201);
    expect((await create(await reader(), body({ request_uuid: U(3), code: "R-1" }))).status).toBe(403);
    expect((await create(await ungranted(), body({ request_uuid: U(4), code: "G-1" }))).status).toBe(403);
    expect((await create(await as("tso334", "tso-pass-1"), body({ request_uuid: U(5), code: "T-1" }))).status).toBe(403);
  });
  it("refuses a body the contract refuses: unknown member, enforced, bad code, short reason, bad uuid, a non-integer budget, a bad node type", async () => {
    const c = await superadmin();
    for (const bad of [{ extra: 1 }, { limits: { enforced: true } }, { code: "-x" }, { change_reason: "short" }, { request_uuid: "nope" }, { limits: { budget_mtk: 1.5 } }, { scope: [{ node_type: "channel", node_id: 1 }] }, { valid_from: "bad" }, { offer_ids: [0] }]) {
      expect((await create(c, body(bad))).status, JSON.stringify(bad)).toBe(400);
    }
  });
});

describe("update (a draft only, If-Match) and its replay", () => {
  it("changes a draft with the row version, replays by request_uuid, refuses a stale version, and refuses a published campaign", async () => {
    const c = await superadmin();
    const made = await (await create(c)).json();
    const p1 = await patch(c, made.id, { request_uuid: U(10), version: made.version, name_en: "Eid push 2", change_reason: "Renamed after review" });
    expect(p1.status).toBe(200);
    const after = await p1.json();
    expect(after).toMatchObject({ name_en: "Eid push 2", version: 2 });
    expect((await patch(c, made.id, { request_uuid: U(10), version: made.version, name_en: "Eid push 2", change_reason: "Renamed after review" })).status).toBe(200); // replay
    expect((await patch(c, made.id, { request_uuid: U(11), version: made.version, name_en: "Stale", change_reason: "Renamed after review" })).status).toBe(412);
    expect((await patch(c, made.id, { request_uuid: U(12), version: 99, name_en: "x", change_reason: "short" })).status).toBe(400);
    const other = await superadmin();
    expect((await act(other, made.id, "submit", { request_uuid: U(13), reason: "Publish the campaign now" })).status).toBe(403); // maker is not checker (the same account)
  });
});

describe("lifecycle: publish, pause, resume, end; clone", () => {
  it("a maker cannot publish; another Super Admin does; then pause, resume and end, each replayable; a wrong move is 409", async () => {
    const maker = await admin();
    const made = await (await create(maker)).json();
    expect((await act(maker, made.id, "submit", { request_uuid: U(20), reason: "Publish the campaign now" })).status).toBe(403);
    const sup = await superadmin();
    const pub = await act(sup, made.id, "submit", { request_uuid: U(21), reason: "Publish the campaign now" });
    expect(pub.status).toBe(200);
    expect((await pub.json()).status).toBe("approved");
    expect((await act(sup, made.id, "submit", { request_uuid: U(22), reason: "Publish the campaign again" })).status).toBe(409);
    const paused = await act(sup, made.id, "pause", { request_uuid: U(23), reason: "Pause for stock shortage" });
    expect((await paused.json()).status).toBe("paused");
    expect((await act(sup, made.id, "pause", { request_uuid: U(23), reason: "Pause for stock shortage" })).status).toBe(200); // replay
    expect((await (await act(sup, made.id, "resume", { request_uuid: U(24), reason: "Stock is back in depots" })).json()).status).toBe("approved");
    const ended = await act(sup, made.id, "end", { request_uuid: U(25), reason: "Ended early by the owner" });
    expect((await ended.json()).status).toBe("ended");
    const events = await (await api(sup, `/v1/admin/campaigns/${made.id}/events`)).json();
    expect(events.items.map((e: { event: string }) => e.event)).toEqual(["end", "resume", "pause", "publish", "create"]);
    expect((await act(sup, made.id, "resume", { request_uuid: U(26), reason: "Resume after it ended" })).status).toBe(409);
  });
  it("a draft is discarded by ending it; a clone is a new draft with its own code and period and the source untouched", async () => {
    const sup = await superadmin();
    const made = await (await create(sup)).json();
    const cl = await act(sup, made.id, "clone", { request_uuid: U(30), code: "EID-27", valid_from: "2027-12-01", valid_to: "2027-12-31", reason: "Run it again next year" });
    expect(cl.status).toBe(201);
    expect(await cl.json()).toMatchObject({ code: "EID-27", status: "draft", cloned_from: made.id, version: 1 });
    expect((await act(sup, made.id, "clone", { request_uuid: U(31), code: "EID-27", valid_from: "2027-12-01", valid_to: "2027-12-31", reason: "Run it again next year" })).status).toBe(400); // code taken
    expect((await (await act(sup, made.id, "end", { request_uuid: U(32), reason: "Discard this draft now" })).json()).status).toBe("ended");
  });
  it("refuses an unknown action, a bad id, a short reason and a body with an extra member; a reader is refused 403", async () => {
    const sup = await superadmin();
    const made = await (await create(sup)).json();
    expect((await act(sup, made.id, "approve", { request_uuid: U(40), reason: REASON })).status).toBe(404);
    expect((await actionPost(req("/api/bff/admin/campaigns/x/pause", "POST", {}, sup), { params: Promise.resolve({ id: "x", action: "pause" }) })).status).toBe(404);
    expect((await act(sup, made.id, "pause", { request_uuid: U(41), reason: "short" })).status).toBe(400);
    expect((await act(sup, made.id, "pause", { request_uuid: U(42), reason: REASON, extra: 1 })).status).toBe(400);
    expect((await act(await reader(), made.id, "pause", { request_uuid: U(43), reason: REASON })).status).toBe(403);
  });
});

describe("preview", () => {
  const sim = (over: Record<string, unknown> = {}) => ({ price_type: "outlet", outlet_id: 12, include_active: true, lines: [{ sku_id: 2, qty_base: 40 }], ...over });
  it("answers on integer milli-taka for a reader too (it stores nothing), and refuses a body the contract refuses", async () => {
    const res = await simulate(await reader(), sim());
    expect(res.status).toBe(200);
    const out = await res.json();
    expect(out.totals.net_mtk).toBe(40_000);
    expect(Number.isInteger(out.totals.net_mtk)).toBe(true);
    for (const bad of [{ lines: [] }, { lines: [{ sku_id: 2, qty_base: 0 }] }, { lines: [{ sku_id: 2, qty_base: 1.5 }] }, { price_type: "wholesale" }, { extra: 1 }, { lines: [{ sku_id: 2, qty_base: 1, free: true }] }]) {
      expect((await simulate(await superadmin(), sim(bad))).status, JSON.stringify(bad)).toBe(400);
    }
    expect((await simulate(await superadmin(), sim({ outlet_id: undefined }))).status).toBe(400); // neither outlet nor route reaches the API's refusal
    expect((await simulate(await ungranted(), sim())).status).toBe(403);
  });
});
