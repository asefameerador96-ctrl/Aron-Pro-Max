// The two rows of four band cards of the Daily Tracking page: route count by achievement band (>=100 %, 90 to <100, 80 to <90, below 80),
// each with a count, the word "Routes", a share pill with two decimals and a progress bar filled to that share.
import type { Schemas } from "@/contract/types";
import { t, type Locale } from "@/lib/i18n";
import { BAND_CARD, BAND_TINT, shareText, shareWidth, whole } from "@/lib/tracking/format";

const KEYS = ["trk.band.a", "trk.band.b", "trk.band.c", "trk.band.d"] as const;

export function BandRow({ locale, id, title, bands }: { locale: Locale; id: "sales" | "memo"; title: string; bands: Schemas["TrackingBands"] }) {
  return (
    <section aria-labelledby={`trk-${id}-title`} data-testid={`trk-${id}-bands`} className="space-y-2">
      <h2 id={`trk-${id}-title`} title={title} className="truncate text-label font-bold tracking-wide text-secondary">{title}</h2>
      <ul className="grid grid-cols-1 gap-3 sm:grid-cols-2 xl:grid-cols-4">
        {KEYS.map((key, i) => {
          const colour = BAND_CARD[i]!;
          const share = bands.shares[i] ?? null;
          return (
            <li key={key} data-band-card={`${id}-${i}`} className="relative overflow-hidden rounded-card bg-raised p-4 shadow-card">
              <div className="flex items-start justify-between gap-2">
                <div className="flex items-center gap-3">
                  <span aria-hidden="true" className="inline-flex h-10 w-10 items-center justify-center rounded-full border-2 text-lg" style={{ borderColor: colour, color: colour }}>{i < 3 ? "↗" : "↘"}</span>
                  <p className="text-caption font-semibold text-primary">{t(locale, key)}</p>
                </div>
                <span className="rounded-full px-2 py-0.5 text-caption font-semibold tabular-nums text-primary" style={{ background: BAND_TINT[i] }} data-testid={`trk-${id}-share-${i}`}>{shareText(locale, share)}</span>
              </div>
              <p className="mt-3 text-3xl font-bold tabular-nums text-primary" data-testid={`trk-${id}-count-${i}`}>{whole(locale, bands.counts[i] ?? 0)}</p>
              <p className="text-caption text-secondary">{t(locale, "trk.routes")}</p>
              <div className="mt-2 ml-auto h-1.5 w-2/3 rounded-full bg-black/10" aria-hidden="true">
                <div className="h-full rounded-full" style={{ width: `${shareWidth(share)}%`, background: colour }} />
              </div>
            </li>
          );
        })}
      </ul>
    </section>
  );
}
