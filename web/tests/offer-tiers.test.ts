import { describe, expect, it } from "vitest";
import {
  deriveUnits, diffPatch, emptyForm, formFromOffer, reunit, ruleOf, serverErrorKey, serverField, unitCtx, validateForm,
  type Offer, type OfferForm, type OfferSkuUnit,
} from "@/lib/admin/offers";
import { tierLines, valueText } from "@/lib/admin/offers-view";

// Quantity tiers (contract 1.32.0, D-PROMO-SLAB-01): the form maps tier rows to ordered wire tiers in base units.
const P20: OfferSkuUnit = { sku_id: 2, base_unit: "stick", pack_factor: 20, field_unit: "pack" };
const P10: OfferSkuUnit = { sku_id: 1, base_unit: "stick", pack_factor: 10, field_unit: "pack" };

const base = (over: Partial<OfferForm> = {}): OfferForm => ({ ...emptyForm(), code: "RAM-1", title_en: "Ramadan", valid_from: "2026-11-01", valid_to: "2026-11-30", reason: "Owner asked for this offer", qualifying: [{ product_level: "sku", product_id: 2 }], ...over });
const fieldsOf = (r: ReturnType<typeof validateForm>) => r.errors.map((e) => `${e.field}:${e.code}`);
const unitOf = (id: number) => (id === 2 ? P20 : undefined);
const units = () => deriveUnits(base(), unitOf);
const check = (f: OfferForm) => validateForm(f, units(), "create");

const stored = (over: Partial<Offer> = {}): Offer =>
  ({
    id: 1, code: "A", group_code: "A", offer_type: "pct_discount", level: "line", title_en: "T", valid_from: "2026-11-01", valid_to: "2026-11-30", qualifying: [{ product_level: "sku", product_id: 2 }], scope: [], stacking: "exclusive",
    status: "draft", version: 1, sku_units: [P20], discount_bp: null,
    tiers: [{ from_qty_base: 20, to_qty_base: 59, discount_bp: 100 }, { from_qty_base: 60, to_qty_base: null, discount_bp: 300 }], ...over,
  }) as Offer;

