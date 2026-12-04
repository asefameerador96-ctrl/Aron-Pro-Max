// Audience BFF routes against the in-process mock of contract 1.57.0 (lane audience-rules): create with If-Match "0", the next version with If-Match,
// replay by request_uuid, the preview, the discounts grant and the roles, the approval answer, the run that appears after the write, the members,
// and a programme whose scope names an audience version. The mock follows the contract; the real API's rules are proved by the backend tests.
import type { AddressInfo } from "node:net";
import { NextRequest } from "next/server";
import { afterAll, beforeAll, beforeEach, describe, expect, it } from "vitest";
import { POST as loginPost } from "@/app/api/bff/login/route";
import { POST as mfaPost } from "@/app/api/bff/mfa/verify/route";
import { POST as createPost } from "@/app/api/bff/admin/audiences/route";
import { PUT as versionPut } from "@/app/api/bff/admin/audiences/[key]/route";
import { POST as previewPost } from "@/app/api/bff/admin/audiences/preview/route";
import { POST as offerPost } from "@/app/api/bff/admin/offers/route";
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
const reader = () => as("mdisc1", "disc-pass-1", "123456"); // ADMIN with discounts: r
const ungranted = () => as("mgrant1", "grant-pass-1", "123456"); // ADMIN whose grants omit discounts
const tso = () => as("tso334", "tso-pass-1");

const U = (n: number) => `0b6d6c0e-8a5b-4d56-9f0a-${String(n).padStart(12, "0")}`;
const REASON = "Owner asked for this audience";
const TREE = { op: "all", items: [{ measure: "brand_qty", ids: [5], mode: "every_month", threshold: 60 }] };
const content = (over: Record<string, unknown> = {}) => ({ request_uuid: U(1), label_en: "Steady buyers", label_bn: null, tree: TREE, lookback_months: 3, change_reason: REASON, ...over });
const create = (c: Record<string, string>, b: Record<string, unknown> = { key: "steady", ...content() }) => createPost(req("/api/bff/admin/audiences", "POST", b, c));
const put = (c: Record<string, string>, key: string, b: Record<string, unknown>) => versionPut(req(`/api/bff/admin/audiences/${key}`, "PUT", b, c), { params: Promise.resolve({ key }) });
const preview = (c: Record<string, string>, b: Record<string, unknown>) => previewPost(req("/api/bff/admin/audiences/preview", "POST", b, c));
async function sessionToken(c: Record<string, string>): Promise<string> {
  const { readSession } = await import("@/lib/auth/session");
  return readSession(c[SESSION_COOKIE])!.at;
}
/** The membership job of the mock (the real one runs a few minutes after a version is written). */
const runJob = async () => (await fetch(`${base}/__mock/audience-job`, { method: "POST" })).json();
const api = async (c: Record<string, string>, path: string) => fetch(`${base}${path}`, { headers: { Authorization: `Bearer ${await sessionToken(c)}` } });
const offer = (c: Record<string, string>, scope: unknown[], n = 50) => offerPost(req("/api/bff/admin/offers", "POST", {
  request_uuid: U(n), code: `AUD-${n}`, group_code: `AUD-${n}`, offer_type: "pct_discount", level: "line", title_en: "Audience offer", title_bn: null, valid_from: "2026-12-15", valid_to: "2099-12-31",
  threshold_qty_base: null, discount_bp: 500, discount_mtk_per_unit: null, reward_sku_id: null, reward_qty_base: null, qualifying: [{ product_level: "sku", product_id: 2 }], scope, stacking: "exclusive", change_reason: "Owner asked for this offer",
}, c));

