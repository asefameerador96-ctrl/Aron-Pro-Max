"use client";
// The role preset of one ADMIN and its account limits (owner ruling 3 of 2026-12-04, D-WEBADMIN-03/04, contract 1.63.0). Giving a preset
// replaces the module rights and the limits in one step (op user-access.preset: a preset code and nothing else). The API decides whether the
// caller may give that preset; a refusal is shown, never hidden.
import { useRouter } from "next/navigation";
import { useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import type { Problem } from "@/contract/types";
import { ceilingKey, type AdminProfile } from "@/lib/admin/role-presets";
import { Field, inputClass } from "./kit/field";
import { ReasonField, REASON_MIN_LENGTH } from "./kit/reason-field";

export interface PresetChoice {
  code: string;
  label: string;
}

export function PresetPicker({ userId, version, profile, presets, canGive, justGiven = false }: { userId: number; version: number; profile: AdminProfile; presets: PresetChoice[]; canGive: boolean; justGiven?: boolean }) {
  const { t, problem, number } = useI18n();
  const router = useRouter();
  const [code, setCode] = useState("");
  const [reason, setReason] = useState("");
  const [busy, setBusy] = useState(false);
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [banner, setBanner] = useState<{ text: string } | null>(null);
  const current = presets.find((p) => p.code === profile.preset_code);
  const limits = profile.limits;
  const roles = limits.creatable_roles ?? [];

  async function give() {
    setBanner(null);
    const e: Record<string, string> = {};
    if (!code) e.code = t("access.preset.pick");
    if (Array.from(reason.trim()).length < REASON_MIN_LENGTH) e.reason = t("admin.reason.too_short");
    setErrors(e);
    if (Object.keys(e).length) return;
    setBusy(true);
    try {
      const res = await fetch("/api/bff/admin-op", { method: "POST", headers: { "Content-Type": "application/json" }, credentials: "same-origin", body: JSON.stringify({ op: "user-access.preset", params: { id: userId }, body: { preset_code: code }, reason: reason.trim(), version }) });
      const data = (await res.json().catch(() => ({}))) as Partial<Problem>;
      if (res.ok) {
        // The module table below is a client form that keeps its own state and the preset has just replaced the grants: the page keys that
        // form by this query value, so it is rebuilt from the new grants (the value is the version just replaced, new on every gift).
        setReason("");
        setCode("");
        router.push(`/admin/user-access/${userId}?preset=${version}`);
        router.refresh();
      } else setBanner({ text: res.status === 412 ? t("access.stale") : res.status === 403 ? t("access.preset.not_allowed") : problem(data.code) });
    } catch {
      setBanner({ text: t("error.network") });
    } finally {
      setBusy(false);
    }
  }

  return (
    <section className="space-y-3 rounded-lg border border-slate-200 bg-white p-4 shadow-sm" aria-labelledby="pp-h" data-testid="preset-picker">
      <h2 id="pp-h" className="text-lg font-semibold">{t("access.preset.title")}</h2>
      <p className="text-sm" data-testid="preset-current">
        {profile.preset_code ? t("access.preset.current", { name: current?.label ?? profile.preset_code }) : t("access.preset.none")}
        {profile.customised ? <span className="ml-2 rounded bg-amber-100 px-2 py-0.5 text-xs text-amber-900">{t("access.preset.customised")}</span> : null}
      </p>
      {justGiven ? <p role="status" data-testid="preset-ok" className="rounded bg-green-50 p-3 text-sm text-green-800">{t("access.preset.applied")}</p> : null}
      <div data-testid="access-limits">
        <h3 className="text-sm font-semibold">{t("access.limits.title")}</h3>
        <ul className="mt-1 list-disc space-y-0.5 pl-5 text-sm text-slate-700">
          <li>{t("access.limits.creatable", { roles: roles.length ? roles.join(", ") : t("preset.creates.none") })}</li>
          <li>{t("access.limits.ceiling", { level: t(ceilingKey(limits.scope_ceiling ?? "wing")) })}</li>
          <li>{limits.daily_create_limit != null ? t("access.limits.daily", { n: number(limits.daily_create_limit) }) : t("access.limits.daily_none")}</li>
        </ul>
      </div>
      {canGive ? (
        <div className="space-y-3 border-t border-slate-100 pt-3">
          <p className="text-sm text-slate-600">{t("access.preset.intro")}</p>
          <Field label={t("access.preset.pick")} htmlFor="preset-code" required error={errors.code}>
            <select id="preset-code" value={code} onChange={(ev) => setCode(ev.target.value)} className={inputClass}>
              <option value="">{t("access.preset.pick")}</option>
              {presets.map((p) => (<option key={p.code} value={p.code}>{p.label}</option>))}
            </select>
          </Field>
          <ReasonField id="preset-reason" value={reason} onChange={setReason} error={errors.reason} />
          {banner ? (
            <p role="alert" data-testid="preset-error" className="rounded bg-red-50 p-3 text-sm text-red-800">{banner.text}</p>
          ) : null}
          <button type="button" disabled={busy} onClick={give} data-testid="preset-apply" className="rounded bg-brand-600 px-4 py-2 text-sm font-semibold text-white hover:bg-brand-700 disabled:opacity-50">{t("access.preset.apply")}</button>
        </div>
      ) : null}
    </section>
  );
}
