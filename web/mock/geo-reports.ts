// The four geo and call reports of docs/reports/01, 10 and 12 for the mock API (contract 1.42.0). One day block (the seeded day) stands in for the server's
// block per non-Friday day; the keys follow the server's `d<yyyymmdd>_<member>`. Figures come from the seeded route-days; nothing here is a second definition.
import type { Schemas } from "../src/contract/types";
import { OUTLETS, SEED_DATE, type SeedRoute } from "./seed";

type Cell = string | number | boolean | null;
type Row = Record<string, Cell>;
type Col = Schemas["ReportColumn"];
type Built = { columns: Col[]; rows: Row[]; totals: Row | null };

const col = (key: string, label_en: string, type: Col["type"], extra: Partial<Col> = {}): Col => ({ key, label_en, label_bn: label_en, type, ...extra });
const DK = SEED_DATE.replaceAll("-", "");
const DL = "07-Oct-26";
const ID_COLS: Col[] = [
  col("wing_code", "Wing_Code", "string"), col("wing", "Wing", "string"), col("division_code", "Division_Code", "string"), col("division", "Division", "string"),
  col("territory_code", "Territory_Code", "string"), col("territory", "Territory", "string"),
];
const terr = (id: number) => (id === 334 ? "Banani" : "Gulshan");
const geoOf = (r: { territory_id: number }) => ({ wing_code: "W1", wing: "Dhaka", division_code: "D10", division: "Dhaka North", territory_code: `T${r.territory_id}`, territory: terr(r.territory_id) });
const ratio = (n: number, d: number): number | null => (d > 0 ? Math.round((10000 * n) / d) / 100 : null);
const sumOf = (rows: Row[], k: string) => rows.reduce((s, x) => s + Number(x[k] ?? 0), 0);

