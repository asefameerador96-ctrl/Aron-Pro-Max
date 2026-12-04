// BFF handlers of the campaign writes (lane promo-portal, D-PROMO-PORTAL-01..): createCampaign, updateCampaign, the lifecycle calls (submit, pause,
// resume, end), cloneCampaign and simulateCampaign. The browser sends the contract body (with its client request_uuid); this layer checks the session,
// the role and the `discounts` grant, validates the body again (zod, strict: no unknown member) and forwards it with the token the browser never sees.
// The API stays the authority on scope, the publication policy (direct or approval), maker is not checker and every state rule (403 / 404 / 409 / 412
// pass through unchanged). The preview is a read-only computation: it needs the read grant only.
import { NextResponse, type NextRequest } from "next/server";
import { z } from "zod";
import type { Problem } from "@/contract/types";
import { apiClient, outcome } from "@/lib/api/client";
import { authenticate, problemResponse } from "@/lib/api/guard";
import { loadGrants } from "./modules";
import { canReadCampaigns, canWriteCampaigns, CODE_PATTERN, type CampaignPatch, type CampaignWrite } from "./campaigns";
import { toFieldErrors } from "@/components/admin/crud/validation";

const UUID = z.string().regex(/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
const DAY = z.string().regex(/^\d{4}-\d{2}-\d{2}$/);
const REASON = z.string().trim().refine((v) => Array.from(v).length >= 10 && Array.from(v).length <= 500, { message: "reason" });
const int = (min: number, max = Number.MAX_SAFE_INTEGER) => z.number().int().min(min).max(max);
const SCOPE = z.array(z.object({ node_type: z.enum(["wing", "division", "territory", "zone", "route", "sub_channel"]), node_id: int(1) }).strict()).max(200);
const PRODUCTS = z.array(z.object({ product_level: z.enum(["category", "brand", "variant", "sku"]), product_id: int(1) }).strict()).max(100);
const OFFER_IDS = z.array(int(1)).max(100);
const LIMITS = z.object({
  cap_kind: z.enum(["uses_per_outlet", "value_per_outlet", "once_per_outlet"]).nullable().optional(),
  cap_value: int(1).nullable().optional(),
  cap_reset: z.enum(["daily", "weekly", "monthly"]).nullable().optional(),
  budget_mtk: int(1).nullable().optional(),
  budget_qty_base: int(1).nullable().optional(),
}).strict().nullable();
const NAME = z.string().trim().min(1).max(200);
const NAME_BN = z.string().max(200).nullable();

const CreateBody = z.object({ request_uuid: UUID, code: z.string().regex(CODE_PATTERN), name_en: NAME, name_bn: NAME_BN.optional(), valid_from: DAY, valid_to: DAY, scope: SCOPE, products: PRODUCTS, offer_ids: OFFER_IDS, limits: LIMITS.optional(), change_reason: REASON }).strict();
const PatchBody = z.object({ version: int(1, 9_999_999_999), request_uuid: UUID, code: z.string().regex(CODE_PATTERN).optional(), name_en: NAME.optional(), name_bn: NAME_BN.optional(), valid_from: DAY.optional(), valid_to: DAY.optional(), scope: SCOPE.optional(), products: PRODUCTS.optional(), offer_ids: OFFER_IDS.optional(), limits: LIMITS.optional(), change_reason: REASON }).strict();
const TransitionBody = z.object({ request_uuid: UUID, reason: REASON }).strict();
const CloneBody = z.object({ request_uuid: UUID, code: z.string().regex(/^[A-Za-z0-9][A-Za-z0-9_-]{0,33}$/), name_en: NAME.optional(), name_bn: NAME_BN.optional(), valid_from: DAY, valid_to: DAY, reason: REASON }).strict();
const SimulateBody = z.object({
  date: DAY.optional(), price_type: z.enum(["outlet", "cc", "distributor"]), outlet_id: int(1).optional(), route_id: int(1).optional(), sub_channel_id: int(1).optional(),
  lines: z.array(z.object({ sku_id: int(1), qty_base: int(1, 100_000_000) }).strict()).min(1).max(50), campaign_id: int(1).optional(), include_active: z.boolean().optional(),
  // contract 1.59.0: saved offers by id (a draft ladder too), the memo family UUID that seeds a prize draw, and what the outlet already got earlier the same day
  offer_ids: z.array(int(1)).max(50).optional(), memo_uuid: UUID.nullable().optional(),
  day_prior: z.array(z.object({ offer_id: int(1), qty_base: int(0, 100_000_000) }).strict()).max(50).optional(),
  cap_prior: z.array(z.object({ group_code: z.string().min(1).max(40), value_mtk: int(0) }).strict()).max(50).optional(),
}).strict();

const fail = (r: { status: number; problem: unknown }): NextResponse => NextResponse.json(r.problem as Problem, { status: r.status, headers: { "Content-Type": "application/problem+json" } });
const invalid = (e: z.ZodError): NextResponse => problemResponse(400, "ERR_VALIDATION", { errors: toFieldErrors(e, "") });
const ID = /^[0-9]{1,15}$/;

async function gate(req: NextRequest, need: "read" | "write") {
  const auth = await authenticate(req, req.nextUrl.pathname);
  if (auth instanceof NextResponse) return { res: auth };
  const role = auth.session.user.role;
  const grants = await loadGrants(auth.session.at, role);
  // A read-only grant (or any other role) never reaches the API for a write from here; the API would refuse it too (403).
  const ok = need === "write" ? canWriteCampaigns(role, grants) : canReadCampaigns(role, grants);
  if (!ok) return { res: auth.finish(problemResponse(403, "ERR_FORBIDDEN")) };
  return { auth, role };
}

/** POST /api/bff/admin/campaigns: createCampaign (a draft, row version 1). */
export async function handleCampaignCreate(req: NextRequest): Promise<NextResponse> {
  const g = await gate(req, "write");
  if (g.res) return g.res;
  const parsed = CreateBody.safeParse(await req.json().catch(() => null));
  if (!parsed.success) return g.auth!.finish(invalid(parsed.error));
  const r = await outcome(apiClient(g.auth!.session.at).POST("/v1/admin/campaigns", { body: parsed.data as CampaignWrite }));
  return g.auth!.finish(r.ok ? NextResponse.json(r.data, { status: r.status }) : fail(r));
}

/** PATCH /api/bff/admin/campaigns/{id}: updateCampaign (a draft only); `version` is the row version for If-Match. */
export async function handleCampaignUpdate(req: NextRequest, id: string): Promise<NextResponse> {
  if (!ID.test(id)) return problemResponse(404, "ERR_NOT_FOUND");
  const g = await gate(req, "write");
  if (g.res) return g.res;
  const parsed = PatchBody.safeParse(await req.json().catch(() => null));
  if (!parsed.success) return g.auth!.finish(invalid(parsed.error));
  const { version, ...patch } = parsed.data;
  const r = await outcome(apiClient(g.auth!.session.at, { "If-Match": `"${version}"` }).PATCH("/v1/admin/campaigns/{id}", { params: { path: { id: Number(id) }, header: { "If-Match": `"${version}"` } }, body: patch as CampaignPatch }));
  return g.auth!.finish(r.ok ? NextResponse.json(r.data) : fail(r));
}

/** POST /api/bff/admin/campaigns/{id}/{submit|pause|resume|end|clone}. */
export async function handleCampaignAction(req: NextRequest, id: string, action: string): Promise<NextResponse> {
  if (!ID.test(id) || !["submit", "pause", "resume", "end", "clone"].includes(action)) return problemResponse(404, "ERR_NOT_FOUND");
  const g = await gate(req, "write");
  if (g.res) return g.res;
  const at = g.auth!.session.at;
  const path = { id: Number(id) };
  const raw = await req.json().catch(() => null);
  if (action === "clone") {
    const parsed = CloneBody.safeParse(raw);
    if (!parsed.success) return g.auth!.finish(invalid(parsed.error));
    const r = await outcome(apiClient(at).POST("/v1/admin/campaigns/{id}/clone", { params: { path }, body: parsed.data }));
    return g.auth!.finish(r.ok ? NextResponse.json(r.data, { status: r.status }) : fail(r));
  }
  const parsed = TransitionBody.safeParse(raw);
  if (!parsed.success) return g.auth!.finish(invalid(parsed.error));
  const api = apiClient(at);
  const r = await outcome(
    action === "submit" ? api.POST("/v1/admin/campaigns/{id}/submit", { params: { path }, body: parsed.data })
      : action === "pause" ? api.POST("/v1/admin/campaigns/{id}/pause", { params: { path }, body: parsed.data })
        : action === "resume" ? api.POST("/v1/admin/campaigns/{id}/resume", { params: { path }, body: parsed.data })
          : api.POST("/v1/admin/campaigns/{id}/end", { params: { path }, body: parsed.data }),
  );
  return g.auth!.finish(r.ok ? NextResponse.json(r.data) : fail(r));
}

/** POST /api/bff/admin/campaigns/simulate: simulateCampaign (a read-only preview on a sample basket; nothing is stored). */
export async function handleCampaignSimulate(req: NextRequest): Promise<NextResponse> {
  const g = await gate(req, "read");
  if (g.res) return g.res;
  const parsed = SimulateBody.safeParse(await req.json().catch(() => null));
  if (!parsed.success) return g.auth!.finish(invalid(parsed.error));
  const r = await outcome(apiClient(g.auth!.session.at).POST("/v1/admin/campaigns/simulate", { body: parsed.data }));
  return g.auth!.finish(r.ok ? NextResponse.json(r.data) : fail(r));
}
