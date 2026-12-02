import { describe, expect, it } from "vitest";
import { deriveUnits, diffPatch, emptyForm, formFromOffer, ruleOf, serverErrorKey, validateForm, type Offer, type OfferForm, type OfferSkuUnit } from "@/lib/admin/offers";
import { comboLines, comboRepeat, memoCondition, valueText } from "@/lib/admin/offers-view";

// Combo (contract 1.38.0, D-PROMO-COMBO-01): a whole-memo offer whose condition is a list of SKUs with quantities bought together.
const P20: OfferSkuUnit = { sku_id: 2, base_unit: "stick", pack_factor: 20, field_unit: "pack" };
const P10: OfferSkuUnit = { sku_id: 5, base_unit: "stick", pack_factor: 10, field_unit: "pack" };
const unitOf = (id: number) => (id === 2 ? P20 : id === 5 ? P10 : undefined);
const UUID = "11111111-1111-4111-8111-111111111111";
const REASON = "Owner asked for this change";

const combo = (over: Partial<OfferForm> = {}): OfferForm => ({
  ...emptyForm(), code: "COMBO-1", title_en: "Combo offer", valid_from: "2026-12-01", valid_to: "2026-12-31", reason: "Owner asked for this offer",
  level: "memo", comboMode: true, offer_type: "pct_discount", percent: "10",
  combo: [{ sku: "5", qty: "2" }, { sku: "2", qty: "1" }], ...over,
});
const check = (f: OfferForm) => validateForm(f, deriveUnits(f, unitOf), "create");

const stored = (over: Partial<Offer> = {}): Offer =>
  ({
    id: 1, code: "C", group_code: "C", offer_type: "pct_discount", level: "memo", title_en: "T", valid_from: "2026-12-01", valid_to: "2026-12-31", qualifying: [], scope: [], stacking: "exclusive",
    status: "draft", version: 1, sku_units: [P20, P10], threshold_qty_base: null, discount_bp: 1000, discount_mtk_per_unit: null, reward_sku_id: null, reward_qty_base: null, tiers: [], cross_sku: false,
    min_memo_value_mtk: null, combo: [{ sku_id: 2, qty_base: 20 }, { sku_id: 5, qty_base: 20 }], per_set: false, max_sets: null, ...over,
  }) as Offer;

describe("Combo in the form", () => {
  it("a percent combo sends the items in base units ordered by SKU, level memo and no threshold", () => {
    const r = check(combo());
    expect(r.errors).toEqual([]);
    expect(r.body).toMatchObject({ level: "memo", offer_type: "pct_discount", discount_bp: 1000, threshold_qty_base: null, qualifying: [] });
    expect(r.body!.combo).toEqual([{ sku_id: 2, qty_base: 20 }, { sku_id: 5, qty_base: 20 }]);
    expect(r.body!.min_memo_value_mtk).toBeUndefined();
    expect(r.body!.per_set).toBeUndefined();
    expect(r.body!.max_sets).toBeUndefined();
  });

  it("an amount is per set; free goods need the reward SKU and quantity but no bought block", () => {
    const amt = check(combo({ offer_type: "amount_per_unit", perUnit: "50", percent: "" }));
    expect(amt.errors).toEqual([]);
    expect(amt.body!.discount_mtk_per_unit).toBe(50_000);
    const free = check(combo({ offer_type: "free_qty", rewardSku: "5", rewardQty: "1", percent: "" }));
    expect(free.errors).toEqual([]);
    expect(free.body).toMatchObject({ offer_type: "free_qty", reward_sku_id: 5, reward_qty_base: 10, threshold_qty_base: null });
    expect(free.body!.cross_sku).toBeUndefined();
    expect(check(combo({ offer_type: "free_qty", rewardSku: "", rewardQty: "", percent: "" })).errors.map((e) => e.field)).toEqual(["rewardSku", "rewardQty"]);
  });

  it("per set sends per_set and max_sets; it needs a whole number from 1 to 1000", () => {
    expect(check(combo({ perSet: true, maxSets: "3" })).body).toMatchObject({ per_set: true, max_sets: 3 });
    expect(check(combo({ perSet: true, maxSets: "" })).errors).toEqual([{ field: "maxSets", code: "required" }]);
    for (const bad of ["0", "1001", "2.5", "x"]) expect(check(combo({ perSet: true, maxSets: bad })).errors).toEqual([{ field: "maxSets", code: "max_sets" }]);
    // a stale max_sets without per set is never sent
    expect(check(combo({ perSet: false, maxSets: "3" })).body!.max_sets).toBeUndefined();
  });

  it("refuses one item, a repeated SKU, a missing SKU or quantity, each on its own field", () => {
    expect(check(combo({ combo: [{ sku: "2", qty: "1" }] })).errors).toEqual([{ field: "combo", code: "combo_items" }]);
    expect(check(combo({ combo: [{ sku: "2", qty: "1" }, { sku: "2", qty: "2" }] })).errors).toEqual([{ field: "combo.1.sku", code: "combo_dup" }]);
    expect(check(combo({ combo: [{ sku: "", qty: "1" }, { sku: "2", qty: "1" }] })).errors).toEqual([{ field: "combo.0.sku", code: "required" }]);
    expect(check(combo({ combo: [{ sku: "5", qty: "" }, { sku: "2", qty: "1" }] })).errors).toEqual([{ field: "combo.0.qty", code: "required" }]);
    expect(check(combo({ combo: [{ sku: "5", qty: "1.5" }, { sku: "2", qty: "1" }] })).errors).toEqual([{ field: "combo.0.qty", code: "invalid" }]);
  });

  it("a combo is not sent when the level is not memo, and never carries qualifying products", () => {
    expect(check(combo({ level: "line", comboMode: true })).body!.combo).toBeUndefined();
    expect(check(combo({ qualifying: [{ product_level: "sku", product_id: 2 }] })).body!.qualifying).toEqual([]);
  });
});

