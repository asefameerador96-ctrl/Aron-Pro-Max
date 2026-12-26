// Calendar arithmetic of the date fields, on ISO strings only.
const pad = (n: number) => String(n).padStart(2, "0");

/** The weeks of a month as ISO dates, Sunday first; blanks before the 1st are null. `month` is "YYYY-MM". */
export function monthDays(month: string): (string | null)[] {
  const [y, m] = month.split("-").map(Number) as [number, number];
  const lead = new Date(Date.UTC(y, m - 1, 1)).getUTCDay();
  const last = new Date(Date.UTC(y, m, 0)).getUTCDate();
  return [...Array<null>(lead).fill(null), ...Array.from({ length: last }, (_, i) => `${y}-${pad(m)}-${pad(i + 1)}`)];
}

export function addMonths(month: string, by: number): string {
  const [y, m] = month.split("-").map(Number) as [number, number];
  const d = new Date(Date.UTC(y, m - 1 + by, 1));
  return `${d.getUTCFullYear()}-${pad(d.getUTCMonth() + 1)}`;
}
