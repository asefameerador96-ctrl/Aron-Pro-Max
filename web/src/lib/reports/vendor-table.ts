// How a report's columns stand on the screen when the current portal has its own table for the page (D-PORTAL-PARITY-05): its order, its heading words, a
// heading over the columns of one product or event, and no column the portal does not show. The Excel file keeps every column the server sends.
import type { ReportColumn } from "./format";

interface View {
  /** Columns in the portal's order; a column not named keeps its place after them. */
  order?: readonly string[];
  hide?: readonly string[];
  label?: (key: string) => string | undefined;
}

const PLACES = ["wing", "division", "territory", "house", "zone", "route"] as const;
const LOG_LABEL: Record<string, string> = {
  wing: "Wing", wing_code: "Wing Code", division: "Division", division_code: "Division Code", territory: "TERRITORY", territory_code: "TERRITORY Code", house: "HOUSE", house_code: "HOUSE Code",
  zone: "Zone", zone_code: "Zone Code", route: "Route", route_code: "Route Code",
};
const LOG_EVENT: Record<string, string> = { max: "MAX", min: "MIN", count: "Count", source: "Source" };

const VIEWS: Record<string, View> = {
  "route-std": {},
  "cpr-bsr-by-route": {},
  "download-upload-log": { order: PLACES.flatMap((p) => [p, `${p}_code`]), hide: ["route_type"], label: (k) => LOG_LABEL[k] },
  "final-submit-zone-log": { hide: ["submit_type"], label: (k) => (k === "submit_count" ? "COUNT" : k.toUpperCase()) },
  "outlet-reach": {},
  "free-sample": {},
  skus: { hide: ["code", "category", "base_unit", "per_base_qty", "status"] },
  "trend-setter": {},
  "tso-top-sheet": {},
  "maxim-trend-setter": {},
};

export interface HeadCell {
  column: ReportColumn;
  /** The heading above the column, shared with its neighbours; undefined for a column of its own. */
  group?: string;
  /** The heading above the group (the brand or Total of the Top Sheet). */
  block?: string;
  /** The grade of an achievement column, which colours its heading. */
  grade?: "a" | "b" | "c" | "d";
  /** The column's own heading when the portal words it differently (English in both languages, as there). */
  label?: string;
}

/** The screen columns of a page that follows the portal's table; null for every other report. */
export function vendorColumns(slug: string, columns: readonly ReportColumn[]): HeadCell[] | null {
  const view = VIEWS[slug];
  if (!view) return null;
  const rank = (k: string) => { const i = view.order?.indexOf(k) ?? -1; return i < 0 ? Number.MAX_SAFE_INTEGER : i; };
  const cols = columns.filter((c) => !view.hide?.includes(c.key)).map((c, i) => ({ c, i })).sort((a, b) => rank(a.c.key) - rank(b.c.key) || a.i - b.i).map((x) => x.c);
  return cols.map((column) => {
    const event = /^(download|upload)_(max|min|count|source)$/.exec(column.key);
    if (event && slug === "download-upload-log") return { column, group: event[1]!.toUpperCase(), label: LOG_EVENT[event[2]!] };
    const product = /^p\d+_(memo|bsr)$/.exec(column.key);
    const words = column.label_en.lastIndexOf(" ");
    if (product && words > 0) return { column, group: column.label_en.slice(0, words), label: column.label_en.slice(words + 1) };
    const graded = /^p\d+_(sales|memo)_([abcd])$/.exec(column.key);
    if (graded) {
      const [group, grade] = [graded[1] === "sales" ? "Sales" : "Memo", graded[2] as "a" | "b" | "c" | "d"];
      return { column, block: column.label_en.replace(new RegExp(` ${group} ${grade.toUpperCase()}$`), ""), group, grade, label: grade.toUpperCase() };
    }
    return { column, label: view.label?.(column.key) };
  });
}
