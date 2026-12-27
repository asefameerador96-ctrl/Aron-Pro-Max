import { NoDataAlert } from "@/components/reports/no-data-alert";
import { firstPath } from "@/lib/reports/geo-first";
import { GeoSingle } from "@/components/reports/geo-single";
import { HeaderSearch } from "@/components/reports/header-search";
import { ReportPager } from "@/components/reports/report-pager";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { routeRows, type RouteRow } from "@/lib/dash/routes";
import { listRoutes } from "@/lib/dash/server";
import { problemMessage, t } from "@/lib/i18n";
import { FILTER_LEVELS, type FilterLevel } from "@/lib/reports/geo-cascade";
import { geoTree } from "@/lib/reports/server";

type Params = Record<string, string | string[] | undefined>;
const COLS = ["zone", "code", "sr", "amo"] as const satisfies readonly (keyof RouteRow)[];
const PAGE = 20;

// Route Planning: Browse Routes (F-WEB-010, D-PORTAL-PARITY-03), read-only: one zone at a time, its routes with the assigned SR and the zone's AMO.
export default async function RoutesPage({ searchParams }: { searchParams: Promise<Params> }) {
  const [sp, locale, session] = await Promise.all([searchParams, getLocale(), requireSession()]);
  const one = (k: string) => (Array.isArray(sp[k]) ? sp[k][0] : sp[k]) ?? "";
  const tree = await geoTree(session.at);
  if (!tree.ok)
    return (
      <p role="alert" className="rounded bg-red-50 p-3 text-red-900">
        {problemMessage(locale, tree.problem.code)}
      </p>
    );
  const wanted: Partial<Record<FilterLevel, number>> = {};
  for (const l of FILTER_LEVELS) if (/^\d{1,15}$/.test(one(l))) wanted[l] = Number(one(l));
  const zoneId = firstPath(tree.data, wanted).zone[0];
  const ran = one("run") === "1" && zoneId !== undefined;
  const routes = ran ? await listRoutes(session.at, { include: "assignees", zone_id: zoneId }) : null;
  const zoneName = tree.data.zone.find((z) => z.id === zoneId)?.name ?? "";
  const search = Object.fromEntries(COLS.map((c) => [c, one(`cf_${c}`).trim().slice(0, 80)])) as Record<(typeof COLS)[number], string>;
  const all = routes?.ok ? routeRows(routes.data.items, zoneName) : [];
  const rows = all.filter((r) => COLS.every((c) => !search[c] || (r[c] ?? "").toLowerCase().includes(search[c].toLowerCase())));
  const pages = Math.max(1, Math.trunc((rows.length + PAGE - 1) / PAGE));
  const page = Math.min(pages, Math.max(1, Number(one("page")) || 1));
  const entries = Object.entries(sp).flatMap(([k, v]): [string, string][] => (v === undefined || k === "page" ? [] : [[k, Array.isArray(v) ? (v[0] ?? "") : v]]));
  const href = (over: [string, string][], drop: string[] = []) => `/routes?${new URLSearchParams([...entries.filter(([k]) => !drop.includes(k)), ...over]).toString()}`;
  return (
    <div className="space-y-4 pt-4" data-testid="routes">
      <h1 className="text-[18px] font-bold text-(--vp-ink) md:sr-only">{t(locale, "menu.routes")}</h1>
      <form method="get" className="vp-filter vp-filter-routes" data-testid="routes-filter">
        <input type="hidden" name="run" value="1" />
        <div className="vp-fields">
          <GeoSingle tree={tree.data} initial={wanted} />
        </div>
        <div className="vp-actions">
          <button type="submit" data-shade="2" className="vp-btn vp-btn-data vp-btn-short" data-testid="get-data">
            {t(locale, "report.get_data")}
          </button>
        </div>
      </form>
      {routes && !routes.ok ? (
        <p role="alert" className="rounded bg-red-50 p-3 text-red-900">
          {problemMessage(locale, routes.problem.code)}
        </p>
      ) : null}
      {routes?.ok && all.length === 0 ? (
        <>
          <p data-testid="table-empty" className="sr-only">{t(locale, "report.empty")}</p>
          <NoDataAlert />
        </>
      ) : null}
      {routes?.ok && all.length > 0 ? (
        <>
          <div role="region" aria-label={t(locale, "menu.routes")} tabIndex={0} className="overflow-x-auto bg-(--vp-surface) focus-visible:outline-(length:--focus-w) focus-visible:outline-offset-2 outline-focus">
            <table className="vp-table vp-table-lg min-w-full" data-testid="routes-table">
              <thead>
                <tr>
                  {COLS.map((c) => (
                    <th key={c} scope="col">
                      {t(locale, `pf.routes.${c}`)}
                      <HeaderSearch column={c} label={t(locale, `pf.routes.${c}`)} value={search[c]} hidden={entries.filter(([k]) => k !== `cf_${c}`)} resetHref={href([], [`cf_${c}`])} />
                    </th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {rows.slice((page - 1) * PAGE, page * PAGE).map((r) => (
                  <tr key={r.route_id} data-route={r.route_id} data-kind={r.kind}>
                    {COLS.map((c) => (
                      <td key={c} data-col={c}>{r[c] ?? t(locale, "routes.not_set")}</td>
                    ))}
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <ReportPager locale={locale} mode="pages" page={page} size={PAGE} total={rows.length} href={(p) => href([["page", String(p)]])} hidden={[]} />
        </>
      ) : null}
    </div>
  );
}
