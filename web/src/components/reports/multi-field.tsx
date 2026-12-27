"use client";
import { useState } from "react";
import { MultiSelect } from "@/components/national/multi-select";
import { useI18n } from "@/components/i18n-provider";

/** A multi-select of a GET form: the chosen ids travel as one comma list in a hidden field; nothing chosen means all. */
export function MultiField({ name, label, options, initial, testId, fallback }: { name: string; label: string; options: { id: number; label: string }[]; initial: string[]; testId: string; /** The option that stands when nothing is chosen; the field then reads the chosen names ("Total,"). */ fallback?: string }) {
  const { t } = useI18n();
  const [value, setValue] = useState(fallback !== undefined && initial.length === 0 ? [fallback] : initial);
  return (
    <div className="vp-item">
      <MultiSelect defaulted={fallback !== undefined} testId={testId} label={label} options={options.map((o) => ({ id: String(o.id), name: o.label }))} value={value} onChange={(v) => setValue(fallback !== undefined && v.length === 0 ? [fallback] : v)} allText={t("nat.f.all_selected", { n: options.length })} someText={(n) => t("nat.f.some_selected", { n })} clearLabel={t("nat.f.clear")} searchLabel={t("nat.f.search")} noneText={t("nat.f.none_found")} showNames />
      {value.length > 0 ? <input type="hidden" name={name} value={value.join(",")} /> : null}
    </div>
  );
}
