import { cascade, emptySelection, FILTER_LEVELS, type FilterLevel, type GeoSelection, type GeoTree } from "./geo-cascade";

/** One list per level, Wing to Zone, one choice each: every level starts on its first entry under the level above (Browse Routes, D-PORTAL-PARITY-03). */
export function firstPath(tree: GeoTree, wanted: Partial<Record<FilterLevel, number>>): GeoSelection {
  let sel = emptySelection();
  for (const lvl of FILTER_LEVELS) {
    const opts = cascade(tree, sel).options[lvl];
    const id = opts.find((o) => o.id === wanted[lvl])?.id ?? opts[0]?.id;
    sel = { ...sel, [lvl]: id === undefined ? [] : [id] };
  }
  return sel;
}
