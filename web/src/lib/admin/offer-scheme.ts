// Ladder promotions in the portal (lane promo-engine-2 PART 3; contract 1.59.0 `LadderRule`). Pure logic, no I/O:
//  - `validateScheme`: the mirror of the shared rule `PromoSchemes.validate` (same order, same codes), so the form refuses what the server refuses;
//  - the shape presets of the vendor's promotion master (lane spec section 4);
//  - `applyLadders`: the ladder calculation of `shared/rules` `PromoLadder` and `PrizeDraw`, ported for the portal's mock and for the things the simulation answer
//    does not carry (D-PROMO2-10: the next step and the prize outcomes). The golden vectors (contract/fixtures/promo-ladder-vectors.json) are replayed on it in
//    tests/offer-scheme.test.ts. The numbers a user sees in the preview come from the SERVER (simulateCampaign), never from this port.
// Money is integer milli-taka, quantities are base units (sticks, pieces, dozens): a vendor ladder starts at 30 or 210 sticks, so tiers are not whole packs (D-PROMO2-03).
import type { Schemas } from "@/contract/types";

export type LadderRule = Schemas["LadderRule"];
export type LadderTier = Schemas["LadderTier"];
export type LadderBenefit = Schemas["LadderBenefit"];
export type LadderPrize = Schemas["LadderPrize"];
export interface Ref { product_level: string; product_id: number }
export interface SchemeIssue { index: number; field: string; code: string }

export const MAX_TIERS = 20;
export const MAX_BENEFITS = 3;
export const MIN_PRIZES = 2;
export const MAX_PRIZES = 6;
export const MAX_WEIGHT = 10_000;
export const MAX_QTY_BASE = 100_000_000;
export const MAX_MTK = 1_000_000_000_000;
export const MAX_FREE_QTY_BASE = 10_000_000;
export const MAX_LABEL = 60;

const set = (v: number | null | undefined): v is number => v !== null && v !== undefined;
const within = (v: number, max: number): boolean => Number.isInteger(v) && v >= 1 && v <= max;

