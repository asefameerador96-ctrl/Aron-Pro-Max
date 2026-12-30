"use client";
// The KPI definition form (D-OWNER-CONFIG-PORTALS-01): a new KPI (key typed, If-Match 0) or the next version of one (If-Match = the latest
// version read). Everything is a choice from the fixed catalogue; there is no expression field. The save uuid is made once per
// attempt-set, so a retry after a lost answer is the same save. The API repeats every rule (one slot per measure, effective month).
import { IdListPicker } from "@/components/admin/kit/id-list-picker";
import { useRouter } from "next/navigation";
import { useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import type { Problem } from "@/contract/types";
import { emptyDraft, KPI_CATEGORIES, kpiBody, measureKey, nextMonth, unitKey, type DraftError, type KpiDraft, type KpiMeasureCatalogue } from "@/lib/admin/kpi-registry";
import type { MessageKey } from "@/lib/i18n";

const ERR_KEYS: Record<DraftError, MessageKey> = {
  key: "kreg.err.key",
  labels: "kreg.err.labels",
  measure: "kreg.err.measure",
  ids: "kreg.err.ids",
  category: "kreg.err.category",
  roles: "kreg.err.roles",
  order: "kreg.err.order",
  month: "kreg.err.month",
  reason: "kreg.err.reason",
};
/** A measure that counts one category only (Volume total: cigarettes) has it chosen already; the API refuses the measure without it. */
const onlyCategory = (c: KpiMeasureCatalogue, code: string): string[] => {
  const m = c.measures.find((x) => x.code === code);
  return code === "volume_total" ? ["cigarette"] : m?.categories.length === 1 ? [...m.categories] : [];
};
const inputCls = "mt-1 w-full rounded border border-slate-300 px-2 py-1.5 text-body";

export function KpiDefEditor({ catalogue, initial, today, latestVersion, keyEditable, testId = "kpi-editor" }: { catalogue: KpiMeasureCatalogue; initial?: KpiDraft; today: string; latestVersion: number; keyEditable: boolean; testId?: string }) {
  const { t, problem } = useI18n();
  const router = useRouter();
  const [d, setD] = useState<KpiDraft>(() => initial ?? emptyDraft(today, catalogue.roles));
  const [uuid, setUuid] = useState(() => crypto.randomUUID());
  const [busy, setBusy] = useState(false);
  const [msg, setMsg] = useState<{ kind: "ok" | "error"; text: string } | null>(null);
  const set = (patch: Partial<KpiDraft>) => setD((x) => ({ ...x, ...patch }));
  const measure = catalogue.measures.find((m) => m.code === d.measure);
  const labelFor = (code: string, fallback: string) => {
    const k = measureKey(code);
    return k ? t(k) : fallback;
  };
  const unitName = (code: string) => {
    const k = unitKey(code);
    return k ? t(k) : code;
  };

  function toggle(list: string[], v: string): string[] {
    return list.includes(v) ? list.filter((x) => x !== v) : [...list, v];
  }

  async function save() {
    const built = kpiBody(d, catalogue, uuid, keyEditable);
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
        body: JSON.stringify({ op: "kpi.def.put", params: { key: d.key }, body, reason: change_reason, version: latestVersion }),
      });
      const data = (await res.json().catch(() => ({}))) as Partial<Problem> & { status?: string; errors?: { code?: string }[] };
      if (res.ok) {
        setMsg({ kind: "ok", text: t(data.status === "pending_approval" ? "kreg.saved_pending" : "kreg.saved") });
        setUuid(crypto.randomUUID());
        router.refresh();
      } else {
        const inUse = data.errors?.some((e) => e.code === "measure_in_use");
        const text = inUse ? t("kreg.err.measure_in_use") : data.code === "ERR_PRECONDITION_FAILED" ? t("kreg.err.stale") : problem(data.code);
        setMsg({ kind: "error", text });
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
      data-testid={testId}
      onSubmit={(e) => {
        e.preventDefault();
        void save();
      }}
    >
      {keyEditable ? (
        <label className="block text-sm">
          <span className="font-medium">{t("kreg.f.key")}</span>
          <input value={d.key} maxLength={48} onChange={(e) => set({ key: e.target.value })} className={inputCls} data-testid="kpi-key" autoCapitalize="none" spellCheck={false} />
          <span className="block text-secondary">{t("kreg.f.key_hint")}</span>
        </label>
      ) : null}
      <div className="grid gap-4 md:grid-cols-2">
        <label className="block text-sm">
          <span className="font-medium">{t("kreg.f.label_en")}</span>
          <input value={d.labelEn} maxLength={80} onChange={(e) => set({ labelEn: e.target.value })} className={inputCls} data-testid="kpi-label-en" />
        </label>
        <label className="block text-sm">
          <span className="font-medium">{t("kreg.f.label_bn")}</span>
          <input value={d.labelBn} maxLength={160} onChange={(e) => set({ labelBn: e.target.value })} className={inputCls} data-testid="kpi-label-bn" lang="bn" />
        </label>
      </div>

      <label className="block text-sm">
        <span className="font-medium">{t("kreg.f.measure")}</span>
        <select value={d.measure} onChange={(e) => set({ measure: e.target.value, categories: onlyCategory(catalogue, e.target.value) })} className={inputCls} data-testid="kpi-measure">
          {catalogue.measures.map((m) => (
            <option key={m.code} value={m.code}>
              {labelFor(m.code, m.label_en)}
            </option>
          ))}
        </select>
        {measure ? <span className="block text-secondary">{t("kreg.f.unit", { unit: unitName(measure.unit) })}</span> : null}
      </label>

      {measure?.filters.includes("brand_ids") ? (
        <div className="block text-sm">
          <label htmlFor="kpi-brands" className="font-medium">{t("kreg.f.brands")}</label>
          <IdListPicker id="kpi-brands" kind="brand" value={d.brandIds} onChange={(v) => set({ brandIds: v })} className={inputCls} testId="kpi-brands" />
          <span className="block text-secondary">{t("kreg.f.ids_hint")}</span>
        </div>
      ) : null}
      {measure?.filters.includes("sku_ids") ? (
        <div className="block text-sm">
          <label htmlFor="kpi-skus" className="font-medium">{t("kreg.f.skus")}</label>
          <IdListPicker id="kpi-skus" kind="sku" value={d.skuIds} onChange={(v) => set({ skuIds: v })} className={inputCls} testId="kpi-skus" />
          <span className="block text-secondary">{t("kreg.f.ids_hint")}</span>
        </div>
      ) : null}
      {measure && measure.categories.length > 0 ? (
        <fieldset data-testid="kpi-categories">
          <legend className="text-sm font-medium">{t("kreg.f.categories")}</legend>
          <div className="mt-1 flex flex-wrap gap-x-4 gap-y-1">
            {KPI_CATEGORIES.filter((c) => (measure.categories as readonly string[]).includes(c)).map((c) => (
              <label key={c} className="inline-flex items-center gap-1.5 text-sm">
                <input
                  type={measure.code === "category_volume" ? "radio" : "checkbox"}
                  name="kpi-category"
                  checked={d.categories.includes(c)}
                  onChange={() => set({ categories: measure.code === "category_volume" ? [c] : toggle(d.categories, c) })}
                  data-testid={`kpi-cat-${c}`}
                />
                <span>{t(`kreg.cat.${c}` as MessageKey)}</span>
              </label>
            ))}
          </div>
        </fieldset>
      ) : null}

      <fieldset data-testid="kpi-roles">
        <legend className="text-sm font-medium">{t("kreg.f.roles")}</legend>
        <div className="mt-1 flex flex-wrap gap-x-4 gap-y-1">
          {catalogue.roles.map((r) => (
            <label key={r} className="inline-flex items-center gap-1.5 text-sm">
              <input type="checkbox" checked={d.roles.includes(r)} onChange={() => set({ roles: toggle(d.roles, r) })} data-testid={`kpi-role-${r}`} />
              <span>{r}</span>
            </label>
          ))}
        </div>
      </fieldset>

      <div className="grid gap-4 md:grid-cols-2">
        <label className="block text-sm">
          <span className="font-medium">{t("kreg.f.order")}</span>
          <input inputMode="numeric" value={d.displayOrder} onChange={(e) => set({ displayOrder: e.target.value })} className={inputCls} data-testid="kpi-order" />
        </label>
        <label className="block text-sm">
          <span className="font-medium">{t("kreg.f.month")}</span>
          <input type="month" min={nextMonth(today)} value={d.effectiveMonth} onChange={(e) => set({ effectiveMonth: e.target.value })} className={inputCls} data-testid="kpi-month" />
          <span className="block text-secondary">{t("kreg.f.month_hint")}</span>
        </label>
      </div>
      <label className="flex items-center gap-2 text-sm">
        <input type="checkbox" checked={d.active} onChange={(e) => set({ active: e.target.checked })} data-testid="kpi-active" />
        <span>{t("kreg.f.active")}</span>
      </label>
      <label className="block text-sm">
        <span className="font-medium">{t("kreg.f.reason")}</span>
        <textarea rows={2} maxLength={500} value={d.reason} onChange={(e) => set({ reason: e.target.value })} className={inputCls} data-testid="kpi-reason" />
        <span className="block text-secondary">{t("kreg.f.reason_hint")}</span>
      </label>

      <button type="submit" disabled={busy} className="min-h-11 rounded-full bg-brand-600 px-4 py-2 text-sm font-semibold text-white hover:bg-brand-700 disabled:opacity-50" data-testid="kpi-save">
        {t("kreg.save")}
      </button>
      {msg ? (
        <p role={msg.kind === "error" ? "alert" : "status"} data-testid={msg.kind === "error" ? "kpi-error" : "kpi-ok"} className={msg.kind === "error" ? "text-danger-on-container" : "text-success-on-container"}>
          {msg.text}
        </p>
      ) : null}
    </form>
  );
}
