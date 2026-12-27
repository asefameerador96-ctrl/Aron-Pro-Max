"use client";
import { useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import { MultiSelect } from "@/components/national/multi-select";
import { ASTHA_QUARTERS, ASTHA_TYPES, ASTHA_YEARS } from "@/lib/reports/query";

/**
 * The Astha Report's period controls: Year (2026 to 2030), Quarter, Month (multi-select, every month of the quarter by default, shown as "All Months (3)") and
 * Report Type, each as wide as a geography field. Changing the quarter resets the months to the whole quarter. The server reads them as the period (first day of
 * the earliest month to the last day of the latest); Report Type only names the file (Day Wise and Brand Wise carry the All Cigarette layout until their layouts are specified).
 */
export function AsthaFilter({ year, quarter, months, type }: { year: number; quarter: number; months: number[]; type: string }) {
  const { t, locale } = useI18n();
  const [q, setQ] = useState(quarter);
  const [picked, setPicked] = useState<string[]>(months.map(String));
  const quarterMonths = ASTHA_QUARTERS.find((x) => x.id === q)!.months;
  const name = (m: number) => new Intl.DateTimeFormat(locale === "bn" ? "bn-BD" : "en-GB", { month: "short", timeZone: "UTC" }).format(new Date(Date.UTC(2026, m - 1, 1)));
  return (
    <>
      <label className="vp-item vp-item-geo">
        <span className="vp-label">{t("natrep.filter.year")}</span>
        <select name="year" defaultValue={year} className="vp-control" data-testid="filter-year">
          {ASTHA_YEARS.map((y) => (
            <option key={y} value={y}>{y}</option>
          ))}
        </select>
      </label>
      <label className="vp-item vp-item-geo">
        <span className="vp-label">{t("natrep.filter.quarter")}</span>
        <select
          name="quarter"
          value={q}
          onChange={(e) => {
            setQ(Number(e.target.value));
            setPicked([]);
          }}
          className="vp-control"
          data-testid="filter-quarter"
        >
          {ASTHA_QUARTERS.map((x) => (
            <option key={x.id} value={x.id}>{x.label}</option>
          ))}
        </select>
      </label>
      <div className="vp-item vp-item-geo">
        <MultiSelect testId="filter-month" label={t("natrep.filter.month")} options={quarterMonths.map((m) => ({ id: String(m), name: name(m) }))} value={picked} onChange={setPicked} allText={t("natrep.filter.all_months", { n: quarterMonths.length })} someText={(n) => t("nat.f.some_selected", { n })} showNames="plain" alwaysClear clearLabel={t("nat.f.clear")} searchLabel={t("nat.f.search")} noneText={t("nat.f.none_found")} />
        {picked.length > 0 ? <input type="hidden" name="months" value={picked.join(",")} /> : null}
      </div>
      <label className="vp-item vp-item-geo">
        <span className="vp-label">{t("natrep.filter.report_type")}</span>
        <select name="atype" defaultValue={type} className="vp-control" data-testid="filter-astha-type">
          {ASTHA_TYPES.map((x) => (
            <option key={x} value={x}>{t(`natrep.filter.astha_${x}` as const)}</option>
          ))}
        </select>
      </label>
    </>
  );
}
