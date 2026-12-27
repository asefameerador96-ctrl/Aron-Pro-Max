"use client";
// Target > Set Target, the current portal's "Target Settings" (lane portal-parity): Wing, Division, Territory and the month in the blue panel;
// "Apply" opens the grid to type the target of each route and variant, "Download Sample" gives the same grid as a workbook, and the
// "Upload Excel Panel Section" reads the filled workbook, shows it and saves it. Both ways send every route and variant with the hash of the grid.
import { useRouter } from "next/navigation";
import { useRef, useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import { Icon } from "@/components/kit/icons";
import { GeoFilter } from "@/components/reports/geo-filter";
import { MonthField } from "@/components/reports/month-field";
import type { Problem } from "@/contract/types";
import { META_SHEET, readBook, rowsToSend, typedFromSet, type BookIssue, type Grid, type Typed } from "@/lib/admin/target-grid";
import { submitTargetRows, type TargetIssue } from "@/lib/admin/territory-target-submit";
import { geoOf, MONTH_RE, pickedRows, type AllocationRow } from "@/lib/admin/territory-targets";
import { isTpKey, tp, type TpKey } from "@/lib/i18n/messages-targets-parity";
import { emptySelection } from "@/lib/reports/geo-cascade";
import { ErrorBox, Loading, SuccessNote, TargetWindow } from "./dialogs";
import { TargetTable } from "./target-grid-table";

const MAX_BYTES = 5 * 1024 * 1024;
const MAX_LISTED = 30;

export async function fetchGrid(territoryId: number, month: string): Promise<{ grid: Grid } | { code: string | null }> {
  try {
    const res = await fetch(`/api/bff/territory-targets/grid?territory_id=${territoryId}&month=${month}`, { credentials: "same-origin", cache: "no-store" });
    const json = (await res.json().catch(() => ({}))) as { data?: Grid } & Partial<Problem>;
    return res.ok && json.data ? { grid: json.data } : { code: json.code ?? "ERR_INTERNAL" };
  } catch {
    return { code: null };
  }
}

interface Work {
  territory: AllocationRow["territory"];
  month: string;
  /** `typing`: opened with Apply; `book`: read for an uploaded workbook. */
  grid: Grid;
}

export function TargetSettings({ rows, month }: { rows: AllocationRow[]; month: string }) {
  const { locale, problem } = useI18n();
  const router = useRouter();
  const t = (key: TpKey, vars?: Record<string, string | number>) => tp(locale, key, vars);
  const form = useRef<HTMLFormElement>(null);
  const file = useRef<HTMLInputElement>(null);
  const [work, setWork] = useState<Work | null>(null);
  const [typed, setTyped] = useState<Typed>({});
  const [book, setBook] = useState<{ name: string; work: Work; typed: Typed; issues: BookIssue[] } | null>(null);
  const [preview, setPreview] = useState(false);
  const [refused, setRefused] = useState<string[]>([]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [done, setDone] = useState<string | null>(null);
  const open = rows.filter((r) => r.can_submit);

  /** The one territory and the month of the panel, or null after saying what is missing. */
  function choice(): { row: AllocationRow; month: string } | null {
    const f = new FormData(form.current!);
    const val = (k: string) => String(f.get(k) ?? "");
    const picked = pickedRows(open, { wing: val("wing"), division: val("division"), territory: val("territory") });
    const m = val("month");
    if (!MONTH_RE.test(m) || picked.length === 0) return setError(t("tgt.none_open")), null;
    if (picked.length > 1) return setError(t("tgt.pick_one")), null;
    return { row: picked[0]!, month: m };
  }
  async function load(c: { row: AllocationRow; month: string }): Promise<Work | null> {
    const r = await fetchGrid(c.row.territory.id, c.month);
    if ("grid" in r) return { territory: c.row.territory, month: c.month, grid: r.grid };
    setError(r.code === null ? t("tgt.network") : problem(r.code));
    return null;
  }

  async function apply() {
    const c = choice();
    if (!c) return;
    setBusy(true);
    setRefused([]);
    setWork(null);
    const w = await load(c);
    setBusy(false);
    if (!w) return;
    setWork(w);
    setTyped(typedFromSet(w.grid));
  }
  function sample() {
    const c = choice();
    if (!c) return;
    const a = document.createElement("a");
    a.href = `/api/bff/territory-targets/template?territory_id=${c.row.territory.id}&month=${c.month}`;
    a.download = "";
    a.click();
  }
  async function pickFile(f: File) {
    setBook(null);
    setRefused([]);
    if (!/\.xlsx$/i.test(f.name)) return setError(t("tgt.bad_type"));
    if (f.size > MAX_BYTES) return setError(t("tgt.too_big"));
    const c = choice();
    if (!c) return;
    setBusy(true);
    const w = await load(c);
    if (w) {
      try {
        const { readSheet } = await import("read-excel-file/browser");
        const [cells, meta] = [(await readSheet(f)) as unknown[][], (await readSheet(f, META_SHEET).catch(() => [])) as unknown[][]];
        setBook({ name: f.name, work: w, ...readBook(cells, meta, w.grid) });
      } catch {
        setError(t("tgt.read_failed"));
      }
    }
    setBusy(false);
  }

  const said = (i: TargetIssue, w: Work, sent: { route_code: string }[]) => {
    const code = i.route ?? sent[i.row - 1]?.route_code ?? "";
    const route = w.grid.routes.find((r) => r.code === code)?.name ?? code;
    const key = `tgt.p.${i.code}`;
    return isTpKey(key) ? t(key, { route }) : t("tgt.p.generic", { route: route || w.territory.name, code: i.code });
  };
  async function save(w: Work, values: Typed, source: "grid" | "excel") {
    const { rows: sent, issues } = rowsToSend(w.grid, values);
    if (issues.length > 0) return setRefused(issues.slice(0, MAX_LISTED).map((i) => t("tgt.bad_value", { route: i.row, column: i.column })));
    if (!sent.some((r) => r.qty_base > 0)) return setRefused([t("tgt.x.no_target")]);
    setBusy(true);
    setRefused([]);
    const out = await submitTargetRows({ batch_uuid: crypto.randomUUID(), territory_id: w.territory.id, month: w.month, rows: sent, grid_sha256: w.grid.grid_sha256 }, source);
    setBusy(false);
    if (out.kind === "ok") {
      const noSr = (out.data.warnings ?? []).map((x) => w.grid.routes.find((r) => r.code === x.route_code)?.name ?? x.route_code);
      setDone(noSr.length > 0 ? `${t("tgt.created")}. ${t("tgt.no_sr", { routes: noSr.join(", ") })}` : t("tgt.created"));
      setPreview(false);
      setBook(null);
      setWork(null);
      if (file.current) file.current.value = "";
      return router.refresh();
    }
    if (out.kind === "network") return setRefused([t("tgt.network")]);
    if (out.kind === "rows") return setRefused(out.issues.slice(0, MAX_LISTED).map((i) => said(i, w, sent)));
    const key = `tgt.p.${out.detail ?? ""}`;
    setRefused([isTpKey(key) ? t(key) : problem(out.code)]);
  }

  const bookLines = book ? book.issues.slice(0, MAX_LISTED).map((i) => t(`tgt.x.${i.code}`, { row: i.row ?? "", column: i.column ?? "" })) : [];
  const box = (list: string[], more: boolean) =>
    list.length > 0 ? (
      <div role="alert" className="vp-problems" data-testid="target-problems">
        <ul>{list.map((x) => <li key={x}>{x}</li>)}</ul>
        {more ? <p>{t("tgt.more_issues")}</p> : null}
      </div>
    ) : null;
  const returned = rows.filter((r) => r.reject_reason);

  return (
    <>
      <form ref={form} className="vp-filter" aria-label={t("tgt.panel")} onSubmit={(e) => { e.preventDefault(); void apply(); }} data-testid="target-filter">
        <div className="vp-fields vp-fields-3">
          <GeoFilter tree={geoOf(rows)} locked={[]} free={["wing", "division", "territory"]} initial={emptySelection()} initialRoutes={[]} routes={false} ownZones={[]} />
        </div>
        <div className="vp-target-row">
          <div className="vp-target-month">
            <span className="vp-label">{t("tgt.month")} :-</span>
            <MonthField value={month} required label={t("tgt.month")} testId="target-month" />
          </div>
          <button type="submit" className="vp-btn vp-btn-data" disabled={busy} data-testid="target-apply">{t("tgt.apply")}</button>
          <button type="button" className="vp-btn vp-btn-sample" onClick={sample} data-testid="target-sample">{t("tgt.download_sample")}</button>
        </div>
      </form>
      {returned.map((r) => (
        <p key={r.territory.id} role="status" className="text-sm text-danger-on-container" data-testid={`target-returned-${r.territory.id}`}>
          {r.territory.name}: {t("tgt.returned", { reason: r.reject_reason ?? "" })}
        </p>
      ))}
      <details className="vp-upload" data-testid="target-upload">
        <summary><span>{t("tgt.upload_panel")}</span></summary>
        <div className="vp-upload-body">
          <input ref={file} type="file" accept=".xlsx" className="sr-only" tabIndex={-1} aria-label={t("tgt.upload")} onChange={(e) => { const f = e.target.files?.[0]; if (f) void pickFile(f); e.target.value = ""; }} data-testid="target-file" />
          <button type="button" className="vp-btn vp-btn-blue" disabled={busy} onClick={() => file.current?.click()} data-testid="target-upload-btn"><Icon name="upload" size={16} />{t("tgt.upload")}</button>
          {book ? <span className="text-caption" data-testid="target-file-name">{book.name}</span> : null}
          {book ? <button type="button" className="vp-btn vp-btn-blue vp-btn-wide" onClick={() => { setRefused([]); setPreview(true); }} data-testid="target-view-excel"><Icon name="eye" size={16} />{t("tgt.view_excel")}</button> : null}
        </div>
      </details>
      {busy && !work && !preview ? <Loading /> : null}
      {work ? (
        work.grid.routes.length === 0 || work.grid.variants.length === 0 ? (
          <p data-testid="target-grid-empty">{t("tgt.grid_empty")}</p>
        ) : (
          <section className="space-y-3" data-testid="target-grid">
            <h2 className="text-[15px] font-bold text-(--vp-ink)">{work.grid.target_name}</h2>
            {preview ? null : box(refused, false)}
            <TargetTable grid={work.grid} typed={typed} onType={onTypeOf(setTyped)} view="full" fixed={["route", "sr"]} sticky={2} caption={t("tgt.grid")} />
            <div className="vp-actions"><button type="button" className="vp-btn vp-btn-red" disabled={busy} onClick={() => void save(work, typed, "grid")} data-testid="target-save">{t("tgt.save")}</button></div>
          </section>
        )
      ) : null}
      {preview && book ? (
        <TargetWindow
          title={t("tgt.excel_data")}
          round
          testId="target-excel"
          onClose={() => setPreview(false)}
          footer={<button type="button" className="vp-btn vp-btn-red" disabled={busy || book.issues.length > 0} onClick={() => void save(book.work, book.typed, "excel")} data-testid="target-excel-save">{t("tgt.save")}</button>}
        >
          {box(bookLines.length > 0 ? bookLines : refused, book.issues.length > MAX_LISTED)}
          <TargetTable grid={book.work.grid} typed={book.typed} view="full" fixed={["wing", "division", "territory", "house", "zone", "route"]} sticky={0} caption={t("tgt.excel_data")} />
        </TargetWindow>
      ) : null}
      {error ? <ErrorBox text={error} onClose={() => setError(null)} /> : null}
      {done ? <SuccessNote text={done} onClose={() => setDone(null)} /> : null}
    </>
  );
}

const onTypeOf = (set: (f: (t: Typed) => Typed) => void) => (id: string, value: string) => set((t) => ({ ...t, [id]: value }));
