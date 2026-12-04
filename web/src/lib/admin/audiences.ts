// Outlet audiences (lane audience-rules, D-AUDIENCE-01..; contract 1.57.0 listAudienceMeasures .. listAudienceMembers). Pure logic, no I/O: the role
// matrix (the `discounts` module, admin levels only), the form of a rule and its mapping to AudienceWrite / AudiencePreviewRequest, the units and the
// plain-language sentence of a condition, and the state of a version's one membership run. Quantities are integer BASE units on the wire and never go
// through a float. A SKU condition is typed in the SKU's field unit (packets, boxes, dozens) when the chosen SKUs share one pack size; a brand
// condition is typed in the brand's base unit (sticks, pieces). The server is the authority on every rule: nothing here is an expression or SQL.
import type { Role, Schemas } from "@/contract/types";
import { formatNumber, t, type Locale, type MessageKey } from "@/lib/i18n";
import type { ModuleGrants } from "./modules";
import { canReadOffers, canWriteOffers, fieldQtyToBase, newRequestUuid, nextAttempt, offerAccess, REASON_MAX, REASON_MIN, unitCtx, type DisplayUnit, type OfferSkuUnit, type SkuUnit, type UnitCtx } from "./offers";
import { qtyText } from "./offers-view";

export type AudienceMeasure = Schemas["AudienceMeasure"];
export type AudienceMeasureCatalogue = Schemas["AudienceMeasureCatalogue"];
export type AudienceLeaf = Schemas["AudienceLeaf"];
export type AudienceTree = Schemas["AudienceTree"];
export type AudienceEvidence = Schemas["AudienceEvidence"];
export type AudienceRun = Schemas["AudienceRun"];
export type AudienceVersion = Schemas["AudienceVersion"];
export type AudienceListItem = Schemas["AudienceListItem"];
export type AudiencePage = Schemas["AudiencePage"];
export type AudienceDetail = Schemas["AudienceDetail"];
export type AudiencePreviewRequest = Schemas["AudiencePreviewRequest"];
export type AudiencePreview = Schemas["AudiencePreview"];
export type AudienceMember = Schemas["AudienceMember"];
export type AudienceWrite = Schemas["AudienceWrite"];
export type AudienceWriteResult = Schemas["AudienceWriteResult"];
export type AudienceOfferRef = Schemas["AudienceOfferRef"];

export const AUDIENCE_KEY_RE = /^[a-z][a-z0-9_]{1,39}$/;
/** Keys the portal cannot address: `/admin/audiences/new` and `/api/bff/admin/audiences/preview` are pages and routes of their own. */
export const RESERVED_KEYS = ["new", "preview"] as const;
export const AUDIENCE_MEASURES = ["brand_qty", "sku_qty"] as const satisfies readonly AudienceLeaf["measure"][];
export const AUDIENCE_MODES = ["every_month", "total"] as const satisfies readonly AudienceLeaf["mode"][];
/** The limits of a rule when the catalogue could not be read (the contract's own maxima). */
export const DEFAULT_LIMITS = { max_leaves: 4, max_ids: 20, max_lookback_months: 6 } as const;
export type AudienceLimits = Pick<AudienceMeasureCatalogue, "max_leaves" | "max_ids" | "max_lookback_months">;
export const LABEL_MAX = 80;

export { REASON_MIN, REASON_MAX, newRequestUuid, nextAttempt };

/** ROLE MATRIX (one place): audiences belong to the `discounts` module. SUPERADMIN, and ADMIN with the grant (r reads, w writes). No other level
 *  reads them: members and their volumes are not reach-filtered, so the API answers 403 to the geography-scoped levels. */
export const audienceAccess = offerAccess;
export const canReadAudiences = (role: Role | undefined, grants: ModuleGrants | null): boolean => canReadOffers(role, grants);
export const canWriteAudiences = (role: Role | undefined, grants: ModuleGrants | null): boolean => canWriteOffers(role, grants);

// ---------- reference data and units ----------

export type BaseUnitName = OfferSkuUnit["base_unit"];
export interface BrandRef { id: number; label: string; /** The one base unit of the brand's SKUs; null when unknown or mixed. */ base: BaseUnitName | null }
export interface SkuRef { id: number; label: string; unit: SkuUnit }
/** What the pickers and the unit labels need: the brands and the active SKUs (plain data, so a server page can hand it to a client component). */
export interface AudienceRefs { brands: BrandRef[]; skus: SkuRef[] }
export const NO_REFS: AudienceRefs = { brands: [], skus: [] };

