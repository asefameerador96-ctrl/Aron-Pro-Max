"use client";
// Approve, reject or withdraw one approval request (D-APPROVAL-CORE-05). One whitelisted operation per click through the team-op proxy;
// the decision uuid is made once per attempt-set (a retry after a lost answer reuses it, so the server answers the stored decision) and
// renewed after a success. A rejection needs a comment of 10 to 500 characters; the API judges level, scope and separation of duties.
import { useRouter } from "next/navigation";
import { useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import type { Problem } from "@/contract/types";
import { checkComment, COMMENT_MAX } from "@/lib/admin/approvals";

interface Props {
  requestId: number;
  rowVersion: number;
  canDecide: boolean;
  canWithdraw: boolean;
  /** The caller made the request: a note explains why the buttons are absent. */
  isMaker: boolean;
  pending: boolean;
}

export function ApprovalActions({ requestId, rowVersion, canDecide, canWithdraw, isMaker, pending }: Props) {
  const { t, problem } = useI18n();
  const router = useRouter();
  const [comment, setComment] = useState("");
  const [busy, setBusy] = useState(false);
  const [decisionUuid, setDecisionUuid] = useState(() => crypto.randomUUID());
  const [msg, setMsg] = useState<{ kind: "ok" | "error"; text: string } | null>(null);

  async function send(op: "approval.decide" | "approval.withdraw", body: Record<string, unknown>, version: number | undefined, okText: string) {
    setBusy(true);
    setMsg(null);
    try {
      const res = await fetch("/api/bff/team-op", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        credentials: "same-origin",
        body: JSON.stringify({ op, params: { request_id: String(requestId) }, body, ...(comment.trim() ? { reason: comment.trim() } : {}), ...(version !== undefined ? { version } : {}) }),
      });
      const data = (await res.json().catch(() => ({}))) as Partial<Problem>;
      if (res.ok) {
        setMsg({ kind: "ok", text: okText });
        setComment("");
        setDecisionUuid(crypto.randomUUID());
        router.refresh();
      } else setMsg({ kind: "error", text: problem(data.code) });
    } catch {
      setMsg({ kind: "error", text: t("error.network") });
    } finally {
      setBusy(false);
    }
  }

  function decide(decision: "approve" | "reject") {
    if (checkComment(decision, comment) !== "ok") {
      setMsg({ kind: "error", text: t("appr.act.comment_short") });
      return;
    }
    void send("approval.decide", { decision, decision_uuid: decisionUuid }, rowVersion, decision === "approve" ? t("appr.act.approved") : t("appr.act.rejected"));
  }

  if (!pending) return null;
  return (
    <section className="space-y-3" data-testid="approval-actions" aria-live="polite">
      {canDecide ? (
        <>
          <label className="block text-sm">
            <span className="font-medium">{t("appr.act.comment")}</span>
            <textarea value={comment} onChange={(e) => setComment(e.target.value)} rows={3} maxLength={COMMENT_MAX} className="mt-1 w-full rounded border border-slate-300 px-2 py-1.5 text-body" data-testid="decision-comment" aria-describedby="comment-hint" />
            <span id="comment-hint" className="block text-secondary">{t("appr.act.comment_hint")}</span>
          </label>
          <div className="flex flex-wrap gap-2">
            <button type="button" disabled={busy} onClick={() => decide("approve")} className="rounded-full bg-brand-600 px-4 py-2 text-sm font-semibold text-white hover:bg-brand-700 disabled:opacity-50" data-testid="approve">
              {t("appr.act.approve")}
            </button>
            <button type="button" disabled={busy} onClick={() => decide("reject")} className="rounded-full border border-[var(--danger)] px-4 py-2 text-sm font-semibold text-danger-on-container hover:bg-[color-mix(in_srgb,var(--danger)_10%,transparent)] disabled:opacity-50" data-testid="reject">
              {t("appr.act.reject")}
            </button>
          </div>
          <p className="text-secondary text-sm">{t("appr.act.applied_note")}</p>
        </>
      ) : isMaker ? (
        <p className="text-secondary" data-testid="maker-note">{t("appr.act.maker_note")}</p>
      ) : (
        <p className="text-secondary" data-testid="cannot-note">{t("appr.act.cannot")}</p>
      )}
      {canWithdraw ? (
        <button type="button" disabled={busy} onClick={() => void send("approval.withdraw", {}, undefined, t("appr.act.withdrawn_ok"))} className="rounded-full border border-slate-300 px-4 py-2 text-sm text-slate-800 hover:bg-slate-100 disabled:opacity-50" data-testid="withdraw">
          {t("appr.act.withdraw")}
        </button>
      ) : null}
      {msg ? (
        <p role={msg.kind === "error" ? "alert" : "status"} data-testid={msg.kind === "error" ? "action-error" : "action-ok"} className={msg.kind === "error" ? "text-danger-on-container" : "text-success-on-container"}>
          {msg.text}
        </p>
      ) : null}
    </section>
  );
}
