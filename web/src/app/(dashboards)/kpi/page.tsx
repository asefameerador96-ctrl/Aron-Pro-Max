import Link from "next/link";
import { Banner } from "@/components/kit/banner";
import { Forbidden } from "@/components/forbidden";
import { KpiView } from "@/components/kpi/kpi-view";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { businessDate, problemMessage, t, type MessageKey } from "@/lib/i18n";
import { getKpi } from "@/lib/kpi/server";
import { nodeHref, parseTargetQuery } from "@/lib/targets/view";

// KPI dashboard (D-OWNER-PROMO-01): the SR app's brand-wise KPI summed for a node of the caller's reach. The node comes from the token on the server;
// this page only passes the level and node id the user clicked, and the server answers 403 for a node outside the reach.
export default async function KpiPage({ searchParams }: { searchParams: Promise<Record<string, string | undefined>> }) {
  const [sp, locale, session] = await Promise.all([searchParams, getLocale(), requireSession()]);
  const q = parseTargetQuery(sp, businessDate().slice(0, 7));
  const res = await getKpi(session.at, q);
  if (!res.ok && res.status === 403) return <Forbidden locale={locale} />;
  const heading = <h1 className="text-title text-accent">{t(locale, "kpi.title")}</h1>;
  if (!res.ok) return <div className="space-y-4">{heading}<Banner tone="danger" role="alert" testId="kpi-error">{problemMessage(locale, res.problem.code)}</Banner></div>;
  const d = res.data;
  return (
    <div className="space-y-4" data-testid="kpi-page">
      {heading}
      <p className="text-body text-secondary">{t(locale, "kpi.intro")}</p>
      <form method="get" className="flex flex-wrap items-end gap-3" data-testid="kpi-form">
        <label className="text-caption text-secondary">{t(locale, "kpi.month")}
          <input type="month" name="month" defaultValue={q.month} className="ms-2 rounded-card border border-divider bg-raised px-2 py-1 text-body text-primary" />
        </label>
        {q.level && q.nodeId !== null ? (<><input type="hidden" name="level" value={q.level} /><input type="hidden" name="node_id" value={q.nodeId} /></>) : null}
        <button type="submit" className="rounded-card bg-accent px-3 py-1 text-body-strong text-on-accent">{t(locale, "kpi.apply")}</button>
      </form>
      <div className="flex flex-wrap items-baseline gap-3">
        <h2 className="text-heading" data-testid="kpi-node">{t(locale, `kpi.level.${d.node.type}` as MessageKey)}: {d.node.name ?? d.node.code ?? "—"}</h2>
        {d.node.type !== "national" ? <Link href={nodeHref("/kpi", q.month, null, null)} className="text-body text-accent hover:underline">{t(locale, "kpi.up")}</Link> : null}
      </div>
      <KpiView locale={locale} d={d} month={q.month} />
    </div>
  );
}
