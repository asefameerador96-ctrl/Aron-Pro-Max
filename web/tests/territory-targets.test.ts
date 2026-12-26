// Territory target set (lane targets-parity, contract 1.61.0): the proxy's shape rules (the workbook reader: target-grid.test.ts), the lane's strings and the
// mock's chain (DMO, Wing Manager, Target Portal Owner) with reach, which the e2e and the page run against.
import { describe, expect, it } from "vitest";
import type { Role, ScopeSummary } from "@/contract/types";
import { geoOf, idOf, monthOr, pickedRows, statusCell, statusTone, territoryTargetRules, wholeOf } from "@/lib/admin/territory-targets";
import { tp, tpBn, tpEn } from "@/lib/i18n/messages-targets-parity";
import { dhakaStamp, freshTerritoryTargetStore, handleTerritoryTargets, territoryTargetName, type TerritoryTargetCtx } from "../mock/territory-targets";

const BATCH = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";

describe("wholeOf", () => {
  it("wholeOf takes whole base units only", () => {
    expect(wholeOf(12, 100)).toBe(12);
    expect(wholeOf("12", 100)).toBe(12);
    expect(wholeOf(101, 100)).toBeNull();
    expect(wholeOf(-1, 100)).toBeNull();
    expect(wholeOf("1,200", 10_000)).toBeNull();
    expect(wholeOf(true, 100)).toBeNull();
  });
});

describe("territoryTargetRules (BFF shape check)", () => {
  const ok = { batch_uuid: BATCH, territory_id: 334, month: "2026-12", rows: [{ route_code: "R-334-01", variant_id: 11, qty_base: 5 }] };
  it("accepts a well-formed body and the preview hash on a commit only", () => {
    expect(territoryTargetRules("validate", ok)).toEqual([]);
    expect(territoryTargetRules("commit", { ...ok, preview_sha256: "a".repeat(64) })).toEqual([]);
    expect(territoryTargetRules("validate", { ...ok, grid_sha256: "a".repeat(64) })).toEqual([]);
    expect(territoryTargetRules("commit", { ...ok, grid_sha256: "x" })).toEqual([{ pointer: "/grid_sha256", code: "invalid" }]);
    expect(territoryTargetRules("validate", { ...ok, preview_sha256: "a".repeat(64) })).toEqual([{ pointer: "/preview_sha256", code: "invalid" }]);
  });
  it("refuses members the browser must not set, a bad month, a bad territory and a bad row", () => {
    expect(territoryTargetRules("commit", { ...ok, dry_run: true })).toEqual([{ pointer: "/dry_run", code: "unknown_member" }]);
    expect(territoryTargetRules("commit", { ...ok, change_reason: "x" })).toEqual([{ pointer: "/change_reason", code: "unknown_member" }]);
    expect(territoryTargetRules("validate", { ...ok, month: "2026-13" })).toEqual([{ pointer: "/month", code: "invalid" }]);
    expect(territoryTargetRules("validate", { ...ok, territory_id: "334" })).toEqual([{ pointer: "/territory_id", code: "invalid" }]);
    expect(territoryTargetRules("validate", { ...ok, rows: [{ route_code: "R-334-01", variant_id: 11, qty_base: 1.5 }] })).toEqual([{ pointer: "/rows/0", code: "invalid" }]);
    expect(territoryTargetRules("validate", { ...ok, rows: [] })).toEqual([{ pointer: "/rows", code: "invalid" }]);
  });
});

describe("small helpers and strings", () => {
  it("month, id and status tone", () => {
    expect(monthOr("2026-12", "2026-11")).toBe("2026-12");
    expect(monthOr("12-2026", "2026-11")).toBe("2026-11");
    expect(idOf("334")).toBe(334);
    expect(idOf("0")).toBeUndefined();
    expect(idOf("3 OR 1")).toBeUndefined();
    expect(statusTone("approved (2026-12-05 03:15 PM)")).toBe("ok");
    expect(statusTone("rejected (2026-12-05 03:15 PM)")).toBe("bad");
    expect(statusTone("pending")).toBe("wait");
    expect(statusTone("-")).toBe("none");
  });
  it("a level that waits or is not reached reads Pending; an answer is shown as it came", () => {
    expect(statusCell({ status: "pending_approval" }, "pending")).toBeNull();
    expect(statusCell({ status: "pending_approval" }, "-")).toBeNull();
    expect(statusCell({ status: "rejected" }, "-")).toBe("-");
    expect(statusCell({ status: "pending_approval" }, "approved (2026-12-05 03:15 PM)")).toBe("approved (2026-12-05 03:15 PM)");
  });
  it("the filter takes id lists per level, all of a level when nothing is chosen, and lists only what the rows hold", () => {
    const row = (w: number, d: number, t: number) => ({ wing: { id: w, name: `W${w}` }, division: { id: d, name: `D${d}` }, territory: { id: t, code: `T-${t}`, name: `T${t}` } });
    const rows = [row(1, 10, 334), row(1, 10, 335), row(2, 20, 999)];
    expect(pickedRows(rows, {})).toHaveLength(3);
    expect(pickedRows(rows, { wing: "1", territory: "335,999" }).map((r) => r.territory.id)).toEqual([335]);
    expect(pickedRows(rows, { division: "20" }).map((r) => r.territory.id)).toEqual([999]);
    const tree = geoOf(rows);
    expect(tree.wing).toEqual([{ id: 1, name: "W1", parent: null }, { id: 2, name: "W2", parent: null }]);
    expect(tree.territory.map((t) => t.parent)).toEqual([10, 10, 20]);
  });
  it("every key has an English and a Bangla text with the same placeholders", () => {
    const holes = (s: string) => (s.match(/\{\w+\}/g) ?? []).sort().join(",");
    for (const k of Object.keys(tpEn) as (keyof typeof tpEn)[]) {
      expect(tpEn[k].length, k).toBeGreaterThan(0);
      expect(tpBn[k].length, k).toBeGreaterThan(0);
      expect(holes(tpBn[k]), k).toBe(holes(tpEn[k]));
    }
    expect(tp("en", "tgt.returned", { reason: "too high" })).toBe("Returned: too high");
  });
  it("the target name and the status stamp read like the owner's report", () => {
    expect(territoryTargetName("Banani", "2026-12")).toBe("Territory - Banani  - Route Wise Target of -  December-2026");
    expect(dhakaStamp("2026-12-05T09:15:00Z")).toBe("2026-12-05 03:15 PM");
    expect(dhakaStamp("2026-12-05T18:05:00Z")).toBe("2026-12-06 12:05 AM");
  });
});

