// Discount programmes (portal-discount-web, D-DISC-WEB-01; contract 1.12.0 listOffers .. setOfferStatus). Pure logic, no I/O:
// the role matrix (one place), integer-only money / percent / unit conversion, and the mapping from the form to OfferWrite /
// OfferPatch / OfferStatusChange. Money is integer milli-taka on the wire and never goes through a float: takaToMtk and
// scaledInt parse text exactly, BigInt does the display. Quantities are base units on the wire and are entered and shown in the
// SKU's field unit (units rule 5: packets, boxes of 25, dozens) using OfferSkuUnit.pack_factor.
import type { Role, Schemas } from "@/contract/types";
import { accessOf, type ModuleAccess, type ModuleGrants } from "./modules";
import { digitsOnly, latinDigits, scaledInt, takaToMtk } from "./taka";

export type Offer = Schemas["Offer"];
export type OfferVersion = Schemas["OfferVersion"];
export type OfferWrite = Schemas["OfferWrite"];
export type OfferPatch = Schemas["OfferPatch"];
export type OfferSkuUnit = Schemas["OfferSkuUnit"];
export type OfferTier = Schemas["OfferTier"];
export type OfferComboItem = Schemas["OfferComboItem"];
export type OfferStatus = Schemas["OfferStatus"];
export type OfferType = Offer["offer_type"];

/** ROLE MATRIX (one place). v1 gate, brief section 4 item 1: SUPERADMIN, and ADMIN with a `discounts` grant. NATIONAL, BRAND, WM, DMO and
 *  TSO may read within their scope on the server (contract 1.12.0) but are not listed in the portal yet: owner question Q9. To open
 *  the read view to them later, add the roles to OFFER_READ_ROLES and an ADMIN_PATH_ROLES entry for /admin/discounts (roles.ts). */
export const OFFER_READ_ROLES = ["SUPERADMIN", "ADMIN"] as const satisfies readonly Role[];

export function offerAccess(role: Role | undefined, grants: ModuleGrants | null): ModuleAccess {
  if (role === "SUPERADMIN") return "w";
  if (role === "ADMIN") return accessOf(grants, "discounts");
  return "none";
}
export const canReadOffers = (role: Role | undefined, grants: ModuleGrants | null): boolean => offerAccess(role, grants) !== "none";
export const canWriteOffers = (role: Role | undefined, grants: ModuleGrants | null): boolean => offerAccess(role, grants) === "w";
/** draft -> active is SUPERADMIN only (as for prices, setOfferStatus); active -> inactive needs the write grant (Q3 default). */
export const canActivateOffer = (role: Role | undefined): boolean => role === "SUPERADMIN";

/** Types the v1 form offers: price-off per unit, percentage, quantity-based. `drp_slide` is refused 400 by the API in this release;
 *  bundle has no schema type (Q1). A row of another type read from the API still displays. */
export const OFFER_TYPES = ["amount_per_unit", "pct_discount", "free_qty"] as const satisfies readonly OfferType[];
export const OFFER_STATUSES = ["draft", "active", "inactive"] as const satisfies readonly OfferStatus[];
export const STACKING = ["exclusive", "stackable"] as const;
export const LEVELS = ["line", "memo"] as const;
export const PRODUCT_LEVELS = ["category", "brand", "variant", "sku"] as const;
/** Scope node types the form offers: `channel` is refused 400 in this release; `sub_channel` is the shop's grade or class (Astha Gold, RCC). Empty = everywhere. */
export const SCOPE_NODE_TYPES = ["wing", "division", "territory", "zone", "route", "sub_channel"] as const;

export const REASON_MIN = 10;
export const REASON_MAX = 500;
export const CODE_PATTERN = /^[A-Za-z0-9][A-Za-z0-9_-]{0,39}$/;
const DATE = /^\d{4}-\d{2}-\d{2}$/;

// ---------- integers only: percent, taka, quantity ----------

/** Basis points as percent text with two decimals, from integers (1250 -> "12.50"). */
export function bpText(bp: number): string {
  return `${Math.trunc(bp / 100)}.${String(bp % 100).padStart(2, "0")}`;
}
/** Percent text ("12.5", "12,50" is not a number) to basis points (1 to 10000), exact; null when invalid. */
export function percentToBp(text: string): number | null {
  const v = scaledInt(text.trim(), 100);
  return v !== null && v >= 1 && v <= 10_000 ? v : null;
}
const BN_DIGITS = "০১২৩৪৫৬৭৮৯";
/** Digits of already-formatted Latin text in the UI language. */
export const localDigits = (locale: "bn" | "en", s: string): string => (locale === "bn" ? s.replace(/\d/g, (d) => BN_DIGITS[Number(d)]!) : s);
export const formatBp = (locale: "bn" | "en", bp: number): string => `${localDigits(locale, bpText(bp))}%`;

/** Milli-taka to taka text with exactly the digits needed (1500 -> "1.5", 2000 -> "2"); BigInt, nothing rounded. */
export function mtkText(mtk: number | bigint): string {
  const n = BigInt(mtk);
  const neg = n < 0n;
  const a = neg ? -n : n;
  const whole = a / 1000n;
  const frac = (a % 1000n).toString().padStart(3, "0").replace(/0+$/, "");
  return `${neg ? "-" : ""}${whole}${frac ? `.${frac}` : ""}`;
}

