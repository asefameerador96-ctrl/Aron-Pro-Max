import Link from "next/link";
import { Meter } from "@/components/kit/meter";
import { formatNumber, t, type Locale, type MessageKey } from "@/lib/i18n";
import { pctBp } from "@/lib/national/fmt";
import { formatTaka } from "@/lib/reports/format";
import { nodeHref, type TargetLevel } from "@/lib/targets/view";
import type { DashboardKpi } from "@/lib/kpi/server";

type Total = { target: number; achieved: number; bp: number | null };
const th = "px-3 py-2 text-start text-caption text-secondary";
const td = "px-3 py-2 tabular-nums";

function Pct({ locale, bp, label }: { locale: Locale; bp: number | null; label: string }) {
  const text = pctBp(locale, bp, 2);
  return (
    <div className="min-w-28">
      <Meter pct={bp === null ? null : bp / 100} valueText={text} label={label} />
      <span className="text-body-strong tabular-nums">{text}</span>
    </div>
  );
}

function Figure({ locale, title, total, testId }: { locale: Locale; title: string; total: Total | null; testId: string }) {
  return (
    <div className="space-y-1" data-testid={testId}>
      <h3 className="text-caption text-secondary">{title}</h3>
      {total === null ? <p className="text-body text-secondary">—</p> : (
        <>
          <p className="text-body tabular-nums">{t(locale, "kpi.achieved")} {formatNumber(locale, total.achieved)} / {t(locale, "kpi.target")} {formatNumber(locale, total.target)}</p>
          <Pct locale={locale} bp={total.bp} label={title} />
        </>
      )}
    </div>
  );
}

