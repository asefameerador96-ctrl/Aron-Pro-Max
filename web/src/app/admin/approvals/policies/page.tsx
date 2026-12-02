import { PoliciesView } from "@/components/admin/approvals/policies-view";
import { onApiFailure } from "@/components/admin/crud/pages";
import { apiGet, one, type SearchParams } from "@/components/admin/kit/page";
import { Forbidden } from "@/components/forbidden";
import { canSavePolicy, type ApprovalPolicyDetail, type ApprovalPolicyList } from "@/lib/admin/approvals";
import { canSee, loadGrants } from "@/lib/admin/modules";
import { requireSession } from "@/lib/auth/require";
import { APPROVAL_PAGE_ROLES, hasRole } from "@/lib/auth/roles";
import { getLocale } from "@/lib/auth/service";

/** The Dhaka business date (Asia/Dhaka, UTC+6) as yyyy-MM-dd: the earliest effective date a policy version may take. */
function dhakaToday(): string {
  return new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Dhaka", year: "numeric", month: "2-digit", day: "2-digit" }).format(new Date());
}

export default async function ApprovalPoliciesPage({ searchParams }: { searchParams: Promise<SearchParams> }) {
  const [session, locale, sp] = await Promise.all([requireSession(), getLocale(), searchParams]);
  if (!hasRole(session.user.role, APPROVAL_PAGE_ROLES)) return <Forbidden locale={locale} />;
  const grants = await loadGrants(session.at, session.user.role);
  if (!canSee(grants, "approvals")) return <Forbidden locale={locale} />;
  const list = await apiGet<ApprovalPolicyList>("/v1/admin/approval-policies", session.at);
  if (!list.ok) return onApiFailure(list.status, list.problem, locale);
  const wanted = one(sp.type, 48);
  const selected = wanted && list.data.items.some((i) => i.subject_type === wanted) ? wanted : null;
  let detail: ApprovalPolicyDetail | null = null;
  if (selected) {
    const d = await apiGet<ApprovalPolicyDetail>(`/v1/admin/approval-policies/${encodeURIComponent(selected)}`, session.at);
    if (!d.ok) return onApiFailure(d.status, d.problem, locale);
    detail = d.data;
  }
  return <PoliciesView locale={locale} rows={list.data.items} selected={selected} detail={detail} canEdit={canSavePolicy(session.user.role)} today={dhakaToday()} />;
}
