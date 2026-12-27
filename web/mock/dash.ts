// Dashboard and report endpoints of the mock API. Typed with the generated contract types; every figure comes from mock/seed.ts.
import { randomUUID } from "node:crypto";
import type { Problem, ProblemCode, Role, ScopeSummary, Schemas } from "../src/contract/types";
import { handleCalls } from "./calls";
import { handleFlagged } from "./flagged";
import { handleNational } from "./national";
import { geoReport } from "./geo-reports";
import { GEO, OUTLETS, PRODUCT_NODES, SEED_DATE, SKUS, controlTotals, pct, routesInScope, sum, type SeedRoute } from "./seed";


/** The seeded category split of one route (80/10/6/4 percent of its net sales; sticks, sticks, pieces, dozens), zero when the route sold nothing. */
function routeCategories(r: SeedRoute): Schemas["CategoryVolume"][] {
  if (r.net_mtk <= 0) return [];
  const part = (f: number): number => Math.round(r.net_mtk * f);
  return [
    { category_code: "cigarette", base_unit: "stick", qty_base: Math.round(r.memos * 40), net_mtk: part(0.8) },
    { category_code: "bidi", base_unit: "stick", qty_base: Math.round(r.memos * 300), net_mtk: part(0.1) },
    { category_code: "lighter", base_unit: "piece", qty_base: Math.round(r.memos * 3), net_mtk: part(0.06) },
    { category_code: "match", base_unit: "dozen", qty_base: Math.round(r.memos * 2), net_mtk: r.net_mtk - part(0.8) - part(0.1) - part(0.06) },
  ];
}

type Cell = string | number | boolean | null;
type Row = Record<string, Cell>;
type Col = Schemas["ReportColumn"];

export interface DashCtx {
  /** The server reveals personal data only to a role holding pii.reveal while its re-auth window is open. */
  piiOpen: boolean;
  user: { role: Role; scope: ScopeSummary; id: number; name: string; password: string };
  method: string;
  path: string;
  url: URL;
  body: () => Promise<unknown>;
  send: (status: number, body: unknown, headers?: Record<string, string | string[]>) => void;
  raw: (status: number, contentType: string, body: string | Buffer, headers?: Record<string, string>) => void;
  problem: (status: number, code: ProblemCode, extra?: Partial<Problem>) => Problem;
  store: DashStore;
  /** Where this mock listens, for links to its own files. */
  origin: string;
}

export interface DashStore {
  /** Reads of the scripted export job. */
  exportReads?: number;
  /** Simulated "now" (ISO), so the 17:00 take-action rule is testable. */
  now: string | null;
  actions: Schemas["TrackingAction"][];
  leave: Schemas["LeaveApplication"][];
  /** tso-manual W1 (LV-19): the note of each decision (DecisionRequest.note), by leave_uuid; the contract returns no note. */
  leaveNotes: Record<string, string | null>;
  exceptionDecisions: Record<string, "reviewed" | "dismissed" | "confirmed">;
  exports: { reportKey: string; format: string; query: unknown; user: number; at: string }[];
  passwords: Record<number, string>;
  /** Videos added in the admin portal (F-WEB-035 shows them without a deploy). */
  tutorialExtra: Schemas["TutorialItem"][];
}

export function freshDashStore(): DashStore {
  return {
    now: null,
    actions: [],
    leave: [
      // tso-manual W1 (LV-19): the read-only applicant members of contract 1.10.0
      { leave_uuid: "11111111-1111-4111-8111-111111111111", user_id: 2001, leave_type_code: "casual", from_date: "2026-10-12", to_date: "2026-10-13", days: 2, reason: "Family event", status: "pending", applicant_username: "tso334", applicant_name: "Rahim Uddin", territory_name: "Banani" },
      { leave_uuid: "22222222-2222-4222-8222-222222222222", user_id: 2005, leave_type_code: "sick", from_date: "2026-10-08", to_date: "2026-10-08", days: 1, reason: "Fever", status: "pending", applicant_username: "tso335", applicant_name: "Salma Begum", territory_name: "Gulshan" },
    ],
    leaveNotes: {},
    exceptionDecisions: {},
    exports: [],
    passwords: {},
    tutorialExtra: [],
  };
}

const c = (key: string, label_en: string, type: Col["type"], extra: Partial<Col> = {}): Col => ({ key, label_en, label_bn: label_en, type, ...extra });
const FIELD = {
  route: c("route_name", "Route", "string"),
  zone: c("zone", "Zone", "string"),
  user: c("user_name", "SR", "string"),
  target: c("target_outlets", "Target outlets", "integer"),
  visited: c("visited", "Visited", "integer"),
  success: c("successful", "Successful (STD)", "integer"),
  memos: c("memos", "Memos", "integer"),
  net: c("net_mtk", "Net sales", "mtk"),
  gross: c("gross_mtk", "Gross sales", "mtk"),
  strike: c("strike_pct", "Strike rate", "pct"),
  geo: c("geo_pct", "Geo valid", "pct"),
  force: c("force_sale", "Force sale", "integer"),
  mock: c("mock_visits", "Mock visits", "integer"),
  susp: c("suspicious", "Suspicious visits", "integer"),
  free: c("free_qty", "Free sample qty", "integer"),
  offline: c("offline_memos", "Offline memos", "integer"),
  online: c("online_memos", "Online memos", "integer"),
  state: c("state", "Final submit", "string"),
  first: c("first_submit_at", "First submit", "timestamp"),
  last: c("last_submit_at", "Last submit", "timestamp"),
  login: c("logged_in_at", "Check-in", "timestamp"),
  dl_min: c("download_min", "Download MIN", "timestamp"),
  ul_max: c("upload_max", "Upload MAX", "timestamp"),
  count: c("event_count", "Count", "integer"),
  date: c("business_date", "Date", "date"),
  source: c("source", "Source", "string"),
};
type RouteField = keyof typeof FIELD;

function routeRow(rt: SeedRoute): Row {
  return {
    route_name: rt.route_name, zone: `Z-${rt.zone_id}`, user_name: rt.user_name, target_outlets: rt.target_outlets, visited: rt.visited, successful: rt.successful, memos: rt.memos,
    net_mtk: rt.net_mtk, gross_mtk: rt.gross_mtk, strike_pct: pct(rt.successful, rt.visited), geo_pct: pct(rt.geo_valid, rt.visited), force_sale: rt.force_sale, mock_visits: rt.mock_visits,
    suspicious: rt.suspicious, free_qty: rt.free_qty, offline_memos: rt.offline_memos, online_memos: rt.memos - rt.offline_memos,
    state: rt.state === "final_submitted" ? "Done" : "Not Done", first_submit_at: rt.submitted_at, last_submit_at: rt.submitted_at, logged_in_at: rt.logged_in_at,
    download_min: rt.logged_in_at, upload_max: rt.submitted_at, event_count: rt.memos,
    route_id: rt.route_id, business_date: SEED_DATE, source: rt.route_id % 2 === 0 ? "Market" : "Warehouse",
  };
}

