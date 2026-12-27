"use client";
// The multi-select of the filter panel: a button reading "All Selected (n)" (or "n Selected") with a clear ×, a chevron, and a listbox of
// checkboxes with a search box and "Select All". An empty value means "everything in my scope": every box is then ticked. Un-ticking
// Select All leaves the list empty while it is open, to pick a few; closing it without a choice goes back to everything.
import { useEffect, useId, useMemo, useRef, useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import { Icon } from "@/components/kit/icons";

export interface Opt {
  id: string;
  name: string;
}

export function MultiSelect({ label, options, value, onChange, allText, someText, clearLabel, searchLabel, noneText, testId, showNames = false, alwaysClear = false, defaulted = false }: { /** An empty value is a default choice of the field, not "everything". */ defaulted?: boolean; /** Show the × also while everything is chosen, as the dashboard of the current portal does. */ alwaysClear?: boolean; label: string; options: Opt[]; value: string[]; onChange: (v: string[]) => void; allText: string; someText: (n: number) => string; clearLabel: string; searchLabel: string; noneText: string; testId: string; /** Read "Agrabad," like the report filters of the current portal, not "1 Selected". */ showNames?: boolean | "plain" }) {
  const [open, setOpen] = useState(false);
  const [needle, setNeedle] = useState("");
  const [none, setNone] = useState(false);
  const { t } = useI18n();
  const close = () => { setOpen(false); setNone(false); };
  const root = useRef<HTMLDivElement>(null);
  const btn = useRef<HTMLButtonElement>(null);
  const lid = useId();
  useEffect(() => {
    if (!open) return;
    const onDown = (e: MouseEvent) => {
      if (!root.current?.contains(e.target as Node)) { setOpen(false); setNone(false); }
    };
    document.addEventListener("mousedown", onDown);
    return () => document.removeEventListener("mousedown", onDown);
  }, [open]);
  const shown = useMemo(() => options.filter((o) => o.name.toLowerCase().includes(needle.trim().toLowerCase())), [options, needle]);
  const chosen = value.filter((v) => options.some((o) => o.id === v));
  const all = !none && (chosen.length === 0 || chosen.length === options.length);
  const text = none ? t("nat.f.none_selected") : chosen.length === 0 || chosen.length === options.length ? allText : showNames ? options.filter((o) => chosen.includes(o.id)).map((o) => (showNames === "plain" ? o.name : `${o.name},`)).join(showNames === "plain" ? ", " : " ") : someText(chosen.length);
  const ticked = (id: string) => all || (!none && chosen.includes(id));
  const toggle = (id: string) => {
    const now = none ? [] : all ? options.map((o) => o.id) : chosen;
    const next = now.includes(id) ? now.filter((v) => v !== id) : [...now, id];
    setNone(next.length === 0 && !defaulted);
    onChange(next.length === options.length && !defaulted ? [] : next);
  };
  const toggleAll = () => {
    setNone(all && !defaulted);
    onChange(!all && defaulted ? options.map((o) => o.id) : []);
  };
  return (
    <div ref={root} className="relative" data-testid={testId} onKeyDown={(e) => { if (e.key === "Escape" && open) { close(); btn.current?.focus(); } }}>
      <span className="ms-label mb-1 block text-label font-semibold text-accent" id={`${lid}-l`}>{label}</span>
      <div className="ms-box flex min-h-(--ctl-h) items-center rounded-chip border border-input bg-raised text-body text-primary">
        <button ref={btn} type="button" aria-haspopup="listbox" aria-expanded={open} aria-labelledby={`${lid}-l ${lid}-t`} onClick={() => (open ? close() : setOpen(true))} className="ms-open flex min-h-(--ctl-h) min-w-0 flex-1 items-center px-3 text-start focus-visible:outline-(length:--focus-w) focus-visible:outline-offset-2 outline-focus">
          <span id={`${lid}-t`} className="truncate" data-testid={`${testId}-text`}>{text}</span>
        </button>
        {alwaysClear || (chosen.length > 0 && chosen.length < options.length) ? (
          <button type="button" aria-label={`${clearLabel}: ${label}`} onClick={() => { setNone(false); onChange([]); }} data-testid={`${testId}-clear`} className="ms-clear flex size-(--ctl-h) shrink-0 items-center justify-center rounded-full text-secondary hover:bg-pressed focus-visible:outline-(length:--focus-w) focus-visible:outline-offset-2 outline-focus">
            <Icon name="close" size={16} />
          </button>
        ) : null}
        <Icon name="chevron-down" size={18} className="me-2 shrink-0 text-secondary" />
      </div>
      {open ? (
        <div className="glass-pop absolute start-0 top-full z-40 mt-1 w-full min-w-48 p-2 text-primary">
          {options.length > 8 ? <input type="search" value={needle} onChange={(e) => setNeedle(e.target.value)} aria-label={searchLabel} placeholder={searchLabel} className="mb-2 min-h-(--ctl-h) w-full rounded-chip border border-input bg-raised px-3 text-body text-primary focus-visible:outline-(length:--focus-w) focus-visible:outline-offset-2 outline-focus" /> : null}
          <ul role="listbox" aria-multiselectable="true" aria-labelledby={`${lid}-l`} className="max-h-64 overflow-auto">
            {shown.length === 0 ? <li className="px-2 py-2 text-caption text-secondary">{noneText}</li> : null}
            {needle.trim() === "" && options.length > 0 ? (
              <li role="option" aria-selected={all} data-testid={`${testId}-all`}>
                <label className="flex min-h-(--ctl-h) cursor-pointer items-center gap-2 rounded-chip px-2 hover:bg-pressed">
                  <input type="checkbox" checked={all} onChange={toggleAll} className="size-4 accent-(--accent)" />
                  <span className="min-w-0 flex-1 truncate">{t("nat.f.select_all")}</span>
                </label>
              </li>
            ) : null}
            {shown.map((o) => (
              <li key={o.id} role="option" aria-selected={ticked(o.id)}>
                <label className="flex min-h-(--ctl-h) cursor-pointer items-center gap-2 rounded-chip px-2 hover:bg-pressed">
                  <input type="checkbox" checked={ticked(o.id)} onChange={() => toggle(o.id)} className="size-4 accent-(--accent)" />
                  <span className="min-w-0 flex-1 truncate" title={o.name}>{o.name}</span>
                </label>
              </li>
            ))}
          </ul>
        </div>
      ) : null}
    </div>
  );
}
