// Whitelist of the admin write operations the portal may call through the BFF (POST /api/bff/admin-op).
// The browser names an operation by key; the server owns the method, the path, the roles and where the reason goes.
// A path or a body member is never taken from the browser, so the console cannot be turned into an open proxy.
import type { Role } from "@/contract/types";
import { hasRole, type RoleList } from "@/lib/auth/roles";

export type OpMethod = "POST" | "PATCH" | "PUT" | "DELETE";

export interface OpDef {
  method: OpMethod;
  /** Contract path with `{name}` placeholders filled from `params` (each must match PARAM_PATTERN). */
  path: string;
  /** A fixed query of the operation (a preview flag); never taken from the browser. */
  query?: string;
  /** Roles allowed to call it from the portal (the API repeats the check; this is the first gate). */
  roles: RoleList;
  /** Body member that carries the mandatory reason (ChangeReason, 10 to 500 code points); null = the operation has none. */
  reason: string | null;
  /** The operation needs If-Match (the row `version`). */
  ifMatch?: boolean;
  /** With `ifMatch`: the version 0 is valid too (a first save: nothing stored yet), approval policies only. */
  ifMatchFromZero?: boolean;
  /** The operation takes no request body (sent empty). */
  noBody?: boolean;
  /** Body members whose listed values need a stronger role than `roles` (the proxy answers 403). */
  /** The reason is stored when given (10..500 code points) but not required. */
  reasonOptional?: boolean;
  forbid?: { member: string; values: readonly string[] };
}

const ADMINS = ["ADMIN", "SUPERADMIN"] as const;
const SUPERS = ["SUPERADMIN"] as const;
const SUPPORT_UP = ["SUPPORT", "ADMIN", "SUPERADMIN"] as const;