/** The WORD the field apps and the portal show for a counting unit (units rule 5, docs/34 s4.2): packet for cigarettes and bidi (sticks),
 *  box for lighters (pieces, a box of 25), dozen for matches. The contract (1.12.1) sends the one `QtyUnit` word `pack` for both
 *  packet and box; the label is derived from the base unit as the Android UnitWords do. */
export type DisplayUnit = "packet" | "box" | "dozen" | "piece" | "stick";
/** An OfferSkuUnit, plus the SKU category when the caller has it (the admin SKU list carries `category_code`; the offer wire does not). */
export type SkuUnit = OfferSkuUnit & { category_code?: string };
const CATEGORY_WORD: Record<string, DisplayUnit> = { cigarette: "packet", bidi: "packet", lighter: "box", match: "dozen" };
/** The word for a unit: keyed on the category when the wire carries it (the category decides packet / box / dozen), else on the base unit
 *  (a stick base is a packet, a piece base is a box), which is safe because the admin API enforces the category's base unit. */
export function displayUnit(u: Pick<SkuUnit, "field_unit" | "base_unit" | "category_code">): DisplayUnit {
  const byCategory = u.category_code ? CATEGORY_WORD[u.category_code] : undefined;
  if (byCategory && u.field_unit !== "piece" && u.field_unit !== "stick") return byCategory;
  if (u.field_unit === "pack") return u.base_unit === "piece" ? "box" : "packet";
  return u.field_unit;
}
export interface UnitCtx {
  packFactor: number;
  /** Display word (packet, box, dozen, piece, stick), derived from the server's `field_unit` and `base_unit`. */
  fieldUnit: DisplayUnit;
  baseUnit: OfferSkuUnit["base_unit"];
}
/** The field unit of a set of SKUs, when they all count the same way; null for none or a mix (then quantities are base units). */
export function unitCtx(units: readonly SkuUnit[]): UnitCtx | null {
  const first = units[0];
  if (!first) return null;
  const same = units.every((u) => u.pack_factor === first.pack_factor && displayUnit(u) === displayUnit(first) && u.base_unit === first.base_unit);
  return same ? { packFactor: first.pack_factor, fieldUnit: displayUnit(first), baseUnit: first.base_unit } : null;
}

/** Field quantity text ("3", "৩") to base units: packs times pack_factor. Null when not a positive whole number or unsafe. */
export function fieldQtyToBase(text: string, pack: number): number | null {
  const d = digitsOnly(text);
  if (!d || d !== latinDigits(text).trim()) return null;
  const v = Number(d) * pack;
  return Number(d) >= 1 && Number.isSafeInteger(v) ? v : null;
}
/** Base quantity split into whole packs and a remainder in base units (65 with pack 20 -> 3 packs + 5). */
export const splitBase = (base: number, pack: number): { packs: number; rest: number } => ({ packs: Math.trunc(base / pack), rest: base % pack });

/** Milli-taka per base unit shown per field unit (integer multiply). */
export const perBaseToPerField = (mtkPerBase: number, pack: number): number => mtkPerBase * pack;
/** Taka text per FIELD unit to milli-taka per BASE unit; null when the amount does not divide exactly (nothing is rounded). */
export function perFieldTakaToPerBase(text: string, pack: number): number | null {
  const mtk = takaToMtk(text);
  if (mtk === null || mtk < 1 || mtk % pack !== 0) return null;
  return mtk / pack;
}

// ---------- the form ----------

export interface OfferForm {
  code: string;
  group_code: string;
  title_en: string;
  title_bn: string;
  offer_type: OfferType;
  level: "line" | "memo";
  stacking: "exclusive" | "stackable" | "additive";
  valid_from: string;
  valid_to: string;
  /** pct_discount: percent text. */
  percent: string;
  /** amount_per_unit: taka text per field unit when the SKUs share one, else per base unit. */
  perUnit: string;
  /** free_qty: bought quantity, in field units when known, else base units. */
  threshold: string;
  rewardSku: string;
  /** Memo-level (Entire Memo, contract 1.36.0): the qualifying memo value in taka text that triggers the offer; empty = none. The quantity threshold is `threshold`. */
  memoMin: string;
  /** free_qty (contract 1.36.0, D-PROMO-MECH-01): the reward SKU is a DIFFERENT product from the bought one (buy A, get B free); false = the same-SKU rule. */
  crossSku: boolean;
  /** Free quantity of the reward SKU, field units when its unit is known, else base. */
  rewardQty: string;
  /** Quantity tiers (contract 1.32.0, D-PROMO-SLAB-01); empty = a flat offer. Each row is where a tier STARTS (`from`, field units when known) and its benefit
   *  (`benefit`: percent text, taka per field unit, or free quantity, by the offer type). A tier ends where the next one starts, and the last is open-ended, so the
   *  form cannot overlap or leave a gap: `to_qty_base` is derived on save, never typed. */
  tiers: { from: string; benefit: string }[];
  qualifying: { product_level: (typeof PRODUCT_LEVELS)[number]; product_id: number }[];
  scope: { node_type: (typeof SCOPE_NODE_TYPES)[number] | string; node_id: number }[];
  /** Outlet audience (contract 1.57.0): the `audience_version_id` the offer is limited to, as text; empty = no audience. It travels as the scope node
   *  `{node_type: "audience", node_id}` (one at most) and is kept out of `scope`, which holds the geography only. */
  audience: string;
  /** A quantity field entered in BASE units although the SKU has a pack size: set when an existing value is not a whole number of packs
   *  (65 sticks on a pack of 20), so it is never truncated to a field unit (no rounding on a conversion that feeds a write). */
  inBase: { threshold: boolean; reward: boolean; /** The tiers' starting quantities are entered in base units (one of them is not a whole number of packs). */ tiers?: boolean };
  /** Combo (contract 1.38.0, D-PROMO-COMBO-01), memo level only: true = the condition is the list `combo` (every item bought together in one memo) instead of a memo quantity or value. */
  comboMode: boolean;
  /** The combo items: the SKU and its quantity in that SKU's field unit when known (`inBase` = entered in base units because the stored figure is not a whole number of packs). */
  combo: { sku: string; qty: string; inBase?: boolean }[];
  /** Combo: true = the benefit applies once per complete set (at most `maxSets`), false = once. */
  perSet: boolean;
  maxSets: string;
  reason: string;
}

