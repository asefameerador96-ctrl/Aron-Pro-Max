"use client";
// Create-draft and edit-draft form of a discount programme (portal-discount-web, D-DISC-WEB-01). OfferWrite / OfferPatch on the wire:
// money integer milli-taka, quantities base units; the form enters and shows them in the SKU's field unit (packets, boxes, dozens)
// with the base figure alongside. One request_uuid per submission, kept for a retry of the same body.
import { useMemo, useRef, useState } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useI18n } from "@/components/i18n-provider";
import { Banner } from "@/components/kit/banner";
import { Button } from "@/components/kit/button";
import type { Problem } from "@/contract/types";
import type { MessageKey } from "@/lib/i18n";
import { LEVELS, OFFER_TYPES, PRODUCT_LEVELS, SCOPE_NODE_TYPES, STACKING, deriveUnits, diffPatch, effFactor, nextAttempt, reunit, serverErrorKey, serverField, validateForm, type FieldError, type OfferForm, type RuleSnapshot, type SkuUnit } from "@/lib/admin/offers";
import { baseWord, qtyText, unitWord } from "@/lib/admin/offers-view";
import { audienceErrorKey, choiceLabel, type AudienceChoice } from "@/lib/admin/audiences";
import { Field, inputClass } from "./kit/field";
import { ReasonField } from "./kit/reason-field";

export interface Option { value: string; label: string }
export interface SkuOption { id: number; label: string; unit: SkuUnit }
type NodeType = (typeof SCOPE_NODE_TYPES)[number];

const POINTER_FIELD: Record<string, string> = { level: "level", min_memo_value_mtk: "memoMin", code: "code", group_code: "group_code", title_en: "title_en", title_bn: "title_bn", valid_from: "valid_from", valid_to: "valid_to", discount_bp: "percent", discount_mtk_per_unit: "perUnit", threshold_qty_base: "threshold", reward_sku_id: "rewardSku", reward_qty_base: "rewardQty", change_reason: "reason", qualifying: "qualifying", scope: "scope", tiers: "tiers", combo: "combo", per_set: "perSet", max_sets: "maxSets" };

/** The audience scope codes of the server (contract 1.57.0): they name a scope node but belong to the audience picker. */
const AUDIENCE_SCOPE_CODES: readonly string[] = ["audience_not_ready", "one_audience_only"];