/** Route-day reports: a column list over the route-day projection. `sum` columns get a totals row. */
const ROUTE_REPORTS: Record<string, { fields: RouteField[]; sum: RouteField[] }> = {
  "route-std": { fields: ["route", "target", "visited", "success", "strike"], sum: ["target", "visited", "success"] },
  "route-memo": { fields: ["route", "memos", "net"], sum: ["memos", "net"] },
  "std-memo": { fields: ["route", "success", "memos", "net"], sum: ["success", "memos", "net"] },
  "sr-efficiency": { fields: ["user", "target", "visited", "success", "memos", "strike", "geo"], sum: ["target", "visited", "success", "memos"] },
  "sr-air-summary": { fields: ["date", "route", "user", "success", "memos"], sum: ["success", "memos"] },
  "sr-air-top-division": { fields: ["date", "route", "user", "success", "memos"], sum: ["success", "memos"] },
  "sr-air-top-territory": { fields: ["date", "route", "user", "success", "memos"], sum: ["success", "memos"] },
  "sr-air-top-zone": { fields: ["date", "route", "user", "success", "memos"], sum: ["success", "memos"] },
  "sr-air-top-sr": { fields: ["date", "route", "user", "success", "memos"], sum: ["success", "memos"] },
  "sr-air-raw": { fields: ["date", "route", "user", "success", "memos"], sum: ["success", "memos"] },
  "sr-air-first-call": { fields: ["date", "route", "user", "success", "memos"], sum: ["success", "memos"] },
  "sr-air-memo-one-sku": { fields: ["date", "route", "user", "success", "memos"], sum: ["success", "memos"] },
  "sr-air-memo-two-sku": { fields: ["date", "route", "user", "success", "memos"], sum: ["success", "memos"] },
  "sr-air-memo-no-blm": { fields: ["date", "route", "user", "success", "memos"], sum: ["success", "memos"] },
  "sr-air-memo-no-internet": { fields: ["date", "route", "user", "success", "memos"], sum: ["success", "memos"] },
  "sr-air-short-calls": { fields: ["date", "route", "user", "success", "memos"], sum: ["success", "memos"] },
  "sr-air-outside-geo": { fields: ["date", "route", "user", "success", "memos"], sum: ["success", "memos"] },
  "route-bsr-cpr": { fields: ["route", "visited", "success", "strike"], sum: ["visited", "success"] },
  // lane reports-sales: the five sales reports as route-day lists (the real ones are wide, their columns follow the product level)
  "std-memo-by-route": { fields: ["route", "memos", "net"], sum: ["memos", "net"] },
  "by-outlet-product": { fields: ["route", "memos", "net"], sum: ["memos", "net"] },
  "cpr-bsr-by-route": { fields: ["route", "target", "success", "strike"], sum: ["target", "success"] },
  "online-offline-sales": { fields: ["route", "online", "offline", "memos"], sum: ["online", "offline", "memos"] },
  "online-offline-calls": { fields: ["route", "online", "offline", "memos"], sum: ["online", "offline", "memos"] },
  "tso-top-sheet": { fields: ["zone", "target", "visited", "success", "strike", "geo", "memos"], sum: ["target", "visited", "success", "memos"] },
  "data-entry-log": { fields: ["route", "dl_min", "ul_max", "count"], sum: ["count"] },
  "download-upload-log": { fields: ["route", "dl_min", "ul_max", "count"], sum: ["count"] },
  "final-submit-zone-log": { fields: ["zone", "state", "first", "last", "count"], sum: ["count"] },
  "final-submit-log": { fields: ["zone", "route", "state", "first", "last", "count"], sum: ["count"] },
  "online-offline": { fields: ["route", "online", "offline", "memos"], sum: ["online", "offline", "memos"] },
  "free-sample": { fields: ["route", "free"], sum: ["free"] },
  "gigo": { fields: ["user", "login", "geo"], sum: [] },
  "tso-sr-daily-workbook": { fields: ["user", "login", "geo"], sum: [] },
  "gigo-workbook": { fields: ["user", "login", "geo"], sum: [] },
  "suspicious-location": { fields: ["date", "route", "user", "mock", "susp"], sum: ["mock", "susp"] },
  "memo-number-gaps": { fields: ["user", "memos", "offline"], sum: ["memos"] },
    "amo-call": { fields: ["user", "visited", "success", "memos"], sum: ["visited", "success", "memos"] },
  "dss-by-route": { fields: ["route", "memos", "net", "gross"], sum: ["memos", "net", "gross"] },
  // contract 1.66.0 (lane reports-parity-2): workbook keys, xlsx only (an export job); the mock lists them so the key list stays the contract's
  "sr-efficiency-workbook": { fields: ["route", "user", "success", "memos"], sum: ["success", "memos"] },
  "online-offline-workbook": { fields: ["route", "memos", "net"], sum: ["memos", "net"] },
  // contract 1.68.0 (lane national-reports)
  "superstar-campaign": { fields: ["route", "memos"], sum: ["memos"] },
  "campaign-gift-redemption": { fields: ["route", "memos"], sum: ["memos"] },
  "report-pick-list": { fields: ["route", "memos"], sum: ["memos"] },
  "trend-setter": { fields: ["route", "memos"], sum: ["memos"] },
  "maxim-trend-setter": { fields: ["route", "memos"], sum: ["memos"] },
  "superstar-reward": { fields: ["route", "memos"], sum: ["memos"] },
  "tri-max-reward": { fields: ["route", "memos"], sum: ["memos"] },
  "outlet-reach": { fields: ["route", "memos"], sum: ["memos"] },
  "match-box-lifting-star": { fields: ["route", "memos"], sum: ["memos"] },
  "unique-memo": { fields: ["route", "memos"], sum: ["memos"] },
  "browse-retailer": { fields: ["route", "memos"], sum: ["memos"] },
  "dss": { fields: ["route", "memos", "net", "gross"], sum: ["memos", "net", "gross"] },
  "ds-rrs": { fields: ["route", "memos", "gross", "net"], sum: ["memos", "gross", "net"] },
  "qc-report": { fields: ["source", "route", "visited", "success"], sum: ["visited", "success"] },
  "route-qc": { fields: ["route", "visited", "success"], sum: ["visited", "success"] },
  "leaderboard": { fields: ["zone", "target", "net", "strike"], sum: ["target", "net"] },
  "by-route-geo-capture": { fields: ["route", "target", "geo"], sum: ["target"] },
  "sr-outlets": { fields: ["user", "target", "visited"], sum: ["target", "visited"] },
  "by-outlet-by-day": { fields: ["route", "visited", "success", "net"], sum: ["visited", "success", "net"] },
  "outlet-approval": { fields: ["route", "target", "visited"], sum: ["target", "visited"] },
  "outlet-requests": { fields: ["route", "target", "visited"], sum: ["target", "visited"] },
};

function inScope(user: DashCtx["user"], q: Schemas["ReportQuery"] | null): SeedRoute[] {
  let rows = routesInScope(user.scope.nodes);
  const g = q?.geo;
  if (g?.territory?.length) rows = rows.filter((x) => g.territory!.includes(x.territory_id));
  if (g?.zone?.length) rows = rows.filter((x) => g.zone!.includes(x.zone_id));
  if (g?.route?.length) rows = rows.filter((x) => g.route!.includes(x.route_id));
  if (g?.division?.length) rows = rows.filter((x) => g.division!.includes(x.division_id));
  if (g?.wing?.length) rows = rows.filter((x) => g.wing!.includes(x.wing_id));
  return rows;
}

const ADMIN_READ: Role[] = ["ADMIN", "SUPERADMIN", "SUPPORT", "ANALYST"];

