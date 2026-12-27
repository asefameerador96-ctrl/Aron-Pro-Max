"use client";
// The filter of the Daily Tracking page: an orange "Filter" pill that shows or hides a card with Wing, Division, Territory, House and Zone, a
// date range and the orange "Apply Filter". The page re-reads only on Apply (the filter is the URL). Options arrive already cut to the
// caller's reach. A narrower parent drops children that no longer belong to it.
import { useRouter } from "next/navigation";
import { useMemo, useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import { Icon } from "@/components/kit/icons";
import type { NationalFilters, Option } from "@/lib/national/types";
import { trackingSearch } from "@/lib/tracking/query";
import { DateRange } from "@/components/reports/date-range";
import { MultiSelect } from "./multi-select";

type GeoKey = "wing" | "division" | "territory" | "house" | "zone";
const GEO: { key: GeoKey; list: keyof NationalFilters; parent: GeoKey | null }[] = [
  { key: "wing", list: "wings", parent: null },
  { key: "division", list: "divisions", parent: "wing" },
  { key: "territory", list: "territories", parent: "division" },
  { key: "house", list: "houses", parent: "territory" },
  { key: "zone", list: "zones", parent: "territory" },
];

/** `inline`: the by-product block of the Leaderboard: no Filter pill, no date fields (the window stays), a blue "Apply"; `keep` are the
 *  other URL members that survive the Apply. */
export function TrackingFilter({ filters, from, to, today, initial, base = "/daily-tracking", inline = false, keep = {} }: { filters: NationalFilters; from: string; to: string; today: string; initial: Partial<Record<GeoKey, number[]>>; base?: string; inline?: boolean; keep?: Record<string, string | undefined> }) {
  const { t } = useI18n();
  const router = useRouter();
  const [shown, setShown] = useState(false);
  const [bad, setBad] = useState<"trk.range_bad" | "trk.range_month" | null>(null);
  const [geo, setGeo] = useState<Record<GeoKey, string[]>>(() => Object.fromEntries(GEO.map((g) => [g.key, (initial[g.key] ?? []).map(String)])) as Record<GeoKey, string[]>);

  const options = useMemo(() => {
    const out = {} as Record<GeoKey, Option[]>;
    for (const g of GEO) {
      const all = filters[g.list] as Option[];
      const up = g.parent ? geo[g.parent] : [];
      out[g.key] = up.length > 0 ? all.filter((o) => o.parent !== null && up.includes(String(o.parent))) : all;
    }
    return out;
  }, [filters, geo]);

  const setLevel = (key: GeoKey, v: string[]) =>
    setGeo((cur) => {
      const next = { ...cur, [key]: v };
      for (const g of GEO) {
        if (!g.parent || next[g.parent].length === 0) continue;
        const ok = new Set((filters[g.list] as Option[]).filter((o) => o.parent !== null && next[g.parent!].includes(String(o.parent))).map((o) => String(o.id)));
        next[g.key] = next[g.key].filter((id) => ok.has(id));
      }
      return next;
    });

  const apply = (e: React.FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    const form = new FormData(e.currentTarget);
    const a = inline ? from : String(form.get("from") ?? "");
    const b = inline ? to : String(form.get("to") ?? "");
    const wrong = !inline && !(a <= b && b <= today && (Date.parse(b) - Date.parse(a)) / 86_400_000 <= 92);
    // The current portal keeps one month at a time here.
    const problem = wrong ? "trk.range_bad" : !inline && a.slice(0, 7) !== b.slice(0, 7) ? "trk.range_month" : null;
    setBad(problem);
    if (problem) return;
    const picked: Partial<Record<GeoKey, number[]>> = {};
    for (const g of GEO) {
      const all = (filters[g.list] as Option[]).length;
      const ids = geo[g.key].map(Number);
      if (ids.length > 0 && ids.length < all) picked[g.key] = ids;
    }
    router.push(`${base}?${trackingSearch(a, b, picked, keep).toString()}`);
  };

  return (
    <div>
      <div className={inline ? "hidden" : "no-print flex justify-end"}>
        <button type="button" aria-expanded={shown} aria-controls="trk-filter-panel" onClick={() => setShown((s) => !s)} data-testid="trk-filter-toggle" className="trk-orange trk-toggle">
          <Icon name="list" size={18} />
          {t("nat.filter.toggle")}
        </button>
      </div>
      <form id="trk-filter-panel" role="search" aria-label={t("nat.filter.panel")} hidden={!inline && !shown} onSubmit={apply} data-testid={inline ? "lb-geo-panel" : "trk-filter-panel"} className={inline ? "no-print lb-geo" : "no-print trk-filter"}>
        <div className={inline ? "lb-geo-fields" : "trk-filter-fields"}>
          {GEO.map((g) => (
            <MultiSelect key={g.key} testId={`${inline ? "lb-geo" : "trk-filter"}-${g.key}`} label={t(`nat.f.${g.key}` as never)} options={options[g.key].map((o) => ({ id: String(o.id), name: o.name }))} value={geo[g.key]} onChange={(v) => setLevel(g.key, v)} allText={t("nat.f.all_selected", { n: options[g.key].length })} someText={(n) => t("nat.f.some_selected", { n })} clearLabel={t("nat.f.clear")} searchLabel={t("nat.f.search")} noneText={t("nat.f.none_found")} alwaysClear />
          ))}
        </div>
        {bad ? <p role="alert" className="text-caption text-danger-on-container" data-testid="trk-range-bad">{t(bad)}</p> : null}
        <div className={inline ? "flex justify-end" : "trk-filter-end"}>
          {inline ? null : <DateRange from={from} to={to} label={t("trk.range")} />}
          <button type="submit" data-testid={inline ? "lb-geo-apply" : "trk-filter-apply"} className={inline ? "lb-apply" : "trk-orange"}>
            {t(inline ? "lb.apply" : "nat.filter.apply")}
            {inline ? null : <Icon name="funnel" size={16} />}
          </button>
        </div>
      </form>
    </div>
  );
}
