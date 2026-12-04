// Campaign logic (lane promo-portal): the role matrix, the lifecycle moves per phase, the form validation and its write body, the stored-only caps and
// budget as integers, the patch of changed members only, the preview request, and the server codes that have a sentence in both languages.
import { describe, expect, it } from "vitest";
import {
  campaignEditable, campaignErrorKey, campaignField, campaignMoves, canReadCampaigns, canWriteCampaigns, diffCampaignPatch, emptyCampaignForm, formFromCampaign, limitsBody, mtkToTakaText,
  simulationBody, validateCampaignForm, CAMPAIGN_SERVER_CODES, type Campaign, type CampaignForm,
} from "@/lib/admin/campaigns";
import { moduleOfPage } from "@/lib/admin/modules";
import { t } from "@/lib/i18n";

const form = (over: Partial<CampaignForm> = {}): CampaignForm => ({ ...emptyCampaignForm(), code: "EID-26", name_en: "Eid push", valid_from: "2026-12-01", valid_to: "2026-12-31", reason: "Owner asked for the Eid push", ...over });
const stored = (over: Partial<Campaign> = {}): Campaign => ({
  id: 7, code: "EID-26", name_en: "Eid push", name_bn: null, valid_from: "2026-12-01", valid_to: "2026-12-31", status: "draft", phase: "draft", version: 3, cloned_from: null, scope: [{ node_type: "zone", node_id: 4 }], products: [],
  offers: [{ offer_id: 11, code: "EID-A", title_en: "Eid A", title_bn: null, status: "draft", offer_version_id: 5, offer_type: "pct_discount", level: "line", valid_from: "2026-12-01", valid_to: "2026-12-31" }],
  limits: { cap_kind: null, cap_value: null, cap_reset: null, budget_mtk: null, budget_qty_base: null, enforced: false }, approval_request_id: null, made_by_you: false, created_at: "2026-11-20T00:00:00Z", updated_at: "2026-11-20T00:00:00Z", ...over,
});

describe("role matrix", () => {
  it("SUPERADMIN and an ADMIN with the discounts grant write; an ADMIN with a read grant reads; everyone else has no access", () => {
    expect(canWriteCampaigns("SUPERADMIN", null)).toBe(true);
    expect(canWriteCampaigns("ADMIN", { discounts: "w" })).toBe(true);
    expect(canReadCampaigns("ADMIN", { discounts: "r" })).toBe(true);
    expect(canWriteCampaigns("ADMIN", { discounts: "r" })).toBe(false);
    expect(canReadCampaigns("ADMIN", { prices: "w" })).toBe(false);
    expect(canReadCampaigns("TSO", null)).toBe(false);
    expect(canReadCampaigns("NATIONAL", null)).toBe(false);
  });
  it("the campaign pages follow the discounts module", () => {
    expect(moduleOfPage("/admin/campaigns")).toBe("discounts");
    expect(moduleOfPage("/admin/campaigns/7/edit")).toBe("discounts");
  });
});

describe("lifecycle moves", () => {
  it("each phase offers only what the server can accept; a pending campaign moves through its approval; a reader is offered nothing", () => {
    expect(campaignMoves("draft", "SUPERADMIN", null)).toEqual(["submit", "end", "clone"]);
    expect(campaignMoves("scheduled", "SUPERADMIN", null)).toEqual(["pause", "end", "clone"]);
    expect(campaignMoves("live", "ADMIN", { discounts: "w" })).toEqual(["pause", "end", "clone"]);
    expect(campaignMoves("paused", "SUPERADMIN", null)).toEqual(["resume", "end", "clone"]);
    expect(campaignMoves("ended", "SUPERADMIN", null)).toEqual(["clone"]);
    expect(campaignMoves("pending", "SUPERADMIN", null)).toEqual([]);
    expect(campaignMoves("draft", "ADMIN", { discounts: "r" })).toEqual([]);
  });
  it("only a draft is edited in place", () => {
    expect(campaignEditable("draft")).toBe(true);
    for (const s of ["pending", "approved", "paused", "ended"] as const) expect(campaignEditable(s)).toBe(false);
  });
});

