// Outlet audiences (lane audience-rules; contract 1.57.0): who may open the section, the rule form (validation, units, the sentence of a condition
// in English and Bangla), the months of a window, the figures of a member, the server answers, and the audience node of a programme's scope.
import { describe, expect, it } from "vitest";
import {
  AUDIENCE_KEY_RE, AUDIENCE_SERVER_CODES, REFUSAL_CODES, RULE_WIDE_CODES, attachable, audienceAccess, audienceErrorKey, audienceField, canReadAudiences, canWriteAudiences, choiceLabel, choiceOf,
  emptyAudienceForm, entryUnitWord, evidenceFigures, formFromVersion, leafSentence, leafThresholdBase, leafUnits, monthLabel, refusalKey, reunitLeaf, ruleOfForm, runState, sameContent,
  validateAudienceForm, windowMonths, type AudienceForm, type AudienceLeafForm, type AudienceRefs, type AudienceVersion,
} from "@/lib/admin/audiences";
import { moduleOfApiPath, moduleOfPage } from "@/lib/admin/modules";
import { emptyForm, formFromOffer, ruleOf, validateForm, type Offer, type OfferForm } from "@/lib/admin/offers";
import { bn as messagesBn } from "@/lib/i18n/messages-bn";
import { en as messagesEn } from "@/lib/i18n/messages-en";

const REFS: AudienceRefs = {
  brands: [{ id: 5, label: "Max Royal", base: "stick" }, { id: 6, label: "Value Gold", base: null }],
  skus: [
    { id: 1, label: "Max Royal 10s", unit: { sku_id: 1, base_unit: "stick", pack_factor: 10, field_unit: "pack" } },
    { id: 2, label: "Max Royal 20s", unit: { sku_id: 2, base_unit: "stick", pack_factor: 20, field_unit: "pack" } },
    { id: 3, label: "Max Royal 20s Blue", unit: { sku_id: 3, base_unit: "stick", pack_factor: 20, field_unit: "pack" } },
    { id: 9, label: "Match", unit: { sku_id: 9, base_unit: "dozen", pack_factor: 1, field_unit: "dozen" } },
  ],
};
const leaf = (over: Partial<AudienceLeafForm> = {}): AudienceLeafForm => ({ measure: "brand_qty", ids: [5], mode: "every_month", threshold: "100", inBase: false, ...over });
const form = (over: Partial<AudienceForm> = {}): AudienceForm => ({ ...emptyAudienceForm(), key: "maxr_loyal", label_en: "Loyal Max Royal buyers", leaves: [leaf()], reason: "Owner asked for this audience", ...over });
const codes = (r: { errors: { field: string; code: string }[] }) => r.errors.map((e) => `${e.field}:${e.code}`);

describe("who may open the section", () => {
  it("follows the discounts grant exactly as the programmes do: SUPERADMIN writes, ADMIN by grant, every other level sees nothing", () => {
    expect(audienceAccess("SUPERADMIN", null)).toBe("w");
    expect(audienceAccess("ADMIN", { discounts: "r" })).toBe("r");
    expect(audienceAccess("ADMIN", { discounts: "w" })).toBe("w");
    expect(audienceAccess("ADMIN", { prices: "w" })).toBe("none");
    expect(canReadAudiences("ADMIN", { discounts: "r" })).toBe(true);
    expect(canWriteAudiences("ADMIN", { discounts: "r" })).toBe(false);
    for (const r of ["NATIONAL", "BRAND", "WM", "DMO", "TSO", "SR", "AMO"] as const) {
      expect(canReadAudiences(r, null)).toBe(false);
      expect(canWriteAudiences(r, null)).toBe(false);
    }
  });
  it("the pages and the API paths belong to the discounts module", () => {
    expect(moduleOfPage("/admin/audiences")).toBe("discounts");
    expect(moduleOfPage("/admin/audiences/maxr_loyal/edit")).toBe("discounts");
    expect(moduleOfApiPath("/v1/admin/audiences")).toBe("discounts");
    expect(moduleOfApiPath("/v1/admin/audiences/preview")).toBe("discounts");
    expect(moduleOfApiPath("/v1/admin/audiences/maxr_loyal/versions/1/members")).toBe("discounts");
    expect(moduleOfApiPath("/v1/admin/audience-measures")).toBe("discounts");
  });
});

