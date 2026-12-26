// Mock of the territory target set (contract 1.61.0; the grid, deleting and revising 1.73.0): GET and PUT /v1/admin/territory-target-sets, the
// prepared grid, DELETE of a set, the revise requests, the two workbooks, and the decision of a territory target request (POST /v1/admin/approvals/{id}/decide for the ids this file hands out).
// The real endpoints are the backend's (TerritoryTargetSetsApi.kt); this serves a small fixed geography with the same role, reach
// and chain rules (DMO, then Wing Manager, then the National level or the Target Portal Owner) so the page runs without them. Synthetic names only.
// Registered with one line in mock/server.ts.
import writeExcelFile from "write-excel-file/node";
import { blocksOf, BLOCK, cellKey, COL, FIXED, META_SHEET, SHEET, subHeaders, typedFromSet, zonesOf, type Grid, type Typed } from "../src/lib/admin/target-grid";
import type { Problem, ProblemCode, Role, Schemas, ScopeSummary } from "../src/contract/types";

type Row = Schemas["TerritoryTargetAllocationRow"];
interface Territory {
  id: number;
  code: string;
  name: string;
  division: { id: number; name: string };
  wing: { id: number; name: string };
}
interface Line {
  route_code: string;
  variant_id: number;
  qty_base: number;
}
interface TargetSet {
  set_id: number;
  revision_no: number;
  status: "pending_approval" | "approved" | "rejected" | "superseded";
  name: string;
  lines: Line[];
  maker: number;
  uploaded_at: string;
  request_id: number;
  row_version: number;
  /** Level the request waits at (1 DMO, 2 Wing Manager, 3 Target Portal Owner). */
  level: number;
  stamps: (string | undefined)[];
  rejected_level: number | null;
  reject_reason: string | null;
  batch_uuid: string;
  hash: string;
  rejects: number;
  revise: Revise | null;
}
/** A revise request: the same three levels as the target itself. */
interface Revise {
  id: number;
  uuid: string;
  status: "pending_approval" | "approved" | "rejected";
  level: number;
  row_version: number;
  request_id: number;
}
export interface TerritoryTargetStore {
  sets: Map<string, TargetSet>;
  deleted: Map<number, { territory_id: number; month: string }>;
  nextId: number;
}
export const freshTerritoryTargetStore = (): TerritoryTargetStore => ({ sets: new Map(), deleted: new Map(), nextId: 1 });
// One store per mock state (keyed by an object the mock replaces on /__mock/reset), so a reset starts empty.
const stores = new WeakMap<object, TerritoryTargetStore>();
export function territoryTargetStoreOf(key: object): TerritoryTargetStore {
  let s = stores.get(key);
  if (!s) stores.set(key, (s = freshTerritoryTargetStore()));
  return s;
}

const WING = { id: 1, name: "Dhaka Wing" };
const TERRITORIES: Territory[] = [
  { id: 334, code: "T-334", name: "Banani", division: { id: 10, name: "Dhaka North" }, wing: WING },
  { id: 335, code: "T-335", name: "Gulshan", division: { id: 10, name: "Dhaka North" }, wing: WING },
  { id: 999, code: "T-999", name: "Elsewhere", division: { id: 20, name: "Outer Division" }, wing: { id: 2, name: "Outer Wing" } },
];
const ROUTES = [
  { id: 1, code: "R-334-01", name: "Banani Route 1", territory_id: 334, zone_id: 14, zone: "Banani North", kind: "sr", sr: "Testing Banani", scale: 1 },
  { id: 2, code: "R-334-02", name: "Banani Route 2", territory_id: 334, zone_id: 14, zone: "Banani North", kind: "sr", sr: "", scale: 2 },
  { id: 3, code: "R-334-A1", name: "Banani AMO Route", territory_id: 334, zone_id: 14, zone: "Banani North", kind: "amo", sr: "", scale: 0 },
  { id: 4, code: "R-335-01", name: "Gulshan Route 1", territory_id: 335, zone_id: 15, zone: "Gulshan South", kind: "sr", sr: "Selim Reza", scale: 1 },
  { id: 5, code: "R-999-01", name: "Elsewhere Route 1", territory_id: 999, zone_id: 99, zone: "Elsewhere", kind: "sr", sr: "Outside Rep", scale: 1 },
];
const VARIANTS = [
  { id: 11, name: "MaxR", category: "cigarette", unit: "stick", brand_id: 1, brand: "Maxim", territory_target: 3000 as number | null, base: 100 },
  { id: 12, name: "Royal", category: "cigarette", unit: "stick", brand_id: 2, brand: "Royal", territory_target: null, base: 10 },
  { id: 13, name: "Aster", category: "lighter", unit: "piece", brand_id: 3, brand: "Aster", territory_target: null, base: 0 },
];

