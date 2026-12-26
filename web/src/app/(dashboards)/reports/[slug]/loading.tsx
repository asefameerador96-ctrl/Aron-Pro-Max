import { getLocale } from "@/lib/auth/service";
import { t } from "@/lib/i18n";

/** While a report is read: the card with a spinner in the middle (D-PORTAL-PARITY-02). */
export default async function Loading() {
  const locale = await getLocale();
  return (
    <div className="vp-card vp-loading" role="status" aria-live="polite" aria-busy="true" data-testid="page-loading">
      <span className="vp-spinner" aria-hidden="true" />
      <span className="sr-only">{t(locale, "common.loading")}</span>
    </div>
  );
}
