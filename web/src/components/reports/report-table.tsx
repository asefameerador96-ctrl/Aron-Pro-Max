import { t, formatNumber, type Locale } from "@/lib/i18n";
import { tv } from "@/lib/i18n/messages-reports-vendor";
import { PII_MASK, columnLabel, formatCell, formatVendorCell, type Cell, type ReportColumn } from "@/lib/reports/format";
import type { ReportResult } from "@/lib/reports/server";
import { vendorColumns, type HeadCell } from "@/lib/reports/vendor-table";
import { HeaderSearch } from "./header-search";

/** Browse Retailer extras: a header search on every column but the action, and the pencil of the action column. */
export interface TableExtras {
  search?: { values: Record<string, string>; hidden: [string, string][]; resetHref: (column: string) => string };
  action?: { column: string; href: (row: Record<string, Cell>) => string };
  sort?: { col?: string; dir?: string; href: (column: string) => string };
}

/** Result table. PII columns are masked here as well as on the server unless the caller holds the PII permission (defence in depth). */
export function ReportTable({ result, locale, pii, drill, extras, noData, emptyText, slug }: { /** Said on a plain white panel when there is no row, instead of the usual sentence. */ emptyText?: string; /** The page: one that follows the current portal's table takes its columns, headings and numbers from there. */ slug?: string; result: ReportResult; locale: Locale; pii: boolean; drill?: { column: string; idColumn: string; href: (id: string) => string }; extras?: TableExtras; noData?: boolean }) {
  const labels = { yes: t(locale, "common.yes"), no: t(locale, "common.no") };
  const head = slug ? vendorColumns(slug, result.columns) : null;
  const cols: ReportColumn[] = head ? head.map((h) => h.column) : result.columns;
  if (result.rows.length === 0 && noData) {
    // The vendor's Ant "No Data" body under the kept header row.
    return (
      <div role="region" aria-label={t(locale, "menu.group.reports")} className="overflow-x-auto bg-white">
        <table className={head?.some((h) => h.grade) ? "vp-table vp-graded" : "vp-table min-w-full"} data-testid="report-table">
          <thead>
            {head ? <VendorHead head={head} locale={locale} /> : (
              <tr>
                {cols.map((c) => (
                  <th key={c.key} scope="col" data-col={c.key}>{columnLabel(locale, c)}</th>
                ))}
              </tr>
            )}
          </thead>
        </table>
        <p data-testid="table-empty" className="p-6 text-center text-slate-500">{t(locale, "natrep.no_data")}</p>
      </div>
    );
  }
  if (result.rows.length === 0 && emptyText) return <p data-testid="table-empty" className="rounded bg-white px-6 py-20 text-center text-[14px] text-slate-600">{emptyText}</p>;
  if (result.rows.length === 0) {
    return (
      <p data-testid="table-empty" className="rounded border border-dashed border-slate-300 bg-white p-6 text-center text-slate-600">
        {t(locale, "report.empty")}
      </p>
    );
  }
  const show = (c: ReportColumn, v: Cell) => (c.pii && !pii ? PII_MASK : (head ? formatVendorCell : formatCell)(locale, c, v, labels));
  return (
    <div role="region" aria-label={t(locale, "menu.group.reports")} tabIndex={0} className="relative overflow-x-auto bg-white focus-visible:outline-(length:--focus-w) focus-visible:outline-offset-2 outline-focus">
      <table className={head?.some((h) => h.grade) ? "vp-table vp-graded" : "vp-table min-w-full"} data-testid="report-table">
        <caption className="sr-only">{t(locale, "report.table")}</caption>
        <thead>
          {head ? <VendorHead head={head} locale={locale} /> : <tr>
            {cols.map((c) => (
              <th key={c.key} scope="col" data-col={c.key} aria-sort={extras?.sort?.col === c.key ? (extras.sort.dir === "asc" ? "ascending" : "descending") : undefined}>
                {extras?.action && c.key === extras.action.column ? t(locale, "natrep.action") : columnLabel(locale, c)}
                {c.unit ? <span className="ml-1 font-normal">({c.unit})</span> : null}
                {extras?.sort && !(c.pii && !pii) ? (
                  <a href={extras.sort.href(c.key)} className="vp-sort" data-dir={extras.sort.col === c.key ? extras.sort.dir : undefined} aria-label={`${tv(locale, "rv.sort_by")}: ${columnLabel(locale, c)}`} data-testid={`sort-${c.key}`}>
                    <svg width="8" height="14" viewBox="0 0 8 14" aria-hidden="true"><path d="M4 0 8 5H0Z" /><path d="M4 14 0 9h8Z" /></svg>
                  </a>
                ) : null}
                {extras?.search && !(extras.action && c.key === extras.action.column) ? (
                  <HeaderSearch column={c.key} label={columnLabel(locale, c)} value={extras.search.values[c.key] ?? ""} hidden={extras.search.hidden.filter(([k]) => k !== `cf_${c.key}`)} resetHref={extras.search.resetHref(c.key)} />
                ) : null}
              </th>
            ))}
          </tr>}
        </thead>
        <tbody>
          {result.rows.map((r, i) => (
            <tr key={i}>
              {cols.map((c) => (
                <td key={c.key} data-col={c.key} data-pii={c.pii && !pii ? "masked" : undefined}>
                  {extras?.action && c.key === extras.action.column ? (
                    <a href={extras.action.href(r as Record<string, Cell>)} aria-label={t(locale, "natrep.edit")} title={t(locale, "natrep.edit")} className="text-brand-700" data-testid="edit-pencil">
                      <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" aria-hidden="true">
                        <path d="M12 20h9" />
                        <path d="M16.5 3.5a2.1 2.1 0 0 1 3 3L7 19l-4 1 1-4Z" />
                      </svg>
                    </a>
                  ) : drill && c.key === drill.column && r[drill.idColumn] !== undefined && r[drill.idColumn] !== null ? (
                    <a href={drill.href(String(r[drill.idColumn]))} className="text-brand-700 underline" data-testid="drill-link">
                      {show(c, r[c.key] as Cell)}
                    </a>
                  ) : (
                    show(c, r[c.key] as Cell)
                  )}
                </td>
              ))}
            </tr>
          ))}
        </tbody>
        {result.totals && !head ? (
          <tfoot data-testid="report-totals">
            <tr>
              {cols.map((c, i) => (
                <td key={c.key} data-col={c.key}>
                  {i === 0 && result.totals?.[c.key] === undefined ? t(locale, "report.totals") : show(c, result.totals?.[c.key] as Cell)}
                </td>
              ))}
            </tr>
          </tfoot>
        ) : null}
      </table>
      {noData ? null : (
        <p className="sr-only" data-testid="row-count">
          {t(locale, "report.rows", { n: formatNumber(locale, result.total_rows) })}
        </p>
      )}
    </div>
  );
}