/** The units of one condition. `entry` is the unit the threshold is typed in (a pack size, SKU conditions only; null = base units);
 *  `display` is the unit its figures are shown in (null = the generic "base unit" word). */
export interface LeafUnits { entry: UnitCtx | null; display: UnitCtx | null }

const baseOnly = (base: BaseUnitName): UnitCtx => ({ packFactor: 1, fieldUnit: base as DisplayUnit, baseUnit: base });
const oneOf = <T,>(values: readonly (T | null | undefined)[]): T | null => {
  const first = values[0];
  return first != null && values.every((v) => v === first) ? first : null;
};

export function leafUnits(leaf: Pick<AudienceLeaf, "measure" | "ids">, refs: AudienceRefs): LeafUnits {
  if (leaf.ids.length === 0) return { entry: null, display: null };
  if (leaf.measure === "sku_qty") {
    const units = leaf.ids.map((id) => refs.skus.find((s) => s.id === id)?.unit);
    if (!units.every((u): u is SkuUnit => u !== undefined)) return { entry: null, display: null };
    const ctx = unitCtx(units);
    if (ctx) return { entry: ctx.packFactor > 1 ? ctx : null, display: ctx };
    const base = oneOf(units.map((u) => u.base_unit));
    return { entry: null, display: base ? baseOnly(base) : null };
  }
  const base = oneOf(leaf.ids.map((id) => refs.brands.find((b) => b.id === id)?.base));
  return { entry: null, display: base ? baseOnly(base) : null };
}

const UNIT_WORD: Record<DisplayUnit, MessageKey> = { packet: "disc.unit.packet", box: "disc.unit.box", dozen: "disc.unit.dozen", piece: "disc.unit.piece", stick: "disc.unit.stick" };
/** The word of the unit a threshold is typed in: the pack word (packet, box, dozen), else the base word (stick, piece), else "base unit". */
export function entryUnitWord(locale: Locale, units: LeafUnits, inBase: boolean): string {
  if (units.entry && !inBase) return t(locale, UNIT_WORD[units.entry.fieldUnit]);
  const base = units.entry?.baseUnit ?? units.display?.baseUnit;
  return t(locale, base ? UNIT_WORD[base as DisplayUnit] : "disc.unit.base");
}

/** The figures of one condition of a member as the table shows them: whole packs when every figure is a whole number of packs, else base units. */
export function evidenceFigures(leaf: AudienceEvidence["leaves"][number], units: LeafUnits): { months: number[]; total: number; unit: DisplayUnit | null } {
  const ctx = units.display;
  if (ctx && ctx.packFactor > 1 && [...leaf.months, leaf.total].every((v) => v % ctx.packFactor === 0)) {
    return { months: leaf.months.map((v) => v / ctx.packFactor), total: leaf.total / ctx.packFactor, unit: ctx.fieldUnit };
  }
  return { months: [...leaf.months], total: leaf.total, unit: ctx ? (ctx.baseUnit as DisplayUnit) : null };
}
export const figureUnitWord = (locale: Locale, unit: DisplayUnit | null): string => t(locale, unit ? UNIT_WORD[unit] : "disc.unit.base");

// ---------- months ----------

const MONTH = /^(\d{4})-(0[1-9]|1[0-2])-01$/;
/** The `n` complete months before `asOfMonth` (YYYY-MM-01), oldest first, each as YYYY-MM-01. Empty when the month is not a first-of-month date. */
export function windowMonths(asOfMonth: string, n: number): string[] {
  const m = MONTH.exec(asOfMonth);
  if (!m) return [];
  let index = Number(m[1]) * 12 + (Number(m[2]) - 1);
  const out: string[] = [];
  for (let i = 0; i < n; i++) {
    index -= 1;
    out.unshift(`${String(Math.trunc(index / 12)).padStart(4, "0")}-${String((index % 12) + 1).padStart(2, "0")}-01`);
  }
  return out;
}
/** "November 2026" / "নভেম্বর ২০২৬" for a YYYY-MM-01 date; the text itself when it is not one. */
export function monthLabel(locale: Locale, ymd: string, style: "long" | "short" = "long"): string {
  const m = MONTH.exec(ymd);
  if (!m) return ymd;
  return new Intl.DateTimeFormat(locale === "bn" ? "bn-BD-u-nu-beng" : "en-GB", { timeZone: "UTC", month: style, year: "numeric" }).format(new Date(Date.UTC(Number(m[1]), Number(m[2]) - 1, 1)));
}