export const OPS = {
  // F-ADM-033 working-day calendar
  "holiday.create": { method: "POST", path: "/v1/admin/calendar/holidays", roles: ADMINS, reason: "reason" },
  // F-ADM-022 / F-ADM-048 device OTP
  "device-otp.issue": { method: "POST", path: "/v1/admin/device-otps", roles: SUPPORT_UP, reason: "reason" },
  // F-ADM-013 and every config page: one change request (the registry decides applied, scheduled or pending approval)
  "config.change": { method: "POST", path: "/v1/admin/config/changes", roles: ADMINS, reason: "reason" },
  // F-ADM-042 P5 approve, reject, cancel, adopt (a note is the contract's reason member here)
  "config.decide": { method: "POST", path: "/v1/admin/config/changes/{change_id}/decision", roles: ADMINS, reason: "note" },
  // F-ADM-043 P6 revert or roll back to a version (always creates a NEW version)
  "config.rollback": { method: "POST", path: "/v1/admin/config/versions/{version}/rollback", roles: ADMINS, reason: "reason" },
  // F-ADM-009 / F-ADM-048 devices: suspend, revoke, reactivate (revoke blocks sync, never local capture)
  "device.state": { method: "POST", path: "/v1/admin/devices/{device_id}/state", roles: SUPPORT_UP, reason: "reason" },
  // D-OWNER-MDM-02 iii lab exemption: lets ONE phone run with Developer options on for 1 to 14 days (the ADB device walks); Super Admin and an Admin with the mdm write grant; audited
  "device.lab-exemption.grant": { method: "PUT", path: "/v1/admin/devices/{device_id}/lab-exemption", roles: ADMINS, reason: null },
  "device.lab-exemption.revoke": { method: "DELETE", path: "/v1/admin/devices/{device_id}/lab-exemption", roles: ADMINS, reason: null, noBody: true },
  // remote directives carry no reason member in the contract; they never change data (docs/24 s10)
  "device.directive": { method: "POST", path: "/v1/admin/devices/{device_id}/directives", roles: SUPPORT_UP, reason: null },
  // F-ADM-078 replace-device wizard
  "device.replace": { method: "POST", path: "/v1/admin/devices/{device_id}/replace", roles: SUPPORT_UP, reason: "reason" },
  // F-ADM-027 / P12 releases: register a CI-built APK (draft), change rollout, block or retire; only a SUPERADMIN publishes (docs/24 s8.5)
  "release.create": { method: "POST", path: "/v1/admin/releases", roles: ADMINS, reason: null },
  "release.update": { method: "PATCH", path: "/v1/admin/releases/{release_id}", roles: ADMINS, reason: "change_reason", ifMatch: true, forbid: { member: "status", values: ["published"] } },
  "release.publish": { method: "PATCH", path: "/v1/admin/releases/{release_id}", roles: SUPERS, reason: "change_reason", ifMatch: true },
  // F-ADM-030 / P14 quarantine review: accept, accept with fix (re-map), discard, return to device
  // F-ADM-030b: a held phone memo that is the same memo as a paper backfill (same SR, outlet, lines and money): releases its held collections onto the paper memo
  "quarantine.match-backfill": { method: "POST", path: "/v1/admin/quarantine/{quarantine_id}/match-backfill", roles: SUPPORT_UP, reason: "reason" },
  "quarantine.resolve": { method: "POST", path: "/v1/admin/quarantine/{quarantine_id}/resolve", roles: ADMINS, reason: "reason" },
  // N-045 enrolment QR: tokens carry a note, not a reason; the secret is shown once
  "enrolment.create": { method: "POST", path: "/v1/admin/enrolment-tokens", roles: SUPPORT_UP, reason: null },
  "enrolment.revoke": { method: "POST", path: "/v1/admin/enrolment-tokens/{token_id}/revoke", roles: SUPPORT_UP, reason: null, noBody: true },
  // D-MDM-01 MDM section (docs/34 s5): commands carry a client UUID (idempotent), a factory reset waits for a second approver
  "mdm.command": { method: "POST", path: "/v1/admin/mdm/devices/{device_id}/commands", roles: ADMINS, reason: "reason" },
  "mdm.decide": { method: "POST", path: "/v1/admin/mdm/commands/{command_id}/decision", roles: ADMINS, reason: "reason" },
  "mdm.assign": { method: "PUT", path: "/v1/admin/mdm/devices/{device_id}/policy", roles: ADMINS, reason: "reason" },
  "mdm.policy.create": { method: "POST", path: "/v1/admin/mdm/policies", roles: ADMINS, reason: "reason" },
  "mdm.policy.update": { method: "PUT", path: "/v1/admin/mdm/policies/{policy_id}", roles: ADMINS, reason: "reason" },
  "mdm.enrolment.create": { method: "POST", path: "/v1/admin/mdm/enrolment-tokens", roles: ADMINS, reason: null },
  "mdm.enrolment.revoke": { method: "POST", path: "/v1/admin/mdm/enrolment-tokens/{token_id}/revoke", roles: ADMINS, reason: null, noBody: true },
  // F-ADM-029 / F-ADM-052 reopen a final-submitted zone-day (cfg.day.reopen_roles: admin)
  // tso-manual W1 (FS-14, D-TSO-MAN-29): cfg.day.reopen_roles defaults to ADMIN and SUPERADMIN; the form adds client_uuid (idempotent)
  "day.reopen": { method: "POST", path: "/v1/day/reopen", roles: ADMINS, reason: "reason" },
  // F-ADM-057 entry unlock grants replace "call support" for back-dated web entry
  "entry-unlock.create": { method: "POST", path: "/v1/admin/entry-unlocks", roles: SUPPORT_UP, reason: "reason" },
  "entry-unlock.expire": { method: "POST", path: "/v1/admin/entry-unlocks/{unlock_id}/expire", roles: SUPPORT_UP, reason: null, noBody: true },
  // F-ADM-067 print templates: a new version, future-dated; phones print it after their next sync
  "print-template.create": { method: "POST", path: "/v1/admin/print-templates", roles: ADMINS, reason: "change_reason" },
  // F-ADM-025 supervisory targets (AMO call targets by month)
  "supervisor-targets.put": { method: "PUT", path: "/v1/admin/supervisor-targets", roles: ADMINS, reason: "change_reason" },
  // F-ADM-036 dues adjustment: maker proposes, a different checker (SUPERADMIN, docs/24 s8.5) decides
  "dues.create": { method: "POST", path: "/v1/admin/dues-adjustments", roles: ADMINS, reason: "reason" },
  "dues.decide": { method: "POST", path: "/v1/admin/dues-adjustments/{adjustment_id}/decision", roles: SUPERS, reason: "note" },
  // Wave 4 (docs/34 s1): module grants of an ADMIN or brand scope of a BRAND user; Super Admin only (contract putUserAccess).
  // Fold duplicate houses into one (contract mergeHouses): zones move to the kept house, merged ones become inactive; If-Match is the kept house version.
  "house.merge": { method: "POST", path: "/v1/admin/geo/house/merge", roles: ADMINS, reason: "change_reason", ifMatch: true },
  "user-access.put": { method: "PUT", path: "/v1/admin/users/{id}/access", roles: SUPERS, reason: "change_reason", ifMatch: true },
  // web-admin-2 (contract 1.63.0, D-WEBADMIN-04): give a role preset to an ADMIN. The same contract operation with `preset_code` only; an ADMIN may
  // call it and the API decides whether its own profile delegates that preset (the body is held to `preset_code` in op-rules).
  "user-access.preset": { method: "PUT", path: "/v1/admin/users/{id}/access", roles: ADMINS, reason: "change_reason", ifMatch: true },
  // web-admin-2: the role presets (createRolePreset, updateRolePreset); Super Admin only.
  "role-preset.create": { method: "POST", path: "/v1/admin/role-presets", roles: SUPERS, reason: "change_reason" },
  "role-preset.update": { method: "PUT", path: "/v1/admin/role-presets/{code}", roles: SUPERS, reason: "change_reason", ifMatch: true },
  // Wave 4 route monthly targets (D-TARGET-MIN-01): preview (dry run, no reason, writes nothing) then commit; idempotent by batch_uuid. REQUEST: docs/requests/backend-admin-route-targets.md
  "route-targets.validate": { method: "PUT", path: "/v1/admin/route-targets", roles: ADMINS, reason: null },
  "route-targets.commit": { method: "PUT", path: "/v1/admin/route-targets", roles: ADMINS, reason: "change_reason" },
  // target-portal-2 (D-TARGET-PORTAL-10..13, contract 1.56.0): wing, division, territory and zone targets: preview (dry run, no reason, writes nothing) then commit with the preview hash; idempotent by batch_uuid. The API judges scope from the token.
  "level-targets.validate": { method: "PUT", path: "/v1/admin/targets", roles: ADMINS, reason: null },
  "level-targets.commit": { method: "PUT", path: "/v1/admin/targets", roles: ADMINS, reason: "change_reason" },
  // KPI targets of the SR programme screens (contract 1.22.0, D-TKPI): one section per request; same preview-then-commit contract as the route targets.
  "kpi-targets.validate": { method: "PUT", path: "/v1/admin/route-kpi-targets", roles: ADMINS, reason: null },
  "kpi-targets.commit": { method: "PUT", path: "/v1/admin/route-kpi-targets", roles: ADMINS, reason: "change_reason" },
  // Shop lists by outlet code (contract 1.78.0, D-CAMPAIGN-SHOPS-01): the shops of a programme, and the Astha retailers of a quarter (that one previews by a query flag).
  "programme-shops.validate": { method: "PUT", path: "/v1/admin/programmes/{id}/shops", roles: ADMINS, reason: null },
  "programme-shops.commit": { method: "PUT", path: "/v1/admin/programmes/{id}/shops", roles: ADMINS, reason: "change_reason" },
  "astha-targets.validate": { method: "PUT", path: "/v1/programmes/astha/targets", query: "dry_run=true", roles: ADMINS, reason: null },
  "astha-targets.commit": { method: "PUT", path: "/v1/programmes/astha/targets", roles: ADMINS, reason: "change_reason" },
  // Wave 4 outlet import (docs/34 s2: channel mandatory): preview, then commit. REQUEST: docs/requests/backend-admin-outlet-import.md
  "outlet-import.validate": { method: "POST", path: "/v1/admin/outlets/import", roles: ADMINS, reason: null },
  "outlet-import.commit": { method: "POST", path: "/v1/admin/outlets/import", roles: ADMINS, reason: "change_reason" },
  // F-ADM-064 role x menu x action matrix: a C3 change request, second SUPERADMIN approves
  "permissions.put": { method: "PUT", path: "/v1/admin/permissions/roles/{role}", roles: SUPERS, reason: "reason" },
  // F-ADM-024 paper backfill: a dead-phone day keyed by printed memo number, source manual
  "paper-backfill.create": { method: "POST", path: "/v1/admin/data-entry", roles: SUPPORT_UP, reason: "reason" },
  // tso-manual W1: the support desk (TK-16, D-TSO-MAN-20/21; contract updateSupportTicket, addSupportTicketEvent). The API checks the
  // desk permission (support.ticket.manage) and, for an ADMIN, the `support` module. No ChangeReason member: a desk action is
  // idempotent by `op_uuid` and carries `expected_version` (the version read); a reply is idempotent by `event_uuid`. The cancel
  // reason and the resolution notes are members of the update itself.
  "ticket.update": { method: "PATCH", path: "/v1/support/tickets/{ticket_uuid}", roles: SUPPORT_UP, reason: null },
  "ticket.event": { method: "POST", path: "/v1/support/tickets/{ticket_uuid}/events", roles: SUPPORT_UP, reason: null },
  // approval-core (D-APPROVAL-CORE-05, contract 1.46.0): a policy is saved by a Super Admin only, as a new version; If-Match is the latest version (0 = none stored yet)
  "approval.policy.put": { method: "PUT", path: "/v1/admin/approval-policies/{subject_type}", roles: SUPERS, reason: "change_reason", ifMatch: true, ifMatchFromZero: true },
  // kpi-registry (D-OWNER-CONFIG-PORTALS-01, contract 1.54.0): the next version of a KPI definition, or the key itself (If-Match 0); the approval policy decides applied or pending
  "kpi.def.put": { method: "PUT", path: "/v1/admin/kpi-defs/{key}", roles: ADMINS, reason: "change_reason", ifMatch: true, ifMatchFromZero: true },
} as const satisfies Record<string, OpDef>;

