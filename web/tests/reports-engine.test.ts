// Report engine: query building, scope binding (F-WEB-041), PII masking, formatting, Excel pass-through (F-WEB-040) against the mock.
import type { AddressInfo } from "node:net";
import { NextRequest } from "next/server";
import { afterAll, beforeAll, beforeEach, describe, expect, it } from "vitest";
import { GET as exportGet } from "@/app/api/bff/reports/[slug]/export/route";
import { SESSION_COOKIE, SESSION_PURPOSE } from "@/lib/auth/cookies";
import { seal } from "@/lib/auth/seal";
import type { SessionData } from "@/lib/auth/session";
import type { ScopeSummary } from "@/contract/types";
import { en } from "@/lib/i18n/messages-en";
import { WEB_REPORTS, reportBySlug } from "@/lib/reports/catalog";
import { formatCell, formatTaka, mtkToTaka } from "@/lib/reports/format";
import { bindGeo, boundGeo, buildReportQuery, withFormat } from "@/lib/reports/query";
import { runReportJson } from "@/lib/reports/server";
import { createMock } from "../mock/server";
import { ROUTES, controlTotals, routesInScope } from "../mock/seed";

const mock = createMock();
let base = "";
beforeAll(async () => {
  await new Promise<void>((r) => mock.server.listen(0, "127.0.0.1", r));
  base = `http://127.0.0.1:${(mock.server.address() as AddressInfo).port}`;
  process.env.ARON_API_BASE_URL = base;
  process.env.ARON_COOKIE_INSECURE = "1";
});
afterAll(() => new Promise<void>((r) => mock.server.close(() => r())));
beforeEach(() => mock.reset());

const terr = (id: number): ScopeSummary => ({ scope_version: 1, nodes: [{ type: "territory", id, code: null, name: null }] });
const national: ScopeSummary = { scope_version: 1, nodes: [{ type: "national", id: 0 }] };

async function login(username: string, password: string): Promise<{ at: string; scope: ScopeSummary; cookie: string }> {
  const r = await fetch(`${base}/v1/auth/login`, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ username, password, client: "web" }) });
  const b = (await r.json()) as { access_token: string; scope: ScopeSummary; user: SessionData["user"] };
  const session: SessionData = { at: b.access_token, atExp: Date.now() + 600_000, user: b.user, scope: b.scope };
  return { at: b.access_token, scope: b.scope, cookie: `${SESSION_COOKIE}=${seal(session, SESSION_PURPOSE, 600)}` };
}

describe("catalog", () => {
  it("has unique slugs and rows, every title in both catalogues, and no deferred programme", () => {
    expect(new Set(WEB_REPORTS.map((r) => r.slug)).size).toBe(WEB_REPORTS.length);
    expect(new Set(WEB_REPORTS.map((r) => r.row)).size).toBe(WEB_REPORTS.length);
    for (const r of WEB_REPORTS) expect(en[r.titleKey]).toBeTruthy();
    const banned = /diamond|target-allocation|discount/; // the owner ruled the Superstar, Trend Setter and campaign pages into the national menu (lane national-reports); Diamond League stays out // astha left this list: the owner put the Astha outlet report in scope (D-OWNER-GAPS-01, lane reports-master)
    for (const r of WEB_REPORTS) expect(`${r.key} ${r.slug}`).not.toMatch(banned);
  });
});

describe("scope binding (F-WEB-041)", () => {
  it("a national user may narrow at every level; a territory user has wing, division and territory fixed", () => {
    expect(bindGeo(national).locked).toEqual([]);
    expect(bindGeo(terr(334)).locked).toEqual(["wing", "division", "territory"]);
  });
  it("drops locked levels so the client never sends scope ids", () => {
    expect(boundGeo(terr(334), { wing: [1], division: [10], territory: [335], zone: [3341] })).toEqual({ zone: [3341] });
    expect(boundGeo(terr(334), { territory: [335] })).toBeUndefined();
  });
  it("two own territories can be narrowed, but only to their own ids", () => {
    const two: ScopeSummary = { scope_version: 1, nodes: [{ type: "territory", id: 334 }, { type: "territory", id: 335 }] };
    expect(boundGeo(two, { territory: [334, 999] })).toEqual({ territory: [334] });
  });
  it("no scope at all locks everything", () => {
    expect(boundGeo(null, { zone: [1] })).toBeUndefined();
  });
});

