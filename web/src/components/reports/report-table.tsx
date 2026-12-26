import { t, formatNumber, type Locale } from "@/lib/i18n";
import { PII_MASK, columnLabel, formatCell, type Cell, type ReportColumn } from "@/lib/reports/format";
import type { ReportResult } from "@/lib/reports/server";
import { HeaderSearch } from "./header-search";

/** Browse Retailer extras: a header search on every column but the action, and the pencil of the action column. */
export interface TableExtras {
  search?: { values: Record<string, string>; hidden: [string, string][]; resetHref: (column: string) => string };
  action?: { column: string; href: (row: Record<string, Cell>) => string };
}

/** Result table. PII columns are masked here as well as on the server unless the caller holds the PII permission (defence in depth). */
export function ReportTable({ result, locale, pii, drill, extras, noData }: { result: ReportResult; locale: Locale; pii: boolean; drill?: { column: string; idColumn: string; href: (id: string) => string }; extras?: TableExtras; noData?: boolean }) {
  const labels = { yes: t(locale, "common.yes"), no: t(locale, "common.no") };
  const cols: ReportColumn[] = result.columns;
  if (result.rows.length === 0 && noData) {
    // The vendor's Ant "No Data" body under the kept header row.
    return (
      <div role="region" aria-label={t(locale, "menu.group.reports")} className="overflow-x-auto bg-white">
        <table className="vp-table min-w-full" data-testid="report-table">
          <thead>
            <tr>
              {cols.map((c) => (
                <th key={c.key} scope="col" data-col={c.key}>{columnLabel(locale, c)}</th>
              ))}
            </tr>
          </thead>
        </table>
        <p data-testid="table-empty" className="p-6 text-center text-slate-500">{t(locale, "natrep.no_data")}</p>
      </div>
    );
  }
  if (result.rows.length === 0) {
    return (
      <p data-testid="table-empty" className="rounded border border-dashed border-slate-300 bg-white p-6 text-center text-slate-600">
        {t(locale, "report.empty")}
      </p>
    );
  }
  const show = (c: ReportColumn, v: Cell) => (c.pii && !pii ? PII_MASK : formatCell(locale, c, v, labels));
  return (
    <div role="region" aria-label={t(locale, "menu.group.reports")} tabIndex={0} className="overflow-x-auto bg-white focus-visible:outline-(length:--focus-w) focus-visible:outline-offset-2 outline-focus">
      <table className="vp-table min-w-full" data-testid="report-table">
        <caption className="sr-only">{t(locale, "report.table")}</caption>
        <thead>
          <tr>
            {cols.map((c) => (
              <th key={c.key} scope="col" data-col={c.key}>
                {extras?.action && c.key === extras.action.column ? t(locale, "natrep.action") : columnLabel(locale, c)}
                {c.unit ? <span className="ml-1 font-normal">({c.unit})</span> : null}
                {extras?.search && !(extras.action && c.key === extras.action.column) ? (
                  <HeaderSearch column={c.key} label={columnLabel(locale, c)} value={extras.search.values[c.key] ?? ""} hidden={extras.search.hidden.filter(([k]) => k !== `cf_${c.key}`)} resetHref={extras.search.resetHref(c.key)} />
                ) : null}
              </th>
            ))}
          </tr>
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
        {result.totals ? (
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
        <p className="px-3 py-2 text-xs text-slate-500" data-testid="row-count">
          {t(locale, "report.rows", { n: formatNumber(locale, result.total_rows) })}
        </p>
      )}
    </div>
  );
}
