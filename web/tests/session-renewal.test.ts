// D-PORTAL-PARITY-22: the gate renews a session that is about to end, in place and once, before the page renders; an outage never answers with an empty page.
import { createServer, type Server } from "node:http";
import type { AddressInfo } from "node:net";
import { afterAll, beforeAll, beforeEach, describe, expect, it } from "vitest";
import { NextRequest } from "next/server";
import { GET as refreshRoute } from "@/app/api/bff/session/refresh/route";
import { REFRESH_SKEW_MS, RT_COOKIE, SESSION_COOKIE, SESSION_PURPOSE } from "@/lib/auth/cookies";
import { seal } from "@/lib/auth/seal";
import { readSession } from "@/lib/auth/session";
import { PROXY_REFRESH_LEAD_MS, proxy } from "@/proxy";

const USER = { user_id: 1, username: "a", full_name: "A", role: "ANALYST" };
let api: Server;
let mode: "ok" | "refused" | "down" = "ok";
let renewals = 0;
let n = 0;

beforeAll(async () => {
  process.env.ARON_SESSION_SECRET ??= "unit-only-session-secret-0123456789abcdef";
  api = createServer((req, res) => {
    const send = (status: number, body: unknown, headers: Record<string, string> = {}) => { res.writeHead(status, { "content-type": "application/json", "x-aron-api": "1", ...headers }); res.end(JSON.stringify(body)); };
    if (req.url === "/v1/me") return send(200, { user: USER, scope: {} });
    renewals++;
    if (mode === "refused") return send(401, { code: "ERR_AUTH_REFRESH_INVALID", status: 401 });
    if (mode === "down") return send(503, { code: "ERR_SERVICE_UNAVAILABLE", status: 503 });
    const in15 = new Date(Date.now() + 900_000).toISOString();
    return send(200, { access_token: "new-at", access_expires_at: in15, refresh_token: null, refresh_expires_at: new Date(Date.now() + 86_400_000).toISOString() }, { "set-cookie": "aron_rt=new-rt; HttpOnly; Path=/v1/auth/refresh" });
  });
  await new Promise<void>((r) => api.listen(0, "127.0.0.1", r));
  process.env.ARON_API_BASE_URL = `http://127.0.0.1:${(api.address() as AddressInfo).port}`;
});
afterAll(() => new Promise<void>((r) => { api.close(() => r()); }));
beforeEach(() => { mode = "ok"; renewals = 0; n++; });

const soon = REFRESH_SKEW_MS + PROXY_REFRESH_LEAD_MS - 5_000;
function request(path: string, leftMs: number, method = "GET") {
  const s = { at: "old-at", atExp: Date.now() + leftMs, user: USER, scope: {}, sat: Date.now(), act: Date.now() };
  return new NextRequest(`http://portal.test${path}`, { method, headers: { cookie: `${SESSION_COOKIE}=${seal(s, SESSION_PURPOSE, 3600)}; ${RT_COOKIE}=rt-${n}` } });
}
const cookieOf = (res: Response, name: string) => { const line = res.headers.getSetCookie().find((c) => c.startsWith(`${name}=`)); return line === undefined ? undefined : decodeURIComponent(line.slice(name.length + 1).split(";")[0]!); };

describe("session renewal in the gate", () => {
  it("renews in place: no redirect, new cookies for the browser and the new session for the page", async () => {
    const res = await proxy(request("/reports?x=1", soon));
    expect(res.headers.get("location")).toBeNull();
    expect(res.headers.get("x-middleware-next")).toBe("1");
    expect(readSession(cookieOf(res, SESSION_COOKIE))?.at).toBe("new-at");
    expect(cookieOf(res, RT_COOKIE)).toBe("new-rt");
    const forwarded = new NextRequest("http://portal.test/", { headers: { cookie: res.headers.get("x-middleware-request-cookie")! } });
    expect(readSession(forwarded.cookies.get(SESSION_COOKIE)?.value)?.at).toBe("new-at");
  });
  it("a page and its link prefetches share one renewal of the single-use token", async () => {
    const all = await Promise.all(["/", "/leaderboard", "/tutorial", "/credentials"].map((p) => proxy(request(p, soon))));
    all.push(await proxy(request("/", soon))); // a straggler that still carries the old cookies
    expect(renewals).toBe(1);
    for (const r of all) expect(cookieOf(r, RT_COOKIE)).toBe("new-rt");
  });
  it("leaves a fresh token, a data call and a form post alone", async () => {
    await proxy(request("/", 600_000));
    await proxy(request("/api/bff/session/refresh?next=%2F", soon));
    await proxy(request("/", soon, "POST"));
    expect(renewals).toBe(0);
  });
  it("a refused renewal goes to the login page with the cookies cleared", async () => {
    mode = "refused";
    const res = await proxy(request("/", soon));
    expect(new URL(res.headers.get("location")!).pathname).toBe("/login");
    expect(cookieOf(res, RT_COOKIE)).toBe("");
  });
  it("an outage keeps the session, and the next request tries again", async () => {
    mode = "down";
    const res = await proxy(request("/", soon));
    expect(res.headers.get("location")).toBeNull();
    expect(cookieOf(res, RT_COOKIE)).toBeUndefined();
    mode = "ok";
    expect(cookieOf(await proxy(request("/", soon)), RT_COOKIE)).toBe("new-rt");
  });
  it("the refresh route answers an outage with a page that retries, never an empty one", async () => {
    mode = "down";
    const res = await refreshRoute(request('/api/bff/session/refresh?next=%2Freports%3Fa%3Db%26c%3Dd', soon));
    expect(res.status).toBe(503);
    const html = await res.text();
    expect(html).toContain('http-equiv="refresh"');
    expect(html).toContain('href="/api/bff/session/refresh?next=%2Freports%3Fa%3Db%26c%3Dd"');
    expect(res.headers.getSetCookie()).toEqual([]);
  });
});
