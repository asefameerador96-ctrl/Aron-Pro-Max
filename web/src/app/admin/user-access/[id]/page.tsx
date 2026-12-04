import { notFound } from "next/navigation";
import { Forbidden } from "@/components/forbidden";
import { PresetPicker } from "@/components/admin/preset-picker";
import { UserAccessEditor, type BrandOption } from "@/components/admin/user-access-editor";
import { apiGet, one, type SearchParams } from "@/components/admin/kit/page";
import { loadRefOptionsChecked } from "@/components/admin/crud/server";
import { ADMIN_PORTAL_ROLES, hasRole } from "@/lib/auth/roles";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { isAppOnly, type UserAccess } from "@/lib/admin/access-grants";
import { presetName, type RolePreset } from "@/lib/admin/role-presets";
import { problemMessage, t, type MessageKey } from "@/lib/i18n";

// Module grants of an ADMIN and brand scope of a BRAND user (docs/34 s1). Read by the portal roles, written by SUPERADMIN only.
// 503 means the grant tables do not exist yet on that server: say so instead of a generic failure.
export default async function UserAccessPage({ params, searchParams }: { params: Promise<{ id: string }>; searchParams: Promise<SearchParams> }) {
  const [{ id }, sp, session, locale] = await Promise.all([params, searchParams, requireSession(), getLocale()]);
  if (!/^[0-9]{1,15}$/.test(id)) notFound();
  if (!hasRole(session.user.role, ADMIN_PORTAL_ROLES)) return <Forbidden locale={locale} />;
  const access = await apiGet<UserAccess>(`/v1/admin/users/${id}/access`, session.at);
  if (!access.ok) {
    if (access.status === 404) notFound();
    const text = access.status === 503 ? t(locale, "access.unavailable") : problemMessage(locale, access.problem.code);
    return <p role="alert" data-testid="access-load-error" className="rounded border border-red-200 bg-red-50 p-3 text-red-800">{text}</p>;
  }
  const user = await apiGet<{ username: string; full_name: string }>(`/v1/admin/users/${id}`, session.at);
  // Brand options only when the page can use them: the brand level of the product tree.
  const brandLoad = access.data.role === "BRAND" ? await loadRefOptionsChecked({ path: "/v1/admin/product-nodes/{level}", params: { level: "brand" }, label: ["name"] }, session.at) : { options: [], failed: false };
  const brands: BrandOption[] = brandLoad.options.map((o) => ({ id: Number(o.value), label: o.label }));
  // web-admin-2 (D-WEBADMIN-03/04): the preset and the account limits of an ADMIN. The Super Admin gives any active preset; an ADMIN sees the
  // picker too and the API decides whether its own profile delegates the chosen preset (a refusal is shown).
  const profile = access.data.profile ?? null;
  const viewer = session.user.role;
  const presetLoad = profile && (viewer === "SUPERADMIN" || viewer === "ADMIN") ? await apiGet<{ items: RolePreset[] }>("/v1/admin/role-presets", session.at) : null;
  const presets = presetLoad?.ok ? presetLoad.data.items.filter((x) => x.status === "active" || x.code === profile?.preset_code).map((x) => ({ code: x.code, label: presetName(x, locale) })) : [];
  const given = /^[0-9]{1,9}$/.test(one(sp.preset) ?? "") ? one(sp.preset) : undefined;
  const roleKey = (isAppOnly(access.data.role) ? `role.opt.${access.data.role}` : `role.${access.data.role}`) as MessageKey;
  return (
    <div className="space-y-4">
      <h1 className="text-2xl font-bold">{t(locale, "access.title")}</h1>
      <p className="text-slate-700" data-testid="access-user">
        {user.ok ? `${user.data.username} · ${user.data.full_name} · ` : ""}
        {t(locale, roleKey)}
      </p>
      {brandLoad.failed ? <p role="alert" data-testid="brands-load-failed" className="rounded border border-red-200 bg-red-50 p-3 text-red-800">{t(locale, "access.load_failed")}</p> : null}
      {profile ? <PresetPicker justGiven={given !== undefined} userId={access.data.user_id} version={access.data.version} profile={profile} presets={presets} canGive={Boolean(presetLoad?.ok) && String(access.data.user_id) !== String(session.user.user_id)} /> : null}
      <UserAccessEditor key={given ?? "e"} access={access.data} brands={brands} canWrite={session.user.role === "SUPERADMIN"} />
    </div>
  );
}