export const emptyForm = (): OfferForm => ({ code: "", group_code: "", title_en: "", title_bn: "", offer_type: "amount_per_unit", level: "line", stacking: "exclusive", valid_from: "", valid_to: "", percent: "", perUnit: "", threshold: "", rewardSku: "", crossSku: false, memoMin: "", rewardQty: "", tiers: [], qualifying: [], scope: [], audience: "", inBase: { threshold: false, reward: false }, comboMode: false, combo: [], perSet: false, maxSets: "", reason: "" });

/** Base units per entered unit of a field: the pack factor, or 1 when the unit is unknown or the field is entered in base units. */
export const effFactor = (ctx: UnitCtx | null, forcedBase: boolean): number => (ctx && !forcedBase ? ctx.packFactor : 1);

/** THE unit context, one source for opening and saving: derived only from the SKU units the client list proves (qualifying products
 *  all SKUs of one pack size; the reward SKU). Anything else is base units. */
export function deriveUnits(f: Pick<OfferForm, "qualifying" | "rewardSku"> & Partial<Pick<OfferForm, "combo">>, unitOf: (skuId: number) => OfferSkuUnit | undefined): FormUnits {
  let qualifying: UnitCtx | null = null;
  if (f.qualifying.length > 0 && f.qualifying.every((q) => q.product_level === "sku")) {
    const us = f.qualifying.map((q) => unitOf(q.product_id));
    qualifying = us.every((u): u is OfferSkuUnit => u !== undefined) ? unitCtx(us) : null;
  }
  const r = unitOf(Number(f.rewardSku));
  const combo = (f.combo ?? []).map((row) => { const u = row.sku ? unitOf(Number(row.sku)) : undefined; return u ? unitCtx([u]) : null; });
  return { qualifying, reward: r ? unitCtx([r]) : null, ...(combo.length > 0 ? { combo } : {}) };
}

export interface FormUnits {
  /** Unit of the qualifying SKUs (threshold, per-unit amount); null = base units. */
  qualifying: UnitCtx | null;
  /** Unit of the reward SKU; null = base units. */
  reward: UnitCtx | null;
  /** Combo (1.38.0): the unit of each combo row's SKU, in row order; null = base units. Absent = no combo rows. */
  combo?: (UnitCtx | null)[];
}

export type FieldErrorCode = "required" | "memo_type" | "invalid" | "pattern" | "too_long" | "range" | "not_exact" | "reason_short" | "reason_long" | "tier_order" | "combo_items" | "combo_dup" | "max_sets";
export interface FieldError { field: string; code: FieldErrorCode }

const len = (s: string): number => Array.from(s.trim()).length;
const isoDay = (s: string): boolean => DATE.test(s) && !Number.isNaN(Date.parse(`${s}T00:00:00Z`)) && new Date(`${s}T00:00:00Z`).toISOString().startsWith(s);