/** Web-role operations (the TSO's own pages live outside /admin): served by /api/bff/team-op, gated by the web roles. */
export const TEAM_OPS = {
  // F-WEB-051 web Final Submit (same server rule as the app: online only, once per zone and day)
  // tso-manual W1 (FS-18): only roles the API can accept: the TSO, and DMO or WM when cfg.day.final_submit_delegate_roles lists
  // them (bounds "subset of DMO, WM"); an ADMIN or SUPERADMIN is always 403 there, so the proxy no longer forwards them.
  "day.final-submit": { method: "POST", path: "/v1/day/final-submit", roles: ["TSO", "DMO", "WM"], reason: null },
  // F-WEB-051 Delete Section Data: an audited void with a reason, only before Final Submit
  "day.data-void": { method: "POST", path: "/v1/admin/data-void", roles: ["TSO", "ADMIN", "SUPERADMIN"], reason: "reason", forbid: { member: "scope", values: ["all", "app_memos"] } },
  // F-WEB-050 Web Entry (route-day aggregate): a re-save replaces the entry and needs a reason (change_reason)
  "web-entry.save": { method: "POST", path: "/v1/web-entry/route-day", roles: ["TSO", "ADMIN", "SUPERADMIN"], reason: "change_reason", reasonOptional: true },
  // F-WEB-052 / F-WEB-060 market and warehouse QC entry (warehouse needs a reason and the warehouse QC permission)
  // approval-core: decide or withdraw an approval request. The approver levels (TSO, DMO, WM) work outside the admin portal group, so these two go through the team-op proxy; the API judges the level, scope and separation of duties.
  // The comment (10 to 500 characters) is required to reject; the page enforces that, the API repeats it. If-Match is the request row_version.
  "approval.decide": { method: "POST", path: "/v1/admin/approvals/{request_id}/decide", roles: ["TSO", "DMO", "WM", "NATIONAL", "ADMIN", "SUPERADMIN"], reason: "comment", reasonOptional: true, ifMatch: true },
  "approval.withdraw": { method: "POST", path: "/v1/admin/approvals/{request_id}/withdraw", roles: ["TSO", "DMO", "WM", "ADMIN", "SUPERADMIN"], reason: "comment", reasonOptional: true },
  "qc-entry.save": { method: "POST", path: "/v1/web-entry/qc", roles: ["TSO", "ADMIN", "SUPERADMIN"], reason: "reason", reasonOptional: true },
} as const satisfies Record<string, OpDef>;

