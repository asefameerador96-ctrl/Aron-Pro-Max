// BFF handlers of the territory target set (lane targets-parity, contract 1.61.0). Server only: the access token never leaves it.
// Three fixed contract operations; the browser never names a path. The API judges role, reach and state again.
import { NextResponse, type NextRequest } from "next/server";
import type { Problem } from "@/contract/types";
import { apiBase, transportProblem } from "@/lib/api/client";
import { authenticate, problemResponse } from "@/lib/api/guard";
import { rawRequest } from "@/lib/api/raw";
import { hasRole } from "@/lib/auth/roles";
import { codePoints, REASON_MAX, REASON_MIN } from "@/components/admin/crud/validation";
import { idOf, MONTH_RE, TERRITORY_TARGET_ROLES, TERRITORY_TARGET_SUBMIT_ROLES, territoryTargetRules } from "./territory-targets";

const XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
const isPlainObject = (v: unknown): v is Record<string, unknown> => typeof v === "object" && v !== null && !Array.isArray(v);

/** GET: one workbook of the API passed through (the template of a territory, or the Target Allocation Report). */
export async function proxyWorkbook(req: NextRequest, apiPath: "/v1/admin/territory-target-sets/template" | "/v1/admin/territory-target-sets/allocation-report", fallbackName: string): Promise<NextResponse> {
  const auth = await authenticate(req, req.nextUrl.pathname);
  if (auth instanceof NextResponse) return auth;
  if (!hasRole(auth.session.user.role, TERRITORY_TARGET_ROLES)) return auth.finish(problemResponse(403, "ERR_FORBIDDEN"));
  const sp = req.nextUrl.searchParams;
  const url = new URL(apiBase() + apiPath);
  const month = sp.get("month");
  if (month !== null && month !== "") {
    if (!MONTH_RE.test(month)) return auth.finish(problemResponse(400, "ERR_VALIDATION", { errors: [{ pointer: "/month", code: "invalid" }] }));
    url.searchParams.set("month", month);
  }
  const template = apiPath.endsWith("/template");
  for (const k of template ? ["territory_id"] : ["wing_id", "division_id", "territory_id"]) {
    const raw = sp.get(k);
    if (raw === null || raw === "") continue;
    const id = idOf(raw);
    if (id === undefined) return auth.finish(problemResponse(400, "ERR_VALIDATION", { errors: [{ pointer: `/${k}`, code: "invalid" }] }));
    url.searchParams.set(k, String(id));
  }
  if (template && !url.searchParams.has("territory_id")) return auth.finish(problemResponse(400, "ERR_VALIDATION", { errors: [{ pointer: "/territory_id", code: "required" }] }));
  let response: Response;
  try {
    response = await fetch(url, { headers: { Authorization: `Bearer ${auth.session.at}`, Accept: `${XLSX}, application/problem+json`, "X-Request-Id": crypto.randomUUID() }, cache: "no-store" });
  } catch {
    return auth.finish(problemResponse(503, "ERR_SERVICE_UNAVAILABLE", { retryable: true }));
  }
  if (response.headers.get("x-aron-api") !== "1") return auth.finish(NextResponse.json(transportProblem(response.status), { status: 503, headers: { "Content-Type": "application/problem+json" } }));
  if (!response.ok) {
    const p = (await response.json().catch(() => null)) as Partial<Problem> | null;
    return auth.finish(problemResponse(response.status, typeof p?.code === "string" ? p.code : "ERR_INTERNAL"));
  }
  const name = /filename="([A-Za-z0-9._-]{1,120})"/.exec(response.headers.get("content-disposition") ?? "")?.[1] ?? fallbackName;
  return auth.finish(new NextResponse(await response.arrayBuffer(), { status: 200, headers: { "Content-Type": XLSX, "Content-Disposition": `attachment; filename="${name}"`, "Cache-Control": "no-store" } }));
}

interface SubmitRequest {
  op?: unknown;
  body?: unknown;
  reason?: unknown;
  source?: unknown;
}

/**
 * POST: `validate` (dry run) or `commit` (the submission) of one territory-month. `source` says how the rows were entered
 * (`excel`, the default, or `grid`, the on-screen grid of Set Target). A reason is optional (lane portal-familiarity: the
 * current portal asks none on upload); when one is sent it must be 10 to 500 characters, and the API stores a standard line otherwise.
 */
export async function handleTerritoryTargetSubmit(req: NextRequest): Promise<NextResponse> {
  const auth = await authenticate(req, req.nextUrl.pathname);
  if (auth instanceof NextResponse) return auth;
  const input = (await req.json().catch(() => null)) as SubmitRequest | null;
  if (!isPlainObject(input) || (input.op !== "validate" && input.op !== "commit") || !isPlainObject(input.body)) return auth.finish(problemResponse(400, "ERR_MALFORMED_JSON"));
  if (!hasRole(auth.session.user.role, TERRITORY_TARGET_SUBMIT_ROLES)) return auth.finish(problemResponse(403, "ERR_FORBIDDEN"));
  const op = input.op;
  const errors = territoryTargetRules(op, input.body);
  if (input.source !== undefined && input.source !== "excel" && input.source !== "grid") errors.push({ pointer: "/source", code: "invalid" });
  const body: Record<string, unknown> = { ...input.body, dry_run: op === "validate", source: input.source === "grid" ? "grid" : "excel" };
  if (op === "commit" && input.reason !== undefined) {
    const reason = typeof input.reason === "string" ? input.reason.trim() : "";
    const n = codePoints(reason);
    if (n < REASON_MIN) errors.push({ pointer: "/reason", code: "too_short" });
    else if (n > REASON_MAX) errors.push({ pointer: "/reason", code: "too_long" });
    else body.change_reason = reason;
  }
  if (errors.length) return auth.finish(problemResponse(400, "ERR_VALIDATION", { errors }));
  const r = await rawRequest<unknown>({ method: "PUT", path: "/v1/admin/territory-target-sets", token: auth.session.at, body });
  if (!r.ok) return auth.finish(NextResponse.json(r.problem as Problem, { status: r.status, headers: { "Content-Type": "application/problem+json" } }));
  return auth.finish(NextResponse.json({ data: r.data ?? null }, { status: 200 }));
}
