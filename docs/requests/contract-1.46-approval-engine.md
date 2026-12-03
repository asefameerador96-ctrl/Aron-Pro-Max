# Contract 1.46.0: the approval engine (lane approval-core, 2026-12-02)

For the lead's approval as **D-LEAD-CONTRACT-146-01** (DECISIONS.md; the lead appends that ruling and this file cites it by id). The change is
additive except one response enum that gains a value; the oasdiff gate (`tools/ci/contract-breaking.sh`) reports that as breaking, and this file
is the lead-approved request that lets the same push (info.version bumped to 1.46.0; 1.41.0 to 1.45.0 are other lanes') pass. Records:
D-APPROVAL-CORE-01 to 06 (owner directive D-OWNER-CONFIG-PORTALS-01, maker-checker).

## The enum addition (the breaking-by-rule change)

- `AdminModule` gains `approvals` (a response enum: `Me.modules`, `UserAccess.modules`). Same pattern as `loyalty` in 1.13.0. No shipped client
  breaks: the field apps ignore `modules` (portal users only), and the web grants editor already knows the value (web/src/lib/admin/access-grants.ts
  GRANT_MODULES). `user_module_grant` accepts it from V0250 (NOT VALID) and V0251 (VALIDATE); the seed gives the seeded admin `approvals` r/w.

## New operations (tag `admin-approvals`, under `/v1/admin`)

- `listApprovalPolicies`, `getApprovalPolicy`, `putApprovalPolicy` (`/approval-policies`, `/approval-policies/{subject_type}`; saving is SUPERADMIN only, `If-Match` on the policy version).
- `listApprovals`, `submitApproval`, `getApproval`, `decideApproval`, `withdrawApproval` (`/approvals`, `/approvals/{request_id}`, `.../decide`, `.../withdraw`).
- `RouteTargetCommitResult` gains the optional `status` (`pending_approval`), `approval_request_id` and `approval_request_uuid`; only a Super Admin
  policy of maker_checker for `route_target_commit` produces them (the default is direct: the answer is unchanged).

Rollout: nothing changes for any user until a Super Admin saves a maker_checker policy for a subject type.
