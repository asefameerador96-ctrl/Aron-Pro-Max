// The twelve cards of the national dashboard (brief s2 to s5), server-rendered from one slice each. A slice the token may not read (403) leaves
// its card out; any other failure shows a retry in place of the card body. Figures are formatted here, once, for the card and its pop-up.
import type { ReactNode } from "react";
import { Icon } from "@/components/kit/icons";
import { Meter } from "@/components/kit/meter";
import { ColumnChart } from "@/components/dash/charts";
import { RetryButton } from "@/components/dash/table-actions";
import type { ApiOutcome } from "@/lib/api/client";
import { formatNumber, problemMessage, t, type Locale, type MessageKey } from "@/lib/i18n";
import { channelShareText, clock, dailyRingTenths, pctBp, pctTenths, pctText, qty } from "@/lib/national/fmt"; // tso-manual W1: rings from the integers; X3: channel shares
import type { BreakdownBy, BreakdownMeasure, BreakdownSlice, CategoryCode, ChannelCode, ChannelSlice, CprSlice, FinalSubmitSlice, GeoFencingSlice, LoginSubmitSlice, SalesSlice } from "@/lib/national/types";
import { InfoPopup } from "./info-popup";
import { BigRing, CardError, CHANNEL_COLOR, CHANNEL_INK, channelOrder, Figure, NatCard } from "./parts";
import { ChannelPie, ChannelRadial } from "./channel-charts";

type Slot<T> = ApiOutcome<T>;

/** What a card shows for a slice: nothing (403: not this account's card), an error with retry, or its body. */
function Body<T>({ slot, locale, children }: { slot: Slot<T>; locale: Locale; children: (data: T) => ReactNode }) {
  if (slot.ok) return <>{children(slot.data)}</>;
  return <CardError text={`${t(locale, "nat.card_error")} ${problemMessage(locale, slot.problem.code)}`} retry={<RetryButton msg={t(locale, "nat.card_retry")} />} />;
}
const visible = <T,>(slot: Slot<T>): boolean => slot.ok || slot.status !== 403;

const channelName = (locale: Locale, code: ChannelCode): string => (code === "HoReCa" ? t(locale, "nat.channel.HoReCa") : t(locale, "nat.channel", { code }));

/** Row 1: four sales cards, each in its own unit, ring = total / daily target, round "i" with Daily Target / Sales so far / Remaining. */
export function SalesCards({ slot, locale }: { slot: Slot<SalesSlice>; locale: Locale }) {
  const cats: CategoryCode[] = ["cigarette", "bidi", "lighter", "match"];
  if (!visible(slot)) return null;
  return (
    <>
      {cats.map((cat) => {
        const title = t(locale, `nat.sales.${cat}` as MessageKey);
        return (
          <NatCard key={cat} id={`sales-${cat}`} title={title} className="nat-row1 xl:col-span-3">
            <Body slot={slot} locale={locale}>
              {(d) => {
                const c = d.cards.find((x) => x.category === cat);
                if (!c) return <p className="text-center text-body text-secondary">{t(locale, "nat.empty")}</p>;
                const p = c.pct_bp;
                // tso-manual W1 (D-TSO-MAN-10, s4.2): ring tenths(total x W, monthly target), rounded once; W = 0 or no target "—"
                // (R-F-13). The bp at one decimal only for a server that does not send monthly_target_qty yet.
                const tenths = c.monthly_target_qty === undefined || d.working_days === undefined ? null : dailyRingTenths(c.total, c.monthly_target_qty, d.working_days);
                // Past its target the current portal stops the ring at a plain "100%" (seen 2026-12-27: 2.48 lakh sold of 1.99 lakh).
                const over = c.monthly_target_qty === undefined || d.working_days === undefined ? p !== null && p >= 10000 : tenths !== null && tenths >= 1000;
                const ring = over ? pctText(locale, 100, 0) : c.monthly_target_qty === undefined || d.working_days === undefined ? pctBp(locale, p) : pctText(locale, tenths, 1);
                // Portal re-capture N5 (2026-12-05): the "i" shows one more value and the label "Total Target" (the one-day target of the date).
                const rows = c.daily_target === null ? null : [{ label: t(locale, "nat.info.daily_target"), value: qty(locale, c.daily_target) }];
                return (
                  <>
                    <div className="nat-split nat-split-sales">
                      <Figure value={qty(locale, c.total)} caption={t(locale, "nat.total_sales")} testId={`sales-total-${cat}`} big />
                      <BigRing bp={p} text={ring} label={title} testId={`sales-ring-${cat}`} size="100%" />
                    </div>
                    <InfoPopup testId={`sales-info-${cat}`} openLabel={t(locale, "nat.info.open", { card: title })} title={t(locale, "nat.info.title")} rows={rows} emptyText={t(locale, "nat.info.no_target")} />
                  </>
                );
              }}
            </Body>
          </NatCard>
        );
      })}
    </>
  );
}