export function geoReport(key: string, routes: SeedRoute[], q: Schemas["ReportQuery"], pii: boolean): Built | null {
  const sr = routes.filter((x) => x.kind === "sr");
  if (key === "geo-fencing-progression") {
    const block = [
      col(`d${DK}_total_outlets`, `${DL} Total Outlets`, "integer"), col(`d${DK}_covered_outlets`, `${DL} Geo-Fencing Covered Outlets`, "integer"),
      col(`d${DK}_total_cover_pct`, `${DL} Geo-Fencing Cover %`, "decimal", { unit: "fraction" }),
      col(`d${DK}_scheduled_outlets`, `${DL} Scheduled Outlets`, "integer"), col(`d${DK}_cover_pct`, `${DL} Scheduled Cover %`, "pct", { unit: "%" }),
    ];
    // lane reports-parity-2 (D-REPORTS-PARITY-07): the default layout `both`, the old daily % (covered / Total Outlets, a fraction of 1) beside the scheduled-basis one
    const total = [
      col("tot_total_outlets", "Total: Total Outlets", "integer"), col("tot_any_time", "Total: Geo-Fencing Covered Outlets", "integer"),
      col("tot_any_cover_pct", "Total: Geo-Fencing Cover %", "decimal", { unit: "fraction" }), col("tot_covered", "Total: Covered (Active On Last Day)", "integer"),
    ];
    const frac = (n: number, d: number): number | null => (d > 0 ? n / d : null);
    const cells = (tot: number, cov: number): Row => ({
      [`d${DK}_total_outlets`]: tot, [`d${DK}_covered_outlets`]: cov, [`d${DK}_total_cover_pct`]: frac(cov, tot), [`d${DK}_scheduled_outlets`]: tot, [`d${DK}_cover_pct`]: ratio(cov, tot),
      tot_total_outlets: tot, tot_any_time: cov, tot_any_cover_pct: frac(cov, tot), tot_covered: cov,
    });
    if (q.location === "territory") {
      const ids = [...new Set(sr.map((x) => x.territory_id))];
      const rows = ids.map((id): Row => {
        const rs = sr.filter((x) => x.territory_id === id);
        return { ...geoOf({ territory_id: id }), ...cells(rs.reduce((s, x) => s + x.target_outlets, 0), rs.reduce((s, x) => s + x.geo_valid, 0)) };
      });
      return { columns: [...ID_COLS, ...block, ...total], rows, totals: rows.length ? { tot_total_outlets: sumOf(rows, "tot_total_outlets"), tot_covered: sumOf(rows, "tot_covered") } : null };
    }
    const route = [
      col("house_code", "House_Code", "string"), col("house", "House", "string"), col("zone_code", "Zone_Code", "string"), col("zone", "Zone", "string"),
      col("route_code", "Route_Code", "string"), col("route", "Route", "string"),
    ];
    const rows = sr.map((x): Row => ({
      ...geoOf(x), house_code: "H1", house: "House 1", zone_code: `Z${x.zone_id}`, zone: `Z-${x.zone_id}`, route_code: `R${x.route_id}`, route: x.route_name,
      ...cells(x.target_outlets, x.geo_valid), amo_visit: null, flag: x.geo_valid === 0 ? "never_geo_fenced" : null,
    }));
    return { columns: [...ID_COLS, ...route, ...block, ...total, col("amo_visit", "AMO Visit", "string"), col("flag", "Flag", "string")], rows, totals: rows.length ? { tot_total_outlets: sumOf(rows, "tot_total_outlets"), tot_covered: sumOf(rows, "tot_covered") } : null };
  }
  const reach = new Set(sr.map((x) => x.route_id));
  const outlets = OUTLETS.filter((o) => reach.has(o.route_id));
  const routeOf = (id: number) => sr.find((x) => x.route_id === id)!;
  if (key === "by-outlet-geo-capture") {
    const columns = [
      col("wing", "Wing", "string"), col("division", "Division", "string"), col("territory_code", "Territory_Code", "string"), col("territory", "Territory", "string"), col("house", "House", "string"),
      col("zone_code", "Zone_Code", "string"), col("zone", "Zone", "string"), col("route_code", "Route_Code", "string"), col("route", "Route", "string"), col("outlet_code", "Outlet_Code", "string"),
      col("outlet_name", "Outlet_Name", "string"), col("capture_count", "Capture_Count", "integer", { unit: "days" }), col("is_base_update", "Is_Base_Update", "string"), col("outlet_status", "Outlet_Status", "string"),
    ];
    const rows = outlets.map((o, i): Row => {
      const rt = routeOf(o.route_id);
      return {
        wing: "Dhaka", division: "Dhaka North", territory_code: `T${o.territory_id}`, territory: terr(o.territory_id), house: "House 1", zone_code: `Z${rt.zone_id}`, zone: `Z-${rt.zone_id}`,
        route_code: `R${rt.route_id}`, route: rt.route_name, outlet_code: o.code, outlet_name: o.name, capture_count: o.lat === null ? 0 : 1 + (i % 3), is_base_update: i % 2 === 0 ? "Yes" : "No", outlet_status: o.status,
      };
    });
    return { columns, rows, totals: rows.length ? { capture_count: sumOf(rows, "capture_count") } : null };
  }
  if (key === "by-outlet-zero-memo-reasoning" || key === "by-outlet-no-internet-memo") {
    const ids: Col[] = [
      col("wing", "Wing", "string"), col("division", "Division", "string"), col("territory_code", "Territory_Code", "string"), col("territory", "Territory", "string"), col("zone", "Zone", "string"),
      col("route_code", "Route_Code", "string"), col("route", "Route", "string"), col("sr_id", "Sr_Id", "string"), col("outlet_code", "Outlet_Code", "string"), col("outlet_name", "Outlet_Name", "string"),
      col("owner_name", "Owner_Name", "string", { pii: true }),
    ];
    const zero = key === "by-outlet-zero-memo-reasoning";
    const block = zero
      ? [col(`d${DK}_sales_status`, `${DL} Sales_Status`, "string"), col(`d${DK}_reason`, `${DL} Reason`, "string")]
      : [
          col(`d${DK}_sale_status`, `${DL} Sale_Status`, "string"), col(`d${DK}_internet_speed`, `${DL} Internet_Speed`, "integer"),
          col(`d${DK}_data_connection`, `${DL} Data_Connection`, "string"), col(`d${DK}_zero_sale`, `${DL} Zero_Sale`, "string"),
        ];
    const rows = outlets
      .filter((_, i) => i % 2 === 0)
      .map((o): Row => {
        const rt = routeOf(o.route_id);
        const base: Row = {
          wing: "Dhaka", division: "Dhaka North", territory_code: `T${o.territory_id}`, territory: terr(o.territory_id), zone: `Z-${rt.zone_id}`, route_code: `R${rt.route_id}`, route: rt.route_name,
          sr_id: rt.user_name ?? "", outlet_code: o.code, outlet_name: o.name, ...(pii ? { owner_name: o.owner_name } : {}),
        };
        return zero
          ? { ...base, [`d${DK}_sales_status`]: "new_sale", [`d${DK}_reason`]: "Stock Available" }
          : { ...base, [`d${DK}_sale_status`]: "new_sale", [`d${DK}_internet_speed`]: null, [`d${DK}_data_connection`]: "No", [`d${DK}_zero_sale`]: "No" };
      });
    return { columns: ids.filter((x) => pii || !x.pii).concat(block), rows, totals: null };
  }
  return null;
}
