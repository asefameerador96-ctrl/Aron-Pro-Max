// The bar block and the performer cards of the Performance Leaderboard (portal capture 2026-12-05). Server-rendered: every drill is a link
// (the node is in the URL); only the "View" button is a client piece. Order, sizes and colours come from `lib/leaderboard/format.ts`.
import Link from "next/link";
import type { Schemas } from "@/contract/types";
import { barTone, barWidth, bpText, LIST_SIZE, ranked, targetOf, TONE, topBottom, valueOf, volText, type LbMode, type LbNode } from "@/lib/leaderboard/format";
import { t, type Locale } from "@/lib/i18n";
import { ViewButton } from "./lb-details";

type View = Schemas["LeaderboardView"];
const PLURAL = { wing: "lb.wings", division: "lb.divisions", territory: "lb.territories", zone: "lb.zones" } as const;
const SINGULAR = { wing: "lb.wing", division: "lb.division", territory: "lb.territory", zone: "lb.zone" } as const;
const HEAD_GRADIENT: Record<string, string> = {
  wing: "linear-gradient(90deg, rgb(124,58,237), rgb(79,70,229))",
  division: "linear-gradient(90deg, rgb(14,165,233), rgb(37,99,235))",
  territory: "linear-gradient(90deg, rgb(16,185,129), rgb(5,150,105))",
  zone: "linear-gradient(90deg, rgb(245,158,11), rgb(217,119,6))",
};

/** "Achievement % by Wing" bars of the first level below the node, high to low; a bar is a link unless the level is Zone. */
export function Bars({ locale, view, mode, hrefOf }: { locale: Locale; view: View; mode: LbMode; hrefOf: (n: LbNode, level: string) => string }) {
  const lvl = view.levels[0];
  if (!lvl) return null;
  const sorted = ranked(mode, lvl.items);
  const highest = Math.max(0, ...sorted.map((n) => valueOf(mode, n) ?? 0));
  const title = t(locale, mode === "vol" ? "lb.bars_vol" : "lb.bars_ach", { level: t(locale, SINGULAR[lvl.level as keyof typeof SINGULAR]) });
  const empty = highest <= 0;
  return (
    <section aria-labelledby="lb-bars-title" className="rounded-card bg-raised p-4 shadow-card" data-testid="lb-bars">
      <h2 id="lb-bars-title" className="mb-3 text-body-strong text-primary">📊 {title}</h2>
      {empty ? (
        <p className="py-4 text-center text-secondary" data-testid="lb-bars-empty">{t(locale, "lb.no_data")}</p>
      ) : (
        <ul className="space-y-2">
          {sorted.map((n) => {
            const v = valueOf(mode, n);
            const tone = mode === "vol" ? TONE.blue : TONE[barTone(v, view.amber_from, view.blue_from)];
            const label = bpText(locale, v, 1);
            const name = lvl.level === "zone" ? <span>{n.name}</span> : <Link href={hrefOf(n, lvl.level)} className="hover:underline focus-visible:outline-(length:--focus-w) outline-focus">{n.name}</Link>;
            return (
              <li key={n.id} data-bar={n.id} data-tone={mode === "vol" ? "blue" : barTone(v, view.amber_from, view.blue_from)} className="grid grid-cols-[minmax(6rem,12rem)_1fr_4.5rem] items-center gap-3 text-caption">
                <span className="truncate font-medium text-primary">{name}</span>
                <span className="h-3.5 rounded-full bg-black/10" aria-hidden="true">
                  <span className="block h-full rounded-full" data-width={barWidth(v, highest)} style={{ width: `${barWidth(v, highest)}%`, background: tone.bar }} />
                </span>
                <span className="rounded-full px-2 py-0.5 text-center font-semibold tabular-nums" style={{ color: tone.badgeFg, background: tone.badgeBg }}>{label}</span>
              </li>
            );
          })}
        </ul>
      )}
    </section>
  );
}

