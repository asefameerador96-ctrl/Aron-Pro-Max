// Territory target set (contract 1.61.0; the grid and its engine 1.73.0, docs/reports/14-territory-target.md): the TSO of a territory
// sets the target of its routes for a month; the DMO, the Wing Manager and the National level approve it. Who opens which page, the shape rules
// the proxy applies and small helpers. The workbook and the grid are in target-grid.ts. Quantities are BASE units (sticks, pieces, dozens).
import type { Role, Schemas } from "@/contract/types";
import type { GeoOpt, GeoTree } from "@/lib/reports/geo-cascade";
import { latinDigits } from "./taka";

export type AllocationRow = Schemas["TerritoryTargetAllocationRow"];
export type AllocationList = Schemas["TerritoryTargetAllocationList"];
export type SetRow = Schemas["TerritoryTargetSetRow"];
export type SetResult = Schemas["TerritoryTargetSetResult"];

/** Who opens the page (the API repeats the check and judges the reach). */
export const TERRITORY_TARGET_ROLES = ["TSO", "DMO", "WM", "NATIONAL", "SUPPORT", "ADMIN", "SUPERADMIN"] as const satisfies readonly Role[];
/** Who may upload and submit (a TSO for his territory; the portal admins for any). */
export const TERRITORY_TARGET_SUBMIT_ROLES = ["TSO", "ADMIN", "SUPERADMIN"] as const satisfies readonly Role[];

/** Who has Target Approve List in the menu: the TSO follows his own set, the DMO, the Wing Manager and the National level (or the Target Portal Owner) decide (the API judges each row). */
export const TARGET_APPROVE_ROLES = ["TSO", "DMO", "WM", "NATIONAL", "ADMIN", "SUPERADMIN"] as const satisfies readonly Role[];
/** Who has Target Revise List in the menu: the head-office levels, as in the vendor portal (the TSO menu there has no revise list). */
export const TARGET_REVISE_ROLES = ["DMO", "WM", "NATIONAL", "SUPPORT", "ADMIN", "SUPERADMIN"] as const satisfies readonly Role[];

export const MAX_SET_ROWS = 20_000;
export const MAX_QTY_BASE = 1_000_000_000;
export const MONTH_RE = /^\d{4}-(0[1-9]|1[0-2])$/;
export const UUID_V4_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const ROUTE_CODE = /^[A-Za-z0-9][A-Za-z0-9._/-]{0,39}$/;

/** A whole number of base units, 0 to 1,000,000,000: an integer cell or digits (Bengali digits accepted); no decimals. */
export function wholeOf(cell: unknown, max: number): number | null {
  if (typeof cell === "number") return Number.isSafeInteger(cell) && cell >= 0 && cell <= max ? cell : null;
  if (typeof cell !== "string") return null;
  const s = latinDigits(cell.trim());
  if (!/^\d{1,10}$/.test(s)) return null;
  const n = Number(s);
  return n <= max ? n : null;
}

