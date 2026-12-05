"use client";
// The "View" button of a performer row and its "Performer Details" dialog: one row with the three geography names ("-" below the node),
// monthly target, pace target to date, actual month-to-date achievement, achievement % and the month projection (whole numbers with commas,
// the percentage with one decimal).
import { useEffect, useRef, useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import { bpText, type LbNode } from "@/lib/leaderboard/format";
import { whole } from "@/lib/tracking/format";

export function ViewButton({ node }: { node: LbNode }) {
  const { t, locale } = useI18n();
  const [open, setOpen] = useState(false);
  const dlg = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const d = dlg.current;
    if (open && d && !d.open) d.showModal();
  }, [open]);
  const head = ["lb.wing", "lb.division", "lb.territory", "lb.col.monthly_target", "lb.col.pace_target", "lb.col.actual", "lb.col.ach", "lb.col.projection"] as const;
  const cells = [node.wing ?? "-", node.division ?? "-", node.territory ?? "-", whole(locale, node.monthly_target), whole(locale, node.pace_target), whole(locale, node.actual), bpText(locale, node.mtd_bp), node.projection === null ? "-" : whole(locale, node.projection)];
  return (
    <>
      <button type="button" onClick={() => setOpen(true)} aria-label={t("lb.view_aria", { name: node.name })} data-testid={`lb-view-${node.id}`} className="rounded-chip border border-input px-3 py-1 text-caption font-semibold text-accent hover:bg-pressed focus-visible:outline-(length:--focus-w) focus-visible:outline-offset-2 outline-focus">
        {t("lb.view")}
      </button>
      {open ? (
        <dialog ref={dlg} onClose={() => setOpen(false)} aria-labelledby={`lb-dlg-${node.id}`} data-testid="lb-details" className="m-auto w-[min(96vw,64rem)] rounded-card bg-raised p-0 text-primary shadow-card backdrop:bg-black/40">
          <div className="space-y-3 p-5">
            <div>
              <h2 id={`lb-dlg-${node.id}`} className="text-lg font-bold">📊 {t("lb.details_title")}</h2>
              <p className="text-caption text-secondary">{t("lb.details_sub")}</p>
            </div>
            <div className="overflow-x-auto">
              <table className="w-full min-w-[56rem] border-collapse text-caption">
                <thead>
                  <tr>{head.map((k) => <th key={k} scope="col" className="border-b border-input px-2 py-2 text-left font-semibold text-secondary">{t(k)}</th>)}</tr>
                </thead>
                <tbody>
                  <tr>{cells.map((c, i) => <td key={head[i]} className="px-2 py-2 tabular-nums" data-col={i}>{c}</td>)}</tr>
                </tbody>
              </table>
            </div>
            <div className="flex justify-end">
              <button type="button" onClick={() => dlg.current?.close()} data-testid="lb-details-close" className="rounded-chip bg-[rgb(1,82,156)] px-5 py-2 text-body-strong text-white hover:brightness-110 focus-visible:outline-(length:--focus-w) focus-visible:outline-offset-2 outline-focus">
                {t("lb.close")}
              </button>
            </div>
          </div>
        </dialog>
      ) : null}
    </>
  );
}