/** The first thing wrong with a ladder, as the shared rule names it (tier index, -1 = the ladder itself; member; code), or null. */
export function validateScheme(s: LadderRule, qualifying: readonly Ref[]): SchemeIssue | null {
  const issue = (index: number, field: string, code: string): SchemeIssue => ({ index, field, code });
  const tiers = s.tiers ?? [];
  if (tiers.length === 0) return issue(-1, "tiers", "tiers_empty");
  if (tiers.length > MAX_TIERS) return issue(-1, "tiers", "tiers_too_many");
  if (set(s.min_qty_base) && !within(s.min_qty_base, MAX_QTY_BASE)) return issue(-1, "min_qty_base", "out_of_range");
  if (set(s.max_qty_base) && (!within(s.max_qty_base, MAX_QTY_BASE) || (set(s.min_qty_base) && s.max_qty_base < s.min_qty_base))) return issue(-1, "max_qty_base", "out_of_range");
  let anyCash = false;
  for (let i = 0; i < tiers.length; i++) {
    const t = tiers[i]!;
    if (!within(t.from_qty_base, MAX_QTY_BASE)) return issue(i, "from_qty_base", "out_of_range");
    if (set(t.to_qty_base) && !within(t.to_qty_base, MAX_QTY_BASE)) return issue(i, "to_qty_base", "out_of_range");
    if (set(t.to_qty_base) && t.to_qty_base < t.from_qty_base) return issue(i, "to_qty_base", "tier_to_before_from");
    if (t.kind === "rate") {
      if (!set(t.block_qty_base)) return issue(i, "block_qty_base", "block_required");
      if (!within(t.block_qty_base, MAX_QTY_BASE)) return issue(i, "block_qty_base", "out_of_range");
    } else if (set(t.block_qty_base)) return issue(i, "block_qty_base", "block_not_applicable");
    const benefits = t.benefits ?? [];
    if (benefits.length === 0) return issue(i, "benefits", "benefit_required");
    if (benefits.length > MAX_BENEFITS || benefits.filter((b) => b.kind === "cash").length > 1 || benefits.filter((b) => b.kind === "prize").length > 1) return issue(i, "benefits", "benefit_too_many");
    for (const b of benefits) {
      const prizes = b.prizes ?? [];
      const ok =
        b.kind === "cash" ? set(b.amount_mtk) && !set(b.sku_id) && !set(b.gift_id) && !set(b.qty) && prizes.length === 0
        : b.kind === "sku" ? set(b.sku_id) && b.sku_id >= 1 && set(b.qty) && !set(b.amount_mtk) && !set(b.gift_id) && prizes.length === 0
        : b.kind === "gift" ? set(b.gift_id) && b.gift_id >= 1 && set(b.qty) && !set(b.amount_mtk) && !set(b.sku_id) && prizes.length === 0
        : b.kind === "prize" ? !set(b.amount_mtk) && !set(b.sku_id) && !set(b.gift_id) && !set(b.qty) && s.basis !== "day"
        : false;
      if (!ok) return issue(i, "benefits", "benefit_shape");
      if (set(b.amount_mtk) && !within(b.amount_mtk, MAX_MTK)) return issue(i, "benefits", "out_of_range");
      if (set(b.qty) && !within(b.qty, MAX_FREE_QTY_BASE)) return issue(i, "benefits", "out_of_range");
      if (b.kind === "cash") anyCash = true;
      if (b.kind === "prize") {
        if (prizes.length < MIN_PRIZES) return issue(i, "benefits", "prize_too_few");
        if (prizes.length > MAX_PRIZES) return issue(i, "benefits", "prize_too_many");
        for (const p of prizes) {
          if (!within(p.weight, MAX_WEIGHT)) return issue(i, "benefits", "prize_weight");
          const shapes = [
            set(p.amount_mtk) && !set(p.sku_id) && !set(p.gift_id) && !set(p.qty),
            set(p.sku_id) && p.sku_id >= 1 && set(p.qty) && !set(p.amount_mtk) && !set(p.gift_id),
            set(p.gift_id) && p.gift_id >= 1 && set(p.qty) && !set(p.amount_mtk) && !set(p.sku_id),
          ];
          if (shapes.filter(Boolean).length !== 1) return issue(i, "benefits", "benefit_shape");
          if (set(p.amount_mtk) && !within(p.amount_mtk, MAX_MTK)) return issue(i, "benefits", "out_of_range");
          if (set(p.qty) && !within(p.qty, MAX_FREE_QTY_BASE)) return issue(i, "benefits", "out_of_range");
          if (set(p.amount_mtk)) anyCash = true;
        }
      }
    }
  }
  for (let k = 0; k + 1 < tiers.length; k++) {
    const a = tiers[k]!; const b = tiers[k + 1]!;
    if (b.from_qty_base <= a.from_qty_base) return issue(k + 1, "from_qty_base", "tiers_not_ascending");
    if (!set(a.to_qty_base)) return issue(k, "to_qty_base", "tier_open_not_last");
    if (b.from_qty_base <= a.to_qty_base) return issue(k + 1, "from_qty_base", "tier_overlap");
  }
  const has = (r: Ref) => qualifying.some((q) => q.product_level === r.product_level && Number(q.product_id) === Number(r.product_id));
  if ((s.must_include ?? []).some((r) => !has(r))) return issue(-1, "must_include", "must_include_not_qualifying");
  if (s.cap) {
    if (!within(s.cap.limit_mtk, MAX_MTK)) return issue(-1, "cap", "out_of_range");
    if (!anyCash) return issue(-1, "cap", "cap_needs_cash");
  }
  return null;
}