/** The prepared grid of a territory and month: three months of made-up history, the prefilled share and the memo target. */
export function mockGrid(territoryId: number, month: string, lines: Line[] = [], set: { set_id: number; status: string } | null = null): Grid {
  const g = TERRITORIES.find((t) => t.id === territoryId)!;
  const mine = ROUTES.filter((r) => r.territory_id === territoryId && r.kind === "sr");
  const total = mine.reduce((a, r) => a + r.scale, 0);
  const back = (n: number) => new Date(Date.UTC(Number(month.slice(0, 4)), Number(month.slice(5)) - 1 - n, 1)).toISOString().slice(0, 7);
  return {
    territory: { id: g.id, code: g.code, name: g.name }, division: g.division.name, wing: g.wing.name, month, target_name: territoryTargetName(g.name, month),
    months: [back(3), back(2), back(1)], memo_uplift_pct: 10, memo_cap_pct: 90, grid_sha256: `${territoryId}${month.replace("-", "")}`.padStart(64, "0"),
    variants: VARIANTS.map(({ base: _base, ...v }) => v) as Grid["variants"],
    routes: mine.map((r) => ({
      id: r.id, code: r.code, name: r.name, zone_id: r.zone_id, zone: r.zone, house: `${g.name} House`, frequency: 6, service_day: "(Sat, Sun, Mon, Tue, Wed, Thu)", sr: r.sr, planned_visits: 500,
      cells: VARIANTS.map((v) => {
        const sales = [1, 2, 3].map((n) => n * v.base * r.scale);
        const memos = [1, 2, 3].map((n) => (v.base > 0 ? n * 10 * r.scale : 0));
        return { variant_id: v.id, sales, avg: 2 * v.base * r.scale, cont: v.base > 0 ? r.scale / total : 0, prefilled: v.territory_target === null ? null : (v.territory_target * r.scale) / total, memos, memo_target: Math.round(Math.max(...memos) * 1.1) };
      }),
    })),
    set: set ? ({ set_id: set.set_id, status: set.status, lines: lines.map((l) => ({ route_id: ROUTES.find((r) => r.code === l.route_code)!.id, variant_id: l.variant_id, qty_base: l.qty_base })) } as Grid["set"]) : null,
  } as Grid;
}

