import { onApiFailure } from "@/components/admin/crud/pages";
import { apiGet } from "@/components/admin/kit/page";
import { KpiRegistryView } from "@/components/admin/kpi-registry-view";
import { Forbidden } from "@/components/forbidden";
import { canOp } from "@/lib/admin/access";
import type { KpiDefList, KpiMeasureCatalogue } from "@/lib/admin/kpi-registry";
import { canSee, canWriteModule, loadGrants } from "@/lib/admin/modules";
import { requireSession } from "@/lib/auth/require";
import { ADMIN_PORTAL_ROLES, hasRole } from "@/lib/auth/roles";
import { getLocale } from "@/lib/auth/service";
import { businessDate } from "@/lib/i18n";

// The KPI registry (D-OWNER-CONFIG-PORTALS-01, contract 1.54.0): the definitions in force today, the next scheduled version of each and
// any request waiting for approval. Read needs the targets module; the new-KPI form needs it at w (the API is the authority).
export default async function KpiRegistryPage() {
  const [session, locale] = await Promise.all([requireSession(), getLocale()]);
  if (!hasRole(session.user.role, ADMIN_PORTAL_ROLES)) return <Forbidden locale={locale} />;
  const grants = await loadGrants(session.at, session.user.role);
  if (!canSee(grants, "targets")) return <Forbidden locale={locale} />;
  const [list, catalogue] = await Promise.all([apiGet<KpiDefList>("/v1/admin/kpi-defs", session.at), apiGet<KpiMeasureCatalogue>("/v1/admin/kpi-measures", session.at)]);
  if (!list.ok) return onApiFailure(list.status, list.problem, locale);
  if (!catalogue.ok) return onApiFailure(catalogue.status, catalogue.problem, locale);
  const canEdit = canOp("kpi.def.put", session.user.role) && canWriteModule(grants, "targets");
  return <KpiRegistryView locale={locale} list={list.data} catalogue={catalogue.data} canEdit={canEdit} today={businessDate()} />;
}