/** The codes of `validateScheme` that have a sentence of their own (`lad.err.<code>`). */
export const SCHEME_CODES = [
  "tiers_empty", "tiers_too_many", "out_of_range", "tier_to_before_from", "block_required", "block_not_applicable", "benefit_required", "benefit_too_many", "benefit_shape",
  "prize_too_few", "prize_too_many", "prize_weight", "tiers_not_ascending", "tier_open_not_last", "tier_overlap", "must_include_not_qualifying", "cap_needs_cash", "sku_not_found", "gift_not_found",
] as const;
export type SchemeCode = (typeof SCHEME_CODES)[number];
export const schemeErrorKey = (code: string): `lad.err.${SchemeCode}` | "lad.err.invalid" => ((SCHEME_CODES as readonly string[]).includes(code) ? (`lad.err.${code as SchemeCode}` as const) : "lad.err.invalid");

// ---------- shape presets (lane spec section 4) ----------

const cash = (mtk: number): LadderBenefit => ({ kind: "cash", amount_mtk: mtk }); // integer milli-taka
const flat = (from: number, to: number | null, ...benefits: LadderBenefit[]): LadderTier => ({ from_qty_base: from, to_qty_base: to, kind: "flat", block_qty_base: null, benefits });
const rate = (from: number, to: number | null, block: number, ...benefits: LadderBenefit[]): LadderTier => ({ from_qty_base: from, to_qty_base: to, kind: "rate", block_qty_base: block, benefits });
const prize = (...takas: number[]): LadderBenefit => ({ kind: "prize", prizes: takas.map((tk, i) => ({ weight: [75, 21, 4][i] ?? 1, amount_mtk: tk * 1000 })) });
const rule = (basis: LadderRule["basis"], tiers: LadderTier[], over: Partial<LadderRule> = {}): LadderRule =>
  ({ basis, min_qty_base: null, max_qty_base: null, gap_rule: "lower_tier", must_include: [], cap: null, memo_label_en: null, memo_label_bn: null, tiers, ...over });

export interface LadderPreset { key: string; stacking: "exclusive" | "additive"; rule: LadderRule; /** A SKU or gift id (0) must be filled in before the ladder can be saved. */ needsIds: boolean }

