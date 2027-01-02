/** A route's name with its visit days, "Tal Tola (Sun, Tue, Thu)" (D-ROUTE-LABEL-01): `display_label` holds the days and then never stands alone; any other label is a name of its own. */
export function routeTitle(r: { name: string; display_label?: string | null }): string {
  const name = r.name.trim();
  const days = (r.display_label ?? "").trim();
  if (!days) return name;
  return name && (days.startsWith("(") || days.toLowerCase() === "daily") ? `${name} ${days}` : days;
}
