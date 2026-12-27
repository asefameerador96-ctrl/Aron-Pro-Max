// Channel charts of the national dashboard (dataviz skill): concentric radial rings for "By Channel Successful Call" and a pie for
// "By Channel STD". Every value is also printed in the legend next to the chart, so the picture is never the only carrier of a number.
import type { Locale } from "@/lib/i18n";
import { channelShareText } from "@/lib/national/fmt";
import type { ChannelCode } from "@/lib/national/types";
import { CHANNEL_COLOR } from "./parts";

type Row = { code: ChannelCode; value: number };

const RADIAL_LIGHT: Record<ChannelCode, string> = { GT: "var(--ring-to)", DCC: "var(--bar-top-1)", Astha: "var(--bar-top-2)", RCC: "var(--ch-rcc-light)", MT: "var(--bar-top-4)", HoReCa: "var(--bar-top-3)" };

/** Concentric rings, outermost first: each channel's arc is its share on its own pale track. The share is over the card's
 *  denominator, the legend's (tso-manual X3 fix round, R-W-13 (6)): with unclassified calls the arcs add up to less than a full
 *  turn, as the printed shares add up to less than 100 %. A 0 denominator draws the tracks only. */
export function ChannelRadial({ rows, label, denominator, size = 146 }: { rows: Row[]; label: string; denominator: number; size?: number }) {
  const gap = 5.2;
  return (
    <svg role="img" aria-label={label} viewBox="0 0 100 100" width={size} height={size} data-testid="channel-radial" className="h-auto min-w-0 max-w-full -rotate-90">
      <circle cx="50" cy="50" r="14" fill="var(--state-skeleton)" opacity="0.45" />
      {rows.map((r, i) => {
        const rad = 46 - i * gap;
        const c = 2 * Math.PI * rad;
        const v = denominator > 0 ? Math.min(1, Math.max(0, r.value) / denominator) : 0;
        return (
          <g key={r.code}>
            {/* Light where the arc is furthest left, full colour at its right; the drawing is turned by 90 degrees, so its y runs to the right. */}
            <linearGradient id={`rad-${r.code}`} gradientUnits="userSpaceOnUse" x1="0" x2="0" y1={v > 0.5 ? 50 - rad : 50} y2={50 + rad * (v >= 0.25 ? 1 : Math.max(0.12, Math.sin(2 * Math.PI * v)))}>
              <stop offset="0%" stopColor={RADIAL_LIGHT[r.code]} />
              <stop offset="100%" stopColor={CHANNEL_COLOR[r.code]} />
            </linearGradient>
            <circle cx="50" cy="50" r={rad} fill="none" stroke="var(--state-skeleton)" strokeWidth="1.6" />
            {v > 0 ? <circle cx="50" cy="50" r={rad} fill="none" stroke={`url(#rad-${r.code})`} strokeWidth="1.6" strokeLinecap="round" strokeDasharray={`${Math.max(1, v * c)} ${c}`} /> : null}
          </g>
        );
      })}
    </svg>
  );
}

/** The raised, tilted pie of the current portal with the share printed on slices of 5% and more (the smaller ones are in the legend). The slice text is the legend's
 *  (tso-manual X3, R-W-13 (6)): tenths of value over the card's denominator, rounded once from the integers; the geometry stays the
 *  drawing of the listed rows. */
export function ChannelPie({ rows, label, locale, denominator, size = 212 }: { rows: Row[]; label: string; locale: Locale; denominator: number; size?: number }) {
  const total = rows.reduce((s, r) => s + Math.max(0, r.value), 0);
  if (total <= 0) return <svg role="img" aria-label={label} viewBox="0 0 100 100" width={size} height={size} className="h-auto max-w-full"><circle cx="50" cy="50" r="46" fill="var(--state-skeleton)" /></svg>;
  const R = 46;
  const pos = rows.filter((r) => r.value > 0);
  const slices = pos.map((r, i) => {
    const frac = r.value / total;
    const a0 = -Math.PI / 2 + (pos.slice(0, i).reduce((s, x) => s + x.value, 0) / total) * 2 * Math.PI;
    const a = a0 + frac * 2 * Math.PI;
    const mid = (a0 + a) / 2;
    const pt = (ang: number, rad: number) => `${50 + rad * Math.cos(ang)} ${50 + rad * Math.sin(ang)}`;
    const d = frac >= 0.9999 ? "" : `M50 50 L${pt(a0, R)} A${R} ${R} 0 ${frac > 0.5 ? 1 : 0} 1 ${pt(a, R)} Z`;
    return { r, frac, d, lx: 50 + R * 0.62 * Math.cos(mid), ly: 50 + R * 0.62 * Math.sin(mid) };
  });
  return (
    <svg role="img" aria-label={label} viewBox="0 0 100 100" width={size} height={size} data-testid="channel-pie" className="h-auto min-w-0 max-w-full">
      {[9, 6, 3, 0].map((down) => (
        <g key={down} transform={`translate(0 ${10 + down}) scale(1 0.8)`} className={down > 0 ? "nat-pie-side" : undefined}>
          {slices.map((s) => (s.d ? <path key={s.r.code} d={s.d} fill={CHANNEL_COLOR[s.r.code]} /> : <circle key={s.r.code} cx="50" cy="50" r={R} fill={CHANNEL_COLOR[s.r.code]} />))}
        </g>
      ))}
      {slices.filter((s) => s.frac >= 0.05).map((s) => (
        <text key={`t-${s.r.code}`} x={s.lx} y={10 + s.ly * 0.8} textAnchor="middle" dominantBaseline="central" fontSize="4.7" fontFamily="Arial, sans-serif" fill="var(--on-accent, #fff)">
          {channelShareText(locale, s.r.value, denominator)}
        </text>
      ))}
    </svg>
  );
}
