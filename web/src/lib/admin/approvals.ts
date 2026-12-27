// Approvals (lane approval-core, D-APPROVAL-CORE-05, contract 1.46.0). Pure logic, no I/O: wire types from the generated contract, the
// view and status vocabularies, the before/after of a request summary, and the policy editor's draft -> request body (with the same shape
// rules the API repeats). The server stays the authority for scope, level, separation of duties and the deadlock guard.
import type { Role, Schemas } from "@/contract/types";
import type { MessageKey } from "@/lib/i18n";

export type ApprovalRequest = Schemas["ApprovalRequest"];
export type ApprovalSummary = Schemas["ApprovalRequestSummary"];
export type ApprovalPage = Schemas["ApprovalRequestPage"];
export type ApprovalPolicy = Schemas["ApprovalPolicy"];
export type ApprovalPolicyDetail = Schemas["ApprovalPolicyDetail"];
export type ApprovalPolicyList = Schemas["ApprovalPolicyList"];
export type ApprovalPolicyVersion = Schemas["ApprovalPolicyVersion"];
export type ApprovalStatus = Schemas["ApprovalStatus"];
export type ApprovalRole = Schemas["ApprovalRole"];
export type ApprovalTimelineEvent = Schemas["ApprovalTimelineEvent"];

export const APPROVAL_VIEWS = ["inbox", "mine", "all"] as const;
export type ApprovalView = (typeof APPROVAL_VIEWS)[number];
export const APPROVAL_STATUSES = ["pending", "approved", "rejected", "withdrawn", "superseded", "expired"] as const satisfies readonly ApprovalStatus[];
export const APPROVAL_ROLES = ["TSO", "DMO", "WM", "NATIONAL", "ADMIN", "SUPERADMIN"] as const satisfies readonly ApprovalRole[];

export const MAX_LEVELS = 5;
export const MAX_BANDS = 5;
export const COMMENT_MIN = 10;
export const COMMENT_MAX = 500;

/** The `view` of a query value: anything unknown is the inbox (the default of the API). */
export function parseView(v: string | undefined): ApprovalView {
  return (APPROVAL_VIEWS as readonly string[]).includes(v ?? "") ? (v as ApprovalView) : "inbox";
}

export function parseStatus(v: string | undefined): ApprovalStatus | undefined {
  return (APPROVAL_STATUSES as readonly string[]).includes(v ?? "") ? (v as ApprovalStatus) : undefined;
}

export const STATUS_KEYS: Record<ApprovalStatus, MessageKey> = {
  pending: "appr.status.pending",
  approved: "appr.status.approved",
  rejected: "appr.status.rejected",
  withdrawn: "appr.status.withdrawn",
  superseded: "appr.status.superseded",
  expired: "appr.status.expired",
};

export const STATUS_TONE: Record<ApprovalStatus, "success" | "warning" | "danger" | "offline" | "accent" | "quiet"> = {
  pending: "warning",
  approved: "success",
  rejected: "danger",
  withdrawn: "quiet",
  superseded: "quiet",
  expired: "offline",
};

export const ROLE_KEYS: Record<ApprovalRole, MessageKey> = {
  TSO: "appr.role.TSO",
  DMO: "appr.role.DMO",
  WM: "appr.role.WM",
  NATIONAL: "appr.role.NATIONAL",
  ADMIN: "appr.role.ADMIN",
  SUPERADMIN: "appr.role.SUPERADMIN",
};

/** Subject types the portal knows by name; a type another lane registers shows its key until its label is added here. */
export const SUBJECT_KEYS: Record<string, MessageKey> = {
  route_target_commit: "appr.subject.route_target_commit",
  territory_target_revise: "appr.subject.territory_target_revise",
  campaign_publish: "appr.subject.campaign_publish",
  kpi_def_commit: "appr.subject.kpi_def_commit",
  programme_activation: "appr.subject.programme_activation",
  gift_change: "appr.subject.gift_change",
  route_kpi_target_commit: "appr.subject.route_kpi_target_commit",
  supervisor_target_commit: "appr.subject.supervisor_target_commit",
  sales_plan_change: "appr.subject.sales_plan_change",
  astha_target_upload: "appr.subject.astha_target_upload",
  target_revision: "appr.subject.target_revision",
  audience_publish: "appr.subject.audience_publish",
};

