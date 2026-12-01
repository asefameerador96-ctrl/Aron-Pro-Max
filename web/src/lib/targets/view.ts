// Pure helpers of the target-versus-achievement page: the query a URL may carry and the drill-down choices. No scope decision is made
// here: the server derives the reach from the token and answers 403 for a node outside it (CLAUDE.md constraint 4).
import type { Option } from "@/lib/national/types";

export const TARGET_LEVELS = ["national", "wing", "division", "territory", "zone"] as const;
export type TargetLevel = (typeof TARGET_LEVELS)[number];

export interface TargetQuery {
  month: string;
  level: TargetLevel | null;
  nodeId: number | null;
}

const MONTH = /^\d{4}-(0[1-9]|1[0-2])$/;

/** The month, level and node of the URL; anything malformed falls back to the caller's top node of the current month. */
export function parseTargetQuery(sp: Record<string, string | undefined>, currentMonth: string): TargetQuery {
  const month = sp.month && MONTH.test(sp.month) ? sp.month : currentMonth;
  const level = (TARGET_LEVELS as readonly string[]).includes(sp.level ?? "") ? (sp.level as TargetLevel) : null;
  const id = sp.node_id && /^\d{1,12}$/.test(sp.node_id) ? Number(sp.node_id) : null;
  if (level === null || level === "national" || id === null) return { month, level: null, nodeId: null };
  return { month, level, nodeId: id };
}

export interface FilterOptions {
  wings: Option[];
  divisions: Option[];
  territories: Option[];
  zones: Option[];
}

export interface DrillChoice {
  level: TargetLevel;
  id: number;
  name: string;
}

/** The nodes one level below `node`, from the options the server already limited to the caller's reach. A zone has no lower level here. */
export function drillChoices(f: FilterOptions, node: { type: string; id: number }): DrillChoice[] {
  const pick = (list: Option[], level: TargetLevel, parent: boolean): DrillChoice[] =>
    list.filter((o) => !parent || o.parent === node.id).map((o) => ({ level, id: o.id, name: o.name }));
  switch (node.type) {
    case "national": return pick(f.wings, "wing", false);
    case "wing": return pick(f.divisions, "division", true);
    case "division": return pick(f.territories, "territory", true);
    case "territory": return pick(f.zones, "zone", true);
    default: return [];
  }
}

/** Link to a node of a dashboard page (national drops the node id). */
export function nodeHref(path: "/targets" | "/kpi", month: string, level: TargetLevel | null, id: number | null): string {
  const p = new URLSearchParams({ month });
  if (level && level !== "national" && id !== null) {
    p.set("level", level);
    p.set("node_id", String(id));
  }
  return `${path}?${p.toString()}`;
}

/** Link to a node of the target page. */
export const targetHref = (month: string, level: TargetLevel | null, id: number | null): string => nodeHref("/targets", month, level, id);

/** A Decimal3 string as a number for display; null when it is not one. */
export function dec3(s: string | null | undefined): number | null {
  if (s === null || s === undefined || !/^-?\d{1,13}(\.\d{1,3})?$/.test(s)) return null;
  return Number(s);
}
