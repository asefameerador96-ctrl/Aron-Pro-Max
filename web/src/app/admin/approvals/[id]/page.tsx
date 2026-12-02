import { notFound } from "next/navigation";
import { ApprovalDetailView } from "@/components/admin/approvals/approval-detail-view";
import { onApiFailure } from "@/components/admin/crud/pages";
import { apiGet } from "@/components/admin/kit/page";
import { Forbidden } from "@/components/forbidden";
import type { ApprovalRequest } from "@/lib/admin/approvals";
import { canSee, loadGrants } from "@/lib/admin/modules";
import { requireSession } from "@/lib/auth/require";
import { APPROVAL_PAGE_ROLES, hasRole } from "@/lib/auth/roles";
import { getLocale } from "@/lib/auth/service";

export default async function ApprovalDetailPage({ params }: { params: Promise<{ id: string }> }) {
  const [session, locale, { id }] = await Promise.all([requireSession(), getLocale(), params]);
  if (!hasRole(session.user.role, APPROVAL_PAGE_ROLES)) return <Forbidden locale={locale} />;
  if (!/^[1-9][0-9]{0,17}$/.test(id)) notFound();
  const grants = await loadGrants(session.at, session.user.role);
  if (!canSee(grants, "approvals")) return <Forbidden locale={locale} />;
  // Out of reach and unknown are the same 404 from the API; onApiFailure turns it into the portal's not-found page.
  const r = await apiGet<ApprovalRequest>(`/v1/admin/approvals/${id}`, session.at);
  if (!r.ok) return onApiFailure(r.status, r.problem, locale);
  return <ApprovalDetailView locale={locale} r={r.data} viewerId={session.user.user_id} />;
}
