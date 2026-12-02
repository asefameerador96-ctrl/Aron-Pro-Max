import { describe, expect, it } from "vitest";
import { deriveUnits, diffPatch, emptyForm, formFromOffer, ruleOf, validateForm, type Offer, type OfferForm, type OfferSkuUnit } from "@/lib/admin/offers";

// Cross-SKU free goods (contract 1.36.0, D-PROMO-MECH-01): the form's "different product" box is the wire member `cross_sku`; an edit sends it only when it changed, and a boolean, never null.
const P20: OfferSkuUnit = { sku_id: 2, base_unit: "stick", pack_factor: 20, field_unit: "pack" };
const P10: OfferSkuUnit = { sku_id: 3, base_unit: "stick", pack_factor: 10, field_unit: "pack" };
const unitOf = (id: number) => (id === 2 ? P20 : id === 3 ? P10 : undefined);

const free = (over: Partial<OfferForm> = {}): OfferForm => ({
  ...emptyForm(), code: "CROSS-1", title_en: "Buy A get B", valid_from: "2026-12-01", valid_to: "2026-12-31", reason: "Owner asked for this offer",
  offer_type: "free_qty", qualifying: [{ product_level: "sku", product_id: 2 }], threshold: "1", rewardSku: "3", rewardQty: "2", ...over,
});
const check = (f: OfferForm) => validateForm(f, deriveUnits(f, unitOf), "create");

const stored = (over: Partial<Offer> = {}): Offer =>
  ({
    id: 1, code: "C", group_code: "C", offer_type: "free_qty", level: "line", title_en: "T", valid_from: "2026-12-01", valid_to: "2026-12-31", qualifying: [{ product_level: "sku", product_id: 2 }], scope: [],
    stacking: "exclusive", status: "draft", version: 1, sku_units: [P20, P10], threshold_qty_base: 20, reward_sku_id: 3, reward_qty_base: 20, discount_bp: null, discount_mtk_per_unit: null, tiers: [], cross_sku: true, ...over,
  }) as Offer;

describe("cross-SKU free goods in the form", () => {
  it("the box sends cross_sku true, in base units for the reward SKU's own pack", () => {
    const r = check(free({ crossSku: true }));
    expect(r.errors).toEqual([]);
    expect(r.body!.cross_sku).toBe(true);
    expect(r.body!.reward_sku_id).toBe(3);
    expect(r.body!.reward_qty_base).toBe(20); // 2 packs of 10
    expect(r.body!.threshold_qty_base).toBe(20); // 1 pack of 20
  });

  it("an unchecked box, or any other offer type, sends no cross_sku member", () => {
    expect(check(free()).body!.cross_sku).toBeUndefined();
    expect(check(free({ offer_type: "pct_discount", percent: "5", crossSku: true })).body!.cross_sku).toBeUndefined();
  });

  it("an existing cross-SKU offer opens with the box checked and round-trips to the same wire rule", () => {
    const o = stored();
    const f = formFromOffer(o, unitOf);
    expect(f.crossSku).toBe(true);
    expect(ruleOf(o).cross_sku).toBe(true);
    expect(ruleOf(stored({ cross_sku: false })).cross_sku).toBeUndefined();
    const back = check({ ...f, reason: "Owner asked for this offer" });
    expect(back.errors).toEqual([]);
    expect(diffPatch(ruleOf(o), back.body!, "11111111-1111-4111-8111-111111111111")).toBeNull();
  });

  it("an edit sends cross_sku only when it changed, and false (not null) when it is turned off", () => {
    const o = stored();
    const off = check({ ...formFromOffer(o, unitOf), crossSku: false, reason: "Owner asked for this change" });
    const patch = diffPatch(ruleOf(o), off.body!, "11111111-1111-4111-8111-111111111111");
    expect(patch).toMatchObject({ cross_sku: false });
    const plain = stored({ cross_sku: false });
    const on = check({ ...formFromOffer(plain, unitOf), crossSku: true, reason: "Owner asked for this change" });
    expect(diffPatch(ruleOf(plain), on.body!, "11111111-1111-4111-8111-111111111111")).toMatchObject({ cross_sku: true });
    // a type change away from free goods drops the member too
    const toPct = check({ ...formFromOffer(o, unitOf), offer_type: "pct_discount", percent: "5", reason: "Owner asked for this change" });
    expect(diffPatch(ruleOf(o), toPct.body!, "11111111-1111-4111-8111-111111111111")).toMatchObject({ cross_sku: false });
  });
});
