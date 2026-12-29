// The settings of a campaign that the campaign reports read from the programme's rules (D-CAMPAIGN-RULES-01), as a person edits them: the memo criteria, the check on a
// day of the month and the reward of each slab. Pure logic: the flat `rules` map in and out, whole numbers only, keys this module does not own are carried through.
import { latinDigits } from "./taka";
import type { RulesMap } from "./loyalty-ladder";

export interface CampaignRules { memoQty: string; memoQtyHigh: string; lowSkuIds: number[]; checkpointDay: string; checkpointPct: string }
export const emptyCampaignRules = (): CampaignRules => ({ memoQty: "", memoQtyHigh: "", lowSkuIds: [], checkpointDay: "", checkpointPct: "" });

const SINGLE = ["criteria_memo_qty", "criteria_memo_qty_high", "criteria_low_sku_ids", "checkpoint_day", "checkpoint_pct"] as const;
const isOwned = (k: string): boolean => (SINGLE as readonly string[]).includes(k) || k.startsWith("reward_");
const str = (r: RulesMap, k: string): string => (r[k] === null || r[k] === undefined ? "" : String(r[k]));

export const campaignFromRules = (rules: RulesMap): CampaignRules => ({
  memoQty: str(rules, "criteria_memo_qty"), memoQtyHigh: str(rules, "criteria_memo_qty_high"),
  lowSkuIds: str(rules, "criteria_low_sku_ids").split(",").map((x) => Number(x.trim())).filter((n) => Number.isSafeInteger(n) && n > 0),
  checkpointDay: str(rules, "checkpoint_day"), checkpointPct: str(rules, "checkpoint_pct"),
});
/** The reward of a slab in whole taka, as text. */
export const rewardOf = (rules: RulesMap, tierCode: string): string => str(rules, `reward_${tierCode}`);
export const withoutCampaignRules = (rules: RulesMap): RulesMap => Object.fromEntries(Object.entries(rules).filter(([k]) => !isOwned(k)));

export interface CampaignRuleError { field: string; code: "invalid" | "range" | "required" }

/** The rule members of the form. Every setting is optional; the check on a day needs both its day and its percent. */
export function campaignRulesOf(c: CampaignRules, tiers: readonly { tier_code: string; reward?: string }[]): { rules: RulesMap; errors: CampaignRuleError[] } {
  const rules: RulesMap = {};
  const errors: CampaignRuleError[] = [];
  const whole = (field: string, text: string, key: string, max: number, min = 1) => {
    const s = latinDigits(text.trim());
    if (!s) return;
    if (!/^\d{1,9}$/.test(s)) errors.push({ field, code: "invalid" });
    else if (Number(s) < min || Number(s) > max) errors.push({ field, code: "range" });
    else rules[key] = String(Number(s));
  };
  whole("camp.memoQty", c.memoQty, "criteria_memo_qty", 1_000_000);
  whole("camp.memoQtyHigh", c.memoQtyHigh, "criteria_memo_qty_high", 1_000_000);
  if (c.lowSkuIds.length) rules.criteria_low_sku_ids = c.lowSkuIds.join(",");
  whole("camp.checkpointDay", c.checkpointDay, "checkpoint_day", 31);
  whole("camp.checkpointPct", c.checkpointPct, "checkpoint_pct", 100);
  if (c.checkpointDay.trim() && !c.checkpointPct.trim()) errors.push({ field: "camp.checkpointPct", code: "required" });
  if (c.checkpointPct.trim() && !c.checkpointDay.trim()) errors.push({ field: "camp.checkpointDay", code: "required" });
  if (c.lowSkuIds.length && !c.memoQtyHigh.trim()) errors.push({ field: "camp.memoQtyHigh", code: "required" });
  tiers.forEach((t, i) => { if (t.tier_code.trim()) whole(`tier.${i}.reward`, t.reward ?? "", `reward_${t.tier_code.trim()}`, 10_000_000, 0); });
  return { rules, errors };
}
export const sameRulesMap = (a: RulesMap, b: RulesMap): boolean => {
  const key = (r: RulesMap) => JSON.stringify(Object.entries(r).map(([k, v]) => [k, String(v)]).sort(([x], [y]) => (x! < y! ? -1 : 1)));
  return key(a) === key(b);
};