/** Shared checks of a create and an edit (same rules as the V0003 CHECKs and the contract). */
export function validateForm(f: OfferForm, units: FormUnits, mode: "create" | "edit"): { errors: FieldError[]; body: OfferWrite | null } {
  const errors: FieldError[] = [];
  const err = (field: string, code: FieldErrorCode) => errors.push({ field, code });
  const code = f.code.trim();
  if (mode === "create") {
    if (!code) err("code", "required");
    else if (!CODE_PATTERN.test(code)) err("code", "pattern");
  }
  const group = (f.group_code.trim() || code).trim();
  if (group.length > 40) err("group_code", "too_long");
  if (!f.title_en.trim()) err("title_en", "required");
  else if (len(f.title_en) > 200) err("title_en", "too_long");
  if (len(f.title_bn) > 200) err("title_bn", "too_long");
  if (!isoDay(f.valid_from)) err("valid_from", f.valid_from ? "invalid" : "required");
  if (!isoDay(f.valid_to)) err("valid_to", f.valid_to ? "invalid" : "required");
  else if (isoDay(f.valid_from) && f.valid_to < f.valid_from) err("valid_to", "range");
  const r = len(f.reason);
  if (r < REASON_MIN) err("reason", "reason_short");
  else if (r > REASON_MAX) err("reason", "reason_long");

  let discount_bp: number | null = null;
  let discount_mtk_per_unit: number | null = null;
  let threshold_qty_base: number | null = null;
  let reward_sku_id: number | null = null;
  let reward_qty_base: number | null = null;
  const memo = f.level === "memo";
  /** Combo (1.38.0): a memo-level offer whose condition is a list of items bought together; no threshold, no memo value, no qualifying products. */
  const comboOffer = memo && f.comboMode;
  let combo: OfferComboItem[] = [];
  let per_set = false;
  let max_sets: number | null = null;
  let min_memo_value_mtk: number | null = null;
  const tiered = f.tiers.length > 0 && f.offer_type !== "drp_slide" && !memo;
  let tiers: OfferTier[] = [];
  if (tiered) tiers = tiersToWire(f, units, err);
  if (f.offer_type === "pct_discount") {
    if (!tiered) {
      discount_bp = percentToBp(f.percent);
      if (discount_bp === null) err("percent", f.percent.trim() ? "range" : "required");
    }
  } else if (f.offer_type === "amount_per_unit") {
    if (tiered) { /* the tiers carry the amounts */ } else if (!f.perUnit.trim()) err("perUnit", "required");
    else if (memo) {
      // Entire Memo: the amount is the WHOLE amount off the memo (never per unit)
      discount_mtk_per_unit = takaToMtk(f.perUnit);
      if (discount_mtk_per_unit === null || discount_mtk_per_unit < 1) { discount_mtk_per_unit = null; err("perUnit", "invalid"); }
    } else {
      discount_mtk_per_unit = units.qualifying ? perFieldTakaToPerBase(f.perUnit, units.qualifying.packFactor) : takaToMtk(f.perUnit); // per-unit amounts are never "forced base": a price per packet divides exactly or is refused
      if (discount_mtk_per_unit === null || discount_mtk_per_unit < 1) {
        discount_mtk_per_unit = null;
        err("perUnit", units.qualifying && takaToMtk(f.perUnit) !== null ? "not_exact" : "invalid");
      }
    }
  } else if (f.offer_type === "free_qty") {
    if (comboOffer) { /* a combo has no bought block: the complete set is the condition */ } else if (!f.threshold.trim()) err("threshold", "required");
    else {
      threshold_qty_base = fieldQtyToBase(f.threshold, effFactor(units.qualifying, f.inBase.threshold));
      if (threshold_qty_base === null) err("threshold", "invalid");
    }
    const sku = Number(f.rewardSku);
    if (!f.rewardSku) err("rewardSku", "required");
    else if (!Number.isInteger(sku) || sku < 1) err("rewardSku", "invalid");
    else reward_sku_id = sku;
    if (tiered) { /* the tiers carry the free quantities; the bought quantity above is the block they repeat on */ } else if (!f.rewardQty.trim()) err("rewardQty", "required");
    else {
      reward_qty_base = fieldQtyToBase(f.rewardQty, effFactor(units.reward, f.inBase.reward));
      if (reward_qty_base === null) err("rewardQty", "invalid");
    }
  }
  if (memo) {
    // Entire Memo: a percent or an amount off the memo once the memo quantity and/or value is met (the server judges the same rules)
    if ((f.offer_type === "free_qty" && !comboOffer) || f.offer_type === "drp_slide") err("level", "memo_type");
    else if (comboOffer) {
      combo = comboToWire(f, units, err);
      if (f.perSet) {
        per_set = true;
        const n = /^\d+$/.test(f.maxSets.trim()) ? Number(f.maxSets.trim()) : NaN;
        if (!f.maxSets.trim()) err("maxSets", "required");
        else if (!Number.isInteger(n) || n < 1 || n > 1000) err("maxSets", "max_sets");
        else max_sets = n;
      }
    } else {
      if (f.threshold.trim()) {
        threshold_qty_base = fieldQtyToBase(f.threshold, effFactor(units.qualifying, f.inBase.threshold));
        if (threshold_qty_base === null) err("threshold", "invalid");
      }
      if (f.memoMin.trim()) {
        min_memo_value_mtk = takaToMtk(f.memoMin);
        if (min_memo_value_mtk === null || min_memo_value_mtk < 1) { min_memo_value_mtk = null; err("memoMin", "invalid"); }
      }
      if (!f.threshold.trim() && !f.memoMin.trim()) err("threshold", "required");
    }
  }
  if (f.qualifying.length > 100) err("qualifying", "range");
  if (f.scope.length > 200) err("scope", "range");
  const audienceId = f.audience.trim() ? Number(f.audience.trim()) : null;
  if (audienceId !== null && (!Number.isSafeInteger(audienceId) || audienceId < 1)) err("audience", "invalid");
  if (errors.length > 0) return { errors, body: null };
  const body: OfferWrite = {
    code,
    group_code: group,
    offer_type: f.offer_type,
    level: f.level,
    title_en: f.title_en.trim(),
    title_bn: f.title_bn.trim() ? f.title_bn.trim() : null,
    valid_from: f.valid_from,
    valid_to: f.valid_to,
    threshold_qty_base,
    discount_bp,
    discount_mtk_per_unit,
    reward_sku_id,
    reward_qty_base,
    qualifying: comboOffer ? [] : f.qualifying.map((q) => ({ product_level: q.product_level, product_id: q.product_id })),
    scope: [
      ...f.scope.filter((s) => s.node_type !== "audience").map((s) => ({ node_type: s.node_type as OfferWrite["scope"][number]["node_type"], node_id: s.node_id })),
      ...(audienceId !== null ? [{ node_type: "audience" as const, node_id: audienceId }] : []), // the audience node is always last, as ruleOf keeps it
    ],
    stacking: f.stacking,
    change_reason: f.reason.trim(),
    ...(tiers.length > 0 ? { tiers } : {}),
    ...(f.offer_type === "free_qty" && f.crossSku ? { cross_sku: true } : {}),
    ...(min_memo_value_mtk !== null ? { min_memo_value_mtk } : {}),
    ...(combo.length > 0 ? { combo } : {}),
    ...(per_set ? { per_set: true, max_sets } : {}),
  };
  return { errors, body };
}

