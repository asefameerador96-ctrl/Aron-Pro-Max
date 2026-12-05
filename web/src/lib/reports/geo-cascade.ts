// The cascade of the report geography filter (lane portal-familiarity, D-PORTAL-FAM-06): Wing, Division, Territory, House, Zone.
// Pure, so the client filter and its tests share one rule: a level lists what lies under the choices above it, and a choice
// that no longer lies under them is dropped. Nothing chosen at a level means "all of it". This only shapes the pick-lists; the
// server checks every id against the caller's reach again.
export const FILTER_LEVELS = ["wing", "division", "territory", "house", "zone"] as const;
export type FilterLevel = (typeof FILTER_LEVELS)[number];

export interface GeoOpt {
  id: number;
  name: string;
  /** The node above: a division's wing, a territory's division, a house's or a zone's territory. Null for a wing. */
  parent: number | null;
  /** Zones only: the house that serves the zone, when it names one. */
  house?: number | null;
}
export type GeoTree = Record<FilterLevel, GeoOpt[]>;
export type GeoSelection = Record<FilterLevel, number[]>;

export const emptySelection = (): GeoSelection => ({ wing: [], division: [], territory: [], house: [], zone: [] });

export function cascade(tree: GeoTree, picked: Partial<GeoSelection>): { options: GeoTree; selection: GeoSelection } {
  const keep = (opts: GeoOpt[], ids: number[] | undefined) => (ids ?? []).filter((id) => opts.some((o) => o.id === id));
  /** The ids a level stands for: its choices, or everything it lists when nothing is chosen. */
  const effective = (opts: GeoOpt[], sel: number[]) => new Set(sel.length ? sel : opts.map((o) => o.id));
  const under = (opts: GeoOpt[], parents: Set<number>) => opts.filter((o) => o.parent !== null && parents.has(o.parent));

  const wing = tree.wing;
  const selWing = keep(wing, picked.wing);
  // A caller whose reach starts below a level gets no node of that level: the level below then lists everything in reach.
  const division = selWing.length ? under(tree.division, new Set(selWing)) : tree.division;
  const selDivision = keep(division, picked.division);
  const territory = selDivision.length || selWing.length ? under(tree.territory, effective(division, selDivision)) : tree.territory;
  const selTerritory = keep(territory, picked.territory);
  const narrowed = selTerritory.length > 0 || selDivision.length > 0 || selWing.length > 0;
  const terrIds = effective(territory, selTerritory);
  const house = narrowed ? under(tree.house, terrIds) : tree.house;
  const selHouse = keep(house, picked.house);
  const houseIds = new Set(selHouse);
  const zone = (narrowed ? under(tree.zone, terrIds) : tree.zone).filter((z) => houseIds.size === 0 || (z.house !== null && z.house !== undefined && houseIds.has(z.house)));
  const selZone = keep(zone, picked.zone);
  return { options: { wing, division, territory, house, zone }, selection: { wing: selWing, division: selDivision, territory: selTerritory, house: selHouse, zone: selZone } };
}

/** Routes are read for the chosen zones only, and only for a short list of them (one request per zone on the server). */
export const ROUTE_ZONE_LIMIT = 20;
