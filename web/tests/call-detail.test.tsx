// Call review and call detail (D-CALLDETAIL-01): the detail view in every state (a force sale beyond its limit with the connection facts, an older phone with none,
// a provisional base, not found, refused, failed), the review list, the query rules, the role gate and the menu, the flags column of the outlet queue, and the reads
// against the mock endpoints (reach, the same 404 for an unknown call and one outside the reach, the BRAND refusal).
import type { AddressInfo } from "node:net";
import { afterAll, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { CallDetailView } from "@/components/dash/call-detail-view";
import { CallsView, type CallsViewProps } from "@/components/dash/calls-view";
import { outletRequests } from "@/app/admin/_entities/outlets";
import { ALL_ROLES } from "@/lib/auth/roles";
import { CALL_ROLES, callsHref, getCallDetail, getCallReview, isVisitUuid, parseCallsQuery, type CallDetail, type CallReviewRow } from "@/lib/dash/calls";
import { menuFor } from "@/lib/menu/menu";
import { en } from "@/lib/i18n/messages-en";
import { bn } from "@/lib/i18n/messages-bn";
import { CALL_SEED } from "../mock/calls";
import { createMock } from "../mock/server";
import { html, text } from "./helpers/render";

vi.mock("next/navigation", () => ({ useRouter: () => ({ refresh() {}, push() {} }) }));

const call = (over: Partial<CallDetail> = {}): CallDetail => ({ ...CALL_SEED[0]!.d, ...over });
const ok = (data: CallDetail) => ({ ok: true, status: 200, data }) as never;
const fail = (status: number, code: string) => ({ ok: false, status, problem: { code, status, title: code } }) as never;
const view = (result: never, locale: "en" | "bn" = "en") => html(<CallDetailView locale={locale} result={result} backHref="/calls?date=2026-10-07" />, locale);

describe("CallDetailView", () => {
  it("a force sale beyond its limit: distance against the limit, the held-for-review note and the reason", () => {
    const m = view(ok(call()));
    const s = text(m);
    expect(s).toContain("1.5 km from the outlet; the limit here is 1.0 km.");
    expect(m).toContain('data-testid="call-force-beyond"');
    expect(s).toContain("Beyond the limit: the sale is held for review.");
    expect(m).not.toContain('data-testid="call-force-within"');
    expect(s).toContain("wrong_place");
    expect(m).toContain('data-action="force_sale"');
    expect(m).toContain('data-verdict="out_of_range"');
  });
  it("a force sale inside its limit says so", () => {
    const m = view(ok(call({ distance_m: 640, server_distance_m: 640, beyond_force_limit: false })));
    expect(m).toContain('data-testid="call-force-within"');
    expect(m).not.toContain('data-testid="call-force-beyond"');
  });
  it("an ordinary call has no force-sale section", () => {
    const m = view(ok(call({ geo_action: "sale_allowed", geo_verdict: "in_range", force_sale: false, beyond_force_limit: false, force_reason_code: null })));
    expect(m).not.toContain('data-testid="call-sec-force"');
    expect(m).toContain('data-testid="call-sec-place"');
  });
  it("the connection facts: network, online, signal, printer and the position at print time", () => {
    const m = view(ok(call()));
    const s = text(m);
    expect(s).toContain("Mobile data");
    expect(s).toContain("87 dBm");
    expect(m).toContain('data-testid="call-connection-facts"');
    expect(m).toContain('data-testid="call-print-pos"');
    expect(s).toContain("23.81, 90.37");
    expect(s).toContain("Printer linked");
  });
  it("an older phone that sent no connection facts says so, and a missing signal and printer are dashes, not zeros", () => {
    expect(text(view(ok(call({ connection: null }))))).toContain("did not send connection facts");
    const m = view(ok(call({ connection: { net_type: "wifi", online: true, signal_dbm: null, printer_connected: null, print_lat: null, print_lng: null, print_accuracy_m: null } })));
    expect(m).not.toContain('data-testid="call-conn-none"');
    expect(text(m)).toContain("Wi-Fi");
    expect(text(m)).not.toContain("0 dBm");
  });
  it("a network no catalogue knows is shown as given", () => {
    expect(text(view(ok(call({ connection: { net_type: "wimax" as never, online: false, signal_dbm: null, printer_connected: false } }))))).toContain("wimax");
  });
  it("a provisional base point is flagged as awaiting AMO verification, with the way to the queue", () => {
    const m = view(ok(call({ outlet_location_basis: "provisional", location_basis: "provisional" })));
    expect(m).toContain('data-testid="call-provisional"');
    expect(m).toContain('href="/admin/outlet-requests?flag=provisional_base"');
    expect(text(m)).toContain("awaits AMO verification");
    expect(view(ok(call()))).not.toContain('data-testid="call-provisional"');
  });
  it("a call whose code was not on the list when stored carries the note", () => {
    expect(view(ok(call({ reason_code_unlisted: true })))).toContain('data-testid="call-unlisted"');
  });
  it("not found is its own state (an unknown call and one outside the reach look the same)", () => {
    const m = view(fail(404, "ERR_NOT_FOUND"));
    expect(m).toContain('data-testid="call-not-found"');
    expect(text(m)).toContain("outside your reach");
    expect(m).toContain('href="/calls?date=2026-10-07"');
  });
  it("a refusal has no retry; a failure has one", () => {
    const refused = view(fail(403, "ERR_FORBIDDEN"));
    expect(refused).toContain('data-testid="call-error"');
    expect(refused).not.toContain("Retry");
    const down = view(fail(503, "ERR_SERVICE_UNAVAILABLE"));
    expect(down).toContain('data-testid="call-error"');
    expect(text(down)).toContain("Retry");
  });
  it("Bangla page: Bangla labels, a very long Bangla outlet name wraps instead of being cut", () => {
    const long = CALL_SEED[3]!.d;
    const m = view(ok(long), "bn");
    const s = text(m);
    expect(s).toContain(long.outlet_name);
    expect(s).toContain(bn["calls.sec.connection"]);
    expect(s).toContain(bn["calls.net.none"]);
    expect(m).toContain("[overflow-wrap:anywhere]");
    expect(s).not.toContain(en["calls.sec.connection"]);
  });
  it("no key is missing in either language", () => {
    const keys = Object.keys(en).filter((k) => k.startsWith("calls.") || k.startsWith("req.flag.") || k === "menu.calls");
    expect(keys.length).toBeGreaterThan(80);
    for (const k of keys) expect(k in bn, k).toBe(true);
  });
});

const row = (n: number, over: Partial<CallReviewRow> = {}): CallReviewRow => ({
  visit_uuid: `00000000-0000-4000-8000-${String(900000 + n).padStart(12, "0")}`, business_date: "2026-10-07", opened_at: "2026-10-07T04:15:00.000Z", outlet_id: 5000 + n, outlet_name: `Banani Store ${n}`,
  user_id: 1001, user_name: "Testing Banani", route_id: 10231, photo_uuid: null, skip_reason: "permission_denied", media_status: null, taken_at: null, fix_lat: 23.8, fix_lng: 90.3, fix_accuracy_m: 12,
  fix_is_mock: false, distance_m: 38.4, connection: { net_type: "wifi", online: true, signal_dbm: null }, ...over,
});
const query = { date: "2026-10-07", cursor: undefined, future: false } as const;
const base: CallsViewProps = { locale: "en", today: "2026-10-07", query, result: { ok: true, status: 200, data: { items: [row(1)], next_cursor: null } } as never, firstHref: null, nextHref: null, resetHref: "/calls" };

describe("CallsView", () => {
  it("a row per call: time, outlet linking to its detail, rep, distance, connection chip and photo state", () => {
    const m = html(<CallsView {...base} />);
    expect(m).toContain('href="/calls/00000000-0000-4000-8000-000000900001"');
    expect(m).toContain('data-net="wifi"');
    expect(text(m)).toContain("Banani Store 1");
    expect(text(m)).toContain("Testing Banani");
    expect(text(m)).toContain("38.40 m");
    expect(text(m)).toContain("Skipped · permission_denied");
  });
  it("an older phone's row says it sent no connection facts; mock and unlisted-code notes show", () => {
    const m = html(<CallsView {...base} result={{ ok: true, status: 200, data: { items: [row(1, { connection: null, fix_is_mock: true, reason_code_unlisted: true })], next_cursor: null } } as never} />);
    expect(m).toContain('data-testid="call-row-conn-none"');
    expect(text(m)).toContain("Mock location");
    expect(text(m)).toContain("Code not on the list");
  });
  it("empty, error and future-date states; paging links", () => {
    expect(html(<CallsView {...base} result={{ ok: true, status: 200, data: { items: [], next_cursor: null } } as never} />)).toContain('data-testid="calls-empty"');
    expect(html(<CallsView {...base} result={fail(403, "ERR_FORBIDDEN")} />)).toContain('data-testid="calls-error"');
    expect(html(<CallsView {...base} query={{ ...query, future: true }} result={null} />)).toContain('data-testid="calls-future"');
    const paged = html(<CallsView {...base} firstHref="/calls?date=2026-10-07" nextHref="/calls?date=2026-10-07&cursor=c2" />);
    expect(paged).toContain('data-testid="calls-first"');
    expect(paged).toContain('data-testid="calls-next"');
    expect(html(<CallsView {...base} />)).toContain('data-testid="calls-end"');
  });
});

describe("query, role gate and menu", () => {
  it("the date defaults to today, a bad date falls back, a later date is flagged and never asked", () => {
    expect(parseCallsQuery({}, "2026-10-07")).toEqual({ date: "2026-10-07", cursor: undefined, future: false });
    expect(parseCallsQuery({ date: "nope" }, "2026-10-07").date).toBe("2026-10-07");
    expect(parseCallsQuery({ date: "2026-10-09" }, "2026-10-07").future).toBe(true);
    expect(parseCallsQuery({ date: "2026-10-05", cursor: "abc" }, "2026-10-07")).toEqual({ date: "2026-10-05", cursor: "abc", future: false });
    expect(callsHref("2026-10-05", "c2")).toBe("/calls?date=2026-10-05&cursor=c2");
  });
  it("only a well-formed uuid reaches the API", () => {
    expect(isVisitUuid("00000000-0000-4000-8000-000000900001")).toBe(true);
    for (const bad of ["../x", "1", "", "00000000-0000-4000-8000-00000090000G", "00000000-0000-4000-8000-000000900001/../x", undefined]) expect(isVisitUuid(bad), String(bad)).toBe(false);
  });
  it("the portal levels that read a call; never BRAND, SR, AMO or SUPPORT; the menu follows", () => {
    expect([...CALL_ROLES].sort()).toEqual(["ADMIN", "ANALYST", "DMO", "NATIONAL", "SUPERADMIN", "TOP", "TSO", "WM"]);
    for (const r of ALL_ROLES) {
      const shown = menuFor(r).flatMap((s) => s.items).some((i) => i.id === "calls");
      expect(shown, r).toBe((CALL_ROLES as readonly string[]).includes(r));
    }
  });
  it("an ADMIN without the reports grant does not see the menu item", () => {
    const sees = (grants: Record<string, "r" | "w">) => menuFor("ADMIN", undefined, null, grants as never).flatMap((s) => s.items).some((i) => i.id === "calls");
    expect(sees({ reports: "r" })).toBe(true);
    expect(sees({ outlets: "w" })).toBe(false);
  });
});

describe("the outlet request queue marks and filters the provisional base", () => {
  it("a flags column of chips and a flag filter, both labelled in both languages", () => {
    const col = outletRequests.fields.find((f) => f.name === "flags");
    expect(col).toMatchObject({ kind: "tags", mode: "readonly", column: true });
    const filter = outletRequests.filters.find((f) => f.param === "flag");
    expect(filter?.options).toContain("provisional_base");
    for (const k of Object.values(filter?.optionKeys ?? {})) {
      expect(en[k as keyof typeof en], k).toBeTruthy();
      expect(bn[k as keyof typeof bn], k).toBeTruthy();
    }
    expect(en["req.flag.provisional_base"]).toContain("awaiting AMO verification");
  });
});

describe("reads against the mock endpoints", () => {
  const mock = createMock();
  let base = "";
  beforeAll(async () => {
    await new Promise<void>((r) => mock.server.listen(0, "127.0.0.1", r));
    base = `http://127.0.0.1:${(mock.server.address() as AddressInfo).port}`;
    process.env.ARON_API_BASE_URL = base;
  });
  afterAll(() => new Promise<void>((r) => mock.server.close(() => r())));
  beforeEach(() => mock.reset());
  const token = async (username: string, password: string) => ((await (await fetch(`${base}/v1/auth/login`, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ username, password, client: "web" }) })).json()) as { access_token: string }).access_token;
  const own = CALL_SEED[0]!.d.visit_uuid;
  const otherTerritory = CALL_SEED[2]!.d.visit_uuid;

  it("a TSO reads a call of its territory with the connection facts and the force-sale limit", async () => {
    const r = await getCallDetail(await token("tso334", "tso-pass-1"), own);
    expect(r.ok).toBe(true);
    if (!r.ok) return;
    expect(r.data.connection?.net_type).toBe("cellular");
    expect(r.data.force_sale_max_m).toBe(1000);
    expect(r.data.beyond_force_limit).toBe(true);
  });
  it("a call of another territory is the same 404 as an unknown call", async () => {
    const t = await token("tso334", "tso-pass-1");
    const far = await getCallDetail(t, otherTerritory);
    const none = await getCallDetail(t, "00000000-0000-4000-8000-0000000fffff");
    expect(far.ok).toBe(false);
    expect(none.ok).toBe(false);
    if (far.ok || none.ok) return;
    expect([far.status, none.status]).toEqual([404, 404]);
    expect(far.problem.code).toBe(none.problem.code);
    const list = await getCallReview(t, { date: "2026-10-07" });
    expect(list.ok && list.data.items.every((i) => i.visit_uuid !== otherTerritory)).toBe(true);
  });
  it("each level reads inside its own reach: DMO and WM the territory, NATIONAL every call", async () => {
    for (const [u, p] of [["dmo1", "dmo-pass-1"], ["wm1", "wm-pass-1"]] as const) {
      const r = await getCallReview(await token(u, p), { date: "2026-10-07" });
      expect(r.ok && r.data.items.length, u).toBeGreaterThan(0);
    }
    const nat = await getCallReview(await token("nat1", "nat-pass-1"), { date: "2026-10-07" });
    expect(nat.ok && nat.data.items.some((i) => i.visit_uuid === otherTerritory)).toBe(true);
    expect((await getCallDetail(await token("nat1", "nat-pass-1"), otherTerritory)).ok).toBe(true);
    const t2 = await getCallReview(await token("tso335", "tso-pass-2"), { date: "2026-10-07" });
    expect(t2.ok && t2.data.items.map((i) => i.visit_uuid)).toEqual([otherTerritory]);
  });
  it("a BRAND token is refused with 403 on both", async () => {
    const t = await token("brand1", "brand-pass-1");
    const d = await getCallDetail(t, own);
    const l = await getCallReview(t, { date: "2026-10-07" });
    expect(!d.ok && d.status).toBe(403);
    expect(!l.ok && l.status).toBe(403);
  });
});