describe("form validation and the write body", () => {
  it("a complete form becomes the contract body: trimmed text, empty Bangla name as null, empty limits as null, the reason as change_reason", () => {
    const { errors, body } = validateCampaignForm(form({ code: " EID-26 ", name_bn: " " }));
    expect(errors).toEqual([]);
    expect(body).toEqual({ code: "EID-26", name_en: "Eid push", name_bn: null, valid_from: "2026-12-01", valid_to: "2026-12-31", scope: [], products: [], offer_ids: [], limits: null, change_reason: "Owner asked for the Eid push" });
  });
  it("names the field of every refusal: code, name, real dates, period order, reason length", () => {
    const e = (over: Partial<CampaignForm>) => validateCampaignForm(form(over)).errors.map((x) => `${x.field}:${x.code}`);
    expect(e({ code: "-x" })).toEqual(["code:code"]);
    expect(e({ name_en: " " })).toEqual(["name_en:name_en"]);
    expect(e({ valid_from: "2026-02-30" })).toEqual(["valid_from:date"]);
    expect(e({ valid_to: "" })).toEqual(["valid_to:date"]);
    expect(e({ valid_from: "2026-12-31", valid_to: "2026-12-01" })).toEqual(["valid_to:period"]);
    expect(e({ reason: "short" })).toEqual(["reason:reason_short"]);
    expect(e({ reason: "x".repeat(501) })).toEqual(["reason:reason_long"]);
  });
  it("a Bangla name of 200 characters is accepted; 201 is not", () => {
    expect(validateCampaignForm(form({ name_bn: "ক".repeat(200) })).errors).toEqual([]);
    expect(validateCampaignForm(form({ name_bn: "ক".repeat(201) })).errors.map((x) => x.field)).toEqual(["name_bn"]);
  });
});

describe("caps and budget (stored only, integers)", () => {
  const L = (over: Partial<CampaignForm["limits"]>) => limitsBody({ cap_kind: "", cap_value: "", cap_reset: "", budget_taka: "", budget_qty_base: "", ...over });
  it("all empty clears the stored limits (null)", () => {
    expect(L({})).toEqual({ value: null, errors: [] });
  });
  it("a uses cap is a whole number; a value cap and the budget are taka text turned into integer milli-taka exactly; once-per-outlet takes no value", () => {
    expect(L({ cap_kind: "uses_per_outlet", cap_value: "3", cap_reset: "weekly" }).value).toEqual({ cap_kind: "uses_per_outlet", cap_value: 3, cap_reset: "weekly", budget_mtk: null, budget_qty_base: null });
    expect(L({ cap_kind: "value_per_outlet", cap_value: "1250.5", budget_taka: "100000", budget_qty_base: "5000" }).value).toEqual({ cap_kind: "value_per_outlet", cap_value: 1_250_500, cap_reset: null, budget_mtk: 100_000_000, budget_qty_base: 5000 });
    expect(L({ cap_kind: "once_per_outlet" }).value).toEqual({ cap_kind: "once_per_outlet", cap_value: null, cap_reset: null, budget_mtk: null, budget_qty_base: null });
    expect(L({ cap_kind: "once_per_outlet", cap_value: "2" }).errors).toEqual([{ field: "cap_value", code: "cap_value_not_applicable" }]);
  });
  it("refuses a decimal count, a zero, a value without a kind, an invalid budget; Bangla digits are read", () => {
    expect(L({ cap_kind: "uses_per_outlet", cap_value: "1.5" }).errors).toEqual([{ field: "cap_value", code: "cap_value_invalid" }]);
    expect(L({ cap_kind: "uses_per_outlet", cap_value: "0" }).errors).toEqual([{ field: "cap_value", code: "cap_value_invalid" }]);
    expect(L({ cap_value: "3" }).errors).toEqual([{ field: "cap_kind", code: "cap_kind_required" }]);
    expect(L({ budget_taka: "abc" }).errors).toEqual([{ field: "budget_taka", code: "budget_invalid" }]);
    expect(L({ budget_qty_base: "2.5" }).errors).toEqual([{ field: "budget_qty_base", code: "budget_qty_invalid" }]);
    expect(L({ cap_kind: "uses_per_outlet", cap_value: "৩" }).value?.cap_value).toBe(3);
  });
  it("the milli-taka of a stored campaign come back as taka text without a float", () => {
    expect(mtkToTakaText(100_000_000)).toBe("100000");
    expect(mtkToTakaText(1_250_500)).toBe("1250.5");
    expect(mtkToTakaText(1)).toBe("0.001");
    const f = formFromCampaign(stored({ limits: { cap_kind: "value_per_outlet", cap_value: 1_250_500, cap_reset: "daily", budget_mtk: 7_000, budget_qty_base: 9, enforced: false } }));
    expect(f.limits).toEqual({ cap_kind: "value_per_outlet", cap_value: "1250.5", cap_reset: "daily", budget_taka: "7", budget_qty_base: "9" });
    // re-saving the untouched form gives back the stored milli-taka, not a thousand times more
    expect(limitsBody(f.limits).value).toEqual({ cap_kind: "value_per_outlet", cap_value: 1_250_500, cap_reset: "daily", budget_mtk: 7_000, budget_qty_base: 9 });
    const u = formFromCampaign(stored({ limits: { cap_kind: "uses_per_outlet", cap_value: 3, cap_reset: null, budget_mtk: null, budget_qty_base: null, enforced: false } }));
    expect(u.limits.cap_value).toBe("3");
  });
});

