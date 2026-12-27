import { onApiFailure } from "@/components/admin/crud/pages";
import { apiGet, one, type SearchParams } from "@/components/admin/kit/page";
import { Forbidden } from "@/components/forbidden";
import { ReportPager } from "@/components/reports/report-pager";
import { PanelFilter } from "@/components/target-set/panel-filter";
import { TargetRevisions } from "@/components/target-set/revisions";
import type { Schemas } from "@/contract/types";
import { canSee, loadGrants } from "@/lib/admin/modules";
import { pickedRows, TARGET_REVISE_ROLES, type AllocationList } from "@/lib/admin/territory-targets";
import { requireSession } from "@/lib/auth/require";
import { hasRole } from "@/lib/auth/roles";
import { getLocale } from "@/lib/auth/service";
import { t } from "@/lib/i18n";
import { tp } from "@/lib/i18n/messages-targets-parity";

const PAGE_SIZE = 10;

// Target > Target Revise List (docs/reports/14-territory-target.md): the revise requests of approved targets in the caller's reach, ten to a page.
export default async function TargetReviseListPage({ searchParams }: { searchParams: Promise<SearchParams> }) {
  const [session, locale, sp] = await Promise.all([requireSession(), getLocale(), searchParams]);
  const role = session.user.role;
  if (!hasRole(role, TARGET_REVISE_ROLES)) return <Forbidden locale={locale} />;
  const grants = await loadGrants(session.at, role);
  if (!canSee(grants, "targets")) return <Forbidden locale={locale} />;
  const [area, list] = await Promise.all([
    apiGet<AllocationList>("/v1/admin/territory-target-sets", session.at),
    apiGet<Schemas["TerritoryTargetRevisionList"]>("/v1/admin/territory-target-sets/revisions", session.at),
  ]);
  if (!area.ok) return onApiFailure(area.status, area.problem, locale);
  if (!list.ok) return onApiFailure(list.status, list.problem, locale);
  const geo = { wing: one(sp.wing, 4000), division: one(sp.division, 4000), territory: one(sp.territory, 8000) };
  const items = pickedRows(list.data.items, geo);
  const page = Math.min(Math.max(1, Math.ceil(items.length / PAGE_SIZE)), Math.max(1, Number(one(sp.page, 4)) || 1));
  const href = (p: number) => `?${new URLSearchParams({ ...Object.fromEntries(Object.entries(geo).filter((e): e is [string, string] => e[1] !== undefined)), page: String(p) })}`;
  return (
    <div className="space-y-4 md:-mx-2.5" data-testid="target-revise-panel">
      <h1 className="text-[18px] font-bold text-(--vp-ink) md:sr-only">{t(locale, "pf.title.target_revise")}</h1>
      <PanelFilter rows={area.data.items} geo={geo} locale={locale} />
      {items.length === 0 ? (
        <div className="vp-empty">
          <svg width="64" height="41" viewBox="0 0 64 41" fill="none" stroke="#d9d9d9" aria-hidden="true"><ellipse cx="32" cy="33" rx="32" ry="7" fill="#f5f5f5" stroke="none" /><path d="M9 13 20 1h24l11 12v18a4 4 0 0 1-4 4H13a4 4 0 0 1-4-4V13Z" /><path d="M9 13h13c2 0 3 2 3 4s2 4 4 4h6c2 0 4-2 4-4s1-4 3-4h13v18a4 4 0 0 1-4 4H13a4 4 0 0 1-4-4V13Z" fill="#fafafa" /></svg>
          <p data-testid="revise-empty">{tp(locale, "tgt.r.empty")}</p>
        </div>
      ) : (
        <div className="vp-card vp-card-fit space-y-4">
          <TargetRevisions items={items.slice((page - 1) * PAGE_SIZE, page * PAGE_SIZE)} />
          <ReportPager locale={locale} mode="pages" page={page} size={PAGE_SIZE} total={items.length} href={href} hidden={[]} />
        </div>
      )}
    </div>
  );
}
