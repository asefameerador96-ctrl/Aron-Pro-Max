import Link from "next/link";
import { notFound } from "next/navigation";
import { EditRetailerForm, type RetailerFacts } from "@/components/reports/edit-retailer-form";
import { hasRole, OUTLET_REQUEST_RAISE_ROLES } from "@/lib/auth/roles";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { businessDate, problemMessage, t } from "@/lib/i18n";
import { runReportJson } from "@/lib/reports/server";

const str = (v: unknown): string => (v === null || v === undefined ? "" : String(v));

/**
 * Edit Retailer (the pencil of Browse Retailer): the outlet is read through the same `browse-retailer` report as the list (scope and the personal-data
 * reveal are the report engine's), and a change is proposed through the existing outlet-change service (audit and approval rules). Only the roles that
 * may raise an outlet change (TSO, DMO) get the form open; every other role sees it read-only.
 */
export default async function EditRetailerPage({ params, searchParams }: { params: Promise<{ id: string }>; searchParams: Promise<Record<string, string | string[] | undefined>> }) {
  const [{ id }, sp, locale, session] = await Promise.all([params, searchParams, getLocale(), requireSession()]);
  const code = (Array.isArray(sp.code) ? sp.code[0] : sp.code) ?? "";
  if (!/^[1-9][0-9]{0,17}$/.test(id) || !/^[A-Za-z0-9_.-]{1,32}$/.test(code)) notFound();
  const today = businessDate();
  const [result] = await Promise.all([
    runReportJson(session.at, "browse-retailer", {
      period: { date: today },
      date_grouping: "total",
      active_status: "all",
      field_force_type: "all",
      submit_status: "all",
      std_memo_type: "std_memo", classification: "total", report_type: "detail",
      report_by: "date",
      request_type: "all",
      request_status: "all",
      qc_source: "all",
      gift_status: "all",
      outlet_code: code,
      output: { format: "json", page: 1, page_size: 10 },
    }),
  ]);
  if (!result.ok) {
    return (
      <p role="alert" className="rounded bg-red-50 p-3 text-red-900" data-testid="report-error">
        {problemMessage(locale, result.problem.code)}
      </p>
    );
  }
  const row = result.data.rows.find((r) => String(r.action) === id);
  if (!row) {
    return (
      <p role="alert" className="rounded bg-red-50 p-3 text-red-900" data-testid="edit-not-found">
        {t(locale, "natrep.edit.not_found")}
      </p>
    );
  }
  const facts: RetailerFacts = {
    id: Number(id),
    code: str(row.outlet_code),
    name: str(row.outlet_name),
    owner: str(row.owner_name),
    contact: str(row.contact_number),
    nid: str(row.nid),
    address: str(row.address),
    lat: str(row.latitude),
    lng: str(row.longitude),
    tin: str(row.tin),
    tradeLicense: str(row.trade_license),
    wing: str(row.wing),
    division: str(row.division),
    territory: str(row.territory),
    zone: str(row.zone_name),
    routeCode: str(row.route_code),
    route: str(row.route),
  };
  const canEdit = hasRole(session.user.role, OUTLET_REQUEST_RAISE_ROLES);
  return (
    <div className="space-y-4" data-testid="edit-retailer">
      <div className="flex items-baseline justify-between gap-2">
        <h1 className="text-2xl font-bold">{t(locale, "natrep.edit.title")}</h1>
        <Link href="/reports/browse-retailer" className="text-sm underline">
          {t(locale, "natrep.browse_retailer")}
        </Link>
      </div>
      {canEdit ? null : (
        <p className="rounded border border-slate-200 bg-white p-3 text-sm text-slate-700" data-testid="edit-read-only">
          {t(locale, "natrep.edit.read_only")}
        </p>
      )}
      <EditRetailerForm facts={facts} canEdit={canEdit} />
    </div>
  );
}