/** The combo rows as the wire `combo`: each quantity in base units of its own SKU (its field unit when known), ordered by SKU id as the server keeps them. At least two different SKUs
 *  are asked for here; everything else (pack multiples, the type's rules) the server judges again. Errors are on `combo` and `combo.<i>.sku` / `combo.<i>.qty`. */
function comboToWire(f: OfferForm, units: FormUnits, err: (field: string, code: FieldErrorCode) => void): OfferComboItem[] {
  const out: OfferComboItem[] = [];
  const seen = new Set<number>();
  f.combo.forEach((row, i) => {
    const sku = Number(row.sku);
    if (!row.sku || !Number.isInteger(sku) || sku < 1) { err(`combo.${i}.sku`, "required"); return; }
    if (seen.has(sku)) err(`combo.${i}.sku`, "combo_dup");
    seen.add(sku);
    const qty = fieldQtyToBase(row.qty, effFactor(units.combo?.[i] ?? null, row.inBase ?? false));
    if (qty === null) { err(`combo.${i}.qty`, row.qty.trim() ? "invalid" : "required"); return; }
    out.push({ sku_id: sku, qty_base: qty });
  });
  if (f.combo.length < 2) err("combo", "combo_items");
  return out.sort((a, b) => a.sku_id - b.sku_id);
}

/** The tier rows as the wire `tiers`: starting quantities in base units, each tier ending one before the next starts, the last open-ended; the benefit of the offer's type.
 *  Rows that are not valid numbers, or that do not start strictly above the row before, are reported on `tiers.<i>.from` / `tiers.<i>.benefit` (the server judges the rest). */
function tiersToWire(f: OfferForm, units: FormUnits, err: (field: string, code: FieldErrorCode) => void): OfferTier[] {
  const factor = effFactor(units.qualifying, f.inBase.tiers ?? false);
  const rewardFactor = effFactor(units.reward, f.inBase.reward);
  const rows = f.tiers.map((row, i) => {
    const from = fieldQtyToBase(row.from, factor);
    if (from === null) err(`tiers.${i}.from`, row.from.trim() ? "invalid" : "required");
    let benefit: Pick<OfferTier, "discount_bp" | "discount_mtk_per_unit" | "reward_qty_base"> | null = null;
    if (f.offer_type === "pct_discount") {
      const bp = percentToBp(row.benefit);
      benefit = bp === null ? null : { discount_bp: bp };
    } else if (f.offer_type === "amount_per_unit") {
      const m = units.qualifying ? perFieldTakaToPerBase(row.benefit, units.qualifying.packFactor) : takaToMtk(row.benefit);
      benefit = m === null || m < 1 ? null : { discount_mtk_per_unit: m };
    } else {
      const q = fieldQtyToBase(row.benefit, rewardFactor);
      benefit = q === null ? null : { reward_qty_base: q };
    }
    if (benefit === null) err(`tiers.${i}.benefit`, row.benefit.trim() ? (f.offer_type === "amount_per_unit" && units.qualifying && takaToMtk(row.benefit) !== null ? "not_exact" : "invalid") : "required");
    return { from, benefit };
  });
  rows.forEach((r, i) => {
    const prev = rows[i - 1]?.from;
    if (r.from !== null && prev != null && r.from <= prev) err(`tiers.${i}.from`, "tier_order");
  });
  return rows.map((r, i) => {
    const next = rows[i + 1]?.from;
    return { from_qty_base: r.from ?? 0, to_qty_base: next == null ? null : next - 1, ...(r.benefit ?? {}) } as OfferTier;
  });
}

/** One tier of the server as the wire members of the one benefit it carries (a stored tier is compared to an edited one member for member). */
const normTier = (t: OfferTier): OfferTier => ({
  from_qty_base: t.from_qty_base, to_qty_base: t.to_qty_base ?? null,
  ...(t.discount_bp != null ? { discount_bp: t.discount_bp } : {}), ...(t.discount_mtk_per_unit != null ? { discount_mtk_per_unit: t.discount_mtk_per_unit } : {}), ...(t.reward_qty_base != null ? { reward_qty_base: t.reward_qty_base } : {}),
});

