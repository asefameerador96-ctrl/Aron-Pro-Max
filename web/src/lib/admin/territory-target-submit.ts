// One submission of a territory target from the browser (lane portal-familiarity, D-PORTAL-FAM-04): the check and the submit are one
// user action. The server first checks every row (dry run); when a row is wrong nothing is submitted and the rows come back;
// otherwise the same rows are submitted with the hash of the check. Used by the Excel upload and by the on-screen grid.
import type { Problem } from "@/contract/types";
import type { SetResult, SetRow } from "./territory-targets";

export interface TargetIssue {
  /** 1-based position in the rows sent; 0 = the submission as a whole. */
  row: number;
  column: string;
  code: string;
  /** The route the problem names when it is about no row sent (`missing_route`). */
  route?: string;
}
export interface TargetSubmission {
  batch_uuid: string;
  territory_id: number;
  month: string;
  rows: SetRow[];
  /** The grid the figures were typed into (contract 1.73.0). */
  grid_sha256: string;
}
export type SubmitOutcome = { kind: "ok"; data: SetResult } | { kind: "rows"; issues: TargetIssue[] } | { kind: "failed"; code: string; detail?: string } | { kind: "network" };

type Refused = Partial<Problem> & { errors?: { pointer?: string; code?: string }[] };
type Answer = { ok: true; data: SetResult } | { ok: false; problem: Refused } | null;

async function call(op: "validate" | "commit", body: Record<string, unknown>, source: "excel" | "grid"): Promise<Answer> {
  try {
    const res = await fetch("/api/bff/territory-targets", { method: "POST", headers: { "Content-Type": "application/json" }, credentials: "same-origin", body: JSON.stringify({ op, body, source }) });
    const json = (await res.json().catch(() => ({}))) as { data?: SetResult } & Refused;
    return res.ok && json.data ? { ok: true, data: json.data } : { ok: false, problem: json };
  } catch {
    return null;
  }
}

const MEMBER_COLUMN: Record<string, string> = { route_code: "route", variant_id: "variant", qty_base: "quantity" };

/** Row errors of a refused submission: `body.rows/<index>/<member>` becomes row (1-based) and column. */
export function refusedRows(errors: { pointer?: string; code?: string }[] | undefined): TargetIssue[] {
  const out: TargetIssue[] = [];
  for (const e of errors ?? []) {
    const m = /rows\/(\d+)(?:\/(\w+))?$/.exec(e.pointer ?? "");
    if (m) out.push({ row: Number(m[1]) + 1, column: MEMBER_COLUMN[m[2] ?? ""] ?? "sheet", code: e.code ?? "generic" });
  }
  return out;
}

function refusal(a: Exclude<Answer, { ok: true }>): SubmitOutcome {
  if (a === null) return { kind: "network" };
  const issues = refusedRows(a.problem.errors);
  return issues.length > 0 ? { kind: "rows", issues } : { kind: "failed", code: a.problem.code ?? "ERR_INTERNAL", detail: a.problem.errors?.[0]?.code };
}

export async function submitTargetRows(s: TargetSubmission, source: "excel" | "grid"): Promise<SubmitOutcome> {
  const base = { batch_uuid: s.batch_uuid, territory_id: s.territory_id, month: s.month, rows: s.rows, grid_sha256: s.grid_sha256 };
  const check = await call("validate", base, source);
  if (!check?.ok) return refusal(check);
  if ((check.data.errors?.length ?? 0) > 0) return { kind: "rows", issues: check.data.errors!.map((e) => ({ row: e.row, column: e.column, code: e.code, ...(e.route_code ? { route: e.route_code } : {}) })) };
  const sent = await call("commit", { ...base, preview_sha256: check.data.content_sha256 }, source);
  return sent?.ok ? { kind: "ok", data: sent.data } : refusal(sent);
}
