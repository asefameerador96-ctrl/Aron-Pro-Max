import type { ScopeSummary } from "@/contract/types";
import { t, type Locale } from "@/lib/i18n";
import type { WebReport } from "@/lib/reports/catalog";
import { asthaPeriod, PAGE_SIZES } from "@/lib/reports/query";
import { AsthaFilter } from "./astha-filter";
import type { GeoOption } from "@/lib/reports/server";
import { ReportGeoFilter } from "./scope-filter";

type Params = Record<string, string | string[] | undefined>;
const val = (p: Params, k: string): string => {
  const v = p[k];
  return (Array.isArray(v) ? v[0] : v) ?? "";
};
const input = "rounded border border-slate-300 bg-white px-2 py-1 text-sm";

/** The filter bar of a report page: a plain GET form, so a filtered report is a shareable link and works without client JS. */
export async function ReportFilters({ report, locale, params, token, scope, categories, skus, amos = [], subChannels = [], today, campaigns = [], promotions = [] }: { report: WebReport; locale: Locale; params: Params; token: string; scope: ScopeSummary | null; categories: GeoOption[]; skus: GeoOption[]; subChannels?: GeoOption[]; amos?: GeoOption[]; today: string; campaigns?: GeoOption[]; promotions?: GeoOption[] }) {
  const has = (f: string) => report.filters.includes(f as never);
  const picked = (k: string) => new Set((Array.isArray(params[k]) ? (params[k] as string[]) : String(params[k] ?? "").split(",")).filter(Boolean));
  return (
    <form method="get" className="space-y-3 rounded-lg border border-slate-200 bg-white p-3 shadow-sm" data-testid="report-filters">
      <input type="hidden" name="run" value="1" />
      <div className="flex flex-wrap items-end gap-3">
        {has("period") && report.singleDate ? (
          <label className="text-sm">
            <span className="block text-xs text-slate-500">{t(locale, "filter.date")}</span>
            <input type="date" name="date" defaultValue={val(params, "date") || today} className={input} />
          </label>
        ) : null}
        {has("period") && !report.singleDate ? (
          <>
            <label className="text-sm">
              <span className="block text-xs text-slate-500">{t(locale, "filter.from")}</span>
              <input type="date" name="from" defaultValue={val(params, "from") || today} className={input} />
            </label>
            <label className="text-sm">
              <span className="block text-xs text-slate-500">{t(locale, "filter.to")}</span>
              <input type="date" name="to" defaultValue={val(params, "to") || val(params, "from") || today} className={input} />
            </label>
          </>
        ) : null}
        {has("date_grouping") ? (
          <label className="text-sm">
            <span className="block text-xs text-slate-500">{t(locale, report.discount ? "natrep.filter.date_grouping" : "filter.grouping")}</span>
            <select name="group" defaultValue={val(params, "group") || report.grouping || "total"} className={input}>
              {(report.discount ? (["day", "total"] as const) : (["total", "day", "week", "month"] as const)).map((g) => (
                <option key={g} value={g}>
                  {report.discount ? t(locale, g === "day" ? "natrep.filter.by_date" : "natrep.filter.total") : t(locale, `filter.grouping.${g}`)}
                </option>
              ))}
            </select>
          </label>
        ) : null}
        {has("location") ? (
          <label className="text-sm">
            <span className="block text-xs text-slate-500">{t(locale, report.discount ? "natrep.filter.location_type" : report.locationDefault ? "natrep.filter.location_plain" : "filter.location")}</span>
            <select name="location" defaultValue={val(params, "location") || report.locationDefault || ""} className={input} data-testid="filter-location">
              {report.locationDefault ? null : <option value="">{t(locale, "common.all")}</option>}
              {(report.locations ?? (["wing", "division", "territory", "zone", "route", "outlet", "user"] as const)).map((l) => (
                <option key={l} value={l}>
                  {t(locale, `filter.location.${l}`)}
                </option>
              ))}
            </select>
          </label>
        ) : null}
        {has("category") ? (
          <label className="text-sm">
            <span className="block text-xs text-slate-500">{t(locale, "filter.category")}</span>
            <select name="category" defaultValue={val(params, "category") || (report.discount ? String(categories.find((c) => /cigarette/i.test(c.label))?.id ?? categories[0]?.id ?? "") : "")} className={input} data-testid="filter-category">
              {report.discount ? null : <option value="">{t(locale, "common.all")}</option>}
              {categories.map((c) => (
                <option key={c.id} value={c.id}>
                  {c.label}
                </option>
              ))}
            </select>
          </label>
        ) : null}
        {has("product_type") ? (
          <label className="text-sm">
            <span className="block text-xs text-slate-500">{t(locale, "filter.product_type")}</span>
            <select name="product_type" defaultValue={val(params, "product_type")} className={input}>
              <option value="">{t(locale, "common.all")}</option>
              {(["category", "segment", "brand", "variant", "sku"] as const).map((l) => (
                <option key={l} value={l}>
                  {t(locale, `filter.product_type.${l}`)}
                </option>
              ))}
            </select>
          </label>
        ) : null}
        {has("active_status") ? (
          <label className="text-sm">
            <span className="block text-xs text-slate-500">{t(locale, "filter.status")}</span>
            <select name="status" defaultValue={val(params, "status")} className={input}>
              <option value="">{t(locale, "common.all")}</option>
              <option value="active">{t(locale, "entity.status.active")}</option>
              <option value="inactive">{t(locale, "entity.status.inactive")}</option>
            </select>
          </label>
        ) : null}
        {has("field_force_type") ? (
          <label className="text-sm">
            <span className="block text-xs text-slate-500">{t(locale, "filter.ff")}</span>
            <select name="ff" defaultValue={val(params, "ff")} className={input}>
              <option value="">{t(locale, "common.all")}</option>
              <option value="sr">{t(locale, "filter.ff.sr")}</option>
              <option value="amo">{t(locale, "filter.ff.amo")}</option>
            </select>
          </label>
        ) : null}
        {has("report_type") ? (
          <label className="text-sm">
            <span className="block text-xs text-slate-500">{t(locale, "filter.report_type")}</span>
            <select name="rtype" defaultValue={val(params, "rtype") || "detail"} className={input} data-testid="filter-report-type">
              <option value="detail">{t(locale, "filter.report_type.detail")}</option>
              <option value="summary">{t(locale, "filter.report_type.summary")}</option>
            </select>
          </label>
        ) : null}
        {has("report_by") ? (
          <label className="text-sm">
            <span className="block text-xs text-slate-500">{t(locale, "filter.report_by")}</span>
            <select name="by" defaultValue={val(params, "by") || "date"} className={input} data-testid="filter-report-by">
              <option value="date">{t(locale, "filter.report_by.date")}</option>
              <option value="month">{t(locale, "filter.report_by.month")}</option>
            </select>
          </label>
        ) : null}
        {has("user_id") ? (
          <label className="text-sm">
            <span className="block text-xs text-slate-500">{t(locale, "filter.amo")}</span>
            <select name="amo" defaultValue={val(params, "amo")} className={input} data-testid="filter-amo">
              <option value="">{t(locale, "common.all")}</option>
              {amos.map((a) => (
                <option key={a.id} value={a.id}>
                  {a.label}
                </option>
              ))}
            </select>
          </label>
        ) : null}
        {has("submit_status") ? (
          <label className="text-sm">
            <span className="block text-xs text-slate-500">{t(locale, "filter.submit_status")}</span>
            <select name="submit" defaultValue={val(params, "submit")} className={input} data-testid="filter-submit-status">
              <option value="">{t(locale, "common.all")}</option>
              <option value="done">{t(locale, "filter.submit_status.done")}</option>
              <option value="not_done">{t(locale, "filter.submit_status.not_done")}</option>
            </select>
          </label>
        ) : null}
        {has("request_type") ? (
          <label className="text-sm">
            <span className="block text-xs text-slate-500">{t(locale, "filter.request_type")}</span>
            <select name="reqtype" defaultValue={val(params, "reqtype")} className={input} data-testid="filter-request-type">
              <option value="">{t(locale, "common.all")}</option>
              <option value="new">{t(locale, "filter.request_type.new")}</option>
              <option value="close">{t(locale, "filter.request_type.close")}</option>
              <option value="info">{t(locale, "filter.request_type.info")}</option>
            </select>
          </label>
        ) : null}
        {has("request_status") ? (
          <label className="text-sm">
            <span className="block text-xs text-slate-500">{t(locale, "filter.request_status")}</span>
            <select name="rstatus" defaultValue={val(params, "rstatus")} className={input} data-testid="filter-request-status">
              <option value="">{t(locale, "common.all")}</option>
              {(["pending", "verified", "approved", "rejected", "lapsed", "discarded"] as const).map((s) => (
                <option key={s} value={s}>{t(locale, `filter.request_status.${s}` as const)}</option>
              ))}
            </select>
          </label>
        ) : null}
        {has("qc_source") ? (
          <label className="text-sm">
            <span className="block text-xs text-slate-500">{t(locale, "filter.qc_source")}</span>
            <select name="qc" defaultValue={val(params, "qc")} className={input} data-testid="filter-qc-source">
              <option value="">{t(locale, "common.all")}</option>
              <option value="market">{t(locale, "filter.qc_source.market")}</option>
              <option value="warehouse">{t(locale, "filter.qc_source.warehouse")}</option>
            </select>
          </label>
        ) : null}
        {has("gift_status") ? (
          <label className="text-sm">
            <span className="block text-xs text-slate-500">{t(locale, "filter.gift_status")}</span>
            <select name="gift" defaultValue={val(params, "gift")} className={input} data-testid="filter-gift-status">
              <option value="">{t(locale, "common.all")}</option>
              <option value="yes">{t(locale, "filter.gift_status.yes")}</option>
              <option value="no">{t(locale, "filter.gift_status.no")}</option>
            </select>
          </label>
        ) : null}
        {has("promotion") ? (
          <label className="text-sm">
            <span className="block text-xs text-slate-500">{t(locale, "natrep.filter.promotion")}</span>
            <select name="promotion" defaultValue={val(params, "promotion") || String(promotions[0]?.id ?? "")} className={`${input} max-w-xs`} data-testid="filter-promotion">
              {promotions.map((p) => (
                <option key={p.id} value={p.id}>{p.label}</option>
              ))}
            </select>
          </label>
        ) : null}
        {has("programme") && report.campaign ? (
          <label className="text-sm">
            <span className="block text-xs text-slate-500">{t(locale, report.campaign.label)}</span>
            <select name="programme" defaultValue={val(params, "programme") || (report.campaign.none ? "" : String(campaigns[0]?.id ?? ""))} className={`${input} max-w-xs`} data-testid="filter-programme">
              {report.campaign.none ? <option value="">{t(locale, "natrep.filter.select")}</option> : null}
              {campaigns.map((p) => (
                <option key={p.id} value={p.id}>{p.label}</option>
              ))}
            </select>
          </label>
        ) : null}
        {report.astha
          ? (() => {
              const a = asthaPeriod(params);
              return <AsthaFilter year={a.year} quarter={a.quarter} months={a.months} type={val(params, "atype") || "all"} />;
            })()
          : null}
        {has("outlet_code") ? (
          <label className="text-sm">
            <span className="block text-xs text-slate-500">{t(locale, "filter.outlet_code")}</span>
            <input type="text" name="outlet_code" maxLength={32} defaultValue={val(params, "outlet_code")} className={`${input} w-32`} />
          </label>
        ) : null}
        {(["std", "memo"] as const).map((k) =>
          has(`${k}_criteria`) ? (
            <div key={k} className="text-sm">
              <span className="block text-xs text-slate-500">{t(locale, k === "std" ? "filter.std_criteria" : "filter.memo_criteria")}</span>
              <span className="flex gap-1">
                <select name={`${k}_op`} defaultValue={val(params, `${k}_op`) || ">="} className={input} aria-label={t(locale, "filter.operator")}>
                  {[">", ">=", "=", "<=", "<"].map((o) => (
                    <option key={o} value={o}>
                      {o}
                    </option>
                  ))}
                </select>
                <input type="number" step="any" name={`${k}_val`} defaultValue={val(params, `${k}_val`)} className={`${input} w-24`} />
              </span>
            </div>
          ) : null,
        )}
        {report.pager || report.excelOnly ? null : (
        <label className="text-sm">
          <span className="block text-xs text-slate-500">{t(locale, "filter.page_size")}</span>
          <select name="size" defaultValue={val(params, "size") || "50"} className={input}>
            {PAGE_SIZES.map((n) => (
              <option key={n} value={n}>
                {n}
              </option>
            ))}
          </select>
        </label>
        )}
      </div>
      {has("products") ? (
        <label className="block text-sm">
          <span className="block text-xs text-slate-500">{t(locale, "filter.products")}</span>
          <select name="products" multiple size={4} defaultValue={[...picked("products")]} className={`${input} w-full max-w-md`} data-testid="filter-products">
            {skus.map((s) => (
              <option key={s.id} value={s.id}>
                {s.label}
              </option>
            ))}
          </select>
        </label>
      ) : null}
      {has("sub_channels") && subChannels.length > 0 ? (
        <label className="block text-sm">
          <span className="block text-xs text-slate-500">{t(locale, "filter.sub_channels")}</span>
          <select name="sub_channels" multiple size={Math.min(4, subChannels.length)} defaultValue={[...picked("sub_channels")]} className={`${input} w-full max-w-md`} data-testid="filter-sub-channels">
            {subChannels.map((c) => (
              <option key={c.id} value={c.id}>
                {c.label}
              </option>
            ))}
          </select>
        </label>
      ) : null}
      {has("geo") ? <ReportGeoFilter token={token} scope={scope} locale={locale} params={params} /> : null}
      <div className="flex gap-2">
        {report.outletCount ? (
          <button type="submit" name="count" value="1" className="rounded bg-green-600 px-4 py-1.5 text-sm text-white" data-testid="outlet-count">
            {t(locale, "natrep.outlet_count")}
          </button>
        ) : null}
        {report.excelOnly ? null : (
          <button type="submit" className={`rounded px-4 py-1.5 text-sm text-white ${report.outletCount ? "bg-green-600 font-bold" : "bg-brand-700 font-semibold"}`} data-testid="get-data">
            {t(locale, "report.get_data")}
          </button>
        )}
        {report.excelOnly || report.outletCount ? (
          <button type="submit" name="format" value="xlsx" formAction={`/api/bff/reports/${report.slug}/export`} className="rounded bg-blue-600 px-4 py-1.5 text-sm font-bold text-white" data-testid="get-excel">
            {t(locale, "natrep.get_excel")}
          </button>
        ) : null}
      </div>
    </form>
  );
}