describe("the form", () => {
  it("a new form asks for three months and one empty brand condition", () => {
    const f = emptyAudienceForm();
    expect(f.lookback).toBe("3");
    expect(f.leaves).toEqual([{ measure: "brand_qty", ids: [], mode: "every_month", threshold: "", inBase: false }]);
  });
  it("builds the write of a valid form: base units, a null Bangla name when empty, trimmed text", () => {
    const r = validateAudienceForm(form({ label_en: "  Loyal Max Royal buyers ", reason: "  Owner asked for this audience " }), REFS, "create");
    expect(r.errors).toEqual([]);
    expect(r.body).toEqual({ label_en: "Loyal Max Royal buyers", label_bn: null, tree: { op: "all", items: [{ measure: "brand_qty", ids: [5], mode: "every_month", threshold: 100 }] }, lookback_months: 3, change_reason: "Owner asked for this audience" });
  });
  it("a threshold typed in packets is sent in sticks; a brand threshold is sent as typed", () => {
    const packs = validateAudienceForm(form({ leaves: [leaf({ measure: "sku_qty", ids: [2], threshold: "5" })] }), REFS, "create");
    expect(packs.body?.tree.items[0]?.threshold).toBe(100);
    const base = validateAudienceForm(form({ leaves: [leaf({ measure: "sku_qty", ids: [2], threshold: "45", inBase: true })] }), REFS, "create");
    expect(base.body?.tree.items[0]?.threshold).toBe(45);
    expect(validateAudienceForm(form({ leaves: [leaf({ threshold: "5" })] }), REFS, "create").body?.tree.items[0]?.threshold).toBe(5);
  });
  it("names each field that is wrong", () => {
    const r = validateAudienceForm(form({ key: "Bad Key", label_en: " ", label_bn: "ক".repeat(81), lookback: "7", leaves: [leaf({ ids: [] , threshold: "" }), leaf({ threshold: "1.5" })], reason: "short" }), REFS, "create");
    expect(codes(r)).toEqual(["key:key", "label_en:label_en", "label_bn:label_bn", "lookback:lookback", "leaves.0.ids:ids_required", "leaves.0.threshold:threshold_required", "leaves.1.threshold:threshold_invalid", "reason:reason_short"]);
    expect(r.body).toBeNull();
  });
  it("refuses the reserved keys on create, never checks the key of a new version, and bounds the reason and the counts", () => {
    expect(codes(validateAudienceForm(form({ key: "new" }), REFS, "create"))).toEqual(["key:key_reserved"]);
    expect(codes(validateAudienceForm(form({ key: "preview" }), REFS, "create"))).toEqual(["key:key_reserved"]);
    expect(validateAudienceForm(form({ key: "" }), REFS, "version").errors).toEqual([]);
    expect(codes(validateAudienceForm(form({ reason: "x".repeat(501) }), REFS, "create"))).toEqual(["reason:reason_long"]);
    expect(codes(validateAudienceForm(form({ leaves: [leaf(), leaf(), leaf(), leaf(), leaf()] }), REFS, "create"))).toEqual(["leaves:leaves"]);
    expect(codes(validateAudienceForm(form({ leaves: [] }), REFS, "create"))).toEqual(["leaves:leaves"]);
    expect(codes(validateAudienceForm(form({ leaves: [leaf({ ids: Array.from({ length: 21 }, (_, i) => i + 1) })] }), REFS, "create"))).toEqual(["leaves.0.ids:ids_many"]);
    expect(codes(validateAudienceForm(form({ leaves: [leaf({ threshold: "0" })] }), REFS, "create"))).toEqual(["leaves.0.threshold:threshold_invalid"]);
  });
  it("the key pattern is the contract's", () => {
    for (const ok of ["ab", "maxr_loyal", "a1", `a${"b".repeat(39)}`]) expect(AUDIENCE_KEY_RE.test(ok)).toBe(true);
    for (const bad of ["a", "1ab", "Ab", "a-b", "a b", `a${"b".repeat(40)}`]) expect(AUDIENCE_KEY_RE.test(bad)).toBe(false);
  });
  it("the preview needs the rule only, and repeats of an id are sent once", () => {
    const r = ruleOfForm({ lookback: "2", leaves: [leaf({ measure: "sku_qty", ids: [2, 2, 3], mode: "total", threshold: "3" })] }, REFS);
    expect(r.body).toEqual({ tree: { op: "all", items: [{ measure: "sku_qty", ids: [2, 3], mode: "total", threshold: 60 }] }, lookback_months: 2 });
    expect(ruleOfForm({ lookback: "x", leaves: [leaf()] }, REFS).body).toBeNull();
  });
  it("the limits of the server's catalogue replace the defaults", () => {
    const limits = { max_leaves: 1, max_ids: 1, max_lookback_months: 2 };
    expect(codes(ruleOfForm({ lookback: "3", leaves: [leaf({ measure: "sku_qty", ids: [1, 2] }), leaf()] }, REFS, limits))).toEqual(["lookback:lookback", "leaves:leaves", "leaves.0.ids:ids_many"]);
  });
});