function Row({ locale, n, rank, mode, level, hrefOf, showParent }: { locale: Locale; n: LbNode; rank: number; mode: LbMode; level: string; hrefOf: (n: LbNode, level: string) => string; showParent: boolean }) {
  const v = valueOf(mode, n);
  const link = level === "zone" ? <span>{n.name}</span> : <Link href={hrefOf(n, level)} className="hover:underline focus-visible:outline-(length:--focus-w) outline-focus">{n.name}</Link>;
  const name = (
    <div className="min-w-0 flex-1">
      <p className="truncate text-caption font-semibold text-primary">{link}</p>
      {showParent && n.parent ? <p className="truncate text-[11px] text-secondary">{n.parent}</p> : null}
    </div>
  );
  if (mode === "vol") {
    return (
      <li className="flex items-center gap-3 py-2" data-row={n.id}>
        <span className="inline-flex h-6 w-6 shrink-0 items-center justify-center rounded-full bg-black/10 text-[11px] font-bold">{rank}</span>
        {name}
        <span className="rounded-full bg-blue-100 px-2 py-0.5 text-caption font-semibold tabular-nums text-blue-800">{bpText(locale, v, 2)}</span>
        <span className="w-24 shrink-0 text-right text-[11px] text-secondary">{t(locale, "lb.vol_suffix", { v: volText(locale, n.actual) })}</span>
      </li>
    );
  }
  const reached = v !== null && v >= 10000;
  const fill = v === null ? 0 : Math.min(100, v / 100);
  return (
    <li className="flex items-center gap-3 py-2" data-row={n.id}>
      <span className="inline-flex h-6 w-6 shrink-0 items-center justify-center rounded-full bg-black/10 text-[11px] font-bold">{rank}</span>
      {name}
      <span className="relative hidden h-1.5 w-20 shrink-0 rounded-full bg-black/10 sm:block" aria-hidden="true">
        <span className="absolute inset-y-0 left-0 rounded-full" style={{ width: `${fill}%`, background: reached ? "rgb(16,185,129)" : "rgb(225,29,72)" }} />
        <span className="absolute -top-0.5 bottom-[-2px] right-0 border-l border-dashed border-gray-500" />
      </span>
      <span className="rounded-full px-2 py-0.5 text-caption font-semibold tabular-nums" style={reached ? { color: "rgb(4,120,87)", background: "rgb(209,250,229)" } : { color: "rgb(185,28,28)", background: "rgb(254,226,226)" }}>{bpText(locale, v, 1)}</span>
      <span className="hidden w-28 shrink-0 text-right text-[11px] tabular-nums text-secondary md:block">{volText(locale, n.actual)} / {volText(locale, targetOf(mode, n) ?? 0)}</span>
      {level === "zone" ? <span className="w-14 shrink-0" /> : <ViewButton node={n} />}
    </li>
  );
}

function List({ locale, title, items, mode, level, hrefOf, showParent }: { locale: Locale; title: string; items: LbNode[]; mode: LbMode; level: string; hrefOf: (n: LbNode, level: string) => string; showParent: boolean }) {
  return (
    <div>
      <h4 className="mb-1 text-[11px] font-bold tracking-wide text-secondary">{title}</h4>
      {items.length === 0 ? <p className="py-2 text-caption text-secondary">{t(locale, "lb.no_data")}</p> : <ul className="divide-y divide-black/10">{items.map((n, i) => <Row key={n.id} locale={locale} n={n} rank={i + 1} mode={mode} level={level} hrefOf={hrefOf} showParent={showParent} />)}</ul>}
    </div>
  );
}

/** One card per level below the node: Wings 2 + 2, Divisions 5 + 5, Territories 10 + 10 (Zones 10 + 10, no "View"). */
export function PerformerCards({ locale, view, mode, hrefOf }: { locale: Locale; view: View; mode: LbMode; hrefOf: (n: LbNode, level: string) => string }) {
  const national = view.level === "national";
  return (
    <div className="grid grid-cols-1 gap-4 xl:grid-cols-2" data-testid="lb-cards">
      {view.levels.map((lvl) => {
        const sorted = ranked(mode, lvl.items);
        const size = LIST_SIZE[lvl.level] ?? 10;
        const { top, bottom } = topBottom(sorted, size);
        const sub = national ? t(locale, `lb.sub_root_${lvl.level}` as never) : t(locale, "lb.sub_under", { name: view.node.name });
        const hasData = mode === "vol" ? sorted.some((n) => n.actual > 0) : sorted.some((n) => valueOf(mode, n) !== null);
        return (
          <section key={lvl.level} aria-label={t(locale, PLURAL[lvl.level as keyof typeof PLURAL])} data-card={lvl.level} className="overflow-hidden rounded-card bg-raised shadow-card">
            <header className="px-4 py-3 text-white" style={{ background: HEAD_GRADIENT[lvl.level] }}>
              <h3 className="text-body-strong">{t(locale, PLURAL[lvl.level as keyof typeof PLURAL])}</h3>
              <p className="text-caption opacity-90">{sub}</p>
            </header>
            <div className="space-y-3 p-4">
              {hasData ? (
                <>
                  <List locale={locale} title={`${mode === "vol" ? "📦" : "🏆"} ${t(locale, mode === "vol" ? "lb.highest" : "lb.top")}`} items={top} mode={mode} level={lvl.level} hrefOf={hrefOf} showParent={lvl.level !== "wing"} />
                  <List locale={locale} title={`${mode === "vol" ? "📉" : "⚠️"} ${t(locale, mode === "vol" ? "lb.lowest" : "lb.bottom")}`} items={bottom} mode={mode} level={lvl.level} hrefOf={hrefOf} showParent={lvl.level !== "wing"} />
                </>
              ) : (
                <p className="py-4 text-center text-secondary" data-testid={`lb-card-empty-${lvl.level}`}>{t(locale, "lb.no_data")}</p>
              )}
            </div>
          </section>
        );
      })}
    </div>
  );
}
