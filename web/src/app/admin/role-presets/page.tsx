import Link from "next/link";
import { onApiFailure } from "@/components/admin/crud/pages";
import { apiGet, PageHeading } from "@/components/admin/kit/page";
import { Forbidden } from "@/components/forbidden";
import { MODULE_KEYS } from "@/lib/admin/access-grants";
import { canSee, loadGrants } from "@/lib/admin/modules";
import { moduleList, presetName, type RolePreset } from "@/lib/admin/role-presets";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { formatNumber, t, type MessageKey } from "@/lib/i18n";

// Role presets (owner ruling 3 of 2026-12-04, D-WEBADMIN-01, contract 1.63.0): the named portal owners. Read by the Super Admin and by an
// ADMIN holding the users module; only the Super Admin changes them (the API is the authority).
export default async function RolePresetsPage() {
  const [session, locale] = await Promise.all([requireSession(), getLocale()]);
  const role = session.user.role;
  if (role !== "SUPERADMIN" && role !== "ADMIN") return <Forbidden locale={locale} />;
  if (!canSee(await loadGrants(session.at, role), "users")) return <Forbidden locale={locale} />;
  const list = await apiGet<{ items: RolePreset[] }>("/v1/admin/role-presets", session.at);
  if (!list.ok) return onApiFailure(list.status, list.problem, locale);
  const canWrite = role === "SUPERADMIN";
  return (
    <div className="space-y-4">
      <PageHeading
        title={t(locale, "preset.title")}
        intro={t(locale, "preset.intro")}
        actions={canWrite ? <Link href="/admin/role-presets/new" data-testid="preset-new" className="rounded bg-brand-600 px-4 py-2 text-sm font-semibold text-white hover:bg-brand-700">{t(locale, "preset.new")}</Link> : undefined}
      />
      {list.data.items.length === 0 ? <p data-testid="preset-empty" className="text-slate-600">{t(locale, "preset.empty")}</p> : null}
      <div className="overflow-x-auto rounded-lg border border-slate-200 bg-white shadow-sm">
        <table className="min-w-full text-sm" data-testid="preset-table">
          <thead className="bg-slate-50 text-left">
            <tr>
              <th scope="col" className="px-3 py-2">{t(locale, "preset.col.name")}</th>
              <th scope="col" className="px-3 py-2">{t(locale, "preset.col.modules")}</th>
              <th scope="col" className="px-3 py-2">{t(locale, "preset.col.creates")}</th>
              <th scope="col" className="px-3 py-2 text-right">{t(locale, "preset.col.users")}</th>
              <th scope="col" className="px-3 py-2">{t(locale, "preset.col.status")}</th>
            </tr>
          </thead>
          <tbody className="divide-y divide-slate-100">
            {list.data.items.map((p) => (
              <tr key={p.code} data-testid={`preset-row-${p.code}`}>
                <th scope="row" className="px-3 py-2 text-left font-medium">
                  <Link href={`/admin/role-presets/${p.code}`} className="text-brand-700 underline">{presetName(p, locale)}</Link>
                  {p.is_system ? <span className="ml-2 rounded bg-slate-100 px-2 py-0.5 text-xs font-normal text-slate-700">{t(locale, "preset.system")}</span> : null}
                </th>
                <td className="px-3 py-2">{moduleList(p.modules).map(([m, l]) => `${t(locale, MODULE_KEYS[m])} (${t(locale, `access.level.${l}` as MessageKey)})`).join(", ")}</td>
                <td className="px-3 py-2">{(p.limits.creatable_roles ?? []).length ? (p.limits.creatable_roles ?? []).join(", ") : t(locale, "preset.creates.none")}</td>
                <td className="px-3 py-2 text-right tabular-nums">{formatNumber(locale, p.user_count)}</td>
                <td className="px-3 py-2">{t(locale, p.status === "active" ? "preset.status.active" : "preset.status.inactive")}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
}
