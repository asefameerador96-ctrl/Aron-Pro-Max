import { onApiFailure } from "@/components/admin/crud/pages";
import { apiGet } from "@/components/admin/kit/page";
import { Forbidden } from "@/components/forbidden";
import { AllocationDownload } from "@/components/target-set/report-download";
import { canSee, loadGrants } from "@/lib/admin/modules";
import { geoOf, TERRITORY_TARGET_ROLES, type AllocationList } from "@/lib/admin/territory-targets";
import { requireSession } from "@/lib/auth/require";
import { hasRole } from "@/lib/auth/roles";
import { getLocale } from "@/lib/auth/service";
import { t } from "@/lib/i18n";

// Target > Target Allocation Report: an Excel download only, as on the current portal. The month's list gives the territories in reach and the default range.
export default async function TargetAllocationReportPage() {
  const [session, locale] = await Promise.all([requireSession(), getLocale()]);
  const role = session.user.role;
  if (!hasRole(role, TERRITORY_TARGET_ROLES)) return <Forbidden locale={locale} />;
  const grants = await loadGrants(session.at, role);
  if (!canSee(grants, "targets")) return <Forbidden locale={locale} />;
  const list = await apiGet<AllocationList>("/v1/admin/territory-target-sets", session.at);
  if (!list.ok) return onApiFailure(list.status, list.problem, locale);
  const rows = list.data.items.map(({ wing, division, territory }) => ({ wing, division, territory }));
  return (
    <div className="space-y-4" data-testid="target-report">
      <h1 className="text-[18px] font-bold text-(--vp-ink) md:sr-only">{t(locale, "pf.title.target_report")}</h1>
      <AllocationDownload rows={rows} tree={geoOf(rows)} from={list.data.start_date} to={list.data.end_date} />
      <div className="vp-card" aria-hidden="true" />
    </div>
  );
}