describe("create (version 1) and its replay", () => {
  it("publishes version 1 under the direct policy; the same request replays; another body is a conflict; a taken key is stale", async () => {
    const c = await superadmin();
    const r1 = await create(c);
    expect(r1.status).toBe(200);
    const first = await r1.json();
    expect(first).toMatchObject({ status: "committed", version: 1, approval_request_id: null, replayed: false });
    const again = await (await create(c)).json();
    expect(again).toMatchObject({ status: "committed", version: 1, audience_version_id: first.audience_version_id, replayed: true });
    expect((await create(c, { key: "steady", ...content({ label_en: "Another name" }) })).status).toBe(409);
    expect((await create(c, { key: "steady", ...content({ request_uuid: U(2) }) })).status).toBe(412); // If-Match "0" on a key that exists
    const list = await (await api(c, "/v1/admin/audiences")).json();
    expect(list.items.filter((x: { key: string }) => x.key === "steady")).toHaveLength(1);
    expect(list.approval_required).toBe(false);
  });
  it("the membership is being calculated until the job has run (however often it is read) and ready after it, with the members and their figures", async () => {
    const c = await superadmin();
    await create(c);
    const d1 = await (await api(c, "/v1/admin/audiences/steady")).json();
    expect(d1.versions[0].run).toBeNull();
    const pending = await (await api(c, "/v1/admin/audiences/steady/versions/1/members")).json();
    expect(pending.items).toEqual([]);
    expect((await (await api(c, "/v1/admin/audiences/steady")).json()).versions[0].run).toBeNull(); // reading again does not compute it
    expect(await runJob()).toEqual({ computed: 1 });
    const second = await api(c, "/v1/admin/audiences/steady");
    expect(second.headers.get("etag")).toBe('"1"');
    const d2 = await second.json();
    expect(d2.versions[0].run).toMatchObject({ status: "complete", member_count: 2, evaluated_outlets: 4 });
    expect(d2.versions[0].run.as_of_month).toMatch(/^\d{4}-\d{2}-01$/);
    const members = await (await api(c, "/v1/admin/audiences/steady/versions/1/members")).json();
    expect(members.items.map((m: { outlet_id: number }) => m.outlet_id)).toEqual([1, 2]);
    expect(members.items[0].evidence).toEqual({ n: 3, leaves: [{ i: 0, months: [200, 200, 200], total: 600 }] });
  });
  it("answers pending_approval when the policy needs a checker: nothing is stored and the list shows the waiting request", async () => {
    const c = await superadmin();
    mock.state.audiences.approvalRequired = true;
    const r = await create(c);
    expect(r.status).toBe(200);
    const out = await r.json();
    expect(out).toMatchObject({ status: "pending_approval", version: null, audience_version_id: null, replayed: false });
    expect(out.approval_request_id).toBeGreaterThan(0);
    expect((await api(c, "/v1/admin/audiences/steady")).status).toBe(404);
    const seeded = await put(c, "maxr_loyal", { version: 1, ...content({ request_uuid: U(3), label_en: "Loyal Max Royal buyers (60)" }) });
    const waiting = await seeded.json();
    expect(waiting.status).toBe("pending_approval");
    const detail = await (await api(c, "/v1/admin/audiences/maxr_loyal")).json();
    expect(detail).toMatchObject({ latest_version: 1, approval_required: true, pending_approval_request_id: waiting.approval_request_id });
  });
});

