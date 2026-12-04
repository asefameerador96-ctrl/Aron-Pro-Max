import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { describe, expect, it } from "vitest";
import {
  applyLadders, cloneRule, highestFlatCash, LADDER_PRESETS, nextStep, prizePick, prizeShares, schemeErrorKey, schemeWarnings, serverSchemeIssue, tierIndexFor, validateScheme, wireRule,
  type LadderOffer, type LadderRow, type LadderRule, type Ref,
} from "@/lib/admin/offer-scheme";

// Lane promo-engine-2 PART 3: the portal's copy of the ladder rules is held to the SAME golden vectors as the phone and the server
// (contract/fixtures/promo-ladder-vectors.json, made by an integer-only oracle). Dates in the file are Thursdays.
interface Vec {
  skus: Record<string, { refs: Ref[]; unit_price_mtk: number; price_per_qty: number }>;
  offers: Record<string, { id: number; offer_version_id: number; group_code: string; offer_type: string; stacking: string; qualifying: Ref[]; rule: LadderRule }>;
  cases: { name: string; offers: string[]; lines: { sku_id: number; qty_base: number; gross_mtk: number }[]; seed: string | null; day_prior_qty: Record<string, number>; cap_prior_mtk: Record<string, number>; expect: Record<string, unknown>[] }[];
  draws: { seed: string; offer_version_id: number; tier_no: number; weights: number[]; pick: number }[];
  invalid: { name: string; qualifying: Ref[]; rule: LadderRule; index: number; field: string; code: string }[];
}
const vec = JSON.parse(readFileSync(resolve(__dirname, "../../contract/fixtures/promo-ladder-vectors.json"), "utf8")) as Vec;
const n = (v: unknown): number | null => (v === null || v === undefined ? null : Number(v));
const shownWant = (o: Record<string, unknown>): string =>
  `line=${n(o.line_index)} offer=${n(o.offer_id)} v=${n(o.offer_version_id)} kind=${String(o.kind)} sku=${n(o.sku_id)} gift=${n(o.gift_id)} qty=${n(o.qty_base)} value=${n(o.value_mtk)} basis=${n(o.basis_qty_base)} tier=${n(o.tier_no)} prize=${n(o.prize_no)} prior_qty=${n(o.prior_qty_base)} prior_value=${n(o.prior_value_mtk)} price=${n(o.unit_price_mtk)} per=${n(o.price_per_qty)}`;
const shownGot = (r: LadderRow): string =>
  `line=${r.lineIndex} offer=${r.offerId} v=${r.offerVersionId} kind=${r.kind} sku=${r.skuId} gift=${r.giftId} qty=${r.qtyBase} value=${r.valueMtk} basis=${r.basisQtyBase} tier=${r.tierNo} prize=${r.prizeNo} prior_qty=${r.priorQtyBase} prior_value=${r.priorValueMtk} price=${r.unitPriceMtk} per=${r.pricePerQty}`;
const prices = Object.fromEntries(Object.entries(vec.skus).map(([id, s]) => [Number(id), { unitPriceMtk: s.unit_price_mtk, pricePerQty: s.price_per_qty }]));

