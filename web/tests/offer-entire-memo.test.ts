import { describe, expect, it } from "vitest";
import { deriveUnits, diffPatch, emptyForm, formFromOffer, reunit, ruleOf, serverErrorKey, validateForm, type Offer, type OfferForm, type OfferSkuUnit } from "@/lib/admin/offers";
import { memoCondition, valueText } from "@/lib/admin/offers-view";

// Entire Memo (contract 1.36.0, D-PROMO-MECH-01): a memo-level offer is a percent or an amount off the whole memo once a memo quantity and/or value is met.
const P20: OfferSkuUnit = { sku_id: 2, base_unit: "stick", pack_factor: 20, field_unit: "pack" };
const unitOf = (id: number) => (id === 2 ? P20 : undefined);

const memo = (over: Partial<OfferForm> = {}): OfferForm => ({
  ...emptyForm(), code: "MEMO-1", title_en: "Big memo", valid_from: "2026-12-01", valid_to: "2026-12-31", reason: "Owner asked for this offer",
  level: "memo", offer_type: "pct_discount", percent: "5", memoMin: "1000", ...over,
});
const check = (f: OfferForm) => validateForm(f, deriveUnits(f, unitOf), "create");

const stored = (over: Partial<Offer> = {}): Offer =>
  ({
    id: 1, code: "M", group_code: "M", offer_type: "pct_discount", level: "memo", title_en: "T", valid_from: "2026-12-01", valid_to: "2026-12-31", qualifying: [], scope: [], stacking: "exclusive",
    status: "draft", version: 1, sku_units: [], threshold_qty_base: null, discount_bp: 500, discount_mtk_per_unit: null, reward_sku_id: null, reward_qty_base: null, tiers: [], cross_sku: false,
    min_memo_value_mtk: 1_000_000, ...over,
  }) as Offer;

describe("Entire Memo in the form", () => {
  it("a percent off the memo with a value threshold sends level memo and min_memo_value_mtk in milli-taka", () => {
    const r = check(memo());
    expect(r.errors).toEqual([]);
    expect(r.body).toMatchObject({ level: "memo", offer_type: "pct_discount", discount_bp: 500, min_memo_value_mtk: 1_000_000, threshold_qty_base: null });
  });

  it("a quantity threshold counts in the qualifying unit; both thresholds can be given", () => {
    const f = memo({ memoMin: "", threshold: "5", qualifying: [{ product_level: "sku", product_id: 2 }] });
    const r = check(f);
    expect(r.errors).toEqual([]);
    expect(r.body!.threshold_qty_base).toBe(100);
    expect(r.body!.min_memo_value_mtk).toBeUndefined();
    expect(check({ ...f, memoMin: "400" }).body).toMatchObject({ threshold_qty_base: 100, min_memo_value_mtk: 400_000 });
  });

  it("an amount off the memo is the WHOLE amount, never per unit", () => {
    const r = check(memo({ offer_type: "amount_per_unit", perUnit: "50", percent: "", qualifying: [{ product_level: "sku", product_id: 2 }] }));
    expect(r.errors).toEqual([]);
    expect(r.body!.discount_mtk_per_unit).toBe(50_000);
  });

  it("needs a threshold, a free-goods type is refused, and a bad value is refused on its own field", () => {
    expect(check(memo({ memoMin: "" })).errors).toEqual([{ field: "threshold", code: "required" }]);
    expect(check(memo({ offer_type: "free_qty", rewardSku: "2", threshold: "1", rewardQty: "1" })).errors).toEqual([{ field: "level", code: "memo_type" }]);
    expect(check(memo({ memoMin: "abc" })).errors).toEqual([{ field: "memoMin", code: "invalid" }]);
    expect(check(memo({ memoMin: "0" })).errors).toEqual([{ field: "memoMin", code: "invalid" }]);
  });

  it("a line-level offer sends no memo value, and tiers are not sent at memo level", () => {
    expect(check(memo({ level: "line", memoMin: "1000" })).body!.min_memo_value_mtk).toBeUndefined();
    expect(check(memo({ tiers: [{ from: "1", benefit: "5" }] })).body!.tiers).toBeUndefined();
  });

  it("an existing memo offer opens with its value in taka, round-trips, and an edit sends only what changed", () => {
    const o = stored();
    const f = formFromOffer(o, unitOf);
    expect(f.memoMin).toBe("1000");
    const same = check({ ...f, reason: "Owner asked for this change" });
    expect(same.errors).toEqual([]);
    expect(diffPatch(ruleOf(o), same.body!, "11111111-1111-4111-8111-111111111111")).toBeNull();
    const raised = check({ ...f, memoMin: "2000", reason: "Owner asked for this change" });
    expect(diffPatch(ruleOf(o), raised.body!, "11111111-1111-4111-8111-111111111111")).toMatchObject({ min_memo_value_mtk: 2_000_000 });
    // a threshold edit on a percent memo offer IS sent (the member belongs to the memo level)
    const withQty = check({ ...f, threshold: "3", reason: "Owner asked for this change", qualifying: [{ product_level: "sku", product_id: 2 }] });
    expect(diffPatch(ruleOf(o), withQty.body!, "11111111-1111-4111-8111-111111111111")).toMatchObject({ threshold_qty_base: 60 });
    // moving to a line-level offer drops the memo value
    const line = check({ ...f, level: "line", reason: "Owner asked for this change" });
    expect(diffPatch(ruleOf(o), line.body!, "11111111-1111-4111-8111-111111111111")).toMatchObject({ level: "line", min_memo_value_mtk: null });
  });
});

