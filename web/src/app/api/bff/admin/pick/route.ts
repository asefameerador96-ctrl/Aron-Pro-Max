import { NextResponse, type NextRequest } from "next/server";
import { authenticate, problemResponse } from "@/lib/api/guard";
import { rawRequest } from "@/lib/api/raw";
import { PICK_KINDS, type PickKind } from "@/lib/admin/pick";

// GET /api/bff/admin/pick?kind=zone&q=abc: at most 20 rows whose code or name matches; ?kind=zone&id=12: the one row of an id (its label).
// The API answers only what the caller may reach; the page never asks anybody to type a database id.
type Row = Record<string, unknown>;
const GEO = ["wing", "division", "territory", "zone"];

function source(kind: PickKind): { path: string; query: Record<string, string>; label: (r: Row) => string } {
  const codeName = (r: Row) => [r.code, r.name].filter(Boolean).join(" · ");
  if (GEO.includes(kind)) return { path: `/v1/admin/geo/${kind}`, query: { status: "active" }, label: codeName };
  if (kind === "route") return { path: "/v1/admin/routes", query: { status: "active" }, label: codeName };
  if (kind === "outlet") return { path: "/v1/admin/outlets", query: {}, label: codeName };
  if (kind === "sku") return { path: "/v1/admin/skus", query: { status: "active" }, label: codeName };
  if (kind === "brand") return { path: "/v1/admin/product-nodes/brand", query: { status: "active" }, label: codeName };
  return { path: "/v1/admin/users", query: { status: "active", ...(kind === "amo" ? { role: "AMO" } : {}) }, label: (r) => `${String(r.full_name ?? "")} (${String(r.username ?? "")})` };
}

export async function GET(req: NextRequest): Promise<NextResponse> {
  const auth = await authenticate(req, req.nextUrl.pathname);
  if (auth instanceof NextResponse) return auth;
  const params = req.nextUrl.searchParams;
  const kind = params.get("kind") as PickKind | null;
  const id = params.get("id");
  const q = (params.get("q") ?? "").trim().slice(0, 40);
  if (!kind || !PICK_KINDS.includes(kind) || (id !== null ? !/^[1-9][0-9]{0,14}$/.test(id) : q.length < 2)) return auth.finish(problemResponse(400, "ERR_VALIDATION"));
  const { path, query, label } = source(kind);
  const headers = { "Cache-Control": "no-store" };
  const r = id !== null
    ? await rawRequest<Row>({ method: "GET", path: `${path}/${id}`, token: auth.session.at })
    : await rawRequest<{ items: Row[] }>({ method: "GET", path, token: auth.session.at, query: { ...query, q, limit: 20 } });
  if (!r.ok) return auth.finish(NextResponse.json(r.problem, { status: r.status, headers: { ...headers, "Content-Type": "application/problem+json" } }));
  const rows = id !== null ? [r.data as Row] : (r.data as { items: Row[] }).items;
  return auth.finish(NextResponse.json({ items: rows.map((x) => ({ id: String(x.id), code: String(x.code ?? x.username ?? ""), label: label(x) })) }, { status: 200, headers }));
}
