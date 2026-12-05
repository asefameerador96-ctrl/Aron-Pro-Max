"use client";
// The route-by-brand grid of the Daily Tracking page (portal capture 2026-12-05): a div grid, not a table. Three frozen columns (Territory 90,
// Route Name 110, Route Code 70 px), then six sub-columns of 90 px per brand under a dark-blue header of three 28 px levels; the body is
// virtualised (only the rows in view are drawn), one pinned bold TOTAL row at the bottom, a brand multi-select and the Excel button above.
import { useMemo, useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import { Icon } from "@/components/kit/icons";
import type { Schemas } from "@/contract/types";
import { achText, BAND_DOT, bandOfBp, pickBrands, whole, windowOf, type Band } from "@/lib/tracking/format";
import { MultiSelect } from "./multi-select";

const ROW_H = 42;
const HEAD_H = 28;
const VIEW_H = 400;
const W = { territory: 90, name: 110, code: 70, cell: 90 };
const FROZEN = W.territory + W.name + W.code;
const HEAD_BG = "rgb(1,82,156)";
const TOTAL_BG = "rgb(242,242,242)";

function Dot({ band, label }: { band: Band; label: string }) {
  return (
    <span className="ml-1 inline-flex items-center gap-0.5 align-middle" data-band={band}>
      <span aria-hidden="true" className="inline-block h-2 w-2 rounded-full" style={{ background: BAND_DOT[band] }} />
      {band === "D" ? (
        <span title={label} aria-label={label} role="img" className="inline-flex text-red-600"><Icon name="info" size={12} /></span>
      ) : null}
    </span>
  );
}

export function TrackingBoard({ grid, excelQuery }: { grid: Schemas["TrackingGrid"]; excelQuery: string }) {
  const { t, locale } = useI18n();
  const [picked, setPicked] = useState<string[]>([]);
  const [top, setTop] = useState(0);
  const keep = useMemo(() => {
    const idx = grid.brands.map((_, i) => i);
    return picked.length === 0 ? idx : idx.filter((i) => picked.includes(String(grid.brands[i]!.id)));
  }, [grid.brands, picked]);
  const heads = keep.map((i) => grid.brands[i]!);
  const width = FROZEN + heads.length * 6 * W.cell;
  const { first, last } = windowOf(grid.rows.length, top, VIEW_H - 3 * HEAD_H - ROW_H, ROW_H);
  const grand = pickBrands(grid.total, keep);
  const brandIds = picked.length === 0 ? [] : keep.map((i) => grid.brands[i]!.id);

  const cell = (n: number, key: string, bold = false) => (
    <div key={key} role="gridcell" className={`flex items-center justify-end px-2 text-caption tabular-nums ${bold ? "font-bold" : ""}`} style={{ width: W.cell, minWidth: W.cell, height: "100%" }}>
      {whole(locale, n)}
    </div>
  );
  const pct = (bp: number, key: string, bold = false) => (
    <div key={key} role="gridcell" className={`flex items-center justify-end whitespace-nowrap px-2 text-caption tabular-nums ${bold ? "font-bold" : ""}`} style={{ width: W.cell, minWidth: W.cell, height: "100%" }}>
      {achText(locale, bp)}
      {bp >= 0 ? <Dot band={bandOfBp(bp)} label={t("trk.below_info")} /> : null}
    </div>
  );
  const values = (v: readonly number[], bold = false) =>
    heads.flatMap((h, b) => [cell(v[b * 6]!, `${h.id}-st`, bold), cell(v[b * 6 + 1]!, `${h.id}-sa`, bold), pct(v[b * 6 + 2]!, `${h.id}-sp`, bold), cell(v[b * 6 + 3]!, `${h.id}-mt`, bold), cell(v[b * 6 + 4]!, `${h.id}-ma`, bold), pct(v[b * 6 + 5]!, `${h.id}-mp`, bold)]);
  const frozen = (bg: string, a: string, b: string, c: string, bold = false) => (
    <>
      <div role="gridcell" className={`sticky z-[2] flex items-center truncate px-2 text-caption ${bold ? "font-bold" : ""}`} style={{ left: 0, width: W.territory, minWidth: W.territory, background: bg, height: "100%" }} title={a}>{a}</div>
      <div role="gridcell" className={`sticky z-[2] flex items-center truncate px-2 text-caption ${bold ? "font-bold" : ""}`} style={{ left: W.territory, width: W.name, minWidth: W.name, background: bg, height: "100%" }} title={b}>{b}</div>
      <div role="gridcell" className={`sticky z-[2] flex items-center truncate px-2 text-caption tabular-nums ${bold ? "font-bold" : ""}`} style={{ left: W.territory + W.name, width: W.code, minWidth: W.code, background: bg, height: "100%" }} title={c}>{c}</div>
    </>
  );
  const headCell = (text: string, w: number, key: string, extra = "") => (
    <div key={key} role="columnheader" className={`flex items-center justify-center truncate border-r border-white/20 px-1 text-center text-caption font-semibold text-white ${extra}`} style={{ width: w, minWidth: w, height: HEAD_H, background: HEAD_BG }}>
      {text}
    </div>
  );

  return (
    <section aria-labelledby="trk-table-title" className="min-w-0 max-w-full rounded-card bg-raised p-4 shadow-card" data-testid="trk-table-card">
      <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
        <h2 id="trk-table-title" className="text-body-strong text-primary">{t("trk.table_title")}</h2>
        <div className="no-print flex items-end gap-2">
          <div className="w-56">
            <MultiSelect testId="trk-brand-select" label={t("trk.brand")} options={grid.brands.map((b) => ({ id: String(b.id), name: b.name }))} value={picked} onChange={setPicked} allText={t("trk.all_brands")} someText={(n) => t("trk.n_brands", { n })} clearLabel={t("nat.f.clear")} searchLabel={t("nat.f.search")} noneText={t("nat.f.none_found")} />
          </div>
          <a href={`/api/bff/tracking/xlsx?${excelQuery}${brandIds.length > 0 ? `&brands=${brandIds.join(",")}` : ""}`} download data-testid="trk-download" aria-label={t("trk.download")} title={t("trk.download")} className="inline-flex h-(--ctl-h) w-(--ctl-h) items-center justify-center rounded-chip text-white hover:brightness-110 focus-visible:outline-(length:--focus-w) focus-visible:outline-offset-2 outline-focus" style={{ background: HEAD_BG }}>
            <Icon name="download" size={20} />
          </a>
        </div>
      </div>
      {grid.rows.length === 0 ? (
        <p className="py-8 text-center text-secondary" data-testid="trk-empty">{t("trk.empty")}</p>
      ) : (
        <div className="relative overflow-auto rounded border border-input" style={{ height: VIEW_H }} onScroll={(e) => setTop(e.currentTarget.scrollTop)} role="grid" aria-label={t("trk.grid_label")} aria-rowcount={grid.rows.length + 4} aria-colcount={3 + heads.length * 6} data-testid="trk-grid" tabIndex={0}>
          <div style={{ width, minWidth: width }}>
            <div className="sticky top-0 z-[3]" role="rowgroup" style={{ width }}>
              <div role="presentation" className="flex" style={{ height: 3 * HEAD_H }}>
                <div role="row" className="sticky left-0 z-[4] flex" style={{ width: FROZEN, minWidth: FROZEN, background: HEAD_BG }}>
                  {headCell(t("trk.col.territory"), W.territory, "h-t", "!h-[84px]")}
                  {headCell(t("trk.col.route_name"), W.name, "h-n", "!h-[84px]")}
                  {headCell(t("trk.col.route_code"), W.code, "h-c", "!h-[84px]")}
                </div>
                <div role="presentation" className="flex flex-col">
                  <div className="flex" role="row">{heads.map((h) => headCell(h.name, 6 * W.cell, `b-${h.id}`))}</div>
                  <div className="flex" role="row">{heads.flatMap((h) => [headCell(t("trk.sales"), 3 * W.cell, `s-${h.id}`), headCell(t("trk.memo"), 3 * W.cell, `m-${h.id}`)])}</div>
                  <div className="flex" role="row">{heads.flatMap((h) => ["st", "sa", "sp", "mt", "ma", "mp"].map((k) => headCell(t(k.endsWith("t") ? "trk.target" : k.endsWith("a") ? "trk.achievement" : "trk.ach_pct"), W.cell, `${h.id}-${k}`)))}</div>
                </div>
              </div>
            </div>
            <div role="rowgroup" style={{ height: grid.rows.length * ROW_H, position: "relative" }}>
              <div style={{ transform: `translateY(${first * ROW_H}px)` }}>
                {grid.rows.slice(first, last).map((r, i) => (
                  <div key={r.route_id} role="row" aria-rowindex={first + i + 4} data-route={r.route_id} className="flex border-b border-input bg-raised" style={{ height: ROW_H, width }}>
                    {frozen("var(--color-raised, #fff)", r.territory, r.route_name, r.route_code)}
                    {values(pickBrands(r.v, keep))}
                  </div>
                ))}
              </div>
            </div>
            <div role="rowgroup" className="sticky bottom-0 z-[3]" style={{ width }}>
              <div role="row" data-testid="trk-total" className="flex border-t-2 border-input" style={{ height: ROW_H, background: TOTAL_BG, color: "rgb(20,20,20)" }}>
                {frozen(TOTAL_BG, t("trk.total"), "", "", true)}
                {values(grand, true)}
              </div>
            </div>
          </div>
        </div>
      )}
      <ul className="mt-3 flex flex-wrap gap-x-6 gap-y-1 text-caption text-secondary" data-testid="trk-legend" aria-label={t("trk.table_title")}>
        {(["a", "b", "c", "d"] as const).map((k, i) => (
          <li key={k} className="inline-flex items-center gap-1.5">
            <span aria-hidden="true" className="inline-block h-2.5 w-2.5 rounded-full" style={{ background: BAND_DOT[(["A", "B", "C", "D"] as const)[i]!] }} />
            <strong>{k.toUpperCase()}</strong> {t(`trk.legend.${k}` as never)}
          </li>
        ))}
      </ul>
    </section>
  );
}
