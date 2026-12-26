"use client";
import { useMemo, useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import { firstPath } from "@/lib/reports/geo-first";
import { cascade, FILTER_LEVELS, type FilterLevel, type GeoSelection, type GeoTree } from "@/lib/reports/geo-cascade";

export function GeoSingle({ tree, initial }: { tree: GeoTree; initial: Partial<Record<FilterLevel, number>> }) {
  const { t } = useI18n();
  const [sel, setSel] = useState<GeoSelection>(() => firstPath(tree, initial));
  const { options } = useMemo(() => cascade(tree, sel), [tree, sel]);
  const pick = (lvl: FilterLevel, id: number) => {
    const at = FILTER_LEVELS.indexOf(lvl);
    const wanted: Partial<Record<FilterLevel, number>> = { [lvl]: id };
    for (const l of FILTER_LEVELS.slice(0, at)) wanted[l] = sel[l][0];
    setSel(firstPath(tree, wanted));
  };
  return FILTER_LEVELS.map((lvl) => (
    <label key={lvl} className="vp-item-geo">
      <span className="vp-label">{t(`pf.geo.${lvl}`)}</span>
      <select name={lvl} value={sel[lvl][0] ?? ""} onChange={(e) => pick(lvl, Number(e.target.value))} className="vp-control" data-testid={`one-${lvl}`}>
        {options[lvl].map((o) => (
          <option key={o.id} value={o.id}>
            {o.name}
          </option>
        ))}
      </select>
    </label>
  ));
}