/** Every shape of the vendor's promotion master as a starting point, with the vendor's own numbers; ids of a SKU or a gift are 0 until the user fills them in. */
export const LADDER_PRESETS: readonly LadderPreset[] = [
  { key: "fixed", stacking: "exclusive", needsIds: false, rule: rule("group", [flat(30, 59, cash(5_000)), flat(60, 119, cash(10_000)), flat(120, 219, cash(20_000)), flat(220, 439, cash(40_000)), flat(440, 659, cash(80_000)), flat(660, 1099, cash(120_000)), flat(1100, 1999, cash(200_000)), flat(2000, 9999, cash(365_000)), flat(10000, null, cash(1800_000))]) },
  { key: "per_block", stacking: "additive", needsIds: false, rule: rule("group", [rate(1000, null, 1000, cash(25_000))]) },
  { key: "min_then_block", stacking: "exclusive", needsIds: false, rule: rule("group", [rate(3000, null, 1000, cash(20_000))]) },
  { key: "range_then_block", stacking: "exclusive", needsIds: false, rule: rule("group", [rate(60, null, 10, cash(2_000))], { max_qty_base: 2000 }) },
  { key: "box_rate", stacking: "exclusive", needsIds: false, rule: rule("group", [rate(25, 49, 25, cash(10_000)), rate(50, 99, 25, cash(15_000)), rate(100, null, 25, cash(20_000))]) },
  { key: "bonus_goods", stacking: "exclusive", needsIds: true, rule: rule("group", [flat(210, 419, { kind: "sku", sku_id: 0, qty: 10 }), flat(420, 629, { kind: "sku", sku_id: 0, qty: 20 }), flat(630, null, { kind: "sku", sku_id: 0, qty: 30 })]) },
  { key: "together", stacking: "exclusive", needsIds: true, rule: rule("group", [flat(50, null, { kind: "sku", sku_id: 0, qty: 10 })]) },
  { key: "gift", stacking: "exclusive", needsIds: true, rule: rule("group", [flat(60, 99, { kind: "gift", gift_id: 0, qty: 1 }), flat(100, null, { kind: "gift", gift_id: 0, qty: 1 })]) },
  { key: "other_product", stacking: "exclusive", needsIds: true, rule: rule("group", [flat(25, 49, { kind: "sku", sku_id: 0, qty: 1 }), flat(50, null, { kind: "gift", gift_id: 0, qty: 1 })]) },
  { key: "per_dozen", stacking: "exclusive", needsIds: true, rule: rule("group", [rate(36, null, 12, { kind: "sku", sku_id: 0, qty: 1 })]) },
  { key: "prize", stacking: "exclusive", needsIds: false, rule: rule("group", [flat(20, 39, prize(5, 10, 15)), flat(40, 59, prize(15, 25, 30)), flat(60, 79, prize(25, 30, 40)), flat(80, 99, prize(30, 40, 50)), rate(100, null, 100, prize(40, 50, 100))]) },
  { key: "day_total", stacking: "exclusive", needsIds: false, rule: rule("day", [rate(20000, null, 10000, cash(1550_000))]) },
  { key: "reward", stacking: "exclusive", needsIds: false, rule: rule("group", [flat(100, 149, cash(500_000)), flat(150, 249, cash(750_000)), flat(250, 399, cash(1250_000)), flat(400, 499, cash(2000_000)), flat(500, null, cash(2500_000))], { memo_label_en: "SS Reward" }) },
];

export const presetOf = (key: string): LadderPreset | undefined => LADDER_PRESETS.find((p) => p.key === key);
/** A deep copy: a form edits its own rule, never the preset. */
export const cloneRule = (r: LadderRule): LadderRule => JSON.parse(JSON.stringify(r)) as LadderRule;

/** What the ladder builder edits: the offer members a ladder uses, and its rule. */
export interface LadderDraft {
  code: string; group_code: string; title_en: string; title_bn: string; valid_from: string; valid_to: string; stacking: "exclusive" | "additive";
  qualifying: Ref[]; scope: Schemas["OfferWrite"]["scope"]; rule: LadderRule;
}
/** A new ladder starts as the first shape (a fixed amount per step). */
export const emptyLadderDraft = (): LadderDraft => ({ code: "", group_code: "", title_en: "", title_bn: "", valid_from: "", valid_to: "", stacking: "exclusive", qualifying: [], scope: [], rule: cloneRule(LADDER_PRESETS[0]!.rule) });

/** The highest flat cash amount of a ladder (what the daily cap is pre-filled with), or null when it has none. */
export function highestFlatCash(r: LadderRule): number | null {
  const all = r.tiers.filter((t) => t.kind === "flat").flatMap((t) => t.benefits.filter((b) => b.kind === "cash").map((b) => b.amount_mtk ?? 0));
  return all.length ? Math.max(...all) : null;
}

