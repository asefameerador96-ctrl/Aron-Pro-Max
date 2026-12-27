// The bar block and the performer cards of the Performance Leaderboard (portal capture 2026-12-05). Server-rendered: every drill is a link
// (the node is in the URL); only the "View" button is a client piece. Order, sizes and colours come from `lib/leaderboard/format.ts`.
import Link from "next/link";
import type { Schemas } from "@/contract/types";
import { barTone, barScale, barWidth, bpText, LIST_SIZE, ranked, targetOf, TONE, topBottom, valueOf, volText, type LbMode, type LbNode } from "@/lib/leaderboard/format";
import { t, type Locale } from "@/lib/i18n";
import { ViewButton } from "./lb-details";

type View = Schemas["LeaderboardView"];
const PLURAL = { wing: "lb.wings", division: "lb.divisions", territory: "lb.territories", zone: "lb.zones" } as const;
const SINGULAR = { wing: "lb.wing", division: "lb.division", territory: "lb.territory", zone: "lb.zone" } as const;
/** "Achievement % by Wing" bars of the first level below the node, high to low; a bar is a link unless the level is Zone.
 *  Without one figure above zero there is no panel, as on the current portal. */
export function Bars({ locale, view, mode, hrefOf }: { locale: Locale; view: View; mode: LbMode; hrefOf: (n: LbNode, level: string) => string }) {
  const lvl = view.levels[0];
  if (!lvl) return null;
  const sorted = ranked(mode, lvl.items);
  const scale = barScale(mode, sorted.map((n) => valueOf(mode, n)));
  const title = t(locale, mode === "vol" ? "lb.bars_vol" : "lb.bars_ach", { level: t(locale, SINGULAR[lvl.level as keyof typeof SINGULAR]) });
  if (scale <= 0) return null;
  return (
    <section aria-labelledby="lb-bars-title" className="lb-card lb-bars" data-testid="lb-bars">
      <h2 id="lb-bars-title">{title}</h2>
      <ul>
        {sorted.map((n) => {
          const v = valueOf(mode, n);
          const tone = barTone(v, view.amber_from, view.blue_from);
          return (
            <li key={n.id} data-bar={n.id} data-tone={tone}>
              <span className="truncate">{lvl.level === "zone" ? <span>{n.name}</span> : <Link href={hrefOf(n, lvl.level)} className="hover:underline focus-visible:outline-(length:--focus-w) outline-focus">{n.name}</Link>}</span>
              <span className="lb-track" aria-hidden="true">
                <span data-width={barWidth(v, scale)} style={{ width: `${barWidth(v, scale)}%`, background: TONE[tone].bar }} />
              </span>
              <span className="lb-bar-value" style={{ color: TONE[tone].badgeFg, background: TONE[tone].badgeBg }}>{bpText(locale, v, 1)}</span>
            </li>
          );
        })}
      </ul>
    </section>
  );
}

type RowProps = { locale: Locale; mode: LbMode; level: string; hrefOf: (n: LbNode, level: string) => string; showParent: boolean; low: boolean; cuts: readonly [amberFrom: number, blueFrom: number] };