describe("quantity tiers in the form", () => {
  it("a percent tier list becomes ordered tiers in base units, each ending one before the next, the last open", () => {
    const r = check(base({ offer_type: "pct_discount", tiers: [{ from: "1", benefit: "1" }, { from: "3", benefit: "3.5" }, { from: "5", benefit: "5" }] }));
    expect(r.errors).toEqual([]);
    expect(r.body!.tiers).toEqual([
      { from_qty_base: 20, to_qty_base: 59, discount_bp: 100 },
      { from_qty_base: 60, to_qty_base: 99, discount_bp: 350 },
      { from_qty_base: 100, to_qty_base: null, discount_bp: 500 },
    ]);
    expect(r.body!.discount_bp).toBeNull(); // a tiered offer carries no flat rate and no threshold
    expect(r.body!.threshold_qty_base).toBeNull();
  });

  it("per-unit tiers divide exactly into milli-taka per stick; free-goods tiers carry the reward per block", () => {
    const per = check(base({ offer_type: "amount_per_unit", tiers: [{ from: "2", benefit: "2" }, { from: "4", benefit: "5" }] }));
    expect(per.body!.tiers).toEqual([{ from_qty_base: 40, to_qty_base: 79, discount_mtk_per_unit: 100 }, { from_qty_base: 80, to_qty_base: null, discount_mtk_per_unit: 250 }]);
    expect(check(base({ offer_type: "amount_per_unit", tiers: [{ from: "1", benefit: "0.001" }] })).errors).toEqual([{ field: "tiers.0.benefit", code: "not_exact" }]);
    const free = deriveUnits(base({ rewardSku: "2" }), unitOf);
    const f = validateForm(base({ offer_type: "free_qty", threshold: "2", rewardSku: "2", tiers: [{ from: "2", benefit: "1" }, { from: "4", benefit: "2" }] }), free, "create");
    expect(f.errors).toEqual([]);
    expect(f.body!.threshold_qty_base).toBe(40);
    expect(f.body!.reward_qty_base).toBeNull();
    expect(f.body!.tiers).toEqual([{ from_qty_base: 40, to_qty_base: 79, reward_qty_base: 20 }, { from_qty_base: 80, to_qty_base: null, reward_qty_base: 40 }]);
  });

  it("a row that does not start above the one before, or is not a number, is refused on its own field; a flat offer sends no tiers", () => {
    expect(fieldsOf(check(base({ offer_type: "pct_discount", tiers: [{ from: "3", benefit: "1" }, { from: "3", benefit: "2" }] })))).toEqual(["tiers.1.from:tier_order"]);
    expect(fieldsOf(check(base({ offer_type: "pct_discount", tiers: [{ from: "", benefit: "" }] })))).toEqual(["tiers.0.from:required", "tiers.0.benefit:required"]);
    expect(fieldsOf(check(base({ offer_type: "pct_discount", tiers: [{ from: "1.5", benefit: "x" }] })))).toEqual(["tiers.0.from:invalid", "tiers.0.benefit:invalid"]);
    const flat = check(base({ offer_type: "pct_discount", percent: "5" }));
    expect(flat.body!.discount_bp).toBe(500);
    expect("tiers" in flat.body!).toBe(false);
  });

  it("an existing tiered offer opens in field units and round-trips to the same wire tiers; an edit sends only the tiers when only they changed", () => {
    const o = stored();
    const form = formFromOffer(o, unitOf);
    expect(form.tiers).toEqual([{ from: "1", benefit: "1.00" }, { from: "3", benefit: "3.00" }]);
    const back = validateForm({ ...form, reason: "Owner asked for this offer" }, units(), "edit");
    expect(back.errors).toEqual([]);
    expect(back.body!.tiers).toEqual(ruleOf(o).tiers);
    expect(diffPatch(ruleOf(o), back.body!, "u-1")).toBeNull();
    const edited = validateForm({ ...form, tiers: [{ from: "1", benefit: "1" }, { from: "4", benefit: "3" }], reason: "Owner asked for this offer" }, units(), "edit");
    const patch = diffPatch(ruleOf(o), edited.body!, "u-2") as Record<string, unknown>;
    expect(Object.keys(patch).sort()).toEqual(["change_reason", "request_uuid", "tiers"]);
    expect(patch.tiers).toEqual([{ from_qty_base: 20, to_qty_base: 79, discount_bp: 100 }, { from_qty_base: 80, to_qty_base: null, discount_bp: 300 }]);
    // a start that is not a whole number of packs opens ALL starts in base units, never truncated
    const odd = formFromOffer(stored({ tiers: [{ from_qty_base: 25, to_qty_base: 59, discount_bp: 100 }, { from_qty_base: 60, to_qty_base: null, discount_bp: 300 }] }), unitOf);
    expect(odd.tiers.map((r) => r.from)).toEqual(["25", "60"]);
    expect(odd.inBase.tiers).toBe(true);
  });

  it("switching the tiers off sends tiers null and the flat rate; a change of pack size keeps each tier's base value", () => {
    const flatBody = validateForm(base({ offer_type: "pct_discount", percent: "2" }), units(), "edit").body!;
    const patch = diffPatch(ruleOf(stored()), flatBody, "u-3") as Record<string, unknown>;
    expect(patch.tiers).toBeNull();
    expect(patch.discount_bp).toBe(200);
    const prev = base({ offer_type: "pct_discount", tiers: [{ from: "2", benefit: "1" }] });
    const moved = reunit(prev, prev, { qualifying: unitCtx([P20]), reward: null }, { qualifying: unitCtx([P10]), reward: null });
    expect(moved.tiers[0]!.from).toBe("4"); // 2 packets of 20 = 40 sticks = 4 packets of 10
  });
});

describe("quantity tiers on screen", () => {
  it("the detail lists one line per tier, the last open-ended, in the field unit and in Bangla", () => {
    const o = stored({ tiers: [{ from_qty_base: 20, to_qty_base: 59, discount_bp: 100 }, { from_qty_base: 60, to_qty_base: null, discount_bp: 350 }] });
    expect(valueText("en", o)).toBe("2 quantity tiers");
    expect(tierLines("en", o)).toEqual(["1 packet(s) (20 stick(s)) to 2 packet(s) + 19 stick(s) (59 stick(s)): 1.00% off", "3 packet(s) (60 stick(s)) and above: 3.50% off"]);
    expect(tierLines("bn", o)[1]).toContain("বা তার বেশি");
    expect(tierLines("en", stored({ tiers: [] }))).toEqual([]);
  });

  it("a server pointer inside a tier names the tiers section", () => {
    expect(serverField("body.tiers[1].from_qty_base")).toBe("tiers");
    expect(serverField("body.qualifying[0]")).toBe("qualifying");
    expect(serverField("body.discount_bp")).toBe("discount_bp");
    expect(serverErrorKey("tier_overlap")).toBe("disc.srv.tier_overlap");
  });
});
