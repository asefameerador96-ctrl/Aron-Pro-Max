"use client";
// Target > Target Allocation Report, the current portal's "Report Target Allocation" (lane portal-parity): Wing, Division, Territory, a date
// range and "Download Excel"; there is no table on the page. A refusal shows the portal's own box, "Error! Something is wrong!".
import { useRef, useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import { DateRange } from "@/components/reports/date-range";
import { GeoFilter } from "@/components/reports/geo-filter";
import { pickedRows, type AllocationRow } from "@/lib/admin/territory-targets";
import { tp } from "@/lib/i18n/messages-targets-parity";
import { emptySelection, type GeoTree } from "@/lib/reports/geo-cascade";
import { ErrorBox } from "./dialogs";

export function AllocationDownload({ rows, tree, from, to }: { rows: Pick<AllocationRow, "wing" | "division" | "territory">[]; tree: GeoTree; from: string; to: string }) {
  const { locale } = useI18n();
  const form = useRef<HTMLFormElement>(null);
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState(false);
  async function download() {
    const f = new FormData(form.current!);
    const val = (k: string) => String(f.get(k) ?? "");
    const picked = pickedRows(rows, { wing: val("wing"), division: val("division"), territory: val("territory") });
    const q = new URLSearchParams({ from: val("from"), to: val("to"), ...(picked.length < rows.length ? { territory_ids: picked.map((r) => r.territory.id).join(",") } : {}) });
    setBusy(true);
    try {
      const res = await fetch(`/api/bff/territory-targets/report?${q}`, { credentials: "same-origin" });
      if (!res.ok) throw new Error(String(res.status));
      const a = document.createElement("a");
      a.href = URL.createObjectURL(await res.blob());
      a.download = /filename="([^"]+)"/.exec(res.headers.get("content-disposition") ?? "")?.[1] ?? "Target Allocation Report.xlsx";
      a.click();
      URL.revokeObjectURL(a.href);
    } catch {
      setFailed(true);
    }
    setBusy(false);
  }
  return (
    <>
      <form ref={form} className="vp-filter vp-filter-panel" aria-label={tp(locale, "tgt.panel")} onSubmit={(e) => { e.preventDefault(); void download(); }} data-testid="target-report-filter">
        <div className="vp-fields vp-fields-3">
          <GeoFilter tree={tree} locked={[]} free={["wing", "division", "territory"]} initial={emptySelection()} initialRoutes={[]} routes={false} ownZones={[]} />
        </div>
        <div className="vp-target-row vp-target-row-report" data-end="">
          <DateRange label={`${tp(locale, "tgt.rep.range")} :-`} from={from} to={to} />
          <button type="submit" data-shade="2" className="vp-btn vp-btn-data" disabled={busy} aria-busy={busy} data-testid="target-report-download">{tp(locale, "tgt.rep.download")}</button>
        </div>
      </form>
      {failed ? <ErrorBox text={tp(locale, "tgt.rep.wrong")} onClose={() => setFailed(false)} /> : null}
    </>
  );
}