/** Shape rules the proxy applies before calling the API (the API validates routes, variants, reach and state again). */
export function territoryTargetRules(op: "validate" | "commit", body: Record<string, unknown>): { pointer: string; code: string }[] {
  const out: { pointer: string; code: string }[] = [];
  for (const k of Object.keys(body)) if (!["batch_uuid", "territory_id", "month", "rows", "preview_sha256", "grid_sha256"].includes(k)) out.push({ pointer: `/${k}`, code: "unknown_member" });
  if (typeof body.batch_uuid !== "string" || !UUID_V4_RE.test(body.batch_uuid)) out.push({ pointer: "/batch_uuid", code: "invalid" });
  if (typeof body.territory_id !== "number" || !Number.isSafeInteger(body.territory_id) || body.territory_id < 1) out.push({ pointer: "/territory_id", code: "invalid" });
  if (typeof body.month !== "string" || !MONTH_RE.test(body.month)) out.push({ pointer: "/month", code: "invalid" });
  if (body.preview_sha256 !== undefined && (op !== "commit" || typeof body.preview_sha256 !== "string" || !/^[0-9a-f]{64}$/.test(body.preview_sha256))) out.push({ pointer: "/preview_sha256", code: "invalid" });
  if (body.grid_sha256 !== undefined && (typeof body.grid_sha256 !== "string" || !/^[0-9a-f]{64}$/.test(body.grid_sha256))) out.push({ pointer: "/grid_sha256", code: "invalid" });
  const rows = body.rows;
  if (!Array.isArray(rows) || rows.length < 1 || rows.length > MAX_SET_ROWS) out.push({ pointer: "/rows", code: "invalid" });
  else {
    for (let i = 0; i < rows.length; i++) {
      const r = rows[i] as Record<string, unknown> | null;
      const ok =
        typeof r === "object" && r !== null && Object.keys(r).every((k) => ["route_code", "variant_id", "qty_base"].includes(k)) &&
        typeof r.route_code === "string" && ROUTE_CODE.test(r.route_code) &&
        typeof r.variant_id === "number" && Number.isSafeInteger(r.variant_id) && r.variant_id >= 1 &&
        typeof r.qty_base === "number" && Number.isSafeInteger(r.qty_base) && r.qty_base >= 0 && r.qty_base <= MAX_QTY_BASE;
      if (!ok) {
        out.push({ pointer: `/rows/${i}`, code: "invalid" });
        break; // one bad row is enough to refuse; the report comes from the preview
      }
    }
  }
  return out;
}

/** The month of a query value, or the current Dhaka month. */
export function monthOr(value: string | undefined, current: string): string {
  return value && MONTH_RE.test(value) ? value : current;
}

/** A positive id of a query value (wing, division, territory), or undefined. */
export function idOf(value: string | null | undefined): number | undefined {
  if (!value || !/^[1-9]\d{0,14}$/.test(value)) return undefined;
  return Number(value);
}

/** Colour class of a status cell (`approved (...)`, `rejected (...)`, `pending`, `-` or empty). */
export function statusTone(cell: string): "ok" | "bad" | "wait" | "none" {
  if (cell.startsWith("approved")) return "ok";
  if (cell.startsWith("rejected")) return "bad";
  if (cell === "pending") return "wait";
  return "none";
}

/** The territories of a filter: `wing`, `division` and `territory` as id lists ("3,4") of the address; a level with nothing chosen is all of it. */
export function pickedRows<R extends { wing: { id: number }; division: { id: number }; territory: { id: number } }>(rows: readonly R[], sp: Partial<Record<"wing" | "division" | "territory", string>>): R[] {
  const ids = (v: string | undefined) => (v ?? "").split(",").map((x) => idOf(x.trim())).filter((x): x is number => x !== undefined);
  const [w, d, t] = [ids(sp.wing), ids(sp.division), ids(sp.territory)];
  return rows.filter((r) => (!w.length || w.includes(r.wing.id)) && (!d.length || d.includes(r.division.id)) && (!t.length || t.includes(r.territory.id)));
}

/** The text of a status cell of the approval panel: a level that waits, or that is not reached yet, reads "Pending" (`null`); an answer is shown as it came. */
export function statusCell(r: Pick<AllocationRow, "status">, cell: string): string | null {
  return cell === "pending" || (cell === "-" && r.status === "pending_approval") ? null : cell;
}

/** Wing, Division and Territory of the rows as the tree of the filter panel; nothing outside the caller's reach is in the rows, so nothing is offered. */
export function geoOf(rows: readonly Pick<AllocationRow, "wing" | "division" | "territory">[]): GeoTree {
  const uniq = (xs: GeoOpt[]) => [...new Map(xs.map((x) => [x.id, x])).values()].sort((a, b) => a.name.localeCompare(b.name));
  return {
    wing: uniq(rows.map((r) => ({ id: r.wing.id, name: r.wing.name, parent: null }))),
    division: uniq(rows.map((r) => ({ id: r.division.id, name: r.division.name, parent: r.wing.id }))),
    territory: uniq(rows.map((r) => ({ id: r.territory.id, name: r.territory.name, parent: r.division.id }))),
    house: [],
    zone: [],
  };
}