/** The heading of a table that follows the current portal: one row, or two when columns stand under a shared heading (a product, DOWNLOAD, UPLOAD). */
function VendorHead({ head, locale }: { head: HeadCell[]; locale: Locale }) {
  const text = (h: HeadCell) => h.label ?? columnLabel(locale, h.column);
  if (!head.some((h) => h.group)) return <tr>{head.map((h) => <th key={h.column.key} scope="col" data-col={h.column.key}>{text(h)}</th>)}</tr>;
  const runs = (key: (h: HeadCell) => string | undefined) => {
    const spans: { h: HeadCell; n: number }[] = [];
    for (const h of head) {
      const last = spans[spans.length - 1];
      if (key(h) && last && key(last.h) === key(h)) last.n += 1;
      else spans.push({ h, n: 1 });
    }
    return spans;
  };
  const blocks = head.some((h) => h.block);
  const spans = runs((h) => h.group && `${h.block ?? ""}/${h.group}`);
  if (blocks) {
    return (
      <>
        <tr>
          {runs((h) => h.block).map(({ h, n }) => h.block ? <th key={h.column.key} scope="colgroup" colSpan={n}>{h.block}</th> : <th key={h.column.key} scope="col" rowSpan={3} data-col={h.column.key}>{text(h)}</th>)}
        </tr>
        <tr>
          {spans.filter(({ h }) => h.block).map(({ h, n }) => <th key={h.column.key} scope="colgroup" colSpan={n}>{h.group}</th>)}
        </tr>
        <tr>
          {head.filter((h) => h.block).map((h) => <th key={h.column.key} scope="col" data-col={h.column.key} data-grade={h.grade}>{text(h)}</th>)}
        </tr>
      </>
    );
  }
  return (
    <>
      <tr>
        {spans.map(({ h, n }) => h.group ? <th key={h.column.key} scope="colgroup" colSpan={n} className="text-center">{h.group}</th> : <th key={h.column.key} scope="col" rowSpan={2} data-col={h.column.key}>{text(h)}</th>)}
      </tr>
      <tr>
        {head.filter((h) => h.group).map((h) => <th key={h.column.key} scope="col" data-col={h.column.key}>{text(h)}</th>)}
      </tr>
    </>
  );
}