export const RULE_MEMBERS = ["offer_type", "level", "title_en", "title_bn", "valid_from", "valid_to", "threshold_qty_base", "discount_bp", "discount_mtk_per_unit", "reward_sku_id", "reward_qty_base", "qualifying", "scope", "stacking", "tiers", "cross_sku", "min_memo_value_mtk", "combo", "per_set", "max_sets"] as const;
export type RuleSnapshot = Pick<OfferWrite, (typeof RULE_MEMBERS)[number]>;

/** The rule of an offer exactly as the server holds it (base units, milli-taka, basis points): the reference an edit is diffed against. */
export function ruleOf(o: Offer | OfferVersion): RuleSnapshot {
  return {
    offer_type: o.offer_type, level: o.level, title_en: o.title_en.trim(), title_bn: o.title_bn?.trim() ? o.title_bn.trim() : null, valid_from: o.valid_from, valid_to: o.valid_to,
    threshold_qty_base: o.threshold_qty_base ?? null, discount_bp: o.discount_bp ?? null, discount_mtk_per_unit: o.discount_mtk_per_unit ?? null,
    reward_sku_id: o.reward_sku_id ?? null, reward_qty_base: o.reward_qty_base ?? null,
    qualifying: o.qualifying.map((q) => ({ product_level: q.product_level, product_id: q.product_id })), scope: [...o.scope.filter((x) => x.node_type !== "audience"), ...o.scope.filter((x) => x.node_type === "audience")].map((x) => ({ node_type: x.node_type, node_id: x.node_id })), stacking: o.stacking, // geography first, the audience node last (as validateForm builds it)
    ...(o.tiers && o.tiers.length > 0 ? { tiers: o.tiers.map(normTier) } : {}),
    ...(o.cross_sku ? { cross_sku: true } : {}),
    ...(o.min_memo_value_mtk != null ? { min_memo_value_mtk: o.min_memo_value_mtk } : {}),
    ...(o.combo && o.combo.length > 0 ? { combo: [...o.combo].sort((a, b) => a.sku_id - b.sku_id).map((c) => ({ sku_id: c.sku_id, qty_base: c.qty_base })) } : {}),
    ...(o.per_set ? { per_set: true } : {}),
    ...(o.max_sets != null ? { max_sets: o.max_sets } : {}),
  };
}

/** The rule members only one offer type edits (the form fills just the current type's). Others may legally hold a stored value
 *  (a percentage offer that also carries a threshold): an edit that keeps the type must leave them exactly as stored. */
const TYPE_MEMBERS: Record<OfferType, readonly (typeof RULE_MEMBERS)[number][]> = {
  pct_discount: ["discount_bp", "tiers"],
  amount_per_unit: ["discount_mtk_per_unit", "tiers"],
  free_qty: ["threshold_qty_base", "reward_sku_id", "reward_qty_base", "tiers", "cross_sku"],
  drp_slide: [],
  ladder: [], // contract 1.59.0: a ladder keeps its whole rule in `rule`, none of the typed members
};
const ALL_TYPE_MEMBERS = new Set<string>(Object.values(TYPE_MEMBERS).flat());

/** OfferPatch of an edit: ONLY the members the user changed (an unchanged quantity or amount is never re-sent through a conversion),
 *  plus the reason and request_uuid. Members of another offer type are left alone unless the type itself changed. Null when nothing changed. */
export function diffPatch(original: RuleSnapshot, body: OfferWrite, requestUuid: string): OfferPatch | null {
  const typeChanged = body.offer_type !== original.offer_type;
  const mine = new Set<string>(TYPE_MEMBERS[body.offer_type]);
  if (body.level === "memo") mine.add("threshold_qty_base"); // the memo quantity threshold of a percent or amount offer (Entire Memo)
  const changed: Record<string, unknown> = {};
  for (const k of RULE_MEMBERS) {
    if (!typeChanged && ALL_TYPE_MEMBERS.has(k) && !mine.has(k)) continue;
    // `cross_sku` and `per_set` are boolean members (never null): an edit that turns one off sends false
    if (JSON.stringify(body[k] ?? null) !== JSON.stringify(original[k] ?? null)) changed[k] = body[k] ?? (k === "cross_sku" || k === "per_set" ? false : null);
  }
  if (Object.keys(changed).length === 0) return null;
  return { request_uuid: requestUuid, ...changed, change_reason: body.change_reason } as OfferPatch;
}

/** The form for an existing offer (edit): quantities and per-unit amounts in the field unit ONLY when exact; a quantity that is not a
 *  whole number of packs opens in base units (never truncated). `unitOf` is the same lookup the form uses on save. */
