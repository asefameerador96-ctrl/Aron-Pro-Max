// BFF handlers of the audience calls (lane audience-rules; contract 1.57.0 putAudience and previewAudience). The browser sends the contract body (with
// its client request_uuid); this layer checks the session, the role and the `discounts` grant, validates the body again (zod, strict: no unknown
// member) and forwards it with the token the browser never sees. The API stays the authority on the approval policy, the ids of a rule, the
// units and the precondition (400 / 403 / 409 / 412 pass through unchanged). The preview stores nothing: it needs the read grant only.
import { NextResponse, type NextRequest } from "next/server";
import { z } from "zod";
import type { Problem } from "@/contract/types";
import { apiClient, outcome } from "@/lib/api/client";
import { authenticate, problemResponse } from "@/lib/api/guard";
import { toFieldErrors } from "@/components/admin/crud/validation";
import { AUDIENCE_KEY_RE, canReadAudiences, canWriteAudiences, RESERVED_KEYS, type AudiencePreviewRequest, type AudienceWrite } from "./audiences";
import { loadGrants } from "./modules";

const UUID = z.string().regex(/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
const REASON = z.string().trim().refine((v) => Array.from(v).length >= 10 && Array.from(v).length <= 500, { message: "reason" });
const int = (min: number, max = Number.MAX_SAFE_INTEGER) => z.number().int().min(min).max(max);
const LEAF = z.object({
  measure: z.enum(["brand_qty", "sku_qty"]),
  ids: z.array(int(1)).min(1).max(20).refine((ids) => new Set(ids).size === ids.length, { message: "unique" }),
  mode: z.enum(["every_month", "total"]),
  threshold: int(1),
}).strict();
const TREE = z.object({ op: z.literal("all"), items: z.array(LEAF).min(1).max(4) }).strict();
const LOOKBACK = int(1, 6);
const KEY = z.string().regex(AUDIENCE_KEY_RE).refine((k) => !(RESERVED_KEYS as readonly string[]).includes(k), { message: "reserved" });
const CONTENT = { request_uuid: UUID, label_en: z.string().trim().min(1).max(80), label_bn: z.string().trim().min(1).max(80).nullable().optional(), tree: TREE, lookback_months: LOOKBACK, change_reason: REASON };

const CreateBody = z.object({ key: KEY, ...CONTENT }).strict();
const VersionBody = z.object({ version: int(1, 9_999_999_999), ...CONTENT }).strict();
const PreviewBody = z.object({ tree: TREE, lookback_months: LOOKBACK }).strict();

const fail = (r: { status: number; problem: unknown }): NextResponse => NextResponse.json(r.problem as Problem, { status: r.status, headers: { "Content-Type": "application/problem+json" } });
const invalid = (e: z.ZodError): NextResponse => problemResponse(400, "ERR_VALIDATION", { errors: toFieldErrors(e, "") });

async function gate(req: NextRequest, need: "read" | "write") {
  const auth = await authenticate(req, req.nextUrl.pathname);
  if (auth instanceof NextResponse) return { res: auth };
  const role = auth.session.user.role;
  const grants = await loadGrants(auth.session.at, role);
  // A read-only grant (or any other role) never reaches the API for a write from here; the API would refuse it too (403).
  const ok = need === "write" ? canWriteAudiences(role, grants) : canReadAudiences(role, grants);
  if (!ok) return { res: auth.finish(problemResponse(403, "ERR_FORBIDDEN")) };
  return { auth };
}

async function put(at: string, key: string, version: number, body: AudienceWrite) {
  const ifMatch = `"${version}"`;
  return outcome(apiClient(at, { "If-Match": ifMatch }).PUT("/v1/admin/audiences/{key}", { params: { path: { key }, header: { "If-Match": ifMatch } }, body }));
}

/** POST /api/bff/admin/audiences: putAudience for a NEW key (If-Match "0"); the key is a member of the body. */
export async function handleAudienceCreate(req: NextRequest): Promise<NextResponse> {
  const g = await gate(req, "write");
  if (g.res) return g.res;
  const parsed = CreateBody.safeParse(await req.json().catch(() => null));
  if (!parsed.success) return g.auth!.finish(invalid(parsed.error));
  const { key, ...body } = parsed.data;
  const r = await put(g.auth!.session.at, key, 0, body as AudienceWrite);
  return g.auth!.finish(r.ok ? NextResponse.json(r.data, { status: r.status }) : fail(r));
}

/** PUT /api/bff/admin/audiences/{key}: putAudience for the next version; `version` is the latest version the form read (If-Match). */
export async function handleAudienceVersion(req: NextRequest, key: string): Promise<NextResponse> {
  if (!AUDIENCE_KEY_RE.test(key)) return problemResponse(404, "ERR_NOT_FOUND");
  const g = await gate(req, "write");
  if (g.res) return g.res;
  const parsed = VersionBody.safeParse(await req.json().catch(() => null));
  if (!parsed.success) return g.auth!.finish(invalid(parsed.error));
  const { version, ...body } = parsed.data;
  const r = await put(g.auth!.session.at, key, version, body as AudienceWrite);
  return g.auth!.finish(r.ok ? NextResponse.json(r.data, { status: r.status }) : fail(r));
}

/** POST /api/bff/admin/audiences/preview: previewAudience (a read sent as POST: the count, a sample and the figures; nothing is stored). */
export async function handleAudiencePreview(req: NextRequest): Promise<NextResponse> {
  const g = await gate(req, "read");
  if (g.res) return g.res;
  const parsed = PreviewBody.safeParse(await req.json().catch(() => null));
  if (!parsed.success) return g.auth!.finish(invalid(parsed.error));
  const r = await outcome(apiClient(g.auth!.session.at).POST("/v1/admin/audiences/preview", { body: parsed.data as AudiencePreviewRequest }));
  return g.auth!.finish(r.ok ? NextResponse.json(r.data) : fail(r));
}