// ---------- the sentence of a condition ----------

/** The names of a condition's brands or SKUs; an id the lists do not hold shows as #id. */
export function leafNames(leaf: Pick<AudienceLeaf, "measure" | "ids">, refs: AudienceRefs): string[] {
  const list: readonly { id: number; label: string }[] = leaf.measure === "sku_qty" ? refs.skus : refs.brands;
  return leaf.ids.map((id) => list.find((x) => x.id === id)?.label ?? `#${id}`);
}

/** One condition in plain words: "At least 5 packets (100 sticks) of Max Royal 20s in each of the last 3 months". */
export function leafSentence(locale: Locale, leaf: AudienceLeaf, lookback: number, refs: AudienceRefs): string {
  const names = leafNames(leaf, refs);
  const what = names.length > 1 ? t(locale, "aud.rule.what_many", { names: names.join(", ") }) : (names[0] ?? "");
  const qty = qtyText(locale, leaf.threshold, leafUnits(leaf, refs).display);
  const key: MessageKey = leaf.mode === "every_month" ? (lookback === 1 ? "aud.rule.every_month_one" : "aud.rule.every_month") : lookback === 1 ? "aud.rule.total_one" : "aud.rule.total";
  return t(locale, key, { qty, what, n: formatNumber(locale, lookback) });
}

// ---------- the form ----------

export interface AudienceLeafForm {
  measure: AudienceLeaf["measure"];
  ids: number[];
  mode: AudienceLeaf["mode"];
  /** The quantity as typed: packs when the SKUs share a pack size (and `inBase` is false), else base units. */
  threshold: string;
  /** Typed in base units although the SKUs have a pack size: set when a stored figure is not a whole number of packs (never truncated). */
  inBase: boolean;
}
export interface AudienceForm {
  key: string;
  label_en: string;
  label_bn: string;
  lookback: string;
  leaves: AudienceLeafForm[];
  reason: string;
}

export const emptyLeaf = (): AudienceLeafForm => ({ measure: "brand_qty", ids: [], mode: "every_month", threshold: "", inBase: false });
export const emptyAudienceForm = (): AudienceForm => ({ key: "", label_en: "", label_bn: "", lookback: "3", leaves: [emptyLeaf()], reason: "" });

const factorOf = (leaf: AudienceLeafForm, refs: AudienceRefs): number => {
  const entry = leafUnits(leaf, refs).entry;
  return entry && !leaf.inBase ? entry.packFactor : 1;
};
/** The threshold of a form row in base units; null when it is not a positive whole number. */
export const leafThresholdBase = (leaf: AudienceLeafForm, refs: AudienceRefs): number | null => fieldQtyToBase(leaf.threshold, factorOf(leaf, refs));

/** A row whose measure or products changed: the typed quantity keeps its BASE value in the new unit (never silently re-read as another unit).
 *  A quantity that is not valid text is cleared for re-entry; one that is not a whole number of the new packs becomes a base entry. */
export function reunitLeaf(prev: AudienceLeafForm, next: AudienceLeafForm, refs: AudienceRefs): AudienceLeafForm {
  if (!prev.threshold.trim()) return { ...next, inBase: false };
  const base = leafThresholdBase(prev, refs);
  if (base === null) return { ...next, threshold: "", inBase: false };
  const entry = leafUnits(next, refs).entry;
  if (!entry) return { ...next, threshold: String(base), inBase: false };
  const whole = base % entry.packFactor === 0;
  return { ...next, threshold: String(whole ? base / entry.packFactor : base), inBase: !whole };
}

