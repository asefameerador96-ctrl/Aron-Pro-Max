// D-APPROVAL-CORE-05 (T1): the approvals pages and their pure logic: view and status vocabularies, the comment rule, level states, the
// before/after of a request, the policy draft -> body rules, the op whitelist (decide, withdraw, policy save with If-Match 0), role and
// module gates, and the rendered states (list, empty, detail with timeline and diff, editor, read-only policy, long Bangla).
import type * as PageMod from "@/components/admin/kit/page";
import type * as ModulesMod from "@/lib/admin/modules";
import type { ReactElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { beforeEach, describe, expect, it, vi } from "vitest";

const hooks = vi.hoisted(() => ({ role: "SUPERADMIN" as string, grants: null as Record<string, "r" | "w"> | null, locale: "en" as string }));
vi.mock("next/navigation", () => ({ useRouter: () => ({ refresh() {}, push() {} }), notFound() { throw new Error("notFound"); }, redirect() { throw new Error("redirect"); } }));
vi.mock("@/lib/auth/require", () => ({ requireSession: async () => ({ at: "tok", user: { role: hooks.role, user_id: 7 } }), currentPath: async () => "/admin/approvals" }));
vi.mock("@/lib/auth/service", () => ({ getLocale: async () => hooks.locale }));
const api = vi.hoisted(() => ({ apiGet: vi.fn() }));
vi.mock("@/components/admin/kit/page", async (orig) => ({ ...(await orig<typeof PageMod>()), apiGet: api.apiGet }));
vi.mock("@/lib/admin/modules", async (orig) => ({ ...(await orig<typeof ModulesMod>()), loadGrants: async () => hooks.grants }));

import ApprovalDetailPage from "@/app/admin/approvals/[id]/page";
import ApprovalsPage from "@/app/admin/approvals/page";
import ApprovalPoliciesPage from "@/app/admin/approvals/policies/page";
import { ApprovalDetailView } from "@/components/admin/approvals/approval-detail-view";
import { ApprovalsView } from "@/components/admin/approvals/approvals-view";
import { PoliciesView } from "@/components/admin/approvals/policies-view";
import { I18nProvider } from "@/components/i18n-provider";
import { canOp, canTeamOp } from "@/lib/admin/access";
import {
  checkComment, draftOf, levelStates, levelsText, parseStatus, parseView, policyBody, summaryDiff, summaryLine, summaryRows, type ApprovalPolicy, type ApprovalRequest, type ApprovalSummary,
} from "@/lib/admin/approvals";
import { fillPath, OPS, TEAM_OPS } from "@/lib/admin/ops";
import { moduleOfApiPath, moduleOfPage } from "@/lib/admin/modules";
import { accessFor, hasRole, APPROVAL_PAGE_ROLES } from "@/lib/auth/roles";
import { apprBn, apprEn } from "@/lib/i18n/messages-approvals";
import { menuFor } from "@/lib/menu/menu";

const ok = <T,>(data: T) => ({ ok: true as const, status: 200, data });
const under = (el: ReactElement, locale: "en" | "bn" = "en") => renderToStaticMarkup(<I18nProvider locale={locale}>{el}</I18nProvider>);
const render = async (p: Promise<ReactElement> | ReactElement) => renderToStaticMarkup(await p);
beforeEach(() => { vi.resetAllMocks(); hooks.role = "SUPERADMIN"; hooks.grants = null; hooks.locale = "en"; });

const policy = (over: Partial<ApprovalPolicy> = {}): ApprovalPolicy => ({
  subject_type: "route_target_commit", version: 2, mode: "maker_checker", levels: [{ roles: ["TSO", "DMO"] }, { roles: ["SUPERADMIN"] }], value_bands: [{ up_to_mtk: 1000, levels: 1 }],
  scope_rule: true, distinct_approvers: true, fallback_user_id: null, expire_after_days: 14, effective_from: "2026-12-01", ...over,
});
const summary = { rows: 12, routes: 3, skus: 4, months: ["2027-01"], total_qty_base: 12000, replaced_rows: 5, replaced_total_qty_base: 9000 };
const row = (over: Partial<ApprovalSummary> = {}): ApprovalSummary => ({
  request_id: 41, request_uuid: "5f0d3f0e-6f43-4c0c-9a5e-2f8e8e9e0a11", subject_type: "route_target_commit", subject_id: "5f0d3f0e-6f43-4c0c-9a5e-2f8e8e9e0a11", subject_version: null, status: "pending",
  maker_user_id: 9, maker_username: "admin1001", maker_role: "ADMIN", reason: "Monthly target sheet from the sales head", summary, payload_hash: "a".repeat(64), value_mtk: null, policy_version: 2,
  levels_required: 2, current_level: 1, current_level_roles: ["TSO", "DMO"], row_version: 3, created_at: "2026-12-02T04:00:00Z", business_date: "2026-12-02", expires_at: null, closed_at: null, applied: false, ...over,
});
const detail = (over: Partial<ApprovalRequest> = {}): ApprovalRequest => ({
  ...row(), policy: policy(), scope_zone_ids: [1, 2], can_decide: true, can_withdraw: false,
  timeline: [
    { kind: "submitted", at: "2026-12-02T04:00:00Z", user_id: 9, username: "admin1001", comment: "Monthly target sheet from the sales head" },
    { kind: "approved_level", at: "2026-12-02T05:00:00Z", user_id: 5, username: "tso1001", level: 1, role: "TSO", comment: "Looks right to me", business_date: "2026-12-02" },
  ], ...over,
});

describe("vocabularies and the comment rule", () => {
  it("the view is the inbox unless it is one of the three", () => {
    expect(parseView("mine")).toBe("mine"); expect(parseView("all")).toBe("all"); expect(parseView("zones=1")).toBe("inbox"); expect(parseView(undefined)).toBe("inbox");
    expect(parseStatus("rejected")).toBe("rejected"); expect(parseStatus("bogus")).toBeUndefined();
  });
  it("a rejection needs 10 to 500 characters, an approval takes none or a proper one", () => {
    expect(checkComment("reject", "")).toBe("too_short"); expect(checkComment("reject", "too short")).toBe("too_short"); expect(checkComment("reject", "Not matching the sheet")).toBe("ok");
    expect(checkComment("approve", "")).toBe("ok"); expect(checkComment("approve", "ok")).toBe("too_short"); expect(checkComment("approve", "x".repeat(501))).toBe("too_long");
    expect(checkComment("reject", "ভুল সংখ্যা আছে, আবার দিন")).toBe("ok"); // counted in code points, not bytes
  });
  it("level states: done, now, later and skipped by the value band", () => {
    const r = { ...row({ levels_required: 1, current_level: 1 }), policy: policy() };
    expect(levelStates(r).map((s) => s.state)).toEqual(["now", "skipped"]);
    expect(levelStates({ ...row({ current_level: 2 }), policy: policy() }).map((s) => s.state)).toEqual(["done", "now"]);
    expect(levelStates({ ...row({ status: "approved", current_level: 2 }), policy: policy() }).map((s) => s.state)).toEqual(["done", "done"]);
    expect(levelStates({ ...row({ status: "rejected", current_level: 1 }), policy: policy() }).map((s) => s.state)).toEqual(["later", "later"]);
  });
  it("the before and after of a route target batch are exact integers, and other subjects have none", () => {
    expect(summaryDiff("route_target_commit", summary)).toEqual({ before: 9000n, after: 12000n, delta: 3000n });
    expect(summaryDiff("route_target_commit", { ...summary, total_qty_base: 100 })?.delta).toBe(-8900n);
    expect(summaryDiff("route_target_commit", { rows: 1 })).toBeNull(); expect(summaryDiff("other_thing", summary)).toBeNull();
  });
  it("summary rows keep the subject's order and format whole numbers", () => {
    const rows = summaryRows(summary, (n) => `#${n}`);
    expect(rows.map((r) => r.key)).toEqual(["rows", "routes", "skus", "months", "total_qty_base", "replaced_rows", "replaced_total_qty_base"]);
    expect(rows[0]).toMatchObject({ labelKey: "appr.sum.rows", value: "#12" }); expect(rows[3]!.value).toBe("2027-01");
    expect(summaryLine(summary, (k) => k, (n) => String(n)).split(" · ")).toHaveLength(3);
    expect(summaryRows({ x: { a: 1 } }, String)[0]).toMatchObject({ labelKey: "appr.sum.other", value: '{"a":1}' });
  });
  it("levels text lists the role codes", () => { expect(levelsText(policy())).toBe("1: TSO, DMO > 2: SUPERADMIN"); });
});

describe("the policy draft", () => {
  const uuid = "5f0d3f0e-6f43-4c0c-9a5e-2f8e8e9e0a11";
  const draft = () => ({ ...draftOf(policy(), "2026-12-02"), reason: "Two eyes on route targets" });
  it("a valid draft becomes the request body, roles in the contract's order", () => {
    const r = policyBody({ ...draft(), levels: [["DMO", "TSO"], ["SUPERADMIN"]], fallback: "77" }, uuid);
    expect(r.ok && r.body).toEqual({
      request_uuid: uuid, mode: "maker_checker", levels: [{ roles: ["TSO", "DMO"] }, { roles: ["SUPERADMIN"] }], value_bands: [{ up_to_mtk: 1000, levels: 1 }], scope_rule: true, distinct_approvers: true,
      fallback_user_id: 77, expire_after_days: 14, effective_from: "2026-12-02", change_reason: "Two eyes on route targets",
    });
  });
  it("direct needs only the reason and the date", () => {
    const r = policyBody({ ...draft(), mode: "direct" }, uuid);
    expect(r.ok && r.body).toEqual({ request_uuid: uuid, mode: "direct", effective_from: "2026-12-02", change_reason: "Two eyes on route targets" });
  });
  it("the first broken rule is named", () => {
    expect(policyBody({ ...draft(), reason: "short" }, uuid)).toEqual({ ok: false, error: "reason" });
    expect(policyBody({ ...draft(), levels: [] }, uuid)).toEqual({ ok: false, error: "levels" });
    expect(policyBody({ ...draft(), levels: [["TSO"], []] }, uuid)).toEqual({ ok: false, error: "levels" });
    expect(policyBody({ ...draft(), levels: Array.from({ length: 6 }, () => ["TSO" as const]) }, uuid)).toEqual({ ok: false, error: "levels" });
    expect(policyBody({ ...draft(), bands: [{ upTo: "500", levels: "1" }, { upTo: "500", levels: "2" }] }, uuid)).toEqual({ ok: false, error: "bands" });
    expect(policyBody({ ...draft(), bands: [{ upTo: "500", levels: "3" }] }, uuid)).toEqual({ ok: false, error: "bands" }); // above the level count
    expect(policyBody({ ...draft(), bands: [{ upTo: "500", levels: "2" }, { upTo: "900", levels: "1" }] }, uuid)).toEqual({ ok: false, error: "bands" });
    expect(policyBody({ ...draft(), bands: [{ upTo: "12.5", levels: "1" }] }, uuid)).toEqual({ ok: false, error: "bands" });
    expect(policyBody({ ...draft(), fallback: "0" }, uuid)).toEqual({ ok: false, error: "number" });
    expect(policyBody({ ...draft(), expire: "366" }, uuid)).toEqual({ ok: false, error: "number" });
  });
});

describe("whitelist, roles and modules", () => {
  it("deciding and withdrawing go through the team proxy for the approver levels; the policy save is Super Admin only and may carry version 0", () => {
    for (const role of ["TSO", "DMO", "WM", "ADMIN", "SUPERADMIN"] as const) { expect(canTeamOp("approval.decide", role)).toBe(true); expect(canTeamOp("approval.withdraw", role)).toBe(true); }
    // the National level decides the last step of a territory target and submits nothing, so it has nothing to withdraw
    expect(canTeamOp("approval.decide", "NATIONAL")).toBe(true); expect(canTeamOp("approval.withdraw", "NATIONAL")).toBe(false);
    for (const role of ["BRAND", "SUPPORT", "SR", "AMO"] as const) expect(canTeamOp("approval.decide", role)).toBe(false);
    expect(canOp("approval.policy.put", "SUPERADMIN")).toBe(true); expect(canOp("approval.policy.put", "ADMIN")).toBe(false);
    expect(OPS["approval.policy.put"]).toMatchObject({ method: "PUT", ifMatch: true, ifMatchFromZero: true, reason: "change_reason" });
    expect(TEAM_OPS["approval.decide"]).toMatchObject({ method: "POST", reason: "comment", reasonOptional: true, ifMatch: true });
    expect(fillPath(TEAM_OPS["approval.decide"].path, { request_id: "41" })).toBe("/v1/admin/approvals/41/decide");
    expect(fillPath(OPS["approval.policy.put"].path, { subject_type: "route_target_commit" })).toBe("/v1/admin/approval-policies/route_target_commit");
    expect(fillPath(TEAM_OPS["approval.decide"].path, { request_id: "../x" })).toBeNull();
  });
  it("the pages belong to the approvals module and the approver levels may open them", () => {
    expect(moduleOfPage("/admin/approvals")).toBe("approvals"); expect(moduleOfPage("/admin/approvals/policies")).toBe("approvals");
    expect(moduleOfApiPath("/v1/admin/approvals/41/decide")).toBe("approvals"); expect(moduleOfApiPath("/v1/admin/approval-policies/x")).toBe("approvals");
    for (const r of ["TSO", "DMO", "WM", "NATIONAL", "ADMIN", "SUPERADMIN"] as const) expect(accessFor(r, "/admin/approvals/12"), r).toBe("ok");
    for (const r of ["SUPPORT", "BRAND", "TOP"] as const) expect(accessFor(r, "/admin/approvals"), r).toBe("forbidden");
    expect(hasRole("WM", APPROVAL_PAGE_ROLES)).toBe(true);
  });
  it("the menu lists approvals for the approver levels and the admins only", () => {
    const has = (r: Parameters<typeof menuFor>[0]) => menuFor(r).flatMap((s) => s.items).some((i) => i.href === "/admin/approvals");
    for (const r of ["TSO", "DMO", "WM", "NATIONAL", "ADMIN", "SUPERADMIN"] as const) expect(has(r), r).toBe(true);
    for (const r of ["SUPPORT", "BRAND", "TOP", "ANALYST"] as const) expect(has(r), r).toBe(false);
  });
  it("every approvals string exists in both languages", () => {
    const keys = Object.keys(apprEn) as (keyof typeof apprEn)[];
    expect(keys.length).toBeGreaterThan(60);
    expect(Object.keys(apprBn).sort()).toEqual([...keys].sort());
    for (const k of keys) { expect(apprEn[k], k).toBeTruthy(); expect(apprBn[k], k).toBeTruthy(); }
  });
});

describe("the list", () => {
  it("renders rows with status, level, summary and the link; the inbox hides the status filter", () => {
    const h = under(<ApprovalsView locale="en" view="inbox" rows={[row()]} nextCursor="abc" canSeePolicies />);
    expect(h).toContain("Route x SKU target batch"); expect(h).toContain("Waiting"); expect(h).toContain("1 of 2"); expect(h).toContain("/admin/approvals/41"); expect(h).toContain("admin1001");
    expect(h).not.toContain('data-testid="status-filter"'); expect(h).toContain("cursor=abc"); expect(h).toContain("/admin/approvals/policies");
  });
  it("shows the status filter for my requests and the empty state of each view", () => {
    const mine = under(<ApprovalsView locale="en" view="mine" status="rejected" rows={[]} nextCursor={null} canSeePolicies={false} />);
    expect(mine).toContain('data-testid="status-filter"'); expect(mine).toContain("You have not made any request."); expect(mine).not.toContain("/admin/approvals/policies");
    expect(under(<ApprovalsView locale="en" view="inbox" rows={[]} nextCursor={null} canSeePolicies />)).toContain("Nothing is waiting for your approval.");
    expect(under(<ApprovalsView locale="en" view="all" rows={[]} nextCursor={null} canSeePolicies />)).toContain("No request in your reach.");
  });
  it("renders in Bangla with a long summary and a long maker name without a fixed width", () => {
    const long = row({ maker_username: "a-very-long-user-name-that-must-wrap-inside-its-cell-1234567890", summary: { ...summary, months: ["2027-01", "2027-02", "2027-03"] } });
    const h = under(<ApprovalsView locale="bn" view="all" rows={[long]} nextCursor={null} canSeePolicies />, "bn");
    expect(h).toContain("অনুমোদন"); expect(h).toContain("রুট x এসকেইউ টার্গেট ব্যাচ"); expect(h).toContain("a-very-long-user-name"); expect(h).toContain("break-words"); expect(h).not.toMatch(/\bw-\[\d+px\]/);
  });
  it("the page asks the API for the view the query names and never sends a scope", async () => {
    api.apiGet.mockResolvedValue(ok({ items: [row()], next_cursor: null }));
    const h = await render(ApprovalsPage({ searchParams: Promise.resolve({ view: "mine", status: "pending", zone_ids: "1,2" }) }) as Promise<ReactElement>);
    expect(api.apiGet).toHaveBeenCalledWith("/v1/admin/approvals", "tok", { view: "mine", status: "pending", cursor: undefined, limit: 50 });
    expect(h).toContain("approvals-page");
  });
  it("an API failure shows the portal's error, a role without the page and an ADMIN without the grant are refused", async () => {
    api.apiGet.mockResolvedValue({ ok: false as const, status: 500, problem: { code: "ERR_INTERNAL" } });
    expect(await render(ApprovalsPage({ searchParams: Promise.resolve({}) }) as Promise<ReactElement>)).toContain('data-testid="api-error"');
    hooks.role = "SUPPORT";
    expect(await render(ApprovalsPage({ searchParams: Promise.resolve({}) }) as Promise<ReactElement>)).toContain('data-testid="forbidden"');
    hooks.role = "ADMIN"; hooks.grants = { masterdata: "w" };
    api.apiGet.mockClear();
    expect(await render(ApprovalsPage({ searchParams: Promise.resolve({}) }) as Promise<ReactElement>)).toContain('data-testid="forbidden"');
    expect(api.apiGet).not.toHaveBeenCalled();
  });
});

describe("the detail", () => {
  it("shows the summary, the before and after, the policy levels, the timeline and the decision controls", () => {
    const h = under(<ApprovalDetailView locale="en" r={detail()} viewerId={7} />);
    expect(h).toContain("Approval request 41"); expect(h).toContain('data-testid="diff"'); expect(h).toContain("9,000"); expect(h).toContain("12,000"); expect(h).toContain("+3,000");
    expect(h).toContain("Level 1 (decided now)"); expect(h).toContain("Policy version 2"); expect(h).toContain("Approved level 1 by tso1001"); expect(h).toContain("Looks right to me");
    expect(h).toContain('data-testid="approve"'); expect(h).toContain('data-testid="reject"'); expect(h).not.toContain('data-testid="withdraw"');
  });
  it("the maker sees no decision buttons and may withdraw; a closed request has no controls", () => {
    const mine = under(<ApprovalDetailView locale="en" r={detail({ can_decide: false, can_withdraw: true })} viewerId={9} />);
    expect(mine).toContain('data-testid="maker-note"'); expect(mine).toContain('data-testid="withdraw"'); expect(mine).not.toContain('data-testid="approve"');
    const done = under(<ApprovalDetailView locale="en" r={detail({ status: "approved", applied: true, can_decide: false, timeline: [...detail().timeline, { kind: "applied", at: "2026-12-02T06:00:00Z" }] })} viewerId={7} />);
    expect(done).not.toContain('data-testid="approval-actions"'); expect(done).toContain("The change was made");
  });
  it("a request that cannot be decided by this caller says so; a value band marks the level it skips", () => {
    const h = under(<ApprovalDetailView locale="en" r={detail({ can_decide: false, levels_required: 1 })} viewerId={7} />);
    expect(h).toContain('data-testid="cannot-note"'); expect(h).toContain("not needed for this value");
  });
  it("renders in Bangla with a long reason and comment", () => {
    const long = "এটি একটি অনেক দীর্ঘ কারণ ".repeat(12);
    const h = under(<ApprovalDetailView locale="bn" r={detail({ reason: long, timeline: [{ kind: "rejected", at: "2026-12-02T05:00:00Z", username: "dmo1001", level: 1, comment: long }] })} viewerId={7} />, "bn");
    expect(h).toContain("অনুমোদনের অনুরোধ ৪১"); expect(h).toContain("break-words"); expect(h).toContain("ধাপ ১-এ প্রত্যাখ্যাত");
  });
  it("the page answers 404 for an id that is not a number and the API's 404 as not found", async () => {
    await expect(ApprovalDetailPage({ params: Promise.resolve({ id: "abc" }) })).rejects.toThrow("notFound");
    api.apiGet.mockResolvedValue({ ok: false as const, status: 404, problem: { code: "ERR_NOT_FOUND" } });
    await expect(ApprovalDetailPage({ params: Promise.resolve({ id: "41" }) })).rejects.toThrow("notFound");
    api.apiGet.mockResolvedValue(ok(detail()));
    expect(await render(ApprovalDetailPage({ params: Promise.resolve({ id: "41" }) }))).toContain("approval-detail");
    expect(api.apiGet).toHaveBeenLastCalledWith("/v1/admin/approvals/41", "tok");
  });
});

describe("the policies page", () => {
  const items = [{ subject_type: "route_target_commit", policy: policy(), latest_version: 2, pending_count: 3 }, { subject_type: "other_thing", policy: policy({ mode: "direct", version: 0, levels: [], value_bands: [], effective_from: null }), latest_version: 0, pending_count: 0 }];
  const dt = { subject_type: "route_target_commit", policy: policy(), latest_version: 2, history: [{ ...policy(), change_reason: "Two eyes on route targets", created_at: "2026-12-01T04:00:00Z", created_by_user_id: 1, created_by_username: "superadmin1001" }] };
  it("lists every subject type with its mode and levels; a Super Admin gets the editor of the selected one", () => {
    const h = under(<PoliciesView locale="en" rows={items} selected="route_target_commit" detail={dt as never} canEdit today="2026-12-02" />);
    expect(h).toContain("1: TSO, DMO &gt; 2: SUPERADMIN"); expect(h).toContain("Direct (no approval)"); expect(h).toContain("other_thing");
    expect(h).toContain('data-testid="policy-editor"'); expect(h).toContain('data-testid="level-1-TSO"'); expect(h).toContain('data-testid="policy-history"'); expect(h).toContain("Two eyes on route targets");
  });
  it("others read the policy without the editor; an empty registry has its own text", () => {
    const h = under(<PoliciesView locale="en" rows={items} selected="route_target_commit" detail={dt as never} canEdit={false} today="2026-12-02" />);
    expect(h).toContain('data-testid="policy-readonly"'); expect(h).not.toContain('data-testid="policy-editor"');
    expect(under(<PoliciesView locale="en" rows={[]} selected={null} detail={null} canEdit today="2026-12-02" />)).toContain("No kind of change has registered for approval yet.");
  });
  it("renders in Bangla", () => {
    const h = under(<PoliciesView locale="bn" rows={items} selected="route_target_commit" detail={dt as never} canEdit today="2026-12-02" />, "bn");
    expect(h).toContain("অনুমোদনের নীতি"); expect(h).toContain("প্রস্তাবকারী ও যাচাইকারী"); expect(h).toContain("নতুন সংস্করণ হিসেবে সংরক্ষণ");
  });
  it("the page reads the list, then the selected policy only when its type is registered", async () => {
    api.apiGet.mockImplementation(async (path: string) => (path === "/v1/admin/approval-policies" ? ok({ items }) : ok(dt)));
    const h = await render(ApprovalPoliciesPage({ searchParams: Promise.resolve({ type: "route_target_commit" }) }) as Promise<ReactElement>);
    expect(api.apiGet).toHaveBeenCalledWith("/v1/admin/approval-policies/route_target_commit", "tok"); expect(h).toContain("policy-editor");
    api.apiGet.mockClear();
    await render(ApprovalPoliciesPage({ searchParams: Promise.resolve({ type: "../../etc" }) }) as Promise<ReactElement>);
    expect(api.apiGet).toHaveBeenCalledTimes(1);
    hooks.role = "ADMIN"; hooks.grants = { approvals: "r" };
    const ro = await render(ApprovalPoliciesPage({ searchParams: Promise.resolve({ type: "route_target_commit" }) }) as Promise<ReactElement>);
    expect(ro).toContain("policy-readonly");
  });
});