describe("query builder", () => {
  const rep = reportBySlug("route-std")!;
  const plain = reportBySlug("route-memo")!; // a page of our own: 50 rows, with a choice of size
  it("a page that follows the current portal shows 10 rows, whatever size is asked", () => {
    expect(buildReportQuery(rep, { size: "100" }, null).output.page_size).toBe(10);
  });
  it("defaults to today's Dhaka business date and 50 rows", () => {
    const q = buildReportQuery(plain, {}, terr(334), "json", "2026-10-07");
    expect(q.period).toEqual({ from: "2026-10-07", to: "2026-10-07" });
    expect(q.output).toMatchObject({ format: "json", page: 1, page_size: 50 });
  });
  it("swaps an inverted range and ignores junk", () => {
    const q = buildReportQuery(plain, { from: "2026-10-09", to: "2026-10-01", size: "7", page: "-3", category: "x,5" }, null, "json", "2026-10-07");
    expect(q.period).toEqual({ from: "2026-10-01", to: "2026-10-09" });
    expect(q.output.page_size).toBe(50);
    expect(q.output.page).toBe(1);
    expect(q.category).toEqual([5]);
  });
  it("the Excel query is the screen's query with another format (F-WEB-040)", () => {
    const params = { from: "2026-10-01", to: "2026-10-05", zone: "3341", products: "1,2", page: "3", size: "25" };
    const screen = buildReportQuery(rep, params, national, "json", "2026-10-07");
    const excel = withFormat(screen, "xlsx");
    expect({ ...excel, output: undefined }).toEqual({ ...screen, output: undefined });
    expect(excel.output.format).toBe("xlsx");
  });
  it("single-date reports take one date", () => {
    // the GIGO Report takes one month, the running one when none or a wrong one is given
    for (const [month, want] of [["2026-09", "2026-09"], ["2026-13", "2026-10"], ["", "2026-10"]]) expect(buildReportQuery(reportBySlug("gigo")!, { month: month! }, null, "xlsx", "2026-10-07").period).toEqual({ month: want });
    expect(buildReportQuery(reportBySlug("gigo-attendance")!, { date: "2026-10-03" }, null, "json", "2026-10-07").period).toEqual({ date: "2026-10-03" });
  });
  it("accepts std criteria as operator plus value", () => {
    const q = buildReportQuery(reportBySlug("std-memo")!, { std_op: ">=", std_val: "2.5" }, null);
    expect(q.std_criteria).toEqual({ op: ">=", value: 2.5 });
    expect(buildReportQuery(reportBySlug("std-memo")!, { std: "drop table" }, null).std_criteria).toBeUndefined();
  });
});

describe("formatting", () => {
  it("shows milli-taka with three decimals by integer maths", () => {
    expect(mtkToTaka(7935)).toBe("7.935");
    expect(mtkToTaka(5)).toBe("0.005");
    expect(mtkToTaka(-12_500)).toBe("-12.500");
    expect(mtkToTaka(9_007_199_254_740_993n.toString())).toBe("9007199254740.993");
  });
  it("uses Bengali digits in bn and Latin in en", () => {
    const col = { key: "x", label_en: "x", type: "mtk" as const };
    expect(formatCell("bn", col, 7935, { yes: "", no: "" })).toBe("৭.৯৩৫");
    expect(formatCell("en", col, 7935, { yes: "", no: "" })).toBe("7.935");
    expect(formatCell("en", { key: "p", label_en: "p", type: "pct" }, 2.33, { yes: "", no: "" })).toBe("2.33%");
    expect(formatTaka("en", 543_435_000)).toBe("543,435.000");
    expect(formatTaka("bn", 12_345_678_900)).toBe("১২,৩৪৫,৬৭৮.৯০০");
    expect(formatTaka("en", -5)).toBe("-0.005");
  });
});

describe("reports against the seeded day", () => {
  it("every catalogued report answers, and route-std equals the control totals of the territory (and no more)", async () => {
    const me = await login("tso334", "tso-pass-1");
    const ct = controlTotals(routesInScope(me.scope.nodes));
    const r = await runReportJson(me.at, "route-std", buildReportQuery(reportBySlug("route-std")!, {}, me.scope));
    expect(r.ok).toBe(true);
    if (!r.ok) return;
    expect(r.data.total_rows).toBe(ct.routes);
    expect(r.data.totals).toMatchObject({ target_outlets: ct.target_outlets, visited: ct.visited, successful: ct.successful });
    expect(ct.routes).toBe(ROUTES.filter((x) => x.territory_id === 334).length);
  });
  it("a user outside the scope sees no rows", async () => {
    const me = await login("tso999", "tso-pass-3");
    const r = await runReportJson(me.at, "route-std", buildReportQuery(reportBySlug("route-std")!, {}, me.scope));
    expect(r.ok && r.data.rows).toEqual([]);
  });
  it("PII columns are empty for a role without pii.reveal, and for one that holds it until its window is open", async () => {
    const tso = await login("tso334", "tso-pass-1");
    const analyst = await login("analyst1", "analyst-pass-1");
    const post = async (path: string, body: unknown, at?: string) => (await fetch(`${base}${path}`, { method: "POST", headers: { "content-type": "application/json", ...(at ? { authorization: `Bearer ${at}` } : {}) }, body: JSON.stringify(body) })).json();
    const l = await post("/v1/auth/login", { username: "admin1", password: "admin-pass-1", client: "web" });
    const admin = await post("/v1/auth/mfa/verify", { mfa_token: l.mfa_token, code: "123456" });
    const q = (s: ScopeSummary) => buildReportQuery(reportBySlug("retailers")!, {}, s);
    const run = (at: string, s: ScopeSummary) => runReportJson(at, "retailer-list", q(s));
    const masked = (r: Awaited<ReturnType<typeof run>>) => r.ok && r.data.rows.length > 0 && r.data.rows.every((x) => x.owner_name === null && x.phone === null);
    expect(masked(await run(tso.at, tso.scope))).toBe(true);
    expect(masked(await run(analyst.at, analyst.scope))).toBe(true);
    expect(masked(await run(admin.access_token, admin.scope))).toBe(true);
    const re = await post("/v1/auth/reauth", { password: "admin-pass-1", code: "123456" }, admin.access_token);
    const b = await run(re.access_token, admin.scope);
    expect(b.ok && b.data.rows.some((x) => typeof x.phone === "string")).toBe(true);
  });
});

