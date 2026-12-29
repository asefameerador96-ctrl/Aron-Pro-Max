"use client";
// The price changes that wait for a second person (D-PRICE-APPROVAL-01): what is asked next to what is in force, and the decision for a super administrator.
import { useRouter } from "next/navigation";
import { useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import type { components } from "@/contract/openapi";
import { formatPriceMtk } from "@/lib/admin/price-money";
import { formatBusinessDate } from "@/lib/i18n";
import type { PriceType } from "@/lib/admin/price-types";
import { ReasonField, REASON_MIN_LENGTH } from "./kit/reason-field";
import { callMasterOp } from "./master-op-client";

export type PriceBatchItem = components["schemas"]["PriceBatchItem"];

export function PriceWaiting({ batches, canDecide, userId, typeLabels }: { batches: PriceBatchItem[]; canDecide: boolean; userId: number; typeLabels: Record<PriceType, string> }) {
  const { t, locale, number, dateTime, problem } = useI18n();
  const router = useRouter();
  const [note, setNote] = useState<Record<string, string>>({});
  const [error, setError] = useState<Record<string, string>>({});
  const [busy, setBusy] = useState(false);
  const [banner, setBanner] = useState<{ ok: boolean; text: string } | null>(null);

  async function decide(id: string, decision: "approve" | "reject") {
    const why = (note[id] ?? "").trim();
    if (Array.from(why).length < REASON_MIN_LENGTH) return setError({ [id]: t("admin.reason.too_short") });
    setError({});
    setBusy(true);
    const r = await callMasterOp("price.decide", { params: { batch_uuid: id }, body: { decision }, reason: why });
    setBusy(false);
    setBanner(r.ok ? { ok: true, text: t(decision === "approve" ? "prices.waiting.approved" : "prices.waiting.rejected") } : { ok: false, text: problem(r.problem.code) });
    if (r.ok) router.refresh();
  }
  const price = (mtk: number, per: number) => `${formatPriceMtk(locale, mtk)}${per > 1 ? ` ${t("prices.per_base", { n: number(per) })}` : ""}`;

  return (
    <section aria-labelledby="price-waiting-h" className="space-y-3" data-testid="price-waiting">
      <h2 id="price-waiting-h" className="text-lg font-semibold">{t("prices.waiting.title")}</h2>
      <p className="text-sm text-slate-600">{batches.length ? t("prices.waiting.note") : t("prices.waiting.none")}</p>
      {banner ? <p role={banner.ok ? "status" : "alert"} data-testid="price-waiting-banner" className={`rounded p-3 text-sm ${banner.ok ? "bg-green-50 text-green-800" : "bg-red-50 text-red-800"}`}>{banner.text}</p> : null}
      {batches.map((b) => (
        <article key={b.batch_uuid} data-testid="price-batch" className="space-y-3 rounded-lg border border-amber-300 bg-white p-4 shadow-sm">
          <p className="text-sm">
            <span className="font-semibold">{t("prices.waiting.from", { date: formatBusinessDate(locale, b.valid_from) })}</span> · {t("prices.max_change")} {number(b.max_change_pct)}% · {t("prices.waiting.submitted", { name: b.submitted_by_name ?? "—", when: b.submitted_at ? dateTime(b.submitted_at) : "—" })}
          </p>
          {b.change_reason ? <p className="text-sm text-slate-700">{b.change_reason}</p> : null}
          <div className="overflow-x-auto">
            <table className="min-w-full text-sm">
              <caption className="sr-only">{t("prices.waiting.title")}</caption>
              <thead className="bg-slate-50">
                <tr>
                  <th className="px-3 py-2 text-left font-semibold">{t("entity.field.code")}</th>
                  <th className="px-3 py-2 text-left font-semibold">{t("entity.field.name")}</th>
                  <th className="px-3 py-2 text-left font-semibold">{t("entity.field.price_type")}</th>
                  <th className="px-3 py-2 text-right font-semibold">{t("prices.waiting.current")}</th>
                  <th className="px-3 py-2 text-right font-semibold">{t("prices.waiting.asked")}</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-100">
                {b.prices.map((p) => (
                  <tr key={`${p.sku_id}:${p.price_type}`}>
                    <td className="px-3 py-2">{p.sku_code}</td>
                    <td className="px-3 py-2">{p.sku_name}</td>
                    <td className="px-3 py-2">{typeLabels[p.price_type as PriceType]}</td>
                    <td className="px-3 py-2 text-right">{p.current_amount_mtk == null ? "—" : price(p.current_amount_mtk, p.current_per_base_qty ?? 1)}</td>
                    <td className="px-3 py-2 text-right font-semibold">{price(p.amount_mtk, p.per_base_qty)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          {canDecide && b.submitted_by_user_id !== userId ? (
            <>
              <ReasonField id={`price-note-${b.batch_uuid}`} value={note[b.batch_uuid] ?? ""} onChange={(v) => setNote({ ...note, [b.batch_uuid]: v })} error={error[b.batch_uuid]} />
              <div className="flex flex-wrap gap-3">
                <button type="button" disabled={busy} onClick={() => decide(b.batch_uuid, "approve")} data-testid="price-approve" className="min-h-11 rounded bg-brand-600 px-4 py-2 text-sm font-semibold text-white hover:bg-brand-700 disabled:opacity-50">{t("prices.waiting.approve")}</button>
                <button type="button" disabled={busy} onClick={() => decide(b.batch_uuid, "reject")} data-testid="price-reject" className="min-h-11 rounded border border-red-600 px-4 py-2 text-sm font-semibold text-red-700 hover:bg-red-50 disabled:opacity-50">{t("prices.waiting.reject")}</button>
              </div>
            </>
          ) : null}
        </article>
      ))}
    </section>
  );
}