describe("units of a condition", () => {
  it("chosen products of one pack size are typed in packs; mixed sizes and a brand in base units; unknown ids have no unit", () => {
    expect(leafUnits({ measure: "sku_qty", ids: [2, 3] }, REFS).entry?.packFactor).toBe(20);
    expect(leafUnits({ measure: "sku_qty", ids: [1, 2] }, REFS)).toMatchObject({ entry: null, display: { packFactor: 1, baseUnit: "stick" } });
    expect(leafUnits({ measure: "sku_qty", ids: [9] }, REFS).entry).toBeNull();
    expect(leafUnits({ measure: "brand_qty", ids: [5] }, REFS)).toMatchObject({ entry: null, display: { baseUnit: "stick" } });
    expect(leafUnits({ measure: "brand_qty", ids: [6] }, REFS)).toEqual({ entry: null, display: null });
    expect(leafUnits({ measure: "sku_qty", ids: [77] }, REFS)).toEqual({ entry: null, display: null });
    expect(leafUnits({ measure: "sku_qty", ids: [] }, REFS)).toEqual({ entry: null, display: null });
  });
  it("names the unit the quantity is typed in, in both languages", () => {
    const packs = leafUnits({ measure: "sku_qty", ids: [2] }, REFS);
    expect(entryUnitWord("en", packs, false)).toBe(messagesEn["disc.unit.packet"]);
    expect(entryUnitWord("bn", packs, false)).toBe(messagesBn["disc.unit.packet"]);
    expect(entryUnitWord("en", packs, true)).toBe(messagesEn["disc.unit.stick"]);
    expect(entryUnitWord("en", leafUnits({ measure: "brand_qty", ids: [5] }, REFS), false)).toBe(messagesEn["disc.unit.stick"]);
    expect(entryUnitWord("en", leafUnits({ measure: "brand_qty", ids: [6] }, REFS), false)).toBe(messagesEn["disc.unit.base"]);
  });
  it("a change of products keeps the BASE quantity: packs stay exact, an inexact one becomes a base entry, bad text is cleared", () => {
    const five = leaf({ measure: "sku_qty", ids: [2], threshold: "5" }); // 5 packets of 20 = 100 sticks
    expect(reunitLeaf(five, { ...five, ids: [1] }, REFS)).toMatchObject({ threshold: "10", inBase: false }); // 10 packets of 10
    expect(reunitLeaf(five, { ...five, ids: [1, 2] }, REFS)).toMatchObject({ threshold: "100", inBase: false }); // mixed sizes: sticks
    expect(reunitLeaf(five, { ...five, measure: "brand_qty", ids: [] }, REFS)).toMatchObject({ threshold: "100", inBase: false });
    const odd = leaf({ measure: "sku_qty", ids: [1], threshold: "3" }); // 30 sticks is not a whole number of 20s
    expect(reunitLeaf(odd, { ...odd, ids: [2] }, REFS)).toMatchObject({ threshold: "30", inBase: true });
    expect(leafThresholdBase(reunitLeaf(odd, { ...odd, ids: [2] }, REFS), REFS)).toBe(30);
    expect(reunitLeaf(leaf({ threshold: "abc" }), leaf({ ids: [6] }), REFS).threshold).toBe("");
    expect(reunitLeaf(leaf({ threshold: " " }), leaf({ ids: [6] }), REFS).inBase).toBe(false);
  });
  it("the form of a stored version shows packs only when they are exact, and the round trip gives the same rule", () => {
    const v = { key: "k1", label_en: "A", label_bn: null, lookback_months: 2, tree: { op: "all" as const, items: [{ measure: "sku_qty" as const, ids: [2], mode: "total" as const, threshold: 400 }, { measure: "sku_qty" as const, ids: [2], mode: "every_month" as const, threshold: 30 }, { measure: "brand_qty" as const, ids: [5], mode: "total" as const, threshold: 60 }] } };
    const f = formFromVersion(v, REFS);
    expect(f.leaves.map((l) => [l.threshold, l.inBase])).toEqual([["20", false], ["30", true], ["60", false]]);
    expect(f).toMatchObject({ key: "k1", label_bn: "", lookback: "2", reason: "" });
    const again = validateAudienceForm({ ...f, reason: "Owner asked for this audience" }, REFS, "version");
    expect(again.body?.tree).toEqual(v.tree);
    expect(sameContent(again.body!, v)).toBe(true);
    expect(sameContent({ ...again.body!, lookback_months: 3 }, v)).toBe(false);
    expect(sameContent({ ...again.body!, label_bn: "নাম" }, v)).toBe(false);
  });
});

