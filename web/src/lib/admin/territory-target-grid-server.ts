// Server only: reads the grid of one territory and month from the workbook the API serves (see territory-target-grid.ts).
import { apiBase } from "@/lib/api/client";
import { gridOfSheet, type TargetGrid } from "./territory-target-grid";

const XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

export type GridOutcome = { ok: true; grid: TargetGrid } | { ok: false; status: number };

/** Reads the workbook of the territory and month with the caller's token; the API refuses a territory outside his reach (403). */
export async function loadTargetGrid(token: string, territoryId: number, month: string): Promise<GridOutcome> {
  const url = new URL(apiBase() + "/v1/admin/territory-target-sets/template");
  url.searchParams.set("territory_id", String(territoryId));
  url.searchParams.set("month", month);
  let response: Response;
  try {
    response = await fetch(url, { headers: { Authorization: `Bearer ${token}`, Accept: `${XLSX}, application/problem+json`, "X-Request-Id": crypto.randomUUID() }, cache: "no-store" });
  } catch {
    return { ok: false, status: 503 };
  }
  if (response.headers.get("x-aron-api") !== "1") return { ok: false, status: 503 };
  if (!response.ok) return { ok: false, status: response.status };
  try {
    const { readSheet } = await import("read-excel-file/node");
    const grid = gridOfSheet((await readSheet(Buffer.from(await response.arrayBuffer()))) as unknown[][]);
    return grid ? { ok: true, grid } : { ok: false, status: 502 };
  } catch {
    return { ok: false, status: 502 };
  }
}
