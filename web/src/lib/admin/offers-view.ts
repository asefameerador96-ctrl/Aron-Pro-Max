// Display text of an offer rule (portal-discount-web): quantities in the SKU's field unit with the base figure alongside, money in
// exact taka from integer milli-taka, percent from integer basis points. Pure; used by the list, the detail and the tests.
import { formatNumber, t, type Locale, type MessageKey } from "@/lib/i18n";
import { formatMtkExact } from "./money";
import { formatBp, type DisplayUnit, perBaseToPerField, splitBase, unitCtx, type Offer, type OfferVersion, type OfferSkuUnit, type UnitCtx } from "./offers";

type Rule = Pick<Offer, "offer_type" | "qualifying" | "discount_bp" | "discount_mtk_per_unit" | "threshold_qty_base" | "reward_sku_id" | "reward_qty_base"> & { tiers?: Offer["tiers"]; level?: Offer["level"]; min_memo_value_mtk?: number | null; combo?: Offer["combo"]; per_set?: boolean | undefined; max_sets?: number | null | undefined };

/** Unit of the qualifying products: known only when every product is a SKU and all share one pack (else base units). */
export function qualifyingUnit(r: Pick<Rule, "qualifying">, units: readonly OfferSkuUnit[] | undefined): UnitCtx | null {
  if (r.qualifying.length === 0 || r.qualifying.some((q) => q.product_level !== "sku")) return null;
  const ids = new Set(r.qualifying.map((q) => q.product_id));
  const mine = (units ?? []).filter((u) => ids.has(u.sku_id));
  return mine.length === ids.size ? unitCtx(mine) : null;
}
export function rewardUnit(r: Pick<Rule, "reward_sku_id">, units: readonly OfferSkuUnit[] | undefined): UnitCtx | null {
  const u = (units ?? []).find((x) => x.sku_id === r.reward_sku_id);
  return u ? unitCtx([u]) : null;
}

const UNIT_KEY: Record<DisplayUnit | OfferSkuUnit["base_unit"], MessageKey> = { packet: "disc.unit.packet", box: "disc.unit.box", dozen: "disc.unit.dozen", piece: "disc.unit.piece", stick: "disc.unit.stick" };
const QTY_KEY: Record<DisplayUnit | OfferSkuUnit["base_unit"], MessageKey> = { packet: "disc.qty.packet", box: "disc.qty.box", dozen: "disc.qty.dozen", piece: "disc.qty.piece", stick: "disc.qty.stick" };
export const unitWord = (locale: Locale, u: UnitCtx | null): string => t(locale, u ? UNIT_KEY[u.fieldUnit] : "disc.unit.base");

/** The SKU's own base word (stick, piece, dozen) for a field entered in base units; the generic base word when the unit is unknown. */
export const baseWord = (locale: Locale, u: UnitCtx | null): string => t(locale, u ? UNIT_KEY[u.baseUnit] : "disc.unit.base");

/** "3 packets (60 sticks)", "3 packets and 5 sticks (65 sticks)", or "60 base units" when the unit is unknown. */
export function qtyText(locale: Locale, base: number, u: UnitCtx | null): string {
  if (!u) return t(locale, "disc.qty.base", { n: base });
  const baseText = t(locale, QTY_KEY[u.baseUnit], { n: base });
  if (u.packFactor === 1) return baseText;
  const { packs, rest } = splitBase(base, u.packFactor);
  if (packs === 0) return baseText; // less than one pack: the base figure alone
  let field = packs > 0 ? t(locale, QTY_KEY[u.fieldUnit], { n: packs }) : "";
  if (rest > 0) field = field ? t(locale, "disc.qty.plus", { a: field, b: t(locale, QTY_KEY[u.baseUnit], { n: rest }) }) : t(locale, QTY_KEY[u.baseUnit], { n: rest });
  return t(locale, "disc.qty.with_base", { field, base: baseText });
}

/** The amount off per field unit (or per base unit when the unit is unknown), exact taka. */
export function amountPerUnitText(locale: Locale, mtkPerBase: number, u: UnitCtx | null): string {
  return formatMtkExact(locale, u ? perBaseToPerField(mtkPerBase, u.packFactor) : mtkPerBase);
}

