import { Icon } from "@/components/kit/icons";
import type { Locale } from "@/lib/i18n";
import { tv } from "@/lib/i18n/messages-reports-vendor";

/** What the grades A to D of the Top Sheet mean (D-PORTAL-PARITY-10). */
export function GradeLegend({ locale }: { locale: Locale }) {
  return (
    <section aria-labelledby="grade-legend" className="vp-legend" data-testid="grade-legend">
      <h2 id="grade-legend"><Icon name="info" size={16} /> {tv(locale, "rv.grades")}</h2>
      <ul>
        {(["a", "b", "c", "d"] as const).map((g) => (
          <li key={g}><span className="vp-grade" data-grade={g}>{g.toUpperCase()}</span> {tv(locale, `rv.grade.${g}`)}</li>
        ))}
      </ul>
    </section>
  );
}