describe("Entire Memo amount round trip with a known pack", () => {
  const amountMemo = () => stored({ offer_type: "amount_per_unit", discount_bp: null, discount_mtk_per_unit: 50_000, min_memo_value_mtk: 1_000_000, qualifying: [{ product_level: "sku", product_id: 2 }], sku_units: [P20] });
  it("opens with the whole amount (Tk 50), not multiplied by the pack, and a title-only edit sends no amount", () => {
    const o = amountMemo();
    const f = formFromOffer(o, unitOf);
    expect(f.perUnit).toBe("50");
    const r = check({ ...f, title_en: "New title", reason: "Owner asked for this change" });
    expect(r.errors).toEqual([]);
    expect(r.body!.discount_mtk_per_unit).toBe(50_000);
    expect(diffPatch(ruleOf(o), r.body!, "11111111-1111-4111-8111-111111111111")).toEqual(expect.not.objectContaining({ discount_mtk_per_unit: expect.anything() }));
  });
  it("a pack-size change of the qualifying list never rescales a memo amount", () => {
    const f = memo({ offer_type: "amount_per_unit", perUnit: "50", percent: "" });
    const before = deriveUnits(f, unitOf);
    const g = { ...f, qualifying: [{ product_level: "sku" as const, product_id: 2 }] };
    const out = reunit(g, f, before, deriveUnits(g, unitOf));
    expect(out.perUnit).toBe("50");
  });
});

describe("Entire Memo on screen", () => {
  it("the value line says the whole memo, in English and Bangla, and the condition names both thresholds", () => {
    const o = stored({ threshold_qty_base: 100, qualifying: [{ product_level: "sku", product_id: 2 }], sku_units: [P20] });
    expect(valueText("en", o)).toBe("5.00% off the whole memo");
    expect(valueText("bn", o)).toContain("পুরো মেমো");
    expect(valueText("en", stored({ offer_type: "amount_per_unit", discount_bp: null, discount_mtk_per_unit: 50_000 }))).toContain("off the whole memo");
    const when = memoCondition("en", o);
    expect(when).toContain("5 packet(s)"); expect(when).toContain("and"); expect(when).toContain("of qualifying products");
    expect(memoCondition("en", stored({ level: "line" }))).toBe("");
  });

  it("the server's memo-level codes have a message of their own", () => {
    for (const c of ["required_at_memo_level", "not_supported_at_memo_level", "not_applicable_at_memo_level", "not_a_boolean"]) expect(serverErrorKey(c)).toBe(`disc.srv.${c}`);
  });
});