export function formFromOffer(o: Offer | OfferVersion, unitOf: (skuId: number) => OfferSkuUnit | undefined, code = "", group = ""): OfferForm {
  const seed: OfferForm = { ...emptyForm(), qualifying: o.qualifying.map((x) => ({ product_level: x.product_level, product_id: x.product_id })), rewardSku: o.reward_sku_id == null ? "" : String(o.reward_sku_id) };
  const units = deriveUnits(seed, unitOf);
  const q = units.qualifying;
  const r = units.reward;
  const qty = (base: number | null | undefined, ctx: UnitCtx | null): { text: string; forced: boolean } => {
    if (base == null) return { text: "", forced: false };
    if (ctx && base % ctx.packFactor !== 0) return { text: String(base), forced: true };
    return { text: String(ctx ? base / ctx.packFactor : base), forced: false };
  };
  const th = qty(o.threshold_qty_base, q);
  const rw = qty(o.reward_qty_base, r);
  // the tiers: starting quantities in the qualifying unit when EVERY one is a whole number of packs, else all in base units (never truncated)
  // combo rows: each quantity in the unit of its own SKU when it is a whole number of packs, else in base units (never truncated)
  const comboRows = [...(o.combo ?? [])].sort((a, b) => a.sku_id - b.sku_id).map((c) => {
    const u = unitOf(c.sku_id);
    const x = qty(c.qty_base, u ? unitCtx([u]) : null);
    return { sku: String(c.sku_id), qty: x.text, ...(x.forced ? { inBase: true } : {}) };
  });
  const tierList = o.tiers ?? [];
  const tierBase = !!q && tierList.some((t) => t.from_qty_base % q.packFactor !== 0);
  const tierRows = tierList.map((t) => ({
    from: String(q && !tierBase ? t.from_qty_base / q.packFactor : t.from_qty_base),
    benefit: t.discount_bp != null ? bpText(t.discount_bp)
      : t.discount_mtk_per_unit != null ? mtkText(q ? perBaseToPerField(t.discount_mtk_per_unit, q.packFactor) : t.discount_mtk_per_unit)
      : t.reward_qty_base != null ? qty(t.reward_qty_base, r).text : "",
  }));
  return {
    ...seed,
    code: "code" in o ? o.code : code,
    group_code: "group_code" in o ? o.group_code : group,
    title_en: o.title_en,
    title_bn: o.title_bn ?? "",
    offer_type: o.offer_type,
    level: o.level,
    stacking: o.stacking,
    valid_from: o.valid_from,
    valid_to: o.valid_to,
    percent: o.discount_bp == null ? "" : bpText(o.discount_bp),
    // Entire Memo: the stored amount is the WHOLE amount off the memo, never per unit, so it is shown as is (no pack scaling)
    perUnit: o.discount_mtk_per_unit == null ? "" : mtkText(q && o.level !== "memo" ? perBaseToPerField(o.discount_mtk_per_unit, q.packFactor) : o.discount_mtk_per_unit),
    threshold: th.text,
    rewardSku: seed.rewardSku,
    crossSku: o.cross_sku === true,
    memoMin: o.min_memo_value_mtk != null ? mtkText(o.min_memo_value_mtk) : "",
    comboMode: comboRows.length > 0,
    combo: comboRows,
    perSet: o.per_set === true,
    maxSets: o.max_sets != null ? String(o.max_sets) : "",
    rewardQty: rw.text,
    tiers: tierRows,
    scope: o.scope.filter((x) => x.node_type !== "audience").map((x) => ({ node_type: x.node_type, node_id: x.node_id })),
    audience: String(o.scope.find((x) => x.node_type === "audience")?.node_id ?? ""),
    inBase: { threshold: th.forced, reward: rw.forced, tiers: tierBase },
    reason: "",
  };
}

/** The unit context changed (a SKU of another pack size was added, the reward SKU changed): re-express every typed amount and
 *  quantity so it keeps the same BASE value, instead of silently reading "2 per packet" as 2 per stick. A value that is not valid
 *  text is left as typed; a quantity that no longer divides becomes a base entry. */
