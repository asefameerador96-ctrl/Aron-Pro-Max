"use client";
// The current portal takes the table away and turns a spinner from the moment "Get Data" is pressed. Our form loads the page anew, which leaves the old table
// standing until the answer is there; this puts the spinner in its place at once. A download keeps the page, so its buttons (they carry a `formaction`) do not count.
import { useEffect, useState } from "react";
import { useI18n } from "@/components/i18n-provider";

export function ReadingSpinner() {
  const { t } = useI18n();
  const [reading, setReading] = useState(false);
  useEffect(() => {
    const pressed = (e: SubmitEvent) => {
      const form = e.target as HTMLElement;
      if (!e.defaultPrevented && form.dataset.testid === "report-filters" && !e.submitter?.hasAttribute("formaction")) setReading(true);
    };
    const back = () => setReading(false); // the page comes back from the browser's own store as it was left
    window.addEventListener("submit", pressed);
    window.addEventListener("pageshow", back);
    return () => {
      window.removeEventListener("submit", pressed);
      window.removeEventListener("pageshow", back);
    };
  }, []);
  if (!reading) return null;
  return (
    <div className="vp-reading vp-loading" role="status" aria-live="polite" aria-busy="true" data-testid="report-reading">
      <span className="vp-spinner" aria-hidden="true" />
      <span className="sr-only">{t("common.loading")}</span>
    </div>
  );
}
