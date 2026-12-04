"use client";
// Upload and submit the route-wise target of one territory and month (lane targets-parity, contract 1.61.0). The filled workbook is
// read in the browser; the server previews it (dry run) and the submission carries the hash of that preview, so what is submitted
// is what was shown. One batch uuid per file: a retry after a lost answer replays, it never makes a second submission.
import { useRouter } from "next/navigation";
import { useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import type { Problem } from "@/contract/types";
import { parseTerritorySheet, type ParsedSet, type SetResult } from "@/lib/admin/territory-targets";
import { isTpKey, tp, type TpKey } from "@/lib/i18n/messages-targets-parity";

const MAX_FILE = 5 * 1024 * 1024;
const REASON_MIN = 10;

interface Territory {
  id: number;
  code: string;
  name: string;
}
interface Issue {
  row: number;
  column: string;
  code: string;
}

type Outcome = { ok: true; data: SetResult } | { ok: false; problem: Partial<Problem> & { errors?: { pointer?: string; code?: string }[] } };

async function call(op: "validate" | "commit", body: Record<string, unknown>, reason?: string): Promise<Outcome | null> {
  try {
    const res = await fetch("/api/bff/territory-targets", { method: "POST", headers: { "Content-Type": "application/json" }, credentials: "same-origin", body: JSON.stringify({ op, body, ...(reason ? { reason } : {}) }) });
    const json = (await res.json().catch(() => ({}))) as { data?: SetResult } & Partial<Problem>;
    return res.ok && json.data ? { ok: true, data: json.data } : { ok: false, problem: json };
  } catch {
    return null;
  }
}

const MEMBER_COLUMN: Record<string, string> = { route_code: "route", variant_id: "variant", qty_base: "quantity" };
/** Row errors of a refused submission: `body.rows/<index>/<member>` becomes row (1-based) and column. */
function refusedRows(errors: { pointer?: string; code?: string }[] | undefined): Issue[] {
  const out: Issue[] = [];
  for (const e of errors ?? []) {
    const m = /rows\/(\d+)(?:\/(\w+))?$/.exec(e.pointer ?? "");
    if (m) out.push({ row: Number(m[1]) + 1, column: MEMBER_COLUMN[m[2] ?? ""] ?? "sheet", code: e.code ?? "generic" });
  }
  return out;
}

export function TerritoryTargetUpload({ territories, month }: { territories: readonly Territory[]; month: string }) {
  const { locale, number } = useI18n();
  const router = useRouter();
  const t = (key: TpKey, vars?: Record<string, string | number>) => tp(locale, key, vars);
  const [territoryId, setTerritoryId] = useState<number>(territories[0]?.id ?? 0);
  const [parsed, setParsed] = useState<ParsedSet | null>(null);
  const [preview, setPreview] = useState<SetResult | null>(null);
  const [refused, setRefused] = useState<Issue[]>([]);
  const [fileError, setFileError] = useState<string | null>(null);
  const [batch, setBatch] = useState(() => crypto.randomUUID());
  const [reason, setReason] = useState("");
  const [busy, setBusy] = useState(false);
  const [banner, setBanner] = useState<{ ok: boolean; text: string } | null>(null);
  const [inputKey, setInputKey] = useState(0);

  function clear(keepBanner = false) {
    setParsed(null);
    setPreview(null);
    setRefused([]);
    setFileError(null);
    setBatch(crypto.randomUUID());
    if (!keepBanner) setBanner(null);
  }

  async function onFile(file: File | undefined) {
    clear();
    if (!file) return;
    if (!/\.xlsx$/i.test(file.name)) return setFileError(t("tts.bad_type"));
    if (file.size > MAX_FILE) return setFileError(t("tts.too_big"));
    try {
      const { readSheet } = await import("read-excel-file/browser");
      setParsed(parseTerritorySheet((await readSheet(file)) as unknown[][]));
    } catch {
      setFileError(t("tts.read_failed"));
    }
  }

  const base = () => ({ batch_uuid: batch, territory_id: territoryId, month, rows: parsed!.rows });
  const fail = (o: Outcome | null) => {
    if (o === null) return setBanner({ ok: false, text: t("tts.network") });
    if (o.ok) return;
    setRefused(refusedRows(o.problem.errors));
    setBanner({ ok: false, text: t("tts.failed", { code: o.problem.code ?? "ERR_INTERNAL" }) });
  };

  async function check() {
    if (!parsed || parsed.rows.length === 0 || parsed.issues.length > 0) return;
    setBusy(true);
    setBanner(null);
    setRefused([]);
    const r = await call("validate", base());
    setBusy(false);
    if (r?.ok) setPreview(r.data);
    else fail(r);
  }

  async function submit() {
    if (!parsed || !preview || (preview.errors?.length ?? 0) > 0) return;
    if (Array.from(reason.trim()).length < REASON_MIN) return setBanner({ ok: false, text: t("tts.reason_short") });
    setBusy(true);
    setBanner(null);
    const r = await call("commit", { ...base(), preview_sha256: preview.content_sha256 }, reason.trim());
    setBusy(false);
    if (r?.ok) {
      setBanner({ ok: true, text: r.data.replayed ? t("tts.replayed") : r.data.status === "approved" ? t("tts.applied") : t("tts.submitted") });
      clear(true);
      setReason("");
      setInputKey((k) => k + 1);
      router.refresh();
    } else fail(r);
  }

  const problemText = (code: string) => {
    const key = `tts.problem.${code}`;
    return t(isTpKey(key) ? key : "tts.problem.generic");
  };
  const columnText = (c: string) => {
    const key = `tts.column.${c}`;
    return isTpKey(key) ? t(key) : c;
  };
  const sheetRowOf = (n: number) => (n === 0 ? 1 : (parsed?.sheetRows[n - 1] ?? n));
  const serverIssues: Issue[] = [...(preview?.errors ?? []), ...refused];
  const input = "rounded border border-slate-300 bg-white px-2 py-1.5 text-sm";
  const issueTable = (rows: readonly Issue[], testId: string, mapRow: (n: number) => number) => (
    <div data-testid={testId} role="alert">
      <p className="text-sm font-semibold text-danger-on-container">{t("tts.issues_title")}</p>
      <table className="mt-1 text-sm">
        <thead>
          <tr className="text-left text-slate-600">
            <th className="pr-4">{t("tts.issue_row")}</th>
            <th className="pr-4">{t("tts.issue_column")}</th>
            <th>{t("tts.issue_problem")}</th>
          </tr>
        </thead>
        <tbody>
          {rows.slice(0, 200).map((i, n) => (
            <tr key={`${i.row}-${i.column}-${i.code}-${n}`}>
              <td className="pr-4 tabular-nums">{number(mapRow(i.row))}</td>
              <td className="pr-4">{columnText(i.column)}</td>
              <td>{problemText(i.code)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );

  return (
    <section className="space-y-3" data-testid="tts-upload" aria-live="polite">
      <h2 className="text-body-strong">{t("tts.upload_title")}</h2>
      <p className="text-sm text-slate-600">{t("tts.upload_hint")}</p>
      <div className="flex flex-wrap items-end gap-3">
        <label className="text-sm text-slate-700">
          <span className="mb-1 block">{t("tts.upload_territory")}</span>
          <select
            value={territoryId}
            onChange={(e) => {
              setTerritoryId(Number(e.target.value));
              clear();
              setInputKey((k) => k + 1);
            }}
            className={input}
            data-testid="tts-territory"
          >
            {territories.map((x) => (
              <option key={x.id} value={x.id}>
                {x.code} · {x.name}
              </option>
            ))}
          </select>
        </label>
        <a href={`/api/bff/territory-targets/template?territory_id=${territoryId}&month=${month}`} className="rounded border border-slate-300 px-3 py-1.5 text-sm text-slate-800 underline" data-testid="tts-download" download>
          {t("tts.download")} ({month})
        </a>
        <label className="text-sm text-slate-700">
          <span className="mb-1 block">{t("tts.upload_file")}</span>
          <input key={inputKey} type="file" accept=".xlsx,application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" onChange={(e) => void onFile(e.target.files?.[0])} className="text-sm" data-testid="tts-file" />
        </label>
      </div>
      {fileError ? (
        <p role="alert" className="text-sm text-danger-on-container" data-testid="tts-file-error">
          {fileError}
        </p>
      ) : null}
      {parsed && parsed.issues.length > 0 ? issueTable(parsed.issues, "tts-issues", (n) => n) : null}
      {parsed && parsed.issues.length === 0 && parsed.rows.length > 0 && !preview ? (
        <button type="button" disabled={busy} onClick={() => void check()} className="rounded bg-brand-600 px-3 py-1.5 text-sm font-semibold text-white hover:bg-brand-700 disabled:opacity-50" data-testid="tts-check">
          {t("tts.check")}
        </button>
      ) : null}
      {serverIssues.length > 0 ? issueTable(serverIssues, "tts-server-issues", sheetRowOf) : null}
      {preview ? (
        <div className="space-y-2">
          <p className="text-sm" data-testid="tts-summary">
            {t("tts.summary", { name: preview.target_name ?? "", rows: number(preview.rows), lines: number(preview.lines ?? 0), routes: number(preview.routes ?? 0), variants: number(preview.variants ?? 0), total: number(preview.total_qty_base ?? 0) })}
          </p>
          {preview.warnings && preview.warnings.length > 0 ? (
            <p className="text-sm text-slate-600" data-testid="tts-warnings">
              {t("tts.warning_no_sr", { routes: preview.warnings.map((w) => w.route_code).join(", ") })}
            </p>
          ) : null}
          {(preview.errors?.length ?? 0) === 0 ? (
            <>
              <label className="block text-sm">
                <span className="font-medium">{t("tts.reason")}</span>
                <textarea value={reason} onChange={(e) => setReason(e.target.value)} rows={2} maxLength={500} className="mt-1 w-full rounded border border-slate-300 px-2 py-1.5 text-body" data-testid="tts-reason" />
              </label>
              <button type="button" disabled={busy} onClick={() => void submit()} className="rounded-full bg-brand-600 px-4 py-2 text-sm font-semibold text-white hover:bg-brand-700 disabled:opacity-50" data-testid="tts-submit">
                {t("tts.submit")}
              </button>
            </>
          ) : null}
        </div>
      ) : null}
      {banner ? (
        <p role={banner.ok ? "status" : "alert"} data-testid={banner.ok ? "tts-ok" : "tts-error"} className={banner.ok ? "text-success-on-container" : "text-danger-on-container"}>
          {banner.text}
        </p>
      ) : null}
    </section>
  );
}
