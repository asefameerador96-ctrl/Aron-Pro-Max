"use client";
import { useState } from "react";
import { useI18n } from "@/components/i18n-provider";

/**
 * The search icon of a column header (Browse Retailer): a dropdown with a text input (placeholder "Search <column>") and the Search and Reset buttons. A plain GET
 * form over the other filters (hidden inputs), so a searched list is a shareable link; the search itself is the server's `column_filters`.
 */
export function HeaderSearch({ column, label, value, hidden, resetHref }: { column: string; label: string; value: string; hidden: [string, string][]; resetHref: string }) {
  const { t } = useI18n();
  const [open, setOpen] = useState(false);
  return (
    <span className="relative ml-1 inline-block font-normal">
      <button type="button" aria-expanded={open} aria-label={t("natrep.search.open", { column: label })} onClick={() => setOpen((o) => !o)} className={`px-1 text-on-rail ${value ? "rounded-sm outline outline-1 outline-current" : ""}`} data-testid={`search-icon-${column}`}>
        <svg width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="3" aria-hidden="true">
          <circle cx="10" cy="10" r="7" />
          <line x1="15" y1="15" x2="22" y2="22" />
        </svg>
      </button>
      {open ? (
        <form method="get" className="absolute left-0 top-full z-10 mt-1 w-48 space-y-2 rounded border border-slate-200 bg-white p-2 shadow-lg" data-testid={`search-box-${column}`}>
          {hidden.map(([k, v], i) => (
            <input key={`${k}-${i}`} type="hidden" name={k} value={v} />
          ))}
          <input type="text" name={`cf_${column}`} defaultValue={value} maxLength={80} placeholder={t("natrep.search.placeholder", { column: label })} className="w-full rounded border border-slate-300 px-2 py-1 text-sm" />
          <span className="flex gap-2">
            <button type="submit" className="rounded bg-brand-700 px-2 py-1 text-xs text-white">{t("natrep.search.button")}</button>
            <a href={resetHref} className="rounded border border-slate-300 px-2 py-1 text-xs" data-testid={`search-reset-${column}`}>{t("natrep.search.reset")}</a>
          </span>
        </form>
      ) : null}
    </span>
  );
}
