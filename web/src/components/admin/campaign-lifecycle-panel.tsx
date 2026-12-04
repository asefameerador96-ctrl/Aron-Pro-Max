"use client";
// Lifecycle of a campaign (lane promo-portal): publish (submit), pause, resume, end early (or discard a draft) and clone, each with a mandatory
// reason of 10 to 500 characters and one request_uuid per submission, re-sent on a retry of the same change. The server decides whether a move is
// allowed (the approval policy, maker is not checker, the period): a refusal shows its sentence; this panel only offers what the phase allows.
import { useRef, useState } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useI18n } from "@/components/i18n-provider";
import { Banner } from "@/components/kit/banner";
import { Button } from "@/components/kit/button";
import type { Problem } from "@/contract/types";
import type { MessageKey } from "@/lib/i18n";
import { campaignErrorKey, REASON_MAX, REASON_MIN, CODE_PATTERN, type CampaignAction, type CampaignPhase } from "@/lib/admin/campaigns";
import { nextAttempt } from "@/lib/admin/offers";
import { Field, inputClass } from "./kit/field";
import { ReasonField } from "./kit/reason-field";

type Props = {
  campaignId: number;
  phase: CampaignPhase;
  moves: CampaignAction[];
  approvalRequestId: number | null;
  madeByYou: boolean;
};

const CLONE_CODE = /^[A-Za-z0-9][A-Za-z0-9_-]{0,33}$/;
const DAY = /^\d{4}-\d{2}-\d{2}$/;

