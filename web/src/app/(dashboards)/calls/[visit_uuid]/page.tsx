import { notFound } from "next/navigation";
import { CallDetailView } from "@/components/dash/call-detail-view";
import { Forbidden } from "@/components/forbidden";
import { hasRole } from "@/lib/auth/roles";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { CALL_ROLES, callsHref, getCallDetail, isVisitUuid } from "@/lib/dash/calls";

// Call detail (D-CALLDETAIL-01): one call of the caller's reach from GET /v1/supervisor/calls/{visit_uuid}. The uuid is the only thing the page sends; a call
// outside the reach and an unknown one are the same 404 on the server and the same "not found" state here.
export default async function CallDetailPage({ params }: { params: Promise<{ visit_uuid: string }> }) {
  const [{ visit_uuid }, locale, session] = await Promise.all([params, getLocale(), requireSession()]);
  if (!hasRole(session.user.role, CALL_ROLES)) return <Forbidden locale={locale} />;
  if (!isVisitUuid(visit_uuid)) notFound();
  const result = await getCallDetail(session.at, visit_uuid);
  return <CallDetailView locale={locale} result={result} backHref={result.ok ? callsHref(result.data.business_date) : "/calls"} />;
}