describe("the patch carries only what changed", () => {
  const original = formFromCampaign(stored());
  const uuid = "0b6d6c0e-8a5b-4d56-9f0a-000000000001";
  it("no change is no patch; a changed name goes alone with the reason and the uuid", () => {
    const same = validateCampaignForm({ ...original, reason: "Nothing to change here" }).body!;
    expect(diffCampaignPatch(original, same, uuid)).toBeNull();
    const renamed = validateCampaignForm({ ...original, name_en: "Eid push 2", reason: "Renamed for the new plan" }).body!;
    expect(diffCampaignPatch(original, renamed, uuid)).toEqual({ name_en: "Eid push 2", change_reason: "Renamed for the new plan", request_uuid: uuid });
  });
  it("an attached offer or a cleared scope is a change of that member only", () => {
    const more = validateCampaignForm({ ...original, offer_ids: [11, 12], scope: [], reason: "Attach the second offer" }).body!;
    expect(diffCampaignPatch(original, more, uuid)).toEqual({ scope: [], offer_ids: [11, 12], change_reason: "Attach the second offer", request_uuid: uuid });
  });
});

describe("the preview request", () => {
  const base = { priceType: "outlet" as const, outletId: "12", routeId: "", date: "", includeActive: false, campaignId: 7, lines: [{ sku_id: "3", qty: "100" }] };
  it("builds the contract body from whole base units: the outlet or the route, the campaign or the live programmes", () => {
    expect(simulationBody(base)).toEqual({ error: null, body: { price_type: "outlet", lines: [{ sku_id: 3, qty_base: 100 }], include_active: false, outlet_id: 12, campaign_id: 7 } });
    expect(simulationBody({ ...base, outletId: "", routeId: "9", date: "2026-12-05", includeActive: true }).body).toMatchObject({ route_id: 9, date: "2026-12-05", include_active: true });
  });
  it("refuses both or neither of outlet and route, a bad date, a decimal or zero quantity, a repeated SKU and an empty basket", () => {
    const err = (over: object) => simulationBody({ ...base, ...over }).error;
    expect(err({ routeId: "9" })).toBe("outlet_or_route");
    expect(err({ outletId: "" })).toBe("outlet_or_route");
    expect(err({ date: "2026-13-01" })).toBe("date");
    expect(err({ lines: [{ sku_id: "3", qty: "1.5" }] })).toBe("lines");
    expect(err({ lines: [{ sku_id: "3", qty: "0" }] })).toBe("lines");
    expect(err({ lines: [{ sku_id: "3", qty: "1" }, { sku_id: "3", qty: "2" }] })).toBe("lines");
    expect(err({ lines: [] })).toBe("lines");
    expect(err({ campaignId: undefined })).toBe("source");
  });
});

describe("server codes and pointers", () => {
  it("a pointer maps to the form field; every code with a sentence exists in English and Bangla and differs between them", () => {
    expect(campaignField("body.change_reason")).toBe("reason");
    expect(campaignField("/valid_to")).toBe("valid_to");
    expect(campaignField("body.scope[0]")).toBe("scope");
    for (const code of CAMPAIGN_SERVER_CODES) {
      const key = campaignErrorKey(code);
      expect(key).toBe(`camp.srv.${code}`);
      expect(t("en", key).length).toBeGreaterThan(5);
      expect(t("bn", key)).not.toBe(t("en", key));
    }
    expect(campaignErrorKey("something_new")).toBe("camp.err.invalid");
    expect(campaignErrorKey(undefined)).toBe("camp.err.invalid");
  });
});
