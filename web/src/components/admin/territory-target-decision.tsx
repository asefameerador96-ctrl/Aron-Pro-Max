"use client";
// Approve or reject one territory target from Target Approve List (lane portal-familiarity, D-PORTAL-FAM-04). One whitelisted
// operation through the team-op proxy (`approval.decide`), the same call the generic approval page makes: the API judges the
// level, the reach and that the maker does not decide. Approving asks nothing; rejecting needs a reason of 10 to 500 characters.
import { useRouter } from "next/navigation";
import { useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import type { Problem } from "@/contract/types";
import { checkComment, COMMENT_MAX } from "@/lib/admin/approvals";

/** `canDecide` comes from the API per row; after a decision the page reloads with it false and only the result line stays. */
export function TerritoryTargetDecision({ requestId, rowVersion, canDecide }: { requestId: number; rowVersion: number; canDecide: boolean }) {
  const { t, problem } = useI18n();
  const router = useRouter();
  const [reason, setReason] = useState("");
  const [busy, setBusy] = useState(false);
  const [decisionUuid, setDecisionUuid] = useState(() => crypto.randomUUID());
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null);

  async function decide(decision: "approve" | "reject") {
    const comment = reason.trim();
    if (decision === "reject" && checkComment("reject", comment) !== "ok") return setMsg({ ok: false, text: t("pf.tgt.reason_short") });
    setBusy(true);
    setMsg(null);
    try {
      const res = await fetch("/api/bff/team-op", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        credentials: "same-origin",
        body: JSON.stringify({ op: "approval.decide", params: { request_id: String(requestId) }, body: { decision, decision_uuid: decisionUuid }, version: rowVersion, ...(decision === "reject" ? { reason: comment } : {}) }),
      });
      const data = (await res.json().catch(() => ({}))) as Partial<Problem>;
      if (res.ok) {
        setMsg({ ok: true, text: t(decision === "approve" ? "pf.tgt.approved_ok" : "pf.tgt.rejected_ok") });
        setReason("");
        setDecisionUuid(crypto.randomUUID());
        router.refresh();
      } else setMsg({ ok: false, text: problem(data.code) });
    } catch {
      setMsg({ ok: false, text: t("error.network") });
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="space-y-3" aria-live="polite">
      {canDecide ? (
      <section className="space-y-3" data-testid="tappr-actions">
      <label className="block text-sm">
        <span className="font-medium">{t("pf.tgt.reject_reason")}</span>
        <textarea value={reason} onChange={(e) => setReason(e.target.value)} rows={2} maxLength={COMMENT_MAX} className="mt-1 w-full rounded border border-slate-300 px-2 py-1.5 text-body" data-testid="tappr-reason" />
      </label>
      <div className="flex flex-wrap gap-2">
        <button type="button" disabled={busy} onClick={() => void decide("approve")} className="rounded-full bg-brand-600 px-4 py-2 text-sm font-semibold text-white hover:bg-brand-700 disabled:opacity-50" data-testid="tappr-approve">
          {t("pf.tgt.approve")}
        </button>
        <button type="button" disabled={busy} onClick={() => void decide("reject")} className="rounded-full border border-[var(--danger)] px-4 py-2 text-sm font-semibold text-danger-on-container hover:bg-[color-mix(in_srgb,var(--danger)_10%,transparent)] disabled:opacity-50" data-testid="tappr-reject">
          {t("pf.tgt.reject")}
        </button>
      </div>
      </section>
      ) : null}
      {msg ? (
        <p role={msg.ok ? "status" : "alert"} data-testid={msg.ok ? "tappr-ok" : "tappr-error"} className={msg.ok ? "text-success-on-container" : "text-danger-on-container"}>
          {msg.text}
        </p>
      ) : null}
    </div>
  );
}
