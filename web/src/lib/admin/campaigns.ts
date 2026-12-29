// Campaigns (lane promo-portal, D-PROMO-PORTAL-01..; contract 1.53.0 listCampaigns .. simulateCampaign). Pure logic, no I/O: the role
// matrix (one place, the `discounts` module like the offers a campaign groups), the lifecycle moves the panel may offer, the form
// and its mapping to CampaignWrite / CampaignPatch, and the integer-only cap and budget fields. Money is integer milli-taka on
// the wire and never goes through a float (takaToMtk parses text exactly); quantities are base units. Caps and budgets are stored
// only: the form says so and nothing here reads them for a decision.
import type { Role, Schemas } from "@/contract/types";
import { newRequestUuid, offerAccess, REASON_MAX, REASON_MIN, CODE_PATTERN, canReadOffers, canWriteOffers } from "./offers";
import type { ModuleGrants } from "./modules";
import { latinDigits, takaToMtk } from "./taka";

export type Campaign = Schemas["Campaign"];
export type CampaignWrite = Schemas["CampaignWrite"];
export type CampaignPatch = Schemas["CampaignPatch"];
export type CampaignLimit = Schemas["CampaignLimit"];
export type CampaignLimitWrite = Schemas["CampaignLimitWrite"];
export type CampaignEvent = Schemas["CampaignEvent"];
export type CampaignSimulation = Schemas["CampaignSimulation"];
export type CampaignSimulationRequest = Schemas["CampaignSimulationRequest"];
export type CampaignPhase = Schemas["CampaignPhase"];
export type CampaignStatus = Schemas["CampaignStatus"];

export const CAMPAIGN_PHASES = ["draft", "pending", "scheduled", "live", "paused", "ended"] as const satisfies readonly CampaignPhase[];
export const CAMPAIGN_STATUSES = ["draft", "pending", "approved", "paused", "ended"] as const satisfies readonly CampaignStatus[];
/** Scope nodes the form offers: the geography and the shop's sub-channel (empty = everywhere). */
export const CAMPAIGN_NODE_TYPES = ["wing", "division", "territory", "zone", "route", "sub_channel"] as const;
export const CAP_KINDS = ["uses_per_outlet", "value_per_outlet", "once_per_outlet"] as const;
export const CAP_RESETS = ["daily", "weekly", "monthly"] as const;
export const CAMPAIGN_ACTIONS = ["submit", "pause", "resume", "end", "clone"] as const;
export type CampaignAction = (typeof CAMPAIGN_ACTIONS)[number];

export { REASON_MIN, REASON_MAX, CODE_PATTERN, newRequestUuid };

/** ROLE MATRIX (one place): a campaign is part of the `discounts` module. SUPERADMIN, and ADMIN with the grant, read and write; the other
 *  portal levels read within their server-side scope through the API and are not listed in the portal menu (as for the offers). */
export const campaignAccess = offerAccess;
export const canReadCampaigns = canReadOffers;
export const canWriteCampaigns = canWriteOffers;

/** The lifecycle moves a writer is offered for a campaign in this phase. The server stays the authority (maker is not checker, the
 *  approval policy, the period): a refused move shows the server's sentence. A `pending` campaign moves only through its approval. */
export function campaignMoves(phase: CampaignPhase, role: Role | undefined, grants: ModuleGrants | null): CampaignAction[] {
  if (!canWriteCampaigns(role, grants)) return [];
  switch (phase) {
    case "draft": return ["submit", "end", "clone"];
    case "scheduled":
    case "live": return ["pause", "end", "clone"];
    case "paused": return ["resume", "end", "clone"];
    case "ended": return ["clone"];
    default: return [];
  }
}

/** A draft is edited in place (a new row version); a campaign that is no longer a draft is read-only, to be cloned. */
export const campaignEditable = (status: CampaignStatus): boolean => status === "draft";

// ---------- form ----------

export interface CampaignForm {
  code: string;
  name_en: string;
  name_bn: string;
  valid_from: string;
  valid_to: string;
  scope: { node_type: (typeof CAMPAIGN_NODE_TYPES)[number]; node_id: number }[];
  products: { product_level: "category" | "brand" | "variant" | "sku"; product_id: number }[];
  offer_ids: number[];
  limits: { cap_kind: string; cap_value: string; cap_reset: string; budget_taka: string; budget_qty_base: string };
  reason: string;
}

export const emptyCampaignForm = (): CampaignForm => ({
  code: "", name_en: "", name_bn: "", valid_from: "", valid_to: "", scope: [], products: [], offer_ids: [],
  limits: { cap_kind: "", cap_value: "", cap_reset: "", budget_taka: "", budget_qty_base: "" }, reason: "",
});

