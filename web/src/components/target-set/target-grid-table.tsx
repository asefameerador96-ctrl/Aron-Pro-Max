"use client";
// The wide table of a target grid (lane portal-parity): fixed columns on the left, one mother column per variant and total, a subtotal row
// per zone and one for the territory. Up to 110 routes x 45 mother columns x 11 figures: only the mother columns in view are drawn.
import { memo, useLayoutEffect, useMemo, useRef, useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import { averageOf, blocksOf, BLOCK, cellKey, COL, subHeaders, sumOf, zonesOf, type Block, type Grid, type GridRoute, type Typed } from "@/lib/admin/target-grid";
import { tp, type TpKey } from "@/lib/i18n/messages-targets-parity";

const COL_W = 96;
type FixedKey = "wing" | "division" | "territory" | "house" | "zone" | "route" | "sr";
const FIXED: Record<FixedKey, { label: TpKey; width: number; of: (g: Grid, r: GridRoute) => string }> = {
  wing: { label: "tgt.c.wing", width: 120, of: (g) => g.wing },
  division: { label: "tgt.c.division", width: 120, of: (g) => g.division },
  territory: { label: "tgt.c.territory", width: 130, of: (g) => g.territory.name },
  house: { label: "tgt.c.house", width: 150, of: (_g, r) => r.house },
  zone: { label: "tgt.c.zone", width: 130, of: (_g, r) => r.zone },
  route: { label: "tgt.c.route", width: 170, of: (_g, r) => r.name },
  sr: { label: "tgt.c.sr", width: 150, of: (_g, r) => r.sr },
};

const TargetInput = memo(function TargetInput({ id, value, label, onType }: { id: string; value: string; label: string; onType: (id: string, value: string) => void }) {
  const bad = value.trim() !== "" && !/^[0-9০-৯]{1,10}$/.test(value.trim());
  return <input inputMode="numeric" autoComplete="off" maxLength={10} value={value} aria-label={label} aria-invalid={bad || undefined} onChange={(e) => onType(id, e.target.value)} className="vp-cell-input" data-testid={`target-${id}`} />;
});

type Line = { kind: "route"; route: GridRoute } | { kind: "zone" | "territory"; label: string; routes: GridRoute[] };

export function TargetTable({ grid, typed, onType, view, fixed, sticky, caption }: {
  grid: Grid;
  typed: Typed;
  /** Typing is offered only when given. */
  onType?: (id: string, value: string) => void;
  /** `full`: the eleven columns of the workbook. `short`: last month's sale and the target. */
  view: "full" | "short";
  fixed: FixedKey[];
  /** How many of the fixed columns stay in place while the table scrolls sideways. */
  sticky: number;
  caption: string;
}) {
  const { locale, number } = useI18n();
  const box = useRef<HTMLDivElement>(null);
  const [win, setWin] = useState<[number, number]>([0, 3]);
  const blocks = useMemo(() => (view === "full" ? blocksOf(grid.variants) : blocksOf(grid.variants).filter((b) => b.variant !== null)), [grid, view]);
  const picks = useMemo(() => (view === "full" ? Array.from({ length: BLOCK }, (_, i) => i) : [2, COL.edited]), [view]);
  const subs = view === "full" ? subHeaders(grid) : [tp(locale, "tgt.c.last_sale"), tp(locale, "tgt.c.target")];
  const averages = useMemo(() => blocks.map((b) => averageOf(grid.routes, b)), [blocks, grid]);
  const lines = useMemo<Line[]>(() => {
    const routes = (rs: GridRoute[]): Line[] => rs.map((route) => ({ kind: "route", route }));
    const all: Line = { kind: "territory", label: grid.territory.name, routes: grid.routes };
    return view === "full" ? [...zonesOf(grid).flatMap((z): Line[] => [...routes(z.routes), { kind: "zone", label: tp(locale, "tgt.zone", { zone: z.name }), routes: z.routes }]), all] : [...routes(grid.routes), all];
  }, [grid, view, locale]);

  const widths = fixed.map((k) => FIXED[k].width);
  const lefts = widths.map((_, i) => widths.slice(0, i).reduce((a, w) => a + w, 0));
  const fixedW = widths.reduce((a, w) => a + w, 0);
  const blockW = picks.length * COL_W;
  const measure = () => {
    const el = box.current;
    if (!el) return;
    const from = Math.max(0, Math.floor((el.scrollLeft - fixedW) / blockW) - 1);
    const to = Math.min(blocks.length, Math.ceil((el.scrollLeft + el.clientWidth) / blockW) + 1);
    setWin((w) => (w[0] === from && w[1] === to ? w : [from, to]));
  };
  useLayoutEffect(() => {
    measure();
    const el = box.current;
    if (!el) return;
    const ro = new ResizeObserver(measure);
    ro.observe(el);
    return () => ro.disconnect();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- measured again only when the layout itself changes
  }, [blocks.length, blockW, fixedW]);

  const shown = blocks.slice(win[0], win[1]);
  const before = win[0] * blockW;
  const after = Math.max(0, (blocks.length - win[1]) * blockW);
  const pin = (i: number) => (i < sticky ? { left: lefts[i], position: "sticky" as const, zIndex: 1 } : undefined);
  const fig = (v: number | null, i: number) => (v === null ? "" : i === COL.cont ? `${number(Math.round(v * 10000) / 100)}%` : number(i === COL.avg ? Math.round(v * 100) / 100 : v));
  const cells = (block: Block, bi: number, line: Line) => {
    const at = win[0] + bi;
    const routes = line.kind === "route" ? [line.route] : line.routes;
    const sums = sumOf(grid, routes, block, typed, averages[at] ?? 0);
    return picks.map((i) => {
      const variant = block.variant === null ? null : grid.variants[block.variant]!;
      const typing = onType && line.kind === "route" && variant && i === COL.edited;
      const id = typing ? cellKey(line.route.code, variant.id) : "";
      return (
        <td key={`${at}-${i}`} className="vp-num" data-own={i === COL.edited ? "" : undefined}>
          {typing ? <TargetInput id={id} value={typed[id] ?? ""} onType={onType} label={tp(locale, "tgt.cell", { route: line.route.name, variant: variant.name })} /> : fig(sums[i] ?? null, i)}
        </td>
      );
    });
  };

  return (
    <div ref={box} onScroll={measure} className="vp-grid-box" tabIndex={0} role="region" aria-label={caption} data-testid="target-table-box">
      <table className="vp-grid" data-view={view} data-typing={onType ? "" : undefined} style={{ width: fixedW + blocks.length * blockW }} aria-colcount={fixed.length + blocks.length * picks.length} data-testid="target-table">
        <caption className="sr-only">{caption}</caption>
        <colgroup>
          {widths.map((w, i) => <col key={i} style={{ width: w }} />)}
          {before > 0 ? <col style={{ width: before }} /> : null}
          {shown.flatMap((_, b) => picks.map((i) => <col key={`${b}-${i}`} style={{ width: COL_W }} />))}
          {after > 0 ? <col style={{ width: after }} /> : null}
        </colgroup>
        <thead>
          <tr>
            {fixed.map((k, i) => <th key={k} rowSpan={2} scope="col" style={i < sticky ? { left: lefts[i], zIndex: 3 } : undefined}>{tp(locale, FIXED[k].label)}</th>)}
            {before > 0 ? <th rowSpan={2} aria-hidden="true" /> : null}
            {shown.map((b, i) => <th key={win[0] + i} colSpan={picks.length} scope="colgroup" data-total={b.variant === null ? "" : undefined}>{b.title}</th>)}
            {after > 0 ? <th rowSpan={2} aria-hidden="true" /> : null}
          </tr>
          <tr>{shown.flatMap((_, b) => picks.map((_p, i) => <th key={`${win[0] + b}-${i}`} scope="col" className="vp-grid-sub">{subs[i]}</th>))}</tr>
        </thead>
        <tbody>
          {lines.map((line) => (
            <tr key={line.kind === "route" ? line.route.code : `${line.kind}-${line.label}`} data-kind={line.kind}>
              {line.kind === "route"
                ? fixed.map((k, i) => <td key={k} style={pin(i)} title={FIXED[k].of(grid, line.route)}>{FIXED[k].of(grid, line.route)}</td>)
                : fixed.map((k, i) => <td key={k} style={pin(i)}>{i === 0 ? line.label : ""}</td>)}
              {before > 0 ? <td aria-hidden="true" /> : null}
              {shown.map((b, bi) => cells(b, bi, line))}
              {after > 0 ? <td aria-hidden="true" /> : null}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