/** Live CPR: Target Outlet and Successful Calls, ring = calls / outlets (green). */
export function CprCard({ slot, locale }: { slot: Slot<CprSlice>; locale: Locale }) {
  if (!visible(slot)) return null;
  return (
    <NatCard id="cpr" title={t(locale, "nat.cpr")} className="xl:col-span-3">
      <Body slot={slot} locale={locale}>
        {(d) => {
          const p = d.cpr_pct_bp;
          return (
            <div className="nat-split nat-split-wide">
              <div className="flex flex-col gap-6">
                <Figure value={qty(locale, d.target_outlets)} caption={t(locale, "nat.cpr.target")} captionTone="green" testId="cpr-target" />
                <Figure value={qty(locale, d.successful_calls)} caption={t(locale, "nat.cpr.calls")} testId="cpr-calls" />
              </div>
              {/* tso-manual W1 (D-TSO-MAN-10): tenths from the counts, rounded once: 29 of 1,186 prints 2.4% as the phone */}
              <BigRing bp={p} text={pctText(locale, pctTenths(d.successful_calls, d.target_outlets), 1)} label={t(locale, "nat.cpr")} tone="green" size="100%" testId="cpr-ring" />
            </div>
          );
        }}
      </Body>
    </NatCard>
  );
}

// tso-manual X3 (R-W-13 (6)): each share printed once from the counts over the card's denominator (channelShareText), never from
// the rounded share_pct_bp; the pie prints the same text on its slices.
const PLAIN: ReadonlySet<ChannelCode> = new Set<ChannelCode>(["RCC", "MT", "HoReCa"]);
/** The calls card: the blue of the titles for GT and the three plain channels, a stronger orange for Astha. */
const callInk = (c: ChannelCode): string => (c === "DCC" ? CHANNEL_INK.DCC : c === "Astha" ? "var(--ch-astha-call)" : "var(--vp-ink)");
function ChannelLegend({ rows, locale, valueOf, testPrefix, denominator, plainNames = false }: { /** The calls card prints RCC, MT and HoReCa as a blue figure over a grey name. */ plainNames?: boolean; rows: { code: ChannelCode; value: number }[]; locale: Locale; valueOf: (n: number) => string; testPrefix: string; denominator: number }) {
  return (
    <ul className="nat-legend" aria-label={testPrefix}>
      {rows.map((r) => (
        <li key={r.code} data-testid={`${testPrefix}-${r.code}`} data-value={r.value} style={{ color: plainNames ? callInk(r.code) : CHANNEL_INK[r.code] }}>
          <p className="tabular-nums">
            <span className="nat-key" style={{ background: CHANNEL_COLOR[r.code] }} aria-hidden="true" />
            {valueOf(r.value)} ({channelShareText(locale, r.value, denominator)})
          </p>
          <p style={plainNames && PLAIN.has(r.code) ? { color: "var(--nat-grey)" } : undefined}>{channelName(locale, r.code)}</p>
        </li>
      ))}
    </ul>
  );
}
const sorted = (s: ChannelSlice) => [...s.channels].sort((a, b) => channelOrder(a.code) - channelOrder(b.code));

