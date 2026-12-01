"use client";
// Change one route x SKU x month target: a one-row batch through the same operations as the sheet upload (dry run, then commit with a
// reason; idempotent by batch uuid, so a retried save replays and never doubles). Lane portal-target-kpi.
import { useRouter } from "next/navigation";
import { useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import type { MessageKey } from "@/lib/i18n/messages-en";
import { callOp } from "./sheet-import";
import { inputClass, Field } from "./kit/field";
import { ReasonField, REASON_MIN_LENGTH } from "./kit/reason-field";

const QTY = /^\d{1,10}$/;

export function RouteTargetEdit({ currentMonth }: { currentMonth: string }) {
  const { t, problem } = useI18n();
  const router = useRouter();
  const [route, setRoute] = useState("");
  const [sku, setSku] = useState("");
  const [month, setMonth] = useState(currentMonth);
  const [qty, setQty] = useState("");
  const [reason, setReason] = useState("");
  const [reasonError, setReasonError] = useState<string | null>(null);
  const [batch, setBatch] = useState(() => crypto.randomUUID());
  const [checked, setChecked] = useState<"new" | "replace" | null>(null);
  const [busy, setBusy] = useState(false);
  const [banner, setBanner] = useState<{ ok: boolean; text: string } | null>(null);

  const rows = () => [{ route_code: route.trim(), sku_code: sku.trim(), month, qty_base: Number(qty) }];
  const edit = (f: () => void) => { f(); setChecked(null); setBanner(null); setBatch(crypto.randomUUID()); };
  const complete = route.trim() !== "" && sku.trim() !== "" && month !== "" && qty !== "";

  async function check() {
    if (!complete) return setBanner({ ok: false, text: t("tgt.edit.fields_required") });
    if (!QTY.test(qty) || Number(qty) > 1_000_000_000) return setBanner({ ok: false, text: t("tgt.edit.qty_invalid") });
    setBusy(true);
    setBanner(null);
    const r = await callOp("route-targets.validate", { batch_uuid: batch, rows: rows(), dry_run: true });
    setBusy(false);
    if (!r.ok) return setBanner({ ok: false, text: problem(r.problem.code) });
    const d = r.data as { errors?: { code: string }[]; replaces?: number };
    if (d.errors?.length) {
      const key = `rt.problem.${d.errors[0]!.code}` as MessageKey;
      return setBanner({ ok: false, text: t(key) });
    }
    setChecked((d.replaces ?? 0) > 0 ? "replace" : "new");
  }

  async function save() {
    if (!checked) return;
    if (Array.from(reason.trim()).length < REASON_MIN_LENGTH) return setReasonError(t("admin.reason.too_short"));
    setReasonError(null);
    setBusy(true);
    const r = await callOp("route-targets.commit", { batch_uuid: batch, rows: rows(), dry_run: false }, reason.trim());
    setBusy(false);
    if (!r.ok) return setBanner({ ok: false, text: problem(r.problem.code) });
    const d = r.data as { replayed?: boolean } | null;
    setBanner({ ok: true, text: d?.replayed ? t("tgt.edit.replayed") : t("tgt.edit.saved") });
    setChecked(null);
    setReason("");
    setBatch(crypto.randomUUID());
    router.refresh();
  }

  return (
    <div className="space-y-3" data-testid="rt-edit">
      <h2 className="text-lg font-semibold">{t("tgt.edit.title")}</h2>
      <p className="text-sm text-slate-600">{t("tgt.edit.intro")}</p>
      <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
        <Field label={t("tgt.edit.route")} htmlFor="rte-route"><input id="rte-route" className={inputClass} value={route} onChange={(e) => edit(() => setRoute(e.target.value))} maxLength={40} /></Field>
        <Field label={t("tgt.edit.sku")} htmlFor="rte-sku"><input id="rte-sku" className={inputClass} value={sku} onChange={(e) => edit(() => setSku(e.target.value))} maxLength={40} /></Field>
        <Field label={t("tgt.edit.month")} htmlFor="rte-month"><input id="rte-month" className={inputClass} value={month} onChange={(e) => edit(() => setMonth(e.target.value))} maxLength={7} /></Field>
        <Field label={t("tgt.edit.qty")} htmlFor="rte-qty"><input id="rte-qty" className={inputClass} inputMode="numeric" value={qty} onChange={(e) => edit(() => setQty(e.target.value))} maxLength={10} /></Field>
      </div>
      {checked ? <p role="status" className="text-sm text-slate-800" data-testid="rt-edit-checked">{t(checked === "new" ? "tgt.edit.ok_new" : "tgt.edit.ok_replace")}</p> : null}
      {checked ? <ReasonField id="rte-reason" value={reason} onChange={setReason} error={reasonError} /> : null}
      {banner ? <p role={banner.ok ? "status" : "alert"} className={banner.ok ? "text-sm text-green-800" : "text-sm text-red-800"} data-testid="rt-edit-banner">{banner.text}</p> : null}
      <div className="flex gap-3">
        <button type="button" onClick={check} disabled={busy} className="rounded border border-slate-300 px-3 py-1.5 text-sm" data-testid="rt-edit-check">{t("tgt.edit.check")}</button>
        <button type="button" onClick={save} disabled={busy || !checked} className="rounded bg-brand-700 px-3 py-1.5 text-sm text-white disabled:opacity-50" data-testid="rt-edit-save">{t("tgt.edit.save")}</button>
      </div>
    </div>
  );
}