/** The rule as it is sent: no display member, null for what is not set, `block_qty_base` only on a rate tier. */
export function wireRule(r: LadderRule): LadderRule {
  const entry = (p: LadderPrize): LadderPrize => ({ weight: p.weight, ...(set(p.amount_mtk) ? { amount_mtk: p.amount_mtk } : {}), ...(set(p.sku_id) ? { sku_id: p.sku_id } : {}), ...(set(p.gift_id) ? { gift_id: p.gift_id } : {}), ...(set(p.qty) ? { qty: p.qty } : {}) });
  const benefit = (b: LadderBenefit): LadderBenefit =>
    b.kind === "cash" ? { kind: "cash", amount_mtk: b.amount_mtk ?? null }
    : b.kind === "sku" ? { kind: "sku", sku_id: b.sku_id ?? null, qty: b.qty ?? null }
    : b.kind === "gift" ? { kind: "gift", gift_id: b.gift_id ?? null, qty: b.qty ?? null }
    : { kind: "prize", prizes: (b.prizes ?? []).map(entry) };
  const text = (v: string | null | undefined): string | null => (v && v.trim() ? v.trim() : null);
  return {
    basis: r.basis, min_qty_base: r.min_qty_base ?? null, max_qty_base: r.max_qty_base ?? null, gap_rule: r.gap_rule ?? "lower_tier",
    must_include: (r.must_include ?? []).map((m) => ({ product_level: m.product_level, product_id: m.product_id })), cap: r.cap ? { limit_mtk: r.cap.limit_mtk } : null,
    memo_label_en: text(r.memo_label_en), memo_label_bn: text(r.memo_label_bn),
    tiers: r.tiers.map((t) => ({ from_qty_base: t.from_qty_base, to_qty_base: t.to_qty_base ?? null, kind: t.kind, block_qty_base: t.kind === "rate" ? t.block_qty_base ?? null : null, benefits: t.benefits.map(benefit) })),
  };
}

// ---------- the calculation (a port of shared/rules PromoLadder and PrizeDraw) ----------

const M64 = (1n << 64n) - 1n;
const GOLDEN = 0x9e3779b97f4a7c15n;
const mix = (x: bigint): bigint => {
  let z = (x + GOLDEN) & M64;
  z = ((z ^ (z >> 30n)) * 0xbf58476d1ce4e5b9n) & M64;
  z = ((z ^ (z >> 27n)) * 0x94d049bb133111ebn) & M64;
  return z ^ (z >> 31n);
};

/** The prize draw: SplitMix64 over the memo family UUID, the offer version and the tier; the 0-based index of the picked weight. Null when [seed] is not a UUID. */
export function prizePick(seed: string, offerVersionId: number, tierNo: number, weights: readonly number[]): number | null {
  const hex = seed.replace(/-/g, "");
  if (!/^[0-9a-fA-F]{32}$/.test(hex) || weights.length === 0) return null;
  const hi = BigInt(`0x${hex.slice(0, 16)}`); const lo = BigInt(`0x${hex.slice(16)}`);
  const rot = ((lo << 32n) | (lo >> 32n)) & M64;
  const x = hi ^ rot ^ ((BigInt(offerVersionId) * GOLDEN) & M64) ^ BigInt(tierNo);
  const sum = weights.reduce((a, w) => a + w, 0);
  const r = Number((mix(x) >> 1n) % BigInt(sum));
  let run = 0;
  for (let i = 0; i < weights.length; i++) { run += weights[i]!; if (r < run) return i; }
  return weights.length - 1;
}

export interface LadderOffer { offerId: number; offerVersionId: number; groupCode: string; additive: boolean; qualifying: readonly Ref[]; rule: LadderRule }
export interface LadderLine { skuId: number; qtyBase: number; grossMtk: number; refs: readonly Ref[]; free?: boolean }
export interface LadderRow {
  lineIndex: number; offerId: number; offerVersionId: number; kind: "offer" | "free_goods"; skuId: number | null; giftId: number | null; qtyBase: number; valueMtk: number; basisQtyBase: number;
  tierNo: number; prizeNo: number | null; priorQtyBase: number | null; priorValueMtk: number | null; unitPriceMtk: number | null; pricePerQty: number | null;
}
export interface LadderContext { seed?: string | null; dayPriorQty?: Record<number, number>; capPriorMtk?: Record<string, number>; prices?: Record<number, { unitPriceMtk: number; pricePerQty: number }> }

interface Goods { sku: boolean; id: number; qty: number; prizeNo: number | null }
interface Outcome { tierNo: number; cashMtk: number; goods: Goods[]; cashPrizeNo: number | null }

