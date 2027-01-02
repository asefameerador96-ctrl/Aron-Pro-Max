// Browse Routes (F-WEB-010): join routes with their primary assignees. An AMO route has no SR ("SR Not Set" is normal); an SR
// route shows the AMO who owns the AMO route of the same zone, when there is one.
import type { Schemas } from "@/contract/types";
import { routeTitle } from "@/lib/route-title";

export interface RouteLine {
  route_id: number;
  code: string;
  name: string;
  kind: "sr" | "amo";
  visit_kind: string | null;
  zone_id: number;
  status: "active" | "inactive";
  /** Assigned user of an AMO route, or the zone's AMO for an SR route; null = not set. */
  amo: string | null;
  /** Assigned user of an SR route; always null for an AMO route. */
  sr: string | null;
}

export function joinRoutes(routes: readonly Schemas["Route"][], assignments: readonly Schemas["RouteAssignment"][], names: ReadonlyMap<number, string>, today: string = new Date().toISOString().slice(0, 10)): RouteLine[] {
  const nameOf = (uid: number | undefined): string | null => (uid === undefined ? null : (names.get(uid) ?? null));
  const primary = new Map<number, number>();
  // Only a primary assignment valid today counts (valid_to is exclusive), even if the API did not filter.
  for (const a of assignments) if (a.kind === "primary" && a.valid_from <= today && (!a.valid_to || a.valid_to > today) && !primary.has(a.route_id)) primary.set(a.route_id, a.user_id);
  const amoByZone = new Map<number, string | null>();
  for (const r of routes) if (r.kind === "amo" && primary.has(r.id) && !amoByZone.has(r.zone_id)) amoByZone.set(r.zone_id, nameOf(primary.get(r.id)));
  return routes.map((r) => ({
    route_id: r.id,
    code: r.code,
    name: routeTitle(r),
    kind: r.kind,
    visit_kind: r.visit_kind ?? null,
    zone_id: r.zone_id,
    status: r.status,
    amo: r.kind === "amo" ? nameOf(primary.get(r.id)) : (amoByZone.get(r.zone_id) ?? null),
    sr: r.kind === "amo" ? null : nameOf(primary.get(r.id)),
  }));
}

/** The same lines from `GET /v1/admin/routes?include=assignees` (contract v1.2): one call, no assignment or tracking joins. A route whose
 *  `assignees` member is missing (older server) is not covered; use `joinRoutes` then. */
export function linesFromAssignees(routes: readonly Schemas["Route"][]): RouteLine[] {
  const first = (r: Schemas["Route"], role: "SR" | "AMO"): string | null => r.assignees?.find((a) => a.role === role)?.full_name ?? null;
  const amoByZone = new Map<number, string | null>();
  for (const r of routes) if (r.kind === "amo" && !amoByZone.get(r.zone_id)) amoByZone.set(r.zone_id, first(r, "AMO"));
  return routes.map((r) => ({
    route_id: r.id,
    code: r.code,
    name: routeTitle(r),
    kind: r.kind,
    visit_kind: r.visit_kind ?? null,
    zone_id: r.zone_id,
    status: r.status,
    amo: r.kind === "amo" ? first(r, "AMO") : (amoByZone.get(r.zone_id) ?? null),
    sr: r.kind === "amo" ? null : first(r, "SR"),
  }));
}

const VISIT_KIND_KEYS = { daily: "entity.visit.daily", "3f": "entity.visit.3f", "2f": "entity.visit.2f", none: "entity.visit.none" } as const;

/** The message key of a route's visit kind ('none' = no visit plan, push 1b); null for a value this build does not know (shown as text). */
export function visitKindKey(kind: string | null): (typeof VISIT_KIND_KEYS)[keyof typeof VISIT_KIND_KEYS] | null {
  return kind !== null && kind in VISIT_KIND_KEYS ? VISIT_KIND_KEYS[kind as keyof typeof VISIT_KIND_KEYS] : null;
}

/** A row of Browse Routes: the zone, the route code, the assigned SR by name and the zone's AMO by login id (null = not set). */
export interface RouteRow {
  route_id: number;
  kind: "sr" | "amo";
  zone: string;
  code: string;
  sr: string | null;
  amo: string | null;
}

export function routeRows(routes: readonly Schemas["Route"][], zone: string): RouteRow[] {
  const login = (r: Schemas["Route"]) => r.assignees?.find((a) => a.role === "AMO")?.username ?? null;
  const zoneAmo = routes.filter((r) => r.kind === "amo").map(login).find((x) => x !== null) ?? null;
  return linesFromAssignees(routes)
    .map((l, i) => ({ route_id: l.route_id, kind: l.kind, zone, code: l.code, sr: l.sr, amo: login(routes[i]!) ?? zoneAmo }))
    .sort((a, b) => a.code.localeCompare(b.code, "en", { numeric: true }));
}
