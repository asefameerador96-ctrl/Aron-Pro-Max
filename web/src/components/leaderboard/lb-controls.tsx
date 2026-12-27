"use client";
// The controls above the Leaderboard: the product-level select (Category, Brand, Variant, SKU). The mode buttons, the pills and the date
// range are plain links and a plain GET form (rendered by the page), so only the select needs script: it goes to the link of its value.
import { useRouter } from "next/navigation";
import { useI18n } from "@/components/i18n-provider";
import { PRODUCT_LEVELS, type ProductLevel } from "@/lib/leaderboard/format";

export function LevelSelect({ value, hrefs }: { value: ProductLevel; hrefs: Record<ProductLevel, string> }) {
  const { t } = useI18n();
  const router = useRouter();
  return (
    <select aria-label={t("lb.product_level")} value={value} onChange={(e) => router.push(hrefs[e.target.value as ProductLevel])} data-testid="lb-level-select" className="lb-select">
      {PRODUCT_LEVELS.map((l) => (
        <option key={l} value={l}>{t(`lb.level.${l}` as never)}</option>
      ))}
    </select>
  );
}
