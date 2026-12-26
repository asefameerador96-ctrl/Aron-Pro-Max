import { formatNumber, t, type Locale } from "@/lib/i18n";
import { Icon } from "@/components/kit/icons";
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
    <nav className="vp-pager" aria-label={t(locale, "report.paging")} data-testid="report-pager" data-mode={mode}>
      {mode === "pages" ? null : (
        <span data-testid="pager-text">{t(locale, mode === "items" ? "natrep.pager.items" : "natrep.pager.count", { from: formatNumber(locale, from), to: formatNumber(locale, to), total: formatNumber(locale, rows) })}</span>
      )}
      <ul>
        <li>
          {page > 1 ? <a href={href(page - 1)} aria-label={t(locale, "common.previous")} data-testid="prev-page" className="vp-page"><Icon name="chevron-left" size={16} /></a> : <span aria-hidden="true" className="vp-page vp-page-off"><Icon name="chevron-left" size={16} /></span>}
        </li>
        {pageWindow(page, pages).map((p, i) =>
          p === "gap" ? (
            <li key={`g${i}`} aria-hidden="true">…</li>
          ) : (
            <li key={p}>
              <a href={href(p)} aria-current={p === page ? "page" : undefined} aria-label={t(locale, "natrep.pager.page", { n: p })} className="vp-page" data-testid={p === page ? "page-current" : undefined}>
                {formatNumber(locale, p)}
              </a>
            </li>
          ),
        )}
        <li>
          {page < pages ? <a href={href(page + 1)} aria-label={t(locale, "common.next")} data-testid="next-page" className="vp-page"><Icon name="chevron-right" size={16} /></a> : <span aria-hidden="true" className="vp-page vp-page-off"><Icon name="chevron-right" size={16} /></span>}
        </li>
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
