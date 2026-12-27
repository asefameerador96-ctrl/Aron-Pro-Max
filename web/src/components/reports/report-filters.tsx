import { Icon } from "@/components/kit/icons";
import type { ScopeSummary } from "@/contract/types";
import { t, type Locale } from "@/lib/i18n";
import { isVendorPage, type WebReport } from "@/lib/reports/catalog";
import { asthaPeriod } from "@/lib/reports/query";
import { AsthaFilter } from "./astha-filter";
import type { GeoOption } from "@/lib/reports/server";
import { MonthField } from "./month-field";
import { DateRange } from "./date-range";
import { periodStart } from "@/lib/reports/query";
import { MultiField } from "./multi-field";
import { ProductGroup, type ProductGroupText } from "./product-group";
import { PRODUCT_LEVELS, type ProductLevel, type ProductOptions } from "@/lib/reports/product-options";
import { tv } from "@/lib/i18n/messages-reports-vendor";
import { ReportGeoFilter } from "./scope-filter";

type Params = Record<string, string | string[] | undefined>;
const val = (p: Params, k: string): string => {
  const v = p[k];
  return (Array.isArray(v) ? v[0] : v) ?? "";
};
const input = "vp-control";
const level = (v: string): ProductLevel => PRODUCT_LEVELS.find((l) => l === v) ?? "category";
const groupText = (locale: Locale): ProductGroupText => ({
  category: tv(locale, "rv.category"),
  productType: tv(locale, "rv.product_type"),
  levels: { category: tv(locale, "rv.product_type.category"), segment: tv(locale, "rv.product_type.segment"), brand: tv(locale, "rv.product_type.brand"), variant: tv(locale, "rv.product_type.variant"), sku: tv(locale, "rv.product_type.sku") },
  activeStatus: tv(locale, "rv.active_status"),
  all: tv(locale, "rv.active_status.all"),
  active: tv(locale, "rv.active_status.active"),
  products: tv(locale, "rv.products"),
});