/**
 * tso-manual W1 (FS-18). Who opens the web Final Submit page (the preview and Delete Section Data; the menu's roles), and who
 * gets its Submit button: only the roles POST /v1/day/final-submit accepts with the shipped config, i.e. the TSO. A DMO or WM
 * is accepted only when cfg.day.final_submit_delegate_roles lists the role; that key is server-only (default []), so the page
 * cannot know it; the preview's `can_submit` (contract 1.10.0, R-W-06) now says it, see finalSubmitButton.
 * The page roles include WM (fix round): the menu lists Final Submit for a WM, the preview API serves any role in reach, and a WM
 * may be a delegate (the proxy forwards a WM submit).
 */
export const FINAL_SUBMIT_PAGE_ROLES = ["TSO", "DMO", "WM", "ADMIN", "SUPERADMIN"] as const satisfies RoleList;
/** The fallback of finalSubmitButton: who gets the button when the preview does not say (a server before contract 1.10.0's
 *  integration round): the TSO alone, the role the API accepts with the shipped config. */
export const FINAL_SUBMIT_BUTTON_ROLES = ["TSO"] as const satisfies RoleList;

/**
 * tso-manual X3 (R-W-13 (3), R-W-06 (1)). Whether the Final Submit page offers its Submit button to this caller for this preview:
 * `FinalSubmitPreview.can_submit` when the server sends it (its role rule with cfg.day.final_submit_delegate_roles, so a delegated
 * DMO or WM gets the button and a TSO can be told no), else the TSO-only rule above. Never for a role the team-op proxy does not
 * forward (`day.final-submit`: TSO, DMO, WM), so a server that says yes to another role cannot produce a button that always fails.
 * Whether the zone-day is already submitted stays the view's own check (`already_submitted`).
 */
