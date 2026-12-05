"use client";
// The report geography filter (lane portal-familiarity, D-PORTAL-FAM-06): Wing, Division, Territory, House, Zone as multi-selects that
// cascade in the browser (no page load per level), then Route for the chosen zones. It lives inside the report's GET form: each level
// is one hidden field holding the chosen ids, so "Get Data", the Excel link and a shared link all carry the same choice. The levels
// the caller's own scope fixes are shown filled in and cannot be changed; the server checks every id against the reach again.
import { useEffect, useMemo, useState } from "react";
import { MultiSelect } from "@/components/national/multi-select";
import { useI18n } from "@/components/i18n-provider";
import { cascade, FILTER_LEVELS, ROUTE_ZONE_LIMIT, type FilterLevel, type GeoSelection, type GeoTree } from "@/lib/reports/geo-cascade";

export interface LockedLevel {
  level: FilterLevel | "route";
  text: string;
}

interface RouteOpt {
  id: number;
  label: string;
}

export function GeoFilter({ tree, locked, free, initial, initialRoutes, routes, ownZones }: {
  tree: GeoTree;
  locked: LockedLevel[];
  /** The levels the caller may choose, top down. */
  free: FilterLevel[];
  initial: GeoSelection;
  initialRoutes: number[];
  /** Whether the Route level is offered (a page whose report takes no route, or a caller bound to routes, has none). */
  routes: boolean;
  /** The caller's own zones when the Zone level is fixed: the routes are read for these. */
  ownZones: number[];
}) {
  const { t } = useI18n();
  const [picked, setPicked] = useState<GeoSelection>(initial);
  const [routeIds, setRouteIds] = useState<number[]>(initialRoutes);
  const [loaded, setLoaded] = useState<{ key: string; items: RouteOpt[]; failed: boolean }>({ key: "", items: [], failed: false });
  const { options, selection } = useMemo(() => cascade(tree, picked), [tree, picked]);

  const zoneFixed = !free.includes("zone");
  const routeZones = zoneFixed ? ownZones : selection.zone;
  const zoneKey = routes && routeZones.length > 0 && routeZones.length <= ROUTE_ZONE_LIMIT ? [...routeZones].sort((a, b) => a - b).join(",") : "";
  useEffect(() => {
    if (!zoneKey) return;
    const ctl = new AbortController();
    fetch(`/api/bff/reports/geo-routes?zone=${zoneKey}`, { signal: ctl.signal, cache: "no-store" })
      .then(async (r) => (r.ok ? ((await r.json()) as { items: RouteOpt[] }).items : null))
      .then((items) => setLoaded({ key: zoneKey, items: items ?? [], failed: items === null }))
      .catch(() => {
        if (!ctl.signal.aborted) setLoaded({ key: zoneKey, items: [], failed: true });
      });
    return () => ctl.abort();
  }, [zoneKey]);
  const routeReady = zoneKey !== "" && loaded.key === zoneKey;
  const routeOpts = routeReady ? loaded.items : [];
  // Until the list of the chosen zones has arrived the choice from the link is kept as it is; after that only routes of the list count.
  const chosenRoutes = zoneKey === "" ? [] : routeReady ? routeIds.filter((id) => routeOpts.some((o) => o.id === id)) : routeIds;

  const label = (lvl: FilterLevel | "route") => t(`pf.geo.${lvl}`);
  const common = { someText: (n: number) => t("nat.f.some_selected", { n }), clearLabel: t("nat.f.clear"), searchLabel: t("nat.f.search"), noneText: t("nat.f.none_found") };
  return (
    <fieldset className="space-y-2" data-testid="geo-filter">
      <legend className="mb-1 text-sm font-semibold text-secondary">{t("filter.scope")}</legend>
      <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-6">
        {[...FILTER_LEVELS, "route" as const].map((lvl) => {
          const fixed = locked.find((l) => l.level === lvl);
          if (fixed)
            return (
              <div key={lvl} data-testid={`geo-locked-${lvl}`}>
                <span className="mb-1 block text-label font-semibold text-accent">{label(lvl)}</span>
                <span className="flex min-h-(--ctl-h) items-center rounded-chip border border-input bg-pressed px-3 text-body text-primary" title={t("filter.scope.fixed")}>
                  <span className="truncate">{fixed.text}</span>
                </span>
              </div>
            );
          if (lvl === "route") {
            if (!routes) return null;
            return (
              <div key={lvl}>
                <MultiSelect
                  testId="geo-route"
                  label={label("route")}
                  options={routeOpts.map((o) => ({ id: String(o.id), name: o.label }))}
                  value={chosenRoutes.map(String)}
                  onChange={(v) => setRouteIds(v.map(Number))}
                  allText={zoneKey === "" ? t("pf.geo.route_hint", { n: ROUTE_ZONE_LIMIT }) : !routeReady ? t("common.loading") : loaded.failed ? t("pf.geo.route_failed") : t("nat.f.all_selected", { n: routeOpts.length })}
                  {...common}
                />
                {chosenRoutes.length > 0 ? <input type="hidden" name="route" value={chosenRoutes.join(",")} /> : null}
              </div>
            );
          }
          if (!free.includes(lvl)) return null;
          const opts = options[lvl];
          return (
            <div key={lvl}>
              <MultiSelect
                testId={`geo-${lvl}`}
                label={label(lvl)}
                options={opts.map((o) => ({ id: String(o.id), name: o.name }))}
                value={selection[lvl].map(String)}
                onChange={(v) => setPicked({ ...selection, [lvl]: v.map(Number) })}
                allText={t("nat.f.all_selected", { n: opts.length })}
                {...common}
              />
              {selection[lvl].length > 0 ? <input type="hidden" name={lvl} value={selection[lvl].join(",")} data-testid={`geo-value-${lvl}`} /> : null}
            </div>
          );
        })}
      </div>
    </fieldset>
  );
}