/** Integer milli-taka as taka text (1250000 mtk -> "1250"; a part-taka keeps its digits), from integers only. */
export function mtkToTakaText(mtk: number): string {
  const big = BigInt(mtk);
  const whole = big / 1000n;
  const frac = big % 1000n;
  return frac === 0n ? String(whole) : `${whole}.${String(frac).padStart(3, "0").replace(/0+$/, "")}`;
}

export function formFromCampaign(c: Campaign): CampaignForm {
  const l = c.limits;
  return {
    code: c.code, name_en: c.name_en, name_bn: c.name_bn ?? "", valid_from: c.valid_from, valid_to: c.valid_to,
    scope: c.scope.filter((s): s is CampaignForm["scope"][number] => (CAMPAIGN_NODE_TYPES as readonly string[]).includes(s.node_type)),
    products: c.products.map((p) => ({ product_level: p.product_level as CampaignForm["products"][number]["product_level"], product_id: p.product_id })),
    offer_ids: c.offers.map((o) => o.offer_id),
    limits: { cap_kind: l.cap_kind ?? "", cap_value: l.cap_value == null ? "" : l.cap_kind === "value_per_outlet" ? mtkToTakaText(l.cap_value) : String(l.cap_value), cap_reset: l.cap_reset ?? "", budget_taka: l.budget_mtk == null ? "" : mtkToTakaText(l.budget_mtk), budget_qty_base: l.budget_qty_base == null ? "" : String(l.budget_qty_base) },
    reason: "",
  };
}

export interface FieldError { field: string; code: string }
const DATE = /^\d{4}-\d{2}-\d{2}$/;
const isRealDay = (d: string): boolean => DATE.test(d) && !Number.isNaN(Date.parse(`${d}T00:00:00Z`)) && new Date(`${d}T00:00:00Z`).toISOString().slice(0, 10) === d;
const posInt = (text: string): number | null => {
  const d = latinDigits(text.trim());
  if (!/^[0-9]{1,15}$/.test(d)) return null;
  const n = Number(d);
  return Number.isSafeInteger(n) && n >= 1 ? n : null;
};

/** The limits member of the write: null when every field is empty (clears the stored ones), else the integers the form holds. */
export function limitsBody(l: CampaignForm["limits"]): { value: CampaignLimitWrite | null; errors: FieldError[] } {
  const errors: FieldError[] = [];
  const empty = !l.cap_kind && !l.cap_value.trim() && !l.cap_reset && !l.budget_taka.trim() && !l.budget_qty_base.trim();
  if (empty) return { value: null, errors };
  const out: CampaignLimitWrite = { cap_kind: l.cap_kind ? (l.cap_kind as CampaignLimitWrite["cap_kind"]) : null, cap_value: null, cap_reset: l.cap_reset ? (l.cap_reset as CampaignLimitWrite["cap_reset"]) : null, budget_mtk: null, budget_qty_base: null };
  if (l.cap_kind === "once_per_outlet") {
    if (l.cap_value.trim()) errors.push({ field: "cap_value", code: "cap_value_not_applicable" });
  } else if (l.cap_kind) {
    const v = l.cap_kind === "value_per_outlet" ? takaToMtk(l.cap_value) : posInt(l.cap_value);
    if (v === null || v < 1) errors.push({ field: "cap_value", code: "cap_value_invalid" }); else out.cap_value = v;
  } else if (l.cap_value.trim() || l.cap_reset) errors.push({ field: "cap_kind", code: "cap_kind_required" });
  if (l.budget_taka.trim()) {
    const m = takaToMtk(l.budget_taka);
    if (m === null || m < 1) errors.push({ field: "budget_taka", code: "budget_invalid" }); else out.budget_mtk = m;
  }
  if (l.budget_qty_base.trim()) {
    const q = posInt(l.budget_qty_base);
    if (q === null) errors.push({ field: "budget_qty_base", code: "budget_qty_invalid" }); else out.budget_qty_base = q;
  }
  return { value: errors.length ? null : out, errors };
}

/** Validates the form as the server will (code, names, dates, reason) and builds the CampaignWrite; the server stays the authority. */
export function validateCampaignForm(f: CampaignForm): { errors: FieldError[]; body: Omit<CampaignWrite, "request_uuid"> | null } {
  const errors: FieldError[] = [];
  if (!CODE_PATTERN.test(f.code.trim())) errors.push({ field: "code", code: "code" });
  if (f.name_en.trim().length < 1 || f.name_en.trim().length > 200) errors.push({ field: "name_en", code: "name_en" });
  if (f.name_bn.trim().length > 200) errors.push({ field: "name_bn", code: "name_bn" });
  if (!isRealDay(f.valid_from)) errors.push({ field: "valid_from", code: "date" });
  if (!isRealDay(f.valid_to)) errors.push({ field: "valid_to", code: "date" });
  else if (isRealDay(f.valid_from) && f.valid_to < f.valid_from) errors.push({ field: "valid_to", code: "period" });
  const len = Array.from(f.reason.trim()).length;
  if (len < REASON_MIN) errors.push({ field: "reason", code: "reason_short" });
  else if (len > REASON_MAX) errors.push({ field: "reason", code: "reason_long" });
  const lim = limitsBody(f.limits);
  errors.push(...lim.errors);
  if (errors.length) return { errors, body: null };
  return {
    errors,
    body: {
      code: f.code.trim(), name_en: f.name_en.trim(), name_bn: f.name_bn.trim() === "" ? null : f.name_bn.trim(),
      valid_from: f.valid_from, valid_to: f.valid_to, scope: f.scope, products: f.products, offer_ids: f.offer_ids, limits: lim.value, change_reason: f.reason.trim(),
    },
  };
}

