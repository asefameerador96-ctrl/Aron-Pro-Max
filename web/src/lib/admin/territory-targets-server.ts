// BFF handlers of the territory target set (lane targets-parity, contract 1.61.0). Server only: the access token never leaves it.
// Fixed contract operations; the browser never names a path. The API judges role, reach and state again.
import { NextResponse, type NextRequest } from "next/server";
import type { Problem } from "@/contract/types";
import { apiBase, transportProblem } from "@/lib/api/client";
import { authenticate, problemResponse } from "@/lib/api/guard";
import { rawRequest } from "@/lib/api/raw";
import { hasRole } from "@/lib/auth/roles";
import { codePoints, REASON_MAX, REASON_MIN } from "@/components/admin/crud/validation";
import { idOf, MONTH_RE, TERRITORY_TARGET_ROLES, TERRITORY_TARGET_SUBMIT_ROLES, territoryTargetRules, UUID_V4_RE } from "./territory-targets";

const XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
const DATE_RE = /^\d{4}-\d{2}-\d{2}$/;
const IDS_RE = /^[1-9]\d*(,[1-9]\d*)*$/;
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
  if (!template) {
    // The report takes a date range and several territories; the API checks both against the caller's reach again.
    for (const [k, ok] of [["from", DATE_RE], ["to", DATE_RE], ["territory_ids", IDS_RE]] as const) {
      const raw = sp.get(k);
      if (raw === null || raw === "") continue;
      if (raw.length > 8000 || !ok.test(raw)) return auth.finish(problemResponse(400, "ERR_VALIDATION", { errors: [{ pointer: `/${k}`, code: "invalid" }] }));
      url.searchParams.set(k, raw);
    }
  }
  for (const k of template ? ["territory_id"] : []) {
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
  const name = /filename="([A-Za-z0-9 ()._-]{1,160})"/.exec(response.headers.get("content-disposition") ?? "")?.[1] ?? fallbackName;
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

/** GET: the prepared grid of one territory and month, for the page, the preview of an upload and the details of an approval. */
export async function handleTargetGrid(req: NextRequest): Promise<NextResponse> {
  const auth = await authenticate(req, req.nextUrl.pathname);
  if (auth instanceof NextResponse) return auth;
  if (!hasRole(auth.session.user.role, TERRITORY_TARGET_ROLES)) return auth.finish(problemResponse(403, "ERR_FORBIDDEN"));
  const id = idOf(req.nextUrl.searchParams.get("territory_id"));
  const month = req.nextUrl.searchParams.get("month") ?? "";
  if (id === undefined || !MONTH_RE.test(month)) return auth.finish(problemResponse(400, "ERR_VALIDATION", { errors: [{ pointer: id === undefined ? "/territory_id" : "/month", code: "invalid" }] }));
  const r = await rawRequest<unknown>({ method: "GET", path: "/v1/admin/territory-target-sets/grid", token: auth.session.at, query: { territory_id: id, month } });
  if (!r.ok) return auth.finish(NextResponse.json(r.problem, { status: r.status, headers: { "Content-Type": "application/problem+json" } }));
  return auth.finish(NextResponse.json({ data: r.data }, { status: 200, headers: { "Cache-Control": "no-store" } }));
}

/** POST `{ op: "delete" | "revise", set_id, request_uuid? }`: delete a target, or ask to revise an approved one. The API judges maker, reach and state. */
export async function handleTargetAction(req: NextRequest): Promise<NextResponse> {
  const auth = await authenticate(req, req.nextUrl.pathname);
  if (auth instanceof NextResponse) return auth;
  const input = (await req.json().catch(() => null)) as Record<string, unknown> | null;
  if (!isPlainObject(input) || (input.op !== "delete" && input.op !== "revise")) return auth.finish(problemResponse(400, "ERR_MALFORMED_JSON"));
  if (!hasRole(auth.session.user.role, TERRITORY_TARGET_SUBMIT_ROLES)) return auth.finish(problemResponse(403, "ERR_FORBIDDEN"));
  const errors: { pointer: string; code: string }[] = [];
  if (typeof input.set_id !== "number" || !Number.isSafeInteger(input.set_id) || input.set_id < 1) errors.push({ pointer: "/set_id", code: "invalid" });
  if (input.op === "revise" && (typeof input.request_uuid !== "string" || !UUID_V4_RE.test(input.request_uuid))) errors.push({ pointer: "/request_uuid", code: "invalid" });
  if (errors.length) return auth.finish(problemResponse(400, "ERR_VALIDATION", { errors }));
  const path = `/v1/admin/territory-target-sets/${String(input.set_id)}`;
  const r = input.op === "delete"
    ? await rawRequest<unknown>({ method: "DELETE", path, token: auth.session.at })
    : await rawRequest<unknown>({ method: "POST", path: `${path}/revise`, token: auth.session.at, body: { request_uuid: input.request_uuid } });
  if (!r.ok) return auth.finish(NextResponse.json(r.problem, { status: r.status, headers: { "Content-Type": "application/problem+json" } }));
  return auth.finish(NextResponse.json({ data: r.data ?? null }, { status: 200 }));
}