describe("mock chain: DMO, then Wing Manager, then the Target Portal Owner", () => {
  const national: ScopeSummary = { scope_version: 1, nodes: [{ type: "national", id: 1, code: "BD", name: "Bangladesh" }] } as ScopeSummary;
  const node = (type: string, id: number): ScopeSummary => ({ scope_version: 1, nodes: [{ type, id, code: `X-${id}`, name: "x" }] }) as ScopeSummary;
  const USERS = {
    tso: { id: 1, role: "TSO" as Role, scope: node("territory", 334) },
    tsoOther: { id: 2, role: "TSO" as Role, scope: node("territory", 999) },
    dmo: { id: 3, role: "DMO" as Role, scope: node("division", 10) },
    dmoOther: { id: 4, role: "DMO" as Role, scope: node("division", 20) },
    wm: { id: 5, role: "WM" as Role, scope: node("wing", 1) },
    owner: { id: 6, role: "ADMIN" as Role, scope: national },
    national: { id: 7, role: "NATIONAL" as Role, scope: national },
  };
  const store = freshTerritoryTargetStore();
  const month = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Dhaka", year: "numeric", month: "2-digit" }).format(new Date()).slice(0, 7);
  async function call(user: (typeof USERS)[keyof typeof USERS], method: string, path: string, body?: unknown, ifMatch?: string) {
    let out: { status: number; body: unknown } = { status: 0, body: null };
    const url = new URL(`http://mock${path}`);
    const x: TerritoryTargetCtx = {
      store, user, method, path: url.pathname, url, ifMatch, body: async () => body,
      send: (status, b) => void (out = { status, body: b }),
      raw: (status, _type, b) => void (out = { status, body: b }),
      problem: (status, code) => ({ type: "about:blank", title: code, status, code }) as never,
    };
    expect(await handleTerritoryTargets(x)).toBe(true);
    return out as { status: number; body: any }; // eslint-disable-line @typescript-eslint/no-explicit-any
  }
  const put = (user: (typeof USERS)[keyof typeof USERS], territory: number, dry: boolean, extra: object = {}) =>
    call(user, "PUT", "/v1/admin/territory-target-sets", { batch_uuid: BATCH, territory_id: territory, month, dry_run: dry, rows: [{ route_code: "R-334-01", variant_id: 11, qty_base: 1200 }, { route_code: "R-334-02", variant_id: 12, qty_base: 300 }], ...extra });
  const rowOf = async (user: (typeof USERS)[keyof typeof USERS]) => (await call(user, "GET", `/v1/admin/territory-target-sets?month=${month}`)).body.items.find((r: { territory: { id: number } }) => r.territory.id === 334);
  const decide = (user: (typeof USERS)[keyof typeof USERS], id: number, version: number, decision: string, comment?: string) =>
    call(user, "POST", `/v1/admin/approvals/${id}/decide`, { decision, decision_uuid: BATCH, comment }, `"${version}"`);

  it("a TSO cannot upload or download another territory; a DMO of another division sees and decides nothing", async () => {
    expect((await put(USERS.tsoOther, 334, true)).status).toBe(403);
    expect((await call(USERS.tsoOther, "GET", "/v1/admin/territory-target-sets/template?territory_id=334")).status).toBe(403);
    const preview = await put(USERS.tso, 334, true);
    expect(preview.body).toMatchObject({ dry_run: true, lines: 2, routes: 2, variants: 2, total_qty_base: 1500, errors: [], warnings: [{ route_code: "R-334-02", code: "route_has_no_sr" }] });
    const done = await put(USERS.tso, 334, false, { change_reason: "December target of Banani", preview_sha256: preview.body.content_sha256 });
    expect(done.body).toMatchObject({ status: "pending_approval", replayed: false });
    expect((await put(USERS.tso, 334, false, { change_reason: "December target of Banani" })).body.replayed).toBe(true);
    expect((await call(USERS.dmoOther, "GET", `/v1/admin/territory-target-sets?month=${month}`)).body.items.map((r: { territory: { id: number } }) => r.territory.id)).toEqual([999]);
    expect((await decide(USERS.dmoOther, done.body.approval_request_id, 1, "approve")).status).toBe(404);
  });

  it("the three levels approve in order and the status cells follow", async () => {
    let row = await rowOf(USERS.tso);
    expect(row).toMatchObject({ dmo_status: "pending", wm_status: "-", national_status: "-", upload_status: "Uploaded", can_decide: false });
    const id = row.approval_request_id as number;
    expect((await decide(USERS.tso, id, 1, "approve")).status).toBe(409); // the maker
    expect((await decide(USERS.wm, id, 1, "approve")).status).toBe(403); // not his level yet
    expect((await rowOf(USERS.dmo)).can_decide).toBe(true);
    expect((await decide(USERS.dmo, id, 1, "approve")).status).toBe(200);
    expect((await decide(USERS.wm, id, 1, "approve")).status).toBe(409); // stale version
    expect((await decide(USERS.wm, id, 2, "approve")).status).toBe(200);
    expect((await decide(USERS.owner, id, 3, "approve")).body.status).toBe("approved");
    row = await rowOf(USERS.owner);
    for (const k of ["dmo_status", "wm_status", "national_status"]) expect(row[k]).toMatch(/^approved \(\d{4}-\d\d-\d\d \d\d:\d\d (AM|PM)\)$/);
    expect(row.status).toBe("approved");
  });

  it("an approved target is not replaced: a revise request passes the three levels, then it is deleted and set again", async () => {
    const again = await call(USERS.tso, "PUT", "/v1/admin/territory-target-sets", { batch_uuid: "cccccccc-cccc-4ccc-8ccc-cccccccccccc", territory_id: 334, month, dry_run: false, rows: [{ route_code: "R-334-01", variant_id: 11, qty_base: 5 }] });
    expect(again.status).toBe(409);
    const row = await rowOf(USERS.tso);
    expect(row).toMatchObject({ can_revise: true, can_delete: false, can_delete_target: false });
    expect((await call(USERS.tso, "DELETE", `/v1/admin/territory-target-sets/${row.set_id}`)).status).toBe(409);
    const ask = await call(USERS.tso, "POST", `/v1/admin/territory-target-sets/${row.set_id}/revise`, { request_uuid: BATCH });
    expect(ask.body).toMatchObject({ revise_status: "pending_approval", replayed: false });
    const id = ask.body.approval_request_id as number;
    expect((await call(USERS.dmoOther, "GET", "/v1/admin/territory-target-sets/revisions")).body.items).toEqual([]);
    expect((await call(USERS.dmo, "GET", "/v1/admin/territory-target-sets/revisions")).body.items[0]).toMatchObject({ approved_level: 0, current_level: 1, can_decide: true });
    expect((await decide(USERS.wm, id, 1, "approve")).status).toBe(403);
    for (const [u, v] of [[USERS.dmo, 1], [USERS.wm, 2], [USERS.national, 3]] as const) expect((await decide(u, id, v, "approve")).status).toBe(200);
    expect(await rowOf(USERS.tso)).toMatchObject({ revise_status: "approved", can_delete_target: true });
    expect((await call(USERS.tso, "DELETE", `/v1/admin/territory-target-sets/${row.set_id}`)).body).toMatchObject({ deleted: true, replayed: false });
    expect((await call(USERS.tso, "DELETE", `/v1/admin/territory-target-sets/${row.set_id}`)).body.replayed).toBe(true);
    expect(await rowOf(USERS.tso)).toMatchObject({ status: "not_uploaded", can_submit: true });
  });

  it("a rejection needs a reason and returns the set to the TSO with it", async () => {
    const again = await call(USERS.tso, "PUT", "/v1/admin/territory-target-sets", { batch_uuid: "cccccccc-cccc-4ccc-8ccc-cccccccccccc", territory_id: 334, month, dry_run: false, change_reason: "A corrected December target", rows: [{ route_code: "R-334-01", variant_id: 11, qty_base: 900 }] });
    const id = again.body.approval_request_id as number;
    expect((await decide(USERS.dmo, id, 1, "reject", "short")).status).toBe(400);
    expect((await decide(USERS.dmo, id, 1, "reject", "The route 1 target is too low")).status).toBe(200);
    expect(await rowOf(USERS.tso)).toMatchObject({ status: "rejected", reject_reason: "The route 1 target is too low", revision_no: 1, reject_count: 1 });
    expect((await rowOf(USERS.tso)).dmo_status).toMatch(/^rejected \(/);
  });
});
