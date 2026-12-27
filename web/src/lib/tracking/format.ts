// Text and colours of the national Daily Tracking grid (lane national-tracking, D-NATTRACK-01..). Integers in, text out: the server sends
// basis points and whole numbers, the page prints them with ONE rounding (tenths of a percent, half up). -1 means "no percentage".
import { formatNumber, type Locale } from "@/lib/i18n";

export type Band = "A" | "B" | "C" | "D";
export const BANDS: readonly Band[] = ["A", "B", "C", "D"];
/** What the contract sends for a percentage without a target. */
export const NO_PCT = -1;
export const DASH_TEXT = "-";

/** The band of an achievement in basis points: A >= 100 %, B 90 to < 100, C 80 to < 90, D below 80 (no target is D too). */
export function bandOfBp(bp: number | null | undefined): Band {
  if (bp === null || bp === undefined || bp < 0) return "D";
  if (bp >= 10000) return "A";
  if (bp >= 9000) return "B";
  if (bp >= 8000) return "C";
  return "D";
}

/** The dot colours of the vendor grid (portal capture 2026-12-05). */
export const BAND_DOT: Record<Band, string> = { A: "rgb(92,184,92)", B: "rgb(255,187,0)", C: "rgb(238,123,32)", D: "rgb(207,58,89)" };

/** A whole number with thousands commas. */
export function whole(locale: Locale, n: number): string {
  return formatNumber(locale, n, { maximumFractionDigits: 0 });
}

/** The route counts of the band cards: digits without commas, as on the current portal ("6953"). */
export function plain(locale: Locale, n: number): string {
  return formatNumber(locale, n, { maximumFractionDigits: 0, useGrouping: false });
}

/** Ach. % of a cell: one decimal and the percent sign, half up on basis points; "-" when the target is 0. */
export function achText(locale: Locale, bp: number | null | undefined): string {
  if (bp === null || bp === undefined || bp < 0 || !Number.isSafeInteger(bp)) return DASH_TEXT;
  const tenths = Math.trunc((bp + 5) / 10);
  return `${formatNumber(locale, tenths / 10, { minimumFractionDigits: 1, maximumFractionDigits: 1 })}%`;
}

/** The share pill of a band card: two decimals; null (no routes at all) reads 0.00%. */
export function shareText(locale: Locale, bp: number | null | undefined): string {
  const v = bp === null || bp === undefined ? 0 : bp;
  return `${formatNumber(locale, v / 100, { minimumFractionDigits: 2, maximumFractionDigits: 2 })}%`;
}

/** Width (0 to 100) of the progress bar of a band card. */
export function shareWidth(bp: number | null | undefined): number {
  return bp === null || bp === undefined ? 0 : Math.min(100, Math.max(0, bp / 100));
}

/** The cells of one row for the brands that stay: `v` has six numbers per brand in the order of the response's brand list. */
export function pickBrands(v: readonly number[], keep: readonly number[]): number[] {
  return keep.flatMap((i) => v.slice(i * 6, i * 6 + 6));
}

/** Rows in the virtual window: [first, last) of the rows at `scrollTop`, `rowH` high, in a box `viewH` high, with `over` spare rows each side. */
export function windowOf(count: number, scrollTop: number, viewH: number, rowH: number, over = 4): { first: number; last: number } {
  const first = Math.max(0, Math.trunc(scrollTop / rowH) - over);
  const last = Math.min(count, Math.trunc((scrollTop + viewH) / rowH) + over + 1);
  return { first, last: Math.max(first, last) };
}

/** A grid row for the browser: route id, territory, route name, route code and only the brands with a figure ("brand index:six numbers", joined by ";"). */
export type PackedRow = [number, string, string, string, string];
const EMPTY = [0, 0, -1, 0, 0, -1];

/** 6,950 routes x 18 brands are mostly zeros; without them the page is a tenth of its size. */
export function packRow(r: { route_id: number; territory: string; route_name: string; route_code: string; v: readonly number[] }): PackedRow {
  const parts: string[] = [];
  for (let b = 0; b * 6 < r.v.length; b++) {
    const six = r.v.slice(b * 6, b * 6 + 6);
    if (six.some((n, i) => n !== EMPTY[i])) parts.push(`${b}:${six.join(",")}`);
  }
  return [r.route_id, r.territory, r.route_name, r.route_code, parts.join(";")];
}

/** The full numbers of a packed row, six per brand. */
export function unpackValues(sparse: string, brands: number): number[] {
  const v = Array.from({ length: brands }, () => EMPTY).flat();
  for (const part of sparse ? sparse.split(";") : []) {
    const [b, six] = part.split(":") as [string, string];
    six.split(",").forEach((n, i) => { v[Number(b) * 6 + i] = Number(n); });
  }
  return v;
}
