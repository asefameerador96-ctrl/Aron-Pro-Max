"use client";
// Preview of a campaign on a sample basket (lane promo-portal; simulateCampaign). The server runs the shared rules module (the same one the phone
// and the server re-check use) on integer milli-taka and base units, stores nothing and makes no memo. The page shows the answer as it is: this
// component never computes a price or a discount itself.
import { useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import { Banner } from "@/components/kit/banner";
import { Button } from "@/components/kit/button";
import type { Problem } from "@/contract/types";
import type { MessageKey } from "@/lib/i18n";
import { formatMtkExact } from "@/lib/admin/money";
import { simulationBody, type CampaignSimulation, type SimLineInput } from "@/lib/admin/campaigns";
import { Field, inputClass } from "./kit/field";
import { IdPicker } from "@/components/admin/kit/id-picker";

const TOTAL_ROWS = [
  ["sale_gross_mtk", "camp.sim.t.sale_gross"], ["free_goods_value_mtk", "camp.sim.t.free_goods"], ["cash_discount_mtk", "camp.sim.t.cash_discount"], ["offer_discount_mtk", "camp.sim.t.offer_discount"],
  ["gross_mtk", "camp.sim.t.gross"], ["round_adj_mtk", "camp.sim.t.round_adj"], ["net_mtk", "camp.sim.t.net"],
] as const;

export function CampaignSimulator({ campaignId }: { campaignId: number }) {
  const { t, problem, locale, number } = useI18n();
  const [source, setSource] = useState<"campaign" | "active">("campaign");
  const [priceType, setPriceType] = useState<"outlet" | "cc" | "distributor">("outlet");
  const [outletId, setOutletId] = useState("");
  const [routeId, setRouteId] = useState("");
  const [date, setDate] = useState("");
  const [lines, setLines] = useState<SimLineInput[]>([{ sku_id: "", qty: "" }]);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState<CampaignSimulation | null>(null);

  const setLine = (i: number, patch: Partial<SimLineInput>) => setLines((ls) => ls.map((l, k) => (k === i ? { ...l, ...patch } : l)));

  async function run(e: React.FormEvent) {
    e.preventDefault();
    setResult(null);
    const built = simulationBody({ priceType, outletId, routeId, date, campaignId, includeActive: source === "active", lines });
    if (!built.body) {
      setError(t(`camp.sim.err.${built.error}` as MessageKey));
      return;
    }
    setError(null);
    setBusy(true);
    try {
      const res = await fetch("/api/bff/admin/campaigns/simulate", { method: "POST", headers: { "Content-Type": "application/json" }, credentials: "same-origin", body: JSON.stringify(built.body) });
      const data = (await res.json().catch(() => ({}))) as Partial<CampaignSimulation> & Partial<Problem>;
      if (res.ok) setResult(data as CampaignSimulation);
      else setError(problem(data.code));
    } catch {
      setError(t("error.network"));
    } finally {
      setBusy(false);
    }
  }

  const money = (v: number) => formatMtkExact(locale, v);
  return (
    <section className="glass-card space-y-4 p-(--card-pad)" aria-labelledby="sim-h" data-testid="campaign-simulator">
      <div>
        <h2 id="sim-h" className="text-heading text-primary">{t("camp.sim.heading")}</h2>
        <p className="text-caption text-secondary">{t("camp.sim.intro")}</p>
      </div>
      <form onSubmit={run} noValidate className="space-y-3" data-testid="sim-form">
        {error ? <Banner tone="danger" role="alert" testId="sim-error">{error}</Banner> : null}
        <div className="grid gap-3 md:grid-cols-3">
          <Field label={t("camp.sim.source")} htmlFor="sim-source">
            <select id="sim-source" value={source} onChange={(ev) => setSource(ev.target.value as "campaign" | "active")} className={inputClass}>
              <option value="campaign">{t("camp.sim.source_campaign")}</option>
              <option value="active">{t("camp.sim.source_active")}</option>
            </select>
          </Field>
          <Field label={t("camp.sim.price_type")} htmlFor="sim-price">
            <select id="sim-price" value={priceType} onChange={(ev) => setPriceType(ev.target.value as "outlet" | "cc" | "distributor")} className={inputClass}>
              {(["outlet", "cc", "distributor"] as const).map((p) => <option key={p} value={p}>{t(`camp.sim.price.${p}` as MessageKey)}</option>)}
            </select>
          </Field>
          <Field label={t("camp.sim.date")} htmlFor="sim-date">
            <input id="sim-date" type="date" value={date} onChange={(ev) => setDate(ev.target.value)} className={inputClass} />
          </Field>
          <Field label={t("camp.sim.outlet")} htmlFor="sim-outlet">
            <IdPicker id="sim-outlet" kind="outlet" value={outletId} onChange={(v) => setOutletId(v)} className={inputClass} />
          </Field>
          <Field label={t("camp.sim.route")} htmlFor="sim-route">
            <IdPicker id="sim-route" kind="route" value={routeId} onChange={(v) => setRouteId(v)} className={inputClass} />
          </Field>
        </div>
        <ul className="space-y-3" data-testid="sim-lines">
          {lines.map((l, i) => (
            <li key={i} className="grid items-end gap-3 md:grid-cols-[1fr_1fr_auto]">
              <Field label={t("camp.sim.sku")} htmlFor={`sim-sku-${i}`}>
                <IdPicker id={`sim-sku-${i}`} kind="sku" value={l.sku_id} onChange={(v) => setLine(i, { sku_id: v })} className={inputClass} />
              </Field>
              <Field label={t("camp.sim.qty")} htmlFor={`sim-qty-${i}`}>
                <input id={`sim-qty-${i}`} inputMode="numeric" value={l.qty} onChange={(ev) => setLine(i, { qty: ev.target.value })} className={inputClass} />
              </Field>
              {lines.length > 1 ? <Button type="button" variant="text" onClick={() => setLines((ls) => ls.filter((_, k) => k !== i))} aria-label={t("camp.sim.remove_line", { n: i + 1 })}>×</Button> : <span />}
            </li>
          ))}
        </ul>
        <div className="flex flex-wrap gap-3">
          <Button type="button" variant="secondary" onClick={() => setLines((ls) => (ls.length < 50 ? [...ls, { sku_id: "", qty: "" }] : ls))} testId="sim-add-line">{t("camp.sim.add_line")}</Button>
          <Button type="submit" aria-disabled={busy || undefined} testId="sim-run">{busy ? t("camp.sim.running") : t("camp.sim.run")}</Button>
        </div>
      </form>

      {result ? (
        <div className="space-y-4" data-testid="sim-result" aria-live="polite">
          <h3 className="text-heading text-primary">{t("camp.sim.result")}</h3>
          <div>
            <h4 className="text-label text-secondary">{t("camp.sim.lines")}</h4>
            <ul className="space-y-1">
              {result.lines.map((l, i) => (
                <li key={i} className="[overflow-wrap:anywhere]">
                  {t("camp.sim.line_row", { sku: number(l.sku_id), qty: number(l.qty_base), price: money(l.unit_price_mtk), gross: money(l.gross_mtk) })}{l.free ? ` (${t("camp.sim.free_line")})` : ""}
                </li>
              ))}
            </ul>
          </div>
          <div>
            <h4 className="text-label text-secondary">{t("camp.sim.applied")}</h4>
            {result.applied.length === 0 ? <p className="text-body text-secondary" data-testid="sim-applied-none">{t("camp.sim.applied_none")}</p> : (
              <ul className="space-y-1" data-testid="sim-applied">
                {result.applied.map((a, i) => (
                  <li key={i} className="[overflow-wrap:anywhere]">{t("camp.sim.applied_row", { code: a.offer_code, value: money(a.value_mtk), line: a.line_index < 0 ? t("camp.sim.memo_level") : number(a.line_index + 1) })}</li>
                ))}
              </ul>
            )}
          </div>
          <dl className="grid gap-2 md:grid-cols-2" data-testid="sim-totals">
            {TOTAL_ROWS.map(([k, key]) => (
              <div key={k} className="min-w-0">
                <dt className="text-label text-secondary">{t(key)}</dt>
                <dd className={k === "net_mtk" ? "text-body-strong text-primary" : "text-body text-primary"} data-testid={`sim-${k}`}>{money(result.totals[k])}</dd>
              </div>
            ))}
          </dl>
          <div>
            <h4 className="text-label text-secondary">{t("camp.sim.considered")}</h4>
            <ul className="space-y-1">
              {result.offers_considered.map((o) => (
                <li key={o.offer_id} className="[overflow-wrap:anywhere]">{o.code} · {o.eligible ? t("camp.sim.eligible") : t("camp.sim.not_eligible")}</li>
              ))}
            </ul>
          </div>
          {result.warnings.length > 0 ? (
            <div>
              <h4 className="text-label text-secondary">{t("camp.sim.warnings")}</h4>
              <ul className="list-disc space-y-1 ps-5 text-body text-secondary">{result.warnings.map((w, i) => <li key={i} className="[overflow-wrap:anywhere]">{w}</li>)}</ul>
            </div>
          ) : null}
        </div>
      ) : null}
    </section>
  );
}
