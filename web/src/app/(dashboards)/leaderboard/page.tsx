import Link from "next/link";
import { RetryButton } from "@/components/dash/table-actions";
import { Banner } from "@/components/kit/banner";
import { ByProduct } from "@/components/leaderboard/lb-by-product";
import { LevelSelect } from "@/components/leaderboard/lb-controls";
import { Bars, PerformerCards } from "@/components/leaderboard/lb-sections";
import { TrackingFilter } from "@/components/national/tracking-filter";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { defaultWorkDate } from "@/lib/dates";
import { businessDate, problemMessage, t } from "@/lib/i18n";
import { bpText, LB_MODES, PRODUCT_LEVELS, valueOf, volText, type LbNode, type ProductLevel } from "@/lib/leaderboard/format";
import { lbHref, parseLb, type Crumb, type LbParams } from "@/lib/leaderboard/query";
import { getFilters } from "@/lib/national/server";
import { getLbByProduct, getLeaderboard } from "@/lib/national/tracking-server";
import { parseTracking } from "@/lib/tracking/query";

const BASE = "/leaderboard";
const MODE_ICON = { mtd: "📆", full: "🎯", vol: "📦" } as const;
const NAVY = "rgb(1,82,156)";

// Performance Leaderboard of the national user (lane national-tracking): the vendor page rebuilt. Three view modes, a date range with Apply,
// the product level and pills, the breadcrumb down Wing, Division and Territory, bars, the orange hero banner, performer cards with the
// "View" dialog, and the By-Product Leaderboard. Every view is a link (the URL holds the node); the server cuts all of it to the token's reach.
export default async function LeaderboardPage({ searchParams }: { searchParams: Promise<Record<string, string | undefined>> }) {
  const [sp, locale, session] = await Promise.all([searchParams, getLocale(), requireSession()]);
  const today = businessDate();
  const last = defaultWorkDate(today);
  const win = parseTracking(sp, last, today, `${last.slice(0, 8)}01`);
  const p = parseLb(sp);
  const window = { from: win.from, to: win.to };
  const [view, filters, byProduct] = await Promise.all([
    getLeaderboard(session.at, { ...window, productLevel: p.productLevel, productCode: p.productCode, level: p.level, nodeId: p.nodeId }),
    getFilters(session.at),
    getLbByProduct(session.at, win.from, win.to, p.tab, { date: win.to, ...win.geo }),
  ]);
  const href = (over: Record<string, string | undefined> = {}, q: LbParams = p) => lbHref(BASE, window, q, over);

  if (!view.ok) {
    return (
      <div className="space-y-4" data-testid="national-leaderboard">
        <h1 className="text-2xl font-bold">{t(locale, "report.leaderboard")}</h1>
        <Banner tone="danger" role="alert" testId="lb-error">
          <span className="flex flex-wrap items-center gap-3">{view.status === 403 ? t(locale, "lb.node_denied") : problemMessage(locale, view.problem.code)}<RetryButton msg={t(locale, "nat.card_retry")} /><Link href={BASE} className="underline">{t(locale, "lb.all_wings")}</Link></span>
        </Banner>
      </div>
    );
  }
  const v = view.data;
  const mode = p.mode;
  const node = v.node;
  const product = v.options.find((o) => o.code === v.product_code);
  const productName = product?.name ?? v.product_code;
  const national = v.level === "national";
  const levelWord = t(locale, `lb.${v.level === "division" || v.level === "territory" ? v.level : "wing"}` as never);

  // The way down to a child: this node joins the trail; the child becomes the node.
  const here: Crumb[] = national ? [] : [...p.trail, { level: v.level as Crumb["level"], id: node.id }];
  const hrefOf = (n: LbNode, level: string) => href({}, { ...p, level: level as Crumb["level"], nodeId: n.id, trail: here });
  const name = (c: Crumb, i: number) => (i === here.length - 1 ? node.name : (c.level === "wing" ? node.wing : c.level === "division" ? node.division : node.territory) ?? `#${c.id}`);

  const achieved = mode === "mtd" ? node.pace_target : node.monthly_target;
  const heroValue = mode === "vol" ? volText(locale, node.actual) : bpText(locale, valueOf(mode, node), 1);
  const modeLabel = t(locale, `lb.mode.${mode}` as never);
  const reset = (q: Partial<LbParams>) => ({ ...p, ...q });
  // The by-product block keeps the rest of the view in its Apply; its tabs keep the geography it was filtered by.
  const keep: Record<string, string> = Object.fromEntries(new URL(href(), "http://x").searchParams);
  for (const k of ["from", "to", "wing", "division", "territory", "house", "zone"]) delete keep[k];
  const geoQ = new URLSearchParams();
  for (const [k, ids] of Object.entries(win.geo)) if (ids && ids.length > 0) geoQ.set(k, ids.join(","));
  const tabHref = (level: "division" | "territory") => lbHref(BASE, window, p, { bp: level === "division" ? undefined : level }, geoQ);

  return (
    <div className="space-y-4" data-testid="national-leaderboard">
      <h1 className="text-2xl font-bold">{t(locale, "report.leaderboard")}</h1>

      <div className="flex flex-wrap items-end justify-between gap-3 rounded-card bg-raised p-4 shadow-card" data-testid="lb-viewbar">
        <div>
          <p className="mb-1 text-label font-bold tracking-wide text-secondary">{t(locale, "lb.view_mode")}</p>
          <div className="flex flex-wrap gap-2" role="group" aria-label={t(locale, "lb.view_mode")}>
            {LB_MODES.map((m) => (
              <Link key={m} href={href({ m: m === "mtd" ? undefined : m })} aria-current={m === mode ? "true" : undefined} data-testid={`lb-mode-${m}`} className={`inline-flex min-h-(--ctl-h) items-center gap-2 rounded-chip px-4 text-body-strong focus-visible:outline-(length:--focus-w) focus-visible:outline-offset-2 outline-focus ${m === mode ? "text-white" : "bg-black/5 text-primary"}`} style={m === mode ? { background: NAVY } : undefined}>
                <span aria-hidden="true">{MODE_ICON[m]}</span>
                {t(locale, `lb.mode.${m}` as never)}
              </Link>
            ))}
          </div>
        </div>
        <form method="get" action={BASE} className="flex flex-wrap items-end gap-2" data-testid="lb-range-form">
          {Object.entries(Object.fromEntries(new URL(href(), "http://x").searchParams)).filter(([k]) => k !== "from" && k !== "to").map(([k, val]) => <input key={k} type="hidden" name={k} value={val} />)}
          <span className="text-label font-semibold text-secondary">📅 {t(locale, "lb.date_range")}</span>
          <input type="date" name="from" aria-label={t(locale, "lb.from")} defaultValue={win.from} max={today} data-testid="lb-from" className="min-h-(--ctl-h) rounded-chip border border-input bg-raised px-2 text-body text-primary focus-visible:outline-(length:--focus-w) outline-focus" />
          <input type="date" name="to" aria-label={t(locale, "lb.to")} defaultValue={win.to} max={today} data-testid="lb-to" className="min-h-(--ctl-h) rounded-chip border border-input bg-raised px-2 text-body text-primary focus-visible:outline-(length:--focus-w) outline-focus" />
          <button type="submit" data-testid="lb-apply" className="min-h-(--ctl-h) rounded-chip px-5 text-body-strong text-white hover:brightness-110 focus-visible:outline-(length:--focus-w) focus-visible:outline-offset-2 outline-focus" style={{ background: NAVY }}>{t(locale, "lb.apply")}</button>
        </form>
      </div>

      <div className="flex flex-wrap items-center gap-3 rounded-card bg-raised p-4 shadow-card" data-testid="lb-products">
        <LevelSelect value={v.product_level as ProductLevel} hrefs={Object.fromEntries(PRODUCT_LEVELS.map((l) => [l, href({ pl: l === "category" ? undefined : l, pc: undefined })])) as Record<ProductLevel, string>} />
        <ul className="flex flex-wrap gap-2" aria-label={t(locale, "lb.products")}>
          {v.options.map((o) => {
            const on = o.code === v.product_code;
            return (
              <li key={o.code}>
                <Link href={href({ pc: o.code })} aria-current={on ? "true" : undefined} data-testid={`lb-pill-${o.code}`} className={`inline-flex min-h-(--ctl-h) items-center rounded-full px-4 text-body-strong focus-visible:outline-(length:--focus-w) focus-visible:outline-offset-2 outline-focus ${on ? "text-white" : "bg-black/5 text-primary"}`} style={on ? { background: "linear-gradient(90deg, rgb(251,146,60), rgb(234,88,12))" } : undefined}>{o.name}</Link>
              </li>
            );
          })}
        </ul>
      </div>

      <nav aria-label={t(locale, "lb.crumbs")} className="flex flex-wrap items-center gap-2 rounded-card bg-raised p-3 shadow-card text-caption" data-testid="lb-crumbs">
        <Link href={href({ lv: undefined, nd: undefined, tr: undefined }, reset({ level: "national", nodeId: undefined, trail: [] }))} className="font-semibold text-accent hover:underline" aria-current={national ? "page" : undefined}>🌐 {t(locale, "lb.all_wings")}</Link>
        {here.map((c, i) => (
          <span key={`${c.level}-${c.id}`} className="inline-flex items-center gap-2">
            <span aria-hidden="true">›</span>
            <Link href={href({}, reset({ level: c.level, nodeId: c.id, trail: here.slice(0, i) }))} aria-current={i === here.length - 1 ? "page" : undefined} className="inline-flex items-center gap-1 rounded-full bg-black/5 px-3 py-1 hover:bg-pressed">
              <span className="text-[11px] text-secondary">{t(locale, `lb.${c.level}` as never)}</span>
              <span className="font-semibold text-primary">{name(c, i)}</span>
            </Link>
          </span>
        ))}
      </nav>

      <Bars locale={locale} view={v} mode={mode} hrefOf={hrefOf} />

      <section aria-label={modeLabel} data-testid="lb-hero" className="flex flex-wrap items-center justify-between gap-4 rounded-card p-5 text-white shadow-card" style={{ background: "linear-gradient(90deg, rgb(251,146,60), rgb(234,88,12))" }}>
        <div>
          <p className="text-label font-bold tracking-wide opacity-90" data-testid="lb-hero-caption">{`${levelWord} · ${productName} · ${modeLabel}`.toUpperCase()}</p>
          <p className="text-3xl font-bold">{national ? t(locale, "lb.all_wings") : node.name}</p>
          {mode === "vol" ? <p className="text-caption opacity-90">{t(locale, "lb.total_volume_scope")}</p> : null}
        </div>
        <div className="text-right">
          <p className="text-label font-bold tracking-wide opacity-90">{t(locale, mode === "vol" ? "lb.total_volume" : "lb.achievement_pct")}</p>
          <p className="text-4xl font-bold tabular-nums" data-testid="lb-hero-value">{heroValue}</p>
          <p className="text-caption opacity-90">{mode === "vol" ? t(locale, "lb.product_achievement", { p: productName }) : t(locale, "lb.achieved_of", { a: volText(locale, node.actual), b: volText(locale, achieved) })}</p>
        </div>
      </section>

      <PerformerCards locale={locale} view={v} mode={mode} hrefOf={hrefOf} />

      {byProduct.ok && filters.ok ? <ByProduct data={byProduct.data} tabHref={{ division: tabHref("division"), territory: tabHref("territory") }} filter={<TrackingFilter filters={filters.data} from={win.from} to={win.to} today={today} initial={win.geo} base={BASE} inline keep={keep} />} /> : null}
    </div>
  );
}