/** The tier (0-based index) a measured quantity falls in, or -1: the highest tier reached; above its end nothing on the last tier, else the gap rule decides. */
export function tierIndexFor(s: LadderRule, measured: number): number {
  if (set(s.min_qty_base) && measured < s.min_qty_base) return -1;
  const m = set(s.max_qty_base) ? Math.min(measured, s.max_qty_base) : measured;
  let idx = -1;
  s.tiers.forEach((t, i) => { if (t.from_qty_base <= m) idx = i; });
  if (idx < 0) return -1;
  const t = s.tiers[idx]!;
  if (set(t.to_qty_base) && m > t.to_qty_base && (idx === s.tiers.length - 1 || s.gap_rule === "nothing")) return -1;
  return idx;
}

function outcome(o: LadderOffer, measured: number, ctx: LadderContext): Outcome | null {
  const s = o.rule;
  const idx = tierIndexFor(s, measured);
  if (idx < 0) return null;
  const m = set(s.max_qty_base) ? Math.min(measured, s.max_qty_base) : measured;
  const t = s.tiers[idx]!;
  const times = t.kind === "flat" ? 1 : set(t.block_qty_base) ? Math.floor(m / t.block_qty_base) : 0;
  if (times < 1) return null;
  const out: Outcome = { tierNo: idx + 1, cashMtk: 0, goods: [], cashPrizeNo: null };
  for (const b of t.benefits) {
    if (b.kind === "cash") out.cashMtk += times * (b.amount_mtk ?? 0);
    else if (b.kind === "sku") out.goods.push({ sku: true, id: b.sku_id ?? 0, qty: times * (b.qty ?? 0), prizeNo: null });
    else if (b.kind === "gift") out.goods.push({ sku: false, id: b.gift_id ?? 0, qty: times * (b.qty ?? 0), prizeNo: null });
    else if (ctx.seed && (b.prizes ?? []).length > 0) {
      const n = prizePick(ctx.seed, o.offerVersionId, idx + 1, b.prizes!.map((p) => p.weight));
      if (n === null) continue;
      const p = b.prizes![n]!;
      if (set(p.amount_mtk)) { out.cashMtk += times * p.amount_mtk; out.cashPrizeNo = n + 1; }
      else if (set(p.sku_id)) out.goods.push({ sku: true, id: p.sku_id, qty: times * (p.qty ?? 0), prizeNo: n + 1 });
      else if (set(p.gift_id)) out.goods.push({ sku: false, id: p.gift_id, qty: times * (p.qty ?? 0), prizeNo: n + 1 });
    }
  }
  return out;
}

const divHalfUp = (a: bigint, b: bigint): number => { const q = a / b; const r = a % b; return Number(r === 0n ? q : r >= b - r ? q + 1n : q); };
const meets = (line: LadderLine, refs: readonly Ref[]): boolean => refs.length === 0 || refs.some((q) => line.refs.some((r) => r.product_level === q.product_level && Number(r.product_id) === Number(q.product_id)));

