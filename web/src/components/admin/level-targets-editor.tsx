"use client";
// Wing, division, territory and zone targets (lane target-portal-2, D-TARGET-PORTAL-10..13): a draft the maker builds line by line, from a CSV or
// XLSX file (read in the browser) or by copying the previous month; the server previews every line (nothing is saved), and the commit carries the
// preview hash, so exactly the previewed content is saved. States: empty draft, working (busy), offline, error, long Bangla (wrapping cells).
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useState, useSyncExternalStore } from "react";
import { useI18n } from "@/components/i18n-provider";
import type { Problem } from "@/contract/types";
import type { MessageKey } from "@/lib/i18n";
import {
  COLUMN_KEYS, LEVELS, PRODUCT_LEVELS, UNITS, copyFromPrevious, draftSignature, memoOf, parseLevelSheet, problemKey, quantityOf, rowKey, templateCells, toRows, warningKey,
  type DraftLine, type Level, type Lookups, type LevelTarget, type ProductLevel, type SheetIssue, type Unit, HEADERS,
} from "@/lib/admin/level-targets";
import { Field, inputClass } from "./kit/field";
import { ReasonField, REASON_MIN_LENGTH } from "./kit/reason-field";
import { callOp } from "./sheet-import";

const MAX_FILE = 5 * 1024 * 1024;
const SHOWN = 100;

interface Issue {
  row: number;
  column: string;
  code: string;
}
interface Preview {
  rows: number;
  inserted: number;
  updated: number;
  unchanged: number;
  errors: Issue[];
  errors_truncated?: boolean;
  warnings: Issue[];
  content_sha256: string;
}
interface Saved {
  status?: string;
  approval_request_id?: number;
  rows?: number;
  inserted?: number;
  updated?: number;
}

function subscribeOnline(cb: () => void) {
  window.addEventListener("online", cb);
  window.addEventListener("offline", cb);
  return () => {
    window.removeEventListener("online", cb);
    window.removeEventListener("offline", cb);
  };
}

