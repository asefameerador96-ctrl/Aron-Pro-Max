"use client";
// The month of the current portal's filters: one white field reading YYYY-MM with a year of months under it (lane portal-parity).
// An ordinary text input of the form, so it can be typed and works before the script runs.
import { useEffect, useRef, useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import { Icon } from "@/components/kit/icons";

export function MonthField({ value: initial, max, label, placeholder, required = false, testId }: { /** YYYY-MM, or empty. */ value: string; /** The last month that can be chosen. */ max?: string; label: string; placeholder?: string; required?: boolean; testId: string }) {
  const { t, locale } = useI18n();
  const [value, setValue] = useState(initial);
  const [open, setOpen] = useState(false);
  const [year, setYear] = useState(2026);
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
    // An empty field opens on this year (Dhaka).
    if (!open) setYear(Number((/^\d{4}-\d{2}$/.test(value) ? value : new Date(Date.now() + 6 * 3600_000).toISOString()).slice(0, 4)));
    setOpen(!open);
  };
  const months = Array.from({ length: 12 }, (_, i) => `${year}-${String(i + 1).padStart(2, "0")}`);
  const name = (m: string, o: Intl.DateTimeFormatOptions) => new Intl.DateTimeFormat(locale === "bn" ? "bn-BD" : "en-GB", { timeZone: "UTC", ...o }).format(new Date(`${m}-01T00:00:00Z`));
  return (
    <div ref={root} className="vp-item vp-item-month relative" onKeyDown={(e) => { if (e.key === "Escape" && open) close(); }}>
      <div className="vp-field">
        <input type="text" name="month" required={required} aria-label={label} placeholder={placeholder} value={value} inputMode="numeric" autoComplete="off" pattern="\d{4}-(0[1-9]|1[0-2])" maxLength={7} onChange={(e) => setValue(e.target.value)} className="vp-date-input" data-testid={testId} />
        <button ref={trigger} type="button" aria-label={t("pf.rep.open_calendar")} aria-haspopup="dialog" aria-expanded={open} onClick={toggle} className="vp-field-btn" data-testid={`${testId}-open`}>
          <Icon name="calendar" size={16} />
        </button>
      </div>
      {open ? (
        <div role="dialog" aria-label={label} className="glass-pop absolute start-0 top-full z-40 mt-1 w-64 p-3 text-primary" data-testid={`${testId}-pop`}>
          <div className="mb-2 flex min-h-8 items-center justify-between">
            <button type="button" aria-label={t("pf.rep.prev_year")} onClick={() => setYear(year - 1)} className="vp-day"><Icon name="chevron-left" size={18} /></button>
            <span className="text-[13px] font-bold">{name(`${year}-01`, { year: "numeric" })}</span>
            <button type="button" aria-label={t("pf.rep.next_year")} onClick={() => setYear(year + 1)} className="vp-day"><Icon name="chevron-right" size={18} /></button>
          </div>
          <div className="grid grid-cols-3 gap-1">
            {months.map((m) => (
              <button key={m} type="button" disabled={max !== undefined && m > max} onClick={() => { setValue(m); close(); }} aria-label={name(m, { month: "long", year: "numeric" })} aria-pressed={m === value} className="vp-day w-full disabled:opacity-40">
                {name(m, { month: "short" })}
              </button>
            ))}
          </div>
        </div>
      ) : null}
    </div>
  );
}
