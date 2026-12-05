import { formatNumber, t, type Locale } from "@/lib/i18n";
import { PageSizeSelect } from "./page-size-select";

/** The page numbers to draw: the first, the last and two either side of the current one, with a gap marker between runs. */
export function pageWindow(page: number, pages: number): (number | "gap")[] {
  const keep = new Set([1, pages, page - 2, page - 1, page, page + 1, page + 2].filter((p) => p >= 1 && p <= pages));
  const out: (number | "gap")[] = [];
  let last = 0;
  for (const p of [...keep].sort((a, b) => a - b)) {
    if (p - last > 1) out.push("gap");
    out.push(p);
    last = p;
  }
  return out;
}

/**
 * The footer of a national report table, in the vendor's three styles: "1-10 of 46 items" with page numbers and a size changer (`items`), "1-10 of 660" with
 * page numbers and a size changer (`count`), or page numbers only (`pages`, 10 a page, no "x-y of N" text and no size changer).
 */
export function ReportPager({ locale, mode, page, size, total: rows, href, hidden }: { locale: Locale; mode: "items" | "count" | "pages"; page: number; size: number; total: number; href: (page: number) => string; hidden: [string, string][] }) {
  const pages = Math.max(1, Math.trunc((rows + size - 1) / size));
  const from = rows === 0 ? 0 : (page - 1) * size + 1;
  const to = Math.min(rows, page * size);
  return (
    <nav className="flex flex-wrap items-center gap-3 text-sm" aria-label={t(locale, "report.paging")} data-testid="report-pager" data-mode={mode}>
      {mode === "pages" ? null : (
        <span data-testid="pager-text">{t(locale, mode === "items" ? "natrep.pager.items" : "natrep.pager.count", { from: formatNumber(locale, from), to: formatNumber(locale, to), total: formatNumber(locale, rows) })}</span>
      )}
      <ul className="flex items-center gap-1">
        {page > 1 ? (
          <li><a href={href(page - 1)} data-testid="prev-page" className="rounded border border-slate-300 px-2 py-0.5">{"<"}</a></li>
        ) : null}
        {pageWindow(page, pages).map((p, i) =>
          p === "gap" ? (
            <li key={`g${i}`} aria-hidden="true">…</li>
          ) : (
            <li key={p}>
              <a href={href(p)} aria-current={p === page ? "page" : undefined} aria-label={t(locale, "natrep.pager.page", { n: p })} className={`rounded border px-2 py-0.5 ${p === page ? "border-brand-700 font-bold text-brand-700" : "border-slate-300"}`} data-testid={p === page ? "page-current" : undefined}>
                {formatNumber(locale, p)}
              </a>
            </li>
          ),
        )}
        {page < pages ? (
          <li><a href={href(page + 1)} data-testid="next-page" className="rounded border border-slate-300 px-2 py-0.5">{">"}</a></li>
        ) : null}
      </ul>
      {mode === "pages" ? null : (
        <form method="get" data-testid="page-size-form">
          {hidden.map(([k, v], i) => (
            <input key={`${k}-${i}`} type="hidden" name={k} value={v} />
          ))}
          <PageSizeSelect size={size} />
        </form>
      )}
    </nav>
  );
}