export function reunit(next: OfferForm, prev: OfferForm, before: FormUnits, after: FormUnits): OfferForm {
  const out: OfferForm = { ...next, inBase: { ...next.inBase } };
  const same = (a: UnitCtx | null, b: UnitCtx | null) => a?.packFactor === b?.packFactor && a?.fieldUnit === b?.fieldUnit && a?.baseUnit === b?.baseUnit;
  if (!same(before.qualifying, after.qualifying)) {
    if (prev.perUnit.trim() && next.level !== "memo" && prev.level !== "memo") { // a memo amount is a whole amount: a pack-size change never rescales it
      const perBase = before.qualifying ? perFieldTakaToPerBase(prev.perUnit, before.qualifying.packFactor) : takaToMtk(prev.perUnit);
      out.perUnit = perBase !== null ? mtkText(after.qualifying ? perBaseToPerField(perBase, after.qualifying.packFactor) : perBase) : ""; // invalid in the old unit: cleared for re-entry, never reinterpreted
    }
    if (prev.threshold.trim()) {
      const base = fieldQtyToBase(prev.threshold, effFactor(before.qualifying, prev.inBase.threshold));
      if (base !== null) {
        const ok = !!after.qualifying && base % after.qualifying.packFactor === 0;
        out.threshold = String(ok ? base / after.qualifying!.packFactor : base);
        out.inBase.threshold = !!after.qualifying && !ok;
      } else {
        out.threshold = "";
        out.inBase.threshold = false;
      }
    }
  }
  // the tier rows: starting quantities (and per-unit amounts) follow the qualifying unit, free quantities the reward unit; each keeps its BASE value
  if (prev.tiers.length > 0 && !same(before.qualifying, after.qualifying)) {
    const bases = prev.tiers.map((r) => fieldQtyToBase(r.from, effFactor(before.qualifying, prev.inBase.tiers ?? false)));
    const ok = !!after.qualifying && bases.every((b) => b !== null && b % after.qualifying!.packFactor === 0);
    out.tiers = prev.tiers.map((r, i) => {
      const b = bases[i] ?? null;
      let benefit = r.benefit;
      if (prev.offer_type === "amount_per_unit" && r.benefit.trim()) {
        const perBase = before.qualifying ? perFieldTakaToPerBase(r.benefit, before.qualifying.packFactor) : takaToMtk(r.benefit);
        benefit = perBase !== null ? mtkText(after.qualifying ? perBaseToPerField(perBase, after.qualifying.packFactor) : perBase) : "";
      }
      return { from: b === null ? "" : String(ok ? b / after.qualifying!.packFactor : b), benefit };
    });
    out.inBase.tiers = !!after.qualifying && !ok;
  }
  if (prev.tiers.length > 0 && prev.offer_type === "free_qty" && !same(before.reward, after.reward)) {
    const bases = out.tiers.map((r) => fieldQtyToBase(r.benefit, effFactor(before.reward, prev.inBase.reward)));
    const ok = !!after.reward && bases.every((b) => b !== null && b % after.reward!.packFactor === 0);
    out.tiers = out.tiers.map((r, i) => {
      const b = bases[i] ?? null;
      return { ...r, benefit: b === null ? "" : String(ok ? b / after.reward!.packFactor : b) };
    });
    out.inBase.reward = !!after.reward && !ok;
  }
  if (!same(before.reward, after.reward) && prev.rewardQty.trim()) {
    const base = fieldQtyToBase(prev.rewardQty, effFactor(before.reward, prev.inBase.reward));
    if (base !== null) {
      const ok = !!after.reward && base % after.reward.packFactor === 0;
      out.rewardQty = String(ok ? base / after.reward!.packFactor : base);
      out.inBase.reward = !!after.reward && !ok;
    } else {
      out.rewardQty = "";
      out.inBase.reward = false;
    }
  }
  return out;
}

/** request_uuid per submission: the same body keeps the uuid across a retry, a changed body gets a new one. */
export function nextAttempt(prev: { key: string; uuid: string } | null, key: string, make: () => string = newRequestUuid): { key: string; uuid: string } {
  return prev?.key === key ? prev : { key, uuid: make() };
}

/** The request needs `activate` rules (valid_to not in the past, Asia/Dhaka date) answered on the client so the button says why. */
export const activationBlocked = (validTo: string, today: string): boolean => validTo < today;

/** A fresh request_uuid per submission, kept by the caller until the submission succeeds so a retry re-sends the same one. */
export const newRequestUuid = (): string => crypto.randomUUID();

/** The status moves the buttons may offer (the server decides): draft -> active, active -> inactive. */
export function nextStatuses(status: OfferStatus, role: Role | undefined, grants: ModuleGrants | null): ("active" | "inactive")[] {
  const out: ("active" | "inactive")[] = [];
  if (status === "draft" && canActivateOffer(role)) out.push("active");
  if (status === "active" && canWriteOffers(role, grants)) out.push("inactive");
  return out;
}

/** The form field a server error pointer names: `body.discount_bp`, `/discount_bp` and `discount_bp` all mean the member `discount_bp`; `body.qualifying/0/...` the member `qualifying`. */
export function serverField(pointer: string): string {
  return (pointer.replace(/^(body[./]|\/)/, "").split(/[/.[]/)[0] ?? "");
}

/** The server's v1 field codes (400 ERR_VALIDATION) with a message of their own; any other code keeps the generic "not valid". */
const SERVER_CODES = [
  "not_a_multiple_of_pack_factor", "exceeds_threshold", "reward_not_a_qualifying_sku", "before_valid_from", "past", "not_supported", "channel_not_supported", "not_applicable", "required",
  // quantity tiers (1.32.0)
  "tier_overlap", "tier_gap", "tiers_not_ascending", "tier_last_not_open", "tier_open_not_last", "tier_to_before_from", "tier_benefit_required", "tier_benefit_not_applicable", "tier_below_threshold",
  "tiers_empty", "tiers_too_many", "threshold_required_with_tiers", "threshold_not_applicable_with_tiers", "not_applicable_with_tiers",
  // Entire Memo and cross-SKU free goods (1.36.0)
  "not_a_boolean", "not_supported_at_memo_level", "not_applicable_at_memo_level", "required_at_memo_level",
  // Combo (1.38.0)
  "requires_memo_level", "combo_too_few", "combo_too_many", "duplicate", "not_applicable_with_combo", "required_with_per_set", "not_applicable_without_per_set",
] as const;
export type ServerErrorKey = `disc.srv.${(typeof SERVER_CODES)[number]}` | "disc.err.invalid";
export function serverErrorKey(code: string | undefined): ServerErrorKey {
  return (SERVER_CODES as readonly string[]).includes(code ?? "") ? (`disc.srv.${code}` as ServerErrorKey) : "disc.err.invalid";
}
