import { onApiFailure } from "@/components/admin/crud/pages";
import { loadAllSkus } from "@/lib/admin/skus";
import { apiGet, one, type SearchParams } from "@/components/admin/kit/page";
import { Forbidden } from "@/components/forbidden";
import { canTeamOp } from "@/lib/admin/access";
import { GEO_LEVELS, loadGeoOptions, type GeoLevel } from "@/lib/admin/geo";
import { isRealDate } from "@/lib/admin/time";
import { pickedClasses, resolveClasses, type ClassItem } from "@/lib/admin/web-entry";
import type { Route, Sku, WebEntryRouteDay } from "@/lib/admin/types";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { businessDate } from "@/lib/i18n";
import { WebEntryView } from "./web-entry-view";

export async function WebEntryPageContent({ searchParams }: { searchParams: Promise<SearchParams> }) {
  const [session, locale, sp] = await Promise.all([requireSession(), getLocale(), searchParams]);
  if (!canTeamOp("web-entry.save", session.user.role)) return <Forbidden locale={locale} />;
  const selection: Partial<Record<GeoLevel, string>> = {};
  for (const l of GEO_LEVELS) {
    const v = one(sp[l], 16);
    if (v && /^[1-9]\d{0,14}$/.test(v)) selection[l] = v;
  }
  const today = businessDate();
  const d = one(sp.date, 10);
  const date = isRealDate(d) && d <= today ? d : today;
  const options = await loadGeoOptions(session.at, selection);
  let routes: Route[] | null = null;
  if (selection.zone) {
    const r = await apiGet<{ items: Route[] }>("/v1/admin/routes", session.at, { zone_id: selection.zone, status: "active", limit: 500 });
    if (!r.ok) return onApiFailure(r.status, r.problem, locale);
    routes = r.data.items;
  }
  const rid = one(sp.route, 15);
  const routeId = rid && /^[1-9]\d{0,14}$/.test(rid) && routes?.some((r) => String(r.id) === rid) ? rid : "";
  let entry: WebEntryRouteDay | null = null;
  let skus: Sku[] = [];
  if (routeId) {
    const [e, s] = await Promise.all([apiGet<WebEntryRouteDay>("/v1/web-entry/route-day", session.at, { route_id: routeId, business_date: date }), loadAllSkus(session.at)]);
    if (!e.ok) return onApiFailure(e.status, e.problem, locale);
    entry = e.data;
    skus = s;
  }
  // WEB-S-18: the configured classifications (cfg.web.entry_classes: sub-channel ids or codes) are the default; the picker (`cls` in the address) replaces them.
  let classes: number[] = [];
  let classOptions: { id: number; label: string }[] = [];
  if (routeId && selection.zone) {
    const [c, subs] = await Promise.all([
      apiGet<{ value: unknown }>("/v1/admin/config/resolve", session.at, { key: "cfg.web.entry_classes", node_type: "zone", node_id: selection.zone }),
      apiGet<{ lists: { list_key: string; items: (ClassItem & { label_en: string; label_bn?: string | null; valid_to?: string })[] }[] }>("/v1/admin/code-lists", session.at, {}),
    ]);
    const items = subs.ok ? (subs.data.lists.find((l) => l.list_key === "sub_channel")?.items ?? []).filter((i) => i.id !== undefined && (typeof i.valid_to !== "string" || i.valid_to > today)) : [];
    classOptions = items.map((i) => ({ id: i.id!, label: locale === "bn" && i.label_bn ? i.label_bn : i.label_en }));
    const configured = c.ok ? resolveClasses(c.data.value, items) : [];
    classes = pickedClasses(sp.cls, classOptions.map((o) => o.id)) ?? configured;
  }
  return <WebEntryView locale={locale} options={options} selection={selection} date={date} today={today} routes={routes} routeId={routeId} entry={entry} skus={skus} canWrite classes={classes} classOptions={classOptions} />;
}
