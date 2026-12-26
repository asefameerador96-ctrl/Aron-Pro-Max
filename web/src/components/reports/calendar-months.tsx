"use client";
// The month grids under a date field (D-PORTAL-PARITY-01). A chunk of its own: a page pays for it only when a calendar is opened.
import { useI18n } from "@/components/i18n-provider";
import { Icon } from "@/components/kit/icons";
import { addMonths, monthDays } from "./month-days";

export default function CalendarMonths({ months, range, month, setMonth, pick }: { months: string[]; range: [string, string]; month: string; setMonth: (m: string) => void; pick: (day: string) => void }) {
  const { t, locale } = useI18n();
  const lang = locale === "bn" ? "bn-BD" : "en-GB";
  const fmt = (iso: string, o: Intl.DateTimeFormatOptions) => new Intl.DateTimeFormat(lang, { timeZone: "UTC", ...o }).format(new Date(`${iso}T00:00:00Z`));
  return (
    <>
      {months.map((m, i) => (
        <div key={m} className="w-64">
          <div className="mb-1 flex min-h-8 items-center justify-between">
            {i === 0 ? <button type="button" aria-label={t("pf.rep.prev_month")} onClick={() => setMonth(addMonths(month, -1))} className="vp-day"><Icon name="chevron-left" size={18} /></button> : <span className="w-8" />}
            <span className="text-[13px] font-bold">{fmt(`${m}-01`, { month: "long", year: "numeric" })}</span>
            {i === months.length - 1 ? <button type="button" aria-label={t("pf.rep.next_month")} onClick={() => setMonth(addMonths(month, 1))} className="vp-day"><Icon name="chevron-right" size={18} /></button> : <span className="w-8" />}
          </div>
          <div className="grid grid-cols-7 justify-items-center gap-y-1">
            {Array.from({ length: 7 }, (_, d) => <span key={d} aria-hidden="true" className="text-[12px] text-secondary">{fmt(`2026-02-0${d + 1}`, { weekday: "narrow" })}</span>)}
            {monthDays(m).map((d, k) =>
              d === null ? <span key={`b${k}`} /> : (
                <button key={d} type="button" onClick={() => pick(d)} aria-label={fmt(d, { day: "numeric", month: "long", year: "numeric" })} aria-pressed={d === range[0] || d === range[1]} data-in-range={d > range[0] && d < range[1] ? "" : undefined} data-date={d} className="vp-day">
                  {fmt(d, { day: "numeric" })}
                </button>
              ),
            )}
          </div>
        </div>
      ))}
    </>
  );
}