export function roleKey(role: string): MessageKey {
  return (ROLE_KEYS as Record<string, MessageKey | undefined>)[role] ?? "appr.role.other";
}

/** Code points, as the API counts a comment. */
export const codePoints = (s: string): number => Array.from(s).length;

export type CommentCheck = "ok" | "too_short" | "too_long";

/** A rejection needs a comment of 10 to 500 characters; an approval takes none, or one of the same length. */
export function checkComment(decision: "approve" | "reject", comment: string): CommentCheck {
  const n = codePoints(comment.trim());
  if (n === 0) return decision === "reject" ? "too_short" : "ok";
  if (n < COMMENT_MIN) return "too_short";
  return n > COMMENT_MAX ? "too_long" : "ok";
}

/** The level numbers a request still needs, the one decided now, and the ones its value does not need (value bands). */
export function levelStates(r: Pick<ApprovalSummary, "levels_required" | "current_level" | "status"> & { policy: ApprovalPolicy }): { level: number; state: "done" | "now" | "later" | "skipped" }[] {
  return r.policy.levels.map((_, i) => {
    const level = i + 1;
    if (level > r.levels_required) return { level, state: "skipped" as const };
    if (r.status === "approved" || level < r.current_level) return { level, state: "done" as const };
    return { level, state: level === r.current_level && r.status === "pending" ? ("now" as const) : ("later" as const) };
  });
}

export interface SummaryDiff {
  before: bigint;
  after: bigint;
  delta: bigint;
}

const toBig = (v: unknown): bigint | null => (typeof v === "number" && Number.isInteger(v) ? BigInt(v) : typeof v === "string" && /^-?[0-9]{1,18}$/.test(v) ? BigInt(v) : null);

/**
 * The before/after of a request where the subject's summary carries it: the route x SKU target batch holds the total it replaces
 * (`replaced_total_qty_base`) and the new total (`total_qty_base`), exact integers in base units. Null for any other subject.
 */
export function summaryDiff(subjectType: string, summary: Record<string, unknown>): SummaryDiff | null {
  if (subjectType !== "route_target_commit") return null;
  const before = toBig(summary.replaced_total_qty_base);
  const after = toBig(summary.total_qty_base);
  if (before === null || after === null) return null;
  return { before, after, delta: after - before };
}

export interface SummaryRow {
  key: string;
  labelKey: MessageKey;
  value: string;
}

const SUMMARY_LABELS: Record<string, MessageKey> = {
  rows: "appr.sum.rows",
  routes: "appr.sum.routes",
  skus: "appr.sum.skus",
  months: "appr.sum.months",
  total_qty_base: "appr.sum.total_qty_base",
  replaced_rows: "appr.sum.replaced_rows",
  replaced_total_qty_base: "appr.sum.replaced_total_qty_base",
  code: "appr.sum.code",
  name_en: "appr.sum.name_en",
  kind: "appr.sum.kind",
  gifts: "appr.sum.gifts",
  op: "appr.sum.op",
  points_cost: "appr.sum.points_cost",
  points_cost_before: "appr.sum.points_cost_before",
  status: "appr.sum.status",
  active_from: "appr.sum.active_from",
  active_to: "appr.sum.active_to",
  programme_id: "appr.sum.programme_id",
  gift_id: "appr.sum.gift_id",
  // audience_publish (contract 1.57.0)
  label_en: "appr.sum.label_en",
  lookback_months: "appr.sum.lookback_months",
  leaf_count: "appr.sum.leaf_count",
  member_count_at_submit: "appr.sum.member_count_at_submit",
  as_of_month: "appr.sum.as_of_month",
};

/** The flat members of a summary as label rows, in the order the subject sent them; nested values are shown as compact JSON. */
export function summaryRows(summary: Record<string, unknown>, format: (n: bigint) => string): SummaryRow[] {
  return Object.entries(summary).map(([key, v]) => {
    const n = toBig(v);
    const value = n !== null ? format(n) : Array.isArray(v) ? v.map((x) => String(x)).join(", ") : v !== null && typeof v === "object" ? JSON.stringify(v) : String(v ?? "");
    return { key, labelKey: SUMMARY_LABELS[key] ?? "appr.sum.other", value };
  });
}

