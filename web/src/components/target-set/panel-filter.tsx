import { GeoFilter } from "@/components/reports/geo-filter";
import { MonthField } from "@/components/reports/month-field";
import { geoOf, idOf, type AllocationRow } from "@/lib/admin/territory-targets";
import type { Locale } from "@/lib/i18n";
import { unpackIds } from "@/lib/id-list";
import { tp } from "@/lib/i18n/messages-targets-parity";
import { emptySelection } from "@/lib/reports/geo-cascade";

/** The blue panel of the two target lists: Wing, Division, Territory, the month where the list has one, and a green View. A plain GET form. */
export function PanelFilter({ rows, geo, month, locale }: { rows: Pick<AllocationRow, "wing" | "division" | "territory">[]; geo: Partial<Record<"wing" | "division" | "territory", string>>; month?: string; locale: Locale }) {
  const ids = (v: string | undefined) => unpackIds(v ?? "", 2_000).map(String).map(idOf).filter((x): x is number => x !== undefined);
  return (
    <form method="get" className="vp-filter vp-filter-panel" aria-label={tp(locale, "tgt.panel")} data-testid="target-filter">
      <div className="vp-fields vp-fields-3">
        <GeoFilter tree={geoOf(rows)} locked={[]} free={["wing", "division", "territory"]} initial={{ ...emptySelection(), wing: ids(geo.wing), division: ids(geo.division), territory: ids(geo.territory) }} initialRoutes={[]} routes={false} ownZones={[]} />
      </div>
      <div className="vp-target-row" data-end="">
        {month !== undefined ? (
          <div className="vp-target-month">
            <span className="vp-label">{tp(locale, "tgt.month")} :-</span>
            <MonthField value={month} label={tp(locale, "tgt.month")} testId="target-month" />
          </div>
        ) : null}
        <button type="submit" name="view" value="1" data-shade="2" className="vp-btn vp-btn-data" data-testid="target-view">{tp(locale, "tgt.view")}</button>
      </div>
    </form>
  );
}
