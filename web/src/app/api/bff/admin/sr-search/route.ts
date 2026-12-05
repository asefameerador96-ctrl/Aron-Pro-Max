import { NextResponse, type NextRequest } from "next/server";
import { authenticate, problemResponse } from "@/lib/api/guard";
import { rawRequest } from "@/lib/api/raw";
import type { Schemas } from "@/contract/types";

// GET /api/bff/admin/sr-search?q=: the SRs whose name or username matches, for a pick-list by name (lane portal-familiarity, D-PORTAL-FAM-09).
// The search runs on the server (listUsers, role SR) and answers at most 20 rows of the caller reach; the page never types a user id.
export async function GET(req: NextRequest): Promise<NextResponse> {
  const auth = await authenticate(req, req.nextUrl.pathname);
  if (auth instanceof NextResponse) return auth;
  const q = (req.nextUrl.searchParams.get("q") ?? "").trim().slice(0, 40);
  if (q.length < 2) return auth.finish(problemResponse(400, "ERR_VALIDATION"));
  const r = await rawRequest<{ items: Schemas["User"][] }>({ method: "GET", path: "/v1/admin/users", token: auth.session.at, query: { role: "SR", status: "active", q, limit: 20 } });
  const headers = { "Cache-Control": "no-store" };
  if (!r.ok) return auth.finish(NextResponse.json(r.problem, { status: r.status, headers: { ...headers, "Content-Type": "application/problem+json" } }));
  return auth.finish(NextResponse.json({ items: r.data.items.map((u) => ({ id: u.id, label: `${u.full_name} (${u.username})` })) }, { status: 200, headers }));
}
