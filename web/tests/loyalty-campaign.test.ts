// The campaign settings of the programme form (D-CAMPAIGN-RULES-01): round trip of the rule keys the campaign reports read, carried keys, and the checks.
import { describe, expect, it } from "vitest";
import { emptyForm, formFromProgramme, validateForm, type LoyaltyForm, type Programme } from "@/lib/admin/loyalty";
import { campaignFromRules, campaignRulesOf, emptyCampaignRules, rewardOf, withoutCampaignRules } from "@/lib/admin/loyalty-campaign";

const U = "0b6d6c0e-8a5b-4d56-9f0a-000000000001";
const RULES = { criteria_memo_qty: "60", criteria_memo_qty_high: "100", criteria_low_sku_ids: "11,12", checkpoint_day: "16", checkpoint_pct: "40", reward_silver: "3000", other: "kept" };
const form = (over: Partial<LoyaltyForm> = {}): LoyaltyForm => ({ ...emptyForm(), kind: "campaign", code: "MAXIM", name_en: "Maxim", active_from: "2027-01-01", active_to: "2027-01-31", reason: "Owner approved the campaign", tiers: [{ tier_code: "silver", label_en: "Silver", label_bn: "", threshold: "2000", reward: "3000" }], ...over });

describe("campaign settings", () => {
  it("round trip; keys of others stay", () => {
    const c = campaignFromRules(RULES);
    expect(c).toEqual({ memoQty: "60", memoQtyHigh: "100", lowSkuIds: [11, 12], checkpointDay: "16", checkpointPct: "40" });
    expect(rewardOf(RULES, "silver")).toBe("3000");
    expect({ ...withoutCampaignRules(RULES), ...campaignRulesOf(c, [{ tier_code: "silver", reward: "3000" }]).rules }).toEqual(RULES);
  });
  it("a new campaign sends its settings; an unchanged edit sends no rules; a removed reward goes", () => {
    const camp = { ...emptyCampaignRules(), memoQty: "১০০", checkpointDay: "16", checkpointPct: "40" };
    expect(validateForm(form({ camp }), "create", U).body).toMatchObject({ rules: { criteria_memo_qty: "100", checkpoint_day: "16", checkpoint_pct: "40", reward_silver: "3000" } });
    const p = { programme_id: 1, kind: "campaign", code: "M", name_en: "M", name_bn: null, period_label: null, active_from: "2027-01-01", active_to: "2027-01-31", status: "draft", version: 1, rules: RULES, tiers: [{ tier_code: "silver", sort_order: 1, label_en: "Silver", label_bn: null, threshold: "2000", threshold_basis: "std" }] } as unknown as Programme;
    const f = { ...formFromProgramme(p), reason: "Same programme saved again" };
    expect(validateForm(f, "edit", U).body).not.toHaveProperty("rules");
    const gone = validateForm({ ...f, tiers: f.tiers.map((x) => ({ ...x, reward: "" })) }, "edit", U).body as { rules: object };
    expect(gone.rules).toMatchObject({ other: "kept" });
    expect(gone.rules).not.toHaveProperty("reward_silver");
  });
  it("other kinds never send them", () => { expect(validateForm(form({ kind: "astha", camp: { ...emptyCampaignRules(), memoQty: "9" } }), "create", U).body).not.toHaveProperty("rules"); });
  it("checks", () => {
    const e = (camp: Partial<ReturnType<typeof emptyCampaignRules>>, reward = "") => campaignRulesOf({ ...emptyCampaignRules(), ...camp }, [{ tier_code: "silver", reward }]).errors.map((x) => `${x.field}:${x.code}`);
    expect(e({ memoQty: "1.5" })).toEqual(["camp.memoQty:invalid"]);
    expect(e({ checkpointDay: "32", checkpointPct: "40" })).toEqual(["camp.checkpointDay:range"]);
    expect(e({ checkpointDay: "16" })).toEqual(["camp.checkpointPct:required"]);
    expect(e({ lowSkuIds: [1] })).toEqual(["camp.memoQtyHigh:required"]);
    expect(e({}, "3,000")).toEqual(["tier.0.reward:invalid"]);
  });
});
