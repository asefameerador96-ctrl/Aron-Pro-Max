"use client";

// The editor of one KPI month's plan and the copy form (lane kpi-payout, contract 1.65.0). Everything typed stays text until it is saved; taka
// becomes integer milli-taka and a percentage integer basis points by digits, never through floating point. The BFF and the API judge again.
import { useRouter } from "next/navigation";
import { useState } from "react";
import { SrPicker } from "@/components/admin/sr-picker";
import { useI18n } from "@/components/i18n-provider";
import type { Problem } from "@/contract/types";
import { BLM_CATEGORIES, bpText, kpiTakaToMtk, percentToBp, planRules, SCOPES, SECTION_MEASURE, SECTION_SOURCES, SECTIONS, type KpiPlan, type KpiPlanWrite, type Section } from "@/lib/admin/kpi-plans";
import { formatMtkExact } from "@/lib/admin/money";
import { digitsOnly } from "@/lib/admin/taka";
import { tk, type TkKey } from "@/lib/i18n/messages-kpi-payout";

interface ComponentDraft {
  key: string;
  section: Section;
  label_en: string;
  label_bn: string;
  brand: string;
  category: string;
  source: string;
  display: string;
  order: string;
  active: boolean;
  threshold_bp: number | null;
  cap_bp: number | null;
}
interface AmountDraft {
  component_key: string;
  scope_type: string;
  scope_id: string;
  taka: string;
  target: string;
}

type Failure = Partial<Problem> & { errors?: { pointer?: string; code?: string }[] };

async function post(payload: Record<string, unknown>): Promise<{ ok: true } | { ok: false; problem: Failure } | null> {
  try {
    const res = await fetch("/api/bff/kpi-plans", { method: "POST", headers: { "Content-Type": "application/json" }, credentials: "same-origin", body: JSON.stringify(payload) });
    const json = (await res.json().catch(() => ({}))) as Failure;
    return res.ok ? { ok: true } : { ok: false, problem: json };
  } catch {
    return null;
  }
}

/** Milli-taka as plain taka text for an input ("1150", "501.79"), by digits. */
function takaInput(mtk: number | null): string {
  if (mtk === null) return "";
  const s = String(mtk).padStart(4, "0");
  const frac = s.slice(-3).replace(/0+$/, "");
  return frac ? `${s.slice(0, -3)}.${frac}` : s.slice(0, -3);
}

const input = "rounded border border-slate-300 bg-white px-2 py-1.5 text-sm";
const button = "rounded border border-slate-300 px-3 py-1.5 text-sm font-semibold text-slate-800";
const primary = "rounded-full bg-brand-600 px-4 py-2 text-sm font-semibold text-white hover:bg-brand-700 disabled:opacity-50";

function useMessages() {
  const { locale } = useI18n();
  return { locale, t: (key: TkKey, vars?: Record<string, string | number>) => tk(locale, key, vars) };
}

function failureText(t: (key: TkKey, vars?: Record<string, string | number>) => string, p: Failure): string {
  if (p.code === "ERR_PRECONDITION_FAILED") return t("kp.stale");
  if (p.code === "ERR_CONFLICT") return t("kp.exists");
  if (p.code === "ERR_VALIDATION" && p.errors?.length) return t("kp.invalid", { fields: p.errors.map((e) => `${e.pointer ?? ""} (${e.code ?? ""})`).join(", ") });
  return t("kp.failed", { code: p.code ?? "ERR_INTERNAL" });
}