type CellValue = string | number | null;
/** The two sheets of the workbook of a grid, in the layout of the server's TargetGridXlsx.kt; subtotal and total rows stay empty, as formulas without a stored result read. */
export function targetSheets(g: Grid, typed: Typed = typedFromSet(g)): { sheet: CellValue[][]; meta: CellValue[][] } {
  const blocks = blocksOf(g.variants);
  const first = 1 + FIXED.length;
  const width = first + blocks.length * BLOCK;
  const row = (fill: Record<number, CellValue> = {}) => Array.from({ length: width }, (_, i) => fill[i] ?? null);
  const subs = subHeaders(g);
  const sheet: CellValue[][] = Array.from({ length: 9 }, () => row());
  sheet[1] = row({ 4: SHEET });
  sheet[4] = row({ 1: "Configuration Name :", 3: g.target_name });
  sheet[6] = row({ 1: "Criteria : ", 3: "stt", 7: "Grouping : ", 9: "VARIANT", 11: "Target Modality :", 13: "Custom Range" });
  sheet.push(row({ ...Object.fromEntries(FIXED.map((h, i) => [1 + i, h])), ...Object.fromEntries(blocks.map((b, i) => [first + i * BLOCK, b.title])) }));
  sheet.push(row(Object.fromEntries(blocks.flatMap((_, i) => subs.map((x, k) => [first + i * BLOCK + k, x])))));
  for (const z of zonesOf(g)) {
    for (const r of z.routes) {
      const fill: Record<number, CellValue> = Object.fromEntries([g.wing, g.division, g.territory.name, r.house, r.zone, r.code, r.name, String(r.frequency), r.service_day].map((x, i) => [1 + i, x]));
      blocks.forEach((b, i) => {
        if (b.variant === null) return;
        const c = r.cells[b.variant]!;
        const at = first + i * BLOCK;
        c.sales.forEach((v, k) => (fill[at + k] = v));
        fill[at + COL.prefilled] = c.prefilled;
        const own = typed[cellKey(r.code, g.variants[b.variant]!.id)];
        fill[at + COL.edited] = own === undefined ? null : /^\d+$/.test(own) ? Number(own) : own;
        c.memos.forEach((v, k) => (fill[at + COL.memo + k] = v));
        fill[at + COL.memoTarget] = c.memo_target;
      });
      sheet.push(row(fill));
    }
    sheet.push(row({ 5: `Zone:${z.name}` }));
  }
  sheet.push(row({ 5: g.territory.name }));
  return { sheet, meta: [["grid_sha256", g.grid_sha256], ["territory_id", String(g.territory.id)], ["month", g.month]] };
}
export async function targetWorkbook(s: { sheet: CellValue[][]; meta: CellValue[][] }): Promise<Buffer> {
  const cells = (rows: CellValue[][]) => rows.map((r) => r.map((value) => (value === null ? null : { value })));
  return (await writeExcelFile([{ data: cells(s.sheet), sheet: SHEET }, { data: cells(s.meta), sheet: META_SHEET }] as never).toBuffer()) as Buffer;
}

const READERS: Role[] = ["TSO", "DMO", "WM", "NATIONAL", "SUPPORT", "ADMIN", "SUPERADMIN"];
const WRITERS: Role[] = ["TSO", "ADMIN", "SUPERADMIN"];
const LEVEL_ROLES: Role[][] = [["DMO"], ["WM"], ["NATIONAL", "ADMIN", "SUPERADMIN"]];
const XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
const MONTH = /^\d{4}-(0[1-9]|1[0-2])$/;
const MONTH_NAMES = ["January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"];
const REQUEST_BASE = 880_000;
const REVISE_BASE = 890_000;

export const territoryTargetName = (territory: string, month: string) => `Territory - ${territory}  - Route Wise Target of -  ${MONTH_NAMES[Number(month.slice(5)) - 1]}-${month.slice(0, 4)}`;
const thisMonth = () => new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Dhaka", year: "numeric", month: "2-digit" }).format(new Date()).slice(0, 7);
/** `yyyy-mm-dd hh:mm AM/PM` in Asia/Dhaka (UTC+6, no DST). */
export function dhakaStamp(iso: string): string {
  const d = new Date(Date.parse(iso) + 6 * 3600_000);
  const h = d.getUTCHours();
  const p = (n: number) => String(n).padStart(2, "0");
  return `${d.getUTCFullYear()}-${p(d.getUTCMonth() + 1)}-${p(d.getUTCDate())} ${p(h % 12 === 0 ? 12 : h % 12)}:${p(d.getUTCMinutes())} ${h < 12 ? "AM" : "PM"}`;
}
const lastDay = (month: string) => new Date(Date.UTC(Number(month.slice(0, 4)), Number(month.slice(5)), 0)).toISOString().slice(0, 10);
const inReach = (scope: ScopeSummary, t: Territory) => scope.nodes.some((n) => n.type === "national" || (n.type === "wing" && n.id === t.wing.id) || (n.type === "division" && n.id === t.division.id) || (n.type === "territory" && n.id === t.id));

