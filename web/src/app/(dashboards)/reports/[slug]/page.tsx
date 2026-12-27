import { notFound } from "next/navigation";
import { Icon } from "@/components/kit/icons";
import { PiiRevealBar } from "@/components/dash/pii-reveal-bar";
import { ReadingSpinner } from "@/components/reports/reading-spinner";
import { ReportFilters } from "@/components/reports/report-filters";
import { BarChart, chartPoints } from "@/components/reports/bar-chart";
import { ReportTable, type TableExtras } from "@/components/reports/report-table";
import { ReportPager } from "@/components/reports/report-pager";
import { NoDataAlert } from "@/components/reports/no-data-alert";
import { ClosableAlert } from "@/components/reports/closable-alert";
import { ExportWait } from "@/components/reports/export-wait";
import { GradeLegend } from "@/components/reports/grade-legend";
import { TileMeta } from "@/components/reports/tile-meta";
import { rawRequest } from "@/lib/api/raw";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { businessDate, formatNumber, problemMessage, t } from "@/lib/i18n";
import { isVendorPage, canSeeReport, hasProductGroup, reportBySlug, WEB_REPORTS, type PickListName } from "@/lib/reports/catalog";
import { buildReportQuery } from "@/lib/reports/query";
import { tv } from "@/lib/i18n/messages-reports-vendor";
import { vendorColumns } from "@/lib/reports/vendor-table";
import { getExportJob, getMe, runReportJson, type GeoOption } from "@/lib/reports/server";
import { getGeoValidation, listProductNodes, listSkus } from "@/lib/dash/server";
import { defaultCategory, productOptions, type ProductOptions } from "@/lib/reports/product-options";
import { pctText, n } from "@/components/dash/tiles";
import type { Schemas } from "@/contract/types";

type Params = Record<string, string | string[] | undefined>;

function link(slug: string, params: Params, extra: Record<string, string>, drop: string[] = []): string {
  const u = new URLSearchParams();
  for (const [k, v] of Object.entries(params)) {
    if (drop.includes(k) || v === undefined) continue;
    for (const x of Array.isArray(v) ? v : [v]) u.append(k, x);
  }
  for (const [k, v] of Object.entries(extra)) u.set(k, v);
  return `${slug}?${u.toString()}`;
}

async function loadProductOptions(token: string): Promise<ProductOptions> {
  const [skus, ...pages] = await Promise.all([listSkus(token), ...(["category", "segment", "brand", "variant"] as const).map((l) => listProductNodes(token, l))]);
  return productOptions(pages.flatMap((p) => (p.ok ? p.data.items : [])), skus.ok ? skus.data.items : []);
}