type Body = NonNullable<ReturnType<typeof validateCampaignForm>["body"]>;
const same = (a: unknown, b: unknown): boolean => JSON.stringify(a) === JSON.stringify(b);

/** The members of the new body that differ from the stored campaign: only those go in the patch (none = nothing to save). */
export function diffCampaignPatch(original: CampaignForm, body: Body, uuid: string): (CampaignPatch & { request_uuid: string }) | null {
  const before = validateCampaignForm({ ...original, reason: "x".repeat(REASON_MIN) }).body;
  const patch: Record<string, unknown> = {};
  for (const k of ["code", "name_en", "name_bn", "valid_from", "valid_to", "scope", "products", "offer_ids", "limits"] as const) {
    if (!before || !same(before[k], body[k])) patch[k] = body[k];
  }
  if (Object.keys(patch).length === 0) return null;
  return { ...patch, change_reason: body.change_reason, request_uuid: uuid } as CampaignPatch & { request_uuid: string };
}

// ---------- preview ----------

export interface SimLineInput { sku_id: string; qty: string }

/** The preview request from the form fields: whole base units only, the outlet or the route (one of them), the campaign or the live offers. */
export function simulationBody(input: { priceType: "outlet" | "cc" | "distributor"; outletId: string; routeId: string; date: string; campaignId?: number; includeActive: boolean; lines: SimLineInput[] }): { body: CampaignSimulationRequest | null; error: string | null } {
  const outlet = posInt(input.outletId); const route = posInt(input.routeId);
  if ((outlet === null) === (route === null)) return { body: null, error: "outlet_or_route" };
  if (input.campaignId === undefined && !input.includeActive) return { body: null, error: "source" };
  if (input.date && !isRealDay(input.date)) return { body: null, error: "date" };
  const lines: CampaignSimulationRequest["lines"] = [];
  const seen = new Set<number>();
  for (const l of input.lines) {
    const sku = posInt(l.sku_id); const qty = posInt(l.qty);
    if (sku === null || qty === null || qty > 100_000_000 || seen.has(sku)) return { body: null, error: "lines" };
    seen.add(sku);
    lines.push({ sku_id: sku, qty_base: qty });
  }
  if (lines.length === 0 || lines.length > 50) return { body: null, error: "lines" };
  const body: CampaignSimulationRequest = { price_type: input.priceType, lines, include_active: input.includeActive };
  if (outlet !== null) body.outlet_id = outlet; else body.route_id = route!;
  if (input.date) body.date = input.date;
  if (input.campaignId !== undefined) body.campaign_id = input.campaignId;
  return { body, error: null };
}

/** The field codes of the server's refusals that have a sentence of their own (`camp.srv.<code>`); any other shows the generic one. */
export const CAMPAIGN_SERVER_CODES = [
  "before_valid_from", "campaign_period_past", "clone_period_too_short", "duplicate", "no_change", "no_offers", "no_price", "not_found", "offer_in_another_campaign", "offer_not_draft",
  "offer_not_found", "offer_outside_campaign_channel", "offer_outside_campaign_period", "offer_outside_campaign_products", "offer_outside_campaign_scope", "offer_period_past",
  "campaign_state", "campaign_not_draft", "maker_is_checker", "required",
] as const;
type ServerCode = (typeof CAMPAIGN_SERVER_CODES)[number];

export function campaignErrorKey(code: string | undefined): `camp.srv.${ServerCode}` | "camp.err.invalid" {
  return (CAMPAIGN_SERVER_CODES as readonly string[]).includes(code ?? "") ? (`camp.srv.${code as ServerCode}` as const) : "camp.err.invalid";
}

/** The server field a problem pointer names (`body.valid_to`, `/valid_to`, `body.scope[0]`) as the form field it belongs to. */
export function campaignField(pointer: string): string {
  const raw = pointer.replace(/^(body[./]|\/)/, "").split(/[/.[]/)[0] ?? "";
  return ({ change_reason: "reason", reason: "reason", limits: "limits", offer_ids: "offer_ids" } as Record<string, string>)[raw] ?? raw;
}