export interface TerritoryTargetCtx {
  store: TerritoryTargetStore;
  user: { id: number; role: Role; scope: ScopeSummary };
  method: string;
  path: string;
  url: URL;
  body: () => Promise<unknown>;
  ifMatch: string | undefined;
  send: (status: number, body: unknown) => void;
  raw: (status: number, contentType: string, body: Buffer, headers?: Record<string, string>) => void;
  problem: (status: number, code: ProblemCode, extra?: Partial<Problem>) => Problem;
}

function cell(s: TargetSet | undefined, level: number): string {
  if (!s) return "";
  if (s.stamps[level - 1]) return `approved (${s.stamps[level - 1]})`;
  if (s.status === "rejected" && s.rejected_level === level) return `rejected (${s.stamps[3] ?? ""})`;
  if (s.status === "pending_approval" && s.level === level) return "pending";
  return "-";
}

function rowsFor(x: TerritoryTargetCtx, month: string): Row[] {
  const id = (k: string) => Number(x.url.searchParams.get(k) ?? 0) || null;
  const [w, d, t] = [id("wing_id"), id("division_id"), id("territory_id")];
  return TERRITORIES.filter((g) => inReach(x.user.scope, g) && (!w || g.wing.id === w) && (!d || g.division.id === d) && (!t || g.id === t)).map((g): Row => {
    const s = x.store.sets.get(`${g.id}:${month}`);
    const pending = s?.status === "pending_approval";
    const writer = WRITERS.includes(x.user.role) && month >= thisMonth();
    return {
      territory: { id: g.id, code: g.code, name: g.name }, division: g.division, wing: g.wing, month,
      target_name: s?.name ?? "", start_date: `${month}-01`, end_date: lastDay(month),
      set_id: s?.set_id ?? null, revision_no: s?.revision_no ?? null, status: s?.status ?? "not_uploaded",
      dmo_status: cell(s, 1), wm_status: cell(s, 2), national_status: cell(s, 3), upload_status: s ? "Uploaded" : "Not Uploaded",
      uploaded_at: s?.uploaded_at ?? null, lines: s?.lines.length ?? 0, total_qty_base: s?.lines.reduce((a, l) => a + l.qty_base, 0) ?? 0,
      approval_request_id: s?.request_id ?? null, approval_row_version: s?.row_version ?? null, current_level: pending ? s!.level : null, reject_reason: s?.reject_reason ?? null,
      can_decide: pending && s!.maker !== x.user.id && LEVEL_ROLES[s!.level - 1]!.includes(x.user.role),
      can_submit: writer && s?.status !== "approved" && !(pending && (s!.maker !== x.user.id || s!.level > 1)),
      reject_count: s?.rejects ?? 0, revise_status: s?.status === "approved" ? (s.revise?.status ?? null) : null,
      can_delete: writer && pending && s!.maker === x.user.id && s!.level === 1,
      can_revise: writer && s?.status === "approved" && s.revise?.status !== "pending_approval" && s.revise?.status !== "approved",
      can_delete_target: writer && s?.status === "approved" && s.revise?.status === "approved",
    };
  });
}

const book = async (data: (string | number | null)[][]) => (await writeExcelFile(data.map((r) => r.map((value) => (value === null ? null : { value })))).toBuffer()) as Buffer;