export function CampaignLifecyclePanel({ campaignId, phase, moves, approvalRequestId, madeByYou }: Props) {
  const { t, problem } = useI18n();
  const router = useRouter();
  const [open, setOpen] = useState<CampaignAction | null>(null);
  const [reason, setReason] = useState("");
  const [clone, setClone] = useState({ code: "", valid_from: "", valid_to: "" });
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [busy, setBusy] = useState(false);
  const [banner, setBanner] = useState<{ tone: "danger" | "success"; text: string } | null>(null);
  const attempt = useRef<{ key: string; uuid: string } | null>(null);

  const label = (m: CampaignAction): string => (m === "end" && phase === "draft" ? t("camp.life.end_draft") : t(`camp.life.${m}` as MessageKey));

  async function submit(e: React.FormEvent) {
    e.preventDefault();
    if (!open) return;
    const found: Record<string, string> = {};
    const len = Array.from(reason.trim()).length;
    if (len < REASON_MIN) found.reason = t("camp.err.reason_short");
    else if (len > REASON_MAX) found.reason = t("camp.err.reason_long");
    if (open === "clone") {
      if (!CLONE_CODE.test(clone.code.trim()) || !CODE_PATTERN.test(clone.code.trim())) found.code = t("camp.err.code");
      if (!DAY.test(clone.valid_from)) found.valid_from = t("camp.err.date");
      if (!DAY.test(clone.valid_to)) found.valid_to = t("camp.err.date");
      else if (DAY.test(clone.valid_from) && clone.valid_to < clone.valid_from) found.valid_to = t("camp.err.period");
    }
    setErrors(found);
    if (Object.keys(found).length > 0) return;
    const body = open === "clone" ? { code: clone.code.trim(), valid_from: clone.valid_from, valid_to: clone.valid_to, reason: reason.trim() } : { reason: reason.trim() };
    attempt.current = nextAttempt(attempt.current, `${open}:${JSON.stringify(body)}`);
    setBusy(true);
    setBanner(null);
    try {
      const res = await fetch(`/api/bff/admin/campaigns/${campaignId}/${open}`, { method: "POST", headers: { "Content-Type": "application/json" }, credentials: "same-origin", body: JSON.stringify({ ...body, request_uuid: attempt.current.uuid }) });
      const data = (await res.json().catch(() => ({}))) as { id?: number } & Partial<Problem>;
      if (res.ok) {
        const done = open;
        attempt.current = null;
        setOpen(null);
        setReason("");
        if (done === "clone" && data.id) {
          router.push(`/admin/campaigns/${data.id}?saved=clone`);
          router.refresh();
          return;
        }
        setBanner({ tone: "success", text: t(`camp.life.done_${done}` as MessageKey) });
        router.refresh();
        return;
      }
      const first = (data.errors ?? [])[0] as { code?: string } | undefined;
      const sentence = res.status === 403 && first?.code === "maker_is_checker" ? t("camp.srv.maker_is_checker") : first?.code ? t(campaignErrorKey(first.code)) : problem(data.code);
      setBanner({ tone: "danger", text: sentence });
    } catch {
      setBanner({ tone: "danger", text: t("error.network") });
    } finally {
      setBusy(false);
    }
  }

  if (moves.length === 0 && phase !== "pending") return null;
  return (
    <section className="glass-card space-y-3 p-(--card-pad)" aria-labelledby="cl-h" data-testid="campaign-lifecycle">
      <h2 id="cl-h" className="text-heading text-primary">{t("camp.life.heading")}</h2>
      {banner ? <Banner tone={banner.tone} role={banner.tone === "danger" ? "alert" : "status"} testId="campaign-lifecycle-banner">{banner.text}</Banner> : null}
      {phase === "pending" ? (
        <p className="text-body text-secondary" data-testid="cl-pending">
          {t("camp.life.pending_note")}{" "}
          {approvalRequestId ? <Link href={`/admin/approvals/${approvalRequestId}`} className="text-body-strong text-accent underline">{t("camp.detail.approval_open", { id: approvalRequestId })}</Link> : null}
        </p>
      ) : null}
      {madeByYou && moves.includes("submit") ? <p role="note" className="text-body text-secondary" data-testid="cl-maker">{t("camp.detail.made_by_you")}</p> : null}
      {open === null ? (
        <div className="flex flex-wrap gap-3">
          {moves.map((m) => (
            <Button key={m} type="button" variant={m === "submit" ? "primary" : m === "end" ? "destructive" : "secondary"} onClick={() => { setOpen(m); setErrors({}); }} testId={`cl-${m}`}>{label(m)}</Button>
          ))}
        </div>
      ) : (
        <form onSubmit={submit} noValidate className="space-y-3" data-testid="cl-form">
          <p className="text-caption text-secondary" data-testid="cl-note">{open === "clone" ? t("camp.life.clone_hint") : t(`camp.life.note_${open === "resume" ? "pause" : open}` as MessageKey)}</p>
          {open === "clone" ? (
            <div className="grid gap-3 md:grid-cols-3">
              <Field label={t("camp.form.code")} htmlFor="cl-code" required hint={t("camp.form.code_hint")} error={errors.code}>
                <input id="cl-code" value={clone.code} onChange={(ev) => setClone({ ...clone, code: ev.target.value })} maxLength={34} className={inputClass} autoComplete="off" />
              </Field>
              <Field label={t("camp.form.valid_from")} htmlFor="cl-from" required error={errors.valid_from}>
                <input id="cl-from" type="date" value={clone.valid_from} onChange={(ev) => setClone({ ...clone, valid_from: ev.target.value })} className={inputClass} />
              </Field>
              <Field label={t("camp.form.valid_to")} htmlFor="cl-to" required error={errors.valid_to}>
                <input id="cl-to" type="date" value={clone.valid_to} onChange={(ev) => setClone({ ...clone, valid_to: ev.target.value })} className={inputClass} />
              </Field>
            </div>
          ) : null}
          <ReasonField id="cl-reason" value={reason} onChange={setReason} error={errors.reason} />
          <div className="flex flex-wrap gap-3">
            <Button type="submit" variant={open === "end" ? "destructive" : "primary"} aria-disabled={busy || undefined} testId="cl-confirm">{busy ? t("camp.form.saving") : t(`camp.life.confirm_${open}` as MessageKey)}</Button>
            <Button type="button" variant="text" onClick={() => { setOpen(null); setErrors({}); }}>{t("camp.life.cancel")}</Button>
          </div>
        </form>
      )}
    </section>
  );
}