/** By Channel Successful Call: list at the left, concentric radial chart at the right. */
export function ChannelCallsCard({ slot, locale }: { slot: Slot<ChannelSlice>; locale: Locale }) {
  if (!visible(slot)) return null;
  return (
    <NatCard id="ch-calls" title={t(locale, "nat.ch_calls")} className="xl:col-span-3">
      <Body slot={slot} locale={locale}>
        {(d) => {
          const rows = sorted(d);
          return (
            <div className="nat-calls">
              <ChannelLegend plainNames rows={rows} locale={locale} valueOf={(v) => qty(locale, v)} testPrefix="ch-calls" denominator={d.denominator} />
              <ChannelRadial rows={rows} label={t(locale, "nat.ch_calls")} denominator={d.denominator} />
            </div>
          );
        }}
      </Body>
    </NatCard>
  );
}

/** Final Submit Status: zones, service zones, remaining, and the ring of final submits over service zones. */
export function FinalSubmitCard({ slot, locale }: { slot: Slot<FinalSubmitSlice>; locale: Locale }) {
  if (!visible(slot)) return null;
  return (
    <NatCard id="final" title={t(locale, "nat.final")} className="xl:col-span-3">
      <Body slot={slot} locale={locale}>
        {(d) => {
          const remaining = Math.max(0, d.service_zone - d.submitted);
          const p = d.submit_pct_bp;
          return (
            <div className="nat-split">
              <div className="flex flex-col gap-4">
                <Figure value={formatNumber(locale, d.total_zone)} caption={t(locale, "nat.final.total_zone")} captionTone="primary" testId="final-total" />
                <Figure value={formatNumber(locale, d.service_zone)} caption={t(locale, "nat.final.service_zone")} captionTone="primary" testId="final-service" />
                <Figure value={formatNumber(locale, remaining)} caption={t(locale, "nat.final.remaining")} captionTone="primary" testId="final-remaining" />
              </div>
              <div className="flex flex-col items-center">
                {/* tso-manual W1 (D-TSO-MAN-10): final submits over service zones, tenths rounded once */}
                <BigRing bp={p} text={pctText(locale, pctTenths(d.submitted, d.service_zone), 1)} label={t(locale, "nat.final")} tone="plain" size="60%" testId="final-ring" />
                <p className="mt-2 text-center text-[13px] leading-4 font-bold text-cyan">{t(locale, "nat.final.submitted")}</p>
                <p className="text-[18px] leading-5 font-bold text-(--nat-grey) tabular-nums" data-testid="final-submitted">{formatNumber(locale, d.submitted)}</p>
              </div>
            </div>
          );
        }}
      </Body>
    </NatCard>
  );
}

/** The sheet with an arrow of the current portal (cut corner top left for Login, bottom right for Submit), dark at the top, light at the bottom. */
function StatusIcon({ up }: { up: boolean }) {
  return (
    <svg width="25" height="31" viewBox="0 0 25 31" fill="none" strokeWidth="2.6" strokeLinejoin="round" strokeLinecap="round" stroke="url(#nat-sheet)" aria-hidden="true" className="mt-0.5 shrink-0">
      <defs>
        <linearGradient id="nat-sheet" gradientUnits="userSpaceOnUse" x1="0" y1="0" x2="0" y2="31">
          <stop offset="0%" stopColor="var(--ring-from)" />
          <stop offset="100%" stopColor="var(--ring-to)" />
        </linearGradient>
      </defs>
      <path d={up ? "M3.5 1.5h18a2 2 0 0 1 2 2V21l-8 8.5h-12a2 2 0 0 1-2-2v-24a2 2 0 0 1 2-2z" : "M9.5 1.5h12a2 2 0 0 1 2 2v24a2 2 0 0 1-2 2h-18a2 2 0 0 1-2-2V10z"} />
      <path d={up ? "M12.5 20.5v-10M8 14.5l4.5-4.5 4.5 4.5" : "M12.5 11v10M8 17l4.5 4.5L17 17"} />
    </svg>
  );
}

function StatusBlock({ icon, title, bp, part, whole, pairs, locale, testId }: { icon: "download" | "upload"; title: string; bp: number | null; part: number; whole: number; pairs: [string, string][]; locale: Locale; testId: string }) {
  const text = pctText(locale, pctTenths(part, whole), 1); // tso-manual W1: from the counts, rounded once (the bp only draws the bar)
  return (
    <div data-testid={testId} className="flex items-start gap-2">
      <StatusIcon up={icon === "upload"} />
      <div className="min-w-0 flex-1 text-[13px] leading-4 text-accent">
        <div className="flex items-center justify-between gap-2 font-bold">
          <p>{title}</p>
          <p className="tabular-nums" data-testid={`${testId}-pct`}>{text}</p>
        </div>
        <Meter pct={bp === null ? null : bp / 100} valueText={text} label={title} className="nat-meter" />
        <dl className="mt-1.5 grid grid-cols-2 gap-2 leading-[13px]">
          {pairs.map(([label, value]) => (
            <div key={label}>
              <dd className="font-bold tabular-nums">{value}</dd>
              <dt>{label}</dt>
            </div>
          ))}
        </dl>
      </div>
    </div>
  );
}

