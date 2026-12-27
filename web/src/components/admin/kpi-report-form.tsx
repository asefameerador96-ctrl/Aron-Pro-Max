"use client";
// The filter box of the KPI Report as on the current portal (D-PORTAL-PARITY-09): the five geography lists, "KPI Month List" and "Get Excel";
// there is no table on the page. The file is read with fetch so a refusal shows the portal's own box and the filters stay as they are.
import { useRef, useState, type ReactNode } from "react";
import { useI18n } from "@/components/i18n-provider";
import { ErrorBox } from "@/components/target-set/dialogs";
import { tk } from "@/lib/i18n/messages-kpi-payout";

const LEVELS = ["wing", "division", "territory", "house", "zone"] as const;

export function KpiReportForm({ months, children }: { months: readonly { month: string; name: string }[]; /** The geography lists. */ children: ReactNode }) {
  const { locale } = useI18n();
  const form = useRef<HTMLFormElement>(null);
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState(false);

  async function download() {
    const f = new FormData(form.current!);
    const q = new URLSearchParams();
    for (const k of ["month", ...LEVELS]) {
      const v = f.get(k);
      if (typeof v === "string" && v !== "") q.set(k, v);
    }
    setBusy(true);
    try {
      const res = await fetch(`/api/bff/kpi-payout/xlsx?${q}`, { credentials: "same-origin" });
      if (!res.ok) throw new Error(String(res.status));
      const a = document.createElement("a");
      a.href = URL.createObjectURL(await res.blob());
      a.download = /filename="([^"]+)"/.exec(res.headers.get("content-disposition") ?? "")?.[1] ?? "KPI Report List.xlsx";
      a.click();
      URL.revokeObjectURL(a.href);
    } catch {
      setFailed(true);
    }
    setBusy(false);
  }

  return (
    <>
      <form ref={form} className="vp-filter vp-filter-wide" aria-label={tk(locale, "kr.title")} onSubmit={(e) => { e.preventDefault(); void download(); }} data-testid="kr-filter">
        <div className="vp-fields">
          {children}
          <label className="vp-item">
            <span className="vp-label">{tk(locale, "kr.month")}</span>
            <select name="month" required defaultValue="" className="vp-control" data-testid="kr-month">
              <option value="" disabled>{tk(locale, "kr.select_month")}</option>
              {months.map((m) => (<option key={m.month} value={m.month}>{m.name}</option>))}
            </select>
          </label>
        </div>
        <div className="vp-actions">
          <button type="submit" data-shade="2" className="vp-btn vp-btn-excel" disabled={busy} aria-busy={busy} data-testid="kr-excel">{tk(locale, "kr.excel")}</button>
        </div>
      </form>
      {failed ? <ErrorBox text={tk(locale, "kr.failed")} onClose={() => setFailed(false)} /> : null}
    </>
  );
}