describe("the next version (If-Match)", () => {
  it("appends version 2 with the version read; a stale version is 412; older versions stay", async () => {
    const c = await superadmin();
    const r = await put(c, "maxr_loyal", { version: 1, ...content({ tree: { op: "all", items: [{ measure: "brand_qty", ids: [5], mode: "every_month", threshold: 100 }] } }) });
    expect(r.status).toBe(200);
    expect(await r.json()).toMatchObject({ status: "committed", version: 2, replayed: false });
    expect((await put(c, "maxr_loyal", { version: 1, ...content({ request_uuid: U(2) }) })).status).toBe(412);
    await runJob();
    const detail = await (await api(c, "/v1/admin/audiences/maxr_loyal")).json();
    expect(detail.latest_version).toBe(2);
    expect(detail.versions.map((v: { version: number }) => v.version)).toEqual([2, 1]);
    expect(detail.versions[0].run).toMatchObject({ status: "complete", member_count: 1 }); // only outlet 1 buys 100 sticks every month
    expect(detail.versions[1].run).toMatchObject({ status: "complete", member_count: 2 }); // version 1 keeps its own membership
  });
  it("a key that does not exist is stale for a version write, and a malformed key is not found", async () => {
    const c = await superadmin();
    expect((await put(c, "nobody_here", { version: 1, ...content() })).status).toBe(412);
    expect((await put(c, "Bad-Key", { version: 1, ...content() })).status).toBe(404);
  });
  it("the server's refusal passes through with its field code (mixed units, an id that does not exist)", async () => {
    const c = await superadmin();
    const mixed = await put(c, "maxr_loyal", { version: 1, ...content({ tree: { op: "all", items: [{ measure: "brand_qty", ids: [6], mode: "total", threshold: 10 }] } }) });
    expect(mixed.status).toBe(400);
    expect((await mixed.json()).errors).toEqual([{ pointer: "body.tree", code: "mixed_units" }]);
    const unknown = await put(c, "maxr_loyal", { version: 1, ...content({ request_uuid: U(2), tree: { op: "all", items: [{ measure: "sku_qty", ids: [999], mode: "total", threshold: 10 }] } }) });
    expect(unknown.status).toBe(400);
    expect((await unknown.json()).errors).toEqual([{ pointer: "body.tree.items[0].ids", code: "not_found" }]);
  });
});

describe("the body is checked before it is forwarded (strict)", () => {
  it("refuses an unknown member, a reserved or malformed key, a short reason, a bad rule and a float", async () => {
    const c = await superadmin();
    const bad: Record<string, unknown>[] = [
      { key: "steady", ...content(), extra: 1 },
      { key: "new", ...content() },
      { key: "preview", ...content() },
      { key: "Steady", ...content() },
      { key: "steady", ...content({ change_reason: "short" }) },
      { key: "steady", ...content({ request_uuid: "not-a-uuid" }) },
      { key: "steady", ...content({ label_en: " " }) },
      { key: "steady", ...content({ lookback_months: 7 }) },
      { key: "steady", ...content({ tree: { op: "any", items: TREE.items } }) },
      { key: "steady", ...content({ tree: { op: "all", items: [] } }) },
      { key: "steady", ...content({ tree: { op: "all", items: [{ ...TREE.items[0], threshold: 1.5 }] } }) },
      { key: "steady", ...content({ tree: { op: "all", items: [{ ...TREE.items[0], threshold: 0 }] } }) },
      { key: "steady", ...content({ tree: { op: "all", items: [{ ...TREE.items[0], ids: [5, 5] }] } }) },
      { key: "steady", ...content({ tree: { op: "all", items: [{ ...TREE.items[0], weight: 2 }] } }) },
      { key: "steady", ...content({ tree: { op: "all", items: Array.from({ length: 5 }, () => TREE.items[0]) } }) },
    ];
    for (const b of bad) expect((await create(c, b)).status, JSON.stringify(b)).toBe(400);
    expect((await put(c, "maxr_loyal", content())).status).toBe(400); // no version
    expect((await put(c, "maxr_loyal", { version: 1, key: "maxr_loyal", ...content() })).status).toBe(400); // the key is the path, not a member
    expect((await preview(c, { tree: TREE, lookback_months: 3, label_en: "x" })).status).toBe(400);
    expect((await preview(c, { tree: TREE })).status).toBe(400);
    const list = await (await api(c, "/v1/admin/audiences")).json();
    expect(list.items.map((x: { key: string }) => x.key)).toEqual(["maxr20_big", "maxr_loyal", "value_mixed"]); // nothing was written
  });
});