function build(key: Schemas["ReportKey"], user: DashCtx["user"], q: Schemas["ReportQuery"], piiOpen: boolean): { columns: Col[]; rows: Row[]; totals: Row | null } | null {
  const pii = piiOpen;
  if (key === "retailer-list" || key === "by-outlet") {
    const reach = new Set(inScope(user, q).map((x) => x.route_id));
    let rows = OUTLETS.filter((o) => reach.has(o.route_id));
    if (q.active_status && q.active_status !== "all") rows = rows.filter((o) => o.status === q.active_status);
    if (q.outlet_code) rows = rows.filter((o) => o.code === q.outlet_code);
    const columns = [c("code", "Outlet code", "string"), c("name", "Outlet", "string"), c("owner_name", "Owner", "string", { pii: true }), c("phone", "Phone", "string", { pii: true }), c("sub_channel", "Sub channel", "string"), c("status", "Status", "string"), ...(key === "by-outlet" ? [c("visits", "Visits", "integer"), c("memos", "Memos", "integer"), c("dues_mtk", "Dues", "mtk")] : [])];
    return { columns, rows: rows.map((o) => ({ code: o.code, name: o.name, owner_name: pii ? o.owner_name : null, phone: pii ? o.phone : null, sub_channel: o.sub_channel, status: o.status, visits: 1, memos: 1, dues_mtk: 12_500 })), totals: null };
  }
  if (key === "report-pick-list" && q.pick_list === "sub_channel") {
    const names = ["General trade", "Modern trade", "HoReCa"];
    return { columns: [c("id", "Id", "integer"), c("label", "Label", "string"), c("ord", "Order", "integer")], rows: names.map((label, i) => ({ id: i + 1, label, ord: i + 1 })), totals: null };
  }
  if (key === "sku-list") {
    const columns = [c("product", "Product Name", "string"), c("name", "SKU Name", "string"), c("short_name", "Short Name", "string"), c("pack_size", "Pack Size", "integer"), c("sort", "Sort", "integer"), c("retail_price_mtk", "Outlet price", "mtk"), ...(pii ? [c("trade_price_mtk", "Distributor price", "mtk")] : []), c("code", "Code", "string"), c("status", "Status", "string")];
    const rows = SKUS.filter((s) => !q.active_status || q.active_status === "all" || s.status === q.active_status);
    return { columns, rows: rows.map((s, i) => ({ product: s.name, name: s.name, short_name: s.name, pack_size: 20, sort: i + 1, code: s.code, retail_price_mtk: s.retail_mtk, ...(pii ? { trade_price_mtk: s.trade_mtk } : {}), status: s.status })), totals: null };
  }
  if (key === "geofence-calibration") {
    const reach = inScope(user, q);
    const bands: [string, number, number][] = [["0-25", 55, 0], ["25-50", 25, 0], ["50-100", 15, 40], ["100+", 5, 100]];
    const total = sum(reach, (r) => r.visited);
    const rows = bands.map(([band, share, force]): Row => ({ distance_band_m: band, geo_class: "Urban", territory: "T", visits: Math.round((total * share) / 100), force_sale_share: force }));
    return { columns: [c("distance_band_m", "Distance band (m)", "string"), c("geo_class", "Geo class", "string"), c("territory", "Territory", "string"), c("visits", "Visits", "integer"), c("force_sale_share", "Force-sale share", "pct")], rows: total === 0 ? [] : rows, totals: null };
  }
  // tso-manual W1 (XA-02, XA-03): the two TSO My Call reports as the server lists them (B3: tso-visit-log; the task planner with
  // assigned by, route, label and comment). One row per seeded SR route-day in scope, so scope and the empty case behave as above.
  if (key === "task-planner" || key === "tso-visit-log") {
    const rows = inScope(user, q).filter((r) => r.kind === "sr");
    const zone = (r: SeedRoute) => GEO.find((g) => g.level === "zone" && g.id === r.zone_id)?.name ?? `Z-${r.zone_id}`;
    const tso = (r: SeedRoute) => (r.territory_id === 334 ? "tso334" : "tso335");
    const done = (r: SeedRoute) => r.state === "sales_submitted" || r.state === "final_submitted";
    if (key === "task-planner") {
      const columns = [c("business_date", "Date", "date", { label_bn: "তারিখ" }), c("task_type_code", "Type", "string", { label_bn: "ধরন" }), c("label", "Label", "string", { label_bn: "লেবেল" }), c("title", "Task", "string", { label_bn: "কাজ" }), c("assigned_by", "Assigned by", "string", { label_bn: "যিনি দিয়েছেন" }), c("assignee", "Assignee", "string", { label_bn: "যাকে দেওয়া" }), c("route", "Route", "string", { label_bn: "রুট" }), c("outlet_code", "Outlet code", "string", { label_bn: "আউটলেট কোড" }), c("outlet_name", "Outlet", "string", { label_bn: "আউটলেট" }), c("due_date", "Due", "date", { label_bn: "শেষ তারিখ" }), c("status", "Status", "string", { label_bn: "অবস্থা" }), c("comment", "Comment", "string", { label_bn: "মন্তব্য" }), c("resolved_at", "Resolved at", "timestamp", { label_bn: "সমাধানের সময়" })];
      const out = rows.map((r): Row => ({ business_date: SEED_DATE, task_type_code: "stock_check", label: "Stock check", title: `Check the stock at Outlet ${r.route_name} 1`, assigned_by: tso(r), assignee: r.user_id === 1001 ? "sr334001" : `sr${r.user_id}`, route: r.route_name, outlet_code: `O-${r.route_id}-1`, outlet_name: `Outlet ${r.route_name} 1`, due_date: SEED_DATE, status: done(r) ? "completed" : "open", comment: done(r) ? "Stock refilled" : null, resolved_at: done(r) ? r.submitted_at : null }));
      return { columns, rows: q.outlet_code ? out.filter((x) => x.outlet_code === q.outlet_code) : out, totals: null };
    }
    const columns = [c("plan_date", "Plan date", "date", { label_bn: "পরিকল্পনার তারিখ" }), c("tso", "TSO", "string", { label_bn: "টিএসও" }), c("zone", "Zone", "string", { label_bn: "জোন" }), c("route", "Route", "string", { label_bn: "রুট" }), c("outlet_code", "Outlet code", "string", { label_bn: "আউটলেট কোড" }), c("outlet_name", "Outlet", "string", { label_bn: "আউটলেট" }), c("status", "Status", "string", { label_bn: "অবস্থা" }), c("completed_at", "Completed at", "timestamp", { label_bn: "সম্পন্নের সময়" }), c("sr_visits_regularly", "Does the SR visit your shop regularly?", "string", { label_bn: "SR আপনার দোকান নিয়মিত ভিজিট করে?" }), c("sr_prints_memo", "Does the SR give you a printed memo regularly?", "string", { label_bn: "SR নিয়মিত মেমো প্রিন্ট করে দেয়?" }), c("delegate_task", "Task delegated", "bool", { label_bn: "কাজ দেওয়া হয়েছে" }), c("task", "Task", "string", { label_bn: "কাজ" }), c("task_status", "Task status", "string", { label_bn: "কাজের অবস্থা" })];
    const out = rows.map((r): Row => ({ plan_date: SEED_DATE, tso: tso(r), zone: zone(r), route: r.route_name, outlet_code: `O-${r.route_id}-1`, outlet_name: `Outlet ${r.route_name} 1`, status: done(r) ? "completed" : "pending", completed_at: done(r) ? r.submitted_at : null, sr_visits_regularly: done(r) ? "হ্যাঁ, প্রতিদিন আসে" : null, sr_prints_memo: done(r) ? "হ্যাঁ" : null, delegate_task: done(r) && r.route_id % 2 === 1, task: done(r) && r.route_id % 2 === 1 ? "Stock check" : null, task_status: done(r) && r.route_id % 2 === 1 ? "open" : null }));
    return { columns, rows: out, totals: null };
  }
  const geo = geoReport(key, inScope(user, q), q, pii);
  if (geo) return geo;
  // lane reports-master (docs/reports/09, 08, 00): the promotion report, the Astha outlet report and the nine product master sheets, as the server lists them.
  if (key === "promotion") {
    const columns = [c("business_date", "Date", "date"), c("wing_code", "Wing_Code", "string"), c("wing", "Wing", "string"), c("division_code", "Division_Code", "string"), c("division", "Division", "string"), c("territory_code", "Territory_Code", "string"), c("territory", "Territory", "string"), c("house_code", "House_Code", "string"), c("house", "House", "string"), c("zone_code", "Zone_Code", "string"), c("zone", "Zone", "string"), c("route_code", "Route_Code", "string"), c("route", "Route", "string"), c("brand", "Brand", "string"), c("discount_type", "Discount_Type", "string"), c("volume", "Volume", "integer"), c("value_mtk", "Value", "mtk"), c("category", "Category", "string")];
    const geo = (r: SeedRoute) => ({ business_date: SEED_DATE, wing_code: `W${r.wing_id}`, wing: `Wing ${r.wing_id}`, division_code: `D${r.division_id}`, division: `Division ${r.division_id}`, territory_code: `T${r.territory_id}`, territory: `Territory ${r.territory_id}`, house_code: `H${r.zone_id}`, house: `House ${r.zone_id}`, zone_code: `Z${r.zone_id}`, zone: `Zone ${r.zone_id}`, route_code: `R${r.route_id}`, route: r.route_name });
    const rows = inScope(user, q).filter((r) => r.kind === "sr" && r.memos > 0).flatMap((r): Row[] => [
      { ...geo(r), brand: "Price incentive", discount_type: "Absolute Cash", volume: 0, value_mtk: r.memos * 12_500, category: "cigarette" },
      { ...geo(r), brand: "Buy 20 get 2", discount_type: "Gift", volume: r.memos * 2, value_mtk: 0, category: "cigarette" },
      { ...geo(r), brand: "Lighter with a match box", discount_type: "Product Discount", volume: r.memos, value_mtk: 0, category: "lighter" },
    ]);
    const cats = q.category ?? [];
    const kept = cats.length ? rows.filter((x) => (cats.includes(1) ? x.category === "cigarette" : x.category === "lighter")) : rows;
    return { columns, rows: kept, totals: { value_mtk: sum(kept, (x) => Number(x.value_mtk)) } };
  }
  if (key === "astha") {
    const columns = [c("sl", "SL", "integer"), c("wing", "Wing", "string"), c("division", "Division", "string"), c("territory_code", "Territory Code", "string"), c("territory", "Territory", "string"), c("zone", "Zone", "string"), c("route_code", "Route Code", "string"), c("route", "Route", "string"), c("route_frequency", "Route Frequency", "integer"), c("outlet_name", "Astha Outlet Name", "string"), c("outlet_code", "Outlet Code", "string"), c("mobile_no", "Mobile No", "string", { pii: true }), c("astha_category", "Astha Category", "string"), c("volume_target", "Volume: Total Target", "decimal"), c("volume_till_date", "Volume: Till Date Volume", "integer"), c("volume_achievement_pct", "Volume: Achievement %", "pct"), c("volume_remaining", "Volume: Remaining Volume", "decimal"), c("value_target_mtk", "Value: Total Target", "mtk"), c("value_till_date_mtk", "Value: Till Date Value", "mtk"), c("value_achievement_pct", "Value: Achievement %", "pct"), c("value_remaining_mtk", "Value: Remaining Value", "mtk"), c("memo_target", "Memo: Total Target", "integer"), c("memo_till_date", "Memo: Till Date Memo", "integer"), c("memo_achievement_pct", "Memo: Achievement %", "pct"), c("memo_remaining", "Memo: Remaining Memo", "integer"), c("brands_with_target", "Brands with a target", "integer"), c("brands_reached", "Brands reached", "integer")];
    const rows = inScope(user, q).filter((r) => r.kind === "sr").map((r, i): Row => {
      const target = 1_000 + r.route_id * 10, done = Math.min(target, r.memos * 20), memoTarget = 12;
      return { sl: i + 1, wing: `Wing ${r.wing_id}`, division: `Division ${r.division_id}`, territory_code: `T${r.territory_id}`, territory: `Territory ${r.territory_id}`, zone: `Zone ${r.zone_id}`, route_code: `R${r.route_id}`, route: r.route_name, route_frequency: 6, outlet_name: `Astha Outlet ${r.route_id}`, outlet_code: `A-${r.route_id}`, mobile_no: pii ? "01700000000" : null, astha_category: "Gold", volume_target: target, volume_till_date: done, volume_achievement_pct: pct(done, target), volume_remaining: target - done, value_target_mtk: target * 8_000, value_till_date_mtk: done * 7_500, value_achievement_pct: pct(done * 7_500, target * 8_000), value_remaining_mtk: target * 8_000 - done * 7_500, memo_target: memoTarget, memo_till_date: Math.min(memoTarget, r.memos), memo_achievement_pct: pct(Math.min(memoTarget, r.memos), memoTarget), memo_remaining: Math.max(memoTarget - r.memos, 0), brands_with_target: 2, brands_reached: done >= target ? 2 : 1 };
    });
    return { columns, rows, totals: null };
  }
  // lane portal-parity (D-PORTAL-PARITY-05): one row per route, a column per product of the level, then the category total. A memo is ten sticks here.
  if (key === "route-std-live") {
    const products = PRODUCT_NODES.filter((n) => n.level === (q.product_type ?? "category") && (!q.products?.length || q.products.includes(n.id)) && (n.level !== "category" || !q.category?.length || q.category.includes(n.id)));
    const columns = [c("wing", "Wing", "string"), c("division", "Division", "string"), c("territory", "Territory", "string"), c("zone", "Zone", "string"), c("route", "Route", "string"), ...products.map((p) => c(`p${p.id}_std`, p.name, "integer")), c("c1_std", "Total Cigarette", "integer")];
    const place = (id: number, level: string) => GEO.find((g) => g.level === level && g.id === id)?.name ?? String(id);
    const rows = inScope(user, q).map((r): Row => ({ wing: place(r.wing_id, "wing"), division: place(r.division_id, "division"), territory: place(r.territory_id, "territory"), zone: place(r.zone_id, "zone"), route: r.route_name, ...Object.fromEntries(products.map((p, i) => [`p${p.id}_std`, i === 0 ? r.memos * 1_000 : 0])), c1_std: r.memos * 1_000 }));
    return { columns, rows, totals: { c1_std: sum(rows, (x) => Number(x.c1_std)) } };
  }
  // lane portal-parity (D-PORTAL-PARITY-10): with a location the Top Sheet grades each route: its achievement in the column of its grade, the share of routes above a route.
  if (key === "tso-top-sheet" && q.location) {
    const levels = ["wing", "division", "territory", "zone", "route"].slice(0, ["wing", "division", "territory", "zone", "route"].indexOf(q.location) + 1);
    const brands = PRODUCT_NODES.filter((n) => n.level === "brand" && q.products?.includes(n.id)).map((n) => ({ id: n.id, name: n.name }));
    const blocks = q.product_type === "brand" && brands.length ? brands : [{ id: 0, name: "Total" }, ...brands];
    const place = (id: number, level: string) => GEO.find((g) => g.level === level && g.id === id)?.name ?? String(id);
    const label = (r: SeedRoute, l: string) => (l === "route" ? r.route_name : place(Number(r[`${l}_id` as "zone_id"]), l));
    const groups = new Map<string, SeedRoute[]>();
    for (const r of inScope(user, q).filter((x) => x.kind === "sr")) {
      const k = levels.map((l) => r[`${l}_id` as "zone_id"]).join("/");
      groups.set(k, [...(groups.get(k) ?? []), r]);
    }
    const ach = { sales: (r: SeedRoute) => (r.route_id * 37 % 80) / 100 + 0.4, memo: (r: SeedRoute) => Math.min(r.memos, 9) / 100 };
    const grade = (v: number) => (v >= 1 ? "a" : v >= 0.9 ? "b" : v >= 0.8 ? "c" : "d");
    const cells = (rs: SeedRoute[], id: number): Row => Object.fromEntries((["sales", "memo"] as const).flatMap((m) => ["a", "b", "c", "d"].map((g) => {
      const hit = rs.filter((r) => grade(ach[m](r)) === g);
      return [`p${id}_${m}_${g}`, Math.round((q.location === "route" ? (hit[0] ? ach[m](hit[0]) : 0) : hit.length / rs.length) * 100) / 100];
    })));
    const columns = [...levels.map((l) => c(l, l[0]!.toUpperCase() + l.slice(1), "string")), c("total_routes", "Total Routes", "integer"),
      ...blocks.flatMap((b) => ["Sales", "Memo"].flatMap((m) => ["A", "B", "C", "D"].map((g) => c(`p${b.id}_${m.toLowerCase()}_${g.toLowerCase()}`, `${b.name} ${m} ${g}`, "decimal", { unit: "ratio" }))))];
    const rows = [...groups.values()].map((rs): Row => ({ ...Object.fromEntries(levels.map((l) => [l, label(rs[0]!, l)])), total_routes: rs.length, ...Object.assign({}, ...blocks.map((b) => cells(rs, b.id))) }));
    return { columns, rows, totals: null };
  }
  if (key === "astha-gift-choice") {
    const columns = [c("sl", "SL", "integer"), c("territory_code", "Territory Code", "string"), c("route", "Route", "string"), c("outlet_code", "Outlet Code", "string"), c("outlet_name", "Outlet Name", "string"), c("tier", "Tier", "string"), c("quarter", "Quarter", "string"), c("gift", "Gift", "string"), c("chosen_at", "Chosen At", "timestamp"), c("locked", "Locked", "string")];
    const all = inScope(user, q).filter((r) => r.kind === "sr").map((r, i): Row => ({ sl: i + 1, territory_code: `T${r.territory_id}`, route: r.route_name, outlet_code: `A-${r.route_id}`, outlet_name: `Astha Outlet ${r.route_id}`, tier: "Gold", quarter: "2026-Q4", gift: i % 2 === 0 ? "Steel Flask" : null, chosen_at: i % 2 === 0 ? "2026-11-02T05:00:00.000Z" : null, locked: "No" }));
    const rows = q.gift_status === "yes" ? all.filter((x) => x.gift !== null) : q.gift_status === "no" ? all.filter((x) => x.gift === null) : all;
    return { columns, rows, totals: null };
  }
  const PRODUCT_SHEETS: Record<string, { columns: Col[]; rows: Row[] }> = {
    "product-guide": { columns: [c("level", "Level", "string"), c("meaning", "What it means", "string"), c("item_count", "Count", "integer")], rows: [{ level: "1 Category", meaning: "The kind of product", item_count: 2 }, { level: "5 SKU", meaning: "What the SR sells", item_count: SKUS.length }] },
    "product-master": { columns: [c("sku_code", "SKU Code", "string"), c("sku_id", "SKU ID", "integer"), c("short_name", "Short Name", "string"), c("category", "Category", "string"), c("outlet_price_mtk", "Outlet Price (BDT)", "mtk"), ...(pii ? [c("distributor_price_mtk", "Distributor Price (BDT)", "mtk", { pii: true }), c("distributor_gap_mtk", "Distributor Gap (BDT)", "mtk", { pii: true })] : []), c("in_product_tree", "In Product Tree", "bool"), c("status", "Status", "string"), c("flags", "Flags", "string")], rows: SKUS.filter((k) => !q.active_status || q.active_status === "all" || k.status === q.active_status).map((k): Row => ({ sku_code: k.code, sku_id: k.id, short_name: k.name.slice(0, 12), category: k.category_id === 1 ? "Cigarette" : "Bidi", outlet_price_mtk: k.retail_mtk, ...(pii ? { distributor_price_mtk: k.trade_mtk, distributor_gap_mtk: k.retail_mtk - k.trade_mtk } : {}), in_product_tree: k.status === "active", status: k.status, flags: k.status === "active" ? "" : "not_in_tree" })) },
    "product-categories": { columns: [c("category_id", "Category ID", "integer"), c("category", "Category", "string"), c("status", "Status", "string"), c("skus", "SKUs", "integer")], rows: [{ category_id: 1, category: "Cigarette", status: "active", skus: 2 }, { category_id: 2, category: "Bidi", status: "active", skus: 1 }] },
    "product-segments": { columns: [c("segment_id", "Segment ID", "integer"), c("category", "Category", "string"), c("segment", "Segment", "string"), c("placeholder", "Placeholder", "bool")], rows: [{ segment_id: 3, category: "Cigarette", segment: "Premium", placeholder: false }] },
    "product-brands": { columns: [c("brand_id", "Brand ID", "integer"), c("brand", "Brand", "string"), c("skus", "SKUs", "integer"), c("priced_skus", "Priced SKUs", "integer")], rows: [{ brand_id: 5, brand: "Sample", skus: 3, priced_skus: 3 }] },
    "product-variants": { columns: [c("variant_id", "Variant ID", "integer"), c("variant", "Variant", "string"), c("skus", "SKUs", "integer"), c("same_name_as_brand", "Same name as brand", "bool")], rows: [{ variant_id: 7, variant: "King", skus: 2, same_name_as_brand: false }] },
    "product-tree": { columns: [c("level", "Level", "string"), c("node_id", "ID", "integer"), c("parent_id", "Parent ID", "integer"), c("name", "Name", "string"), c("children", "Children", "integer"), c("path", "Path", "string")], rows: [{ level: "category", node_id: 1, parent_id: null, name: "Cigarette", children: 1, path: "Cigarette" }, { level: "sku", node_id: 1, parent_id: 7, name: "SKU-001", children: 0, path: "Cigarette > Premium > Sample > King > SKU-001" }] },
    "product-price-types": { columns: [c("price_type", "Price Type", "string"), c("skus_above_zero", "SKUs above 0", "integer"), c("skus_at_zero", "SKUs at 0", "integer")], rows: [{ price_type: "outlet", skus_above_zero: 3, skus_at_zero: 0 }, { price_type: "nto", skus_above_zero: 0, skus_at_zero: 3 }] },
    "product-data-issues": { columns: [c("issue_no", "#", "integer"), c("issue", "Issue", "string"), c("evidence", "Evidence", "string"), c("why_it_matters", "Why it matters", "string"), c("suggested_fix", "Suggested fix", "string")], rows: [{ issue_no: 1, issue: "Price type missing or zero", evidence: "SKU SKU-001: nto", why_it_matters: "Reports read zero", suggested_fix: "Publish the price" }] },
  };
  const sheet = PRODUCT_SHEETS[key];
  if (sheet) return { columns: sheet.columns, rows: sheet.rows, totals: null };
  const spec = ROUTE_REPORTS[key];
  if (!spec) return null;
  const rows = inScope(user, q);
  const columns = spec.fields.map((f) => FIELD[f]);
  const out = rows.map(routeRow);
  const totals: Row | null = spec.sum.length ? Object.fromEntries(spec.sum.map((f) => [FIELD[f].key, sum(out, (x) => Number(x[FIELD[f].key] ?? 0))])) : null;
  return { columns, rows: out, totals };
}

