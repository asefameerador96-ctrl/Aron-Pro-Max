import { notFound } from "next/navigation";
import { EditRetailerForm, type RetailerFacts } from "@/components/reports/edit-retailer-form";
import { hasRole, OUTLET_REQUEST_RAISE_ROLES } from "@/lib/auth/roles";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { businessDate, problemMessage, t } from "@/lib/i18n";
import type { GeoTree } from "@/lib/reports/geo-cascade";
import { geoTree, runReportJson } from "@/lib/reports/server";

/** The house that serves the zone, from the caller's own geography lists; empty when the zone names none. */
function houseOf(tree: GeoTree | null, territory: string, zone: string): string {
  const inTerritory = new Set(tree?.territory.filter((x) => x.name === territory).map((x) => x.id));
  const houses = new Set(tree?.zone.filter((z) => z.name === zone && z.parent !== null && inTerritory.has(z.parent)).map((z) => z.house));
  return houses.size === 1 ? (tree?.house.find((h) => houses.has(h.id))?.name ?? "") : "";
}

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
  const [result, geo] = await Promise.all([
    runReportJson(session.at, "browse-retailer", {
      period: { date: today },
      date_grouping: "total",
      active_status: "all",
      field_force_type: "all",
      submit_status: "all",
      std_memo_type: "std_memo",
      classification: "total",
      report_type: "detail",
      report_by: "date",
      request_type: "all",
      request_status: "all",
      qc_source: "all",
      gift_status: "all",
      outlet_code: code,
      output: { format: "json", page: 1, page_size: 10 },
    }),
    geoTree(session.at),
  ]);
  if (!result.ok) {
    return (
      <p role="alert" className="text-danger" data-testid="report-error">
        {problemMessage(locale, result.problem.code)}
      </p>
    );
  }
  const row = result.data.rows.find((r) => String(r.action) === id);
  if (!row) {
    return (
      <p role="alert" className="text-danger" data-testid="edit-not-found">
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
    house: houseOf(geo.ok ? geo.data : null, str(row.territory), str(row.zone_name)),
    zone: str(row.zone_name),
    routeCode: str(row.route_code),
    route: str(row.route),
  };
  const canEdit = hasRole(session.user.role, OUTLET_REQUEST_RAISE_ROLES);
  return (
    <div className="er-card md:-mx-2.5" data-testid="edit-retailer">
      <h1 className="mb-4 text-[18px] font-bold text-(--vp-ink) md:sr-only">{t(locale, "natrep.edit.title")}</h1>
      {canEdit ? null : (
        <p className="mb-4 text-[13px] text-secondary" data-testid="edit-read-only">
          {t(locale, "natrep.edit.read_only")}
        </p>
      )}
      <EditRetailerForm facts={facts} canEdit={canEdit} />
    </div>
  );
}
