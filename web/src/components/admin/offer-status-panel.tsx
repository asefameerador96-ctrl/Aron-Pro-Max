"use client";
// Status change of a discount programme (setOfferStatus): draft -> active (Super Admin) and active -> inactive ("Ended"), each with
// a mandatory reason of 10 to 500 characters and one request_uuid per submission, re-sent on a retry of the same change.
import { useRef, useState } from "react";
import { useRouter } from "next/navigation";
import { useI18n } from "@/components/i18n-provider";
import { Banner } from "@/components/kit/banner";
import { Button } from "@/components/kit/button";
import type { Problem } from "@/contract/types";
import { nextAttempt, REASON_MIN } from "@/lib/admin/offers";
import { ReasonField } from "./kit/reason-field";

// `madeByYou` (Offer.made_by_you, contract 1.31.0): the caller created or edited this programme, so the server will refuse its activation (maker is not checker); the button is shown disabled with the reason.
export function OfferStatusPanel({ offerId, moves, pastEnd, superOnlyNote, madeByYou = false }: { offerId: number; moves: ("active" | "inactive")[]; pastEnd: boolean; superOnlyNote: boolean; madeByYou?: boolean }) {
  const { t, problem } = useI18n();
  const router = useRouter();
  const [open, setOpen] = useState<"active" | "inactive" | null>(null);
  const [reason, setReason] = useState("");
  const [reasonError, setReasonError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [banner, setBanner] = useState<{ tone: "danger" | "success"; text: string } | null>(null);
  const attempt = useRef<{ key: string; uuid: string } | null>(null);

  async function submit(e: React.FormEvent) {
    e.preventDefault();
    if (!open) return;
    const len = Array.from(reason.trim()).length;
    if (len < REASON_MIN || len > 500) {
      setReasonError(t(len < REASON_MIN ? "disc.err.reason_short" : "disc.err.reason_long"));
      return;
    }
    setReasonError(null);
    const key = `${open}:${reason.trim()}`;
    attempt.current = nextAttempt(attempt.current, key);
    setBusy(true);
    setBanner(null);
    try {
      const res = await fetch(`/api/bff/admin/offers/${offerId}/status`, { method: "POST", headers: { "Content-Type": "application/json" }, credentials: "same-origin", body: JSON.stringify({ request_uuid: attempt.current.uuid, to_status: open, reason: reason.trim() }) });
      const data = (await res.json().catch(() => ({}))) as Partial<Problem>;
      if (res.ok) {
        attempt.current = null;
        setBanner({ tone: "success", text: t(open === "active" ? "disc.status.done_active" : "disc.status.done_inactive") });
        setOpen(null);
        setReason("");
        router.refresh();
        return;
      }
      // 403 with the field code `maker_is_checker`: a stale page (the state changed after it loaded) still ends in the clear refusal
      const makerRefused = res.status === 403 && (data.errors ?? []).some((e) => e.code === "maker_is_checker");
      setBanner({ tone: "danger", text: makerRefused ? t("disc.status.maker_refused") : problem(data.code) });
    } catch {
      setBanner({ tone: "danger", text: t("error.network") });
    } finally {
      setBusy(false);
    }
  }

  if (moves.length === 0 && !superOnlyNote) return null;
  return (
    <section className="glass-card space-y-3 p-(--card-pad)" aria-labelledby="os-h" data-testid="offer-status-panel">
      <h2 id="os-h" className="text-heading text-primary">{t("disc.status.heading")}</h2>
      {banner ? <Banner tone={banner.tone} role={banner.tone === "danger" ? "alert" : "status"} testId="offer-status-banner">{banner.text}</Banner> : null}
      {superOnlyNote ? <p className="text-body text-secondary" data-testid="os-super-only">{t("disc.status.super_only")}</p> : null}
      {moves.includes("active") && madeByYou ? <p role="note" className="text-body text-secondary" data-testid="os-maker">{t("disc.status.maker_checker")}</p> : null}
      {moves.includes("active") && pastEnd ? <p role="note" className="text-body text-secondary" data-testid="os-past">{t("disc.status.past")}</p> : null}
      {open === null ? (
        <div className="flex flex-wrap gap-3">
          {moves.map((m) => (
            <Button key={m} type="button" variant={m === "active" ? "primary" : "secondary"} aria-disabled={m === "active" && (pastEnd || madeByYou) ? true : undefined} onClick={() => { if (!(m === "active" && (pastEnd || madeByYou))) setOpen(m); }} testId={`os-${m}`}>
              {t(m === "active" ? "disc.status.activate" : "disc.status.end")}
            </Button>
          ))}
        </div>
      ) : (
        <form onSubmit={submit} noValidate className="space-y-3" data-testid="os-form">
          <p className="text-caption text-secondary">{t("disc.status.field_note")}</p>
          <ReasonField id="os-reason" value={reason} onChange={setReason} error={reasonError} />
          <div className="flex flex-wrap gap-3">
            <Button type="submit" variant={open === "inactive" ? "destructive" : "primary"} aria-disabled={busy || undefined} testId="os-confirm">{busy ? t("disc.saving") : t(open === "active" ? "disc.status.confirm_activate" : "disc.status.confirm_end")}</Button>
            <Button type="button" variant="text" onClick={() => { setOpen(null); setReasonError(null); }}>{t("disc.status.cancel")}</Button>
          </div>
        </form>
      )}
    </section>
  );
}