const REPORT_KEYS = [...Object.keys(ROUTE_REPORTS), "route-std-live", "retailer-list", "by-outlet", "sku-list", "task-planner", "tso-visit-log", "geo-fencing-progression", "by-outlet-geo-capture", "by-outlet-zero-memo-reasoning", "by-outlet-no-internet-memo", "promotion", "astha", "astha-gift-choice", "product-guide", "product-master", "product-categories", "product-segments", "product-brands", "product-variants", "product-tree", "product-price-types", "product-data-issues"]; // tso-manual W1: the first two; reports-geo: the last four

function listDefs(): Schemas["ReportDefinition"][] {
  return REPORT_KEYS.map((k) => ({ report_key: k as Schemas["ReportKey"], title_en: k, area: "sales", grain: "route-day", formats: ["json", "xlsx", "print"], columns: [], filters: ["period", "geo"], columns_known: true }));
}

const XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
const sanitise = (v: Cell): Cell => (typeof v === "string" && /^[=+\-@\t\r]/.test(v) ? `'${v}` : v);

export async function handleDash(x: DashCtx): Promise<boolean> {
  const { path, method, user, send, problem, store, piiOpen } = x;
  const nowIso = store.now ?? new Date().toISOString();
  // docs/24 s8.5 (AZ-2): SUPPORT reads sync health only; every other dashboard and every report answers 403.
  if (user.role === "SUPPORT" && ((path.startsWith("/v1/dashboards/") && path !== "/v1/dashboards/sync-health") || path === "/v1/reports" || path.startsWith("/v1/reports/"))) return send(403, problem(403, "ERR_FORBIDDEN")), true;
  if (handleFlagged(x)) return true;
  if (handleCalls(x)) return true;
  if (await handleNational(x)) return true;
  const kp = (rows: SeedRoute[]) => {
    const d = controlTotals(rows);
    const logged = rows.filter((r) => r.state !== "not_started").length;
    const submitted = rows.filter((r) => r.state === "sales_submitted" || r.state === "final_submitted").length;
    const zones = new Set(rows.map((r) => r.zone_id));
    const zoneDone = [...zones].filter((z) => rows.filter((r) => r.zone_id === z).every((r) => r.state === "final_submitted")).length;
    return {
      target_routes: rows.length, logged_in_routes: logged, login_pct: pct(logged, rows.length), sales_submitted_routes: submitted, submit_pct_of_logged_in: pct(submitted, logged), day_completion_pct: pct(rows.filter((r) => r.state === "final_submitted").length, rows.length),
      target_outlets: d.target_outlets, visited_outlets: d.visited, successful_calls: d.successful, strike_rate_pct: pct(d.successful, d.visited), active_memo_count: d.memos, gross_mtk: sum(rows, (r) => r.gross_mtk), net_mtk: d.net_mtk,
      geo_valid_pct: pct(sum(rows, (r) => r.geo_valid), d.visited), force_sale_pct: pct(sum(rows, (r) => r.force_sale), d.visited), mock_visits: sum(rows, (r) => r.mock_visits), suspicious_visits: sum(rows, (r) => r.suspicious),
      zones_with_target_routes: zones.size, zones_final_submitted: zoneDone, final_submit_pct: pct(zoneDone, zones.size),
    } satisfies Schemas["DashboardKpis"];
  };
  const asOf = SEED_DATE + "T11:00:00.000Z";

  if (path === "/v1/reports" && method === "GET") return send(200, { items: listDefs() }), true;

  const rq = /^\/v1\/reports\/([a-z0-9-]+)\/query$/.exec(path);
  if (rq && method === "POST") {
    const key = rq[1]! as Schemas["ReportKey"];
    const q = (await x.body()) as Schemas["ReportQuery"] | undefined;
    if (!q || typeof q !== "object" || !q.output) return send(400, problem(400, "ERR_VALIDATION")), true;
    const built = build(key, user, q, piiOpen);
    if (!built) return send(404, problem(404, "ERR_NOT_FOUND")), true;
    const total_rows = built.rows.length;
    const page = q.output.page ?? 1;
    const size = q.output.page_size ?? 50;
    if (q.output.format === "json") {
      return send(200, { report_key: key, as_of: asOf, columns: built.columns, rows: built.rows.slice((page - 1) * size, page * size), totals: built.totals, page, page_size: size, total_rows } satisfies Schemas["ReportResult"]), true;
    }
    store.exports.push({ reportKey: key, format: q.output.format, query: q, user: user.id, at: nowIso });
    if (q.output.format === "xlsx") {
      if (total_rows > 10_000) return send(202, { export_id: randomUUID(), report_key: key, status: "queued", created_at: nowIso } satisfies Schemas["ExportJob"]), true;
      // A tab-separated stand-in for the workbook: sanitised cells and a watermark line, enough for the web's pass-through tests.
      const lines = [`WATERMARK\t${user.name}\t${nowIso}`, built.columns.map((k) => k.key).join("\t"), ...built.rows.map((r) => built.columns.map((k) => String(sanitise(r[k.key] ?? null) ?? "")).join("\t"))];
      return x.raw(200, XLSX, lines.join("\n"), { "X-Export-Rows": String(total_rows) }), true;
    }
    if (q.output.format === "print") {
      const body = `<!doctype html><title>${key}</title><table>${built.rows.map((r) => `<tr>${built.columns.map((k) => `<td>${r[k.key] ?? ""}</td>`).join("")}</tr>`).join("")}</table><p data-totals>${JSON.stringify(built.totals)}</p>`;
      return x.raw(200, "text/html; charset=utf-8", body), true;
    }
    return send(202, { export_id: randomUUID(), report_key: key, status: "queued", created_at: nowIso } satisfies Schemas["ExportJob"]), true;
  }

  const ej = /^\/v1\/report-exports\/([0-9a-f-]{36})$/.exec(path);
  // Two scripted jobs: 00000000-... works for its first two reads and is then done with a real file, 0000000f-... fails.
  if (ej && method === "GET" && ej[1]!.startsWith("0000000")) {
    const base = { export_id: ej[1]!, report_key: "dss", created_at: nowIso } as const;
    if (ej[1]!.startsWith("0000000f")) return send(200, { ...base, status: "failed", error: "the export could not be finished" } satisfies Schemas["ExportJob"]), true;
    store.exportReads = (store.exportReads ?? 0) + 1;
    if (store.exportReads <= 2) return send(200, { ...base, status: "running" } satisfies Schemas["ExportJob"]), true;
    return send(200, { ...base, status: "done", download_url: `${x.origin}/mock-blob/export.xlsx` } satisfies Schemas["ExportJob"]), true;
  }
  if (ej && method === "GET") return send(200, { export_id: ej[1]!, report_key: "dss", status: "done", row_count: 6, created_at: nowIso, download_url: "https://files.example/export.xlsx", expires_at: nowIso } satisfies Schemas["ExportJob"]), true;

  if (path === "/v1/dashboards/summary") {
    const rows = routesInScope(user.scope.nodes);
    const kpis = kp(rows);
    const top = user.scope.nodes[0] ?? { type: "national" as const, id: 0 };
    const childLevel = ({ national: "wing", wing: "division", division: "territory", territory: "zone", house: "zone", zone: "route", route: "route" } as const)[top.type];
    const key = (r: SeedRoute): number => (childLevel === "wing" ? r.wing_id : childLevel === "division" ? r.division_id : childLevel === "territory" ? r.territory_id : childLevel === "zone" ? r.zone_id : r.route_id);
    const nodeName = (id: number): string | null => GEO.find((g) => g.id === id)?.name ?? rows.find((r) => r.route_id === id)?.route_name ?? null;
    const byChild = [...new Set(rows.map(key))].map((id) => ({ node: { type: childLevel, id, name: nodeName(id) }, kpis: kp(rows.filter((r) => key(r) === id)) }));
    const body: Schemas["DashboardSummary"] = {
      as_of: asOf, from: x.url.searchParams.get("from") ?? SEED_DATE, to: x.url.searchParams.get("to") ?? SEED_DATE, node: { type: top.type, id: top.id, name: "name" in top ? (top.name ?? null) : null }, kpis,
      by_category: [
        { category_code: "cigarette", base_unit: "stick", qty_base: 20_000, net_mtk: Math.round(kpis.net_mtk * 0.8) },
        { category_code: "bidi", base_unit: "stick", qty_base: 6_500_000, net_mtk: Math.round(kpis.net_mtk * 0.1) },
        { category_code: "lighter", base_unit: "piece", qty_base: 111_000, net_mtk: Math.round(kpis.net_mtk * 0.06) },
        { category_code: "match", base_unit: "dozen", qty_base: 28_067, net_mtk: kpis.net_mtk - Math.round(kpis.net_mtk * 0.8) - Math.round(kpis.net_mtk * 0.1) - Math.round(kpis.net_mtk * 0.06) },
      ],
      by_channel: [{ code: "grocery", name: "Grocery", net_mtk: Math.round(kpis.net_mtk * 0.7), memo_count: kpis.active_memo_count, successful_calls: kpis.successful_calls, memo_ratio_pct: 100 }, { code: "pan", name: "Pan", net_mtk: Math.round(kpis.net_mtk * 0.3), memo_count: 0, successful_calls: 0, memo_ratio_pct: null }],
      by_segment: [{ code: "premium", name: "Premium", net_mtk: kpis.net_mtk, memo_count: kpis.active_memo_count, successful_calls: kpis.successful_calls }],
      by_brand: [
        { code: "sample", name: "Sample", net_mtk: Math.round(kpis.net_mtk * 0.6), memo_count: kpis.active_memo_count, successful_calls: kpis.successful_calls, memo_ratio_pct: 100 },
        { code: "other", name: "Other brand", net_mtk: kpis.net_mtk - Math.round(kpis.net_mtk * 0.6), memo_count: Math.max(0, kpis.active_memo_count - 3), successful_calls: 0, memo_ratio_pct: null },
      ],
      children: byChild,
    };
    // A scope without seeded routes has no sales at all: no category, channel, segment or brand rows (empty-state screenshots).
    if (rows.length === 0) Object.assign(body, { by_category: [], by_channel: [], by_segment: [], by_brand: [] });
    return send(200, body), true;
  }

  if (path === "/v1/dashboards/daily-tracking") {
    const rows = routesInScope(user.scope.nodes);
    // tso-manual X3 (contract 1.10.0, R-W-06 (2)): the integer bp, round_half_up(10000 n / d) once, and the deprecated float as bp / 100
    // (null exactly when the bp is null). The seed stands in visited / target outlets for the server's A / T'.
    const tillDate = (n: number, d: number) => {
      const bp = d > 0 ? Math.floor((20_000 * n + d) / (2 * d)) : null;
      return { tilldate_target_achievement_bp: bp, tilldate_target_achievement_pct: bp === null ? null : bp / 100 };
    };
    const bucket = (r: SeedRoute): Schemas["DailyTrackingRow"]["bucket"] => {
      if (r.exception) return "exception";
      if (r.state === "not_started") return "not_logged_in";
      const p = pct(r.visited, r.target_outlets) ?? 0;
      return p >= 100 ? "ge_100" : p >= 90 ? "from_90" : p >= 80 ? "from_80" : "below_80";
    };
    const items: Schemas["DailyTrackingRow"][] = rows.map((r) => ({ route_id: r.route_id, route_name: r.route_name, zone_id: r.zone_id, user_id: r.user_id, user_name: r.user_name, state: r.state === "not_started" ? "not_started" : r.state === "final_submitted" ? "final_submitted" : r.state === "sales_submitted" ? "sales_submitted" : "in_field", target_outlets: r.target_outlets, visited_outlets: r.visited, successful_calls: r.successful, active_memo_count: r.memos, net_mtk: r.net_mtk, ...tillDate(r.visited, r.target_outlets), by_category: routeCategories(r), bucket: bucket(r) }));
    const cnt = (b: Schemas["DailyTrackingRow"]["bucket"]) => items.filter((i) => i.bucket === b).length;
    const body: Schemas["DailyTrackingPage"] = { as_of: asOf, business_date: x.url.searchParams.get("business_date") ?? SEED_DATE, items, next_cursor: null, comparator: { business_date: "2026-10-06", as_of_time: "17:00", buckets: { ge_100: cnt("ge_100") + 1, from_90: cnt("from_90"), from_80: cnt("from_80"), below_80: cnt("below_80"), exception: cnt("exception"), not_logged_in: cnt("not_logged_in") } } };
    return send(200, body), true;
  }

  if (path === "/v1/dashboards/login-submit") {
    const rows = routesInScope(user.scope.nodes);
    const rd = (r: SeedRoute): Schemas["RouteDayState"] => ({ route_id: r.route_id, business_date: SEED_DATE, state: r.state === "not_started" ? "not_started" : r.state === "final_submitted" ? "final_submitted" : r.state === "sales_submitted" ? "sales_submitted" : "in_field", submit_cycle: 1, submit_voided: false, route_code: String(r.route_id), route_name: r.route_name, logged_in_at: r.logged_in_at, sales_submitted_at: r.submitted_at, final_submitted_at: r.state === "final_submitted" ? r.submitted_at : null });
    const body: Schemas["LoginSubmitStatus"] = { as_of: asOf, business_date: SEED_DATE, kpis: kp(rows), not_logged_in: rows.filter((r) => r.state === "not_started").map(rd), logged_in_not_submitted: rows.filter((r) => r.state === "logged_in" || r.state === "in_field").map(rd), submitted: rows.filter((r) => r.state === "sales_submitted" || r.state === "final_submitted").map(rd), exceptions: rows.filter((r) => r.exception).map(rd), zones: [...new Set(rows.map((r) => r.zone_id))].map((z) => ({ zone_id: z, final_submitted: rows.filter((r) => r.zone_id === z).every((r) => r.state === "final_submitted") })) };
    return send(200, body), true;
  }

  if (path === "/v1/dashboards/sync-health") {
    const rows = routesInScope(user.scope.nodes);
    const items: Schemas["SyncHealthRow"][] = rows.filter((r) => r.user_id).map((r, i) => ({ user_id: r.user_id!, username: `sr${r.user_id}`, route_ids: [r.route_id], device_id: 500 + i, device_model: "Redmi 9A", app_version: "1.0.0", last_contact_at: asOf, last_batch_at: asOf, pending_rows_reported: r.offline_memos, rejected_count: 0, quarantined_count: r.suspicious, held_rows_alert: false, submit_count_mismatch: false, trust_level: "normal", sync_p95_s: 12 + i }));
    const body: Schemas["SyncHealthPage"] = { as_of: asOf, summary: { devices: items.length, devices_with_pending: items.filter((i) => i.pending_rows_reported > 0).length, held_rows_alerts: 0, rejected: 0, quarantined: sum(items, (i) => i.quarantined_count), mismatched_route_days: 0, ...(user.role === "TSO" ? {} : { config_ack_pct: 87.5, pending_photos: { count: 4, oldest_age_s: 5400 } }), quarantine_backlog: sum(items, (i) => i.quarantined_count) }, items, next_cursor: null, by_zone: [...new Set(rows.map((r) => r.zone_id))].map((z) => { const zr = rows.filter((r) => r.zone_id === z); const lg = zr.filter((r) => r.state !== "not_started").length; const sb = zr.filter((r) => r.state === "sales_submitted" || r.state === "final_submitted").length; return { zone_id: z, login_pct: pct(lg, zr.length), submit_pct: pct(sb, lg), final_submitted: zr.every((r) => r.state === "final_submitted"), trickle_p95_s: 15, quarantined: sum(zr, (r) => r.suspicious), pending_photos: 1, config_ack_pct: 87.5 }; }) };
    return send(200, body), true;
  }

  if (path === "/v1/dashboards/geo-validation") {
    const rows = routesInScope(user.scope.nodes);
    const visits = sum(rows, (r) => r.visited);
    const body: Schemas["GeoValidationSummary"] = { as_of: asOf, from: SEED_DATE, to: SEED_DATE, node: { type: "national", id: 0 }, visits, geo_valid_visits: sum(rows, (r) => r.geo_valid), geo_valid_pct: pct(sum(rows, (r) => r.geo_valid), visits), force_sale_pct: pct(sum(rows, (r) => r.force_sale), visits), mock_pct: pct(sum(rows, (r) => r.mock_visits), visits), geo_mismatch_pct: 0, suspicious_pct: pct(sum(rows, (r) => r.suspicious), visits), signals_by_code: { GEO_MOCK: sum(rows, (r) => r.mock_visits) }, children: [] };
    return send(200, body), true;
  }

  if (path === "/v1/dashboards/daily-tracking/actions" && method === "POST") {
    const b = (await x.body()) as Schemas["TrackingActionRequest"] | undefined;
    if (!b || typeof b.note !== "string" || !b.note.trim() || !b.route_id) return send(400, problem(400, "ERR_VALIDATION")), true;
    const route = routesInScope(user.scope.nodes).find((r) => r.route_id === b.route_id);
    if (!route) return send(403, problem(403, "ERR_OUT_OF_SCOPE")), true;
    const dhaka = new Date(new Date(nowIso).getTime() + 6 * 3600_000).toISOString();
    if (b.business_date > dhaka.slice(0, 10) || (b.business_date === dhaka.slice(0, 10) && Number(dhaka.slice(11, 13)) < 17)) return send(409, problem(409, "ERR_REQUEST_STATE")), true;
    const prior = store.actions.find((a) => a.action_uuid === b.action_uuid);
    if (prior) return send(201, prior), true;
    const action: Schemas["TrackingAction"] = { action_uuid: b.action_uuid, route_id: b.route_id, business_date: b.business_date, note: b.note, created_by_user_id: user.id, created_at: nowIso, notified_user_ids: route.user_id ? [route.user_id, 2001] : [2001] };
    store.actions.push(action);
    return send(201, action), true;
  }

  const LEAVE_TERRITORY: Record<number, number> = { 2001: 334, 2005: 335 };
  const leaveVisible = (l: Schemas["LeaveApplication"]): boolean => {
    const terr = LEAVE_TERRITORY[l.user_id];
    return l.user_id === user.id || (terr !== undefined && routesInScope(user.scope.nodes).some((r) => r.territory_id === terr));
  };
  if (path === "/v1/leave" && method === "GET") {
    const st = x.url.searchParams.get("status");
    return send(200, { items: store.leave.filter((l) => leaveVisible(l) && (!st || l.status === st)), next_cursor: null } satisfies Schemas["LeavePage"]), true;
  }
  const lv = /^\/v1\/leave\/([0-9a-f-]{36})\/decision$/.exec(path);
  if (lv && method === "POST") {
    if (user.role !== "DMO") return send(403, problem(403, "ERR_FORBIDDEN")), true;
    const b = (await x.body()) as Schemas["DecisionRequest"] | undefined;
    const row = store.leave.find((l) => l.leave_uuid === lv[1] && leaveVisible(l));
    if (!row) return send(404, problem(404, "ERR_NOT_FOUND")), true;
    if (!b || (b.decision !== "approve" && b.decision !== "reject")) return send(400, problem(400, "ERR_VALIDATION")), true;
    if (b.note !== undefined && b.note !== null && (typeof b.note !== "string" || b.note.length > 500)) return send(400, problem(400, "ERR_VALIDATION", { errors: [{ pointer: "/note", code: "too_long" }] })), true; // tso-manual W1
    if (row.status !== "pending") return send(409, problem(409, "ERR_REQUEST_STATE")), true;
    row.status = b.decision === "approve" ? "approved" : "rejected";
    row.decided_by_user_id = user.id;
    row.decided_at = nowIso;
    store.leaveNotes[row.leave_uuid] = b.note ?? null; // tso-manual W1 (LV-19)
    return send(200, row), true;
  }

  if (path === "/v1/tutorials") {
    const items: Schemas["TutorialItem"][] = [
      { tutorial_id: 1, kind: "manual", title_en: "SR manual", title_bn: "এসআর ম্যানুয়াল", url: "https://files.example/sr.pdf", sort: 1 },
      { tutorial_id: 2, kind: "manual", title_en: "AMO manual", title_bn: "এএমও ম্যানুয়াল", url: "https://files.example/amo.pdf", sort: 2 },
      { tutorial_id: 3, kind: "manual", title_en: "TSO manual", title_bn: "টিএসও ম্যানুয়াল", url: "https://files.example/tso.pdf", sort: 3 },
      { tutorial_id: 4, kind: "manual", title_en: "Web manual", title_bn: "ওয়েব ম্যানুয়াল", url: "https://files.example/web.pdf", sort: 4 },
      ...store.tutorialExtra,
    ];
    return send(200, { items }), true;
  }

  const signalsInScope = (): Schemas["RiskSignal"][] =>
    routesInScope(user.scope.nodes)
      .filter((r) => r.suspicious > 0 || r.mock_visits > 0)
      .map((r, i): Schemas["RiskSignal"] => {
        const id = 900 + i;
        const decided = store.exceptionDecisions[String(id)];
        const resampled = !decided && i === 0; // an AMO dismissal the server re-queued to the TSO (cfg.sec.fraud.dismissal_resample_pct)
        return { signal_id: id, code: "GEO_MOCK", severity: 3, business_date: SEED_DATE, subject_type: "route", subject_id: String(r.route_id), user_id: r.user_id, route_id: r.route_id, zone_id: r.zone_id, score: 80, evidence: { mock_visits: r.mock_visits }, status: decided ?? "open", config_version: 318, created_at: asOf, last_review: resampled ? { action: "dismissed", reviewer_user_id: 1004, note: "ok", at: asOf } : decided ? { action: decided, reviewer_user_id: user.id, at: nowIso } : null };
      });
  if (path === "/v1/risk-signals") {
    const st = x.url.searchParams.get("status");
    return send(200, { items: signalsInScope().filter((sg) => !st || sg.status === st), next_cursor: null }), true;
  }
  const rs = /^\/v1\/risk-signals\/(\d+)\/review$/.exec(path);
  if (rs && method === "POST") {
    const b = (await x.body()) as { action?: "reviewed" | "dismissed" | "confirmed"; review_uuid?: string } | undefined;
    if (!b?.action || !b.review_uuid) return send(400, problem(400, "ERR_VALIDATION")), true;
    const sig = signalsInScope().find((sg) => sg.signal_id === Number(rs[1]));
    if (!sig) return send(404, problem(404, "ERR_NOT_FOUND")), true;
    store.exceptionDecisions[rs[1]!] = b.action;
    return send(200, signalsInScope().find((sg) => sg.signal_id === Number(rs[1]))), true;
  }
  if (path === "/v1/day/exceptions") return send(200, { items: [{ exception_uuid: "33333333-3333-4333-8333-333333333333", raised_by_user_id: 1006, reason_code: "rain", route_ids: [10352], from_date: SEED_DATE, to_date: SEED_DATE, note: "Heavy rain", status: "pending", raised_at: asOf }], next_cursor: null } satisfies Schemas["DayExceptionPage"]), true;
  if (path === "/v1/team/locations") {
    const items: Schemas["TeamLocation"][] = routesInScope(user.scope.nodes).filter((r) => r.user_id && r.state !== "not_started").map((r) => ({ user_id: r.user_id!, full_name: r.user_name ?? "", route_ids: [r.route_id], last_fix: { lat: 23.79 + r.route_id / 1e7, lng: 90.4, accuracy_m: 20, at: asOf, source: "visit", age_min: 12 } }));
    return send(200, { as_of: asOf, items } satisfies Schemas["TeamLocationList"]), true;
  }

  const geoM = /^\/v1\/admin\/geo\/(wing|division|territory|zone)$/.exec(path);
  if (geoM && method === "GET") {
    const reach = routesInScope(user.scope.nodes);
    const ok = (n: (typeof GEO)[number]): boolean => reach.some((r) => (n.level === "wing" ? r.wing_id === n.id : n.level === "division" ? r.division_id === n.id : n.level === "territory" ? r.territory_id === n.id : r.zone_id === n.id));
    const parent = x.url.searchParams.get("parent_id");
    const items = GEO.filter((n) => n.level === geoM[1] && ok(n) && (!parent || n.parent_id === Number(parent))).map((n) => ({ id: n.id, level: n.level, code: `${n.level}-${n.id}`, name: n.name, parent_id: n.parent_id, status: "active" }));
    return send(200, { items, next_cursor: null }), true;
  }
  if (path === "/v1/admin/routes" && method === "GET") {
    const zone = x.url.searchParams.get("zone_id");
    const rows = routesInScope(user.scope.nodes).filter((r) => !zone || r.zone_id === Number(zone));
    const withUsers = x.url.searchParams.get("include") === "assignees";
    return send(200, { items: rows.map((r) => ({ id: r.route_id, code: String(r.route_id), name: r.route_name, display_label: r.route_name, zone_id: r.zone_id, kind: r.kind, visit_kind: "daily", visit_days_mask: 127, status: "active", ...(withUsers ? { assignees: r.user_id ? [{ user_id: r.user_id, full_name: r.user_name ?? `User ${r.user_id}`, role: r.kind === "amo" ? "AMO" : "SR", username: `u${r.user_id}` }] : [] } : {}) })), next_cursor: null }), true;
  }
  // tso-manual W1: one route of the caller's reach (the login drill reads the zone of a picked route); 404 outside it
  const oneRoute = /^\/v1\/admin\/routes\/(\d+)$/.exec(path);
  if (oneRoute && method === "GET") {
    const r = routesInScope(user.scope.nodes).find((rt) => rt.route_id === Number(oneRoute[1]));
    return r ? send(200, { id: r.route_id, code: String(r.route_id), name: r.route_name, display_label: r.route_name, zone_id: r.zone_id, kind: r.kind, visit_kind: "daily", visit_days_mask: 127, status: "active" }) : send(404, problem(404, "ERR_NOT_FOUND")), true;
  }
  if (path === "/v1/admin/route-assignments" && method === "GET") {
    const items = routesInScope(user.scope.nodes).filter((r) => r.user_id).map((r, i) => ({ id: 700 + i, route_id: r.route_id, user_id: r.user_id!, kind: "primary", valid_from: "2026-10-01", valid_to: null, reason: null, created_at: asOf }));
    return send(200, { items, next_cursor: null }), true;
  }
  const pn = /^\/v1\/admin\/product-nodes\/(category|segment|brand|variant)$/.exec(path);
  if (pn && method === "GET") {
    const parent = x.url.searchParams.get("parent_id");
    return send(200, { items: PRODUCT_NODES.filter((n) => n.level === pn[1] && (!parent || n.parent_id === Number(parent))), next_cursor: null }), true;
  }
  if (path === "/v1/admin/outlets" && method === "GET") {
    const zone = x.url.searchParams.get("zone_id");
    const reach = new Map(routesInScope(user.scope.nodes).map((r) => [r.route_id, r]));
    const items = OUTLETS.filter((o) => reach.has(o.route_id) && (!zone || reach.get(o.route_id)!.zone_id === Number(zone))).map((o) => ({ id: o.outlet_id, code: o.code, name: o.name, owner_name: piiOpen ? o.owner_name : "", zone_id: reach.get(o.route_id)!.zone_id, route_id: o.route_id, cluster_id: 1, channel: "GT", location_confirmed: o.lat !== null, outlet_kind: "retail", price_type: "retail", status: o.status, lat: o.lat, lng: o.lng }));
    return send(200, { items, next_cursor: null }), true;
  }
  if (path.startsWith("/v1/admin/config/") || path === "/v1/admin/devices") {
    if (!ADMIN_READ.includes(user.role)) return send(403, problem(403, "ERR_FORBIDDEN")), true;
    if (path === "/v1/admin/config/versions") return send(200, { items: [{ version: 318, kind: "change", committed_at: asOf, committed_by: 3001, summary: "Seeded", max_risk_class: 1 }], next_cursor: null }), true;
    if (/^\/v1\/admin\/config\/reach\/\d+$/.test(path)) return send(200, { version: 318, committed_at: asOf, devices_targeted: 8, devices_applied: 8, devices_acked: 6, devices_pending: 2, p95_reach_min: 14, by_zone: [] }), true;
    if (path === "/v1/admin/devices") {
      const items = routesInScope(user.scope.nodes).filter((r) => r.user_id).map((r, i) => ({ device_id: 500 + i, device_uuid: randomUUID(), flavour: "sr", status: "active", device_owner: true, lockdown_level: 1, trust_level: "normal", enrolled_at: asOf, device_info: null, app_version: "1.0.0", bound_users: [], last_status: { pending_media: r.offline_memos, pending_rows: r.offline_memos } }));
      return send(200, { items, next_cursor: null }), true;
    }
  }
  if (path === "/v1/admin/skus" && method === "GET") return send(200, { items: SKUS.map((s) => ({ id: s.id, code: s.code, variant_id: 61, category_code: "cigarette", name: s.name, short_name: s.name, base_unit: "stick", base_per_pack: 20, entry_unit_default: "stick", report_factor: "1.000", sort: s.id, status: s.status })), next_cursor: null }), true;

  if (path === "/v1/auth/change-password" && method === "POST") {
    const b = (await x.body()) as Schemas["ChangePasswordRequest"] | undefined;
    if (!b || typeof b.current_password !== "string" || typeof b.new_password !== "string") return send(400, problem(400, "ERR_VALIDATION")), true;
    if (b.current_password !== user.password) return send(400, problem(400, "ERR_VALIDATION", { errors: [{ pointer: "/current_password", code: "invalid" }] })), true;
    if (b.new_password.length < 8) return send(400, problem(400, "ERR_VALIDATION", { errors: [{ pointer: "/new_password", code: "too_short" }] })), true;
    store.passwords[user.id] = b.new_password;
    return x.raw(204, "application/json", ""), true;
  }
  return false;
}
