"use client";
// The on-screen grid of Set Target (lane portal-familiarity, D-PORTAL-FAM-04; the current portal's "Apply opens a grid to type
// targets by route and save"): one row per route, one column per variant of the chosen product type, a box per cell. Under each
// box stand last month's target and sale. Save sends every typed cell of every product type as ONE submission (source `grid`),
// through the same check-then-submit as the Excel upload; a box left empty is no target, a typed 0 clears the cell.
import { useRouter } from "next/navigation";
import { useMemo, useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import { MAX_QTY_BASE, wholeOf, type SetRow } from "@/lib/admin/territory-targets";
import { cellKey, type TargetGrid } from "@/lib/admin/territory-target-grid";
import { submitTargetRows, type TargetIssue } from "@/lib/admin/territory-target-submit";
import { isTpKey, tp } from "@/lib/i18n/messages-targets-parity";

export function TerritoryTargetGrid({ territoryId, month, grid }: { territoryId: number; month: string; grid: TargetGrid }) {
  const { t, locale, number } = useI18n();
  const router = useRouter();
  const categories = useMemo(() => [...new Set(grid.variants.map((v) => v.category))], [grid.variants]);
  const [category, setCategory] = useState(categories[0] ?? "");
  const [values, setValues] = useState<Record<string, string>>(() => Object.fromEntries(Object.entries(grid.cells).filter(([, c]) => c.qty !== null).map(([k, c]) => [k, String(c.qty)])));
  const [batch, setBatch] = useState(() => crypto.randomUUID());
  const [busy, setBusy] = useState(false);
  const [issues, setIssues] = useState<(TargetIssue & { label: string })[]>([]);
  const [banner, setBanner] = useState<{ ok: boolean; text: string } | null>(null);
  const variants = grid.variants.filter((v) => v.category === category);
  const bad = (k: string) => (values[k] ?? "").trim() !== "" && wholeOf(values[k], MAX_QTY_BASE) === null;

  function set(k: string, v: string) {
    setValues((old) => ({ ...old, [k]: v }));
    setBanner(null);
    setIssues([]);
    setBatch(crypto.randomUUID());
  }

  async function save() {
    const rows: SetRow[] = [];
    const labels: string[] = [];
    for (const r of grid.routes)
      for (const v of grid.variants) {
        const raw = (values[cellKey(r.code, v.id)] ?? "").trim();
        if (raw === "") continue;
        const qty = wholeOf(raw, MAX_QTY_BASE);
        if (qty === null) return setBanner({ ok: false, text: t("pf.tgt.bad_value", { route: r.code, variant: v.name }) });
        rows.push({ route_code: r.code, variant_id: v.id, qty_base: qty });
        labels.push(`${r.code} · ${v.name}`);
      }
    if (rows.length === 0) return setBanner({ ok: false, text: t("pf.tgt.no_values") });
    setBusy(true);
    setBanner(null);
    setIssues([]);
    const r = await submitTargetRows({ batch_uuid: batch, territory_id: territoryId, month, rows }, "grid");
    setBusy(false);
    if (r.kind === "ok") {
      setBanner({ ok: true, text: r.data.replayed ? tp(locale, "tts.replayed") : r.data.status === "approved" ? tp(locale, "tts.applied") : tp(locale, "tts.submitted") });
      setBatch(crypto.randomUUID());
      router.refresh();
    } else if (r.kind === "rows") {
      setIssues(r.issues.map((i) => ({ ...i, label: i.row === 0 ? month : (labels[i.row - 1] ?? String(i.row)) })));
      setBanner({ ok: false, text: t("pf.tgt.rows_refused") });
    } else setBanner({ ok: false, text: r.kind === "network" ? tp(locale, "tts.network") : tp(locale, "tts.failed", { code: r.code }) });
  }

  const problemText = (code: string) => {
    const key = `tts.problem.${code}`;
    return tp(locale, isTpKey(key) ? key : "tts.problem.generic");
  };
  const box = "w-24 rounded border border-slate-300 bg-white px-2 py-1 text-end text-sm tabular-nums";

  if (grid.routes.length === 0 || grid.variants.length === 0) return <p className="text-sm text-slate-600" data-testid="tgrid-empty">{t("pf.tgt.grid_empty")}</p>;
  return (
    <section className="space-y-3" data-testid="tgrid" aria-live="polite">
      <div className="flex flex-wrap items-end gap-3">
        <label className="text-sm text-slate-700">
          <span className="mb-1 block">{t("pf.tgt.product_type")}</span>
          <select value={category} onChange={(e) => setCategory(e.target.value)} className="rounded border border-slate-300 bg-white px-2 py-1.5 text-sm" data-testid="tgrid-category">
            {categories.map((c) => (
              <option key={c} value={c}>
                {c}
              </option>
            ))}
          </select>
        </label>
        <p className="max-w-prose text-sm text-slate-600">{t("pf.tgt.grid_hint")}</p>
      </div>
      <div className="glass-data max-h-[70dvh] overflow-auto" tabIndex={0} role="region" aria-label={t("pf.tgt.grid_caption")}>
        <table className="text-table" data-testid="tgrid-table">
          <caption className="sr-only">{t("pf.tgt.grid_caption")}</caption>
          <thead>
            <tr>
              <th scope="col" className="sticky start-0 z-10 bg-raised px-3 text-start text-label text-secondary">{t("pf.tgt.route")}</th>
              {variants.map((v) => (
                <th key={v.id} scope="col" className="whitespace-nowrap px-2 text-end text-label text-secondary">
                  {v.name}
                  <span className="block text-caption font-normal">{v.unit}</span>
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {grid.routes.map((r) => (
              <tr key={r.code}>
                <th scope="row" className="sticky start-0 z-10 bg-raised px-3 py-2 text-start align-top font-normal">
                  <span className="block text-body-strong">{r.code}</span>
                  <span className="block text-caption text-secondary">{r.name}</span>
                  <span className="block text-caption text-secondary">{r.sr}</span>
                </th>
                {variants.map((v) => {
                  const k = cellKey(r.code, v.id);
                  const c = grid.cells[k];
                  return (
                    <td key={v.id} className="px-2 py-2 text-end align-top">
                      <input value={values[k] ?? ""} onChange={(e) => set(k, e.target.value)} inputMode="numeric" aria-label={`${r.code} ${v.name}`} aria-invalid={bad(k) || undefined} className={`${box} ${bad(k) ? "border-[var(--danger)]" : ""}`} data-testid={`tgrid-${r.code}-${v.id}`} />
                      <span className="block text-caption text-secondary tabular-nums">
                        {number(c?.lastTarget ?? 0)} / {number(c?.lastSale ?? 0)}
                      </span>
                    </td>
                  );
                })}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <button type="button" disabled={busy} onClick={() => void save()} className="rounded bg-brand-600 px-4 py-1.5 text-sm font-semibold text-white hover:bg-brand-700 disabled:opacity-50" data-testid="tgrid-save">
        {t("pf.tgt.save")}
      </button>
      {issues.length > 0 ? (
        <ul role="alert" className="list-disc ps-5 text-sm text-danger-on-container" data-testid="tgrid-issues">
          {issues.slice(0, 200).map((i, n) => (
            <li key={`${i.row}-${i.code}-${n}`}>
              {i.label}: {problemText(i.code)}
            </li>
          ))}
        </ul>
      ) : null}
      {banner ? (
        <p role={banner.ok ? "status" : "alert"} data-testid={banner.ok ? "tgrid-ok" : "tgrid-error"} className={banner.ok ? "text-success-on-container" : "text-danger-on-container"}>
          {banner.text}
        </p>
      ) : null}
    </section>
  );
}
