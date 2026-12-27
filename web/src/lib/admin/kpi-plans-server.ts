// BFF handlers of the SR KPI payout (lane kpi-payout, contract 1.65.0). Server only: the access token never leaves it. Four fixed contract
// operations (putKpiPlan, copyKpiPlan, requestKpiRun, exportKpiPayoutReport); the browser never names an API path. The API judges role, module and reach again.
import { NextResponse, type NextRequest } from "next/server";
import type { Problem } from "@/contract/types";
import { apiBase, transportProblem } from "@/lib/api/client";
import { authenticate, problemResponse } from "@/lib/api/guard";
import { rawRequest } from "@/lib/api/raw";
import { hasRole } from "@/lib/auth/roles";
import { copyRules, deepestArea, KPI_PAYOUT_ROLES, KPI_PLAN_ROLES, MONTH_RE, planRules, runRules } from "./kpi-plans";

const XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
const LEVELS = ["national", "wing", "division", "territory", "house", "zone", "route"];
const isPlainObject = (v: unknown): v is Record<string, unknown> => typeof v === "object" && v !== null && !Array.isArray(v);

interface PlanRequest {
  op?: unknown;
  month?: unknown;
  version?: unknown;
  body?: unknown;
}

/** POST: `save` (the whole plan of a month, with the version read; 0 creates) `copy` (a month from another, with a multiplier) or `run` (prepare the month again, with a reason). */
export async function handleKpiPlanWrite(req: NextRequest): Promise<NextResponse> {
  const auth = await authenticate(req, req.nextUrl.pathname);
  if (auth instanceof NextResponse) return auth;
  const input = (await req.json().catch(() => null)) as PlanRequest | null;
  if (!isPlainObject(input) || (input.op !== "save" && input.op !== "copy" && input.op !== "run") || !isPlainObject(input.body)) return auth.finish(problemResponse(400, "ERR_MALFORMED_JSON"));
  if (!hasRole(auth.session.user.role, KPI_PLAN_ROLES)) return auth.finish(problemResponse(403, "ERR_FORBIDDEN"));
  const month = typeof input.month === "string" && MONTH_RE.test(input.month) ? input.month : null;
  if (month === null) return auth.finish(problemResponse(400, "ERR_VALIDATION", { errors: [{ pointer: "/month", code: "invalid_value" }] }));
  const errors = input.op === "save" ? planRules(input.body) : input.op === "copy" ? copyRules(month, input.body) : runRules(input.body);
  const version = input.version;
  if (input.op === "save" && !(typeof version === "number" && Number.isSafeInteger(version) && version >= 0)) errors.push({ pointer: "/version", code: "required" });
  if (errors.length) return auth.finish(problemResponse(400, "ERR_VALIDATION", { errors }));
  const r =
    input.op === "save"
      ? await rawRequest<unknown>({ method: "PUT", path: `/v1/admin/kpi-plans/${month}`, token: auth.session.at, body: input.body, ifMatch: `"${String(version)}"` })
      : await rawRequest<unknown>({ method: "POST", path: `/v1/admin/kpi-plans/${month}/${input.op === "copy" ? "copy" : "runs"}`, token: auth.session.at, body: input.body });
  if (!r.ok) return auth.finish(NextResponse.json(r.problem as Problem, { status: r.status, headers: { "Content-Type": "application/problem+json" } }));
  return auth.finish(NextResponse.json({ data: r.data ?? null }, { status: 200 }));
}

/** GET: the KPI Report workbook of a published month and a node of the caller's reach, passed through. */
export async function proxyKpiPayoutWorkbook(req: NextRequest): Promise<NextResponse> {
  const auth = await authenticate(req, req.nextUrl.pathname);
  if (auth instanceof NextResponse) return auth;
  if (!hasRole(auth.session.user.role, KPI_PAYOUT_ROLES)) return auth.finish(problemResponse(403, "ERR_FORBIDDEN"));
  const sp = req.nextUrl.searchParams;
  const url = new URL(apiBase() + "/v1/dashboards/kpi-payout/xlsx");
  const month = sp.get("month") ?? "";
  if (!MONTH_RE.test(month)) return auth.finish(problemResponse(400, "ERR_VALIDATION", { errors: [{ pointer: "/month", code: "invalid_value" }] }));
  url.searchParams.set("month", month);
  const level = sp.get("level");
  const node = sp.get("node_id");
  if (level !== null && level !== "") {
    if (!LEVELS.includes(level) || node === null || !/^[0-9]{1,15}$/.test(node)) return auth.finish(problemResponse(400, "ERR_VALIDATION", { errors: [{ pointer: "/node_id", code: "invalid_value" }] }));
    url.searchParams.set("area_level", level);
    url.searchParams.set("area_id", node);
  } else {
    // The lists of the page: the deepest level with a choice is the area.
    const area = deepestArea((k) => sp.get(k));
    if (area === undefined) return auth.finish(problemResponse(400, "ERR_VALIDATION", { errors: [{ pointer: "/area", code: "invalid_value" }] }));
    if (area) {
      url.searchParams.set("area_level", area.level);
      url.searchParams.set("area_ids", area.ids);
    }
  }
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
  // The vendor's file name carries spaces and brackets: "KPI Report List(SR KPI November 2026).xlsx".
  const name = /filename="([A-Za-z0-9 ._()-]{1,120})"/.exec(response.headers.get("content-disposition") ?? "")?.[1] ?? `KPI Report List(${month}).xlsx`;
  return auth.finish(new NextResponse(await response.arrayBuffer(), { status: 200, headers: { "Content-Type": XLSX, "Content-Disposition": `attachment; filename="${name}"`, "Cache-Control": "no-store" } }));
}
