import Link from "next/link";
import { formatNumber, t, type Locale, type MessageKey } from "@/lib/i18n";
import { formatTaka } from "@/lib/reports/format";
import { GROUPS, flaggedLinkFor, promoHref, type PromoQuery, type PromotionReport } from "@/lib/promotions/view";
import type { DrillChoice } from "@/lib/targets/view";
import type { TargetLevel } from "@/lib/targets/view";

type Figures = PromotionReport["totals"];
const th = "px-3 py-2 text-start text-caption text-secondary";
const td = "px-3 py-2 tabular-nums";
const FLAGS = ["promo_mismatch", "promo_not_applied", "promo_incomplete"] as const;

function FigureCells({ locale, f }: { locale: Locale; f: Figures }) {
  return (
    <>
      <td className={td}>{formatNumber(locale, f.memo_count)}</td>
      <td className={td}>{formatNumber(locale, f.applied_rows)}</td>
      <td className={td}>{formatTaka(locale, f.discount_value_mtk)}</td>
      <td className={td}>{formatNumber(locale, f.free_goods_qty_base)}</td>
      <td className={td}>{formatTaka(locale, f.free_goods_value_mtk)}</td>
    </>
  );
}

/** The promotion report of one node: totals, the three flag counts (links into the flagged-memos list), the grouped rows and the next level to open. Every figure is the server's integer. */
export function PromotionView({ locale, q, d, drill }: { locale: Locale; q: PromoQuery; d: PromotionReport; drill: DrillChoice[] }) {
  const level = (l: string) => t(locale, `promo.level.${l}` as MessageKey);
  const t0 = d.totals;
  const keyHeader = d.group_by === "offer" ? "promo.col.offer" : d.group_by === "day" ? "promo.col.day" : d.group_by === "discount_type" ? "promo.col.discount_type" : "promo.col.route";
  return (
    <div className="space-y-4">
      <p className="text-caption text-secondary" data-testid="promo-stamp">{t(locale, "promo.as_of", { time: d.as_of })} · {d.from} – {d.to}</p>
      <section className="glass-data space-y-3 p-(--card-pad) text-primary" aria-label={t(locale, "promo.totals")} data-testid="promo-totals">
        <h2 className="text-title text-secondary">{t(locale, "promo.totals")}</h2>
        <dl className="grid grid-cols-2 gap-4 md:grid-cols-3 xl:grid-cols-5">
          {([["promo.t.memos", formatNumber(locale, t0.memo_count), "memos"], ["promo.t.rows", formatNumber(locale, t0.applied_rows), "rows"], ["promo.t.discount", formatTaka(locale, t0.discount_value_mtk), "discount"], ["promo.t.free_qty", formatNumber(locale, t0.free_goods_qty_base), "free-qty"], ["promo.t.free_value", formatTaka(locale, t0.free_goods_value_mtk), "free-value"]] as const).map(([k, v, id]) => (
            <div key={k} data-testid={`promo-total-${id}`}>
              <dd className="text-heading tabular-nums">{v}</dd>
              <dt className="text-caption text-secondary">{t(locale, k)}</dt>
            </div>
          ))}
        </dl>
        <div data-testid="promo-flags">
          <h3 className="text-caption text-secondary">{t(locale, "promo.flags")}</h3>
          {d.flag_counts === null ? <p className="text-caption text-secondary" data-testid="promo-flags-hidden">{t(locale, "promo.flags_hidden")}</p> : (
            <ul className="flex flex-wrap gap-3">
              {FLAGS.map((f) => (
                <li key={f}>
                  <Link href={flaggedLinkFor(q, f)} className="text-accent hover:underline" data-testid={`promo-flag-${f}`}>
                    {t(locale, `promo.flag.${f}` as MessageKey)}: <span className="tabular-nums">{formatNumber(locale, d.flag_counts![f])}</span>
                  </Link>
                </li>
              ))}
            </ul>
          )}
        </div>
      </section>
      <nav aria-label={t(locale, "promo.group")} className="flex flex-wrap items-center gap-2" data-testid="promo-groups">
        <span className="text-caption text-secondary">{t(locale, "promo.group")}</span>
        {GROUPS.map((g) => (
          <Link key={g} href={promoHref(q, { group: g })} aria-current={d.group_by === g ? "true" : undefined} data-testid={`promo-group-${g}`}
            className={`rounded-card border px-3 py-1 text-body ${d.group_by === g ? "border-accent bg-raised text-accent" : "border-divider text-primary hover:underline"}`}>
            {t(locale, `promo.group.${g}` as MessageKey)}
          </Link>
        ))}
      </nav>
      {d.items.length === 0 ? <p className="text-body text-secondary" data-testid="promo-empty">{t(locale, "promo.empty")}</p> : (
        <section className="glass-data space-y-2 p-(--card-pad) text-primary">
          <div className="overflow-x-auto">
            <table className="w-full text-body" data-testid="promo-table">
              <thead>
                <tr className="border-b border-divider">
                  <th scope="col" className={th}>{t(locale, keyHeader as MessageKey)}</th>
                  <th scope="col" className={th}>{t(locale, "promo.t.memos")}</th>
                  <th scope="col" className={th}>{t(locale, "promo.t.rows")}</th>
                  <th scope="col" className={th}>{t(locale, "promo.t.discount")}</th>
                  <th scope="col" className={th}>{t(locale, "promo.t.free_qty")}</th>
                  <th scope="col" className={th}>{t(locale, "promo.t.free_value")}</th>
                </tr>
              </thead>
              <tbody>
                {d.items.map((r, i) => {
                  const title = locale === "bn" && r.offer_title_bn ? r.offer_title_bn : r.offer_title_en;
                  return (
                    <tr key={`${r.offer_id ?? ""}|${r.day ?? ""}|${r.route_id ?? ""}|${i}`} className="border-b border-divider" data-testid="promo-row">
                      <th scope="row" className="px-3 py-2 text-start text-body-strong">
                        {d.group_by === "offer" && r.offer_id !== null ? (
                          <Link href={promoHref(q, { offerId: r.offer_id, group: "day" })} className="text-accent hover:underline">{r.offer_code ? `${r.offer_code} · ` : ""}{title ?? `#${r.offer_id}`}</Link>
                        ) : d.group_by === "day" ? (r.day ?? "—") : d.group_by === "discount_type" ? (r.discount_type ? t(locale, `promo.dt.${r.discount_type}` as MessageKey) : "—") : d.group_by === "route" && r.route_id !== null ? t(locale, "promo.route_n", { n: r.route_id }) : "—"}
                      </th>
                      <FigureCells locale={locale} f={r.figures} />
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
          <p className="text-caption text-secondary">{t(locale, "promo.memo_note")}</p>
        </section>
      )}
      <p data-testid="promo-export"><Link href={`/reports/promotion?from=${q.from}&to=${q.to}`} className="text-accent hover:underline">{t(locale, "promo.export")}</Link></p>
      <div className="flex gap-4" data-testid="promo-paging">
        {q.cursor ? <Link href={promoHref(q)} className="text-accent hover:underline" data-testid="promo-first">{t(locale, "promo.first")}</Link> : null}
        {d.next_cursor ? <Link href={promoHref(q, { cursor: d.next_cursor })} className="text-accent hover:underline" data-testid="promo-next">{t(locale, "promo.next")}</Link> : null}
      </div>
      <nav aria-label={t(locale, "promo.drill")} className="space-y-2" data-testid="promo-drill">
        <h3 className="text-title text-secondary">{t(locale, "promo.drill")}</h3>
        {drill.length === 0 ? <p className="text-body text-secondary">{t(locale, "promo.drill.none")}</p> : (
          <ul className="flex flex-wrap gap-2">
            {drill.map((c) => (
              <li key={`${c.level}-${c.id}`}><Link href={promoHref(q, { level: c.level as TargetLevel, nodeId: c.id })} className="rounded-card border border-divider bg-raised px-3 py-1 text-body text-accent hover:underline">{c.name} · {level(c.level)}</Link></li>
            ))}
          </ul>
        )}
        <Link href={promoHref(q, { level: null, nodeId: null })} className="text-body text-accent hover:underline">{t(locale, "promo.up")}</Link>
      </nav>
    </div>
  );
}