describe("the sentence of a condition", () => {
  const brand = { measure: "brand_qty" as const, ids: [5], mode: "every_month" as const, threshold: 100 };
  it("reads as a plain sentence in English", () => {
    expect(leafSentence("en", brand, 3, REFS)).toBe("Outlets that bought at least 100 stick(s) of Max Royal in each of the last 3 months");
    expect(leafSentence("en", { ...brand, mode: "total" }, 3, REFS)).toBe("Outlets that bought at least 100 stick(s) of Max Royal in total over the last 3 months");
    expect(leafSentence("en", brand, 1, REFS)).toContain("in the last month");
    expect(leafSentence("en", { ...brand, mode: "total" }, 1, REFS)).toContain("in total in the last month");
  });
  it("counts chosen products in packets and says when several are added together", () => {
    const s = leafSentence("en", { measure: "sku_qty", ids: [2, 3], mode: "total", threshold: 100 }, 2, REFS);
    expect(s).toContain("5 packet(s) (100 stick(s))");
    expect(s).toContain("Max Royal 20s, Max Royal 20s Blue (added together)");
    expect(leafSentence("en", { measure: "sku_qty", ids: [77], mode: "total", threshold: 4 }, 2, REFS)).toContain("#77");
  });
  it("reads in Bangla with Bangla digits and no placeholder left", () => {
    const s = leafSentence("bn", brand, 3, REFS);
    expect(s).toContain("গত ৩ মাসের প্রতি মাসে");
    expect(s).toContain("১০০");
    expect(s).toContain("Max Royal");
    for (const mode of ["every_month", "total"] as const) for (const n of [1, 3]) expect(leafSentence("bn", { ...brand, mode }, n, REFS)).not.toMatch(/[{}]/);
  });
});

