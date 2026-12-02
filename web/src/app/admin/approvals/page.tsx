import { ApprovalsView } from "@/components/admin/approvals/approvals-view";
import { onApiFailure } from "@/components/admin/crud/pages";
import { apiGet, one, type SearchParams } from "@/components/admin/kit/page";
import { Forbidden } from "@/components/forbidden";
import { parseStatus, parseView, type ApprovalPage } from "@/lib/admin/approvals";
import { canSee, loadGrants } from "@/lib/admin/modules";
import { requireSession } from "@/lib/auth/require";
import { APPROVAL_PAGE_ROLES, hasRole } from "@/lib/auth/roles";
import { getLocale } from "@/lib/auth/service";

export default async function ApprovalsPage({ searchParams }: { searchParams: Promise<SearchParams> }) {
  const [session, locale, sp] = await Promise.all([requireSession(), getLocale(), searchParams]);
  if (!hasRole(session.user.role, APPROVAL_PAGE_ROLES)) return <Forbidden locale={locale} />;
  // An ADMIN needs the `approvals` grant to see the page at all (the API answers 403 otherwise); every other role is judged by the API.
  const grants = await loadGrants(session.at, session.user.role);
  if (!canSee(grants, "approvals")) return <Forbidden locale={locale} />;
  const view = parseView(one(sp.view, 8));
  const status = view === "inbox" ? undefined : parseStatus(one(sp.status, 12));
  const r = await apiGet<ApprovalPage>("/v1/admin/approvals", session.at, { view, status, cursor: one(sp.cursor, 512), limit: 50 });
  if (!r.ok) return onApiFailure(r.status, r.problem, locale);
  return <ApprovalsView locale={locale} view={view} status={status} rows={r.data.items} nextCursor={r.data.next_cursor} canSeePolicies />;
}