/** The KPI dashboard of one node: month card, brand rows, match and lighter rows, and the next level to drill into. Every figure is the server's integer. */
export function KpiView({ locale, d, month }: { locale: Locale; d: DashboardKpi; month: string }) {
  const level = (l: string) => t(locale, `kpi.level.${l}` as MessageKey);
  const none = d.routes_with_kpi === 0 && d.brands.length === 0;
  return (
    <div className="space-y-4">
      <p className="text-caption text-secondary" data-testid="kpi-stamp">
        {d.through_date < `${month}-01` ? t(locale, "kpi.no_day") : t(locale, "kpi.through", { day: d.through_date })} · {t(locale, "kpi.routes", { n: formatNumber(locale, d.routes), k: formatNumber(locale, d.routes_with_kpi) })}
      </p>
      {none ? <p className="text-body text-secondary" data-testid="kpi-empty">{t(locale, "kpi.empty")}</p> : null}
      <section className="glass-data space-y-3 p-(--card-pad) text-primary" aria-label={t(locale, "kpi.card.title")} data-testid="kpi-card">
        <h2 className="text-title text-secondary">{t(locale, "kpi.card.title")}</h2>
        <div className="grid grid-cols-1 gap-4 md:grid-cols-2 xl:grid-cols-4">
          <div data-testid="kpi-allocated">
            <h3 className="text-caption text-secondary">{t(locale, "kpi.card.allocated")}</h3>
            <p className="text-heading tabular-nums">{d.allocated_mtk === null ? "—" : formatTaka(locale, d.allocated_mtk)}</p>
            <p className="text-caption text-secondary">{t(locale, "kpi.card.achieved_note")}</p>
          </div>
          <Figure locale={locale} title={t(locale, "kpi.card.volume")} total={d.volume ?? null} testId="kpi-volume" />
          <Figure locale={locale} title={t(locale, "kpi.card.memo")} total={d.memo} testId="kpi-memo" />
          <div data-testid="kpi-cpr">
            <h3 className="text-caption text-secondary">{t(locale, "kpi.card.cpr")}</h3>
            <p className="text-heading tabular-nums">{d.cpr_alloc_mtk === null || d.cpr_alloc_mtk === undefined ? "—" : formatTaka(locale, d.cpr_alloc_mtk)}</p>
          </div>
        </div>
        {d.volume === null && d.allocated_mtk === null ? <p className="text-caption text-secondary" data-testid="kpi-brand-note">{t(locale, "kpi.card.brand_note")}</p> : null}
      </section>
      {d.brands.length > 0 ? (
        <section className="glass-data space-y-2 p-(--card-pad) text-primary" aria-label={t(locale, "kpi.brands")}>
          <h2 className="text-title text-secondary">{t(locale, "kpi.brands")}</h2>
          <div className="overflow-x-auto">
            <table className="w-full text-body" data-testid="kpi-brands">
              <thead>
                <tr className="border-b border-divider">
                  <th scope="col" className={th}>{t(locale, "kpi.col.brand")}</th>
                  <th scope="col" className={th}>{t(locale, "kpi.col.volume_target")}</th>
                  <th scope="col" className={th}>{t(locale, "kpi.col.volume_achieved")}</th>
                  <th scope="col" className={th}>{t(locale, "kpi.col.volume_pct")}</th>
                  <th scope="col" className={th}>{t(locale, "kpi.col.memo_target")}</th>
                  <th scope="col" className={th}>{t(locale, "kpi.col.memo_achieved")}</th>
                  <th scope="col" className={th}>{t(locale, "kpi.col.memo_pct")}</th>
                  <th scope="col" className={th}>{t(locale, "kpi.col.alloc")}</th>
                </tr>
              </thead>
              <tbody>
                {d.brands.map((b) => (
                  <tr key={b.brand_id} className="border-b border-divider align-top" data-testid={`kpi-brand-${b.brand_id}`}>
                    <th scope="row" className="px-3 py-2 text-start text-body-strong">{locale === "bn" && b.name_bn ? b.name_bn : b.name}</th>
                    <td className={td}>{formatNumber(locale, b.volume_target)}</td>
                    <td className={td}>{formatNumber(locale, b.volume_achieved)}</td>
                    <td className="px-3 py-2"><Pct locale={locale} bp={b.volume_bp} label={`${b.name} ${t(locale, "kpi.col.volume_pct")}`} /></td>
                    <td className={td}>{formatNumber(locale, b.memo_target)}</td>
                    <td className={td}>{formatNumber(locale, b.memo_achieved)}</td>
                    <td className="px-3 py-2"><Pct locale={locale} bp={b.memo_bp} label={`${b.name} ${t(locale, "kpi.col.memo_pct")}`} /></td>
                    <td className={td}>{formatTaka(locale, b.kpi_alloc_mtk)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <p className="text-caption text-secondary">{t(locale, "kpi.unit_note")}</p>
        </section>
      ) : null}
      {d.categories.length > 0 ? (
        <section className="glass-data space-y-2 p-(--card-pad) text-primary" aria-label={t(locale, "kpi.categories")}>
          <h2 className="text-title text-secondary">{t(locale, "kpi.categories")}</h2>
          <table className="w-full text-body" data-testid="kpi-categories">
            <thead>
              <tr className="border-b border-divider">
                <th scope="col" className={th}>{t(locale, "kpi.col.category")}</th>
                <th scope="col" className={th}>{t(locale, "kpi.col.volume_target")}</th>
                <th scope="col" className={th}>{t(locale, "kpi.col.volume_achieved")}</th>
                <th scope="col" className={th}>{t(locale, "kpi.col.volume_pct")}</th>
              </tr>
            </thead>
            <tbody>
              {d.categories.map((c) => (
                <tr key={c.category_code} className="border-b border-divider" data-testid={`kpi-cat-${c.category_code}`}>
                  <th scope="row" className="px-3 py-2 text-start text-body-strong">{t(locale, `kpi.cat.${c.category_code}` as MessageKey)}</th>
                  <td className={td}>{formatNumber(locale, c.volume_target)}</td>
                  <td className={td}>{formatNumber(locale, c.volume_achieved)}</td>
                  <td className="px-3 py-2"><Pct locale={locale} bp={c.volume_bp} label={t(locale, `kpi.cat.${c.category_code}` as MessageKey)} /></td>
                </tr>
              ))}
            </tbody>
          </table>
        </section>
      ) : null}
      {d.children.length > 0 ? (
        <section className="glass-data space-y-2 p-(--card-pad) text-primary" aria-label={t(locale, "kpi.children")} data-testid="kpi-children">
          <h2 className="text-title text-secondary">{t(locale, "kpi.children")}</h2>
          <div className="overflow-x-auto">
            <table className="w-full text-body">
              <thead>
                <tr className="border-b border-divider">
                  <th scope="col" className={th}>{t(locale, "kpi.col.area")}</th>
                  {d.children.some((c) => c.sr_name !== undefined) ? <th scope="col" className={th}>{t(locale, "kpi.col.sr")}</th> : null}
                  <th scope="col" className={th}>{t(locale, "kpi.col.routes")}</th>
                  <th scope="col" className={th}>{t(locale, "kpi.col.volume_pct")}</th>
                  <th scope="col" className={th}>{t(locale, "kpi.col.memo_pct")}</th>
                  <th scope="col" className={th}>{t(locale, "kpi.col.alloc")}</th>
                </tr>
              </thead>
              <tbody>
                {d.children.map((c) => {
                  const drillable = c.node.type !== "route";
                  const label = `${level(c.node.type)}: ${c.node.name ?? c.node.code ?? c.node.id}`;
                  return (
                    <tr key={`${c.node.type}-${c.node.id}`} className="border-b border-divider" data-testid={`kpi-child-${c.node.type}-${c.node.id}`}>
                      <th scope="row" className="px-3 py-2 text-start text-body-strong">
                        {drillable ? <Link href={nodeHref("/kpi", month, c.node.type as TargetLevel, c.node.id)} className="text-accent hover:underline">{label}</Link> : label}
                      </th>
                      {d.children.some((x) => x.sr_name !== undefined) ? <td className="px-3 py-2">{c.sr_name ?? "—"}</td> : null}
                      <td className={td}>{formatNumber(locale, c.routes)}</td>
                      <td className="px-3 py-2"><Pct locale={locale} bp={c.volume?.bp ?? null} label={`${label} ${t(locale, "kpi.col.volume_pct")}`} /></td>
                      <td className="px-3 py-2"><Pct locale={locale} bp={c.memo.bp} label={`${label} ${t(locale, "kpi.col.memo_pct")}`} /></td>
                      <td className={td}>{c.allocated_mtk === null ? "—" : formatTaka(locale, c.allocated_mtk)}</td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
          {d.children_truncated ? <p className="text-caption text-secondary">{t(locale, "kpi.children_truncated")}</p> : null}
        </section>
      ) : null}
    </div>
  );
}