describe("Combo round trip: open and save changes nothing", () => {
  const cases: [string, Offer][] = [
    ["a percent combo", stored()],
    ["an amount combo per set", stored({ offer_type: "amount_per_unit", discount_bp: null, discount_mtk_per_unit: 50_000, per_set: true, max_sets: 3 })],
    ["a free-goods combo", stored({ offer_type: "free_qty", discount_bp: null, reward_sku_id: 5, reward_qty_base: 10 })],
    ["a combo whose item is not a whole number of packs", stored({ combo: [{ sku_id: 2, qty_base: 25 }, { sku_id: 5, qty_base: 20 }] })],
    ["a combo of three with the SKUs out of order", stored({ combo: [{ sku_id: 5, qty_base: 20 }, { sku_id: 2, qty_base: 40 }, { sku_id: 9, qty_base: 3 }] })],
  ];
  for (const [name, o] of cases) {
    it(name, () => {
      const f = formFromOffer(o, unitOf);
      expect(f.comboMode).toBe(true);
      const r = check({ ...f, reason: REASON });
      expect(r.errors).toEqual([]);
      expect(diffPatch(ruleOf(o), r.body!, UUID)).toBeNull();
    });
  }

  it("opens each item in the unit of its own SKU, and an item that is not a whole number of packs in base units", () => {
    const f = formFromOffer(stored({ combo: [{ sku_id: 2, qty_base: 25 }, { sku_id: 5, qty_base: 20 }] }), unitOf);
    expect(f.combo).toEqual([{ sku: "2", qty: "25", inBase: true }, { sku: "5", qty: "2" }]);
    expect(formFromOffer(stored(), unitOf).combo).toEqual([{ sku: "2", qty: "1" }, { sku: "5", qty: "2" }]);
  });

  it("a plain memo or line offer opens with no combo", () => {
    const f = formFromOffer(stored({ combo: [], min_memo_value_mtk: 1_000_000 }), unitOf);
    expect(f.comboMode).toBe(false); expect(f.combo).toEqual([]); expect(f.perSet).toBe(false); expect(f.maxSets).toBe("");
  });
});

describe("Combo edits send only what changed", () => {
  const o = stored();
  const edit = (patch: Partial<OfferForm>) => diffPatch(ruleOf(o), check({ ...formFromOffer(o, unitOf), reason: REASON, ...patch }).body!, UUID);

  it("a changed quantity or an added item sends the whole new list", () => {
    expect(edit({ combo: [{ sku: "2", qty: "2" }, { sku: "5", qty: "2" }] })).toMatchObject({ combo: [{ sku_id: 2, qty_base: 40 }, { sku_id: 5, qty_base: 20 }] });
    expect(edit({ combo: [{ sku: "2", qty: "1" }, { sku: "5", qty: "2" }, { sku: "9", qty: "1" }] })).toMatchObject({ combo: [{ sku_id: 2, qty_base: 20 }, { sku_id: 5, qty_base: 20 }, { sku_id: 9, qty_base: 1 }] });
  });

  it("turning per set on sends per_set and max_sets, turning it off sends false and null", () => {
    expect(edit({ perSet: true, maxSets: "4" })).toMatchObject({ per_set: true, max_sets: 4 });
    const per = stored({ per_set: true, max_sets: 4 });
    const off = diffPatch(ruleOf(per), check({ ...formFromOffer(per, unitOf), perSet: false, maxSets: "", reason: REASON }).body!, UUID);
    expect(off).toMatchObject({ per_set: false, max_sets: null });
  });

  it("switching the combo off sends combo null and the memo threshold the offer then needs", () => {
    const r = check({ ...formFromOffer(o, unitOf), comboMode: false, combo: [], memoMin: "1000", reason: REASON });
    expect(r.errors).toEqual([]);
    expect(diffPatch(ruleOf(o), r.body!, UUID)).toMatchObject({ combo: null, min_memo_value_mtk: 1_000_000 });
  });
});

describe("Combo display and server errors", () => {
  const names: Record<number, string> = { 2: "Odd 20", 5: "MaxR 10" };
  it("shows the benefit, the items with their units and how often it applies", () => {
    expect(valueText("en", stored())).toBe("10.00% off the combo items");
    expect(valueText("en", stored({ offer_type: "amount_per_unit", discount_bp: null, discount_mtk_per_unit: 50_000 }))).toContain("per complete set");
    expect(valueText("en", stored({ offer_type: "free_qty", discount_bp: null, reward_sku_id: 5, reward_qty_base: 10 }))).toContain("free with the combo");
    expect(comboLines("en", stored(), (id) => names[id] ?? `#${id}`)).toEqual(["Odd 20: 1 packet(s) (20 stick(s))", "MaxR 10: 2 packet(s) (20 stick(s))"]);
    expect(comboRepeat("en", stored())).toBe("The benefit applies once to a complete set");
    expect(comboRepeat("en", stored({ per_set: true, max_sets: 3 }))).toBe("The benefit applies once per complete set, at most 3 sets");
    expect(comboRepeat("en", stored({ combo: [] }))).toBe("");
    expect(memoCondition("en", stored())).toBe("");
  });

  it("every combo error code of the server has a message of its own", () => {
    for (const c of ["requires_memo_level", "combo_too_few", "combo_too_many", "duplicate", "not_applicable_with_combo", "required_with_per_set", "not_applicable_without_per_set"]) {
      expect(serverErrorKey(c)).toBe(`disc.srv.${c}`);
    }
  });
});