describe("preview (stores nothing)", () => {
  it("answers the count, the sample and the figures of each month; 'every month' and 'in total' differ", async () => {
    const c = await superadmin();
    const every = await preview(c, { tree: { op: "all", items: [{ measure: "sku_qty", ids: [2], mode: "every_month", threshold: 40 }] }, lookback_months: 3 });
    expect(every.status).toBe(200);
    const a = await every.json();
    expect(a).toMatchObject({ member_count: 1, evaluated_outlets: 4 });
    expect(a.as_of_month).toMatch(/^\d{4}-\d{2}-01$/);
    expect(a.sample).toEqual([{ outlet_id: 1, evidence: { n: 3, leaves: [{ i: 0, months: [200, 200, 200], total: 600 }] } }]);
    const total = await (await preview(c, { tree: { op: "all", items: [{ measure: "sku_qty", ids: [2], mode: "total", threshold: 40 }] }, lookback_months: 3 })).json();
    expect(total.sample.map((m: { outlet_id: number }) => m.outlet_id)).toEqual([1, 2]);
    expect(total.sample[1].evidence.leaves[0]).toEqual({ i: 0, months: [0, 40, 40], total: 80 });
    const none = await (await preview(c, { tree: { op: "all", items: [{ measure: "brand_qty", ids: [5], mode: "total", threshold: 1_000_000 }] }, lookback_months: 1 })).json();
    expect(none).toMatchObject({ member_count: 0, sample: [] });
    const list = await (await api(c, "/v1/admin/audiences")).json();
    expect(list.items).toHaveLength(3);
  });
  it("two conditions must both hold", async () => {
    const c = await superadmin();
    const r = await (await preview(c, { tree: { op: "all", items: [{ measure: "sku_qty", ids: [1], mode: "every_month", threshold: 60 }, { measure: "sku_qty", ids: [2], mode: "total", threshold: 80 }] }, lookback_months: 3 })).json();
    expect(r.sample.map((m: { outlet_id: number }) => m.outlet_id)).toEqual([2]);
    expect(r.sample[0].evidence.leaves.map((l: { i: number }) => l.i)).toEqual([0, 1]);
  });
  it("mixed units are refused with their code", async () => {
    const c = await superadmin();
    const r = await preview(c, { tree: { op: "all", items: [{ measure: "brand_qty", ids: [6], mode: "total", threshold: 10 }] }, lookback_months: 2 });
    expect(r.status).toBe(400);
    expect((await r.json()).errors).toEqual([{ pointer: "body.tree", code: "mixed_units" }]);
  });
});

describe("grant and roles", () => {
  it("a read grant previews and reads but never writes", async () => {
    const c = await reader();
    expect((await preview(c, { tree: TREE, lookback_months: 3 })).status).toBe(200);
    expect((await api(c, "/v1/admin/audiences")).status).toBe(200);
    expect((await api(c, "/v1/admin/audience-measures")).status).toBe(200);
    expect((await create(c)).status).toBe(403);
    expect((await put(c, "maxr_loyal", { version: 1, ...content() })).status).toBe(403);
    const list = await (await api(c, "/v1/admin/audiences")).json();
    expect(list.items).toHaveLength(3);
  });
  it("an ADMIN without the discounts grant and a TSO get nothing", async () => {
    for (const c of [await ungranted(), await tso()]) {
      expect((await create(c)).status).toBe(403);
      expect((await put(c, "maxr_loyal", { version: 1, ...content() })).status).toBe(403);
      expect((await preview(c, { tree: TREE, lookback_months: 3 })).status).toBe(403);
      expect((await api(c, "/v1/admin/audiences")).status).toBe(403);
      expect((await api(c, "/v1/admin/audiences/maxr_loyal/versions/1/members")).status).toBe(403);
    }
  });
  it("no session is refused before anything else", async () => {
    expect((await create({})).status).toBe(401);
    expect((await preview({}, { tree: TREE, lookback_months: 3 })).status).toBe(401);
  });
});

