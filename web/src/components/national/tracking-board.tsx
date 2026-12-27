"use client";
// The route-by-brand grid of the Daily Tracking page (portal capture 2026-12-05): a div grid, not a table. Three frozen columns (Territory 90,
// Route Name 110, Route Code 70 px), then six sub-columns of 90 px per brand under a dark-blue header of three 28 px levels; the body is
// virtualised (only the rows in view are drawn), one pinned bold TOTAL row at the bottom, a brand multi-select and the Excel button above.
import { useMemo, useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import { Icon } from "@/components/kit/icons";
import type { Schemas } from "@/contract/types";
import { achText, BAND_DOT, bandOfBp, pickBrands, unpackValues, whole, windowOf, type Band, type PackedRow } from "@/lib/tracking/format";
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

export function TrackingBoard({ grid, rows, excelQuery }: { grid: Pick<Schemas["TrackingGrid"], "brands" | "total">; /** From `packRow`. */ rows: PackedRow[]; excelQuery: string }) {
  const { t, locale } = useI18n();
  const [picked, setPicked] = useState<string[]>([]);
  const [top, setTop] = useState(0);
  const keep = useMemo(() => {
    const idx = grid.brands.map((_, i) => i);
    return picked.length === 0 ? idx : idx.filter((i) => picked.includes(String(grid.brands[i]!.id)));
  }, [grid.brands, picked]);
  const heads = keep.map((i) => grid.brands[i]!);
  const width = FROZEN + heads.length * 6 * W.cell;
  const { first, last } = windowOf(rows.length, top, VIEW_H - 3 * HEAD_H - ROW_H, ROW_H);
  const grand = pickBrands(grid.total, keep);
  const brandIds = picked.length === 0 ? [] : keep.map((i) => grid.brands[i]!.id);

  const cell = (n: number, key: string, bold = false) => (
    <div key={key} role="gridcell" className={`trk-cell flex items-center justify-center px-2 tabular-nums ${bold ? "font-bold" : ""}`} style={{ width: W.cell, minWidth: W.cell, height: "100%" }}>
      {whole(locale, n)}
    </div>
  );
  const pct = (bp: number, key: string, bold = false) => (
    <div key={key} role="gridcell" className={`trk-cell flex items-center justify-center whitespace-nowrap px-2 tabular-nums ${bold ? "font-bold" : ""}`} style={{ width: W.cell, minWidth: W.cell, height: "100%" }}>
      {achText(locale, bp)}
      {bp >= 0 ? <Dot band={bandOfBp(bp)} label={t("trk.below_info")} /> : null}
    </div>
  );
  const values = (v: readonly number[], bold = false) =>
    heads.flatMap((h, b) => [cell(v[b * 6]!, `${h.id}-st`, bold), cell(v[b * 6 + 1]!, `${h.id}-sa`, bold), pct(v[b * 6 + 2]!, `${h.id}-sp`, bold), cell(v[b * 6 + 3]!, `${h.id}-mt`, bold), cell(v[b * 6 + 4]!, `${h.id}-ma`, bold), pct(v[b * 6 + 5]!, `${h.id}-mp`, bold)]);
  const frozen = (bg: string, a: string, b: string, c: string, bold = false) => (
    <>
      <div role="gridcell" className={`trk-cell sticky z-[2] flex items-center truncate px-2 ${bold ? "font-bold" : ""}`} style={{ left: 0, width: W.territory, minWidth: W.territory, background: bg, height: "100%" }} title={a}>{a}</div>
      <div role="gridcell" className={`trk-cell sticky z-[2] flex items-center truncate px-2 ${bold ? "font-bold" : ""}`} style={{ left: W.territory, width: W.name, minWidth: W.name, background: bg, height: "100%" }} title={b}>{b}</div>
      <div role="gridcell" className={`trk-cell sticky z-[2] flex items-center justify-center truncate px-2 tabular-nums ${bold ? "font-bold" : ""}`} style={{ left: W.territory + W.name, width: W.code, minWidth: W.code, background: bg, height: "100%" }} title={c}>{c}</div>
    </>
  );
  const headCell = (text: string, w: number, key: string, extra = "") => (
    <div key={key} role="columnheader" className={`flex items-center justify-center border-b border-r border-white/70 px-1 text-center text-[12px] leading-tight text-white ${extra}`} style={{ width: w, minWidth: w, height: HEAD_H, background: HEAD_BG }}>
      {text}
    </div>
  );

  return (
    <section aria-labelledby="trk-table-title" className="min-w-0 max-w-full" data-testid="trk-table-card">
      <div className="trk-panel"><div className="trk-panel-in">
      <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
        <h2 id="trk-table-title" className="trk-title">{t("trk.table_title")}</h2>
        <div className="no-print flex items-center gap-2">
          <div className="trk-brand">
            <MultiSelect testId="trk-brand-select" label={t("trk.brand")} options={grid.brands.map((b) => ({ id: String(b.id), name: b.name }))} value={picked} onChange={setPicked} allText={t("trk.all_brands")} someText={(n) => t("trk.n_brands", { n })} clearLabel={t("nat.f.clear")} searchLabel={t("nat.f.search")} noneText={t("nat.f.none_found")} />
          </div>
          <a href={`/api/bff/tracking/xlsx?${excelQuery}${brandIds.length > 0 ? `&brands=${brandIds.join(",")}` : ""}`} download data-testid="trk-download" aria-label={t("trk.download")} title={t("trk.download")} className="trk-download">
            <svg aria-hidden="true" viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round"><path d="M12 4v11M8 11l4 4 4-4M4 15v4h16v-4" /></svg>
          </a>
        </div>
      </div>
      {rows.length === 0 ? (
        <p className="py-8 text-center text-secondary" data-testid="trk-empty">{t("trk.empty")}</p>
      ) : (
        <div className="trk-grid relative overflow-auto" style={{ height: Math.min(VIEW_H, 3 * HEAD_H + (rows.length + 1) * ROW_H + 18) }} onScroll={(e) => setTop(e.currentTarget.scrollTop)} role="grid" aria-label={t("trk.grid_label")} aria-rowcount={rows.length + 4} aria-colcount={3 + heads.length * 6} data-testid="trk-grid" tabIndex={0}>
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
            <div role="rowgroup" style={{ height: rows.length * ROW_H, position: "relative" }}>
              <div style={{ transform: `translateY(${first * ROW_H}px)` }}>
                {rows.slice(first, last).map(([id, territory, name, code, sparse], i) => (
                  <div key={id} role="row" aria-rowindex={first + i + 4} data-route={id} className="trk-row flex" style={{ height: ROW_H, width }}>
                    {frozen("var(--vp-surface)", territory, name, code)}
                    {values(pickBrands(unpackValues(sparse, grid.brands.length), keep))}
                  </div>
                ))}
              </div>
            </div>
            <div role="rowgroup" className="sticky bottom-0 z-[3]" style={{ width }}>
              <div role="row" data-testid="trk-total" className="flex" style={{ height: ROW_H, background: TOTAL_BG, color: "rgb(20,20,20)" }}>
                {frozen(TOTAL_BG, t("trk.total"), "", "", true)}
                {values(grand, true)}
              </div>
            </div>
          </div>
        </div>
      )}
      </div></div>
      <ul className="trk-legend" data-testid="trk-legend" aria-label={t("trk.table_title")}>
        {(["a", "b", "c", "d"] as const).map((k) => (
          <li key={k} data-tone={k}>
            <span aria-hidden="true" className="trk-badge">{k.toUpperCase()}</span>
            {t(`trk.legend.${k}` as never)}
          </li>
        ))}
      </ul>
    </section>
  );
}