/** One line for the list: the first three summary members as `label value`, never more (a long Bangla label wraps in the cell). */
export function summaryLine(summary: Record<string, unknown>, label: (k: MessageKey) => string, format: (n: bigint) => string): string {
  return summaryRows(summary, format).slice(0, 3).map((r) => `${label(r.labelKey)} ${r.value}`).join(" · ");
}

// ------------------------------------------------------------------ policy editor

export interface PolicyDraft {
  mode: "direct" | "maker_checker";
  levels: ApprovalRole[][];
  bands: { upTo: string; levels: string }[];
  scopeRule: boolean;
  distinct: boolean;
  fallback: string;
  expire: string;
  effectiveFrom: string;
  reason: string;
}

export function draftOf(p: ApprovalPolicy, today: string): PolicyDraft {
  return {
    mode: p.mode,
    levels: p.levels.map((l) => [...l.roles]),
    bands: p.value_bands.map((b) => ({ upTo: String(b.up_to_mtk), levels: String(b.levels) })),
    scopeRule: p.scope_rule,
    distinct: p.distinct_approvers,
    fallback: p.fallback_user_id === null ? "" : String(p.fallback_user_id),
    expire: p.expire_after_days === null ? "" : String(p.expire_after_days),
    effectiveFrom: today,
    reason: "",
  };
}

export type DraftError = "levels" | "bands" | "number" | "reason";

const WHOLE = /^[0-9]{1,15}$/;

/** The request body of `putApprovalPolicy` from a draft, or the first rule it breaks. The uuid is the caller's (one per save attempt). */
export function policyBody(d: PolicyDraft, requestUuid: string): { ok: true; body: Record<string, unknown> } | { ok: false; error: DraftError } {
  const reason = d.reason.trim();
  if (codePoints(reason) < COMMENT_MIN || codePoints(reason) > COMMENT_MAX) return { ok: false, error: "reason" };
  if (d.mode === "direct") return { ok: true, body: { request_uuid: requestUuid, mode: "direct", effective_from: d.effectiveFrom, change_reason: reason } };
  if (d.levels.length < 1 || d.levels.length > MAX_LEVELS || d.levels.some((l) => l.length === 0)) return { ok: false, error: "levels" };
  const bands: { up_to_mtk: number; levels: number }[] = [];
  let prevUp = 0;
  let prevLv = 0;
  for (const b of d.bands) {
    if (!WHOLE.test(b.upTo.trim()) || !/^[1-5]$/.test(b.levels.trim())) return { ok: false, error: "bands" };
    const up = Number(b.upTo.trim());
    const lv = Number(b.levels.trim());
    if (!Number.isSafeInteger(up) || up < 1 || up <= prevUp || lv < prevLv || lv > d.levels.length) return { ok: false, error: "bands" };
    bands.push({ up_to_mtk: up, levels: lv });
    prevUp = up;
    prevLv = lv;
  }
  if (bands.length > MAX_BANDS) return { ok: false, error: "bands" };
  const fb = d.fallback.trim();
  if (fb !== "" && !/^[1-9][0-9]{0,14}$/.test(fb)) return { ok: false, error: "number" };
  const ex = d.expire.trim();
  if (ex !== "" && (!/^[0-9]{1,3}$/.test(ex) || Number(ex) < 1 || Number(ex) > 365)) return { ok: false, error: "number" };
  return {
    ok: true,
    body: {
      request_uuid: requestUuid,
      mode: "maker_checker",
      levels: d.levels.map((roles) => ({ roles: APPROVAL_ROLES.filter((r) => roles.includes(r)) })),
      value_bands: bands,
      scope_rule: d.scopeRule,
      distinct_approvers: d.distinct,
      fallback_user_id: fb === "" ? null : Number(fb),
      expire_after_days: ex === "" ? null : Number(ex),
      effective_from: d.effectiveFrom,
      change_reason: reason,
    },
  };
}

/** May this role save a policy? The route is SUPERADMIN only; the page shows the editor to nobody else. */
export const canSavePolicy = (role: Role | undefined): boolean => role === "SUPERADMIN";

/** Compact text of a policy's levels for a list cell: `1: TSO, DMO > 2: SUPERADMIN` (role codes, not translated: they are names). */
export function levelsText(p: ApprovalPolicy): string {
  return p.levels.map((l, i) => `${i + 1}: ${l.roles.join(", ")}`).join(" > ");
}
