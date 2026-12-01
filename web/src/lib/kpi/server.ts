// Typed read of the KPI dashboard answer (contract 1.29.0). Server only; the scope is the token's.
import type { Schemas } from "@/contract/types";
import { rawRequest } from "@/lib/api/raw";
import type { ApiOutcome } from "@/lib/api/client";
import type { TargetQuery } from "@/lib/targets/view";

export type DashboardKpi = Schemas["DashboardKpi"];

export const getKpi = (token: string, q: TargetQuery): Promise<ApiOutcome<DashboardKpi>> =>
  rawRequest<DashboardKpi>({ method: "GET", path: "/v1/dashboards/kpi", token, query: { month: q.month, level: q.level ?? undefined, node_id: q.nodeId ?? undefined } });
