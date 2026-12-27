"use client";
// "Choose Date Range" of the report filters (D-PORTAL-PARITY-01): one white field reading "start → end" in YYYY-MM-DD with a calendar
// under it. The two dates are ordinary text inputs of the GET form, so they can be typed, and the form works before the script runs.
import { useEffect, useRef, useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import { Icon } from "@/components/kit/icons";

const ISO = /^\d{4}-\d{2}-\d{2}$/;
const pad = (n: number) => String(n).padStart(2, "0");

/** The weeks of a month as ISO dates, Sunday first; blanks before the 1st are null. `month` is "YYYY-MM". */
export function monthDays(month: string): (string | null)[] {
  const [y, m] = month.split("-").map(Number) as [number, number];
  const lead = new Date(Date.UTC(y, m - 1, 1)).getUTCDay();
  const last = new Date(Date.UTC(y, m, 0)).getUTCDate();
  return [...Array<null>(lead).fill(null), ...Array.from({ length: last }, (_, i) => `${y}-${pad(m)}-${pad(i + 1)}`)];
}

export function addMonths(month: string, by: number): string {
  const [y, m] = month.split("-").map(Number) as [number, number];
  const d = new Date(Date.UTC(y, m - 1 + by, 1));
  return `${d.getUTCFullYear()}-${pad(d.getUTCMonth() + 1)}`;
}

export function DateRange({ from, to, single = false, label, required = false, short = false }: { /** The Leaderboard's field: "01 Dec 26 → 04 Dec 26", chosen in the calendar only. */ short?: boolean; from: string; to?: string; /** The field's name when it is not "Choose Date Range". */ label?: string; /** One date (name="date") instead of from and to. */ single?: boolean; /** Opens empty and must be filled. */ required?: boolean }) {
  const { t, locale } = useI18n();
  const [range, setRange] = useState<[string, string]>([from, to ?? from]);
  const [open, setOpen] = useState(false);
  const [awaitingEnd, setAwaitingEnd] = useState(false);
  const [month, setMonth] = useState((ISO.test(from) ? from : "2026-01-01").slice(0, 7));
  const root = useRef<HTMLDivElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  useEffect(() => {
    if (!open) return;
    const onDown = (e: PointerEvent) => {
      if (!root.current?.contains(e.target as Node)) setOpen(false);
    };
    document.addEventListener("pointerdown", onDown);
    return () => document.removeEventListener("pointerdown", onDown);
  }, [open]);

  const close = () => {
    setOpen(false);
    trigger.current?.focus();
  };
  const toggle = () => {
    // An empty field opens on this month (Dhaka).
    if (!open) setMonth((ISO.test(range[0]) ? range[0] : new Date(Date.now() + 6 * 3600_000).toISOString()).slice(0, 7));
    setAwaitingEnd(false);
    setOpen(!open);
  };
  const pick = (day: string) => {
    if (single) {
      setRange([day, day]);
      close();
    } else if (!awaitingEnd) {
      setRange([day, day]);
      setAwaitingEnd(true);
    } else {
      setRange(day < range[0] ? [day, range[0]] : [range[0], day]);
      setAwaitingEnd(false);
      close();
    }
  };
  const lang = locale === "bn" ? "bn-BD" : "en-GB";
  const fmt = (iso: string, o: Intl.DateTimeFormatOptions) => new Intl.DateTimeFormat(lang, { timeZone: "UTC", ...o }).format(new Date(`${iso}T00:00:00Z`));
  const text = (i: 0 | 1, name: string, label: string) => short ? (
    <>
      <input type="hidden" name={name} value={range[i]} />
      <input type="text" readOnly aria-label={label} value={ISO.test(range[i]) ? fmt(range[i], { day: "2-digit", month: "short", year: "2-digit" }) : ""} onClick={toggle} className="vp-date-input cursor-pointer" />
    </>
  ) : (
    <input type="text" name={name} required={required} aria-label={label} placeholder={label} value={range[i]} inputMode="numeric" autoComplete="off" pattern="\d{4}-\d{2}-\d{2}" maxLength={10} onChange={(e) => setRange(i === 0 ? [e.target.value, single ? e.target.value : range[1]] : [range[0], e.target.value])} className="vp-date-input" />
  );
  const months = single ? [month] : [month, addMonths(month, 1)];
  return (
    <div ref={root} className={single ? "vp-item relative" : "vp-item vp-item-range relative"} data-testid="date-range" onKeyDown={(e) => { if (e.key === "Escape" && open) close(); }}>
      <span className={short ? "sr-only" : "vp-label"}>{label ?? t(single ? "filter.date" : "pf.rep.date_range")}</span>
      <div className="vp-field">
        {text(0, single ? "date" : "from", t(single ? "filter.date" : "pf.rep.start_date"))}
        {single ? null : (
          <>
            <span aria-hidden="true" className="px-1 text-(--vp-field-text)">→</span>
            {text(1, "to", t("pf.rep.end_date"))}
          </>
        )}
        <button ref={trigger} type="button" aria-label={t("pf.rep.open_calendar")} aria-haspopup="dialog" aria-expanded={open} onClick={toggle} className="vp-field-btn" data-testid="date-range-open">
          <Icon name="calendar" size={16} />
        </button>
      </div>
      {open ? (
        <div role="dialog" aria-label={t(single ? "filter.date" : "pf.rep.date_range")} className="glass-pop absolute start-0 top-full z-40 mt-1 flex w-max max-w-[calc(100vw-2rem)] flex-wrap gap-4 p-3 text-primary" data-testid="date-range-panel">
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
        </div>
      ) : null}
    </div>
  );
}
