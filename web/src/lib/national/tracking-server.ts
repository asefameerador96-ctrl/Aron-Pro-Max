// Typed reads of the Daily Tracking grid and the Performance Leaderboard (contract 1.69.0, lane national-tracking). Server only.
// The server cuts every answer to the caller's reach; these functions never send a scope.
import type { Problem, Schemas } from "@/contract/types";
import { apiBase, type ApiOutcome } from "@/lib/api/client";
import { rawRequest } from "@/lib/api/raw";
import { toFilter } from "./server";
import type { NationalQuery } from "./types";

type Level = "national" | "wing" | "division" | "territory";
type ProductLevel = "category" | "brand" | "variant" | "sku";

/** The geography of the page filter as the grid's request body (the product members are not sent: the grid has all brands). */
function geoFilter(q: NationalQuery): Schemas["NationalDashboardFilter"] {
  return toFilter({ date: q.date, wing: q.wing, division: q.division, territory: q.territory, house: q.house, zone: q.zone });
}

export const getTrackingGrid = (token: string, from: string, to: string, q: NationalQuery): Promise<ApiOutcome<Schemas["TrackingGrid"]>> =>
  rawRequest<Schemas["TrackingGrid"]>({ method: "POST", path: "/v1/dashboards/tracking/route-brand-grid", token, body: { from, to, filter: geoFilter(q) } satisfies Schemas["TrackingGridRequest"] });

/** The Excel file: the response itself, for the BFF to stream. */
export async function fetchTrackingXlsx(token: string, from: string, to: string, q: NationalQuery, brandIds: number[]): Promise<Response | { status: number; code: Problem["code"] }> {
  const body: Schemas["TrackingGridRequest"] = { from, to, filter: geoFilter(q), ...(brandIds.length > 0 && { brand_ids: brandIds }) };
  let response: Response;
  try {
    response = await fetch(new URL(apiBase() + "/v1/dashboards/tracking/route-brand-grid/xlsx"), {
      method: "POST",
      headers: { Authorization: `Bearer ${token}`, Accept: "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet, application/problem+json", "Content-Type": "application/json", "X-Request-Id": crypto.randomUUID() },
      body: JSON.stringify(body),
      cache: "no-store",
    });
  } catch {
    return { status: 503, code: "ERR_SERVICE_UNAVAILABLE" };
  }
  if (response.headers.get("x-aron-api") !== "1") return { status: 503, code: "ERR_SERVICE_UNAVAILABLE" };
  if (!response.ok) {
    const p = (await response.json().catch(() => null)) as Partial<Problem> | null;
    return { status: response.status, code: typeof p?.code === "string" ? p.code : "ERR_INTERNAL" };
  }
  return response;
}

export interface LbQuery {
  from: string;
  to: string;
  productLevel: ProductLevel;
  productCode?: string;
  level: Level;
  nodeId?: number;
}

export const getLeaderboard = (token: string, q: LbQuery): Promise<ApiOutcome<Schemas["LeaderboardView"]>> =>
  rawRequest<Schemas["LeaderboardView"]>({
    method: "POST", path: "/v1/leaderboard/performance", token,
    body: { from: q.from, to: q.to, product_level: q.productLevel, level: q.level, ...(q.productCode && { product_code: q.productCode }), ...(q.nodeId !== undefined && { node_id: q.nodeId }) } satisfies Schemas["LeaderboardRequest"],
  });

export const getLbByProduct = (token: string, from: string, to: string, level: "division" | "territory", q: NationalQuery): Promise<ApiOutcome<Schemas["LbByProduct"]>> =>
  rawRequest<Schemas["LbByProduct"]>({ method: "POST", path: "/v1/leaderboard/by-product", token, body: { from, to, level, filter: geoFilter(q) } satisfies Schemas["LbByProductRequest"] });