/** The form of a stored version (the next version starts from it): quantities in packs only when exact, an empty reason. */
export function formFromVersion(v: Pick<AudienceVersion, "key" | "label_en" | "label_bn" | "tree" | "lookback_months">, refs: AudienceRefs): AudienceForm {
  return {
    key: v.key,
    label_en: v.label_en,
    label_bn: v.label_bn ?? "",
    lookback: String(v.lookback_months),
    leaves: v.tree.items.map((leaf) => {
      const entry = leafUnits(leaf, refs).entry;
      const whole = !entry || leaf.threshold % entry.packFactor === 0;
      return { measure: leaf.measure, ids: [...leaf.ids], mode: leaf.mode, threshold: String(entry && whole ? leaf.threshold / entry.packFactor : leaf.threshold), inBase: !!entry && !whole };
    }),
    reason: "",
  };
}

export type AudienceErrorCode = "key" | "key_reserved" | "label_en" | "label_bn" | "lookback" | "leaves" | "ids_required" | "ids_many" | "threshold_required" | "threshold_invalid" | "reason_short" | "reason_long";
export interface FieldError { field: string; code: AudienceErrorCode }

/** The rule part of the form (what a preview needs): the tree and the window, or the errors by field (`lookback`, `leaves`, `leaves.<i>.ids`, `leaves.<i>.threshold`). */
export function ruleOfForm(f: Pick<AudienceForm, "lookback" | "leaves">, refs: AudienceRefs, limits: AudienceLimits = DEFAULT_LIMITS): { errors: FieldError[]; body: AudiencePreviewRequest | null } {
  const errors: FieldError[] = [];
  const lookback = /^[0-9]{1,2}$/.test(f.lookback.trim()) ? Number(f.lookback.trim()) : NaN;
  if (!Number.isInteger(lookback) || lookback < 1 || lookback > limits.max_lookback_months) errors.push({ field: "lookback", code: "lookback" });
  if (f.leaves.length < 1 || f.leaves.length > limits.max_leaves) errors.push({ field: "leaves", code: "leaves" });
  const items: AudienceLeaf[] = [];
  f.leaves.forEach((leaf, i) => {
    const ids = [...new Set(leaf.ids)];
    if (ids.length < 1) errors.push({ field: `leaves.${i}.ids`, code: "ids_required" });
    else if (ids.length > limits.max_ids) errors.push({ field: `leaves.${i}.ids`, code: "ids_many" });
    const threshold = leafThresholdBase(leaf, refs);
    if (threshold === null) errors.push({ field: `leaves.${i}.threshold`, code: leaf.threshold.trim() ? "threshold_invalid" : "threshold_required" });
    items.push({ measure: leaf.measure, ids, mode: leaf.mode, threshold: threshold ?? 1 });
  });
  if (errors.length > 0) return { errors, body: null };
  return { errors, body: { tree: { op: "all", items }, lookback_months: lookback } };
}

export type AudienceBody = Omit<AudienceWrite, "request_uuid">;

/** Validates the whole form as the server will and builds the write (without its request_uuid); the server stays the authority. */
export function validateAudienceForm(f: AudienceForm, refs: AudienceRefs, mode: "create" | "version", limits: AudienceLimits = DEFAULT_LIMITS): { errors: FieldError[]; body: AudienceBody | null } {
  const errors: FieldError[] = [];
  if (mode === "create") {
    if (!AUDIENCE_KEY_RE.test(f.key)) errors.push({ field: "key", code: "key" });
    else if ((RESERVED_KEYS as readonly string[]).includes(f.key)) errors.push({ field: "key", code: "key_reserved" });
  }
  const labelEn = f.label_en.trim();
  const labelBn = f.label_bn.trim();
  if (labelEn.length < 1 || labelEn.length > LABEL_MAX) errors.push({ field: "label_en", code: "label_en" });
  if (labelBn.length > LABEL_MAX) errors.push({ field: "label_bn", code: "label_bn" });
  const rule = ruleOfForm(f, refs, limits);
  errors.push(...rule.errors);
  const len = Array.from(f.reason.trim()).length;
  if (len < REASON_MIN) errors.push({ field: "reason", code: "reason_short" });
  else if (len > REASON_MAX) errors.push({ field: "reason", code: "reason_long" });
  if (errors.length > 0 || !rule.body) return { errors, body: null };
  return { errors, body: { label_en: labelEn, label_bn: labelBn === "" ? null : labelBn, tree: rule.body.tree, lookback_months: rule.body.lookback_months, change_reason: f.reason.trim() } };
}

