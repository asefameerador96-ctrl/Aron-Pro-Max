import { TerritoryTargetGrid } from "@/components/admin/territory-target-grid";
import { TerritoryTargetUpload } from "@/components/admin/territory-target-upload";
import { apiGet, Card, one, PageHeading, type SearchParams } from "@/components/admin/kit/page";
import { onApiFailure } from "@/components/admin/crud/pages";
import { Forbidden } from "@/components/forbidden";
import { canWriteModule, loadGrants } from "@/lib/admin/modules";
import { loadTargetGrid } from "@/lib/admin/territory-target-grid-server";
import { idOf, monthOr, TERRITORY_TARGET_SUBMIT_ROLES, type AllocationList } from "@/lib/admin/territory-targets";
import { hasRole } from "@/lib/auth/roles";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { businessDate, t } from "@/lib/i18n";

// Target > Set Target (lane portal-familiarity, D-PORTAL-FAM-04; the current portal's "Target Settings"): the TSO chooses his
// territory and the month; "Apply" opens the grid to type the target of each route and save, or he downloads the sample, fills
// it and uploads it in the "Upload Excel Panel Section". Both end as one submission that the DMO, the Wing Manager and the Target
// Portal Owner approve. The API decides which territories the caller may set (`can_submit`) and checks every row again.
export default async function SetTargetPage({ searchParams }: { searchParams: Promise<SearchParams> }) {
  const [session, locale, sp] = await Promise.all([requireSession(), getLocale(), searchParams]);
  const role = session.user.role;
  if (!hasRole(role, TERRITORY_TARGET_SUBMIT_ROLES)) return <Forbidden locale={locale} />;
  const grants = await loadGrants(session.at, role);
  const month = monthOr(one(sp.month, 7), businessDate().slice(0, 7));
  const list = await apiGet<AllocationList>("/v1/admin/territory-target-sets", session.at, { month });
  if (!list.ok) return onApiFailure(list.status, list.problem, locale);
  // An ADMIN who holds the targets module at read sees the page without a territory to set (the menu shows the entry by module).
  const mine = canWriteModule(grants, "targets") ? list.data.items.filter((r) => r.can_submit) : [];
  const asked = idOf(one(sp.territory_id, 15));
  const row = mine.find((r) => r.territory.id === asked) ?? mine[0];
  // The grid is read only after "Apply" (the territory is in the address), as on the current portal.
  const grid = row && asked === row.territory.id ? await loadTargetGrid(session.at, row.territory.id, month) : null;
  const input = "rounded border border-slate-300 bg-white px-2 py-1.5 text-sm";
  return (
    <div className="space-y-4">
      <PageHeading title={t(locale, "pf.menu.set_target")} intro={t(locale, "pf.tgt.set_intro")} />
      <Card title={t(locale, "pf.tgt.settings")}>
        <form method="get" className="flex flex-wrap items-end gap-3" data-testid="tset-form">
          {row ? (
            <>
              <label className="text-sm text-slate-700">
                <span className="mb-1 block">{t(locale, "pf.geo.wing")}</span>
                <input value={row.wing.name} readOnly className={`${input} bg-slate-50`} />
              </label>
              <label className="text-sm text-slate-700">
                <span className="mb-1 block">{t(locale, "pf.geo.division")}</span>
                <input value={row.division.name} readOnly className={`${input} bg-slate-50`} />
              </label>
            </>
          ) : null}
          <label className="text-sm text-slate-700">
            <span className="mb-1 block">{t(locale, "pf.geo.territory")}</span>
            <select name="territory_id" defaultValue={row ? String(row.territory.id) : ""} className={input} data-testid="tset-territory">
              {mine.map((r) => (
                <option key={r.territory.id} value={r.territory.id}>
                  {r.territory.name}
                </option>
              ))}
            </select>
          </label>
          <label className="text-sm text-slate-700">
            <span className="mb-1 block">{t(locale, "pf.tgt.month")}</span>
            <input type="month" name="month" defaultValue={month} className={input} data-testid="tset-month" />
          </label>
          <button type="submit" className="rounded bg-brand-600 px-4 py-1.5 text-sm font-semibold text-white hover:bg-brand-700" data-testid="tset-apply">
            {t(locale, "pf.tgt.apply")}
          </button>
        </form>
      </Card>
      {!row ? (
        <p className="text-sm text-slate-600" data-testid="tset-none">{t(locale, "pf.tgt.no_territory")}</p>
      ) : (
        <>
          {row.reject_reason ? (
            <p role="status" className="text-sm text-danger-on-container" data-testid="tset-returned">{t(locale, "pf.tgt.returned", { reason: row.reject_reason })}</p>
          ) : null}
          {grid ? (
            <Card title={t(locale, "pf.tgt.grid_title", { territory: row.territory.name, month })} data>
              {grid.ok ? <TerritoryTargetGrid key={`${row.territory.id}-${month}`} territoryId={row.territory.id} month={month} grid={grid.grid} /> : <p role="alert" className="text-sm text-danger-on-container" data-testid="tgrid-failed">{t(locale, "pf.tgt.grid_failed")}</p>}
            </Card>
          ) : null}
          <Card title={t(locale, "pf.tgt.upload_panel")}>
            <TerritoryTargetUpload key={`${row.territory.id}-${month}`} territory={row.territory} month={month} />
          </Card>
        </>
      )}
    </div>
  );
}