describe("the ladder rules in the portal against the shared golden vectors", () => {
  it("every case made only of ladders gives the oracle's rows", () => {
    const mine = vec.cases.filter((c) => c.offers.every((k) => vec.offers[k]!.offer_type === "ladder"));
    expect(mine.length).toBeGreaterThanOrEqual(100);
    for (const c of mine) {
      const offers: LadderOffer[] = c.offers.map((k) => { const o = vec.offers[k]!; return { offerId: o.id, offerVersionId: o.offer_version_id, groupCode: o.group_code, additive: o.stacking === "additive", qualifying: o.qualifying, rule: o.rule }; });
      const lines = c.lines.map((l) => ({ skuId: l.sku_id, qtyBase: l.qty_base, grossMtk: l.gross_mtk, refs: vec.skus[String(l.sku_id)]!.refs }));
      const ctx = { seed: c.seed, dayPriorQty: Object.fromEntries(Object.entries(c.day_prior_qty).map(([k, v]) => [Number(k), v])), capPriorMtk: c.cap_prior_mtk, prices };
      expect(applyLadders(offers, lines, ctx).map(shownGot).sort(), c.name).toEqual(c.expect.map(shownWant).sort());
      expect(applyLadders([...offers].reverse(), lines, ctx).map(shownGot).sort(), `${c.name} reversed`).toEqual(c.expect.map(shownWant).sort());
    }
  });

  it("the draw is the oracle's draw", () => {
    expect(vec.draws.length).toBeGreaterThanOrEqual(40);
    for (const d of vec.draws) expect(prizePick(d.seed, d.offer_version_id, d.tier_no, d.weights), d.seed).toBe(d.pick);
    expect(prizePick("not-a-uuid", 1, 1, [1, 2])).toBeNull();
  });

  it("every refused rule is refused with the same tier, member and code", () => {
    expect(vec.invalid.length).toBeGreaterThanOrEqual(20);
    for (const v of vec.invalid) expect(validateScheme(v.rule, v.qualifying), v.name).toEqual({ index: v.index, field: v.field, code: v.code });
  });

  it("every served ladder of the vectors is accepted", () => {
    for (const [k, o] of Object.entries(vec.offers)) if (o.offer_type === "ladder") expect(validateScheme(o.rule, o.qualifying), k).toBeNull();
  });
});

describe("shape presets", () => {
  it("there are thirteen, each a valid ladder once its SKU and gift ids are filled in", () => {
    expect(LADDER_PRESETS.map((p) => p.key)).toEqual(["fixed", "per_block", "min_then_block", "range_then_block", "box_rate", "bonus_goods", "together", "gift", "other_product", "per_dozen", "prize", "day_total", "reward"]);
    for (const p of LADDER_PRESETS) {
      const filled = JSON.parse(JSON.stringify(p.rule).replace(/"(sku_id|gift_id)":0/g, '"$1":7')) as LadderRule;
      expect(validateScheme(filled, []), p.key).toBeNull();
      expect(JSON.stringify(p.rule).includes(":0}") || JSON.stringify(p.rule).includes('_id":0'), p.key).toBe(p.needsIds);
      if (p.needsIds) expect(validateScheme(p.rule, [])?.code, p.key).toBe("benefit_shape");
    }
  });

  it("the fixed ladder with the vendor's numbers: 220 sticks give 40.00, 400 sticks still 40.00, 29 nothing", () => {
    const rule = LADDER_PRESETS[0]!.rule;
    const offer: LadderOffer = { offerId: 1, offerVersionId: 1, groupCode: "BDA", additive: false, qualifying: [], rule };
    const cashOf = (q: number) => applyLadders([offer], [{ skuId: 1, qtyBase: q, grossMtk: q * 5200, refs: [] }]).reduce((a, r) => a + r.valueMtk, 0);
    expect([29, 30, 220, 400, 10_000].map(cashOf)).toEqual([0, 5000, 40_000, 40_000, 1_800_000]);
    expect(tierIndexFor(rule, 400)).toBe(3);
    expect(nextStep(rule, 400)).toEqual({ tierNo: 5, moreQtyBase: 40 });
    expect(nextStep(rule, 20_000)).toBeNull();
    expect(highestFlatCash(rule)).toBe(1_800_000);
  });

  it("a clone is its own object and the wire rule carries no member the contract does not know", () => {
    const copy = cloneRule(LADDER_PRESETS[0]!.rule);
    copy.tiers[0]!.from_qty_base = 31;
    expect(LADDER_PRESETS[0]!.rule.tiers[0]!.from_qty_base).toBe(30);
    const sent = wireRule({ ...copy, memo_label_en: "  ", tiers: [{ ...copy.tiers[0]!, block_qty_base: 5, benefits: [{ kind: "cash", amount_mtk: 1000, qty: 9 }] }] });
    expect(sent.memo_label_en).toBeNull();
    expect(sent.tiers[0]).toEqual({ from_qty_base: 31, to_qty_base: 59, kind: "flat", block_qty_base: null, benefits: [{ kind: "cash", amount_mtk: 1000 }] });
  });
});