/** True when the write holds exactly the content of the stored version (nothing to publish). */
export function sameContent(body: AudienceBody, v: Pick<AudienceVersion, "label_en" | "label_bn" | "tree" | "lookback_months">): boolean {
  const norm = (x: { label_en: string; label_bn?: string | null | undefined; tree: AudienceTree; lookback_months: number }) =>
    JSON.stringify([x.label_en, x.label_bn ?? null, x.lookback_months, x.tree.items.map((l) => [l.measure, [...l.ids].sort((a, b) => a - b), l.mode, l.threshold])]);
  return norm(body) === norm(v);
}

// ---------- server answers ----------

/** The field codes of the server's refusals that have a sentence of their own (`aud.srv.<code>`); any other shows the generic one. */
export const AUDIENCE_SERVER_CODES = ["mixed_units", "preview_timeout", "too_many_members", "not_found", "required", "audience_not_ready", "one_audience_only"] as const;
type ServerCode = (typeof AUDIENCE_SERVER_CODES)[number];
export function audienceErrorKey(code: string | undefined): `aud.srv.${ServerCode}` | "aud.err.invalid" {
  return (AUDIENCE_SERVER_CODES as readonly string[]).includes(code ?? "") ? (`aud.srv.${code as ServerCode}` as const) : "aud.err.invalid";
}
/** The codes that concern the whole rule, not one field: their sentence is shown in the banner of the form or the preview. */
export const RULE_WIDE_CODES: readonly string[] = ["mixed_units", "preview_timeout", "too_many_members"];

/** The form field a server pointer names: `body.tree.items[1].ids` -> `leaves.1.ids`, `body.lookback_months` -> `lookback`, `body.change_reason` -> `reason`. */
export function audienceField(pointer: string): string {
  const raw = pointer.replace(/^(body[./]|\/)/, "");
  const leaf = /^tree[./]items[./[](\d+)\]?[./]?([a-z_]*)/.exec(raw);
  if (leaf) return leaf[2] === "ids" || leaf[2] === "threshold" ? `leaves.${leaf[1]}.${leaf[2]}` : "leaves";
  const head = raw.split(/[/.[]/)[0] ?? "";
  return ({ tree: "leaves", lookback_months: "lookback", change_reason: "reason" } as Record<string, string>)[head] ?? head;
}

// ---------- the run of a version ----------

export type RunState = "pending" | "complete" | "refused";
/** A version's membership: not computed yet (the job runs every few minutes), computed and frozen, or refused for good. */
export const runState = (v: Pick<AudienceVersion, "run">): RunState => (v.run === null ? "pending" : v.run.status);
/** Only a version whose run is complete can be named by a programme. */
export const attachable = (v: Pick<AudienceVersion, "run">): boolean => v.run?.status === "complete";

export const REFUSAL_CODES = ["mixed_units", "aggregates_not_ready", "too_many_members"] as const;
/** The sentence of a refusal code; null for a code this portal build does not know (the code is shown as it is). */
export function refusalKey(code: string | null | undefined): `aud.refusal.${(typeof REFUSAL_CODES)[number]}` | null {
  return (REFUSAL_CODES as readonly string[]).includes(code ?? "") ? (`aud.refusal.${code as (typeof REFUSAL_CODES)[number]}` as const) : null;
}

// ---------- the audience picker of the programme form ----------

/** One audience version a programme may name (its run is complete), or the one it already names. */
export interface AudienceChoice { id: number; key: string; version: number; label_en: string; label_bn: string | null; member_count: number | null; /** False for a version kept only because the programme already names it (its run is not complete). */ ready: boolean }

export function choiceOf(v: AudienceVersion): AudienceChoice {
  return { id: v.audience_version_id, key: v.key, version: v.version, label_en: v.label_en, label_bn: v.label_bn, member_count: v.run?.status === "complete" ? v.run.member_count : null, ready: attachable(v) };
}
/** "Loyal Max Royal buyers · version 2 · 1,240 outlets". */
export function choiceLabel(locale: Locale, c: AudienceChoice): string {
  const label = locale === "bn" && c.label_bn ? c.label_bn : c.label_en;
  const version = formatNumber(locale, c.version);
  return c.member_count === null ? t(locale, "aud.pick.option_pending", { label, version }) : t(locale, "aud.pick.option", { label, version, count: formatNumber(locale, c.member_count) });
}
