import { apiGet, type SearchParams } from "@/components/admin/kit/page";
import { onApiFailure } from "@/components/admin/crud/pages";
import { KpiReportForm } from "@/components/admin/kpi-report-form";
import { Forbidden } from "@/components/forbidden";
import { ReportGeoFilter } from "@/components/reports/scope-filter";
import { KPI_PAYOUT_ROLES } from "@/lib/admin/kpi-plans";
import { canSee, loadGrants } from "@/lib/admin/modules";
import { hasRole } from "@/lib/auth/roles";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { tk } from "@/lib/i18n/messages-kpi-payout";

// KPI Report as on the current portal (D-PORTAL-PARITY-09): the geography lists, KPI Month List and Get Excel, and no table. The API computes
// nothing here: the workbook holds the stored results of the month, cut to the reach of the caller. The lines of one SR are on the KPI plan pages.
export default async function KpiPayoutPage({ searchParams }: { searchParams: Promise<SearchParams> }) {
  const [session, locale, sp] = await Promise.all([requireSession(), getLocale(), searchParams]);
  const role = session.user.role;
  if (!hasRole(role, KPI_PAYOUT_ROLES)) return <Forbidden locale={locale} />;
  const grants = await loadGrants(session.at, role);
  if (!canSee(grants, "reports")) return <Forbidden locale={locale} />;
  const months = await apiGet<{ items: { month: string; name: string }[] }>("/v1/dashboards/kpi-payout/months", session.at);
  if (!months.ok) return onApiFailure(months.status, months.problem, locale);
  return (
    <div className="space-y-4 md:-mx-2.5" data-testid="kpi-report">
      <h1 className="text-[18px] font-bold text-(--vp-ink) md:sr-only">{tk(locale, "kr.title")}</h1>
      <KpiReportForm months={months.data.items}>
        <ReportGeoFilter token={session.at} scope={session.scope} locale={locale} params={sp} route={false} />
      </KpiReportForm>
    </div>
  );
}
