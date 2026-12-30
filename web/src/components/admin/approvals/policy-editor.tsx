"use client";
// The policy editor (Super Admin only, D-APPROVAL-CORE-05): mode, levels with their roles, value bands, scope rule, separate approvers,
// fallback approver, expiry, effective date and the mandatory reason. Saving makes a new version (If-Match = the version read, 0 for the
// first one). The save uuid is made once per attempt-set so a retry after a lost answer is the same save. The API repeats every rule,
// including the deadlock guard (a level with fewer than two possible approvers is refused).
import { IdPicker } from "@/components/admin/kit/id-picker";
import { useRouter } from "next/navigation";
import { useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import type { Problem } from "@/contract/types";
import { APPROVAL_ROLES, draftOf, MAX_BANDS, MAX_LEVELS, policyBody, ROLE_KEYS, type ApprovalPolicy, type ApprovalRole, type DraftError, type PolicyDraft } from "@/lib/admin/approvals";
import type { MessageKey } from "@/lib/i18n";

const ERR_KEYS: Record<DraftError, MessageKey> = { levels: "appr.pol.err.levels", bands: "appr.pol.err.bands", number: "appr.pol.err.number", reason: "appr.pol.err.reason" };
const inputCls = "mt-1 w-full rounded border border-slate-300 px-2 py-1.5 text-body";

export function PolicyEditor({ subjectType, policy, latestVersion, today }: { subjectType: string; policy: ApprovalPolicy; latestVersion: number; today: string }) {
  const { t, problem } = useI18n();
  const router = useRouter();
  const [d, setD] = useState<PolicyDraft>(() => draftOf(policy, today));
  const [uuid, setUuid] = useState(() => crypto.randomUUID());
  const [busy, setBusy] = useState(false);
  const [msg, setMsg] = useState<{ kind: "ok" | "error"; text: string } | null>(null);
  const set = (patch: Partial<PolicyDraft>) => setD((x) => ({ ...x, ...patch }));

  function toggleRole(i: number, role: ApprovalRole) {
    set({ levels: d.levels.map((l, k) => (k === i ? (l.includes(role) ? l.filter((r) => r !== role) : [...l, role]) : l)) });
  }

  async function save() {
    const built = policyBody(d, uuid);
    if (!built.ok) {
      setMsg({ kind: "error", text: t(ERR_KEYS[built.error]) });
      return;
    }
    setBusy(true);
    setMsg(null);
    try {
      const { change_reason, ...body } = built.body;
      const res = await fetch("/api/bff/admin-op", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        credentials: "same-origin",
        body: JSON.stringify({ op: "approval.policy.put", params: { subject_type: subjectType }, body, reason: change_reason, version: latestVersion }),
      });
      const data = (await res.json().catch(() => ({}))) as Partial<Problem> & { errors?: { code?: string }[] };
      if (res.ok) {
        setMsg({ kind: "ok", text: t("appr.pol.saved") });
        setUuid(crypto.randomUUID());
        router.refresh();
      } else {
        const deadlock = data.errors?.some((e) => e.code === "approver_deadlock");
        setMsg({ kind: "error", text: deadlock ? t("appr.pol.err.deadlock") : problem(data.code) });
      }
    } catch {
      setMsg({ kind: "error", text: t("error.network") });
    } finally {
      setBusy(false);
    }
  }

  return (
    <form
      className="space-y-4"
      data-testid="policy-editor"
      onSubmit={(e) => {
        e.preventDefault();
        void save();
      }}
    >
      <label className="block text-sm">
        <span className="font-medium">{t("appr.pol.mode")}</span>
        <select value={d.mode} onChange={(e) => set({ mode: e.target.value as PolicyDraft["mode"] })} className={inputCls} data-testid="policy-mode">
          <option value="direct">{t("appr.pol.mode.direct")}</option>
          <option value="maker_checker">{t("appr.pol.mode.maker_checker")}</option>
        </select>
      </label>

      {d.mode === "maker_checker" ? (
        <>
          <fieldset className="space-y-3" data-testid="policy-levels">
            <legend className="font-medium">{t("appr.pol.levels")}</legend>
            {d.levels.map((roles, i) => (
              <div key={i} className="rounded border border-slate-200 p-3">
                <p className="text-sm font-medium">{t("appr.pol.level_roles", { n: i + 1 })}</p>
                <div className="mt-1 flex flex-wrap gap-x-4 gap-y-1">
                  {APPROVAL_ROLES.map((r) => (
                    <label key={r} className="inline-flex items-center gap-1.5 text-sm">
                      <input type="checkbox" checked={roles.includes(r)} onChange={() => toggleRole(i, r)} data-testid={`level-${i + 1}-${r}`} />
                      <span>{t(ROLE_KEYS[r])}</span>
                    </label>
                  ))}
                </div>
                {d.levels.length > 1 ? (
                  <button type="button" onClick={() => set({ levels: d.levels.filter((_, k) => k !== i), bands: d.bands.map((b) => ({ ...b, levels: String(Math.min(Number(b.levels) || 1, d.levels.length - 1)) })) })} className="mt-2 text-sm text-accent underline">
                    {t("appr.pol.remove_level", { n: i + 1 })}
                  </button>
                ) : null}
              </div>
            ))}
            {d.levels.length < MAX_LEVELS ? (
              <button type="button" onClick={() => set({ levels: [...d.levels, ["SUPERADMIN"]] })} className="rounded-full border border-slate-300 px-3 py-1.5 text-sm hover:bg-slate-100" data-testid="add-level">
                {t("appr.pol.add_level")}
              </button>
            ) : null}
          </fieldset>

          <fieldset className="space-y-2" data-testid="policy-bands">
            <legend className="font-medium">{t("appr.pol.bands")}</legend>
            <p className="text-secondary text-sm">{t("appr.pol.bands_hint")}</p>
            {d.bands.map((b, i) => (
              <div key={i} className="flex flex-wrap items-end gap-3">
                <label className="text-sm">
                  <span>{t("appr.pol.band_limit")}</span>
                  <input inputMode="numeric" value={b.upTo} onChange={(e) => set({ bands: d.bands.map((x, k) => (k === i ? { ...x, upTo: e.target.value } : x)) })} className={inputCls} />
                </label>
                <label className="text-sm">
                  <span>{t("appr.pol.band_levels")}</span>
                  <input inputMode="numeric" value={b.levels} onChange={(e) => set({ bands: d.bands.map((x, k) => (k === i ? { ...x, levels: e.target.value } : x)) })} className={inputCls} />
                </label>
                <button type="button" onClick={() => set({ bands: d.bands.filter((_, k) => k !== i) })} className="pb-2 text-sm text-accent underline">
                  {t("appr.pol.remove_band", { n: i + 1 })}
                </button>
              </div>
            ))}
            {d.bands.length < MAX_BANDS ? (
              <button type="button" onClick={() => set({ bands: [...d.bands, { upTo: "", levels: "1" }] })} className="rounded-full border border-slate-300 px-3 py-1.5 text-sm hover:bg-slate-100">
                {t("appr.pol.add_band")}
              </button>
            ) : null}
          </fieldset>

          <label className="flex items-center gap-2 text-sm">
            <input type="checkbox" checked={d.scopeRule} onChange={(e) => set({ scopeRule: e.target.checked })} data-testid="policy-scope" />
            <span>{t("appr.pol.scope_rule")}</span>
          </label>
          <label className="flex items-center gap-2 text-sm">
            <input type="checkbox" checked={d.distinct} onChange={(e) => set({ distinct: e.target.checked })} data-testid="policy-distinct" />
            <span>{t("appr.pol.distinct")}</span>
          </label>
          <label className="block text-sm">
            <span className="font-medium">{t("appr.pol.fallback")}</span>
            <IdPicker id="policy-fallback" kind="user" value={d.fallback} onChange={(v) => set({ fallback: v })} className={inputCls} />
            <span className="block text-secondary">{t("appr.pol.fallback_hint")}</span>
          </label>
          <label className="block text-sm">
            <span className="font-medium">{t("appr.pol.expire")}</span>
            <input inputMode="numeric" value={d.expire} onChange={(e) => set({ expire: e.target.value })} className={inputCls} data-testid="policy-expire" />
            <span className="block text-secondary">{t("appr.pol.expire_hint")}</span>
          </label>
        </>
      ) : null}

      <label className="block text-sm">
        <span className="font-medium">{t("appr.pol.effective")}</span>
        <input type="date" min={today} value={d.effectiveFrom} onChange={(e) => set({ effectiveFrom: e.target.value })} className={inputCls} data-testid="policy-effective" />
      </label>
      <label className="block text-sm">
        <span className="font-medium">{t("appr.pol.reason")}</span>
        <textarea rows={2} maxLength={500} value={d.reason} onChange={(e) => set({ reason: e.target.value })} className={inputCls} data-testid="policy-reason" />
      </label>

      <button type="submit" disabled={busy} className="rounded-full bg-brand-600 px-4 py-2 text-sm font-semibold text-white hover:bg-brand-700 disabled:opacity-50" data-testid="policy-save">
        {t("appr.pol.save")}
      </button>
      {msg ? (
        <p role={msg.kind === "error" ? "alert" : "status"} data-testid={msg.kind === "error" ? "policy-error" : "policy-ok"} className={msg.kind === "error" ? "text-danger-on-container" : "text-success-on-container"}>
          {msg.text}
        </p>
      ) : null}
    </form>
  );
}