/** One line for the list and the detail: "12.50% off", "Tk 2.000 off per packet", "Buy 3 packets (60 sticks), get 1 packet free". */
export function valueText(locale: Locale, o: Rule & { sku_units?: readonly OfferSkuUnit[] | undefined }): string {
  const q = qualifyingUnit(o, o.sku_units);
  const ladder = (o as { rule?: Offer["rule"] }).rule; // promo-engine-2: a ladder keeps its whole rule in `rule`
  if (o.offer_type === "ladder" && ladder) return t(locale, "lad.value", { n: ladder.tiers.length });
  if (o.tiers && o.tiers.length > 0) return t(locale, "disc.value.tiers", { n: o.tiers.length });
  // Combo (1.38.0): the benefit is on the combo items; an amount is the amount off PER SET
  if (o.combo && o.combo.length > 0) {
    if (o.offer_type === "pct_discount" && o.discount_bp != null) return t(locale, "disc.value.combo_pct", { pct: formatBp(locale, o.discount_bp) });
    if (o.offer_type === "amount_per_unit" && o.discount_mtk_per_unit != null) return t(locale, "disc.value.combo_amount", { amount: formatMtkExact(locale, o.discount_mtk_per_unit) });
    if (o.offer_type === "free_qty" && o.reward_qty_base != null) return t(locale, "disc.value.combo_free", { reward: qtyText(locale, o.reward_qty_base, rewardUnit(o, o.sku_units)) });
  }
  // Entire Memo (1.36.0): the benefit is on the whole memo, the amount is the whole amount off
  if (o.level === "memo" && o.offer_type === "pct_discount" && o.discount_bp != null) return t(locale, "disc.value.memo_pct", { pct: formatBp(locale, o.discount_bp) });
  if (o.level === "memo" && o.offer_type === "amount_per_unit" && o.discount_mtk_per_unit != null) return t(locale, "disc.value.memo_amount", { amount: formatMtkExact(locale, o.discount_mtk_per_unit) });
  if (o.offer_type === "pct_discount" && o.discount_bp != null) return t(locale, "disc.value.pct", { pct: formatBp(locale, o.discount_bp) });
  if (o.offer_type === "amount_per_unit" && o.discount_mtk_per_unit != null) return t(locale, "disc.value.amount", { amount: amountPerUnitText(locale, o.discount_mtk_per_unit, q), unit: unitWord(locale, q) });
  if (o.offer_type === "free_qty" && o.threshold_qty_base != null && o.reward_qty_base != null) {
    return t(locale, "disc.value.free", { qty: qtyText(locale, o.threshold_qty_base, q), reward: qtyText(locale, o.reward_qty_base, rewardUnit(o, o.sku_units)) });
  }
  return t(locale, "disc.value.none");
}

/** Entire Memo (1.36.0): when the offer applies, "the memo reaches 100 sticks and Tk 1,000"; empty for a line-level offer. */
export function memoCondition(locale: Locale, o: Rule & { sku_units?: readonly OfferSkuUnit[] | undefined }): string {
  if (o.level !== "memo") return "";
  const parts: string[] = [];
  if (o.threshold_qty_base != null) parts.push(qtyText(locale, o.threshold_qty_base, qualifyingUnit(o, o.sku_units)));
  if (o.min_memo_value_mtk != null) parts.push(t(locale, "disc.value.memo_value", { amount: formatMtkExact(locale, o.min_memo_value_mtk) }));
  return parts.length === 0 ? "" : t(locale, "disc.detail.memo_when", { cond: parts.join(` ${t(locale, "disc.detail.memo_and")} `) });
}

/** Combo (1.38.0): one line per item, "<product>: 2 packets (40 sticks)"; empty for any other offer. [label] names a SKU. */
export function comboLines(locale: Locale, o: Rule & { sku_units?: readonly OfferSkuUnit[] | undefined }, label: (skuId: number) => string): string[] {
  return (o.combo ?? []).map((c) => {
    const u = (o.sku_units ?? []).find((x) => x.sku_id === c.sku_id);
    return `${label(c.sku_id)}: ${qtyText(locale, c.qty_base, u ? unitCtx([u]) : null)}`;
  });
}

/** Combo (1.38.0): how often the benefit applies, "once" or "once per complete set, at most 3 sets"; empty for any other offer. */
export function comboRepeat(locale: Locale, o: Rule): string {
  if (!o.combo || o.combo.length === 0) return "";
  return o.per_set && o.max_sets != null ? t(locale, "disc.detail.combo_per_set", { n: o.max_sets }) : t(locale, "disc.detail.combo_once");
}

/** One line per quantity tier (contract 1.32.0): "20 packets (400 sticks) to 39 packets: 1.00% off"; the last tier is open-ended. Empty for a flat offer. */
export function tierLines(locale: Locale, o: Rule & { sku_units?: readonly OfferSkuUnit[] | undefined }): string[] {
  const tiers = o.tiers ?? [];
  const q = qualifyingUnit(o, o.sku_units);
  const r = rewardUnit(o, o.sku_units);
  return tiers.map((x) => {
    const from = qtyText(locale, x.from_qty_base, q);
    const range = x.to_qty_base == null ? t(locale, "disc.tier.open", { from }) : t(locale, "disc.tier.range", { from, to: qtyText(locale, x.to_qty_base, q) });
    if (x.discount_bp != null) return t(locale, "disc.tier.pct", { range, pct: formatBp(locale, x.discount_bp) });
    if (x.discount_mtk_per_unit != null) return t(locale, "disc.tier.amount", { range, amount: amountPerUnitText(locale, x.discount_mtk_per_unit, q), unit: unitWord(locale, q) });
    if (x.reward_qty_base != null && o.threshold_qty_base != null) return t(locale, "disc.tier.free", { range, reward: qtyText(locale, x.reward_qty_base, r), block: qtyText(locale, o.threshold_qty_base, q) });
    return range;
  });
}

export const typeLabel = (locale: Locale, type: Offer["offer_type"] | OfferVersion["offer_type"]): string => t(locale, `disc.type.${type}`);
export const statusLabel = (locale: Locale, s: Offer["status"]): string => t(locale, `disc.status.${s}`);
export const titleOf = (locale: Locale, o: { title_en: string; title_bn?: string | null }): string => (locale === "bn" && o.title_bn ? o.title_bn : o.title_en);
export const num = (locale: Locale, n: number): string => formatNumber(locale, n);
