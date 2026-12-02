// Promotion report page (lane portal-promo-report, contract 1.30.0): the URL query, the links that keep it, and the server read.
// Scope is the token's: the page sends only the level and node id the user clicked, never a scope list (CLAUDE.md constraint 4).
import type { Schemas } from "@/contract/types";
import { rawRequest } from "@/lib/api/raw";
import type { ApiOutcome } from "@/lib/api/client";
import { MAX_RANGE_DAYS, daysBetween } from "@/lib/dash/flagged-memos";
import { isCalendarDate } from "@/lib/dates";
import { TARGET_LEVELS, type TargetLevel } from "@/lib/targets/view";

export type PromotionReport = Schemas["PromotionReport"];
export const GROUPS = ["offer", "day", "route", "discount_type"] as const;
export const CATEGORIES = ["cigarette", "bidi", "lighter", "match"] as const;
export type PromoCategory = (typeof CATEGORIES)[number];
export type PromoGroup = (typeof GROUPS)[number];
export const PROMO_PAGE_SIZE = 50;
export { MAX_RANGE_DAYS };

export interface PromoQuery {
  from: string;
  to: string;
  group: PromoGroup;
  offerId: number | null;
  /** Contract 1.44.0: only the rows whose bought line is of this category; absent = every category. */
  category?: PromoCategory | undefined;
  level: TargetLevel | null;
  nodeId: number | null;
  cursor: string | undefined;
  /** Set when the range cannot be asked: the page says so instead of sending a request the server would refuse. */
  rangeError: "order" | "too_long" | null;
}

const first = (v: string | string[] | undefined): string | undefined => (Array.isArray(v) ? v[0] : v);

/** Anything malformed falls back to today, the offer grouping, no offer filter and the caller's top node. */
export function parsePromoQuery(sp: Record<string, string | string[] | undefined>, today: string): PromoQuery {
  const rawFrom = first(sp.from);
  const rawTo = first(sp.to);
  const from = isCalendarDate(rawFrom) ? rawFrom : today;
  const to = isCalendarDate(rawTo) ? rawTo : today;
  const g = first(sp.group_by);
  const group = (GROUPS as readonly string[]).includes(g ?? "") ? (g as PromoGroup) : "offer";
  const offer = first(sp.offer_id);
  const offerId = offer && /^\d{1,12}$/.test(offer) && Number(offer) > 0 ? Number(offer) : null;
  const cat = first(sp.category);
  const category = (CATEGORIES as readonly string[]).includes(cat ?? "") ? (cat as PromoCategory) : undefined;
  const lv = first(sp.level);
  const nid = first(sp.node_id);
  const level = (TARGET_LEVELS as readonly string[]).includes(lv ?? "") ? (lv as TargetLevel) : null;
  const nodeId = nid && /^\d{1,12}$/.test(nid) ? Number(nid) : null;
  const geo = level !== null && level !== "national" && nodeId !== null;
  const days = daysBetween(from, to);
  return {
    from, to, group, offerId, category, level: geo ? level : null, nodeId: geo ? nodeId : null, cursor: first(sp.cursor)?.slice(0, 512) || undefined,
    rangeError: days < 0 ? "order" : days > MAX_RANGE_DAYS ? "too_long" : null,
  };
}

/** The page's URL for a query with some members replaced; replacing anything but the cursor drops the cursor (a new list starts on its first page). */
export function promoHref(q: PromoQuery, over: Partial<Pick<PromoQuery, "from" | "to" | "group" | "offerId" | "category" | "level" | "nodeId" | "cursor">> = {}): string {
  const n = { ...q, cursor: undefined, ...over };
  const p = new URLSearchParams({ from: n.from, to: n.to });
  if (n.group !== "offer") p.set("group_by", n.group);
  if (n.offerId !== null) p.set("offer_id", String(n.offerId));
  if (n.category) p.set("category", n.category);
  if (n.level && n.level !== "national" && n.nodeId !== null) { p.set("level", n.level); p.set("node_id", String(n.nodeId)); }
  if (n.cursor) p.set("cursor", n.cursor);
  return `/promotions?${p.toString()}`;
}

/** The flagged-memos page filtered by one flag for the same range and node (that page's geography parameters are the level names). */
export function flaggedLinkFor(q: Pick<PromoQuery, "from" | "to" | "level" | "nodeId">, flag: string): string {
  const p = new URLSearchParams({ from: q.from, to: q.to, flag });
  if (q.level && q.level !== "national" && q.nodeId !== null) p.set(q.level, String(q.nodeId));
  return `/flagged-memos?${p.toString()}`;
}

export const getPromotionReport = (token: string, q: PromoQuery): Promise<ApiOutcome<PromotionReport>> =>
  rawRequest<PromotionReport>({
    method: "GET", path: "/v1/dashboards/promotions", token,
    query: { from: q.from, to: q.to, group_by: q.group, offer_id: q.offerId ?? undefined, category: q.category, level: q.level ?? undefined, node_id: q.nodeId ?? undefined, cursor: q.cursor, limit: PROMO_PAGE_SIZE },
  });