export async function handleTerritoryTargets(x: TerritoryTargetCtx): Promise<boolean> {
  const { path, method, send, problem, store, user } = x;
  const revising = /^\/v1\/admin\/approvals\/(\d+)\/decide$/.exec(path);
  if (revising && method === "POST" && Number(revising[1]) >= REVISE_BASE) {
    const entry = [...store.sets.entries()].find(([, s]) => s.revise?.request_id === Number(revising[1]));
    const g = entry ? TERRITORIES.find((t) => t.id === Number(entry[0].split(":")[0])) : undefined;
    if (!entry || !g || !inReach(user.scope, g)) return send(404, problem(404, "ERR_NOT_FOUND")), true;
    const v = entry[1].revise!;
    const b = (await x.body()) as { decision?: string; comment?: string } | null;
    if (b?.decision !== "approve" && (b?.decision !== "reject" || Array.from(b.comment ?? "").length < 10)) return send(400, problem(400, "ERR_VALIDATION")), true;
    if (v.status !== "pending_approval" || x.ifMatch !== `"${v.row_version}"`) return send(409, problem(409, "ERR_CONFLICT")), true;
    if (!LEVEL_ROLES[v.level - 1]!.includes(user.role)) return send(403, problem(403, "ERR_FORBIDDEN")), true;
    v.row_version += 1;
    if (b.decision === "reject") v.status = "rejected";
    else if (v.level === 3) v.status = "approved";
    else v.level += 1;
    return send(200, { request_id: v.request_id, status: v.status === "pending_approval" ? "pending" : v.status, row_version: v.row_version, current_level: v.level }), true;
  }
  const decide = /^\/v1\/admin\/approvals\/(\d+)\/decide$/.exec(path);
  if (decide && method === "POST" && Number(decide[1]) >= REQUEST_BASE) {
    const entry = [...store.sets.entries()].find(([, s]) => s.request_id === Number(decide[1]));
    const g = entry ? TERRITORIES.find((t) => t.id === Number(entry[0].split(":")[0])) : undefined;
    if (!entry || !g || !inReach(user.scope, g)) return send(404, problem(404, "ERR_NOT_FOUND")), true;
    const s = entry[1];
    const b = (await x.body()) as { decision?: string; comment?: string; decision_uuid?: string } | null;
    if (!b || (b.decision !== "approve" && b.decision !== "reject") || typeof b.decision_uuid !== "string") return send(400, problem(400, "ERR_VALIDATION")), true;
    if (b.decision === "reject" && Array.from(b.comment ?? "").length < 10) return send(400, problem(400, "ERR_VALIDATION", { errors: [{ pointer: "body.comment", code: "too_short" }] })), true;
    if (s.status !== "pending_approval" || x.ifMatch !== `"${s.row_version}"`) return send(409, problem(409, "ERR_CONFLICT")), true;
    if (s.maker === user.id) return send(409, problem(409, "ERR_SEPARATION_OF_DUTIES")), true;
    if (!LEVEL_ROLES[s.level - 1]!.includes(user.role)) return send(403, problem(403, "ERR_FORBIDDEN")), true;
    const stamp = dhakaStamp(new Date().toISOString());
    s.row_version += 1;
    if (b.decision === "reject") {
      Object.assign(s, { status: "rejected", rejected_level: s.level, reject_reason: b.comment ?? null, rejects: s.rejects + 1 });
      s.stamps[3] = stamp;
    } else {
      s.stamps[s.level - 1] = stamp;
      if (s.level === 3) s.status = "approved";
      else s.level += 1;
    }
    return send(200, { request_id: s.request_id, status: s.status === "pending_approval" ? "pending" : s.status, row_version: s.row_version, current_level: s.level }), true;
  }

  // The revisions of the level targets of a month (the level targets page). One fixed revision in the current month, synthetic.
  if (path === "/v1/admin/target-revisions" && method === "GET") {
    if (!READERS.includes(user.role)) return send(403, problem(403, "ERR_FORBIDDEN")), true;
    const m = x.url.searchParams.get("month") ?? thisMonth();
    const items: Schemas["TargetRevision"][] = m === thisMonth() ? [{ revision_id: 7001, batch_uuid: "7c0f2f0e-6f0e-4d53-9d0b-2f6f6f1a7001", month: m, status: "approved", level: 1, rows: 4, scope_summary: "wing: Dhaka Wing", created_by_user_id: 1, created_at: `${m}-02T04:00:00Z`, approval_request_id: null, change_reason: "Monthly wing target of the month" }] : [];
    return send(200, { items, next_cursor: null }), true;
  }

  if (!path.startsWith("/v1/admin/territory-target-sets")) return false;
  if (!READERS.includes(user.role)) return send(403, problem(403, "ERR_FORBIDDEN")), true;
  const rawMonth = x.url.searchParams.get("month");
  if (rawMonth !== null && !MONTH.test(rawMonth)) return send(400, problem(400, "ERR_VALIDATION", { errors: [{ pointer: "query.month", code: "invalid_value" }] })), true;
  const month = rawMonth ?? thisMonth();

  if (path === "/v1/admin/territory-target-sets" && method === "GET") return send(200, { month, start_date: `${month}-01`, end_date: lastDay(month), items: rowsFor(x, month) }), true;

  if (path === "/v1/admin/territory-target-sets/allocation-report" && method === "GET") {
    const head = ["Wing", "Division", "Territory", "Target Name", "Start Date", "End Date", "DMO Status", "WM Status", "National Status", "Upload Status"];
    const [from, to] = [x.url.searchParams.get("from") ?? `${month}-01`, x.url.searchParams.get("to") ?? lastDay(month)];
    const only = x.url.searchParams.get("territory_ids")?.split(",").map(Number);
    const data = rowsFor(x, from.slice(0, 7)).filter((r) => !only || only.includes(r.territory.id)).map((r) => [r.wing.name, r.division.name, r.territory.name, r.target_name, r.start_date, r.end_date, r.dmo_status, r.wm_status, r.national_status, r.upload_status]);
    return x.raw(200, XLSX, await book([[`Target Allocation Report (${from} To ${to})`], [], [], head, ...data]), { "Content-Disposition": `attachment; filename="Target Allocation Report(${from} to ${to}).xlsx"` }), true;
  }

  if ((path === "/v1/admin/territory-target-sets/template" || path === "/v1/admin/territory-target-sets/grid") && method === "GET") {
    const g = TERRITORIES.find((t) => t.id === Number(x.url.searchParams.get("territory_id")));
    if (!g) return send(404, problem(404, "ERR_NOT_FOUND")), true;
    if (!inReach(user.scope, g)) return send(403, problem(403, "ERR_OUT_OF_SCOPE")), true;
    const s = store.sets.get(`${g.id}:${month}`);
    const grid = mockGrid(g.id, month, s?.lines, s && s.status !== "superseded" ? { set_id: s.set_id, status: s.status } : null);
    if (path.endsWith("/grid")) return send(200, grid), true;
    return x.raw(200, XLSX, await targetWorkbook(targetSheets(grid)), { "Content-Disposition": `attachment; filename="Target Sample ${g.name} ${month}.xlsx"` }), true;
  }

  if (path === "/v1/admin/territory-target-sets/revisions" && method === "GET") {
    const items = [...store.sets.entries()].flatMap(([key, s]): Schemas["TerritoryTargetRevision"][] => {
      const g = TERRITORIES.find((t) => t.id === Number(key.split(":")[0]))!;
      const v = s.revise;
      if (!v || !inReach(user.scope, g)) return [];
      const wait = v.status === "pending_approval";
      return [{ id: v.id, set_id: s.set_id, target_name: s.name, month: key.split(":")[1]!, territory: { id: g.id, code: g.code, name: g.name }, division: g.division, wing: g.wing, status: v.status, approved_level: v.status === "approved" ? 3 : v.level - 1, current_level: wait ? v.level : null, approval_request_id: v.request_id, approval_row_version: v.row_version, can_decide: wait && LEVEL_ROLES[v.level - 1]!.includes(user.role) }];
    });
    return send(200, { items }), true;
  }

  const one = /^\/v1\/admin\/territory-target-sets\/(\d+)(\/revise)?$/.exec(path);
  if (one && (one[2] ? method === "POST" : method === "DELETE")) {
    const id = Number(one[1]);
    const gone = store.deleted.get(id);
    if (gone && !one[2]) return send(200, { set_id: id, ...gone, deleted: true, replayed: true }), true;
    const entry = [...store.sets.entries()].find(([, s]) => s.set_id === id);
    const g = entry ? TERRITORIES.find((t) => t.id === Number(entry[0].split(":")[0])) : undefined;
    if (!entry || !g || !inReach(user.scope, g)) return send(404, problem(404, "ERR_NOT_FOUND")), true;
    if (!WRITERS.includes(user.role)) return send(403, problem(403, "ERR_FORBIDDEN")), true;
    const s = entry[1];
    if (one[2]) {
      const b = (await x.body()) as { request_uuid?: string } | null;
      if (typeof b?.request_uuid !== "string") return send(400, problem(400, "ERR_VALIDATION")), true;
      const replayed = s.revise?.uuid === b.request_uuid;
      if (!replayed && (s.status !== "approved" || s.revise?.status === "pending_approval" || s.revise?.status === "approved")) return send(409, problem(409, "ERR_CONFLICT")), true;
      if (!replayed) {
        const n = store.nextId++;
        s.revise = { id: n, uuid: b.request_uuid, status: "pending_approval", level: 1, row_version: 1, request_id: REVISE_BASE + n };
      }
      return send(200, { set_id: id, revise_status: s.revise!.status, approval_request_id: s.revise!.request_id, replayed }), true;
    }
    const free = (s.status === "pending_approval" && s.maker === user.id && s.level === 1) || (s.status === "approved" && s.revise?.status === "approved");
    if (!free) return send(409, problem(409, "ERR_CONFLICT", { errors: [{ pointer: "path.set_id", code: s.status === "approved" ? "revise_required" : "approval_started" }] })), true;
    store.sets.delete(entry[0]);
    const territory = { territory_id: g.id, month: entry[0].split(":")[1]! };
    store.deleted.set(id, territory);
    return send(200, { set_id: id, ...territory, deleted: true, replayed: false }), true;
  }

  if (path === "/v1/admin/territory-target-sets" && method === "PUT") {
    if (!WRITERS.includes(user.role)) return send(403, problem(403, "ERR_FORBIDDEN")), true;
    const b = (await x.body()) as { batch_uuid?: string; territory_id?: number; month?: string; rows?: Line[]; dry_run?: boolean; change_reason?: string; preview_sha256?: string; grid_sha256?: string } | null;
    if (!b || typeof b.batch_uuid !== "string" || typeof b.territory_id !== "number" || typeof b.month !== "string" || !MONTH.test(b.month) || !Array.isArray(b.rows) || b.rows.length < 1 || typeof b.dry_run !== "boolean") return send(400, problem(400, "ERR_VALIDATION")), true;
    const g = TERRITORIES.find((t) => t.id === b.territory_id);
    if (!g) return send(404, problem(404, "ERR_NOT_FOUND")), true;
    if (!inReach(user.scope, g)) return send(403, problem(403, "ERR_OUT_OF_SCOPE")), true;
    // portal-familiarity (contract 1.67.0): the reason is optional; one that is sent must still be 10 characters or more.
    if (!b.dry_run && b.change_reason !== undefined && Array.from(b.change_reason).length < 10) return send(400, problem(400, "ERR_VALIDATION", { errors: [{ pointer: "body.change_reason", code: "too_short" }] })), true;
    const errors: { row: number; column: string; code: string; route_code?: string }[] = [];
    const seen = new Set<string>();
    if (b.month < thisMonth()) errors.push({ row: 0, column: "month", code: "past_month" });
    b.rows.forEach((r, i) => {
      const route = ROUTES.find((q) => q.code === r.route_code);
      if (!route) errors.push({ row: i + 1, column: "route", code: "unknown_route" });
      else if (route.kind !== "sr") errors.push({ row: i + 1, column: "route", code: "not_selling_route" });
      else if (route.territory_id !== g.id) errors.push({ row: i + 1, column: "route", code: "route_not_in_territory" });
      if (!VARIANTS.some((v) => v.id === r.variant_id)) errors.push({ row: i + 1, column: "variant", code: "unknown_variant" });
      if (!Number.isSafeInteger(r.qty_base) || r.qty_base < 0) errors.push({ row: i + 1, column: "quantity", code: "invalid_quantity" });
      const k = `${r.route_code}|${r.variant_id}`;
      if (seen.has(k)) errors.push({ row: i + 1, column: "route", code: "duplicate_row" });
      seen.add(k);
    });
    if (b.grid_sha256 !== undefined) {
      const grid = mockGrid(g.id, b.month);
      if (b.grid_sha256 !== grid.grid_sha256) return send(409, problem(409, "ERR_CONFLICT")), true;
      for (const r of grid.routes) if (!b.rows.some((q) => q.route_code === r.code)) errors.push({ row: 0, column: "route", code: "missing_route", route_code: r.code });
    }
    const lines = b.rows.filter((r) => r.qty_base > 0);
    const hash = Buffer.from(JSON.stringify([b.territory_id, b.month, b.rows])).toString("hex").padEnd(64, "0").slice(-64).replace(/[^0-9a-f]/g, "0");
    const name = territoryTargetName(g.name, b.month);
    const noSr = [...new Set(lines.map((l) => l.route_code))].filter((c) => ROUTES.find((q) => q.code === c)?.sr === "").map((route_code) => ({ route_code, code: "route_has_no_sr" as const }));
    const summary = {
      batch_uuid: b.batch_uuid, dry_run: b.dry_run, territory_id: g.id, month: b.month, target_name: name, rows: b.rows.length, lines: lines.length,
      routes: new Set(lines.map((l) => l.route_code)).size, variants: new Set(lines.map((l) => l.variant_id)).size, total_qty_base: lines.reduce((a, l) => a + l.qty_base, 0),
      errors, errors_truncated: false, warnings: noSr, content_sha256: hash, replayed: false,
    };
    if (b.dry_run) return send(200, summary), true;
    if (errors.length) return send(400, problem(400, "ERR_VALIDATION", { errors: errors.map((e) => ({ pointer: `body.rows/${Math.max(e.row - 1, 0)}/${({ route: "route_code", variant: "variant_id", quantity: "qty_base", month: "month" } as Record<string, string>)[e.column]}`, code: e.code })) })), true;
    if (lines.length === 0) return send(400, problem(400, "ERR_VALIDATION", { errors: [{ pointer: "body.rows", code: "empty_set" }] })), true;
    if (b.preview_sha256 !== undefined && b.preview_sha256 !== hash) return send(409, problem(409, "ERR_CONFLICT")), true;
    const key = `${g.id}:${b.month}`;
    const cur = store.sets.get(key);
    const replay = [...store.sets.values()].find((s) => s.batch_uuid === b.batch_uuid);
    if (replay) return replay.hash === hash ? (send(200, { batch_uuid: b.batch_uuid, dry_run: false, territory_id: g.id, month: b.month, rows: b.rows.length, content_sha256: hash, set_id: replay.set_id, status: replay.status, approval_request_id: replay.request_id, replayed: true }), true) : (send(409, problem(409, "ERR_CONFLICT")), true);
    if (cur?.status === "pending_approval" && cur.maker !== user.id) return send(409, problem(409, "ERR_CONFLICT")), true;
    if (cur?.status === "approved" || (cur?.status === "pending_approval" && cur.level > 1)) return send(409, problem(409, "ERR_CONFLICT", { errors: [{ pointer: "body.territory_id", code: cur.status === "approved" ? "revise_required" : "approval_started" }] })), true;
    const n = store.nextId++;
    const set: TargetSet = {
      set_id: n, revision_no: (cur?.revision_no ?? 0) + 1, status: "pending_approval", name, lines, maker: user.id, uploaded_at: dhakaStamp(new Date().toISOString()),
      request_id: REQUEST_BASE + n, row_version: 1, level: 1, stamps: [], rejected_level: null, reject_reason: null, batch_uuid: b.batch_uuid, hash, rejects: cur?.rejects ?? 0, revise: null,
    };
    store.sets.set(key, set);
    return send(200, { ...summary, set_id: set.set_id, status: set.status, approval_request_id: set.request_id }), true;
  }
  return send(404, problem(404, "ERR_NOT_FOUND")), true;
}
