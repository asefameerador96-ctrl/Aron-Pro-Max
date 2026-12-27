import Link from "next/link";
import { notFound } from "next/navigation";
import { KpiPlanEditor } from "@/components/admin/kpi-plan-editor";
import { apiGet, Card, PageHeading } from "@/components/admin/kit/page";
import { onApiFailure } from "@/components/admin/crud/pages";
import { Forbidden } from "@/components/forbidden";
import { blankPlan, bpText, isMonth, KPI_PLAN_ROLES, type KpiPlan } from "@/lib/admin/kpi-plans";
import { canSee, canWriteModule, loadGrants } from "@/lib/admin/modules";
import { hasRole } from "@/lib/auth/roles";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { tk } from "@/lib/i18n/messages-kpi-payout";
import { geoTree } from "@/lib/reports/server";

// The plan of one KPI month (lane kpi-payout): rule settings, components and KPI amounts by scope. A month with no plan opens as an empty
// draft that the first save creates (If-Match "0").
export default async function KpiPlanPage({ params }: { params: Promise<{ month: string }> }) {
  const [session, locale, { month }] = await Promise.all([requireSession(), getLocale(), params]);
  const role = session.user.role;
  if (!hasRole(role, KPI_PLAN_ROLES)) return <Forbidden locale={locale} />;
  const grants = await loadGrants(session.at, role);
  if (!canSee(grants, "kpi")) return <Forbidden locale={locale} />;
  if (!isMonth(month)) notFound();
  const t = (key: Parameters<typeof tk>[1], vars?: Record<string, string | number>) => tk(locale, key, vars);
  const read = await apiGet<KpiPlan>(`/v1/admin/kpi-plans/${month}`, session.at);
  if (!read.ok && read.status !== 404) return onApiFailure(read.status, read.problem, locale);
  const plan = read.ok ? read.data : blankPlan(month);
  const tree = await geoTree(session.at); // the scope of an amount is picked by name (lane portal-familiarity)
  return (
    <div className="space-y-4">
      <PageHeading title={t("kp.edit.title", { month })} actions={<span className="flex gap-4"><Link href={`/admin/kpi-plans/${month}/results`} className="underline" data-testid="kp-results">{t("ks.open")}</Link><Link href="/admin/kpi-plans" className="underline">{t("kp.edit.back")}</Link></span>} />
      {plan.version === 0 ? <p className="text-sm text-slate-600" data-testid="kp-new-month">{t("kp.edit.new")}</p> : null}
      {plan.copied_from !== null && plan.multiplier_bp !== null ? <p className="text-sm text-slate-600" data-testid="kp-copied">{t("kp.edit.copied", { from: plan.copied_from, pct: bpText(plan.multiplier_bp) })}</p> : null}
      <Card>
        <KpiPlanEditor key={`${plan.month}:${plan.version}`} plan={plan} canWrite={canWriteModule(grants, "kpi")} areas={tree.ok ? { wing: tree.data.wing, division: tree.data.division, territory: tree.data.territory, zone: tree.data.zone } : undefined} />
      </Card>
    </div>
  );
}
