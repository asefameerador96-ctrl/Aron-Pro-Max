// The route x variant grid of one territory and month (lane portal-familiarity, D-PORTAL-FAM-04): what Set Target shows for
// typing and what Target Approve List shows as the route lines of a submission. The figures are the cells of the
// workbook the API already serves for the territory (`getTerritoryTargetTemplate`: the routes, their SRs, the variants, last
// month's target and sale, and the latest pending or approved target of the month), so the grid, the workbook the TSO downloads
// and the reach rule are one and the same; nothing is computed here (the read is in territory-target-grid-server.ts). Quantities are base units (sticks, pieces, dozens).
export interface GridRoute {
  code: string;
  name: string;
  sr: string;
}
export interface GridVariant {
  id: number;
  name: string;
  category: string;
  unit: string;
}
export interface GridCell {
  lastTarget: number;
  lastSale: number;
  /** The target the latest pending or approved submission holds; null = nothing entered. */
  qty: number | null;
}
export interface TargetGrid {
  routes: GridRoute[];
  variants: GridVariant[];
  /** Keyed by `cellKey(route code, variant id)`; a pair that is absent has no figures. */
  cells: Record<string, GridCell>;
}

export const cellKey = (routeCode: string, variantId: number) => `${routeCode}|${variantId}`;

const HEADERS = ["route_code", "route_name", "sr", "variant_id", "variant", "category", "unit", "last_month_target", "last_month_sale", "new_month_target"] as const;
const norm = (v: unknown) => String(v ?? "").trim().toLowerCase().replace(/[\s-]+/g, "_");
const whole = (v: unknown): number | null => (typeof v === "number" && Number.isSafeInteger(v) && v >= 0 ? v : typeof v === "string" && /^\d{1,15}$/.test(v.trim()) ? Number(v.trim()) : null);

/** The grid of the cells of sheet `Target` (header row first); null when the sheet does not carry the workbook's columns. */
export function gridOfSheet(sheet: readonly (readonly unknown[])[]): TargetGrid | null {
  const header = (sheet[0] ?? []).map(norm);
  const col = Object.fromEntries(HEADERS.map((h) => [h, header.indexOf(h)])) as Record<(typeof HEADERS)[number], number>;
  if (Object.values(col).some((i) => i < 0)) return null;
  const routes = new Map<string, GridRoute>();
  const variants = new Map<number, GridVariant>();
  const cells: Record<string, GridCell> = {};
  for (const r of sheet.slice(1)) {
    const code = String(r?.[col.route_code] ?? "").trim();
    const variantId = whole(r?.[col.variant_id]);
    if (!r || code === "" || variantId === null || variantId < 1) continue;
    if (!routes.has(code)) routes.set(code, { code, name: String(r[col.route_name] ?? ""), sr: String(r[col.sr] ?? "") });
    if (!variants.has(variantId)) variants.set(variantId, { id: variantId, name: String(r[col.variant] ?? ""), category: String(r[col.category] ?? ""), unit: String(r[col.unit] ?? "") });
    const cell: GridCell = { lastTarget: whole(r[col.last_month_target]) ?? 0, lastSale: whole(r[col.last_month_sale]) ?? 0, qty: whole(r[col.new_month_target]) };
    if (cell.lastTarget > 0 || cell.lastSale > 0 || cell.qty !== null) cells[cellKey(code, variantId)] = cell;
  }
  return { routes: [...routes.values()], variants: [...variants.values()], cells };
}