describe("months of a window", () => {
  it("lists the complete months before the as-of month, oldest first, across a year end", () => {
    expect(windowMonths("2026-12-01", 3)).toEqual(["2026-09-01", "2026-10-01", "2026-11-01"]);
    expect(windowMonths("2027-02-01", 3)).toEqual(["2026-11-01", "2026-12-01", "2027-01-01"]);
    expect(windowMonths("2026-12-15", 3)).toEqual([]);
    expect(windowMonths("nonsense", 2)).toEqual([]);
  });
  it("names a month in each language and passes other text through", () => {
    expect(monthLabel("en", "2026-11-01")).toBe("November 2026");
    expect(monthLabel("bn", "2026-11-01")).toMatch(/নভেম্বর/);
    expect(monthLabel("bn", "2026-11-01")).toMatch(/২০২৬/);
    expect(monthLabel("en", "soon")).toBe("soon");
  });
});

describe("figures of a member", () => {
  it("shows whole packs when every figure is a whole number of packs, else base units", () => {
    const packs = leafUnits({ measure: "sku_qty", ids: [2] }, REFS);
    expect(evidenceFigures({ i: 0, months: [200, 200, 200], total: 600 }, packs)).toEqual({ months: [10, 10, 10], total: 30, unit: "packet" });
    expect(evidenceFigures({ i: 0, months: [200, 210, 200], total: 610 }, packs)).toEqual({ months: [200, 210, 200], total: 610, unit: "stick" });
    expect(evidenceFigures({ i: 0, months: [60, 100], total: 160 }, leafUnits({ measure: "brand_qty", ids: [5] }, REFS))).toEqual({ months: [60, 100], total: 160, unit: "stick" });
    expect(evidenceFigures({ i: 0, months: [1], total: 1 }, leafUnits({ measure: "brand_qty", ids: [6] }, REFS)).unit).toBeNull();
  });
});

describe("answers of the server", () => {
  it("maps a pointer to the form field it concerns", () => {
    expect(audienceField("body.tree.items[1].ids")).toBe("leaves.1.ids");
    expect(audienceField("body.tree.items[0].threshold")).toBe("leaves.0.threshold");
    expect(audienceField("body.tree.items[2].mode")).toBe("leaves");
    expect(audienceField("/tree/items/3/ids")).toBe("leaves.3.ids");
    expect(audienceField("body.tree")).toBe("leaves");
    expect(audienceField("body.lookback_months")).toBe("lookback");
    expect(audienceField("body.change_reason")).toBe("reason");
    expect(audienceField("body.label_en")).toBe("label_en");
  });
  it("every server code and every refusal code has a sentence in both languages; an unknown code gets the generic one", () => {
    for (const code of AUDIENCE_SERVER_CODES) {
      const key = audienceErrorKey(code);
      expect(key).toBe(`aud.srv.${code}`);
      expect(messagesEn[key]).toBeTruthy();
      expect(messagesBn[key]).toBeTruthy();
    }
    for (const code of REFUSAL_CODES) {
      const key = refusalKey(code)!;
      expect(messagesEn[key]).toBeTruthy();
      expect(messagesBn[key]).toBeTruthy();
    }
    for (const code of RULE_WIDE_CODES) expect(AUDIENCE_SERVER_CODES as readonly string[]).toContain(code);
    expect(audienceErrorKey("something_new")).toBe("aud.err.invalid");
    expect(audienceErrorKey(undefined)).toBe("aud.err.invalid");
    expect(refusalKey("something_new")).toBeNull();
    expect(refusalKey(null)).toBeNull();
  });
});

