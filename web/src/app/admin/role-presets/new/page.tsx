import { onApiFailure } from "@/components/admin/crud/pages";
import { apiGet, PageHeading } from "@/components/admin/kit/page";
import { RolePresetForm } from "@/components/admin/role-preset-form";
import { Forbidden } from "@/components/forbidden";
import { presetName, type RolePreset } from "@/lib/admin/role-presets";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { t } from "@/lib/i18n";

// A new role preset: Super Admin only (createRolePreset, contract 1.63.0).
export default async function NewRolePresetPage() {
  const [session, locale] = await Promise.all([requireSession(), getLocale()]);
  if (session.user.role !== "SUPERADMIN") return <Forbidden locale={locale} />;
  const list = await apiGet<{ items: RolePreset[] }>("/v1/admin/role-presets", session.at);
  if (!list.ok) return onApiFailure(list.status, list.problem, locale);
  return (
    <div className="space-y-4">
      <PageHeading title={t(locale, "preset.new")} intro={t(locale, "preset.intro")} />
      <RolePresetForm preset={null} others={list.data.items.filter((p) => p.status === "active").map((p) => ({ code: p.code, label: presetName(p, locale) }))} canWrite />
    </div>
  );
}