export function finalSubmitButton(role: Role | undefined, preview: { can_submit?: boolean } | null | undefined): boolean {
  if (!hasRole(role, TEAM_OPS["day.final-submit"].roles)) return false;
  return preview?.can_submit ?? hasRole(role, FINAL_SUBMIT_BUTTON_ROLES);
}

export type TeamOpKey = keyof typeof TEAM_OPS;
export type OpKey = keyof typeof OPS;

export const PARAM_PATTERN = /^[A-Za-z0-9_:-][A-Za-z0-9_.:-]{0,63}$/; // never starts with a dot: ".." must not climb out of the path

export function isOpKey(k: unknown): k is OpKey {
  return typeof k === "string" && Object.prototype.hasOwnProperty.call(OPS, k);
}
export function isTeamOpKey(k: unknown): k is TeamOpKey {
  return typeof k === "string" && Object.prototype.hasOwnProperty.call(TEAM_OPS, k);
}

/** Fill `{name}` placeholders; null when a value is missing or has a forbidden character. */
export function fillPath(template: string, params: Record<string, unknown> | undefined): string | null {
  let bad = false;
  const out = template.replace(/\{(\w+)\}/g, (_m, name: string) => {
    const v = params?.[name];
    const s = typeof v === "number" ? String(v) : typeof v === "string" ? v : "";
    if (!PARAM_PATTERN.test(s)) {
      bad = true;
      return "";
    }
    return encodeURIComponent(s);
  });
  return bad ? null : out;
}