/** Login/Submit Status: Login = routes checked in and synced / target routes; Submit = Bikroy Joma done / routes logged in. */
export function LoginSubmitCard({ slot, locale }: { slot: Slot<LoginSubmitSlice>; locale: Locale }) {
  if (!visible(slot)) return null;
  return (
    <NatCard id="login" title={t(locale, "nat.login")} className="xl:col-span-3">
      <Body slot={slot} locale={locale}>
        {(d) => (
          <div className="space-y-[34px]">
            <StatusBlock locale={locale} testId="login-status" icon="download" title={t(locale, "nat.login.status")} bp={d.login_pct_bp} part={d.logged_in} whole={d.target_routes} pairs={[[t(locale, "nat.login.target_route"), formatNumber(locale, d.target_routes)], [t(locale, "nat.login.successful"), formatNumber(locale, d.logged_in)]]} />
            <StatusBlock locale={locale} testId="submit-status" icon="upload" title={t(locale, "nat.submit.status")} bp={d.submit_pct_bp} part={d.submitted} whole={d.logged_in} pairs={[[t(locale, "nat.submit.logged_in"), formatNumber(locale, d.logged_in)], [t(locale, "nat.submit.done"), formatNumber(locale, d.submitted)]]} />
          </div>
        )}
      </Body>
    </NatCard>
  );
}

/** By Channel STD: cigarette only; list at the left, the raised pie of the current portal at the right (D-PORTAL-PARITY-04). */
export function ChannelStdCard({ slot, locale }: { slot: Slot<ChannelSlice>; locale: Locale }) {
  if (!visible(slot)) return null;
  return (
    <NatCard id="ch-std" title={t(locale, "nat.ch_std")} className="nat-row3 min-h-80 md:col-span-1 xl:col-span-4">
      <Body slot={slot} locale={locale}>
        {(d) => {
          const rows = sorted(d);
          return (
            <div className="nat-std">
              <ChannelLegend rows={rows} locale={locale} valueOf={(v) => qty(locale, v)} testPrefix="ch-std" denominator={d.denominator} />
              <ChannelPie rows={rows} label={t(locale, "nat.ch_std")} locale={locale} denominator={d.denominator} />
            </div>
          );
        }}
      </Body>
    </NatCard>
  );
}

/** The bar colours of the current portal, in its order. */
const BAR_COLORS = ["var(--bar-1)", "var(--bar-2)", "var(--bar-3)", "var(--bar-4)", "var(--bar-5)", "var(--bar-6)"] as const;
const MODES: { measure: BreakdownMeasure; by: BreakdownBy; label: MessageKey }[] = [
  { measure: "std", by: "segment", label: "nat.by_segment" }, { measure: "std", by: "brand", label: "nat.by_brand" }, { measure: "std", by: "variant", label: "nat.by_variant" },
  { measure: "memo", by: "segment", label: "nat.by_segment" }, { measure: "memo", by: "brand", label: "nat.by_brand" }, { measure: "memo", by: "variant", label: "nat.by_variant" },
];

