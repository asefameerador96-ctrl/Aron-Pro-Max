// The two rows of four band cards of the Daily Tracking page: route count by achievement band (>=100 %, 90 to <100, 80 to <90, below 80),
// each with a count, the word "Routes", a share pill with two decimals and a progress bar filled to that share.
import type { Schemas } from "@/contract/types";
import { t, type Locale } from "@/lib/i18n";
import { plain, shareText, shareWidth } from "@/lib/tracking/format";

const KEYS = ["trk.band.a", "trk.band.b", "trk.band.c", "trk.band.d"] as const;
const TONES = ["a", "b", "c", "d"] as const;

export function BandRow({ locale, id, title, bands }: { locale: Locale; id: "sales" | "memo"; title: string; bands: Schemas["TrackingBands"] }) {
  return (
    <section aria-labelledby={`trk-${id}-title`} data-testid={`trk-${id}-bands`}>
      <h2 id={`trk-${id}-title`} className="trk-title">{title}</h2>
      <ul className="trk-bands">
        {KEYS.map((key, i) => {
          const share = bands.shares[i] ?? null;
          return (
            <li key={key} data-band-card={`${id}-${i}`} data-tone={TONES[i]} className="trk-band">
              <span aria-hidden="true" className="trk-band-icon">
                <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
                  {i < 3 ? <path d="M3 17l6-6 4 4 8-8M15 7h6v6" /> : <path d="M3 7l6 6 4-4 8 8M15 17h6v-6" />}
                </svg>
              </span>
              <div className="min-w-0 flex-1">
                <p className="trk-band-name">{t(locale, key)}</p>
                <p className="trk-band-count" data-testid={`trk-${id}-count-${i}`}>{plain(locale, bands.counts[i] ?? 0)}</p>
                <div className="flex items-center justify-between gap-3">
                  <p className="text-[12px] text-secondary">{t(locale, "trk.routes")}</p>
                  <div className="trk-bar" aria-hidden="true">
                    <div style={{ width: `${shareWidth(share)}%` }} />
                  </div>
                </div>
              </div>
              <span className="trk-share" data-testid={`trk-${id}-share-${i}`}>{shareText(locale, share)}</span>
            </li>
          );
        })}
      </ul>
    </section>
  );
}
