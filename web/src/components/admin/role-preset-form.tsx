"use client";
// One role preset (owner ruling 3 of 2026-12-04, D-WEBADMIN-01..06, contract 1.63.0): the module rights and the account limits of a portal owner
// such as Promotion Portal Owner. Create or change with a mandatory reason; a change carries If-Match and, unless the box is cleared, reaches the
// users who hold the preset. The server enforces every rule; this form only keeps obviously wrong input from leaving the page.
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import type { Problem } from "@/contract/types";
import { GRANT_MODULES, levelOf, modulesBody, MODULE_KEYS, PRESET_CODE_RE, type GrantLevel, type GrantModule } from "@/lib/admin/access-grants";
import { ceilingKey, CREATABLE_ROLES, MAX_DAILY_CREATE, SCOPE_CEILINGS, type CreatableRole, type RolePreset, type ScopeCeiling } from "@/lib/admin/role-presets";
import type { MessageKey } from "@/lib/i18n";
import { Field, inputClass } from "./kit/field";
import { ReasonField, REASON_MIN_LENGTH } from "./kit/reason-field";

const LEVELS: readonly GrantLevel[] = ["none", "r", "w"];

export interface PresetOption {
  code: string;
  label: string;
}

export function RolePresetForm({ preset, others, canWrite }: { preset: RolePreset | null; others: PresetOption[]; canWrite: boolean }) {
  const { t, problem } = useI18n();
  const router = useRouter();
  const [code, setCode] = useState(preset?.code ?? "");
  const [nameEn, setNameEn] = useState(preset?.name_en ?? "");
  const [nameBn, setNameBn] = useState(preset?.name_bn ?? "");
  const [description, setDescription] = useState(preset?.description ?? "");
  const [status, setStatus] = useState<"active" | "inactive">(preset?.status ?? "active");
  const [levels, setLevels] = useState<Record<GrantModule, GrantLevel>>(() => Object.fromEntries(GRANT_MODULES.map((m) => [m, preset ? levelOf(preset.modules, m) : "none"])) as Record<GrantModule, GrantLevel>);
  const [roles, setRoles] = useState<Set<CreatableRole>>(() => new Set((preset?.limits.creatable_roles ?? []) as CreatableRole[]));
  const [assignable, setAssignable] = useState<Set<string>>(() => new Set(preset?.limits.assignable_preset_codes ?? []));
  const [ceiling, setCeiling] = useState<ScopeCeiling>((preset?.limits.scope_ceiling ?? "wing") as ScopeCeiling);
  const [daily, setDaily] = useState(preset?.limits.daily_create_limit != null ? String(preset.limits.daily_create_limit) : "");
  const [propagate, setPropagate] = useState(true);
  const [reason, setReason] = useState("");
  const [busy, setBusy] = useState(false);
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [banner, setBanner] = useState<{ ok: boolean; text: string } | null>(null);

  const toggle = <T,>(set: (f: (s: Set<T>) => Set<T>) => void, v: T, on: boolean) =>
    set((s) => {
      const n = new Set(s);
      if (on) n.add(v);
      else n.delete(v);
      return n;
    });

  async function save() {
    setBanner(null);
    const e: Record<string, string> = {};
    if (!preset && !PRESET_CODE_RE.test(code)) e.code = t("preset.err.code");
    if (!nameEn.trim()) e.name = t("preset.err.name");
    if (roles.has("ADMIN") !== assignable.size > 0) e.assignable = t("preset.err.assignable");
    const dailyN = daily.trim() === "" ? null : Number(daily);
    if (dailyN !== null && !(Number.isSafeInteger(dailyN) && dailyN >= 1 && dailyN <= MAX_DAILY_CREATE)) e.daily = t("error.ERR_VALIDATION");
    if (Array.from(reason.trim()).length < REASON_MIN_LENGTH) e.reason = t("admin.reason.too_short");
    setErrors(e);
    if (Object.keys(e).length) return;
    const shared = {
      name_en: nameEn.trim(),
      name_bn: nameBn.trim() || null,
      description: description.trim() || null,
      modules: modulesBody(levels),
      limits: { creatable_roles: CREATABLE_ROLES.filter((r) => roles.has(r)), assignable_preset_codes: [...assignable].sort(), scope_ceiling: ceiling, daily_create_limit: dailyN },
      status,
    };
    const payload = preset ? { op: "role-preset.update", params: { code: preset.code }, body: { ...shared, propagate }, reason: reason.trim(), version: preset.version } : { op: "role-preset.create", body: { code, ...shared }, reason: reason.trim() };
    setBusy(true);
    try {
      const res = await fetch("/api/bff/admin-op", { method: "POST", headers: { "Content-Type": "application/json" }, credentials: "same-origin", body: JSON.stringify(payload) });
      const data = (await res.json().catch(() => ({}))) as Partial<Problem> & { data?: { propagated_user_ids?: number[]; skipped_customised_user_ids?: number[] } };
      if (res.ok && !preset) {
        router.push(`/admin/role-presets/${code}?created=1`);
        router.refresh();
      } else if (res.ok) {
        setBanner({ ok: true, text: t("preset.saved", { done: data.data?.propagated_user_ids?.length ?? 0, skipped: data.data?.skipped_customised_user_ids?.length ?? 0 }) });
        setReason("");
        router.refresh();
      } else setBanner({ ok: false, text: res.status === 412 ? t("preset.stale") : res.status === 409 ? t("preset.duplicate") : problem(data.code) });
    } catch {
      setBanner({ ok: false, text: t("error.network") });
    } finally {
      setBusy(false);
    }
  }

  const check = "h-5 w-5";
  return (
    <div className="space-y-5" data-testid="preset-form">
      <section className="grid gap-3 rounded-lg border border-slate-200 bg-white p-4 shadow-sm sm:grid-cols-2">
        <Field label={t("preset.field.code")} htmlFor="p-code" required hint={preset ? undefined : t("preset.field.code_hint")} error={errors.code}>
          <input id="p-code" value={code} disabled={!!preset || !canWrite} maxLength={40} onChange={(ev) => setCode(ev.target.value)} className={inputClass} autoComplete="off" />
        </Field>
        <Field label={t("preset.field.status")} htmlFor="p-status">
          <select id="p-status" value={status} disabled={!canWrite} onChange={(ev) => setStatus(ev.target.value === "inactive" ? "inactive" : "active")} className={inputClass}>
            <option value="active">{t("preset.status.active")}</option>
            <option value="inactive">{t("preset.status.inactive")}</option>
          </select>
        </Field>
        <Field label={t("preset.field.name_en")} htmlFor="p-name-en" required error={errors.name}>
          <input id="p-name-en" value={nameEn} disabled={!canWrite} maxLength={80} onChange={(ev) => setNameEn(ev.target.value)} className={inputClass} />
        </Field>
        <Field label={t("preset.field.name_bn")} htmlFor="p-name-bn">
          <input id="p-name-bn" value={nameBn} disabled={!canWrite} maxLength={80} onChange={(ev) => setNameBn(ev.target.value)} className={inputClass} lang="bn" />
        </Field>
        <div className="sm:col-span-2">
          <Field label={t("preset.field.description")} htmlFor="p-desc">
            <textarea id="p-desc" value={description} disabled={!canWrite} maxLength={500} rows={2} onChange={(ev) => setDescription(ev.target.value)} className={inputClass} />
          </Field>
        </div>
      </section>

      <section className="space-y-2" aria-labelledby="pm-h">
        <h2 id="pm-h" className="text-lg font-semibold">{t("preset.modules.title")}</h2>
        <div className="overflow-x-auto rounded-lg border border-slate-200 bg-white shadow-sm">
          <table className="min-w-full text-sm">
            <thead className="bg-slate-50 text-left">
              <tr>
                <th scope="col" className="px-3 py-2">{t("access.module")}</th>
                {LEVELS.map((l) => (<th key={l} scope="col" className="px-3 py-2">{t(`access.level.${l}` as "access.level.r")}</th>))}
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100">
              {GRANT_MODULES.map((m) => (
                <tr key={m} data-testid={`preset-grant-${m}`}>
                  <th scope="row" className="px-3 py-2 text-left font-normal">{t(MODULE_KEYS[m])}</th>
                  {LEVELS.map((l) => (
                    <td key={l} className="px-3 py-2">
                      <input type="radio" name={`preset-grant-${m}`} value={l} checked={levels[m] === l} disabled={!canWrite} aria-label={`${t(MODULE_KEYS[m])}: ${t(`access.level.${l}` as "access.level.r")}`} onChange={() => setLevels((s) => ({ ...s, [m]: l }))} className={check} />
                    </td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </section>

      <section className="space-y-3 rounded-lg border border-slate-200 bg-white p-4 shadow-sm" aria-labelledby="pl-h">
        <h2 id="pl-h" className="text-lg font-semibold">{t("preset.limits.title")}</h2>
        <p className="text-sm text-slate-600">{t("preset.limits.intro")}</p>
        <fieldset>
          <legend className="text-sm font-medium">{t("preset.limits.creatable")}</legend>
          <div className="mt-1 flex flex-wrap gap-2">
            {CREATABLE_ROLES.map((r) => (
              <label key={r} className="flex min-h-11 items-center gap-2 rounded border border-slate-200 px-3 py-1 text-sm">
                <input type="checkbox" data-testid={`preset-role-${r}`} checked={roles.has(r)} disabled={!canWrite} onChange={(ev) => toggle(setRoles, r, ev.target.checked)} className={check} />
                <span>{t(`role.${r}` as MessageKey)}</span>
              </label>
            ))}
          </div>
        </fieldset>
        <fieldset>
          <legend className="text-sm font-medium">{t("preset.limits.assignable")}</legend>
          <div className="mt-1 flex flex-wrap gap-2">
            {others.map((o) => (
              <label key={o.code} className="flex min-h-11 items-center gap-2 rounded border border-slate-200 px-3 py-1 text-sm">
                <input type="checkbox" data-testid={`preset-assign-${o.code}`} checked={assignable.has(o.code)} disabled={!canWrite} onChange={(ev) => toggle(setAssignable, o.code, ev.target.checked)} className={check} />
                <span>{o.label}</span>
              </label>
            ))}
          </div>
          {errors.assignable ? <p role="alert" data-testid="error-assignable" className="mt-1 text-xs font-medium text-red-700">{errors.assignable}</p> : null}
        </fieldset>
        <div className="grid gap-3 sm:grid-cols-2">
          <Field label={t("preset.limits.ceiling")} htmlFor="p-ceiling">
            <select id="p-ceiling" value={ceiling} disabled={!canWrite} onChange={(ev) => setCeiling(ev.target.value as ScopeCeiling)} className={inputClass}>
              {SCOPE_CEILINGS.map((c) => (<option key={c} value={c}>{t(ceilingKey(c))}</option>))}
            </select>
          </Field>
          <Field label={t("preset.limits.daily")} htmlFor="p-daily" error={errors.daily}>
            <input id="p-daily" inputMode="numeric" value={daily} disabled={!canWrite} maxLength={6} onChange={(ev) => setDaily(ev.target.value.replace(/[^0-9]/g, ""))} className={inputClass} />
          </Field>
        </div>
      </section>

      {canWrite ? (
        <>
          {preset ? (
            <label className="flex min-h-11 items-center gap-2 text-sm">
              <input type="checkbox" data-testid="preset-propagate" checked={propagate} onChange={(ev) => setPropagate(ev.target.checked)} className={check} />
              <span>{t("preset.propagate")}</span>
            </label>
          ) : null}
          <ReasonField value={reason} onChange={setReason} error={errors.reason} />
          {banner ? (
            <p role={banner.ok ? "status" : "alert"} data-testid={banner.ok ? "form-ok" : "form-error"} className={`rounded p-3 text-sm ${banner.ok ? "bg-green-50 text-green-800" : "bg-red-50 text-red-800"}`}>{banner.text}</p>
          ) : null}
          <button type="button" disabled={busy} onClick={save} data-testid="preset-save" className="rounded bg-brand-600 px-4 py-2 text-sm font-semibold text-white hover:bg-brand-700 disabled:opacity-50">{t("common.save")}</button>
        </>
      ) : (
        <p className="text-sm text-slate-600" data-testid="preset-super-only">{t("preset.super_only")}</p>
      )}
      <p><Link href="/admin/role-presets" className="text-sm text-brand-700 underline">{t("preset.back")}</Link></p>
    </div>
  );
}