describe("the seeded states and the catalogue", () => {
  it("lists one audience of each state, by key, and finds a version by its id", async () => {
    const c = await superadmin();
    const list = await (await api(c, "/v1/admin/audiences")).json();
    const byKey = Object.fromEntries(list.items.map((x: { key: string; version: { run: { status: string; refusal_code: string | null } | null } }) => [x.key, x.version.run]));
    expect(byKey.maxr_loyal).toMatchObject({ status: "complete", member_count: 2 });
    expect(byKey.maxr20_big).toBeNull(); // version 2 waits for its run
    expect(byKey.value_mixed).toMatchObject({ status: "refused", refusal_code: "mixed_units" });
    const old = await (await api(c, "/v1/admin/audiences?version_id=2")).json();
    expect(old.items).toHaveLength(1);
    expect(old.items[0]).toMatchObject({ key: "maxr20_big", latest_version: 2, version: { version: 1, run: { status: "complete", member_count: 1 } } });
    expect((await (await api(c, "/v1/admin/audiences?version_id=999")).json()).items).toEqual([]);
    const refused = await (await api(c, "/v1/admin/audiences/value_mixed/versions/1/members")).json();
    expect(refused.items).toEqual([]);
    expect((await api(c, "/v1/admin/audiences/maxr_loyal/versions/9/members")).status).toBe(404);
    expect((await api(c, "/v1/admin/audiences/nobody_here")).status).toBe(404);
  });
  it("the catalogue names the two measures and the limits", async () => {
    const cat = await (await api(await superadmin(), "/v1/admin/audience-measures")).json();
    expect(cat.measures.map((m: { code: string }) => m.code)).toEqual(["brand_qty", "sku_qty"]);
    expect(cat).toMatchObject({ max_leaves: 4, max_ids: 20, max_lookback_months: 6 });
  });
});

describe("a programme limited to an audience", () => {
  it("accepts a version whose membership is ready and the audience then lists the programme under that version", async () => {
    const c = await superadmin();
    const r = await offer(c, [{ node_type: "zone", node_id: 4 }, { node_type: "audience", node_id: 1 }]);
    expect(r.status).toBe(201);
    const made = await r.json();
    expect(made.scope).toContainEqual({ node_type: "audience", node_id: 1 });
    const detail = await (await api(c, "/v1/admin/audiences/maxr_loyal")).json();
    expect(detail.versions[0].offers).toEqual([expect.objectContaining({ offer_id: made.id, code: "AUD-50" })]);
  });
  it("refuses a version that waits for its run, a refused one, a second audience and an unknown one", async () => {
    const c = await superadmin();
    const waiting = await offer(c, [{ node_type: "audience", node_id: 3 }], 51);
    expect(waiting.status).toBe(400);
    expect((await waiting.json()).errors).toEqual([{ pointer: "body.scope[0]", code: "audience_not_ready" }]);
    const refused = await offer(c, [{ node_type: "audience", node_id: 4 }], 52);
    expect((await refused.json()).errors).toEqual([{ pointer: "body.scope[0]", code: "audience_not_ready" }]);
    const two = await offer(c, [{ node_type: "audience", node_id: 1 }, { node_type: "audience", node_id: 2 }], 53);
    expect(two.status).toBe(400);
    expect((await two.json()).errors).toEqual([{ pointer: "body.scope[1]", code: "one_audience_only" }]);
    const unknown = await offer(c, [{ node_type: "audience", node_id: 999 }], 54);
    expect(unknown.status).toBe(400);
  });
  it("a version just published cannot be named until its membership is ready", async () => {
    const c = await superadmin();
    const made = await (await create(c)).json();
    expect((await offer(c, [{ node_type: "audience", node_id: made.audience_version_id }], 55)).status).toBe(400);
    await api(c, "/v1/admin/audiences/steady");
    await api(c, "/v1/admin/audiences/steady");
    expect((await offer(c, [{ node_type: "audience", node_id: made.audience_version_id }], 57)).status).toBe(400); // reads do not make it ready
    await runJob();
    expect((await offer(c, [{ node_type: "audience", node_id: made.audience_version_id }], 56)).status).toBe(201);
  });
});
