import Link from "next/link";
import { notFound } from "next/navigation";
import { DataTable, type Column } from "@/components/admin/kit/data-table";
import { apiGet, Card, one, PageHeading, type SearchParams } from "@/components/admin/kit/page";
import { KpiRunAgain, KpiSrChoice } from "@/components/admin/kpi-results";
import { onApiFailure } from "@/components/admin/crud/pages";
import { Forbidden } from "@/components/forbidden";
import { bpText, isMonth, KPI_PLAN_ROLES, SECTIONS, type KpiPayoutLine, type KpiPayoutLines, type KpiRuns } from "@/lib/admin/kpi-plans";
import { canSee, canWriteModule, loadGrants } from "@/lib/admin/modules";
import { formatMtkExact } from "@/lib/admin/money";
import { hasRole } from "@/lib/auth/roles";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { formatDateTime, formatNumber } from "@/lib/i18n";
import { tk } from "@/lib/i18n/messages-kpi-payout";

// The results of one KPI month (D-KPI-ENGINE-06, -07): the lines of one SR with target, actual, days, projection, achievement, amount, bonus and
// reason, so a payout can be followed without a database query; the runs of the engine; and "Run preparation again".
export default async function KpiResultsPage({ params, searchParams }: { params: Promise<{ month: string }>; searchParams: Promise<SearchParams> }) {
  const [session, locale, { month }, sp] = await Promise.all([requireSession(), getLocale(), params, searchParams]);
  const role = session.user.role;
  if (!hasRole(role, KPI_PLAN_ROLES)) return <Forbidden locale={locale} />;
  const grants = await loadGrants(session.at, role);
  if (!canSee(grants, "kpi")) return <Forbidden locale={locale} />;
  if (!isMonth(month)) notFound();
  const t = (key: Parameters<typeof tk>[1], vars?: Record<string, string | number>) => tk(locale, key, vars);
  const num = (v: number) => formatNumber(locale, v);
  const asked = one(sp.sr, 15);
  const sr = asked && /^[1-9][0-9]{0,14}$/.test(asked) ? asked : "";
  const [runs, lines] = await Promise.all([
    apiGet<KpiRuns>(`/v1/admin/kpi-plans/${month}/runs`, session.at),
    sr ? apiGet<KpiPayoutLines>(`/v1/dashboards/kpi-payout/srs/${sr}`, session.at, { month }) : Promise.resolve(null),
  ]);
  if (!runs.ok) return onApiFailure(runs.status, runs.problem, locale);
  if (lines && !lines.ok && lines.status !== 404) return onApiFailure(lines.status, lines.problem, locale);
  const d = lines?.ok ? lines.data : null;
  const figure = (l: KpiPayoutLine, v: number) => (l.section === "cpr" ? `${bpText(v)} %` : num(v));
  const columns = (cpr: boolean): Column<KpiPayoutLine>[] => [
    { key: "line", header: t("ks.col.line"), render: (l) => (locale === "bn" && l.label_bn ? l.label_bn : l.label_en) },
    { key: "target", header: t("ks.col.target"), align: "right", render: (l) => figure(l, l.target) },
    { key: "actual", header: t("ks.col.actual"), align: "right", render: (l) => figure(l, l.actual) },
    ...(cpr ? [] : [{ key: "projection", header: t("ks.col.projection"), align: "right", render: (l: KpiPayoutLine) => (l.projection_milli === null ? "" : formatNumber(locale, l.projection_milli / 1000, { maximumFractionDigits: 3 })) } as Column<KpiPayoutLine>]),
    { key: "achievement", header: t("ks.col.achievement"), align: "right", render: (l) => <span data-testid={`ks-ach-${l.key}`}>{bpText(l.printed_bp)} %{l.printed_bp === l.raw_bp ? null : <span className="block text-caption text-slate-600">{t("ks.calculated", { pct: bpText(l.raw_bp) })}</span>}</span> },
    { key: "rule", header: t("kp.col.rule"), align: "right", render: (l) => `${bpText(l.threshold_bp)} % / ${bpText(l.cap_bp)} %` },
    { key: "amount", header: t("ks.col.amount"), align: "right", render: (l) => formatMtkExact(locale, l.amount_mtk) },
    { key: "bonus", header: t("ks.col.bonus"), align: "right", render: (l) => formatMtkExact(locale, l.bonus_mtk) },
    { key: "earned", header: t("ks.col.earned"), align: "right", render: (l) => <span className="font-semibold" data-testid={`ks-earned-${l.key}`}>{formatMtkExact(locale, l.earned_mtk)}</span> },
    { key: "reason", header: t("ks.col.reason"), render: (l) => <span data-testid={`ks-reason-${l.key}`}>{t(`ks.reason.${l.reason}`)}{l.previous_sales === null ? null : <span className="block text-caption text-slate-600">{t("ks.previous_sales", { n: num(l.previous_sales) })}</span>}</span> },
  ];
  type Preparation = KpiRuns["preparations"][number];
  type Request = KpiRuns["requests"][number];
  const runColumns: Column<Preparation>[] = [
    { key: "version", header: t("ks.run.version"), render: (p) => `${num(p.version)}${p.current ? ` (${t("ks.run.current")})` : ""}` },
    { key: "plan", header: t("ks.run.plan"), render: (p) => `${p.plan_month}, ${t("ks.run.plan_version", { n: num(p.plan_version) })}` },
    { key: "srs", header: t("ks.run.srs"), align: "right", render: (p) => num(p.sr_count) },
    { key: "prepared", header: t("ks.run.prepared"), render: (p) => `${formatDateTime(locale, p.prepared_at)}, ${p.prepared_by ?? t("ks.run.scheduled")}` },
    { key: "through", header: t("ks.run.through"), render: (p) => (p.calculation ? `${p.calculation.through_date} (${num(p.calculation.days_elapsed)} / ${num(p.calculation.days_total)})` : "") },
    { key: "duration", header: t("ks.run.duration"), align: "right", render: (p) => (p.calculation ? num(p.calculation.duration_ms) : "") },
    { key: "closed", header: t("ks.run.closed"), render: (p) => (p.closed_at ? formatDateTime(locale, p.closed_at) : t("ks.run.open")) },
  ];
  const requestColumns: Column<Request>[] = [
    { key: "at", header: t("ks.req.at"), render: (r) => formatDateTime(locale, r.requested_at) },
    { key: "by", header: t("ks.req.by"), render: (r) => r.requested_by },
    { key: "reason", header: t("kp.reason"), render: (r) => r.reason },
    { key: "outcome", header: t("ks.req.outcome"), render: (r) => <span data-testid="ks-outcome">{t(`ks.outcome.${r.outcome}`)}</span> },
  ];
  return (
    <div className="space-y-4">
      <PageHeading title={t("ks.title", { month })} actions={<span className="flex gap-4"><Link href={`/admin/kpi-plans/${month}`} className="underline">{t("ks.to_plan")}</Link><Link href="/admin/kpi-plans" className="underline">{t("kp.edit.back")}</Link></span>} />
      <Card title={t("ks.sr.title")} data>
        <KpiSrChoice key={sr} month={month} value={sr} />
        {sr && !d ? <p className="mt-2 text-sm text-slate-600" data-testid="ks-none">{t("ks.sr.none")}</p> : null}
        {d ? (
          <div className="mt-3 space-y-4" data-testid="ks-lines">
            <p className="text-sm text-slate-700" data-testid="ks-head">{t("ks.sr.head", { name: d.fullname, username: d.username, zone: d.zone, territory: d.territory })}</p>
            <p className="text-sm text-slate-700" data-testid="ks-days">
              {d.through_date === null ? t("kr.not_started") : t(d.closed_at ? "ks.sr.final" : "ks.sr.days", { date: d.through_date, elapsed: num(d.days_elapsed), total: num(d.days_total) })}
              {d.previous_cpr_bp === null ? null : ` ${t("ks.sr.previous_cpr", { pct: bpText(d.previous_cpr_bp) })}`}
            </p>
            {SECTIONS.filter((s) => d.lines.some((l) => l.section === s)).map((s) => (
              <section key={s} className="space-y-1" data-testid={`ks-section-${s}`}>
                <h3 className="text-heading">{t(`kp.section.${s}`)}</h3>
                <DataTable columns={columns(s === "cpr")} rows={d.lines.filter((l) => l.section === s)} rowKey={(l) => l.key} empty="" caption={t(`kp.section.${s}`)} />
              </section>
            ))}
          </div>
        ) : null}
      </Card>
      <Card title={t("ks.run.title")} data>
        <div data-testid="ks-runs"><DataTable columns={runColumns} rows={runs.data.preparations} rowKey={(p) => String(p.version)} empty={t("ks.run.empty")} caption={t("ks.run.title")} /></div>
      </Card>
      {canWriteModule(grants, "kpi") ? <Card title={t("ks.run.button")}><KpiRunAgain month={month} /></Card> : null}
      {runs.data.requests.length > 0 ? (
        <Card title={t("ks.req.title")} data><DataTable columns={requestColumns} rows={runs.data.requests} rowKey={(r) => r.request_uuid} empty="" caption={t("ks.req.title")} /></Card>
      ) : null}
    </div>
  );
}