/** The filter bar of a report page: a plain GET form, so a filtered report is a shareable link and works without client JS. */
export async function ReportFilters({ report, locale, params, token, scope, categories, skus, amos = [], subChannels = [], today, campaigns = [], promotions = [], productGroup }:  { report: WebReport; locale: Locale; params: Params; token: string; scope: ScopeSummary | null; categories: GeoOption[]; skus: GeoOption[]; subChannels?: GeoOption[]; amos?: GeoOption[]; today: string; campaigns?: GeoOption[]; promotions?: GeoOption[]; productGroup?: ProductOptions }) {
  const has = (f: string) => report.filters.includes(f as never);
  const picked = (k: string) => new Set((Array.isArray(params[k]) ? (params[k] as string[]) : String(params[k] ?? "").split(",")).filter(Boolean));
  const excelButtonOnly = report.buttons === "excel" || report.buttons === "download";
  // CPR & BSR has Location after the products; every other page before the date grouping.
  const locationLast = report.discount || (report.filters.indexOf("location") > report.filters.indexOf("products") && has("products"));
  const location = has("location") ? (
          <label className="vp-item">
            <span className="vp-label">{report.brandChoice ? tv(locale, "rv.location_level") : t(locale, report.discount ? "natrep.filter.location_type" : report.locationDefault ? "natrep.filter.location_plain" : "filter.location")}</span>
            <select name="location" defaultValue={val(params, "location") || report.locationDefault || ""} className={input} data-testid="filter-location">
              {report.locationDefault ? null : <option value="">{t(locale, "common.all")}</option>}
              {(report.locations ?? (["wing", "division", "territory", "zone", "route", "outlet", "user"] as const)).map((l) => (
                <option key={l} value={l}>
                  {l === "house" && has("std_memo_type") ? tv(locale, "rv.location.house") : t(locale, `filter.location.${l}`)}
                </option>
              ))}
            </select>
          </label>
        ) : null;
  const grouping = has("date_grouping") ? (
          <label className="vp-item">
            <span className="vp-label">{t(locale, report.discount || isVendorPage(report) ? "natrep.filter.date_grouping" : "filter.grouping")}</span>
            <select name="group" defaultValue={val(params, "group") || report.grouping || "total"} className={input}>
              {(report.discount ? (["day", "total"] as const) : has("std_memo_type") ? (["total", "day", "week", "month", "year"] as const) : (["total", "day", "week", "month"] as const)).map((g) => (
                <option key={g} value={g}>
                  {report.discount ? t(locale, g === "day" ? "natrep.filter.by_date" : "natrep.filter.total") : has("std_memo_type") ? tv(locale, `rv.group.${g}`) : t(locale, `filter.grouping.${g as Exclude<typeof g, "year">}`)}
                </option>
              ))}
            </select>
          </label>
        ) : null;
  const requestCategory = has("request_type") ? (
          <label className="vp-item">
            <span className="vp-label">{tv(locale, report.slug === "outlet-approval" ? "rv.outlet_type" : "rv.report_category")}</span>
            <select required name="reqtype" defaultValue={val(params, "reqtype")} className={input} data-testid="filter-request-type">
              <option value="">{tv(locale, report.slug === "outlet-approval" ? "rv.select_outlet_type" : "rv.select_category")}</option>
              <option value="new">{t(locale, "filter.request_type.new")}</option>
              <option value="close">{t(locale, "filter.request_type.close")}</option>
              <option value="info">{t(locale, "filter.request_type.info")}</option>
            </select>
          </label>
        ) : null;
  const outletCode = has("outlet_code") && report.slug !== "task-planner" ? (
          <label className="vp-item">
            <span className="vp-label">{report.outletGroup ? tv(locale, "rv.outlet_code") : t(locale, "filter.outlet_code")}</span>
            <input type="text" name="outlet_code" maxLength={32} defaultValue={val(params, "outlet_code")} className={input} placeholder={report.outletGroup ? tv(locale, "rv.enter_outlet_code") : undefined} />
          </label>
        ) : null;
  const subs = has("sub_channels") && subChannels.length > 0 ? <MultiField name="sub_channels" testId="filter-sub-channels" label={report.outletGroup ? tv(locale, "rv.sub_channel") : t(locale, "filter.sub_channels")} options={subChannels} initial={[...picked("sub_channels")]} /> : null;
  return (
    <form method="get" className={report.boxOnly ? "vp-filter vp-filter-box" : report.brandChoice ? "vp-filter vp-filter-line" : report.outletGroup ? "vp-filter vp-filter-five" : report.astha || ["campaign-gift-redemption", "outlet-approval", "outlet-requests"].includes(report.slug) ? "vp-filter vp-filter-wide" : report.outletCount ? "vp-filter vp-filter-inset" : report.slug === "free-sample" ? "vp-filter vp-filter-sample" : "vp-filter"} data-testid="report-filters">
      {/* A page without Get Data comes back from its export with the filters kept and no table (`xl`); its one file is the whole workbook when it has one. */}
      <input type="hidden" name={excelButtonOnly ? "xl" : "run"} value="1" />
      {excelButtonOnly && report.workbook ? <input type="hidden" name="book" value="1" /> : null}
      <div className="vp-fields">
        {has("geo") ? <ReportGeoFilter token={token} scope={scope} locale={locale} params={params} route={!isVendorPage(report)} /> : null}
        {requestCategory}
        {has("period") && !report.brandChoice && !report.outletGroup ? (
          report.monthPicker ? (
            <MonthField value={val(params, "month")} max={today.slice(0, 7)} required label={tv(locale, "rv.select_month")} placeholder={tv(locale, "rv.select_month")} testId="filter-month" />
          ) : report.singleDate ? <DateRange single label={tv(locale, report.boxOnly ? "rv.date" : "rv.choose_date")} from={val(params, "date") || today} /> : report.slug === "outlet-requests" ? <DateRange required label={tv(locale, "rv.date_range")} from={val(params, "from")} to={val(params, "to")} />
            : <DateRange label={report.slug === "free-sample" ? tv(locale, "rv.date_range") : undefined} from={val(params, "from") || today} to={val(params, "to") || val(params, "from") || today} />
        ) : null}
        {locationLast ? null : location}
        {report.discount ? null : grouping}
        {productGroup ? (
          <ProductGroup options={productGroup} text={report.outletGroup ? { ...groupText(locale), category: tv(locale, "rv.select_category") } : groupText(locale)} initial={{ category: val(params, "category").split(",").filter(Boolean), level: level(val(params, "product_type")), active: val(params, "status") === "active", products: [...picked("products")] }}
            outletStatus={report.outletGroup ? { value: val(params, "status"), options: [["", tv(locale, "rv.active_status.all")], ["active", t(locale, "entity.status.active")], ["inactive", t(locale, "entity.status.inactive")]] } : undefined} />
        ) : (
          <>
            {has("category") ? (
              <label className="vp-item">
                <span className="vp-label">{t(locale, "filter.category")}</span>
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
              <label className="vp-item">
                <span className="vp-label">{t(locale, "filter.product_type")}</span>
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
              <label className="vp-item">
                <span className="vp-label">{t(locale, "filter.status")}</span>
                <select name="status" defaultValue={val(params, "status")} className={input}>
                  <option value="">{t(locale, "common.all")}</option>
                  <option value="active">{t(locale, "entity.status.active")}</option>
                  <option value="inactive">{t(locale, "entity.status.inactive")}</option>
                </select>
              </label>
            ) : null}
          </>
        )}
        {report.brandChoice ? <MultiField name="products" testId="filter-brand" label={tv(locale, "rv.product_type.brand")} options={skus} initial={[...picked("products")]} fallback="0" /> : null}
        {locationLast && !report.discount ? location : null}
        {report.brandChoice ? <DateRange label={tv(locale, "rv.date")} from={val(params, "from") || periodStart(report, today)} to={val(params, "to") || val(params, "from") || today} /> : null}
        {report.outletGroup ? (
          <>
            {subs}
            {has("std_memo_type") ? <MultiField name="smtype" testId="filter-std-memo-type" label={tv(locale, "rv.std_memo_type")} options={[{ id: 1, label: tv(locale, "rv.std_memo_type.std") }, { id: 2, label: tv(locale, "rv.std_memo_type.memo") }]} initial={[...picked("smtype")].map((x) => (x === "std" ? "1" : x === "memo" ? "2" : x)).filter((x) => x === "1" || x === "2")} /> : null}
            <DateRange from={val(params, "from") || today} to={val(params, "to") || val(params, "from") || today} />
          </>
        ) : has("std_memo_type") ? (
          <>
          {report.classification ? (
            <label className="vp-item">
              <span className="vp-label">{tv(locale, "rv.classification")}</span>
              <select name="cls" defaultValue={val(params, "cls") || "total"} className={input} data-testid="filter-classification">
                {(["channel", "sub_channel", "total"] as const).map((x) => (
                  <option key={x} value={x}>
                    {tv(locale, `rv.classification.${x}`)}
                  </option>
                ))}
              </select>
            </label>
          ) : null}
          <label className="vp-item">
            <span className="vp-label">{tv(locale, "rv.std_memo_type")}</span>
            <select name="smtype" defaultValue={val(params, "smtype") || "std_memo"} className={input} data-testid="filter-std-memo-type">
              {(["std_memo", "std", "memo"] as const).map((x) => (
                <option key={x} value={x}>
                  {tv(locale, `rv.std_memo_type.${x}`)}
                </option>
              ))}
            </select>
          </label>
          </>
        ) : null}
        {has("field_force_type") ? (
          <label className="vp-item">
            <span className="vp-label">{t(locale, "filter.ff")}</span>
            <select name="ff" defaultValue={val(params, "ff")} className={input}>
              <option value="">{t(locale, "common.all")}</option>
              <option value="sr">{t(locale, "filter.ff.sr")}</option>
              <option value="amo">{t(locale, "filter.ff.amo")}</option>
            </select>
          </label>
        ) : null}
        {has("report_type") ? (
          <label className="vp-item">
            <span className="vp-label">{t(locale, "filter.report_type")}</span>
            <select name="rtype" defaultValue={val(params, "rtype") || "detail"} className={input} data-testid="filter-report-type">
              <option value="detail">{t(locale, "filter.report_type.detail")}</option>
              <option value="summary">{t(locale, "filter.report_type.summary")}</option>
            </select>
          </label>
        ) : null}
        {has("report_by") ? (
          <label className="vp-item">
            <span className="vp-label">{t(locale, "filter.report_by")}</span>
            <select name="by" defaultValue={val(params, "by") || "date"} className={input} data-testid="filter-report-by">
              <option value="date">{t(locale, "filter.report_by.date")}</option>
              <option value="month">{t(locale, "filter.report_by.month")}</option>
            </select>
          </label>
        ) : null}
        {has("user_id") ? (
          <label className="vp-item">
            <span className="vp-label">{t(locale, "filter.amo")}</span>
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
          <label className="vp-item">
            <span className="vp-label">{t(locale, "filter.submit_status")}</span>
            <select name="submit" defaultValue={val(params, "submit")} className={input} data-testid="filter-submit-status">
              <option value="">{report.slug === "final-submit-zone-log" ? tv(locale, "rv.select_status") : t(locale, "common.all")}</option>
              <option value="done">{t(locale, "filter.submit_status.done")}</option>
              <option value="not_done">{t(locale, "filter.submit_status.not_done")}</option>
            </select>
          </label>
        ) : null}
        {has("request_status") ? (
          <label className="vp-item">
            <span className="vp-label">{t(locale, "filter.request_status")}</span>
            <select name="rstatus" defaultValue={val(params, "rstatus")} className={input} data-testid="filter-request-status">
              <option value="">{t(locale, "common.all")}</option>
              {(["pending", "verified", "approved", "rejected", "lapsed", "discarded"] as const).map((s) => (
                <option key={s} value={s}>{t(locale, `filter.request_status.${s}` as const)}</option>
              ))}
            </select>
          </label>
        ) : null}
        {has("qc_source") ? (
          <label className="vp-item">
            <span className="vp-label">{t(locale, "filter.qc_source")}</span>
            <select name="qc" defaultValue={val(params, "qc")} className={input} data-testid="filter-qc-source">
              <option value="">{t(locale, "common.all")}</option>
              <option value="market">{t(locale, "filter.qc_source.market")}</option>
              <option value="warehouse">{t(locale, "filter.qc_source.warehouse")}</option>
            </select>
          </label>
        ) : null}
        {has("gift_status") ? (
          <label className="vp-item">
            <span className="vp-label">{t(locale, "filter.gift_status")}</span>
            <select name="gift" defaultValue={val(params, "gift") || "yes"} className={input} data-testid="filter-gift-status">
              <option value="yes">{t(locale, "filter.gift_status.yes")}</option>
              <option value="no">{t(locale, "filter.gift_status.no")}</option>
            </select>
          </label>
        ) : null}
        {has("promotion") ? (
          <label className="vp-item vp-item-campaign">
            <span className="vp-label">{t(locale, "natrep.filter.promotion")}</span>
            <select name="promotion" defaultValue={val(params, "promotion") || String(promotions[0]?.id ?? "")} className={input} data-testid="filter-promotion">
              {promotions.map((p) => (
                <option key={p.id} value={p.id}>{p.label}</option>
              ))}
            </select>
          </label>
        ) : null}
        {report.discount ? <>{location}{grouping}</> : null}
        {has("programme") && report.campaign ? (
          <label className="vp-item vp-item-campaign">
            <span className="vp-label">{t(locale, report.campaign.label)}</span>
            <select name="programme" defaultValue={val(params, "programme") || (report.campaign.none ? "" : String(campaigns[0]?.id ?? ""))} className={input} data-testid="filter-programme">
              {report.campaign.none ? <option value="">{report.slug === "campaign-gift-redemption" ? tv(locale, "rv.select_campaign") : t(locale, "natrep.filter.select")}</option> : null}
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
        {report.outletGroup ? null : outletCode}
        {(["std", "memo"] as const).map((k) =>
          has(`${k}_criteria`) ? (
            <div key={k} className="vp-item vp-item-criteria">
              <span className="vp-label">{report.outletGroup ? tv(locale, `rv.${k}_criteria`) : t(locale, k === "std" ? "filter.std_criteria" : "filter.memo_criteria")}</span>
              <span className="flex gap-1">
                <select name={`${k}_op`} defaultValue={val(params, `${k}_op`) || (report.outletGroup ? ">" : ">=")} className={input} aria-label={t(locale, "filter.operator")}>
                  {[">", ">=", "=", "<=", "<"].map((o) => (
                    <option key={o} value={o}>
                      {o}
                    </option>
                  ))}
                </select>
                <input type="number" step="any" name={`${k}_val`} defaultValue={val(params, `${k}_val`) || (report.outletGroup ? "0" : "")} className={input} />
              </span>
            </div>
          ) : null,
        )}
        {has("products") && !productGroup && !report.brandChoice ? <MultiField name="products" testId="filter-products" label={t(locale, "filter.products")} options={skus} initial={[...picked("products")]} /> : null}
        {report.outletGroup ? outletCode : subs}
      </div>
      <div className="vp-actions">
        {report.outletCount ? (
          <button type="submit" name="count" value="1" className="vp-btn vp-btn-count" data-testid="outlet-count">
            {t(locale, "natrep.outlet_count")}
          </button>
        ) : null}
        {report.excelOnly || excelButtonOnly ? null : (
          <button type="submit" className="vp-btn vp-btn-data" data-shade={report.shades?.data} data-testid="get-data">
            {t(locale, "report.get_data")}
          </button>
        )}
        {report.excel !== false && report.buttons !== "data" ? (
          <button type="submit" name="format" value="xlsx" formAction={`/api/bff/reports/${report.slug}/export`} className={`vp-btn ${report.buttons === "download" ? "vp-btn-data" : "vp-btn-excel"}`} data-shade={report.shades?.excel} data-testid="get-excel">
            {report.buttons === "download" ? <Icon name="download" size={14} /> : null}
            {t(locale, report.buttons === "download" ? "pf.rep.download_report" : "natrep.get_excel")}
          </button>
        ) : null}
      </div>
    </form>
  );
}
