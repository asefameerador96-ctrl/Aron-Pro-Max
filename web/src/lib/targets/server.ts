// Typed read of the target-versus-achievement answer. Server only; the scope is the token's.
import type { Schemas } from "@/contract/types";
import { rawRequest } from "@/lib/api/raw";
import type { ApiOutcome } from "@/lib/api/client";
import type { TargetQuery } from "./view";

export type TargetAchievement = Schemas["TargetAchievement"];

export function getTargets(token: string, q: TargetQuery, children: boolean): Promise<ApiOutcome<TargetAchievement>> {
  return rawRequest<TargetAchievement>({
    method: "GET",
    path: "/v1/dashboards/targets",
    token,
    query: { month: q.month, level: q.level ?? undefined, node_id: q.nodeId ?? undefined, product_level: "category", children: children ? "zone" : undefined },
  });
}