function offerRows(o: LadderOffer, lines: readonly LadderLine[], applied: readonly LadderRow[], ctx: LadderContext): LadderRow[] {
  const s = o.rule;
  const idx = lines.map((_, i) => i).filter((i) => !lines[i]!.free && lines[i]!.qtyBase >= 1 && meets(lines[i]!, o.qualifying));
  if (idx.length === 0) return [];
  if ((s.must_include ?? []).some((ref) => !idx.some((i) => meets(lines[i]!, [ref])))) return [];
  const units = s.basis === "line" ? idx.map((i) => [i]) : [idx];
  const capPrior = s.cap ? Math.max(0, ctx.capPriorMtk?.[o.groupCode] ?? 0) : null;
  let capLeft = s.cap ? Math.max(0, s.cap.limit_mtk - (capPrior ?? 0)) : Number.MAX_SAFE_INTEGER;
  const prior = s.basis === "day" ? Math.max(0, ctx.dayPriorQty?.[o.offerVersionId] ?? 0) : null;
  const mine: LadderRow[] = [];
  const row = (lineIndex: number, kind: LadderRow["kind"], skuId: number | null, giftId: number | null, qtyBase: number, valueMtk: number, q: number, tierNo: number, prizeNo: number | null, price: { unitPriceMtk: number; pricePerQty: number } | null): LadderRow =>
    ({ lineIndex, offerId: o.offerId, offerVersionId: o.offerVersionId, kind, skuId, giftId, qtyBase, valueMtk, basisQtyBase: q, tierNo, prizeNo, priorQtyBase: prior, priorValueMtk: capPrior, unitPriceMtk: price?.unitPriceMtk ?? null, pricePerQty: price?.pricePerQty ?? null });
  for (const unit of units) {
    const q = unit.reduce((a, i) => a + lines[i]!.qtyBase, 0);
    const now = outcome(o, q + (prior ?? 0), ctx);
    if (!now) continue;
    const before = prior !== null && prior > 0 ? outcome(o, prior, ctx) : null;
    let cashMtk = Math.max(0, now.cashMtk - (before?.cashMtk ?? 0));
    const goods = now.goods.flatMap((g) => {
      const had = (before?.goods ?? []).filter((x) => x.sku === g.sku && x.id === g.id).reduce((a, x) => a + x.qty, 0);
      return g.qty - had < 1 ? [] : [{ ...g, qty: g.qty - had }];
    });
    cashMtk = Math.min(cashMtk, capLeft);
    const seen = [...applied, ...mine];
    const payable = unit.map((i) => Math.max(0, lines[i]!.grossMtk - seen.filter((r) => r.kind === "offer" && r.lineIndex === i).reduce((a, r) => a + r.valueMtk, 0)));
    const unitPayable = payable.reduce((a, p) => a + p, 0);
    const memoGross = lines.filter((l) => !l.free).reduce((a, l) => a + l.grossMtk, 0);
    const memoRoom = Math.max(0, memoGross - seen.filter((r) => r.kind === "offer").reduce((a, r) => a + r.valueMtk, 0));
    cashMtk = Math.min(cashMtk, unitPayable, memoRoom);
    if (cashMtk >= 1) {
      const share = payable.map((p) => Number((BigInt(cashMtk) * BigInt(p)) / BigInt(unitPayable)));
      let left = cashMtk - share.reduce((a, x) => a + x, 0);
      while (left > 0) {
        let moved = false;
        for (let n = 0; n < unit.length; n++) if (left > 0 && share[n]! < payable[n]!) { share[n] = share[n]! + 1; left -= 1; moved = true; }
        if (!moved) break;
      }
      unit.forEach((i, n) => { if (share[n]! >= 1) mine.push(row(i, "offer", lines[i]!.skuId, null, lines[i]!.qtyBase, share[n]!, q, now.tierNo, now.cashPrizeNo, null)); });
      if (s.cap) capLeft -= cashMtk;
    }
    const first = unit[0]!;
    for (const g of goods) {
      if (g.qty > MAX_FREE_QTY_BASE) continue;
      if (g.sku) {
        const price = ctx.prices?.[g.id];
        if (!price) continue;
        mine.push(row(first, "free_goods", g.id, null, g.qty, divHalfUp(BigInt(g.qty) * BigInt(price.unitPriceMtk), BigInt(price.pricePerQty)), q, now.tierNo, g.prizeNo, price));
      } else mine.push(row(first, "free_goods", null, g.id, g.qty, 0, q, now.tierNo, g.prizeNo, null));
    }
  }
  return mine;
}

/**
 * The rows the ladders give on one memo: offers are grouped by group code (groups in order of their lowest offer id); in a group the best exclusive ladder applies
 * (largest total value, then the lowest offer id and version id), then every additive ladder. Different groups never compete.
 */