export function LevelTargetsEditor({ month, lookups, previous, previousMonth }: { month: string; lookups: Lookups; previous: LevelTarget[]; previousMonth: string }) {
  const { t, problem, number } = useI18n();
  const router = useRouter();
  const [lines, setLines] = useState<DraftLine[]>([]);
  const [batch, setBatch] = useState(() => crypto.randomUUID());
  const [preview, setPreview] = useState<{ data: Preview; signature: string } | null>(null);
  const [reason, setReason] = useState("");
  const [reasonError, setReasonError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const online = useSyncExternalStore(subscribeOnline, () => navigator.onLine, () => true);
  const [banner, setBanner] = useState<{ ok: boolean; text: string } | null>(null);
  const [fileIssues, setFileIssues] = useState<SheetIssue[]>([]);
  const [saved, setSaved] = useState<Saved | null>(null);
  const [inputKey, setInputKey] = useState(0);
  const [form, setForm] = useState({ level: "wing" as Level, scope: "", plevel: "sku" as ProductLevel, product: "", qty: "", unit: "", memo: "" });

  /** Any change to the draft is a new batch and drops the preview: the commit must carry exactly what was previewed. */
  function change(next: DraftLine[]) {
    setLines(next);
    setPreview(null);
    setSaved(null);
    setBanner(null);
    setBatch(crypto.randomUUID());
  }
  const merge = (base: DraftLine[], add: DraftLine[]) => {
    const map = new Map(base.map((l) => [rowKey(l), l]));
    for (const l of add) map.set(rowKey(l), l);
    return [...map.values()];
  };

  function addLine() {
    const scope = lookups.scopes[form.level][form.scope.trim()];
    const product = form.plevel === "sku" ? lookups.skus[form.product.trim()] : lookups.brands[form.product.trim()];
    if (!scope) return setBanner({ ok: false, text: `${t("ltg.field.scope")}: ${t("ltg.problem.unknown_scope")}` });
    if (!product) return setBanner({ ok: false, text: `${t("ltg.field.product")}: ${t("ltg.problem.unknown_product")}` });
    const qty = quantityOf(form.qty);
    if (qty === null) return setBanner({ ok: false, text: `${t("ltg.field.quantity")}: ${t("ltg.problem.invalid_quantity")}` });
    const memo = memoOf(form.memo);
    if (memo === null) return setBanner({ ok: false, text: `${t("ltg.field.memo")}: ${t("ltg.problem.invalid_memo")}` });
    const unit = (form.unit || ("unit" in product ? product.unit : "stick")) as Unit;
    change(merge(lines, [{ scope_type: form.level, scope_id: scope.id, product_level: form.plevel, product_id: product.id, std_target: qty, std_unit: unit, memo_target: memo, scope_code: form.scope.trim(), product_code: form.product.trim() }]));
    setForm((f) => ({ ...f, qty: "", memo: "" }));
  }

  async function onFile(file: File | undefined) {
    setFileIssues([]);
    setBanner(null);
    if (!file) return;
    const csv = /\.csv$/i.test(file.name);
    if (!csv && !/\.xlsx$/i.test(file.name)) return setBanner({ ok: false, text: t("ltg.upload_bad_type") });
    if (file.size > MAX_FILE) return setBanner({ ok: false, text: t("ltg.upload_too_big") });
    try {
      let cells: unknown[][];
      if (csv) cells = (await import("@/lib/admin/csv")).parseCsv(await file.text());
      else cells = (await (await import("read-excel-file/browser")).readSheet(file)) as unknown[][];
      const parsed = parseLevelSheet(cells, lookups);
      if (parsed.issues.length) {
        setFileIssues(parsed.issues);
        return setBanner({ ok: false, text: t("ltg.upload_problems", { n: number(parsed.issues.length) }) });
      }
      change(merge(lines, parsed.lines));
      setBanner({ ok: true, text: t("ltg.upload_loaded", { n: number(parsed.lines.length) }) });
    } catch {
      setBanner({ ok: false, text: t("ltg.upload_read_failed") });
    } finally {
      setInputKey((k) => k + 1);
    }
  }

  async function downloadTemplate() {
    const { default: writeExcelFile } = await import("write-excel-file/browser");
    const blob = await writeExcelFile(templateCells().map((r) => r.map((value) => ({ value })))).toBlob();
    const a = document.createElement("a");
    a.href = URL.createObjectURL(blob);
    a.download = "level-targets-template.xlsx";
    a.click();
    URL.revokeObjectURL(a.href);
  }

  function copy() {
    const { lines: copied, skipped } = copyFromPrevious(previous, lookups);
    if (copied.length === 0) return setBanner({ ok: false, text: t("ltg.copy_none", { month: previousMonth }) });
    change(merge(lines, copied));
    setBanner({ ok: true, text: `${t("ltg.copy_done", { n: number(copied.length) })}${skipped ? ` ${t("ltg.copy_skipped", { n: number(skipped) })}` : ""}` });
  }

  async function runPreview() {
    setBusy(true);
    setBanner(null);
    const sig = draftSignature(lines);
    const r = await callOp("level-targets.validate", { batch_uuid: batch, month, rows: toRows(lines), dry_run: true });
    setBusy(false);
    if (!r.ok) return setBanner({ ok: false, text: serverProblem(r.problem) });
    setPreview({ data: r.data as Preview, signature: sig });
  }

  async function save() {
    if (!preview || preview.data.errors.length > 0) return;
    if (draftSignature(lines) !== preview.signature) return setBanner({ ok: false, text: t("ltg.preview_stale") });
    if (Array.from(reason.trim()).length < REASON_MIN_LENGTH) return setReasonError(t("admin.reason.too_short"));
    setReasonError(null);
    setBusy(true);
    setBanner(null);
    const r = await callOp("level-targets.commit", { batch_uuid: batch, month, rows: toRows(lines), preview_sha256: preview.data.content_sha256 }, reason.trim());
    setBusy(false);
    if (!r.ok) {
      const mismatch = r.status === 409 && (r.problem as { errors?: { pointer?: string }[] }).errors?.some((e) => e.pointer === "body.preview_sha256");
      return setBanner({ ok: false, text: mismatch ? t("ltg.mismatch") : serverProblem(r.problem) });
    }
    const d = (r.data ?? {}) as Saved;
    setSaved(d);
    setBanner({ ok: true, text: d.status === "pending_approval" ? t("ltg.saved_pending", { n: number(lines.length) }) : t("ltg.saved", { n: number(lines.length) }) });
    setLines([]);
    setPreview(null);
    setReason("");
    setBatch(crypto.randomUUID());
    router.refresh();
  }

  function serverProblem(p: Partial<Problem>): string {
    const errs = (p as { errors?: { code?: string }[] }).errors;
    const first = errs?.[0]?.code;
    return first && first !== "check_failed" ? t(problemKey(first) as MessageKey) : problem(p.code);
  }

  const levelOf = (k: string) => t(`ltg.level.${k}` as MessageKey);
  const stale = preview !== null && draftSignature(lines) !== preview.signature;
  const readyToSave = preview !== null && !stale && preview.data.errors.length === 0;
  const issueRows: [string, SheetIssue][] = fileIssues.slice(0, SHOWN).map((i, n) => [String(n), i]);

  return (
    <div className="space-y-4" data-testid="ltg-editor">
      {!online ? <p role="status" data-testid="ltg-offline" className="rounded border border-amber-300 bg-amber-50 px-3 py-2 text-sm text-amber-900">{t("ltg.offline")}</p> : null}

      <section className="space-y-2" aria-labelledby="ltg-copy-h">
        <h3 id="ltg-copy-h" className="text-base font-semibold">{t("ltg.copy_title")}</h3>
        <p className="min-w-0 break-words text-sm text-slate-600">{t("ltg.copy_intro", { month: previousMonth, target: month })}</p>
        <button type="button" onClick={copy} disabled={busy} className="rounded border border-slate-300 px-3 py-1.5 text-sm" data-testid="ltg-copy">{t("ltg.copy_button", { month: previousMonth })}</button>
      </section>

      <section className="space-y-2" aria-labelledby="ltg-up-h">
        <h3 id="ltg-up-h" className="text-base font-semibold">{t("ltg.upload_title")}</h3>
        <p className="min-w-0 break-words text-sm text-slate-600">{t("ltg.upload_intro", { columns: Object.values(HEADERS).join(", ") })}</p>
        <div className="flex flex-wrap items-center gap-3">
          <input key={inputKey} aria-label={t("ltg.upload_file")} data-testid="ltg-file" type="file" accept=".xlsx,.csv,text/csv,application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" onChange={(e) => void onFile(e.target.files?.[0])} className={inputClass} />
          <button type="button" onClick={() => void downloadTemplate()} className="text-sm underline" data-testid="ltg-template">{t("ltg.upload_template")}</button>
        </div>
        {issueRows.length > 0 ? (
          <div className="max-h-64 overflow-auto" data-testid="ltg-file-issues">
            <table className="w-full text-left text-sm">
              <thead><tr><th className="px-2 py-1">{t("ltg.col.row")}</th><th className="px-2 py-1">{t("ltg.col.column")}</th><th className="px-2 py-1">{t("ltg.col.problem")}</th></tr></thead>
              <tbody>
                {issueRows.map(([k, i]) => (
                  <tr key={k} className="border-t border-slate-200"><td className="px-2 py-1">{number(i.row)}</td><td className="px-2 py-1">{t((COLUMN_KEYS[i.column] ?? "ltg.col.column") as MessageKey)}</td><td className="min-w-0 break-words px-2 py-1">{t(problemKey(i.code) as MessageKey)}</td></tr>
                ))}
              </tbody>
            </table>
          </div>
        ) : null}
      </section>

      <section className="space-y-2" aria-labelledby="ltg-add-h">
        <h3 id="ltg-add-h" className="text-base font-semibold">{t("ltg.add_line")}</h3>
        <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
          <Field label={t("ltg.field.level")} htmlFor="ltg-level">
            <select id="ltg-level" className={inputClass} value={form.level} onChange={(e) => setForm({ ...form, level: e.target.value as Level })}>{LEVELS.map((l) => <option key={l} value={l}>{levelOf(l)}</option>)}</select>
          </Field>
          <Field label={t("ltg.field.scope")} htmlFor="ltg-scope"><input id="ltg-scope" className={inputClass} value={form.scope} onChange={(e) => setForm({ ...form, scope: e.target.value })} maxLength={40} list="ltg-scope-codes" /></Field>
          <datalist id="ltg-scope-codes">{Object.entries(lookups.scopes[form.level]).map(([code, v]) => <option key={code} value={code}>{v.name}</option>)}</datalist>
          <Field label={t("ltg.field.plevel")} htmlFor="ltg-plevel">
            <select id="ltg-plevel" className={inputClass} value={form.plevel} onChange={(e) => setForm({ ...form, plevel: e.target.value as ProductLevel })}>{PRODUCT_LEVELS.map((l) => <option key={l} value={l}>{t(`ltg.plevel.${l}` as MessageKey)}</option>)}</select>
          </Field>
          <Field label={t("ltg.field.product")} htmlFor="ltg-product"><input id="ltg-product" className={inputClass} value={form.product} onChange={(e) => setForm({ ...form, product: e.target.value })} maxLength={40} list="ltg-product-codes" /></Field>
          <datalist id="ltg-product-codes">{Object.entries(form.plevel === "sku" ? lookups.skus : lookups.brands).map(([code, v]) => <option key={code} value={code}>{v.name}</option>)}</datalist>
          <Field label={t("ltg.field.quantity")} htmlFor="ltg-qty"><input id="ltg-qty" className={inputClass} inputMode="decimal" value={form.qty} onChange={(e) => setForm({ ...form, qty: e.target.value })} maxLength={16} /></Field>
          <Field label={t("ltg.field.unit")} htmlFor="ltg-unit">
            <select id="ltg-unit" className={inputClass} value={form.unit} onChange={(e) => setForm({ ...form, unit: e.target.value })}><option value="" />{UNITS.map((u) => <option key={u} value={u}>{t(`ltg.unit.${u}` as MessageKey)}</option>)}</select>
          </Field>
          <Field label={t("ltg.field.memo")} htmlFor="ltg-memo"><input id="ltg-memo" className={inputClass} inputMode="numeric" value={form.memo} onChange={(e) => setForm({ ...form, memo: e.target.value })} maxLength={7} /></Field>
        </div>
        <button type="button" onClick={addLine} disabled={busy} className="rounded border border-slate-300 px-3 py-1.5 text-sm" data-testid="ltg-add">{t("ltg.add_line")}</button>
      </section>

      <section className="space-y-2" aria-labelledby="ltg-draft-h">
        <h3 id="ltg-draft-h" className="text-base font-semibold">{t("ltg.draft_title")}</h3>
        {lines.length === 0 ? (
          <p data-testid="ltg-draft-empty" className="rounded border border-dashed border-slate-300 p-4 text-center text-sm text-slate-600">{t("ltg.draft_empty")}</p>
        ) : (
          <>
            <p className="text-sm text-slate-600" data-testid="ltg-draft-count">{t("ltg.draft_count", { n: number(lines.length) })}</p>
            <div className="max-h-96 overflow-auto">
              <table className="w-full text-left text-sm" data-testid="ltg-draft">
                <thead><tr><th className="px-2 py-1">{t("ltg.col.level")}</th><th className="px-2 py-1">{t("ltg.col.scope")}</th><th className="px-2 py-1">{t("ltg.col.product")}</th><th className="px-2 py-1 text-right">{t("ltg.col.quantity")}</th><th className="px-2 py-1">{t("ltg.col.unit")}</th><th className="px-2 py-1 text-right">{t("ltg.col.memo")}</th><th className="px-2 py-1" /></tr></thead>
                <tbody>
                  {lines.map((l) => (
                    <tr key={rowKey(l)} className="border-t border-slate-200">
                      <td className="px-2 py-1">{levelOf(l.scope_type)}</td>
                      <td className="min-w-0 break-words px-2 py-1">{l.scope_code}</td>
                      <td className="min-w-0 break-words px-2 py-1">{t(`ltg.plevel.${l.product_level}` as MessageKey)} {l.product_code}</td>
                      <td className="px-2 py-1 text-right">{l.std_target}</td>
                      <td className="px-2 py-1">{t(`ltg.unit.${l.std_unit}` as MessageKey)}</td>
                      <td className="px-2 py-1 text-right">{number(l.memo_target)}</td>
                      <td className="px-2 py-1"><button type="button" className="text-sm underline" onClick={() => change(lines.filter((x) => rowKey(x) !== rowKey(l)))}>{t("ltg.remove")}</button></td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            <button type="button" className="text-sm underline" onClick={() => change([])} data-testid="ltg-clear">{t("ltg.clear")}</button>
          </>
        )}
      </section>

      {preview ? (
        <section className="space-y-2" aria-labelledby="ltg-prev-h" data-testid="ltg-preview">
          <h3 id="ltg-prev-h" className="text-base font-semibold">{t("ltg.preview_title")}</h3>
          <p className="text-sm">{t("ltg.preview_summary", { rows: number(preview.data.rows), inserted: number(preview.data.inserted), updated: number(preview.data.updated), unchanged: number(preview.data.unchanged) })}</p>
          {preview.data.errors.length > 0 ? <p role="alert" className="text-sm text-red-800">{t("ltg.preview_errors", { n: number(preview.data.errors.length) })}{preview.data.errors_truncated ? ` ${t("ltg.preview_errors_more")}` : ""}</p> : <p role="status" className="text-sm text-green-800">{t("ltg.preview_ok")}</p>}
          {stale ? <p role="alert" className="text-sm text-red-800" data-testid="ltg-stale">{t("ltg.preview_stale")}</p> : null}
          <IssueTable issues={[...preview.data.errors.map((i) => ({ ...i, kind: "error" as const })), ...preview.data.warnings.map((i) => ({ ...i, kind: "warning" as const }))].slice(0, SHOWN)} />
        </section>
      ) : null}

      {banner ? <p role={banner.ok ? "status" : "alert"} className={`min-w-0 break-words text-sm ${banner.ok ? "text-green-800" : "text-red-800"}`} data-testid="ltg-banner">{banner.text}</p> : null}
      {saved?.approval_request_id ? <Link href={`/admin/approvals/${saved.approval_request_id}`} className="text-sm underline" data-testid="ltg-open-request">{t("ltg.open_request")}</Link> : null}
      {busy ? <p role="status" className="text-sm text-slate-600">{t("ltg.loading")}</p> : null}

      {readyToSave ? <ReasonField id="ltg-reason" value={reason} onChange={setReason} error={reasonError} /> : null}
      <div className="flex flex-wrap gap-3">
        <button type="button" onClick={() => void runPreview()} disabled={busy || !online || lines.length === 0} className="rounded border border-slate-300 px-3 py-1.5 text-sm disabled:opacity-50" data-testid="ltg-preview-btn">{t("ltg.preview_button")}</button>
        <button type="button" onClick={() => void save()} disabled={busy || !online || !readyToSave} className="rounded bg-brand-700 px-3 py-1.5 text-sm text-white disabled:opacity-50" data-testid="ltg-save">{t("ltg.save_button")}</button>
      </div>
    </div>
  );
}

function IssueTable({ issues }: { issues: (Issue & { kind: "error" | "warning" })[] }) {
  const { t, number } = useI18n();
  if (issues.length === 0) return null;
  return (
    <div className="max-h-64 overflow-auto" data-testid="ltg-issues">
      <table className="w-full text-left text-sm">
        <thead><tr><th className="px-2 py-1">{t("ltg.col.row")}</th><th className="px-2 py-1">{t("ltg.col.column")}</th><th className="px-2 py-1">{t("ltg.col.problem")}</th></tr></thead>
        <tbody>
          {issues.map((i, n) => (
            <tr key={`${i.kind}${n}`} className={`border-t border-slate-200 ${i.kind === "error" ? "text-red-800" : "text-slate-700"}`}>
              <td className="px-2 py-1">{number(i.row)}</td>
              <td className="px-2 py-1">{t((COLUMN_KEYS[i.column] ?? "ltg.col.column") as MessageKey)}</td>
              <td className="min-w-0 break-words px-2 py-1">{t((i.kind === "error" ? problemKey(i.code) : warningKey(i.code)) as MessageKey)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
