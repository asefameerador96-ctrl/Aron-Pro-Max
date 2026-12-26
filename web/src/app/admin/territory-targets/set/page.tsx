import { onApiFailure } from "@/components/admin/crud/pages";
import { apiGet, one, type SearchParams } from "@/components/admin/kit/page";
import { Forbidden } from "@/components/forbidden";
import { TargetSettings } from "@/components/target-set/target-settings";
import { canWriteModule, loadGrants } from "@/lib/admin/modules";
import { monthOr, TERRITORY_TARGET_SUBMIT_ROLES, type AllocationList } from "@/lib/admin/territory-targets";
import { requireSession } from "@/lib/auth/require";
import { hasRole } from "@/lib/auth/roles";
import { getLocale } from "@/lib/auth/service";
import { businessDate, t } from "@/lib/i18n";

// Target > Set Target (docs/reports/14-territory-target.md). The page reads which territories the caller may set in the month (`can_submit`); the
// grid itself is read when he presses Apply or uploads the workbook. The API checks every row again.
export default async function SetTargetPage({ searchParams }: { searchParams: Promise<SearchParams> }) {
  const [session, locale, sp] = await Promise.all([requireSession(), getLocale(), searchParams]);
  const role = session.user.role;
  if (!hasRole(role, TERRITORY_TARGET_SUBMIT_ROLES)) return <Forbidden locale={locale} />;
  const grants = await loadGrants(session.at, role);
  const month = monthOr(one(sp.month, 7), businessDate().slice(0, 7));
  const list = await apiGet<AllocationList>("/v1/admin/territory-target-sets", session.at, { month });
  if (!list.ok) return onApiFailure(list.status, list.problem, locale);
  // An ADMIN who holds the targets module at read sees the page with nothing to set (the menu shows the entry by module).
  const rows = canWriteModule(grants, "targets") ? list.data.items : list.data.items.map((r) => ({ ...r, can_submit: false }));
  return (
    <div className="vp-card space-y-4" data-testid="target-settings">
      <h1 className="text-[18px] font-bold text-(--vp-ink) md:sr-only">{t(locale, "pf.title.target_set")}</h1>
      <TargetSettings rows={rows} month={month} />
    </div>
  );
}
