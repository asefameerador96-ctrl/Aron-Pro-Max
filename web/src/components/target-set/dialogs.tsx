"use client";
// The windows of the target pages as the current portal draws them (lane portal-parity): a titled window with a round blue ×, the "Are you
// sure?" box with an orange "!", the error box and the green "Success" note at the top right.
import { useEffect, useRef, type ReactNode } from "react";
import { useI18n } from "@/components/i18n-provider";
import { Icon } from "@/components/kit/icons";
import { tp } from "@/lib/i18n/messages-targets-parity";

function useOpen() {
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const d = ref.current;
    if (d && !d.open) d.showModal();
  }, []);
  return ref;
}

export function TargetWindow({ title, onClose, children, footer, size = "wide", round = false, testId }: { title: string; onClose: () => void; children: ReactNode; footer?: ReactNode; size?: "wide" | "mid" | "small"; round?: boolean; testId: string }) {
  const { locale } = useI18n();
  const ref = useOpen();
  return (
    <dialog ref={ref} className="vp-window" data-size={size} aria-label={title} onClose={onClose} data-testid={testId}>
      <header>
        <h2>{title}</h2>
        <button type="button" className="vp-window-x" data-round={round || undefined} onClick={onClose} aria-label={tp(locale, "tgt.close")} data-testid={`${testId}-close`}>
          <Icon name="close" size={16} />
        </button>
      </header>
      <div className="vp-window-body">{children}</div>
      {footer ? <footer>{footer}</footer> : null}
    </dialog>
  );
}

/** "Are you sure?" with a green or red Yes and a blue No. */
export function SureBox({ text, tone, busy, onYes, onNo }: { text: string; tone: "good" | "bad"; busy: boolean; onYes: () => void; onNo: () => void }) {
  const { locale } = useI18n();
  const ref = useOpen();
  return (
    <dialog ref={ref} className="vp-alert" aria-labelledby="vp-sure-title" aria-describedby="vp-sure-text" onClose={onNo} data-testid="target-sure">
      <svg width="88" height="88" viewBox="0 0 88 88" fill="none" aria-hidden="true" className="vp-alert-icon" data-kind="ask">
        <circle cx="44" cy="44" r="41" strokeWidth="4" />
        <path d="M44 22v28M44 62v3" strokeWidth="5" strokeLinecap="round" />
      </svg>
      <h2 id="vp-sure-title">{tp(locale, "tgt.a.sure")}</h2>
      <p id="vp-sure-text">{text}</p>
      <div className="flex justify-center gap-3">
        <button type="button" className="vp-alert-ok" data-tone={tone} disabled={busy} onClick={onYes} data-testid="target-sure-yes">{tp(locale, "tgt.a.yes")}</button>
        <button type="button" className="vp-alert-ok" data-tone="blue" disabled={busy} onClick={onNo} data-testid="target-sure-no">{tp(locale, "tgt.a.no")}</button>
      </div>
    </dialog>
  );
}

export function ErrorBox({ text, onClose }: { text: string; onClose: () => void }) {
  const { locale } = useI18n();
  const ref = useOpen();
  return (
    <dialog ref={ref} className="vp-alert" aria-labelledby="vp-err-title" aria-describedby="vp-err-text" onClose={onClose} data-testid="target-error">
      <svg width="88" height="88" viewBox="0 0 88 88" fill="none" aria-hidden="true" className="vp-alert-icon">
        <circle cx="44" cy="44" r="41" strokeWidth="4" />
        <path d="M29 29l30 30M59 29L29 59" strokeWidth="5" strokeLinecap="round" />
      </svg>
      <h2 id="vp-err-title">{tp(locale, "tgt.error")}</h2>
      <p id="vp-err-text">{text}</p>
      <form method="dialog">
        <button type="submit" className="vp-alert-ok" data-testid="target-error-ok">{tp(locale, "tgt.ok")}</button>
      </form>
    </dialog>
  );
}

const NOTE_MS = 6000;
export function SuccessNote({ text, onClose }: { text: string; onClose: () => void }) {
  const { locale } = useI18n();
  const close = useRef(onClose);
  useEffect(() => {
    close.current = onClose;
  });
  useEffect(() => {
    const id = setTimeout(() => close.current(), NOTE_MS);
    return () => clearTimeout(id);
  }, [text]);
  return (
    <div className="vp-note" role="status" data-testid="target-success">
      <Icon name="check-circle" size={24} className="vp-note-icon" />
      <div>
        <p className="vp-note-title">{tp(locale, "tgt.success")}</p>
        <p>{text}</p>
      </div>
      <button type="button" onClick={onClose} aria-label={tp(locale, "tgt.close")} className="vp-note-x"><Icon name="close" size={14} /></button>
    </div>
  );
}

export function Loading() {
  const { locale } = useI18n();
  return (
    <div className="vp-loading" role="status">
      <span className="vp-spinner" aria-hidden="true" />
      <span className="sr-only">{tp(locale, "tgt.loading")}</span>
    </div>
  );
}
