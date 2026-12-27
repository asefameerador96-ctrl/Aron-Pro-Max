import Link from "next/link";
import { KpiPlanCopy } from "@/components/admin/kpi-plan-editor";
import { DataTable, type Column } from "@/components/admin/kit/data-table";
import { apiGet, Card, PageHeading } from "@/components/admin/kit/page";
import { onApiFailure } from "@/components/admin/crud/pages";
import { Forbidden } from "@/components/forbidden";
import { bpText, KPI_PLAN_ROLES, shiftMonth, type KpiPlanSummary } from "@/lib/admin/kpi-plans";
import { canSee, canWriteModule, loadGrants } from "@/lib/admin/modules";
import { formatMtkExact } from "@/lib/admin/money";
import { hasRole } from "@/lib/auth/roles";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { businessDate, formatNumber } from "@/lib/i18n";
import { tk } from "@/lib/i18n/messages-kpi-payout";

// SR KPI plan (lane kpi-payout, owner rulings 4 and 4a of 2026-12-04): the KPI months and their rule, set by the KPI Portal Owner. The
// amounts are per month, never fixed: a month is typed, or copied from another with a multiplier (the owner doubled the total once).
export default async function KpiPlansPage() {
  const [session, locale] = await Promise.all([requireSession(), getLocale()]);
  const role = session.user.role;
  if (!hasRole(role, KPI_PLAN_ROLES)) return <Forbidden locale={locale} />;
  const grants = await loadGrants(session.at, role);
  if (!canSee(grants, "kpi")) return <Forbidden locale={locale} />;
  const t = (key: Parameters<typeof tk>[1], vars?: Record<string, string | number>) => tk(locale, key, vars);
  const [list, counted] = await Promise.all([
    apiGet<{ items: KpiPlanSummary[] }>("/v1/admin/kpi-plans", session.at),
    apiGet<{ items: { month: string; name: string }[] }>("/v1/dashboards/kpi-payout/months", session.at),
  ]);
  if (!list.ok) return onApiFailure(list.status, list.problem, locale);
  // An engine plan applies until the next one, so a month can have results without a plan of its own; this month is always offered.
  const thisMonth = businessDate().slice(0, 7);
  const months = [...new Set([thisMonth, ...(counted.ok ? counted.data.items.map((m) => m.month) : [])])].sort().reverse();
  const plans = list.data.items;
  const canWrite = canWriteModule(grants, "kpi");
  const next = plans.length > 0 ? shiftMonth(plans[0]!.month, 1) : businessDate().slice(0, 7);
  const columns: Column<KpiPlanSummary>[] = [
    { key: "month", header: t("kp.col.month"), render: (p) => p.month },
    { key: "name", header: t("kp.col.name"), render: (p) => p.name },
    { key: "status", header: t("kp.col.status"), render: (p) => <span data-testid={`kp-status-${p.month}`}>{t(`kp.status.${p.status}`)}</span> },
    { key: "total", header: t("kp.col.total"), render: (p) => <span data-testid={`kp-total-${p.month}`}>{formatMtkExact(locale, p.default_total_mtk)}</span> },
    { key: "rule", header: t("kp.col.rule"), render: (p) => `${bpText(p.threshold_bp)} % / ${bpText(p.cap_bp)} %` },
    { key: "components", header: t("kp.col.components"), render: (p) => formatNumber(locale, p.components) },
    { key: "action", header: t("kp.col.action"), render: (p) => (<Link href={`/admin/kpi-plans/${p.month}`} className="underline" data-testid={`kp-open-${p.month}`}>{t("kp.open")}</Link>) },
  ];
  return (
    <div className="space-y-4">
      <PageHeading title={t("kp.title")} intro={t("kp.intro")} />
      <Card data>
        <div data-testid="kp-table">
          <DataTable columns={columns} rows={plans} rowKey={(p) => p.month} empty={t("kp.empty")} caption={t("kp.title")} />
        </div>
      </Card>
      <Card title={t("ks.list")}>
        <ul className="flex flex-wrap gap-x-4 gap-y-2" data-testid="ks-months">
          {months.map((m) => (<li key={m}><Link href={`/admin/kpi-plans/${m}/results`} className="underline" data-testid={`ks-month-${m}`}>{m}</Link></li>))}
        </ul>
      </Card>
      {canWrite ? (
        <>
          <Card title={t("kp.copy.title")}>
            <KpiPlanCopy months={plans.map((p) => ({ month: p.month, name: p.name }))} suggested={next} />
          </Card>
          <Card title={t("kp.new.title")}>
            <Link href={`/admin/kpi-plans/${next}`} className="underline" data-testid="kp-new">{t("kp.new.open")}: {next}</Link>
          </Card>
        </>
      ) : (
        <p className="text-sm text-slate-600" data-testid="kp-read-only">{t("kp.read_only")}</p>
      )}
    </div>
  );
}