export function KpiPlanEditor({ plan, canWrite, areas }: { plan: KpiPlan; canWrite: boolean; /** The wings, divisions, territories and zones by name, for the scope pick-list; absent when they could not be read. */ areas?: Record<string, { id: number; name: string }[]> }) {
  const { locale, t } = useMessages();
  const router = useRouter();
  const [name, setName] = useState(plan.name);
  const [status, setStatus] = useState<KpiPlan["status"]>(plan.status);
  const [basis, setBasis] = useState<KpiPlan["projection_basis"]>(plan.projection_basis);
  const [includeToday, setIncludeToday] = useState(plan.include_today);
  const [threshold, setThreshold] = useState(bpText(plan.threshold_bp));
  const [cap, setCap] = useState(bpText(plan.cap_bp));
  const [brandVisible, setBrandVisible] = useState(plan.brand_visible);
  const [components, setComponents] = useState<ComponentDraft[]>(() =>
    plan.components.map((c) => ({
      key: c.key, section: c.section, label_en: c.label_en, label_bn: c.label_bn ?? "", brand: c.brand_id === null ? "" : String(c.brand_id), category: c.category_code ?? "",
      source: c.target_source, display: c.display, order: String(c.display_order), active: c.active, threshold_bp: c.threshold_bp, cap_bp: c.cap_bp,
    })),
  );
  const [rows, setRows] = useState<AmountDraft[]>(() =>
    plan.amounts.map((a) => ({ component_key: a.component_key, scope_type: a.scope_type, scope_id: String(a.scope_id), taka: takaInput(a.amount_mtk), target: a.target_value === null ? "" : String(a.target_value) })),
  );
  const [reason, setReason] = useState("");
  const [busy, setBusy] = useState(false);
  const [banner, setBanner] = useState<{ ok: boolean; text: string } | null>(null);

  const patchComponent = (i: number, p: Partial<ComponentDraft>) => setComponents((cs) => cs.map((c, j) => (j === i ? { ...c, ...p } : c)));
  const patchRow = (i: number, p: Partial<AmountDraft>) => setRows((rs) => rs.map((r, j) => (j === i ? { ...r, ...p } : r)));

  /** The body as the contract wants it, or the list of fields that are not valid values yet. */
  function build(): { body: KpiPlanWrite | null; bad: string[] } {
    const bad: string[] = [];
    const thresholdBp = percentToBp(threshold);
    const capBp = percentToBp(cap);
    if (thresholdBp === null) bad.push("/threshold_bp");
    if (capBp === null) bad.push("/cap_bp");
    const cs = components.map((c, i) => {
      const brandSection = c.section === "cig_sales" || c.section === "cig_memo";
      const order = digitsOnly(c.order);
      if (order === "") bad.push(`/components/${i}/display_order`);
      return {
        key: c.key.trim(), section: c.section, label_en: c.label_en.trim(), label_bn: c.label_bn.trim() === "" ? null : c.label_bn.trim(), measure: SECTION_MEASURE[c.section],
        brand_id: brandSection && digitsOnly(c.brand) !== "" ? Number(digitsOnly(c.brand)) : null, category_code: c.section === "blm" ? c.category : null,
        target_source: c.source as KpiPlanWrite["components"][number]["target_source"], threshold_bp: c.threshold_bp, cap_bp: c.cap_bp,
        display: c.display as "effective" | "raw", display_order: Number(order || "0"), active: c.active,
      };
    });
    const as = rows.map((r, i) => {
      const paid = r.taka.trim() === "" ? null : kpiTakaToMtk(r.taka);
      if (r.taka.trim() !== "" && paid === null) bad.push(`/amounts/${i}/amount_mtk`);
      const id = r.scope_type === "default" ? "0" : digitsOnly(r.scope_id);
      if (id === "") bad.push(`/amounts/${i}/scope_id`);
      return { component_key: r.component_key, scope_type: r.scope_type as KpiPlanWrite["amounts"][number]["scope_type"], scope_id: Number(id || "0"), amount_mtk: paid, target_value: digitsOnly(r.target) === "" ? null : Number(digitsOnly(r.target)) };
    });
    if (bad.length || thresholdBp === null || capBp === null) return { body: null, bad };
    return { body: { name: name.trim(), status, projection_basis: basis, include_today: includeToday, threshold_bp: thresholdBp, cap_bp: capBp, brand_visible: brandVisible, change_reason: reason.trim(), components: cs, amounts: as }, bad };
  }

  const active = new Set(components.filter((c) => c.active).map((c) => c.key));
  let standard = 0;
  for (const r of rows) if (r.scope_type === "default" && active.has(r.component_key)) standard += kpiTakaToMtk(r.taka) ?? 0;

  async function save() {
    const { body, bad } = build();
    const issues = body ? planRules(body).map((e) => `${e.pointer} (${e.code})`) : bad;
    if (!body || issues.length) return setBanner({ ok: false, text: t("kp.invalid", { fields: issues.join(", ") }) });
    setBusy(true);
    const r = await post({ op: "save", month: plan.month, version: plan.version, body });
    setBusy(false);
    if (r === null) return setBanner({ ok: false, text: t("kp.network") });
    if (!r.ok) return setBanner({ ok: false, text: failureText(t, r.problem) });
    setBanner({ ok: true, text: t("kp.saved") });
    setReason("");
    router.refresh();
  }

  return (
    <section className="space-y-4" data-testid="kp-editor" aria-live="polite">
      <fieldset disabled={!canWrite || busy} className="space-y-4">
        <div className="grid gap-3 md:grid-cols-2">
          <label className="text-sm text-slate-700">
            <span className="mb-1 block">{t("kp.f.name")}</span>
            <input value={name} onChange={(e) => setName(e.target.value)} maxLength={80} className={`${input} w-full`} data-testid="kp-name" />
          </label>
          <label className="text-sm text-slate-700">
            <span className="mb-1 block">{t("kp.f.status")}</span>
            <select value={status} onChange={(e) => setStatus(e.target.value === "published" ? "published" : "draft")} className={input} data-testid="kp-status">
              <option value="draft">{t("kp.status.draft")}</option>
              <option value="published">{t("kp.status.published")}</option>
            </select>
          </label>
          <label className="text-sm text-slate-700">
            <span className="mb-1 block">{t("kp.f.threshold")}</span>
            <input value={threshold} onChange={(e) => setThreshold(e.target.value)} inputMode="decimal" className={input} data-testid="kp-threshold" />
          </label>
          <label className="text-sm text-slate-700">
            <span className="mb-1 block">{t("kp.f.cap")}</span>
            <input value={cap} onChange={(e) => setCap(e.target.value)} inputMode="decimal" className={input} data-testid="kp-cap" />
          </label>
          <label className="text-sm text-slate-700">
            <span className="mb-1 block">{t("kp.f.basis")}</span>
            <select value={basis} onChange={(e) => setBasis(e.target.value === "working_days" ? "working_days" : "calendar_days")} className={input} data-testid="kp-basis">
              <option value="calendar_days">{t("kp.f.basis.calendar_days")}</option>
              <option value="working_days">{t("kp.f.basis.working_days")}</option>
            </select>
          </label>
          <div className="space-y-1 text-sm text-slate-700">
            <label className="flex items-center gap-2">
              <input type="checkbox" checked={includeToday} onChange={(e) => setIncludeToday(e.target.checked)} data-testid="kp-include-today" />
              {t("kp.f.include_today")}
            </label>
            <label className="flex items-center gap-2">
              <input type="checkbox" checked={brandVisible} onChange={(e) => setBrandVisible(e.target.checked)} data-testid="kp-brand-visible" />
              {t("kp.f.brand_visible")}
            </label>
          </div>
        </div>

        <div className="space-y-2">
          <h2 className="text-heading">{t("kp.c.title")}</h2>
          <div className="overflow-x-auto">
            <table className="min-w-full text-sm" data-testid="kp-components">
              <thead>
                <tr className="text-left text-slate-600">
                  {(["kp.c.key", "kp.c.section", "kp.c.label", "kp.c.brand", "kp.c.category", "kp.c.source", "kp.c.display", "kp.c.order", "kp.c.active", "kp.col.action"] as const).map((k) => (
                    <th key={k} scope="col" className="px-1 py-1 font-semibold">{t(k)}</th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {components.map((c, i) => (
                  <tr key={i} data-testid={`kp-component-${i}`}>
                    <td className="px-1 py-1"><input value={c.key} onChange={(e) => patchComponent(i, { key: e.target.value })} maxLength={40} className={`${input} w-32`} aria-label={t("kp.c.key")} data-testid={`kp-c-key-${i}`} /></td>
                    <td className="px-1 py-1">
                      <select
                        value={c.section}
                        onChange={(e) => {
                          const section = SECTIONS.find((s) => s === e.target.value) ?? "cig_sales";
                          patchComponent(i, { section, source: SECTION_SOURCES[section][0]!, display: section === "cig_sales" || section === "blm" ? "effective" : "raw", category: section === "blm" ? BLM_CATEGORIES[0] : "", brand: section === "cig_sales" || section === "cig_memo" ? c.brand : "" });
                        }}
                        className={input}
                        aria-label={t("kp.c.section")}
                        data-testid={`kp-c-section-${i}`}
                      >
                        {SECTIONS.map((s) => (<option key={s} value={s}>{t(`kp.section.${s}`)}</option>))}
                      </select>
                    </td>
                    <td className="px-1 py-1"><input value={c.label_en} onChange={(e) => patchComponent(i, { label_en: e.target.value })} maxLength={80} className={`${input} w-36`} aria-label={t("kp.c.label")} data-testid={`kp-c-label-${i}`} /></td>
                    <td className="px-1 py-1"><input value={c.brand} onChange={(e) => patchComponent(i, { brand: digitsOnly(e.target.value) })} disabled={c.section !== "cig_sales" && c.section !== "cig_memo"} inputMode="numeric" className={`${input} w-20`} aria-label={t("kp.c.brand")} data-testid={`kp-c-brand-${i}`} /></td>
                    <td className="px-1 py-1">
                      <select value={c.category} onChange={(e) => patchComponent(i, { category: e.target.value })} disabled={c.section !== "blm"} className={input} aria-label={t("kp.c.category")}>
                        <option value="" />
                        {BLM_CATEGORIES.map((s) => (<option key={s} value={s}>{s}</option>))}
                      </select>
                    </td>
                    <td className="px-1 py-1">
                      <select value={c.source} onChange={(e) => patchComponent(i, { source: e.target.value })} className={input} aria-label={t("kp.c.source")}>
                        {SECTION_SOURCES[c.section].map((s) => (<option key={s} value={s}>{t(`kp.source.${s}`)}</option>))}
                      </select>
                    </td>
                    <td className="px-1 py-1">
                      <select value={c.display} onChange={(e) => patchComponent(i, { display: e.target.value })} className={`${input} w-44`} aria-label={t("kp.c.display")}>
                        <option value="effective">{t("kp.display.effective")}</option>
                        <option value="raw">{t("kp.display.raw")}</option>
                      </select>
                    </td>
                    <td className="px-1 py-1"><input value={c.order} onChange={(e) => patchComponent(i, { order: digitsOnly(e.target.value) })} inputMode="numeric" className={`${input} w-16`} aria-label={t("kp.c.order")} /></td>
                    <td className="px-1 py-1"><input type="checkbox" checked={c.active} onChange={(e) => patchComponent(i, { active: e.target.checked })} aria-label={t("kp.c.active")} /></td>
                    <td className="px-1 py-1">
                      <button type="button" className="underline" onClick={() => { setRows((rs) => rs.filter((r) => r.component_key !== c.key)); setComponents((cs) => cs.filter((_c, j) => j !== i)); }} data-testid={`kp-c-remove-${i}`}>
                        {t("kp.c.remove")}
                      </button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <button type="button" className={button} onClick={() => setComponents((cs) => [...cs, { key: "", section: "cig_sales", label_en: "", label_bn: "", brand: "", category: "", source: "route_targets", display: "effective", order: String(cs.length + 1), active: true, threshold_bp: null, cap_bp: null }])} data-testid="kp-c-add">
            {t("kp.c.add")}
          </button>
        </div>

        <div className="space-y-2">
          <h2 className="text-heading">{t("kp.a.title")}</h2>
          <p className="text-sm text-slate-600">{t("kp.a.intro")}</p>
          <p className="text-sm font-semibold" data-testid="kp-standard-total">{t("kp.a.total", { total: formatMtkExact(locale, standard) })}</p>
          <div className="overflow-x-auto">
            <table className="min-w-full text-sm" data-testid="kp-amounts">
              <thead>
                <tr className="text-left text-slate-600">
                  {(["kp.a.component", "kp.a.scope", "kp.a.scope_id", "kp.a.amount", "kp.a.target", "kp.col.action"] as const).map((k) => (
                    <th key={k} scope="col" className="px-1 py-1 font-semibold">{t(k)}</th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {rows.map((r, i) => (
                  <tr key={i} data-testid={`kp-amount-${i}`}>
                    <td className="px-1 py-1">
                      <select value={r.component_key} onChange={(e) => patchRow(i, { component_key: e.target.value })} className={input} aria-label={t("kp.a.component")} data-testid={`kp-a-component-${i}`}>
                        <option value="" />
                        {components.map((c, j) => (<option key={j} value={c.key}>{c.label_en || c.key}</option>))}
                      </select>
                    </td>
                    <td className="px-1 py-1">
                      <select value={r.scope_type} onChange={(e) => patchRow(i, { scope_type: e.target.value, scope_id: e.target.value === "default" ? "0" : "" })} className={input} aria-label={t("kp.a.scope")} data-testid={`kp-a-scope-${i}`}>
                        {SCOPES.map((s) => (<option key={s} value={s}>{t(`kp.scope.${s}`)}</option>))}
                      </select>
                    </td>
                    <td className="px-1 py-1">
                      {r.scope_type === "default" ? null : r.scope_type === "sr" ? (
                        <SrPicker value={r.scope_id} onChange={(id) => patchRow(i, { scope_id: id })} className={`${input} w-48`} testId={`kp-a-sr-${i}`} labels={{ search: t("kp.a.sr_search"), none: t("kp.a.sr_none"), chosen: (id) => t("kp.a.sr_chosen", { id }), change: t("kp.a.sr_change"), id: t("kp.a.scope_id") }} />
                      ) : areas?.[r.scope_type]?.length ? (
                        <select value={r.scope_id} onChange={(e) => patchRow(i, { scope_id: e.target.value })} className={`${input} w-48`} aria-label={t("kp.a.scope_id")} data-testid={`kp-a-scope-id-${i}`}>
                          <option value="" />
                          {r.scope_id !== "" && !areas[r.scope_type]!.some((a) => String(a.id) === r.scope_id) ? <option value={r.scope_id}>{r.scope_id}</option> : null}
                          {areas[r.scope_type]!.map((a) => (<option key={a.id} value={a.id}>{a.name}</option>))}
                        </select>
                      ) : (
                        <input value={r.scope_id} onChange={(e) => patchRow(i, { scope_id: digitsOnly(e.target.value) })} inputMode="numeric" className={`${input} w-24`} aria-label={t("kp.a.scope_id")} data-testid={`kp-a-scope-id-${i}`} />
                      )}
                    </td>
                    <td className="px-1 py-1"><input value={r.taka} onChange={(e) => patchRow(i, { taka: e.target.value })} inputMode="decimal" className={`${input} w-28`} aria-label={t("kp.a.amount")} data-testid={`kp-a-taka-${i}`} /></td>
                    <td className="px-1 py-1"><input value={r.target} onChange={(e) => patchRow(i, { target: digitsOnly(e.target.value) })} inputMode="numeric" className={`${input} w-28`} aria-label={t("kp.a.target")} /></td>
                    <td className="px-1 py-1"><button type="button" className="underline" onClick={() => setRows((rs) => rs.filter((_r, j) => j !== i))}>{t("kp.c.remove")}</button></td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <button type="button" className={button} onClick={() => setRows((rs) => [...rs, { component_key: components[0]?.key ?? "", scope_type: "default", scope_id: "0", taka: "", target: "" }])} data-testid="kp-a-add">
            {t("kp.a.add")}
          </button>
        </div>

        {canWrite ? (
          <div className="space-y-2">
            <label className="block text-sm text-slate-700">
              <span className="mb-1 block">{t("kp.reason")}</span>
              <textarea value={reason} onChange={(e) => setReason(e.target.value)} rows={2} maxLength={500} className={`${input} w-full`} data-testid="kp-reason" />
            </label>
            <button type="button" disabled={busy} onClick={() => void save()} className={primary} data-testid="kp-save">
              {t("kp.save")}
            </button>
          </div>
        ) : null}
      </fieldset>
      {!canWrite ? <p className="text-sm text-slate-600" data-testid="kp-read-only">{t("kp.read_only")}</p> : null}
      {banner ? (
        <p role={banner.ok ? "status" : "alert"} data-testid={banner.ok ? "kp-ok" : "kp-error"} className={banner.ok ? "text-success-on-container" : "text-danger-on-container"}>
          {banner.text}
        </p>
      ) : null}
    </section>
  );
}

/** Copy a month into a new one with a multiplier: the owner doubled the total from one month to the next. */
export function KpiPlanCopy({ months, suggested }: { months: readonly { month: string; name: string }[]; suggested: string }) {
  const { t } = useMessages();
  const router = useRouter();
  const [from, setFrom] = useState(months[0]?.month ?? "");
  const [to, setTo] = useState(suggested);
  const [multiplier, setMultiplier] = useState("100");
  const [reason, setReason] = useState("");
  const [busy, setBusy] = useState(false);
  const [banner, setBanner] = useState<{ ok: boolean; text: string } | null>(null);

  async function copy() {
    const bp = percentToBp(multiplier);
    if (bp === null || bp < 1) return setBanner({ ok: false, text: t("kp.invalid", { fields: "/multiplier_bp" }) });
    setBusy(true);
    const r = await post({ op: "copy", month: to.trim(), body: { from_month: from, multiplier_bp: bp, change_reason: reason.trim() } });
    setBusy(false);
    if (r === null) return setBanner({ ok: false, text: t("kp.network") });
    if (!r.ok) return setBanner({ ok: false, text: failureText(t, r.problem) });
    setBanner({ ok: true, text: t("kp.copy.done") });
    setReason("");
    router.refresh();
  }

  return (
    <section className="space-y-3" data-testid="kp-copy" aria-live="polite">
      <div className="flex flex-wrap items-end gap-3">
        <label className="text-sm text-slate-700">
          <span className="mb-1 block">{t("kp.copy.from")}</span>
          <select value={from} onChange={(e) => setFrom(e.target.value)} className={input} data-testid="kp-copy-from">
            {months.map((m) => (<option key={m.month} value={m.month}>{m.name} ({m.month})</option>))}
          </select>
        </label>
        <label className="text-sm text-slate-700">
          <span className="mb-1 block">{t("kp.copy.to")}</span>
          <input value={to} onChange={(e) => setTo(e.target.value)} maxLength={7} className={`${input} w-28`} data-testid="kp-copy-to" />
        </label>
        <label className="text-sm text-slate-700">
          <span className="mb-1 block">{t("kp.copy.multiplier")}</span>
          <input value={multiplier} onChange={(e) => setMultiplier(e.target.value)} inputMode="decimal" className={`${input} w-24`} data-testid="kp-copy-multiplier" />
        </label>
      </div>
      <label className="block text-sm text-slate-700">
        <span className="mb-1 block">{t("kp.reason")}</span>
        <textarea value={reason} onChange={(e) => setReason(e.target.value)} rows={2} maxLength={500} className={`${input} w-full`} data-testid="kp-copy-reason" />
      </label>
      <button type="button" disabled={busy || months.length === 0} onClick={() => void copy()} className={primary} data-testid="kp-copy-submit">
        {t("kp.copy.submit")}
      </button>
      {banner ? (
        <p role={banner.ok ? "status" : "alert"} data-testid={banner.ok ? "kp-copy-ok" : "kp-copy-error"} className={banner.ok ? "text-success-on-container" : "text-danger-on-container"}>
          {banner.text}
        </p>
      ) : null}
    </section>
  );
}
