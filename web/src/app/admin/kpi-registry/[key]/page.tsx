import { notFound } from "next/navigation";
import { onApiFailure } from "@/components/admin/crud/pages";
import { apiGet } from "@/components/admin/kit/page";
import { KpiDetailView } from "@/components/admin/kpi-registry-view";
import { Forbidden } from "@/components/forbidden";
import { canOp } from "@/lib/admin/access";
import { KPI_KEY_RE, type KpiDefDetail, type KpiMeasureCatalogue } from "@/lib/admin/kpi-registry";
import { canSee, canWriteModule, loadGrants } from "@/lib/admin/modules";
import { requireSession } from "@/lib/auth/require";
import { ADMIN_PORTAL_ROLES, hasRole } from "@/lib/auth/roles";
import { getLocale } from "@/lib/auth/service";
import { businessDate } from "@/lib/i18n";

export default async function KpiDefPage({ params }: { params: Promise<{ key: string }> }) {
  const [session, locale, { key }] = await Promise.all([requireSession(), getLocale(), params]);
  if (!hasRole(session.user.role, ADMIN_PORTAL_ROLES)) return <Forbidden locale={locale} />;
  if (!KPI_KEY_RE.test(key)) notFound();
  const grants = await loadGrants(session.at, session.user.role);
  if (!canSee(grants, "targets")) return <Forbidden locale={locale} />;
  const [detail, catalogue] = await Promise.all([apiGet<KpiDefDetail>(`/v1/admin/kpi-defs/${encodeURIComponent(key)}`, session.at), apiGet<KpiMeasureCatalogue>("/v1/admin/kpi-measures", session.at)]);
  if (!detail.ok) return onApiFailure(detail.status, detail.problem, locale);
  if (!catalogue.ok) return onApiFailure(catalogue.status, catalogue.problem, locale);
  const canEdit = canOp("kpi.def.put", session.user.role) && canWriteModule(grants, "targets");
  return <KpiDetailView locale={locale} detail={detail.data} catalogue={catalogue.data} canEdit={canEdit} today={businessDate()} />;
}