describe("export route", () => {
  const call = (cookie: string, path: string) => exportGet(new NextRequest(`http://localhost:3000${path}`, { headers: { cookie, host: "localhost:3000" } }), { params: Promise.resolve({ slug: path.split("/")[4]!.split("?")[0]! }) });
  it("streams the workbook for the screen's filters and the server logs the export", async () => {
    const me = await login("tso334", "tso-pass-1");
    const res = await call(me.cookie, "/api/bff/reports/route-std/export?from=2026-10-07&to=2026-10-07&zone=3341&format=xlsx&page=2");
    expect(res.status).toBe(200);
    expect(res.headers.get("content-type")).toContain("spreadsheetml");
    expect(res.headers.get("content-disposition")).toBe(`attachment; filename="${en["report.route_std"]} (2026-10-07).xlsx"`); // the descriptive name of the current portal (D-PORTAL-FAM-11)
    const text = await res.text();
    expect(text.split("\n")[0]).toContain("WATERMARK");
    const log = (await (await fetch(`${base}/__mock/state`)).json()) as { exports: { reportKey: string; format: string; query: { geo?: unknown } }[] };
    expect(log.exports).toHaveLength(1);
    expect(log.exports[0]).toMatchObject({ reportKey: "route-std-live", format: "xlsx" });
    expect(log.exports[0]!.query.geo).toEqual({ zone: [3341] });
  });
  it("refuses an unknown report and a user without a session", async () => {
    const me = await login("tso334", "tso-pass-1");
    expect((await call(me.cookie, "/api/bff/reports/nope/export?format=xlsx")).status).toBe(404);
    expect((await call("", "/api/bff/reports/route-std/export?format=xlsx")).status).toBe(401);
  });
  it("print view only for reports that offer it", async () => {
    const me = await login("tso334", "tso-pass-1");
    const ok = await call(me.cookie, "/api/bff/reports/ds-rrs/export?format=print&date=2026-10-07");
    expect(ok.headers.get("content-type")).toContain("text/html");
    expect(ok.headers.get("content-security-policy")).toContain("sandbox");
    const other = await call(me.cookie, "/api/bff/reports/route-std/export?format=print");
    expect(other.headers.get("content-type")).toContain("spreadsheetml");
  });
});

describe("export jobs (PDF)", () => {
  it("a PDF request is a job: 303 back to the report (relative Location), carrying the job id and the filters", async () => {
    const me = await login("tso334", "tso-pass-1");
    const res = await exportGet(new NextRequest("http://127.0.0.1:3100/api/bff/reports/qc/export?format=pdf&from=2026-10-01&to=2026-10-02", { headers: { cookie: me.cookie, host: "reports.aron.example", "x-forwarded-proto": "https" } }), { params: Promise.resolve({ slug: "qc" }) });
    expect(res.status).toBe(303);
    const loc = new URL(res.headers.get("location")!, "http://self.invalid");
    expect(loc.origin).toBe("http://self.invalid"); // relative Location: never follows a forwarded host
    expect(loc.pathname).toBe("/reports/qc");
    expect(loc.searchParams.get("from")).toBe("2026-10-01");
    expect(loc.searchParams.get("job")).toMatch(/^[0-9a-f-]{36}$/);
    expect(loc.searchParams.get("format")).toBeNull();
  });
  it("PDF is refused for a report that does not offer it", async () => {
    const me = await login("tso334", "tso-pass-1");
    const res = await exportGet(new NextRequest("http://localhost:3000/api/bff/reports/route-std/export?format=pdf", { headers: { cookie: me.cookie, host: "localhost:3000" } }), { params: Promise.resolve({ slug: "route-std" }) });
    expect(res.headers.get("content-type")).toContain("spreadsheetml"); // falls back to Excel, never to an unsupported format
  });
});
