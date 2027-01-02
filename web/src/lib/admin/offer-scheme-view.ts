// Display text of a ladder rule (lane promo-engine-2 PART 3): one line per step, quantities in base units, money in exact taka from integer milli-taka.
// Pure; used by the detail page and its test.
import { formatNumber, t, type Locale } from "@/lib/i18n";
import { formatMtkExact } from "./money";
import type { LadderBenefit, LadderRule, LadderTier } from "./offer-scheme";

const benefitText = (locale: Locale, b: LadderBenefit, skuName: (id: number) => string, giftName: (id: number) => string): string =>
  b.kind === "cash" ? t(locale, "lad.prev.cash", { amount: formatMtkExact(locale, b.amount_mtk ?? 0) })
  : b.kind === "sku" ? t(locale, "lad.prev.free", { name: skuName(b.sku_id ?? 0), qty: formatNumber(locale, b.qty ?? 0) })
  : b.kind === "gift" ? t(locale, "lad.prev.gift", { id: giftName(b.gift_id ?? 0), qty: formatNumber(locale, b.qty ?? 0) })
  : t(locale, "lad.view.prize", { n: (b.prizes ?? []).length });

export function tierLine(locale: Locale, tier: LadderTier, skuName: (id: number) => string, giftName: (id: number) => string = (id) => t(locale, "lad.gift_no", { id })): string {
  const range = tier.to_qty_base == null ? t(locale, "lad.view.from", { from: formatNumber(locale, tier.from_qty_base) }) : t(locale, "lad.view.range", { from: formatNumber(locale, tier.from_qty_base), to: formatNumber(locale, tier.to_qty_base) });
  const what = tier.benefits.map((b) => benefitText(locale, b, skuName, giftName)).join(" + ");
  return tier.kind === "rate" ? t(locale, "lad.view.rate", { range, what, block: formatNumber(locale, tier.block_qty_base ?? 0) }) : `${range}: ${what}`;
}

/** The lines of the rule card: how it counts, its bounds and cap, then one line per step. */
export function ladderLines(locale: Locale, rule: LadderRule, skuName: (id: number) => string, giftName?: (id: number) => string): { head: string[]; steps: string[] } {
  const head = [t(locale, `lad.basis.${rule.basis}`)];
  if (rule.min_qty_base != null) head.push(t(locale, "lad.view.min", { n: formatNumber(locale, rule.min_qty_base) }));
  if (rule.max_qty_base != null) head.push(t(locale, "lad.view.max", { n: formatNumber(locale, rule.max_qty_base) }));
  if (rule.cap) head.push(t(locale, "lad.view.cap", { amount: formatMtkExact(locale, rule.cap.limit_mtk) }));
  if ((rule.gap_rule ?? "lower_tier") === "nothing") head.push(t(locale, "lad.gap.nothing"));
  const label = locale === "bn" ? rule.memo_label_bn ?? rule.memo_label_en : rule.memo_label_en;
  if (label) head.push(t(locale, "lad.view.label", { label }));
  return { head, steps: rule.tiers.map((x) => tierLine(locale, x, skuName, giftName)) };
}
