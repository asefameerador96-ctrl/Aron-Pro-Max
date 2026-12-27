// Building blocks of the national dashboard cards: the card shell (blue title over a thin rule, as on the original portal), the big ring,
// the colour per channel and the card error. All text comes from the caller; colours are tokens (--viz-*, --accent, --cyan).
import type { ReactNode } from "react";
import type { ChannelCode } from "@/lib/national/types";
import { CHANNELS } from "@/lib/national/types";

export const CHANNEL_COLOR: Record<ChannelCode, string> = {
  GT: "var(--ch-gt)",
  DCC: "var(--ch-dcc)",
  Astha: "var(--ch-astha)",
  RCC: "var(--ch-rcc)",
  MT: "var(--ch-mt)",
  HoReCa: "var(--ch-horeca)",
};
/** The same hues for words: the portal's own colours in the light theme, readable ones in the others. */
export const CHANNEL_INK: Record<ChannelCode, string> = {
  GT: "var(--ch-gt-ink)",
  DCC: "var(--ch-dcc-ink)",
  Astha: "var(--ch-astha-ink)",
  RCC: "var(--ch-rcc-ink)",
  MT: "var(--ch-mt-ink)",
  HoReCa: "var(--ch-horeca-ink)",
};
export const channelOrder = (c: string): number => {
  const i = (CHANNELS as readonly string[]).indexOf(c);
  return i < 0 ? CHANNELS.length : i;
};

/** One white card: blue title, a thin rule under it, the body, and room for the round "i" at the bottom right. */
export function NatCard({ id, title, className = "", children, titleRight, titleHref }: { id: string; title: string; className?: string; children: ReactNode; titleRight?: ReactNode; titleHref?: string }) {
  return (
    <section data-testid={`nat-${id}`} aria-labelledby={`nat-${id}-h`} className={`nat-card glass-data relative flex min-h-64 flex-col gap-2 p-(--card-pad) text-primary ${className}`}>
      <div className="nat-card-head flex items-center justify-between gap-2 border-b border-accent-graphic/40 pb-2">
        <h2 id={`nat-${id}-h`} className="min-w-0 flex-1 truncate text-body-strong text-accent" title={title}>
          {titleHref ? (
            <a href={titleHref} className="underline-offset-2 hover:underline" data-testid={`nat-${id}-link`}>
              {title}
            </a>
          ) : (
            title
          )}
        </h2>
        {titleRight}
      </div>
      <div className="flex min-h-0 flex-1 flex-col justify-center">{children}</div>
    </section>
  );
}

/** The ring with the percentage in its middle (48.5%): a thick arc on a pale track, running from the top to the left (anticlockwise) and
 *  going from dark at the left to light at the right, as on the current portal. `tone` picks blue to cyan or green (CPR, geo).
 *  `size` is a width in px or any CSS width: the dashboard passes a share of the card, because the rings of the current portal grow with
 *  the window (128 px at 1440, 191 px at 1920). The text scales with the ring (cqw).
 *  `bp` is the value in basis points (10000 = 100%); only the arc length is derived from it here, the text comes from the caller. */
export function BigRing({ bp, text, label, tone = "blue", size = 128, testId }: { bp: number | null; text: string; label: string; tone?: "blue" | "green" | "plain"; size?: number | string; testId?: string }) {
  const v = bp === null ? 0 : Math.max(0, Math.min(100, bp / 100));
  const r = 46;
  const c = 2 * Math.PI * r;
  const gid = `g-${tone}`; // the same gradient for every ring of a tone, so a repeated id draws the same
  const turn = `M50 ${50 - r} A${r} ${r} 0 1 0 50 ${50 + r} A${r} ${r} 0 1 0 50 ${50 - r}`;
  return (
    <div role="img" aria-label={`${label}: ${text}`} data-testid={testId} data-bp={bp ?? ""} className="nat-ring relative shrink-0" style={{ width: size }}>
      <svg viewBox="0 0 100 100" className="block size-full" aria-hidden="true">
        <defs>
          <linearGradient id={gid} gradientUnits="userSpaceOnUse" x1="0" y1="0" x2="100" y2="0">
            <stop offset="0%" stopColor={tone === "green" ? "var(--ring-green-from)" : "var(--ring-from)"} />
            <stop offset="100%" stopColor={tone === "green" ? "var(--ring-green-to)" : "var(--ring-to)"} />
          </linearGradient>
        </defs>
        <circle cx="50" cy="50" r={r} fill="none" stroke="var(--state-skeleton)" strokeWidth="8" />
        {v > 0 ? <path d={turn} fill="none" stroke={`url(#${gid})`} strokeWidth="8" strokeLinecap="round" strokeDasharray={`${(v / 100) * c} ${c}`} /> : null}
      </svg>
      <span className="absolute inset-0 flex items-center justify-center text-center tabular-nums text-accent" style={{ fontSize: text.length > 5 ? "22.5cqw" : "24cqw", lineHeight: 1 }}>{text}</span>
    </div>
  );
}

/** A figure with its caption under it (3.64 Cr / Total Sales); `captionTone` colours the caption as on the current portal. */
const CAPTION = { cyan: "text-cyan font-bold", green: "nat-green font-bold", primary: "text-accent" } as const;
export function Figure({ value, caption, testId, captionTone = "cyan", big = false }: { value: string; caption: string; testId?: string; captionTone?: keyof typeof CAPTION; /** The sales cards' larger type. */ big?: boolean }) {
  return (
    <div className={`text-center ${big ? "text-[16px] leading-5" : "text-[13px] leading-4"}`}>
      <p className="font-bold text-accent tabular-nums" data-testid={testId}>
        {value}
      </p>
      <p className={CAPTION[captionTone]}>{caption}</p>
    </div>
  );
}

export function CardError({ text, retry }: { text: string; retry: ReactNode }) {
  return (
    <p role="alert" data-testid="nat-card-error" className="flex flex-wrap items-center justify-center gap-2 text-center text-body text-danger-on-container">
      {text}
      {retry}
    </p>
  );
}