/** Rank, name with its parent over a thin bar, and at the right the figure over the volume ("actual / target" where there is a target). */
function Row({ locale, n, rank, mode, level, hrefOf, showParent, low, cuts }: RowProps & { n: LbNode; rank: number }) {
  const v = valueOf(mode, n);
  const vol = mode === "vol";
  const tone = barTone(v, ...cuts);
  const scale = barScale("mtd", [v]);
  return (
    <li className="lb-row" data-row={n.id}>
      <span className="lb-rank" data-rank={low ? "low" : rank}>{rank}</span>
      <div className="min-w-0 flex-1">
        <p className="truncate text-[13px] font-medium text-(--lb-name,var(--text-primary))">{level === "zone" ? <span>{n.name}</span> : <Link href={hrefOf(n, level)} className="hover:underline focus-visible:outline-(length:--focus-w) outline-focus">{n.name}</Link>}</p>
        {showParent && n.parent ? <p className="truncate text-[11px] text-secondary">{n.parent}</p> : null}
        <span className="lb-line" aria-hidden="true">
          <span data-tone={vol ? "vol" : tone} style={{ width: `${barWidth(v, vol ? 10000 : scale)}%`, background: vol ? undefined : TONE[tone].bar }} />
          {/* The dashed mark of the target. */}
          {vol || v === null ? null : <i style={{ insetInlineStart: `${barWidth(10000, scale)}%` }} />}
        </span>
      </div>
      <div className="lb-figure">
        <span className="lb-pill" data-tone={vol ? "vol" : tone} style={vol ? undefined : { color: TONE[tone].badgeFg, background: TONE[tone].badgeBg }}>{bpText(locale, v, vol ? 2 : 1)}</span>
        <span className="text-[10px] text-secondary">{vol ? t(locale, "lb.vol_suffix", { v: volText(locale, n.actual) }) : `${volText(locale, n.actual)} / ${volText(locale, targetOf(mode, n) ?? 0)}`}</span>
      </div>
      {vol || level === "zone" ? null : <ViewButton node={n} />}
    </li>
  );
}

function List({ title, items, ...row }: RowProps & { title: string; items: LbNode[] }) {
  return (
    <div>
      <h4 className="lb-strip" data-low={row.low ? "" : undefined}>{title}</h4>
      <div className="lb-list">
        {items.length === 0 ? <p className="lb-none">{t(row.locale, "lb.no_data")}</p> : <ul>{items.map((n, i) => <Row key={n.id} {...row} n={n} rank={i + 1} />)}</ul>}
      </div>
    </div>
  );
}

/** One card per level below the node: Wings 2 + 2, Divisions 5 + 5, Territories 10 + 10 (Zones 10 + 10, no "View"). */
export function PerformerCards({ locale, view, mode, hrefOf }: { locale: Locale; view: View; mode: LbMode; hrefOf: (n: LbNode, level: string) => string }) {
  const national = view.level === "national";
  return (
    <div className="grid grid-cols-1 gap-4 lg:grid-cols-3" data-testid="lb-cards">
      {view.levels.map((lvl) => {
        const sorted = ranked(mode, lvl.items);
        const size = LIST_SIZE[lvl.level] ?? 10;
        const { top, bottom } = topBottom(sorted, size);
        const sub = national ? t(locale, `lb.sub_root_${lvl.level}` as never) : t(locale, "lb.sub_under", { name: view.node.name });
        const hasData = mode === "vol" ? sorted.some((n) => n.actual > 0) : sorted.some((n) => valueOf(mode, n) !== null);
        return (
          <section key={lvl.level} aria-label={t(locale, PLURAL[lvl.level as keyof typeof PLURAL])} data-card={lvl.level} className="lb-card overflow-hidden">
            <header className="lb-head">
              <h3>{t(locale, PLURAL[lvl.level as keyof typeof PLURAL])}</h3>
              <p>{sub}</p>
            </header>
            <List locale={locale} title={`${mode === "vol" ? "📦" : "🏆"} ${t(locale, mode === "vol" ? "lb.highest" : "lb.top")}`} items={hasData ? top : []} mode={mode} level={lvl.level} hrefOf={hrefOf} showParent={lvl.level !== "wing"} low={false} cuts={[view.amber_from, view.blue_from]} />
            <List locale={locale} title={`${mode === "vol" ? "📉" : "⚠️"} ${t(locale, mode === "vol" ? "lb.lowest" : "lb.bottom")}`} items={hasData ? bottom : []} mode={mode} level={lvl.level} hrefOf={hrefOf} showParent={lvl.level !== "wing"} low cuts={[view.amber_from, view.blue_from]} />
          </section>
        );
      })}
    </div>
  );
}
