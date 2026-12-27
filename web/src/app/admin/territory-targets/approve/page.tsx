import { onApiFailure } from "@/components/admin/crud/pages";
import { apiGet, one, type SearchParams } from "@/components/admin/kit/page";
import { Forbidden } from "@/components/forbidden";
import { TargetApprovals } from "@/components/target-set/approvals";
import { PanelFilter } from "@/components/target-set/panel-filter";
import { canSee, loadGrants } from "@/lib/admin/modules";
import { monthOr, pickedRows, TARGET_APPROVE_ROLES, type AllocationList } from "@/lib/admin/territory-targets";
import { requireSession } from "@/lib/auth/require";
import { hasRole } from "@/lib/auth/roles";
import { getLocale } from "@/lib/auth/service";
import { businessDate, t } from "@/lib/i18n";

// Target > Target Approve List (docs/reports/14-territory-target.md): the uploaded targets of the month in the caller's reach.
export default async function TargetApproveListPage({ searchParams }: { searchParams: Promise<SearchParams> }) {
  const [session, locale, sp] = await Promise.all([requireSession(), getLocale(), searchParams]);
  const role = session.user.role;
  if (!hasRole(role, TARGET_APPROVE_ROLES)) return <Forbidden locale={locale} />;
  const grants = await loadGrants(session.at, role);
  if (!canSee(grants, "targets")) return <Forbidden locale={locale} />;
  const month = monthOr(one(sp.month, 7), businessDate().slice(0, 7));
  const list = await apiGet<AllocationList>("/v1/admin/territory-target-sets", session.at, { month });
  if (!list.ok) return onApiFailure(list.status, list.problem, locale);
  const geo = { wing: one(sp.wing, 4000), division: one(sp.division, 4000), territory: one(sp.territory, 8000) };
  const rows = pickedRows(list.data.items, geo).filter((r) => r.set_id !== null);
  return (
    <div className="vp-card space-y-4" data-testid="target-approval-panel">
      <h1 className="text-[18px] font-bold text-(--vp-ink) md:sr-only">{t(locale, "pf.title.target_approve")}</h1>
      <PanelFilter rows={list.data.items} geo={geo} month={month} locale={locale} />
      <TargetApprovals rows={rows} role={role} month={month} />
    </div>
  );
}
