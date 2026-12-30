import { AppBlockView } from "@/components/admin/config/app-block-view";
import { onApiFailure } from "@/components/admin/crud/pages";
import { Forbidden } from "@/components/forbidden";
import { loadOpGate } from "@/lib/admin/access";
import { globalValues, latestVersion, listKeys, versionDetail } from "@/lib/admin/config-load";
import type { ResolvedConfigValue } from "@/lib/admin/types";
import { ADMIN_PORTAL_ROLES, hasRole } from "@/lib/auth/roles";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";

export default async function AppBlockPage() {
  const [session, locale] = await Promise.all([requireSession(), getLocale()]);
  const gate = await loadOpGate(session.at, session.user.role);
  if (!hasRole(session.user.role, ADMIN_PORTAL_ROLES)) return <Forbidden locale={locale} />;
  const keys = await listKeys(session.at, "device");
  if (!keys.ok) return onApiFailure(keys.status, keys.problem, locale);
  const ver = await latestVersion(session.at);
  // A failed read must not show the registry defaults as if they were in force: saving the form would write them over the real values.
  if (!ver.ok) return onApiFailure(ver.status, ver.problem, locale);
  const v = ver.data?.version ?? null;
  const values: Record<string, ResolvedConfigValue> = {};
  if (v !== null) {
    const d = await versionDetail(session.at, v);
    if (!d.ok) return onApiFailure(d.status, d.problem, locale);
    Object.assign(values, globalValues(d.data));
  }
  return <AppBlockView locale={locale} keys={keys.data.items} values={values} version={v} canWrite={gate("config.change")} />;
}
