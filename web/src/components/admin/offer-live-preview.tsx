"use client";
// "What would this memo get": the live preview of a SAVED ladder (lane promo-engine-2 PART 3). Every number shown is the server's own answer
// (simulateCampaign with `offer_ids`, which prices a saved draft too, D-PROMO2-10); nothing is stored. The answer does not say how far the next step is nor what
// a prize could have been, so those two lines are worked out here from the saved rule (`nextStep`, `prizeShares`).
import { useEffect, useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import type { Schemas } from "@/contract/types";
import { formatBusinessDate } from "@/lib/i18n";
import { formatMtkExact } from "@/lib/admin/money";
import { newRequestUuid } from "@/lib/admin/offers";
import { nextStep, prizeShares, tierIndexFor, type LadderRule } from "@/lib/admin/offer-scheme";
import { digitsOnly, takaToMtk } from "@/lib/admin/taka";
import { Field, inputClass } from "./kit/field";

type Simulation = Schemas["CampaignSimulation"];
interface Option { value: string; label: string }

export function OfferLivePreview({ offerId, groupCode, rule, skus, gifts, defaultSku, defaultRoute, date }: { offerId: number; groupCode: string; rule: LadderRule; skus: Option[]; gifts: Option[]; defaultSku: string; defaultRoute: string; /** the day the memo is judged on: today, or the offer's first or last day when today is outside it */ date: string }) {
  const { t, problem, number, locale } = useI18n();
  const mtkText = (m: number) => formatMtkExact(locale, m);
  const [sku, setSku] = useState(defaultSku);
  const [qty, setQty] = useState("");
  const [route, setRoute] = useState(defaultRoute);
  const [priorQty, setPriorQty] = useState("");
  const [priorCash, setPriorCash] = useState("");
  const [memo, setMemo] = useState(() => newRequestUuid());
  const [answer, setState] = useState<{ status: "idle" | "loading" | "error" | "done"; data?: Simulation; error?: string }>({ status: "idle" });
  const hasPrize = rule.tiers.some((x) => x.benefits.some((b) => b.kind === "prize"));
  const q = Number(digitsOnly(qty) || 0);
  const prior = rule.basis === "day" ? Number(digitsOnly(priorQty) || 0) : 0;
  const routeId = Number(digitsOnly(route) || 0);
  const capPrior = rule.cap ? takaToMtk(priorCash || "0") ?? 0 : 0;

  const ready = q >= 1 && q <= 100_000_000 && routeId >= 1 && sku !== "";
  const state = ready ? answer : { status: "idle" as const, data: undefined, error: undefined }; // nothing entered: no answer is shown, whatever was asked before

  useEffect(() => {
    if (!ready) return;
    const ctl = new AbortController();
    const timer = setTimeout(async () => {
      setState((s) => ({ ...s, status: "loading" }));
      try {
        const body = {
          date, price_type: "outlet", route_id: routeId, lines: [{ sku_id: Number(sku), qty_base: q }], offer_ids: [offerId], memo_uuid: memo,
          ...(prior > 0 ? { day_prior: [{ offer_id: offerId, qty_base: prior }] } : {}), ...(capPrior > 0 ? { cap_prior: [{ group_code: groupCode, value_mtk: capPrior }] } : {}),
        };
        const res = await fetch("/api/bff/admin/campaigns/simulate", { method: "POST", headers: { "Content-Type": "application/json" }, credentials: "same-origin", body: JSON.stringify(body), signal: ctl.signal });
        const data = (await res.json().catch(() => ({}))) as Simulation & { code?: string };
        setState(res.ok ? { status: "done", data } : { status: "error", error: problem(data.code) });
      } catch (e) {
        if (!(e instanceof DOMException && e.name === "AbortError")) setState({ status: "error", error: t("error.network") });
      }
    }, 400);
    return () => { clearTimeout(timer); ctl.abort(); };
    // eslint-disable-next-line react-hooks/exhaustive-deps -- the translators are stable per locale; the request depends only on what was entered
  }, [ready, sku, q, routeId, prior, capPrior, memo, offerId, groupCode, date]);

  const applied = state.data?.applied.filter((a) => a.offer_id === offerId) ?? [];
  const measured = q + prior;
  const reached = q >= 1 ? tierIndexFor(rule, measured) : -1;
  const next = q >= 1 ? nextStep(rule, measured) : null;
  const shares = reached >= 0 ? prizeShares(rule.tiers[reached]!) : [];
  const giftName = (id: number) => gifts.find((o) => o.value === String(id))?.label ?? t("lad.gift_no", { id });
  const skuName = (id: number) => skus.find((o) => o.value === String(id))?.label ?? `#${id}`;
  const prizeText = (p: (typeof shares)[number]["entry"]) => (p.amount_mtk != null ? t("lad.prev.cash", { amount: mtkText(p.amount_mtk) }) : p.sku_id != null ? t("lad.prev.free", { name: skuName(p.sku_id), qty: number(p.qty ?? 0) }) : t("lad.prev.gift", { id: giftName(p.gift_id ?? 0), qty: number(p.qty ?? 0) }));

  return (
    <div className="space-y-3" data-testid="ladder-preview">
      <p className="text-caption text-secondary">{t("lad.prev.intro")} <span data-testid="prev-date">{t("lad.prev.date", { date: formatBusinessDate(locale, date) })}</span></p>
      <div className="flex flex-wrap items-end gap-3">
        <Field label={t("lad.prev.sku")} htmlFor="prev-sku">
          <select id="prev-sku" data-testid="prev-sku" className={`${inputClass} !w-64`} value={sku} onChange={(e) => setSku(e.target.value)}>
            {skus.map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
          </select>
        </Field>
        <Field label={t("lad.prev.qty")} htmlFor="prev-qty">
          <input id="prev-qty" data-testid="prev-qty" className={`${inputClass} !w-32`} inputMode="numeric" value={qty} onChange={(e) => setQty(e.target.value)} />
        </Field>
        <Field label={t("lad.prev.route")} htmlFor="prev-route">
          <input id="prev-route" data-testid="prev-route" className={`${inputClass} !w-28`} inputMode="numeric" value={route} onChange={(e) => setRoute(e.target.value)} />
        </Field>
        {rule.basis === "day" ? (
          <Field label={t("lad.prev.prior_qty")} htmlFor="prev-prior-qty">
            <input id="prev-prior-qty" data-testid="prev-prior-qty" className={`${inputClass} !w-32`} inputMode="numeric" value={priorQty} onChange={(e) => setPriorQty(e.target.value)} />
          </Field>
        ) : null}
        {rule.cap ? (
          <Field label={t("lad.prev.prior_cash")} htmlFor="prev-prior-cash">
            <input id="prev-prior-cash" data-testid="prev-prior-cash" className={`${inputClass} !w-32`} inputMode="decimal" value={priorCash} onChange={(e) => setPriorCash(e.target.value)} />
          </Field>
        ) : null}
        {hasPrize ? <button type="button" className="min-h-11 text-body-strong text-accent hover:underline" data-testid="prev-redraw" onClick={() => setMemo(newRequestUuid())}>{t("lad.prev.redraw")}</button> : null}
      </div>
      <div aria-live="polite" className="space-y-2">
        {state.status === "idle" ? <p className="text-body text-secondary" data-testid="prev-idle">{t("lad.prev.idle")}</p> : null}
        {state.status === "error" ? <p role="alert" className="text-body text-red-700" data-testid="prev-error">{state.error}</p> : null}
        {state.data && state.status !== "idle" && state.status !== "error" ? (
          <div className={state.status === "loading" ? "opacity-60" : ""} data-testid="prev-result" data-state={state.status}>
            {/* what the shop pays less, in cash: the value of free goods is not cash and stands on its own line */}
            <p className="text-body-strong text-primary" data-testid="prev-cash">{t("lad.prev.cash_total", { amount: mtkText(state.data.totals.sale_gross_mtk - state.data.totals.net_mtk) })}</p>
            <p className="text-body text-secondary" data-testid="prev-net">{t("lad.prev.net", { gross: mtkText(state.data.totals.sale_gross_mtk), net: mtkText(state.data.totals.net_mtk) })}</p>
            {applied.length === 0 ? <p className="text-body text-secondary" data-testid="prev-none">{t("lad.prev.none")}</p> : (
              <ul className="list-disc space-y-1 ps-5 text-body text-primary" data-testid="prev-rows">
                {applied.map((a, i) => (
                  <li key={i}>
                    {t("lad.step_n", { n: a.tier_no ?? 0 })}: {a.kind === "offer" ? t("lad.prev.cash", { amount: mtkText(a.value_mtk) }) : a.gift_id != null ? t("lad.prev.gift", { id: giftName(a.gift_id), qty: number(a.qty_base) }) : t("lad.prev.free", { name: skuName(a.sku_id), qty: number(a.qty_base) })}
                    {a.prize_no != null ? ` · ${t("lad.prev.prize_no", { n: a.prize_no })}` : ""}
                  </li>
                ))}
              </ul>
            )}
          </div>
        ) : null}
        {q >= 1 && next ? <p className="text-body text-secondary" data-testid="prev-next">{t("lad.prev.next", { more: number(next.moreQtyBase), n: next.tierNo })}</p> : null}
        {q >= 1 && shares.length > 0 ? (
          <div data-testid="prev-prizes">
            <p className="text-label text-secondary">{t("lad.prev.prizes")}</p>
            <ul className="list-disc ps-5 text-body text-primary">
              {shares.map((s) => <li key={s.prizeNo}>{t("lad.prev.prize_no", { n: s.prizeNo })}: {prizeText(s.entry)} · {t("lad.p.share", { pct: number(s.shareBp / 100) })}</li>)}
            </ul>
          </div>
        ) : null}
      </div>
    </div>
  );
}
