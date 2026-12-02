// Mock of GET /v1/supervisor/call-photos and GET /v1/supervisor/calls/{visit_uuid} (contract 1.14.0 and 1.40.0, D-CALLDETAIL-01). The real endpoints are the
// backend's; this serves a fixed seed with the same role, reach and 404 rules so the call review page and the call detail page run without them.
// Registered with one line in mock/dash.ts.
import type { Schemas } from "../src/contract/types";
import type { DashCtx } from "./dash";
import { SEED_DATE } from "./seed";

type Detail = Schemas["CallDetail"];
type Row = Schemas["CallPhotoReviewRow"];
interface Seed {
  d: Detail;
  zone_id: number;
  territory_id: number;
  division_id: number;
  wing_id: number;
  photo: string | null;
  skip: string | null;
}

const U = (n: number) => `00000000-0000-4000-8000-${String(900000 + n).padStart(12, "0")}`;
const base = (n: number, over: Partial<Detail>, place: Partial<Seed> = {}): Seed => ({
  d: {
    visit_uuid: U(n), business_date: SEED_DATE, opened_at: `${SEED_DATE}T04:${String(10 + n).padStart(2, "0")}:00.000Z`, ended_at: `${SEED_DATE}T04:${String(20 + n).padStart(2, "0")}:00.000Z`, visit_kind: "sr_call",
    outlet_id: 5000 + n, outlet_name: `Banani Store ${n}`, user_id: 1001, user_name: "Testing Banani", route_id: 10231, outcome_code: "sold", call_declined: false, is_zero_sale: false,
    geo_verdict: "in_range", server_verdict: "in_range", geo_action: "sale_allowed", distance_m: 38.4, server_distance_m: 38.9, radius_m_used: 100, location_basis: "master", outlet_location_basis: "master",
    force_sale: false, force_reason_code: null, force_sale_max_m: 1000, beyond_force_limit: false, fix_lat: 23.8069, fix_lng: 90.3687, fix_accuracy_m: 12, fix_is_mock: false,
    connection: { net_type: "wifi", online: true, signal_dbm: null, printer_connected: null, print_lat: null, print_lng: null, print_accuracy_m: null }, reason_code_unlisted: false, ...over,
  },
  zone_id: 3341, territory_id: 334, division_id: 10, wing_id: 1, photo: null, skip: "permission_denied", ...place,
});

// 1: a force sale beyond its limit with the full connection facts; 2: an ordinary call on wifi; 3: another territory (Gulshan), an older phone with no connection facts;
// 4: a provisional base point and a very long Bangla outlet name and reason.
export const CALL_SEED: Seed[] = [
  base(1, {
    outlet_name: "Banani Store 1", geo_verdict: "out_of_range", server_verdict: "out_of_range", geo_action: "force_sale", distance_m: 1500, server_distance_m: 1498.2, force_sale: true, force_reason_code: "wrong_place", beyond_force_limit: true,
    connection: { net_type: "cellular", online: true, signal_dbm: -87, printer_connected: true, print_lat: 23.81, print_lng: 90.37, print_accuracy_m: 14 },
  }, { photo: "00000000-0000-4000-8000-0000000a0001", skip: null }),
  base(2, { outlet_name: "Banani Store 2", user_id: 1002, user_name: "Kamal Hossain", route_id: 10232 }),
  base(3, { outlet_name: "Gulshan Store 3", user_id: 1005, user_name: "Selim Reza", route_id: 10351, connection: null }, { zone_id: 3351, territory_id: 335 }),
  base(4, {
    outlet_name: "বনানী মার্কেটের পাশে নতুন খোলা মুদি দোকান যার নাম অনেক লম্বা এবং এক লাইনে ধরে না", location_basis: "provisional", outlet_location_basis: "provisional", geo_action: "force_sale", force_sale: true,
    force_reason_code: "outlet_moved_to_a_new_building_beside_the_market", distance_m: 240.5, server_distance_m: 241, fix_is_mock: true, reason_code_unlisted: true,
    connection: { net_type: "none", online: false, signal_dbm: null, printer_connected: false, print_lat: null, print_lng: null, print_accuracy_m: null },
  }),
];

const idAt = (s: Seed, level: string): number | null => ({ wing: s.wing_id, division: s.division_id, territory: s.territory_id, zone: s.zone_id, route: s.d.route_id })[level as "wing"] ?? null;
const inReach = (nodes: { type: string; id: number }[], s: Seed) => nodes.some((n) => n.type === "national" || idAt(s, n.type) === n.id);
// Mirrors CallDetailApi.kt and CallPhotoReviewApi.kt: AMO, TSO, DMO, WM, the national levels, support, admin and superadmin read; BRAND and SR do not.
const READERS = ["AMO", "TSO", "DMO", "WM", "NATIONAL", "TOP", "ANALYST", "SUPPORT", "ADMIN", "SUPERADMIN"];
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

export function handleCalls(x: DashCtx): boolean {
  const { user, send, problem, url, path, method } = x;
  const m = /^\/v1\/supervisor\/calls\/([^/]+)$/.exec(path);
  const list = path === "/v1/supervisor/call-photos";
  if (method !== "GET" || (!m && !list)) return false;
  if (!READERS.includes(user.role)) return send(403, problem(403, "ERR_FORBIDDEN")), true;
  if (m) {
    if (!UUID.test(m[1]!)) return send(400, problem(400, "ERR_VALIDATION", { errors: [{ pointer: "path.visit_uuid", code: "invalid_value" }] })), true;
    const found = CALL_SEED.find((s) => s.d.visit_uuid === m[1] && inReach(user.scope.nodes, s));
    return found ? send(200, found.d) : send(404, problem(404, "ERR_NOT_FOUND")), true;
  }
  const date = url.searchParams.get("business_date");
  if (date === null || !/^\d{4}-\d\d-\d\d$/.test(date)) return send(400, problem(400, "ERR_VALIDATION", { errors: [{ pointer: "query.business_date", code: date === null ? "required" : "invalid_value" }] })), true;
  const items: Row[] = CALL_SEED.filter((s) => s.d.business_date === date && inReach(user.scope.nodes, s)).map((s): Row => ({
    visit_uuid: s.d.visit_uuid, business_date: s.d.business_date, opened_at: s.d.opened_at, outlet_id: s.d.outlet_id, outlet_name: s.d.outlet_name, user_id: s.d.user_id, user_name: s.d.user_name,
    route_id: s.d.route_id, photo_uuid: s.photo, skip_reason: s.skip, media_status: s.photo ? "stored" : null, taken_at: null, fix_lat: s.d.fix_lat ?? null, fix_lng: s.d.fix_lng ?? null,
    fix_accuracy_m: s.d.fix_accuracy_m ?? null, fix_is_mock: s.d.fix_is_mock ?? null, distance_m: s.d.distance_m ?? null, connection: s.d.connection ?? null, reason_code_unlisted: s.d.reason_code_unlisted,
  }));
  return send(200, { items, next_cursor: null }), true;
}
