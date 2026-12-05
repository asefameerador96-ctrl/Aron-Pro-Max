/** A real calendar date (2026-02-30 and 2026-13-45 are not), by round trip through UTC. */
export function isCalendarDate(s: string | undefined | null): s is string {
  if (!s || !/^\d{4}-\d{2}-\d{2}$/.test(s)) return false;
  const d = new Date(`${s}T00:00:00Z`);
  return !Number.isNaN(d.getTime()) && d.toISOString().slice(0, 10) === s;
}

/** The date a dashboard, the tracking pages and the promotions page open on (lane portal-familiarity, D-PORTAL-FAM-08): today, and on the
 *  weekly day off (Friday, no selling) the last working day before it (Thursday), as the current portal does. */
export function defaultWorkDate(today: string): string {
  const d = new Date(`${today}T00:00:00Z`);
  if (Number.isNaN(d.getTime()) || d.getUTCDay() !== 5) return today;
  return new Date(d.getTime() - 86_400_000).toISOString().slice(0, 10);
}
