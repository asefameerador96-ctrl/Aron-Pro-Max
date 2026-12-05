"use client";
// "Upload Excel Panel Section" of Set Target (lanes targets-parity and portal-familiarity, D-PORTAL-FAM-04): download the sample
// of the territory and month, fill it, choose the file, press Upload. One step, as on the current portal: the browser reads the
// sheet and shows its problems at once; Upload asks the server to check every row and, when nothing is wrong, submits the same
// rows (the submission carries the hash of the check, so what is submitted is what was checked). No written reason is asked.
// One batch uuid per file: a retry after a lost answer replays, it never makes a second submission.
import { useRouter } from "next/navigation";
import { useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import { parseTerritorySheet, type ParsedSet, type SetResult } from "@/lib/admin/territory-targets";
import { submitTargetRows, type TargetIssue } from "@/lib/admin/territory-target-submit";
import { isTpKey, tp, type TpKey } from "@/lib/i18n/messages-targets-parity";

const MAX_FILE = 5 * 1024 * 1024;

interface Territory {
  id: number;
  code: string;
  name: string;
}

export function TerritoryTargetUpload({ territory, month }: { territory: Territory; month: string }) {
  const { locale, number, t: tt } = useI18n();
  const router = useRouter();
  const t = (key: TpKey, vars?: Record<string, string | number>) => tp(locale, key, vars);
  const [parsed, setParsed] = useState<ParsedSet | null>(null);
  const [done, setDone] = useState<SetResult | null>(null);
  const [serverIssues, setServerIssues] = useState<TargetIssue[]>([]);
  const [fileError, setFileError] = useState<string | null>(null);
  const [batch, setBatch] = useState(() => crypto.randomUUID());
  const [busy, setBusy] = useState(false);
  const [banner, setBanner] = useState<{ ok: boolean; text: string } | null>(null);
  const [inputKey, setInputKey] = useState(0);

  function clear() {
    setParsed(null);
    setServerIssues([]);
    setFileError(null);
    setBatch(crypto.randomUUID());
  }

  async function onFile(file: File | undefined) {
    clear();
    setBanner(null);
    setDone(null);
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

  async function upload() {
    if (!parsed || parsed.rows.length === 0 || parsed.issues.length > 0) return;
    setBusy(true);
    setBanner(null);
    setServerIssues([]);
    const r = await submitTargetRows({ batch_uuid: batch, territory_id: territory.id, month, rows: parsed.rows }, "excel");
    setBusy(false);
    if (r.kind === "ok") {
      setDone(r.data);
      setBanner({ ok: true, text: r.data.replayed ? t("tts.replayed") : r.data.status === "approved" ? t("tts.applied") : t("tts.submitted") });
      clear();
      setInputKey((k) => k + 1);
      router.refresh();
    } else if (r.kind === "rows") {
      setServerIssues(r.issues);
      setBanner({ ok: false, text: tt("pf.tgt.rows_refused") });
    } else setBanner({ ok: false, text: r.kind === "network" ? t("tts.network") : t("tts.failed", { code: r.code }) });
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
  const issueTable = (rows: readonly TargetIssue[], testId: string, mapRow: (n: number) => number) => (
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
  const ready = parsed !== null && parsed.issues.length === 0 && parsed.rows.length > 0;

  return (
    <section className="space-y-3" data-testid="tts-upload" aria-live="polite">
      <p className="text-sm text-slate-600">{t("tts.upload_hint")}</p>
      <div className="flex flex-wrap items-end gap-3">
        <a href={`/api/bff/territory-targets/template?territory_id=${territory.id}&month=${month}`} className="rounded border border-slate-300 px-3 py-1.5 text-sm text-slate-800 underline" data-testid="tts-download" download>
          {tt("pf.tgt.download_sample")}
        </a>
        <label className="text-sm text-slate-700">
          <span className="mb-1 block">{t("tts.upload_file")}</span>
          <input key={inputKey} type="file" accept=".xlsx,application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" onChange={(e) => void onFile(e.target.files?.[0])} className="text-sm" data-testid="tts-file" />
        </label>
        <button type="button" disabled={busy || !ready} onClick={() => void upload()} className="rounded bg-brand-600 px-4 py-1.5 text-sm font-semibold text-white hover:bg-brand-700 disabled:opacity-50" data-testid="tts-submit">
          {tt("pf.tgt.upload")}
        </button>
      </div>
      {fileError ? (
        <p role="alert" className="text-sm text-danger-on-container" data-testid="tts-file-error">
          {fileError}
        </p>
      ) : null}
      {parsed && parsed.issues.length > 0 ? issueTable(parsed.issues, "tts-issues", (n) => n) : null}
      {serverIssues.length > 0 ? issueTable(serverIssues, "tts-server-issues", sheetRowOf) : null}
      {banner ? (
        <p role={banner.ok ? "status" : "alert"} data-testid={banner.ok ? "tts-ok" : "tts-error"} className={banner.ok ? "text-success-on-container" : "text-danger-on-container"}>
          {banner.text}
        </p>
      ) : null}
      {done && !done.replayed ? (
        <div className="space-y-1">
          <p className="text-sm" data-testid="tts-summary">
            {t("tts.summary", { name: done.target_name ?? "", rows: number(done.rows), lines: number(done.lines ?? 0), routes: number(done.routes ?? 0), variants: number(done.variants ?? 0), total: number(done.total_qty_base ?? 0) })}
          </p>
          {done.warnings && done.warnings.length > 0 ? (
            <p className="text-sm text-slate-600" data-testid="tts-warnings">
              {t("tts.warning_no_sr", { routes: done.warnings.map((w) => w.route_code).join(", ") })}
            </p>
          ) : null}
        </div>
      ) : null}
    </section>
  );
}
