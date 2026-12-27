// Numbers, colours and ordering of the Performance Leaderboard (lane national-tracking). Quantities are base units; the page prints them in
// "L" (lakh, 100,000) and "K" (thousand) with up to two decimals, as the vendor page does. Percentages arrive as basis points.
import { formatNumber, type Locale } from "@/lib/i18n";
import type { Schemas } from "@/contract/types";

export type LbMode = "mtd" | "full" | "vol";
export type LbNode = Schemas["LbNode"];
export const LB_MODES: readonly LbMode[] = ["mtd", "full", "vol"];
export const PRODUCT_LEVELS = ["category", "brand", "variant", "sku"] as const;
export type ProductLevel = (typeof PRODUCT_LEVELS)[number];

const LAKH = 100_000;
const THOUSAND = 1_000;
/** Rows per list (top and bottom) by level: Wings 2, Divisions 5, Territories 10; a zone list is taken as 10 (unverified). */
export const LIST_SIZE: Record<string, number> = { wing: 2, division: 5, territory: 10, zone: 10 };

const dec2 = (locale: Locale, v: number) => formatNumber(locale, v, { minimumFractionDigits: 0, maximumFractionDigits: 2 });

/** 805.16L, 45.5K, 999: lakh from 100,000, thousand from 1,000, the plain number below. Up to two decimals, half up on the hundredths. */
export function volText(locale: Locale, n: number): string {
  const abs = Math.abs(n);
  if (abs >= LAKH) return `${dec2(locale, Math.trunc((n * 100) / LAKH + (n < 0 ? -0.5 : 0.5)) / 100)}L`;
  if (abs >= THOUSAND) return `${dec2(locale, Math.trunc((n * 100) / THOUSAND + (n < 0 ? -0.5 : 0.5)) / 100)}K`;
  return formatNumber(locale, n, { maximumFractionDigits: 0 });
}

/** A percentage from basis points with `digits` (1 or 2) decimals, half up; "-" for none. */
export function bpText(locale: Locale, bp: number | null | undefined, digits: 1 | 2 = 1): string {
  if (bp === null || bp === undefined || !Number.isSafeInteger(bp)) return "-";
  const unit = digits === 1 ? 10 : 1;
  const steps = Math.trunc((Math.abs(bp) + unit / 2) / unit) * (bp < 0 ? -1 : 1);
  const v = digits === 1 ? steps / 10 : steps / 100;
  return `${formatNumber(locale, v, { minimumFractionDigits: digits, maximumFractionDigits: digits })}%`;
}

/** The "100%+" pill of the by-product table: any figure at or over 100 % reads "100%+", otherwise a whole percent. */
export function pillText(locale: Locale, bp: number | null | undefined): string {
  if (bp === null || bp === undefined) return "-";
  if (bp >= 10000) return "100%+";
  return `${formatNumber(locale, Math.trunc((bp + 50) / 100), { maximumFractionDigits: 0 })}%`;
}

export type BarTone = "green" | "blue" | "amber" | "red";
/** Bar and badge colour of a value in basis points: green from 100 %, blue from `blueFrom`, amber from `amberFrom` (percent), otherwise red. */
export function barTone(bp: number | null | undefined, amberFrom: number, blueFrom: number): BarTone {
  if (bp === null || bp === undefined) return "red";
  if (bp >= 10000) return "green";
  if (bp >= blueFrom * 100) return "blue";
  if (bp >= amberFrom * 100) return "amber";
  return "red";
}
export const TONE: Record<BarTone, { bar: string; badgeFg: string; badgeBg: string }> = {
  green: { bar: "linear-gradient(90deg, rgb(52,211,153), rgb(16,185,129))", badgeFg: "rgb(4,120,87)", badgeBg: "rgb(209,250,229)" },
  blue: { bar: "linear-gradient(90deg, rgb(56,189,248), rgb(2,132,199))", badgeFg: "rgb(30,64,175)", badgeBg: "rgb(219,234,254)" },
  amber: { bar: "linear-gradient(90deg, rgb(251,191,36), rgb(245,158,11))", badgeFg: "rgb(180,83,9)", badgeBg: "rgb(254,243,199)" },
  red: { bar: "linear-gradient(90deg, rgb(251,113,133), rgb(225,29,72))", badgeFg: "rgb(185,28,28)", badgeBg: "rgb(254,226,226)" },
};

/** The figure a mode ranks by: pace achievement, full-month achievement or volume share. */
export function valueOf(mode: LbMode, n: LbNode): number | null {
  return mode === "mtd" ? n.mtd_bp : mode === "full" ? n.full_bp : n.share_bp;
}
/** The target a mode compares with (the pace target to date, the monthly target; none for volume). */
export function targetOf(mode: LbMode, n: LbNode): number | null {
  return mode === "mtd" ? n.pace_target : mode === "full" ? n.monthly_target : null;
}

/** High to low; a node without a figure goes last; ties keep the server order (name). */
export function ranked(mode: LbMode, items: readonly LbNode[]): LbNode[] {
  const key = (n: LbNode) => valueOf(mode, n) ?? Number.NEGATIVE_INFINITY;
  return items.map((n, i) => ({ n, i })).sort((a, b) => key(b.n) - key(a.n) || a.i - b.i).map((x) => x.n);
}

/** Top and bottom lists of `size`; with fewer members than 2 x size the bottom list is the same members reversed. */
export function topBottom(sorted: readonly LbNode[], size: number): { top: LbNode[]; bottom: LbNode[] } {
  return { top: sorted.slice(0, size), bottom: sorted.slice().reverse().slice(0, size) };
}

/** What a full bar stands for: an achievement list is drawn on 100 % (or on its highest value when that is over 100 %), a share list on its highest value. */
export function barScale(mode: LbMode, values: readonly (number | null)[]): number {
  const highest = Math.max(0, ...values.map((v) => v ?? 0));
  return mode === "vol" || highest <= 0 ? highest : Math.max(10000, highest);
}

/** Bar length (0 to 100): the value over the scale of the list. */
export function barWidth(bp: number | null | undefined, scale: number): number {
  if (bp === null || bp === undefined || scale <= 0) return 0;
  return Math.min(100, Math.max(0, (bp * 100) / scale));
}

export type SortKey = 0 | 1 | 2 | 3;
/** By-product rows ordered by one product column, descending; a missing cell goes last; ties keep the server order. */
export function sortRows(rows: readonly Schemas["LbProductRow"][], key: SortKey): Schemas["LbProductRow"][] {
  return rows.map((r, i) => ({ r, i })).sort((a, b) => (b.r.cells[key]?.actual ?? -1) - (a.r.cells[key]?.actual ?? -1) || a.i - b.i).map((x) => x.r);
}

/** The colour of a percentage in the By-Product table: under 60 red, under 80 amber, under 100 blue, from 100 green. */
export const pillTone = (bp: number | null): BarTone => (bp === null || bp < 6000 ? "red" : bp < 8000 ? "amber" : bp < 10000 ? "blue" : "green");
