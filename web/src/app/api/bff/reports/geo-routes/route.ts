import { NextResponse, type NextRequest } from "next/server";
import { authenticate, problemResponse } from "@/lib/api/guard";
import { ROUTE_ZONE_LIMIT } from "@/lib/reports/geo-cascade";
import { geoOptions, type GeoOption } from "@/lib/reports/server";

// GET /api/bff/reports/geo-routes?zone=1,2: the active routes of the chosen zones, for the Route level of the report filter
// (lane portal-familiarity). The API lists only routes in the caller reach, so a zone outside it adds nothing.
export async function GET(req: NextRequest): Promise<NextResponse> {
  const auth = await authenticate(req, req.nextUrl.pathname);
  if (auth instanceof NextResponse) return auth;
  const zones = [...new Set((req.nextUrl.searchParams.get("zone") ?? "").split(",").filter((s) => /^[1-9][0-9]{0,9}$/.test(s)).map(Number))];
  if (zones.length === 0 || zones.length > ROUTE_ZONE_LIMIT) return auth.finish(problemResponse(400, "ERR_VALIDATION"));
  const parts = await Promise.all(zones.map((z) => geoOptions(auth.session.at, "route", z)));
  const failed = parts.find((p) => !p.ok);
  const headers = { "Cache-Control": "no-store" };
  if (failed && !failed.ok) return auth.finish(NextResponse.json(failed.problem, { status: failed.status, headers: { ...headers, "Content-Type": "application/problem+json" } }));
  const seen = new Set<number>();
  const items: GeoOption[] = [];
  for (const p of parts) if (p.ok) for (const o of p.data) if (!seen.has(o.id)) { seen.add(o.id); items.push(o); }
  return auth.finish(NextResponse.json({ items }, { status: 200, headers }));
}
