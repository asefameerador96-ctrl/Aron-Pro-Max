// The Daily Tracking filter as URL parameters: `from`, `to` and comma lists of ids per geography level. Parsed on the server (only known
// members pass), built by the filter form and by the Excel link; the server re-checks scope from the token.
import { isCalendarDate } from "@/lib/dates";
import { packIds, unpackIds } from "@/lib/id-list";

type Geo = "wing" | "division" | "territory" | "house" | "zone";
export const GEO_PARAMS: readonly Geo[] = ["wing", "division", "territory", "house", "zone"];
type Params = Record<string, string | string[] | undefined>;
const first = (v: string | string[] | undefined) => (Array.isArray(v) ? v[0] : v);
const DAY_MS = 86_400_000;
/** The longest window the server reads (TRACKING_MAX_DAYS). */
export const MAX_WINDOW_DAYS = 93;

export interface TrackingQuery {
  from: string;
  to: string;
  geo: Partial<Record<Geo, number[]>>;
}

const ids = (v: string | undefined): number[] | undefined => {
  const out = unpackIds(v ?? "", 2_000).filter((n) => n > 0);
  return out.length > 0 ? out : undefined;
};

/** `fallback` is the default last day (today, or Thursday on a Friday) and `fallbackFrom` the default first day (the same day unless given).
 *  A bad, future, reversed or too long window falls back to those. */
export function parseTracking(sp: Params, fallback: string, today: string, fallbackFrom: string = fallback): TrackingQuery {
  const a = first(sp.from);
  const b = first(sp.to);
  const okA = isCalendarDate(a) && a <= today;
  const okB = isCalendarDate(b) && b <= today;
  let from = okA ? a : fallbackFrom;
  let to = okB ? b : okA ? a : fallback;
  if (from > to || (Date.parse(to) - Date.parse(from)) / DAY_MS >= MAX_WINDOW_DAYS) {
    from = fallbackFrom;
    to = fallback;
  }
  const geo: TrackingQuery["geo"] = {};
  for (const k of GEO_PARAMS) {
    const v = ids(first(sp[k]));
    if (v) geo[k] = v;
  }
  return { from, to, geo };
}

export function trackingSearch(from: string, to: string, geo: TrackingQuery["geo"], extra: Record<string, string | undefined> = {}): URLSearchParams {
  const p = new URLSearchParams({ from, to });
  for (const k of GEO_PARAMS) {
    const v = geo[k];
    if (v && v.length > 0) p.set(k, packIds(v));
  }
  for (const [k, v] of Object.entries(extra)) if (v !== undefined && v !== "") p.set(k, v);
  return p;
}

export const trackingHref = (base: string, from: string, to: string, geo: TrackingQuery["geo"]): string => `${base}?${trackingSearch(from, to, geo).toString()}`;