describe("what the preview adds to the server's answer", () => {
  it("prize outcomes carry their share in basis points and add up to the whole", () => {
    const tier = LADDER_PRESETS.find((p) => p.key === "prize")!.rule.tiers[0]!;
    const shares = prizeShares(tier);
    expect(shares.map((s) => s.shareBp)).toEqual([7500, 2100, 400]);
    expect(shares.reduce((a, s) => a + s.shareBp, 0)).toBe(10_000);
    expect(prizeShares(LADDER_PRESETS[0]!.rule.tiers[0]!)).toEqual([]);
  });

  it("a hole between tiers and a tier above the ceiling are warned about, never refused", () => {
    const rule = cloneRule(LADDER_PRESETS[0]!.rule);
    rule.tiers[1]!.from_qty_base = 70;
    rule.max_qty_base = 5000;
    expect(validateScheme(rule, [])).toBeNull();
    expect(schemeWarnings(rule)).toEqual([{ code: "hole", tierNo: 1 }, { code: "unreachable", tierNo: 9 }]);
  });

  it("a code the form has no sentence for falls back to the general one", () => {
    expect(schemeErrorKey("tier_overlap")).toBe("lad.err.tier_overlap");
    expect(schemeErrorKey("something_new")).toBe("lad.err.invalid");
  });
});

describe("the rule card and the server's refusals", () => {
  it("one line per step: a flat step, a rate step, free goods, a gift and a prize draw", async () => {
    const { ladderLines } = await import("@/lib/admin/offer-scheme-view");
    const fixed = ladderLines("en", { ...cloneRule(LADDER_PRESETS[0]!.rule), cap: { limit_mtk: 1_800_000 }, memo_label_en: "BDA" }, () => "x");
    expect(fixed.steps[3]).toMatch(/^220 to 439: Tk 40(\.0+)? cash$/);
    expect(fixed.steps[8]).toMatch(/^10,000 and above: /);
    expect(fixed.head.join(" | ")).toMatch(/^All these products on one memo together \| at most Tk 1,800(\.0+)? per outlet per day \| memo label: BDA$/);
    const dozen = ladderLines("en", LADDER_PRESETS.find((p) => p.key === "per_dozen")!.rule, (id) => `SKU ${id}`);
    expect(dozen.steps).toEqual(["36 and above: SKU 0 free, 1 for every 12"]);
    const prize = ladderLines("bn", LADDER_PRESETS.find((p) => p.key === "prize")!.rule, () => "x");
    expect(prize.steps[0]).toBe("২০ থেকে ৩৯: ৩টি ফলাফলের পুরস্কার ড্র");
    const gift = ladderLines("en", LADDER_PRESETS.find((p) => p.key === "gift")!.rule, () => "x");
    expect(gift.steps[0]).toBe("60 to 99: gift no. 0, 1");
  });

  it("an entry of the API about the rule is named by its step; an entry about another member is not the rule's", () => {
    expect(serverSchemeIssue("body.rule.tiers[2].from_qty_base", "tier_overlap")).toEqual({ tierNo: 3, code: "tier_overlap" });
    expect(serverSchemeIssue("body.rule", "gift_not_found")).toEqual({ tierNo: null, code: "gift_not_found" });
    expect(serverSchemeIssue("/rule/tiers/0/benefits", "benefit_shape")).toEqual({ tierNo: 1, code: "benefit_shape" });
    expect(serverSchemeIssue("body.title_en", "required")).toBeNull();
    expect(schemeErrorKey("gift_not_found")).toBe("lad.err.gift_not_found");
  });
});
