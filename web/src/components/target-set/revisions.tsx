"use client";
// Target > Target Revise List, the current portal's "Target Revise Panel" (lane portal-parity): the revise requests of approved targets. Each
// level approves or rejects the request that waits for it; after the last approval the TSO may delete the target and set it again.
import { useRouter } from "next/navigation";
import { useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import type { Schemas } from "@/contract/types";
import { isTpKey, tp } from "@/lib/i18n/messages-targets-parity";
import { decideRequest } from "./approvals";
import { ErrorBox, SuccessNote, SureBox } from "./dialogs";

type Revision = Schemas["TerritoryTargetRevision"];

export function TargetRevisions({ items }: { items: Revision[] }) {
  const { locale, problem } = useI18n();
  const router = useRouter();
  const [ask, setAsk] = useState<{ item: Revision; decision: "approve" | "reject" } | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [done, setDone] = useState<string | null>(null);
  const word = (key: string) => (isTpKey(key) ? tp(locale, key) : "");

  async function decide() {
    if (!ask) return;
    setBusy(true);
    const code = await decideRequest(ask.item.approval_request_id!, ask.item.approval_row_version!, ask.decision, ask.decision === "reject" ? tp("en", "tgt.a.no_note") : "");
    setBusy(false);
    setAsk(null);
    if (code) setError(problem(code));
    else setDone(tp(locale, ask.decision === "approve" ? "tgt.r.approved_ok" : "tgt.r.rejected_ok"));
    router.refresh();
  }
  return (
    <>
      <div className="overflow-x-auto">
        <table className="vp-table vp-table-mid vp-table-left w-full" data-testid="trev-table">
          <caption className="sr-only">{word("tgt.r.status")}</caption>
          <thead><tr>{(["tgt.r.region", "tgt.r.area", "tgt.c.territory", "tgt.r.approval", "tgt.r.status", "tgt.a.action"] as const).map((k) => <th key={k} scope="col">{tp(locale, k)}</th>)}</tr></thead>
          <tbody>
            {items.map((r) => (
              <tr key={r.id} data-testid={`trev-row-${r.territory.id}`}>
                <td>{r.wing.name}</td>
                <td>{r.division.name}</td>
                <td>{r.territory.name}</td>
                <td>{word(`tgt.r.by_${r.approved_level}`)}</td>
                <td>{word(r.status === "pending_approval" ? `tgt.r.wait_${r.current_level}` : `tgt.r.${r.status}`)}</td>
                <td>
                  {r.can_decide ? (
                    <span className="vp-row-actions">
                      <button type="button" className="vp-chip-btn" data-tone="green" onClick={() => setAsk({ item: r, decision: "approve" })} data-testid={`trev-approve-${r.territory.id}`}>{tp(locale, "tgt.a.approve")}</button>
                      <button type="button" className="vp-chip-btn" data-tone="red" onClick={() => setAsk({ item: r, decision: "reject" })} data-testid={`trev-reject-${r.territory.id}`}>{tp(locale, "tgt.a.reject")}</button>
                    </span>
                  ) : null}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {ask ? <SureBox text={tp(locale, ask.decision === "approve" ? "tgt.r.approve_ask" : "tgt.r.reject_ask")} tone={ask.decision === "approve" ? "good" : "bad"} busy={busy} onYes={() => void decide()} onNo={() => setAsk(null)} /> : null}
      {error ? <ErrorBox text={error} onClose={() => setError(null)} /> : null}
      {done ? <SuccessNote text={done} onClose={() => setDone(null)} /> : null}
    </>
  );
}