describe("the state of a version and the picker of a programme", () => {
  const run = { status: "complete" as const, refusal_code: null, as_of_month: "2026-12-01", window_from: "2026-09-01", window_to: "2026-12-01", member_count: 1234, evaluated_outlets: 5000, watermark_at: null, created_at: "2026-12-02T00:00:00Z" };
  const version = (over: Partial<AudienceVersion> = {}): AudienceVersion => ({ audience_version_id: 7, key: "maxr_loyal", version: 2, label_en: "Loyal buyers", label_bn: "নিয়মিত ক্রেতা", tree: { op: "all", items: [{ measure: "brand_qty", ids: [5], mode: "total", threshold: 1 }] }, lookback_months: 3, change_reason: "Seed audience", created_by: 1, created_at: "2026-12-01T00:00:00Z", approval_request_id: null, run, ...over });
  it("no run is pending; only a complete run can be named by a programme", () => {
    expect(runState(version({ run: null }))).toBe("pending");
    expect(runState(version())).toBe("complete");
    expect(runState(version({ run: { ...run, status: "refused", refusal_code: "mixed_units", member_count: 0 } }))).toBe("refused");
    expect(attachable(version())).toBe(true);
    expect(attachable(version({ run: null }))).toBe(false);
    expect(attachable(version({ run: { ...run, status: "refused", refusal_code: "mixed_units" } }))).toBe(false);
  });
  it("a choice names the audience, its version and its count in the reader's language", () => {
    const c = choiceOf(version());
    expect(c).toMatchObject({ id: 7, key: "maxr_loyal", version: 2, member_count: 1234, ready: true });
    expect(choiceLabel("en", c)).toBe("Loyal buyers · version 2 · 1,234 outlets");
    expect(choiceLabel("bn", c)).toContain("নিয়মিত ক্রেতা");
    expect(choiceLabel("bn", c)).toContain("১,২৩৪");
    const waiting = choiceOf(version({ run: null, label_bn: null }));
    expect(waiting.ready).toBe(false);
    expect(choiceLabel("en", waiting)).toBe("Loyal buyers · version 2 · list not ready");
    expect(choiceLabel("bn", waiting)).toContain("Loyal buyers");
  });
});

describe("the audience node of a programme's scope", () => {
  const offerForm = (over: Partial<OfferForm> = {}): OfferForm => ({ ...emptyForm(), code: "AUD-1", title_en: "Audience offer", offer_type: "pct_discount", percent: "5", valid_from: "2026-12-01", valid_to: "2026-12-31", reason: "Owner asked for this offer", qualifying: [{ product_level: "sku", product_id: 2 }], ...over });
  const units = { qualifying: null, reward: null };
  it("an empty picker sends no audience node", () => {
    const r = validateForm(offerForm({ scope: [{ node_type: "zone", node_id: 4 }] }), units, "create");
    expect(r.errors).toEqual([]);
    expect(r.body?.scope).toEqual([{ node_type: "zone", node_id: 4 }]);
  });
  it("a chosen audience travels as one scope node, after the geography", () => {
    const r = validateForm(offerForm({ scope: [{ node_type: "zone", node_id: 4 }], audience: "12" }), units, "create");
    expect(r.errors).toEqual([]);
    expect(r.body?.scope).toEqual([{ node_type: "zone", node_id: 4 }, { node_type: "audience", node_id: 12 }]);
    expect(validateForm(offerForm({ audience: "12" }), units, "create").body?.scope).toEqual([{ node_type: "audience", node_id: 12 }]);
  });
  it("a value that is not a version id is refused on the picker", () => {
    for (const bad of ["abc", "0", "-3", "1.5"]) {
      const r = validateForm(offerForm({ audience: bad }), units, "create");
      expect(r.errors.map((e) => `${e.field}:${e.code}`)).toEqual(["audience:invalid"]);
      expect(r.body).toBeNull();
    }
  });
  it("a stored programme splits back into geography and audience, and its rule keeps the audience node last", () => {
    const body = validateForm(offerForm({ scope: [{ node_type: "zone", node_id: 4 }], audience: "12" }), units, "create").body!;
    const stored = { ...body, id: 1, version: 1, status: "draft", scope: [{ node_type: "audience", node_id: 12 }, { node_type: "zone", node_id: 4 }] } as unknown as Offer;
    const f = formFromOffer(stored, () => undefined);
    expect(f.scope).toEqual([{ node_type: "zone", node_id: 4 }]);
    expect(f.audience).toBe("12");
    expect(ruleOf(stored).scope).toEqual([{ node_type: "zone", node_id: 4 }, { node_type: "audience", node_id: 12 }]);
    expect(formFromOffer({ ...stored, scope: [] } as Offer, () => undefined).audience).toBe("");
  });
});
