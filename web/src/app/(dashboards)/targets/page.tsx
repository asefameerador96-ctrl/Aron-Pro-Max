import Link from "next/link";
import { Banner } from "@/components/kit/banner";
import { Forbidden } from "@/components/forbidden";
import { TargetTable } from "@/components/targets/target-table";
import { canWriteModule, loadGrants } from "@/lib/admin/modules";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { businessDate, formatNumber, problemMessage, t, type MessageKey } from "@/lib/i18n";
import { getFilters } from "@/lib/national/server";
import { getTargets } from "@/lib/targets/server";
import { drillChoices, parseTargetQuery, targetHref, type TargetLevel } from "@/lib/targets/view";

// Target versus achievement by geography level (D-OWNER-PROMO-01). The node and its reach come from the token on the server; this page only
// passes the level and node the user clicked, and the server answers 403 for a node outside the reach.
export default async function TargetsPage({ searchParams }: { searchParams: Promise<Record<string, string | undefined>> }) {
  const [sp, locale, session] = await Promise.all([searchParams, getLocale(), requireSession()]);
  const q = parseTargetQuery(sp, businessDate().slice(0, 7));
  const territoryOrBelow = q.level === "territory" || q.level === "zone";
  const [first, filters, grants] = await Promise.all([getTargets(session.at, q, territoryOrBelow), getFilters(session.at), loadGrants(session.at, session.user.role)]);
  // The caller's own top node (no level in the URL) can be a territory, house or zone (a TSO): its zone cards need `children=zone`, which a
  // national, wing or division node refuses, so ask again only once the answer says which node it is.
  const wantsZones = first.ok && !territoryOrBelow && ["territory", "house", "zone"].includes(first.data.node.type);
  const res = wantsZones ? await getTargets(session.at, q, true) : first;
  if (!res.ok && res.status === 403) return <Forbidden locale={locale} />;
  const heading = <h1 className="text-title text-accent">{t(locale, "tgt.title")}</h1>;
  if (!res.ok) return <div className="space-y-4">{heading}<Banner tone="danger" role="alert" testId="targets-error">{problemMessage(locale, res.problem.code)}</Banner></div>;
  const d = res.data;
  const levelLabel = (l: string) => t(locale, `tgt.level.${l}` as MessageKey);
  const choices = filters.ok ? drillChoices(filters.data, d.node) : [];
  const canEdit = canWriteModule(grants, "targets") && (session.user.role === "ADMIN" || session.user.role === "SUPERADMIN");
  return (
    <div className="space-y-4" data-testid="targets-page">
      {heading}
      <p className="text-body text-secondary">{t(locale, "tgt.intro")}</p>
      <form method="get" className="flex flex-wrap items-end gap-3" data-testid="targets-form">
        <label className="text-caption text-secondary">{t(locale, "tgt.month")}
          <input type="month" name="month" defaultValue={q.month} className="ms-2 rounded-card border border-divider bg-raised px-2 py-1 text-body text-primary" />
        </label>
        {q.level && q.nodeId !== null ? (<><input type="hidden" name="level" value={q.level} /><input type="hidden" name="node_id" value={q.nodeId} /></>) : null}
        <button type="submit" className="rounded-card bg-accent px-3 py-1 text-body-strong text-on-accent">{t(locale, "tgt.apply")}</button>
      </form>
      <section className="glass-data space-y-3 p-(--card-pad) text-primary" aria-label={t(locale, "tgt.node")}>
        <div className="flex flex-wrap items-baseline gap-3">
          <h2 className="text-heading" data-testid="targets-node">{levelLabel(d.node.type)}: {d.node.name ?? d.node.code ?? "—"}</h2>
          <span className="text-caption text-secondary">{t(locale, "tgt.as_of", { day: d.day })} · {t(locale, "tgt.days", { elapsed: d.elapsed_days, period: d.period_days })} · {t(locale, "tgt.basis", { basis: t(locale, `tgt.basis.${d.tilldate_basis}` as MessageKey) })}</span>
        </div>
        <TargetTable locale={locale} rows={d.rows} />
        {d.children && d.children.length > 0 ? (
          <div className="space-y-3" data-testid="targets-zones">
            <h3 className="text-title text-secondary">{t(locale, "tgt.zones")}</h3>
            {d.children.map((c) => (
              <div key={c.node.id} data-testid={`targets-zone-${c.node.id}`}>
                <h4 className="text-body-strong">{c.node.name ?? c.node.code} <span className="text-caption text-secondary">({formatNumber(locale, c.elapsed_days)}/{formatNumber(locale, c.period_days)})</span></h4>
                <TargetTable locale={locale} rows={c.rows} testId={`tgt-table-zone-${c.node.id}`} />
              </div>
            ))}
          </div>
        ) : null}
      </section>
      <nav aria-label={t(locale, "tgt.drill")} className="space-y-2" data-testid="targets-drill">
        <h3 className="text-title text-secondary">{t(locale, "tgt.drill")}</h3>
        {choices.length === 0 ? <p className="text-body text-secondary">{t(locale, "tgt.drill.none")}</p> : (
          <ul className="flex flex-wrap gap-2">
            {choices.map((c) => (
              <li key={`${c.level}-${c.id}`}><Link href={targetHref(q.month, c.level as TargetLevel, c.id)} className="rounded-card border border-divider bg-raised px-3 py-1 text-body text-accent hover:underline">{c.name} · {levelLabel(c.level)}</Link></li>
            ))}
          </ul>
        )}
        <Link href={targetHref(q.month, null, null)} className="text-body text-accent hover:underline">{t(locale, "tgt.level.national")}</Link>
      </nav>
      {canEdit ? <p><Link href="/admin/route-targets" className="text-body text-accent hover:underline" data-testid="targets-edit-link">{t(locale, "tgt.edit_link")}</Link></p> : null}
    </div>
  );
}
