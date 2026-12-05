"use client";
import { useI18n } from "@/components/i18n-provider";

const SIZES = [10, 25, 50, 100] as const;

/** The vendor's "10 / page" size changer: submits its own GET form (the other filters ride along as hidden inputs) as soon as a size is picked. */
export function PageSizeSelect({ size }: { size: number }) {
  const { t } = useI18n();
  return (
    <select
      name="size"
      defaultValue={size}
      aria-label={t("filter.page_size")}
      onChange={(e) => e.currentTarget.form?.requestSubmit()}
      className="rounded border border-slate-300 bg-white px-2 py-1 text-sm"
      data-testid="page-size"
    >
      {SIZES.map((n) => (
        <option key={n} value={n}>{t("natrep.pager.per_page", { n })}</option>
      ))}
    </select>
  );
}