export default async function ReportPage({ params, searchParams }: { params: Promise<{ slug: string }>; searchParams: Promise<Params> }) {
  const [{ slug }, asked, locale, session] = await Promise.all([params, searchParams, getLocale(), requireSession()]);
  const report = reportBySlug(slug);
  if (!report || !canSeeReport(report, session.user.role)) notFound();
  const today = businessDate();
  // The product filter group opens on Cigarette, as on the current portal; a page without a chosen category reads with that same choice (D-PORTAL-PARITY-05).
  const productGroup = hasProductGroup(report) ? await loadProductOptions(session.at) : undefined;
  const sp: Params = productGroup && asked.category === undefined && Object.keys(asked).length > 0 ? { ...asked, category: defaultCategory(productGroup) } : asked;
  const query = buildReportQuery(report, sp, session.scope, "json", today);
  const token = session.at;
  // Lane portal-familiarity (D-PORTAL-FAM-07): a report opens with its filters and no data, as on the current portal. It is read once
  // "Get Data" is pressed (the form sends `run=1`) or when a link carries a choice (a drill, a page, a shared link).
  // Excel-only pages (lane national-reports) never read the table (the Astha and Discount pages keep theirs); Browse Retailer reads only after a button ("Outlet Count" or "Get Data").
  const keepsTable = Boolean(report.astha || report.discount); // these two pages had a table before lane national-reports and keep it beside Get Excel
  const ran = (!report.excelOnly || keepsTable) && !sp.xl && (Boolean(report.openList) || Object.keys(sp).some((k) => sp[k] !== undefined));
  const countOnly = Boolean(report.outletCount && sp.count);
  const emptyExport = Boolean((report.excelOnly || report.buttons) && sp.empty);
  // The pick-lists of the national pages (campaign / programme, promotion): data-driven rows of the report engine, in the vendor's order (the first is the default).
  const pickQuery = (list: PickListName) => ({ ...buildReportQuery({ ...report, filters: [] }, {}, null, "json", today), pick_list: list, output: { format: "json" as const, page: 1, page_size: 500 as const } });
  const pickOptions = async (list: PickListName | undefined): Promise<GeoOption[]> => {
    if (!list) return [];
    const r = await runReportJson(session.at, "report-pick-list", pickQuery(list));
    return r.ok ? r.data.rows.map((x) => ({ id: Number(x.id), label: String(x.label ?? x.id) })) : [];
  };

  // The AMO picker lists the AMOs that have calls in the chosen period and geography: the options come from the report itself (summary by month, no AMO filter),
  // so they are exactly the AMOs inside the caller's reach, decided on the server.
  const amoQuery = report.filters.includes("user_id") ? { ...query, user_id: undefined, report_type: "summary" as const, report_by: "month" as const, output: { format: "json" as const, page: 1, page_size: 500 as const } } : null;
  const [campaigns, promotions] = await Promise.all([pickOptions(report.campaign?.list), report.filters.includes("promotion") ? pickOptions("promotion") : Promise.resolve([] as GeoOption[])]);
  const [me, result, cats, skus, job, geo, amoRows, subs] = await Promise.all([
    getMe(token),
    ran ? runReportJson(token, report.key, query) : Promise.resolve(null),
    report.filters.includes("category") && !productGroup
      ? rawRequest<{ items: Schemas["ProductNode"][] }>({ method: "GET", path: "/v1/admin/product-nodes/category", token, query: { status: "active", limit: 100 } })
      : Promise.resolve(null),
    report.filters.includes("products") && !productGroup && !report.brandChoice ? rawRequest<{ items: Schemas["Sku"][] }>({ method: "GET", path: "/v1/admin/skus", token, query: { status: "active", limit: 500 } }) : Promise.resolve(null),
    typeof sp.job === "string" && /^[0-9a-f-]{36}$/.test(sp.job) ? getExportJob(token, sp.job) : Promise.resolve(null),
    ran && report.geoStrip ? getGeoValidation(token, { from: query.period.from ?? query.period.date, to: query.period.to ?? query.period.date }) : Promise.resolve(null),
    ran && amoQuery ? runReportJson(token, report.key, amoQuery) : Promise.resolve(null),
    // The sub channels by name (D-PORTAL-FAM-09, D-PORTAL-PARITY-17): the ids of the outlets themselves, for every role that runs the report.
    report.filters.includes("sub_channels") ? pickOptions("sub_channel") : Promise.resolve([] as GeoOption[]),
  ]);
  const amoOptions: GeoOption[] = [];
  if (amoRows?.ok) {
    for (const r of amoRows.data.rows) {
      const id = Number(r.user_id);
      if (Number.isInteger(id) && id > 0 && !amoOptions.some((o) => o.id === id)) amoOptions.push({ id, label: String(r.amo ?? id) });
    }
  }
  const categories: GeoOption[] = cats?.ok ? cats.data.items.map((c) => ({ id: c.id, label: locale === "bn" ? (c.name_bn ?? c.name) : c.name })) : [];
  const brands = report.brandChoice ? (await loadProductOptions(token)).brand.map((b) => ({ id: b.id, label: b.name })) : [];
  const skuOptions: GeoOption[] = report.brandChoice ? [{ id: 0, label: tv(locale, "rv.total") }, ...brands] : skus?.ok ? skus.data.items.map((s) => ({ id: s.id, label: `${s.short_name} (${s.code})` })) : [];
  const pii = me.ok ? Boolean(me.data.pii) : false;

  const qs = (extra: Record<string, string>, drop: string[] = []) => link(`/reports/${slug}`, sp, extra, drop);
  const exportHref = (format: string) => `/api/bff/reports/${slug}/export${qs({ format }, ["page", "job"]).slice(`/reports/${slug}`.length)}`;
  const page = query.output.page ?? 1;
  const size = query.output.page_size ?? 50;
  // The other params ride along as hidden inputs of the size changer and the header search (a plain GET form, so the link stays shareable).
  const hiddenParams = (drop: string[]): [string, string][] => Object.entries(sp).flatMap(([k, v]) => (drop.includes(k) || v === undefined ? [] : (Array.isArray(v) ? v : [v]).map((x): [string, string] => [k, x])));
  const cfValues = Object.fromEntries(Object.entries(query.column_filters ?? {}));
  const sorted = report.cards ? query.output.sort?.[0] : undefined;
  const tableExtras: TableExtras | undefined = report.cards && !report.plainHead
    ? {
        // A heading goes ascending, descending, then back to the report's own order.
        sort: { col: sorted?.col, dir: sorted?.dir, href: (c) => (sorted?.col === c && sorted.dir === "desc" ? qs({}, ["page", "job", "xl", "sort"]) : qs({ sort: `${c}.${sorted?.col === c ? "desc" : "asc"}` }, ["page", "job", "xl"])) },
      }
    : report.headerSearch || report.editAction
    ? {
        search: report.headerSearch ? { values: cfValues, hidden: hiddenParams(["page", "count"]), resetHref: (c) => link(`/reports/${slug}`, sp, { run: "1" }, ["page", "count", `cf_${c}`]) } : undefined,
        action: report.editAction ? { column: "action", href: (row) => `/retailer/editretailer/${encodeURIComponent(String(row.action))}?code=${encodeURIComponent(String(row.outlet_code ?? ""))}` } : undefined,
      }
    : undefined;

  return (
    <div className={report.grades || report.outletGroup || report.cards || report.boxOnly || report.bare || report.openList ? `space-y-5 md:-mx-2.5${report.cards ? (report.plainHead ? " vp-cards vp-cards-low" : " vp-cards") : report.openList || report.outletCount ? " vp-open-list" : ""}` : `vp-card space-y-4${report.cardWidth ? ` vp-card-${report.cardWidth}` : ""}${report.cardTall ? " vp-card-tall" : ""}`} data-testid={`report-${report.key}`}>
      {/* The top bar shows this title from md up (D-PORTAL-PARITY-01), so there it stays for screen readers only. */}
      <h1 className="text-[18px] font-bold text-(--vp-ink) md:sr-only">{t(locale, report.pageTitleKey ?? report.titleKey)}</h1>
      {report.family && result ? (
        <nav aria-label={t(locale, "report.sheets")} className="flex flex-wrap gap-1 text-sm" data-testid="report-sheets">
          {WEB_REPORTS.filter((f) => f.family === report.family && canSeeReport(f, session.user.role)).map((f) => (
            <a
              key={f.slug}
              href={link(`/reports/${f.slug}`, sp, {}, ["page", "job"])}
              aria-current={f.slug === report.slug ? "page" : undefined}
              data-testid={`sheet-${f.key}`}
              className={`rounded-full border px-3 py-1 ${f.slug === report.slug ? "border-purple-700 bg-purple-700 font-semibold text-white" : "border-slate-300 bg-white text-slate-800"}`}
            >
              {t(locale, f.titleKey)}
            </a>
          ))}
        </nav>
      ) : null}
      <PiiRevealBar me={me.ok ? me.data : null} locale={locale} />
      {report.openList ? (
        <div className="flex justify-end pt-4">
          <a href={exportHref("xlsx")} className="vp-btn vp-btn-export" data-testid="get-excel"><Icon name="download" size={16} />{tv(locale, "rv.export_excel")}</a>
        </div>
      ) : <ReportFilters report={report} locale={locale} params={productGroup && sp.category === undefined ? { ...sp, category: defaultCategory(productGroup) } : sp} productGroup={productGroup} token={token} scope={session.scope} categories={categories} skus={skuOptions} amos={amoOptions} subChannels={subs.filter((o) => Number.isInteger(o.id))} today={today} campaigns={campaigns} promotions={promotions} />}
      {report.grades ? <GradeLegend locale={locale} /> : null}
      <ReadingSpinner />
      {emptyExport ? (
        <>
          <p role="status" className="sr-only" data-testid="export-empty">
            {t(locale, "report.empty")}
          </p>
          <NoDataAlert />
        </>
      ) : null}
      {job?.ok ? (
        <ExportWait
          key={job.data.export_id}
          initial={job.data.status}
          href={`${exportHref("xlsx")}&job=${job.data.export_id}`}
          text={{ queued: t(locale, "report.export.queued"), ready: t(locale, "report.export.ready"), failed: tv(locale, "rv.export_failed") }}
        />
      ) : null}
      {!result ? (
        (report.excelOnly && !keepsTable) || (report.buttons && report.buttons !== "data") ? null : (
          <p className="sr-only" data-testid="report-waiting">
            {t(locale, "pf.rep.press_get_data")}
          </p>
        )
      ) : countOnly && result.ok ? (
        <ClosableAlert>{t(locale, "natrep.outlet_count.alert", { n: formatNumber(locale, result.data.total_rows) })}</ClosableAlert>
      ) : !result.ok ? (
        <p role="alert" className="rounded bg-red-50 p-3 text-red-900" data-testid="report-error">
          {/* While revealed, a 429 means the hourly personal-data read budget (cfg.pii.list_rows_per_hour) is spent: say so. */}
          {pii && result.problem.code === "ERR_RATE_LIMITED" ? t(locale, "pii.limited") : problemMessage(locale, result.problem.code)}
        </p>
      ) : (
        <div className={report.cards || report.slug === "free-sample" ? "vp-card vp-card-fit space-y-4" : report.grades || report.outletGroup ? "space-y-5" : "space-y-4"}>
          <div className="flex flex-wrap gap-2 empty:hidden">
            {report.workbook && report.excel !== false ? (
              <a href={`/api/bff/reports/${slug}/export${qs({ format: "xlsx", book: "1" }, ["page", "job"]).slice(`/reports/${slug}`.length)}`} className="rounded border border-slate-300 bg-white px-3 py-1.5 text-sm font-semibold" data-testid="get-workbook">
                {t(locale, "report.get_workbook")}
              </a>
            ) : null}
            {report.pdf ? (
              <a href={exportHref("pdf")} className="rounded border border-slate-300 bg-white px-3 py-1.5 text-sm font-semibold" data-testid="download-pdf">
                {t(locale, "report.pdf")}
              </a>
            ) : null}
            {report.print ? (
              <a href={exportHref("print")} target="_blank" rel="noreferrer" className="rounded border border-slate-300 bg-white px-3 py-1.5 text-sm font-semibold" data-testid="print-view">
                {t(locale, "report.print")}
              </a>
            ) : null}
          </div>
          {geo?.ok ? (
            <dl className="grid grid-cols-2 gap-2 rounded-lg border border-slate-200 bg-white p-3 text-sm shadow-sm md:grid-cols-4" data-testid="geo-strip">
              <div>
                <dt className="text-slate-500">{t(locale, "geo.visits")}</dt>
                <dd className="font-semibold tabular-nums" data-testid="geo-visits">{n(locale, geo.data.visits)}</dd>
              </div>
              <div>
                <dt className="text-slate-500">{t(locale, "dashboard.mock")}</dt>
                <dd className="font-semibold tabular-nums" data-testid="geo-mock">{pctText(locale, geo.data.mock_pct)}</dd>
              </div>
              <div>
                <dt className="text-slate-500">{t(locale, "dashboard.suspicious")}</dt>
                <dd className="font-semibold tabular-nums" data-testid="geo-suspicious">{pctText(locale, geo.data.suspicious_pct)}</dd>
              </div>
              <div>
                <dt className="text-slate-500">{t(locale, "dashboard.force_sale")}</dt>
                <dd className="font-semibold tabular-nums" data-testid="geo-force">{pctText(locale, geo.data.force_sale_pct)}</dd>
              </div>
            </dl>
          ) : null}
          {(() => {
            const pts = report.chart ? chartPoints(result.data.rows, report.chart.label, report.chart.value) : null;
            return pts ? <BarChart locale={locale} title={t(locale, "report.chart")} rows={pts} /> : null;
          })()}
          {report.heading && result.data.rows.length > 0 ? <h2 className="text-[18px] font-bold text-(--vp-ink)">{t(locale, report.pageTitleKey ?? report.titleKey)}</h2> : null}
          {report.splitBy && result.data.rows.length > 0 && result.data.columns.some((c) => c.key === report.splitBy) ? (
            [...new Set(result.data.rows.map((r) => String(r[report.splitBy!] ?? "")))].map((v) => (
              <section key={v} data-testid={`split-${v}`}>
                <h2 className="mb-1 text-lg font-semibold">{v}</h2>
                <ReportTable result={{ ...result.data, rows: result.data.rows.filter((r) => String(r[report.splitBy!] ?? "") === v), totals: null, total_rows: result.data.rows.filter((r) => String(r[report.splitBy!] ?? "") === v).length }} locale={locale} pii={pii} />
              </section>
            ))
          ) : (
            <ReportTable
              result={isVendorPage(report) ? { ...result.data, totals: null } : result.data}
              locale={locale}
              pii={pii}
              noData={report.empty === "table" || (Boolean(report.pager) && !report.emptyBox)}
              emptyText={report.empty === "text" ? tv(locale, "rv.data_not_found") : undefined}
              slug={report.slug}
              extras={tableExtras}
              drill={report.drill ? { column: report.drill.column, idColumn: report.drill.idColumn, href: (id) => `/reports/${report.drill!.to}?run=1&${report.drill!.param}=${encodeURIComponent(id)}${query.period.from ? `&from=${query.period.from}&to=${query.period.to ?? query.period.from}` : ""}` } : undefined}
            />
          )}
          {result.data.total_rows === 0 && !report.empty && (!report.pager || report.emptyBox) ? <NoDataAlert /> : null}
          {report.size && result.data.total_rows <= report.size ? null : <ReportPager locale={locale} mode={report.pager ?? "items"} page={page} size={size} total={result.data.total_rows} href={(p) => qs({ page: String(p) })} hidden={hiddenParams(["page", "size"])} />}
          {/* The current portal prints no date line under its tables: there it stays for screen readers. */}
          <div className={report.cards || vendorColumns(report.slug, []) ? "sr-only" : undefined}><TileMeta locale={locale} businessDate={query.period.date ?? query.period.to ?? today} asOf={result.data.as_of} today={today} /></div>
        </div>
      )}
    </div>
  );
}
