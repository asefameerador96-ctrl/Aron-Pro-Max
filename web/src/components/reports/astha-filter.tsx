"use client";
import { useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import { ASTHA_QUARTERS, ASTHA_TYPES, ASTHA_YEARS } from "@/lib/reports/query";

const input = "rounded border border-slate-300 bg-white px-2 py-1 text-sm";
const MONTH_NAMES = ["January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"];

/**
 * The Astha Report's period controls: Year (2026 to 2030), Quarter, Month (multi-select, every month of the quarter by default, shown as "All Months (3)") and
 * Report Type. Changing the quarter resets the months to the whole quarter. The server reads them as the period (first day of the earliest month to the last
 * day of the latest); Report Type only names the file (Day Wise and Brand Wise carry the All Cigarette layout until their layouts are specified).
 */
export function AsthaFilter({ year, quarter, months, type }: { year: number; quarter: number; months: number[]; type: string }) {
  const { t } = useI18n();
  const [q, setQ] = useState(quarter);
  const [picked, setPicked] = useState<number[]>(months);
  const quarterMonths = ASTHA_QUARTERS.find((x) => x.id === q)!.months;
  const all = quarterMonths.every((m) => picked.includes(m));
  return (
    <>
      <label className="text-sm">
        <span className="block text-xs text-slate-500">{t("natrep.filter.year")}</span>
        <select name="year" defaultValue={year} className={input} data-testid="filter-year">
          {ASTHA_YEARS.map((y) => (
            <option key={y} value={y}>{y}</option>
          ))}
        </select>
      </label>
      <label className="text-sm">
        <span className="block text-xs text-slate-500">{t("natrep.filter.quarter")}</span>
        <select
          name="quarter"
          value={q}
          onChange={(e) => {
            const next = Number(e.target.value);
            setQ(next);
            setPicked([...ASTHA_QUARTERS.find((x) => x.id === next)!.months]);
          }}
          className={input}
          data-testid="filter-quarter"
        >
          {ASTHA_QUARTERS.map((x) => (
            <option key={x.id} value={x.id}>{x.label}</option>
          ))}
        </select>
      </label>
      <label className="text-sm">
        <span className="block text-xs text-slate-500">
          {t("natrep.filter.month")}: {all ? t("natrep.filter.all_months", { n: quarterMonths.length }) : picked.map((m) => MONTH_NAMES[m - 1]).join(", ")}
        </span>
        <select
          name="months"
          multiple
          size={3}
          value={picked.map(String)}
          onChange={(e) => setPicked([...e.target.selectedOptions].map((o) => Number(o.value)))}
          className={input}
          data-testid="filter-month"
        >
          {quarterMonths.map((m) => (
            <option key={m} value={m}>{MONTH_NAMES[m - 1]}</option>
          ))}
        </select>
      </label>
      <label className="text-sm">
        <span className="block text-xs text-slate-500">{t("natrep.filter.report_type")}</span>
        <select name="atype" defaultValue={type} className={input} data-testid="filter-astha-type">
          {ASTHA_TYPES.map((x) => (
            <option key={x} value={x}>{t(`natrep.filter.astha_${x}` as const)}</option>
          ))}
        </select>
      </label>
    </>
  );
}
