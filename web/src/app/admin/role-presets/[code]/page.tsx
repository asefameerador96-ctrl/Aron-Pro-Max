import Link from "next/link";
import { notFound } from "next/navigation";
import { onApiFailure } from "@/components/admin/crud/pages";
import { apiGet, PageHeading, one, type SearchParams } from "@/components/admin/kit/page";
import { RolePresetForm } from "@/components/admin/role-preset-form";
import { Forbidden } from "@/components/forbidden";
import { PRESET_CODE_RE } from "@/lib/admin/access-grants";
import { canSee, loadGrants } from "@/lib/admin/modules";
import { presetName, type RolePreset, type RolePresetUser } from "@/lib/admin/role-presets";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { t } from "@/lib/i18n";

// One role preset with the users who hold it (getRolePreset, listRolePresetUsers, contract 1.63.0). The Super Admin edits; an ADMIN with the
// users module reads.
export default async function RolePresetPage({ params, searchParams }: { params: Promise<{ code: string }>; searchParams: Promise<SearchParams> }) {
  const [{ code }, sp, session, locale] = await Promise.all([params, searchParams, requireSession(), getLocale()]);
  if (!PRESET_CODE_RE.test(code)) notFound();
  const role = session.user.role;
  if (role !== "SUPERADMIN" && role !== "ADMIN") return <Forbidden locale={locale} />;
  if (!canSee(await loadGrants(session.at, role), "users")) return <Forbidden locale={locale} />;
  const [preset, list, holders] = await Promise.all([
    apiGet<RolePreset>(`/v1/admin/role-presets/${code}`, session.at),
    apiGet<{ items: RolePreset[] }>("/v1/admin/role-presets", session.at),
    apiGet<{ items: RolePresetUser[] }>(`/v1/admin/role-presets/${code}/users`, session.at),
  ]);
  if (!preset.ok) return onApiFailure(preset.status, preset.problem, locale);
  if (!list.ok) return onApiFailure(list.status, list.problem, locale);
  const held = preset.data.limits.assignable_preset_codes ?? [];
  const others = list.data.items.filter((p) => p.code !== code && (p.status === "active" || held.includes(p.code))).map((p) => ({ code: p.code, label: presetName(p, locale) }));
  return (
    <div className="space-y-4">
      <PageHeading title={`${t(locale, "preset.edit")}: ${presetName(preset.data, locale)}`} />
      {one(sp.created) === "1" ? <p role="status" data-testid="preset-created" className="rounded bg-green-50 p-3 text-sm text-green-800">{t(locale, "preset.created")}</p> : null}
      <RolePresetForm preset={preset.data} others={others} canWrite={role === "SUPERADMIN"} />
      <section className="space-y-2" aria-labelledby="ph-h">
        <h2 id="ph-h" className="text-lg font-semibold">{t(locale, "preset.holders.title")}</h2>
        {!holders.ok ? (
          <p role="alert" className="rounded border border-red-200 bg-red-50 p-3 text-red-800">{t(locale, "preset.load_failed")}</p>
        ) : holders.data.items.length === 0 ? (
          <p data-testid="preset-holders-empty" className="text-slate-600">{t(locale, "preset.holders.empty")}</p>
        ) : (
          <ul className="divide-y divide-slate-100 rounded-lg border border-slate-200 bg-white shadow-sm" data-testid="preset-holders">
            {holders.data.items.map((u) => (
              <li key={u.user_id} className="flex flex-wrap items-center gap-2 px-3 py-2 text-sm">
                <Link href={`/admin/user-access/${u.user_id}`} className="text-brand-700 underline">{u.username}</Link>
                <span className="text-slate-700">{u.full_name}</span>
                {u.customised ? <span className="rounded bg-amber-100 px-2 py-0.5 text-xs text-amber-900">{t(locale, "preset.holders.customised")}</span> : null}
              </li>
            ))}
          </ul>
        )}
      </section>
    </div>
  );
}