export function OfferFormView({ mode, offerId, version, initial, original, skus, productNodes, nodes, audiences = [], audiencesFailed = false, backHref }: { mode: "create" | "edit"; offerId?: number; version?: number; initial: OfferForm; original?: RuleSnapshot; skus: SkuOption[]; productNodes: Record<"category" | "brand" | "variant", Option[]>; nodes: Record<NodeType, Option[]>; /** Outlet audiences the programme may name (contract 1.57.0): versions whose membership is ready, plus the one it already names. */ audiences?: AudienceChoice[]; audiencesFailed?: boolean; backHref: string }) {
  const { t, problem, locale } = useI18n();
  const router = useRouter();
  const [f, setF] = useState<OfferForm>(initial);
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [banner, setBanner] = useState<{ tone: "danger" | "success"; text: string } | null>(null);
  const [busy, setBusy] = useState(false);
  const attempt = useRef<{ key: string; uuid: string } | null>(null);
  const [pLevel, setPLevel] = useState<(typeof PRODUCT_LEVELS)[number]>("sku");
  const [pItem, setPItem] = useState("");
  const [nType, setNType] = useState<NodeType>("wing");
  const [nItem, setNItem] = useState("");
  const set = <K extends keyof OfferForm>(k: K, v: OfferForm[K]) => setF((s) => ({ ...s, [k]: v }));
  // A change of products or reward SKU can change the unit context: typed amounts keep their BASE value (never silently re-read).
  const setUnitInput = (patch: Partial<Pick<OfferForm, "qualifying" | "rewardSku">>) => setF((s) => reunit({ ...s, ...patch }, s, deriveUnits(s, unitOf), deriveUnits({ ...s, ...patch }, unitOf)));

  const skuById = useMemo(() => new Map(skus.map((s) => [s.id, s])), [skus]);
  const unitOf = (id: number): SkuUnit | undefined => skuById.get(id)?.unit;
  const units = useMemo(() => deriveUnits(f, (id) => skuById.get(id)?.unit), [f, skuById]);
  const qualUnits = units.qualifying;
  const rewardUnits = units.reward;
  const mixed = f.qualifying.length > 0 && qualUnits === null;

  const optionsOf = (level: (typeof PRODUCT_LEVELS)[number]): Option[] => (level === "sku" ? skus.map((s) => ({ value: String(s.id), label: s.label })) : productNodes[level]);
  const labelOfProduct = (level: string, id: number): string => optionsOf(level as (typeof PRODUCT_LEVELS)[number]).find((o) => o.value === String(id))?.label ?? `#${id}`;
  const labelOfNode = (type: string, id: number): string => nodes[type as NodeType]?.find((o) => o.value === String(id))?.label ?? `#${id}`;

  const fieldError = (name: string): string | null => errors[name] ?? null;

  async function submit(e: React.FormEvent) {
    e.preventDefault();
    setBanner(null);
    const { errors: errs, body } = validateForm(f, units, mode);
    const map: Record<string, string> = {};
    for (const x of errs as FieldError[]) map[x.field] = t(`disc.err.${x.code}` as MessageKey);
    setErrors(map);
    if (!body || Object.keys(map).length > 0) return;
    const key = `${mode}:${offerId ?? ""}:${JSON.stringify(body)}`;
    let patchBody: ReturnType<typeof diffPatch> = null;
    attempt.current = nextAttempt(attempt.current, key);
    const uuid = attempt.current.uuid;
    if (mode === "edit") {
      patchBody = original ? diffPatch(original, body, uuid) : null;
      if (!patchBody) {
        setBanner({ tone: "danger", text: t("disc.err.no_change") });
        return;
      }
    }
    setBusy(true);
    try {
      const url = mode === "create" ? "/api/bff/admin/offers" : `/api/bff/admin/offers/${offerId}`;
      const payload = mode === "create" ? { ...body, request_uuid: uuid } : { ...patchBody, version };
      const res = await fetch(url, { method: mode === "create" ? "POST" : "PATCH", headers: { "Content-Type": "application/json" }, credentials: "same-origin", body: JSON.stringify(payload) });
      const data = (await res.json().catch(() => ({}))) as { id?: number; version_no?: number } & Partial<Problem>;
      if (res.ok) {
        attempt.current = null;
        router.push(`/admin/discounts/${mode === "create" ? data.id : offerId}?saved=${mode}`);
        router.refresh();
        return;
      }
      const serverErrors: Record<string, string> = {};
      for (const pe of (data.errors ?? []) as { pointer: string; code?: string }[]) {
        const field = POINTER_FIELD[serverField(pe.pointer)];
        if (AUDIENCE_SCOPE_CODES.includes(pe.code ?? "")) serverErrors.audience = t(audienceErrorKey(pe.code));
        else if (field) serverErrors[field] = t(serverErrorKey(pe.code));
      }
      setErrors(serverErrors);
      setBanner({ tone: "danger", text: res.status === 409 && mode === "edit" ? t("disc.draft_only") : problem(data.code) });
    } catch {
      setBanner({ tone: "danger", text: t("error.network") });
    } finally {
      setBusy(false);
    }
  }

  const sel = (id: string, value: string, onChange: (v: string) => void, options: readonly Option[], placeholder = true) => (
    <select id={id} value={value} onChange={(ev) => onChange(ev.target.value)} className={inputClass}>
      {placeholder ? <option value="">{t("disc.form.pick")}</option> : null}
      {options.map((o) => (
        <option key={o.value} value={o.value}>
          {o.label}
        </option>
      ))}
    </select>
  );

  const addProduct = () => {
    const id = Number(pItem);
    if (!id || f.qualifying.some((q) => q.product_level === pLevel && q.product_id === id)) return;
    setUnitInput({ qualifying: [...f.qualifying, { product_level: pLevel, product_id: id }] });
    setPItem("");
  };
  const addNode = () => {
    const id = Number(nItem);
    if (!id || f.scope.some((s) => s.node_type === nType && s.node_id === id)) return;
    set("scope", [...f.scope, { node_type: nType, node_id: id }]);
    setNItem("");
  };

  const perUnitLabel = qualUnits ? t("disc.form.per_unit", { unit: unitWord(locale, qualUnits) }) : t("disc.form.per_unit_base");
  const thresholdFactor = effFactor(qualUnits, f.inBase.threshold);
  const rewardFactor = effFactor(rewardUnits, f.inBase.reward);
  const thresholdUnit = qualUnits && f.inBase.threshold ? baseWord(locale, qualUnits) : unitWord(locale, qualUnits);
  const rewardUnit = rewardUnits && f.inBase.reward ? baseWord(locale, rewardUnits) : unitWord(locale, rewardUnits);
  // The base figure (and, for a base entry, the packs and remainder) beside the typed quantity.
  const baseHint = (text: string, factor: number, ctx: typeof qualUnits): string | undefined => (ctx && /^\d+$/.test(text.trim()) ? qtyText(locale, Number(text) * factor, ctx) : undefined);
  const memo = f.level === "memo";
  // Combo (contract 1.38.0): a whole-memo offer whose condition is a list of items bought together (no threshold, no qualifying products)
  const comboOn = memo && f.comboMode;
  const tiered = f.tiers.length > 0 && !memo;
  const setCombo = (i: number, patch: Partial<OfferForm["combo"][number]>) => set("combo", f.combo.map((row, k) => (k === i ? { ...row, ...patch } : row)));
  const toggleCombo = (on: boolean) => setF((s) => (on
    ? { ...s, comboMode: true, qualifying: [], threshold: "", memoMin: "", crossSku: false, inBase: { ...s.inBase, threshold: false }, combo: s.combo.length > 0 ? s.combo : [{ sku: "", qty: "" }, { sku: "", qty: "" }] }
    : { ...s, comboMode: false, combo: [], perSet: false, maxSets: "" }));
  const comboUnit = (sku: string, inBase?: boolean): string => {
    const u = sku ? unitOf(Number(sku)) : undefined;
    const ctx = u ? deriveUnits({ qualifying: [], rewardSku: "", combo: [{ sku, qty: "" }] }, unitOf).combo?.[0] ?? null : null;
    return ctx && !inBase ? unitWord(locale, ctx) : baseWord(locale, ctx);
  };
  // quantity tiers (contract 1.32.0): where each tier starts, in the qualifying unit (or base units when one start is not a whole number of packs)
  const tierUnit = qualUnits && !f.inBase.tiers ? unitWord(locale, qualUnits) : baseWord(locale, qualUnits);
  const tierBenefitLabel = f.offer_type === "pct_discount" ? t("disc.form.tier_benefit_pct") : f.offer_type === "amount_per_unit" ? t("disc.form.tier_benefit_amount", { unit: unitWord(locale, qualUnits) }) : t("disc.form.tier_benefit_free", { unit: rewardUnit });
  const setTier = (i: number, patch: Partial<OfferForm["tiers"][number]>) => set("tiers", f.tiers.map((row, k) => (k === i ? { ...row, ...patch } : row)));
  const thresholdBase = baseHint(f.threshold, thresholdFactor, qualUnits);
  const rewardBase = baseHint(f.rewardQty, rewardFactor, rewardUnits);

  return (
    <form onSubmit={submit} noValidate className="space-y-5" data-testid="offer-form" aria-busy={busy}>
      {banner ? <Banner tone={banner.tone} role="alert" testId="offer-form-banner">{banner.text}</Banner> : null}
      <section className="glass-card space-y-4 p-(--card-pad)">
        <div className="grid gap-4 md:grid-cols-2">
          <Field label={t("disc.form.code")} htmlFor="of-code" required hint={t("disc.form.code_hint")} error={fieldError("code")}>
            <input id="of-code" value={f.code} onChange={(ev) => set("code", ev.target.value)} disabled={mode === "edit"} maxLength={40} className={inputClass} autoComplete="off" />
          </Field>
          <Field label={t("disc.form.group")} htmlFor="of-group" hint={t("disc.form.group_hint")} error={fieldError("group_code")}>
            <input id="of-group" value={f.group_code} onChange={(ev) => set("group_code", ev.target.value)} disabled={mode === "edit"} maxLength={40} className={inputClass} autoComplete="off" />
          </Field>
          <Field label={t("disc.form.title_en")} htmlFor="of-title-en" required error={fieldError("title_en")}>
            <input id="of-title-en" value={f.title_en} onChange={(ev) => set("title_en", ev.target.value)} maxLength={200} className={inputClass} />
          </Field>
          <Field label={t("disc.form.title_bn")} htmlFor="of-title-bn" error={fieldError("title_bn")}>
            <input id="of-title-bn" value={f.title_bn} onChange={(ev) => set("title_bn", ev.target.value)} maxLength={200} className={inputClass} lang="bn" />
          </Field>
          <Field label={t("disc.form.type")} htmlFor="of-type">
            {sel("of-type", f.offer_type, (v) => set("offer_type", v as OfferForm["offer_type"]), OFFER_TYPES.map((x) => ({ value: x, label: t(`disc.type.${x}` as MessageKey) })), false)}
          </Field>
          <Field label={t("disc.form.level")} htmlFor="of-level" error={fieldError("level")}>
            {sel("of-level", f.level, (v) => setF((s) => (v === "memo" ? { ...s, level: "memo" } : { ...s, level: v as OfferForm["level"], comboMode: false, combo: [], perSet: false, maxSets: "" })), LEVELS.map((x) => ({ value: x, label: t(`disc.level.${x}` as MessageKey) })), false)}
          </Field>
          <Field label={t("disc.form.stacking")} htmlFor="of-stacking">
            {sel("of-stacking", f.stacking, (v) => set("stacking", v as OfferForm["stacking"]), STACKING.map((x) => ({ value: x, label: t(`disc.stacking.${x}` as MessageKey) })), false)}
          </Field>
          <span aria-hidden="true" className="hidden md:block" />
          <Field label={t("disc.form.valid_from")} htmlFor="of-from" required error={fieldError("valid_from")}>
            <input id="of-from" type="date" value={f.valid_from} onChange={(ev) => set("valid_from", ev.target.value)} className={inputClass} />
          </Field>
          <Field label={t("disc.form.valid_to")} htmlFor="of-to" required error={fieldError("valid_to")}>
            <input id="of-to" type="date" value={f.valid_to} onChange={(ev) => set("valid_to", ev.target.value)} className={inputClass} />
          </Field>
        </div>
      </section>

      {comboOn ? null : <section className="glass-card space-y-4 p-(--card-pad)" aria-labelledby="of-products-h">
        <div>
          <h2 id="of-products-h" className="text-heading text-primary">{t("disc.form.products")}</h2>
          <p className="text-caption text-secondary">{t("disc.form.products_hint")}</p>
        </div>
        {f.qualifying.length === 0 ? <Banner tone="warning" role="note" testId="of-products-all">{t("disc.products.all_warning")}</Banner> : (
          <ul className="space-y-1" data-testid="of-products">
            {f.qualifying.map((q) => (
              <li key={`${q.product_level}:${q.product_id}`} className="flex items-center justify-between gap-2 [overflow-wrap:anywhere]">
                <span>{t(`disc.plevel.${q.product_level}` as MessageKey)} · {labelOfProduct(q.product_level, q.product_id)}</span>
                <Button type="button" variant="text" onClick={() => setUnitInput({ qualifying: f.qualifying.filter((x) => x !== q) })} aria-label={t("disc.form.remove", { name: labelOfProduct(q.product_level, q.product_id) })}>×</Button>
              </li>
            ))}
          </ul>
        )}
        {errors.qualifying ? <p role="alert" data-testid="error-qualifying" className="text-xs font-medium text-red-700">{errors.qualifying}</p> : null}
        <div className="grid items-end gap-3 md:grid-cols-[12rem_1fr_auto]">
          <Field label={t("disc.form.level_label")} htmlFor="of-plevel">{sel("of-plevel", pLevel, (v) => { setPLevel(v as typeof pLevel); setPItem(""); }, PRODUCT_LEVELS.map((x) => ({ value: x, label: t(`disc.plevel.${x}` as MessageKey) })), false)}</Field>
          <Field label={t("disc.plevel." + pLevel as MessageKey)} htmlFor="of-pitem">{sel("of-pitem", pItem, setPItem, optionsOf(pLevel))}</Field>
          <Button type="button" variant="secondary" onClick={addProduct} testId="of-add-product">{t("disc.form.add")}</Button>
        </div>
        {mixed ? <p role="note" className="text-caption text-secondary" data-testid="of-unit-note">{t("disc.unit_note.mixed")}</p> : null}
      </section>}

      <section className="glass-card space-y-4 p-(--card-pad)" aria-labelledby="of-rule-h">
        <h2 id="of-rule-h" className="text-heading text-primary">{t(`disc.type.${f.offer_type}` as MessageKey)}</h2>
        {memo ? (
          <label htmlFor="of-combo-on" className="flex items-start gap-2 text-body" data-testid="of-combo-row">
            <input id="of-combo-on" type="checkbox" checked={f.comboMode} onChange={(ev) => toggleCombo(ev.target.checked)} />
            <span>{t("disc.form.combo_on")}<span className="block text-caption text-secondary">{t("disc.form.combo_hint")}</span></span>
          </label>
        ) : null}
        {comboOn ? (
          <div className="space-y-3" data-testid="of-combo">
            <h3 className="text-label text-secondary">{t("disc.form.combo_items")}</h3>
            {errors.combo ? <p role="alert" data-testid="error-combo" className="text-xs font-medium text-red-700">{errors.combo}</p> : null}
            <ol className="space-y-3">
              {f.combo.map((row, i) => (
                <li key={i} className="grid items-end gap-3 md:grid-cols-[1fr_1fr_auto]" data-testid={`of-combo-${i}`}>
                  <Field label={`${t("disc.form.combo_item_n", { n: i + 1 })} · ${t("disc.form.combo_sku")}`} htmlFor={`of-combo-sku-${i}`} required error={fieldError(`combo.${i}.sku`)}>
                    {sel(`of-combo-sku-${i}`, row.sku, (v) => setCombo(i, { sku: v, inBase: false }), skus.map((x) => ({ value: String(x.id), label: x.label })))}
                  </Field>
                  <Field label={t("disc.form.combo_qty", { unit: comboUnit(row.sku, row.inBase) })} htmlFor={`of-combo-qty-${i}`} required error={fieldError(`combo.${i}.qty`)}>
                    <input id={`of-combo-qty-${i}`} inputMode="numeric" value={row.qty} onChange={(ev) => setCombo(i, { qty: ev.target.value })} className={inputClass} />
                  </Field>
                  <Button type="button" variant="text" onClick={() => set("combo", f.combo.filter((_, k) => k !== i))} aria-label={t("disc.form.combo_remove", { n: i + 1 })}>×</Button>
                </li>
              ))}
            </ol>
            {f.combo.length < 10 ? <Button type="button" variant="secondary" onClick={() => set("combo", [...f.combo, { sku: "", qty: "" }])} testId="of-add-combo">{t("disc.form.combo_add")}</Button> : null}
            <label htmlFor="of-per-set" className="flex items-start gap-2 text-body" data-testid="of-per-set-row">
              <input id="of-per-set" type="checkbox" checked={f.perSet} onChange={(ev) => setF((s) => ({ ...s, perSet: ev.target.checked, maxSets: ev.target.checked ? s.maxSets : "" }))} />
              <span>{t("disc.form.combo_per_set")}</span>
            </label>
            {f.perSet ? (
              <Field label={t("disc.form.combo_max_sets")} htmlFor="of-max-sets" required error={fieldError("maxSets")}>
                <input id="of-max-sets" inputMode="numeric" value={f.maxSets} onChange={(ev) => set("maxSets", ev.target.value)} className={inputClass} />
              </Field>
            ) : null}
          </div>
        ) : null}
        {f.offer_type === "pct_discount" && !tiered ? (
          <Field label={t("disc.form.percent")} htmlFor="of-percent" required hint={t("disc.form.percent_hint")} error={fieldError("percent")}>
            <input id="of-percent" inputMode="decimal" value={f.percent} onChange={(ev) => set("percent", ev.target.value)} className={inputClass} />
          </Field>
        ) : null}
        {f.offer_type === "amount_per_unit" && !tiered ? (
          <Field label={comboOn ? t("disc.form.combo_amount") : memo ? t("disc.form.memo_amount") : perUnitLabel} htmlFor="of-per-unit" required hint={memo ? undefined : t("disc.form.per_unit_hint")} error={fieldError("perUnit")}>
            <input id="of-per-unit" inputMode="decimal" value={f.perUnit} onChange={(ev) => set("perUnit", ev.target.value)} className={inputClass} />
          </Field>
        ) : null}
        {memo && !comboOn && f.offer_type !== "free_qty" ? (
          <div className="grid gap-4 md:grid-cols-2" data-testid="of-memo-thresholds">
            <p className="text-caption text-secondary md:col-span-2">{t("disc.form.memo_hint")}</p>
            <Field label={t("disc.form.memo_qty", { unit: thresholdUnit })} htmlFor="of-threshold" hint={thresholdBase ?? undefined} error={fieldError("threshold")}>
              <input id="of-threshold" inputMode="numeric" value={f.threshold} onChange={(ev) => set("threshold", ev.target.value)} className={inputClass} />
            </Field>
            <Field label={t("disc.form.memo_value")} htmlFor="of-memo-min" error={fieldError("memoMin")}>
              <input id="of-memo-min" inputMode="decimal" value={f.memoMin} onChange={(ev) => set("memoMin", ev.target.value)} className={inputClass} />
            </Field>
          </div>
        ) : null}
        {f.offer_type === "free_qty" ? (
          <div className="grid gap-4 md:grid-cols-2">
            {comboOn ? null : (
              <Field label={tiered ? t("disc.form.threshold_block", { unit: thresholdUnit }) : t("disc.form.threshold", { unit: thresholdUnit })} htmlFor="of-threshold" required hint={thresholdBase ?? undefined} error={fieldError("threshold")}>
                <input id="of-threshold" inputMode="numeric" value={f.threshold} onChange={(ev) => set("threshold", ev.target.value)} className={inputClass} />
              </Field>
            )}
            <span aria-hidden="true" className="hidden md:block" />
            <Field label={t("disc.form.reward_sku")} htmlFor="of-reward-sku" required error={fieldError("rewardSku")}>
              {sel("of-reward-sku", f.rewardSku, (v) => setUnitInput({ rewardSku: v }), skus.map((s) => ({ value: String(s.id), label: s.label })))}
            </Field>
            {comboOn ? null : (
              <label htmlFor="of-cross-sku" className="flex items-start gap-2 text-body md:col-span-2" data-testid="of-cross-sku-row">
                <input id="of-cross-sku" type="checkbox" checked={f.crossSku} onChange={(ev) => set("crossSku", ev.target.checked)} />
                <span>{t("disc.form.cross_sku")}<span className="block text-caption text-secondary">{t("disc.form.cross_sku_hint")}</span></span>
              </label>
            )}
            {tiered ? null : (
              <Field label={t("disc.form.reward_qty", { unit: rewardUnit })} htmlFor="of-reward-qty" required hint={rewardBase ?? undefined} error={fieldError("rewardQty")}>
                <input id="of-reward-qty" inputMode="numeric" value={f.rewardQty} onChange={(ev) => set("rewardQty", ev.target.value)} className={inputClass} />
              </Field>
            )}
          </div>
        ) : null}
        {f.offer_type !== "drp_slide" && !memo ? (
          <div className="space-y-3 border-t border-black/10 pt-4" data-testid="of-tiers">
            <label htmlFor="of-tiers-on" className="flex items-center gap-2 text-body">
              <input id="of-tiers-on" type="checkbox" checked={tiered} onChange={(ev) => set("tiers", ev.target.checked ? [{ from: "", benefit: "" }] : [])} />
              <span>{t("disc.form.tiers_use")}</span>
            </label>
            {tiered ? (
              <>
                <p className="text-caption text-secondary">{t("disc.form.tiers_hint")}</p>
                {errors.tiers ? <p role="alert" data-testid="error-tiers" className="text-xs font-medium text-red-700">{errors.tiers}</p> : null}
                <ol className="space-y-3">
                  {f.tiers.map((row, i) => {
                    const next = f.tiers[i + 1];
                    return (
                      <li key={i} className="grid items-end gap-3 md:grid-cols-[1fr_1fr_auto]" data-testid={`of-tier-${i}`}>
                        <Field label={`${t("disc.form.tier_n", { n: i + 1 })} · ${t("disc.form.tier_from", { unit: tierUnit })}`} htmlFor={`of-tier-from-${i}`} required hint={next ? t("disc.form.tier_ends", { to: `${next.from || "?"} ${tierUnit}` }) : t("disc.form.tier_open")} error={fieldError(`tiers.${i}.from`)}>
                          <input id={`of-tier-from-${i}`} inputMode="numeric" value={row.from} onChange={(ev) => setTier(i, { from: ev.target.value })} className={inputClass} />
                        </Field>
                        <Field label={tierBenefitLabel} htmlFor={`of-tier-benefit-${i}`} required error={fieldError(`tiers.${i}.benefit`)}>
                          <input id={`of-tier-benefit-${i}`} inputMode="decimal" value={row.benefit} onChange={(ev) => setTier(i, { benefit: ev.target.value })} className={inputClass} />
                        </Field>
                        <Button type="button" variant="text" onClick={() => set("tiers", f.tiers.filter((_, k) => k !== i))} aria-label={t("disc.form.tier_remove", { n: i + 1 })}>×</Button>
                      </li>
                    );
                  })}
                </ol>
                <Button type="button" variant="secondary" onClick={() => set("tiers", [...f.tiers, { from: "", benefit: "" }])} testId="of-add-tier">{t("disc.form.tier_add")}</Button>
              </>
            ) : null}
          </div>
        ) : null}
      </section>

      <section className="glass-card space-y-4 p-(--card-pad)" aria-labelledby="of-scope-h">
        <div>
          <h2 id="of-scope-h" className="text-heading text-primary">{t("disc.form.scope")}</h2>
          <p className="text-caption text-secondary">{t("disc.form.scope_hint")}</p>
        </div>
        {f.scope.length === 0 ? <p className="text-body text-secondary" data-testid="of-scope-none">{t("disc.form.scope_none")}</p> : (
          <ul className="space-y-1" data-testid="of-scope">
            {f.scope.map((s) => (
              <li key={`${s.node_type}:${s.node_id}`} className="flex items-center justify-between gap-2 [overflow-wrap:anywhere]">
                <span>{t(`disc.node.${s.node_type}` as MessageKey)} · {labelOfNode(s.node_type, s.node_id)}</span>
                <Button type="button" variant="text" onClick={() => set("scope", f.scope.filter((x) => x !== s))} aria-label={t("disc.form.remove", { name: labelOfNode(s.node_type, s.node_id) })}>×</Button>
              </li>
            ))}
          </ul>
        )}
        <div className="grid items-end gap-3 md:grid-cols-[12rem_1fr_auto]">
          <Field label={t("disc.form.node_type")} htmlFor="of-ntype">{sel("of-ntype", nType, (v) => { setNType(v as NodeType); setNItem(""); }, SCOPE_NODE_TYPES.map((x) => ({ value: x, label: t(`disc.node.${x}` as MessageKey) })), false)}</Field>
          <Field label={t("disc.form.node")} htmlFor="of-nitem">{sel("of-nitem", nItem, setNItem, nodes[nType] ?? [])}</Field>
          <Button type="button" variant="secondary" onClick={addNode} testId="of-add-node">{t("disc.form.add")}</Button>
        </div>
      </section>

      <section className="glass-card space-y-4 p-(--card-pad)" aria-labelledby="of-audience-h" data-testid="of-audience">
        <div>
          <h2 id="of-audience-h" className="text-heading text-primary">{t("aud.pick.heading")}</h2>
          <p className="text-caption text-secondary">{t("aud.pick.hint")}</p>
        </div>
        {audiencesFailed ? <Banner tone="warning" role="alert" testId="of-audience-failed">{t("aud.pick.failed")}</Banner> : null}
        {audiences.length === 0 && !f.audience ? (
          <p className="text-body text-secondary" data-testid="of-audience-none">{t("aud.pick.none")} <Link href="/admin/audiences" className="text-accent underline">{t("aud.pick.manage")}</Link></p>
        ) : (
          <Field label={t("aud.pick.label")} htmlFor="of-audience-pick" error={fieldError("audience")}>
            <select id="of-audience-pick" value={f.audience} onChange={(ev) => set("audience", ev.target.value)} className={inputClass}>
              <option value="">{t("aud.pick.all_outlets")}</option>
              {f.audience && !audiences.some((a) => String(a.id) === f.audience) ? <option value={f.audience}>{t("aud.pick.unknown", { id: f.audience })}</option> : null}
              {audiences.map((a) => <option key={a.id} value={String(a.id)}>{choiceLabel(locale, a)}</option>)}
            </select>
          </Field>
        )}
        {f.audience ? (
          <div className="space-y-2" data-testid="of-audience-notes">
            {audiences.find((a) => String(a.id) === f.audience)?.ready === false ? <Banner tone="warning" role="note" testId="of-audience-not-ready">{t("aud.srv.audience_not_ready")}</Banner> : null}
            <p className="text-caption text-secondary">{t("aud.pick.frozen")}</p>
            <p className="text-caption text-secondary" data-testid="of-audience-release">{t("aud.release_note")}</p>
          </div>
        ) : null}
      </section>

      <section className="glass-card space-y-4 p-(--card-pad)">
        <ReasonField id="of-reason" value={f.reason} onChange={(v) => set("reason", v)} error={fieldError("reason")} />
      </section>

      <div className="flex flex-wrap items-center gap-3">
        <Button type="submit" aria-disabled={busy || undefined} testId="of-submit">{busy ? t("disc.saving") : mode === "create" ? t("disc.save_draft") : t("disc.save_changes")}</Button>
        <Link href={backHref} className="text-body-strong text-accent hover:underline">{t("disc.back_detail")}</Link>
      </div>
    </form>
  );
}
