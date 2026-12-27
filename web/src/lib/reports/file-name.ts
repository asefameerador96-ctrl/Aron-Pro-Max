// The name of a downloaded workbook (lane portal-familiarity, D-PORTAL-FAM-11): the descriptive names the current portal hands out
// ("Online Offline Sales Report (2026-12-01 to 2026-12-03).xlsx"), not a technical slug. The name is always English, as the workbook's
// own sheet titles are, and carries the period of the query, so two downloads of one report never look alike in the Downloads folder.
import { en } from "@/lib/i18n/messages-en";
import type { WebReport } from "./catalog";
import type { ReportQuery } from "./query";

/** Names the current portal builds its own way; every other report is "<Report name> (<from> - <to>).xlsx". */
const VENDOR: Record<string, (from: string, to: string) => string> = {
  "geo-progression": (f, t) => `Geo Fencing Progression Report ${f} - ${t}`,
  "by-route-geo-capture": (f, t) => `Geo Fencing Progression Report ${f} - ${t}`,
  "sr-efficiency": (f, t) => `SR Efficiency Report from (${f}-${t})`,
  "by-outlet": (f, t) => `By Outlet By Category Std Memo Report (${f} - ${t})`,
  "by-outlet-by-day": (f, t) => `By Outlet By Day Report By category-(${f} - ${t})`,
  "online-offline": (f, t) => `Online Offline Sales Report (${f} to ${t})`,
  "online-offline-sales": (f, t) => `Online Offline Sales Report (${f} to ${t})`,
  "online-offline-calls": (f, t) => `Online Offline Sales Report (${f} to ${t})`,
  "tso-sr-daily": (f) => `SR Daily Dashboard Report (${f})`,
  gigo: (f, t) => `GIGO_Summary_Report_${f}_to_${t}`,
  promotion: (f, t) => `Promotion-report-(${f}-to-${t})`,
  "astha-gift-choice": () => "Astha Gift Report",
};

/** Characters a file name may not hold on Windows, quotes and anything outside printable ASCII become a space. */
const clean = (s: string): string => s.replace(/[^\x20-\x7E]|["\\/:*?<>|]/g, " ").replace(/\s+/g, " ").trim().slice(0, 150);

/** A server-supplied name made safe for the header: the same character rule as every other download name, and an .xlsx ending. */
export function safeFileName(name: string): string {
  const base = clean(name.replace(/\.xlsx$/i, ""));
  return `${base || "report"}.xlsx`;
}

export function excelFileName(report: WebReport, q: ReportQuery, today: string, book = false): string {
  const p = q.period;
  const from = p.from ?? p.date ?? p.month ?? today;
  const to = p.to ?? p.date ?? p.month ?? today;
  // The one-file workbook of a report family carries the family's vendor name.
  const slug = book && report.slug.startsWith("sr-air-") ? "sr-efficiency" : report.slug;
  const special = VENDOR[slug];
  const title = (en as Record<string, string>)[report.titleKey] ?? report.slug;
  const base = special ? special(from, to) : from === to ? `${title} (${from})` : `${title} (${from} - ${to})`;
  return `${clean(base) || "report"}.xlsx`;
}
