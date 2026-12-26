"use client";
import { useEffect, useRef } from "react";
import { useI18n } from "@/components/i18n-provider";

/** The box of a report that found nothing: a red cross, "Error!", the sentence and "Ok", as on the current portal (D-PORTAL-PARITY-02). */
export function NoDataAlert() {
  const { t } = useI18n();
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const d = ref.current;
    if (d && !d.open) d.showModal();
  }, []);
  return (
    <dialog ref={ref} className="vp-alert" aria-labelledby="vp-alert-title" aria-describedby="vp-alert-text" data-testid="no-data-alert">
      <svg width="88" height="88" viewBox="0 0 88 88" fill="none" aria-hidden="true" className="vp-alert-icon">
        <circle cx="44" cy="44" r="41" strokeWidth="4" />
        <path d="M29 29l30 30M59 29L29 59" strokeWidth="5" strokeLinecap="round" />
      </svg>
      <h2 id="vp-alert-title">{t("pf.rep.error_title")}</h2>
      <p id="vp-alert-text">{t("report.empty")}</p>
      <form method="dialog">
        <button type="submit" className="vp-alert-ok" data-testid="no-data-ok">{t("pf.rep.ok")}</button>
      </form>
    </dialog>
  );
}