export function applyLadders(offers: readonly LadderOffer[], lines: readonly LadderLine[], ctx: LadderContext = {}): LadderRow[] {
  const order = (a: LadderOffer, b: LadderOffer) => a.offerId - b.offerId || a.offerVersionId - b.offerVersionId;
  const groups = new Map<string, LadderOffer[]>();
  for (const o of offers) groups.set(o.groupCode, [...(groups.get(o.groupCode) ?? []), o]);
  const sorted = [...groups.values()].sort((a, b) => Math.min(...a.map((o) => o.offerId)) - Math.min(...b.map((o) => o.offerId)));
  const out: LadderRow[] = [];
  for (const g of sorted) {
    const base = [...out];
    let best: LadderRow[] | null = null; let bestValue = -1;
    for (const o of g.filter((x) => !x.additive).sort(order)) {
      const r = offerRows(o, lines, base, ctx);
      if (r.length === 0) continue;
      const v = r.reduce((a, x) => a + x.valueMtk, 0);
      if (v > bestValue) { best = r; bestValue = v; }
    }
    if (best) out.push(...best);
    for (const o of g.filter((x) => x.additive).sort(order)) out.push(...offerRows(o, lines, out, ctx));
  }
  return out;
}

// ---------- what the simulation answer does not carry (D-PROMO2-10) ----------

/** How many more base units reach the next step of the ladder from [measured], and that step (1-based); null on the top step. */
export function nextStep(s: LadderRule, measured: number): { tierNo: number; moreQtyBase: number } | null {
  const i = s.tiers.findIndex((t) => t.from_qty_base > measured);
  if (i < 0) return null;
  if (set(s.max_qty_base) && s.tiers[i]!.from_qty_base > s.max_qty_base) return null;
  return { tierNo: i + 1, moreQtyBase: s.tiers[i]!.from_qty_base - measured };
}

/** Every outcome of the prize of a tier with its share in basis points (the weights over their sum; the last entry takes the rounding rest). */
export function prizeShares(t: LadderTier): { prizeNo: number; shareBp: number; entry: LadderPrize }[] {
  const prizes = t.benefits.find((b) => b.kind === "prize")?.prizes ?? [];
  const sum = prizes.reduce((a, p) => a + p.weight, 0);
  if (sum <= 0) return [];
  let used = 0;
  return prizes.map((p, i) => {
    const bp = i === prizes.length - 1 ? 10_000 - used : Math.floor((p.weight * 10_000) / sum);
    used += bp;
    return { prizeNo: i + 1, shareBp: bp, entry: p };
  });
}

/** What the builder warns about before a save: a hole between two tiers, and a tier above `max_qty_base` that can never be reached. */
export function schemeWarnings(s: LadderRule): { code: "hole" | "unreachable"; tierNo: number }[] {
  const out: { code: "hole" | "unreachable"; tierNo: number }[] = [];
  s.tiers.forEach((t, i) => {
    const next = s.tiers[i + 1];
    if (next && set(t.to_qty_base) && next.from_qty_base > t.to_qty_base + 1) out.push({ code: "hole", tierNo: i + 1 });
    if (set(s.max_qty_base) && t.from_qty_base > s.max_qty_base) out.push({ code: "unreachable", tierNo: i + 1 });
  });
  return out;
}

/** A validation entry of the API about the rule (`body.rule.tiers[2].from_qty_base`, code) as the form shows it; null when the entry is about another member. */
export function serverSchemeIssue(pointer: string, code: string | undefined): { tierNo: number | null; code: string } | null {
  if (!/(^|[./])rule([./[]|$)/.test(pointer)) return null;
  const m = /tiers[[/](\d+)/.exec(pointer);
  return { tierNo: m ? Number(m[1]) + 1 : null, code: code ?? "invalid" };
}
