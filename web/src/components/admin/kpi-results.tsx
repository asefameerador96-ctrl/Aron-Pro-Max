"use client";
// The parts of the KPI results page that act (D-KPI-ENGINE-06, contract 1.74.0): "Run preparation again" and the choice of an SR by name.
import { useRouter } from "next/navigation";
import { useState } from "react";
import { SrPicker } from "@/components/admin/sr-picker";
import { useI18n } from "@/components/i18n-provider";
import type { Problem } from "@/contract/types";
import { REASON_MAX, REASON_MIN } from "@/lib/admin/kpi-plans";
import { tk } from "@/lib/i18n/messages-kpi-payout";

const input = "rounded border border-slate-300 bg-white px-2 py-1.5 text-sm";

export function KpiRunAgain({ month }: { month: string }) {
  const { locale } = useI18n();
  const router = useRouter();
  const [reason, setReason] = useState("");
  // One request id per typed request: a retry of a failed send is the same request.
  const [uuid, setUuid] = useState(() => crypto.randomUUID());
  const [busy, setBusy] = useState(false);
  const [banner, setBanner] = useState<{ ok: boolean; text: string } | null>(null);
  const length = [...reason.trim()].length;

  async function run() {
    setBusy(true);
    let text: string | null = null;
    try {
      const res = await fetch("/api/bff/kpi-plans", { method: "POST", headers: { "Content-Type": "application/json" }, credentials: "same-origin", body: JSON.stringify({ op: "run", month, body: { request_uuid: uuid, reason: reason.trim() } }) });
      if (!res.ok) text = tk(locale, "kp.failed", { code: ((await res.json().catch(() => ({}))) as Partial<Problem>).code ?? "ERR_INTERNAL" });
    } catch {
      text = tk(locale, "kp.network");
    }
    setBusy(false);
    if (text !== null) return setBanner({ ok: false, text });
    setBanner({ ok: true, text: tk(locale, "ks.run.sent") });
    setReason("");
    setUuid(crypto.randomUUID());
    router.refresh();
  }

  return (
    <div className="space-y-2" aria-live="polite">
      <p className="text-sm text-slate-600">{tk(locale, "ks.run.intro")}</p>
      <label className="block text-sm text-slate-700">
        <span className="mb-1 block">{tk(locale, "kp.reason")}</span>
        <textarea value={reason} onChange={(e) => setReason(e.target.value)} rows={2} maxLength={REASON_MAX} className={`${input} w-full`} data-testid="ks-reason" />
      </label>
      <button type="button" disabled={busy || length < REASON_MIN} onClick={() => void run()} className="rounded-full bg-brand-600 px-4 py-2 text-sm font-semibold text-white hover:bg-brand-700 disabled:opacity-50" data-testid="ks-run">
        {tk(locale, "ks.run.button")}
      </button>
      {banner ? (
        <p role={banner.ok ? "status" : "alert"} data-testid={banner.ok ? "ks-ok" : "ks-error"} className={banner.ok ? "text-success-on-container" : "text-danger-on-container"}>{banner.text}</p>
      ) : null}
    </div>
  );
}

export function KpiSrChoice({ month, value }: { month: string; value: string }) {
  const { locale } = useI18n();
  const router = useRouter();
  return (
    <SrPicker
      value={value}
      onChange={(id) => { if (id !== "" && id !== value) router.push(`/admin/kpi-plans/${month}/results?sr=${id}`); }}
      className={`${input} w-64`}
      testId="ks-sr"
      labels={{ search: tk(locale, "kp.a.sr_search"), none: tk(locale, "kp.a.sr_none"), chosen: (id) => tk(locale, "kp.a.sr_chosen", { id }), change: tk(locale, "kp.a.sr_change"), id: tk(locale, "kp.a.scope_id") }}
    />
  );
}