/** Breakdown: bars per segment, brand or variant as STD (quantity) or Memo (memo count); the gear picks one of six settings (links, no script). */
export function BreakdownCard({ slot, locale, hrefFor, measure, by }: { slot: Slot<BreakdownSlice>; locale: Locale; hrefFor: (measure: BreakdownMeasure, by: BreakdownBy) => string; measure: BreakdownMeasure; by: BreakdownBy }) {
  if (!visible(slot)) return null;
  const gear = (
    <details className="no-print relative" data-testid="breakdown-gear">
      <summary aria-label={t(locale, "nat.gear")} title={t(locale, "nat.gear")} className="flex size-(--ctl-h) cursor-pointer list-none items-center justify-center rounded-full text-accent hover:bg-pressed focus-visible:outline-(length:--focus-w) focus-visible:outline-offset-2 outline-focus [&::-webkit-details-marker]:hidden">
        <Icon name="config" size={31} />
      </summary>
      <div className="nat-menu absolute end-0 top-full z-30" role="menu" aria-label={t(locale, "nat.gear")}>
        {(["std", "memo"] as const).map((m) => (
          <div key={m}>
            <p>{t(locale, m === "std" ? "nat.by_std" : "nat.by_memo")}</p>
            {MODES.filter((x) => x.measure === m).map((x) => {
              const on = x.measure === measure && x.by === by;
              return (
                <a key={x.by} role="menuitemradio" aria-checked={on} aria-current={on ? "true" : undefined} href={hrefFor(x.measure, x.by)} data-testid={`breakdown-${x.measure}-${x.by}`} className="nat-menu-item">
                  {t(locale, x.label)}
                </a>
              );
            })}
          </div>
        ))}
      </div>
    </details>
  );
  const title = (
    <span>
      {t(locale, "nat.breakdown")} - <span className={measure === "std" ? "font-bold text-cyan" : "nat-off"}>{t(locale, "nat.std")}</span> /
      <span className={measure === "memo" ? "font-bold text-cyan" : "nat-off"}>{t(locale, "nat.memo")}</span>
    </span>
  );
  return (
    <section data-testid="nat-breakdown" aria-label={`${t(locale, "nat.breakdown")} ${t(locale, measure === "std" ? "nat.std" : "nat.memo")}`} className="nat-card nat-row3 glass-data relative flex min-h-80 flex-col gap-2 p-(--card-pad) text-primary md:col-span-2 xl:col-span-8">
      <div className="nat-card-head flex items-center justify-between gap-2 border-b border-accent-graphic/40 pb-1">
        <h2 className="min-w-0 flex-1 truncate text-body-strong text-accent" data-testid="breakdown-title">{title}</h2>
        {gear}
      </div>
      <Body slot={slot} locale={locale}>
        {(d) => {
          const mixed = measure === "std" && new Set(d.rows.map((r) => r.unit)).size > 1;
          return d.rows.length === 0 ? (
            <p className="py-10 text-center text-body text-secondary">{t(locale, "nat.empty")}</p>
          ) : (
            <>
              <ColumnChart testId="breakdown-chart" label={t(locale, "nat.breakdown")} height={250} colors={BAR_COLORS} axisText={(v) => qty(locale, v)} rows={d.rows.map((r) => ({ key: r.key, label: r.label, value: r.value, valueText: qty(locale, r.value), sub: mixed && r.unit ? t(locale, `nat.unit.${r.unit}` as MessageKey) : undefined }))} />
              {mixed ? <p className="text-caption text-secondary" data-testid="breakdown-unit-note">{t(locale, "nat.breakdown.unit_note")}</p> : null}
            </>
          );
        }}
      </Body>
    </section>
  );
}

/** Geo Fencing: Geo Validation and Total Calls, ring = validated / total with two decimals (97.96%). */
export function GeoCard({ slot, locale }: { slot: Slot<GeoFencingSlice>; locale: Locale }) {
  if (!visible(slot)) return null;
  return (
    <NatCard id="geo" title={t(locale, "nat.geo")} titleHref="/reports/geo-fencing" className="nat-row4 min-h-80 md:col-span-1 xl:col-span-4">
      <Body slot={slot} locale={locale}>
        {(d) => {
          const p = d.geo_pct_bp;
          return (
            <div className="nat-split nat-split-wide">
              <div className="flex flex-col gap-6">
                <Figure value={qty(locale, d.geo_validation)} caption={t(locale, "nat.geo.valid")} captionTone="green" testId="geo-valid" />
                <Figure value={qty(locale, d.total_calls)} caption={t(locale, "nat.geo.total")} testId="geo-total" />
              </div>
              <BigRing bp={p} text={pctBp(locale, p, 2)} label={t(locale, "nat.geo")} tone="green" size="100%" testId="geo-ring" />
            </div>
          );
        }}
      </Body>
    </NatCard>
  );
}

export { clock };
