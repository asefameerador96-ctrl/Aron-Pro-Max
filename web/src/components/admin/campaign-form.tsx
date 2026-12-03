"use client";
// Create-draft and edit-draft form of a campaign (lane promo-portal, D-PROMO-PORTAL-01..). CampaignWrite / CampaignPatch on the wire: dates are
// Dhaka business dates, the cap and budget fields are stored only (the form says so), money is integer milli-taka behind the taka text. One
// request_uuid per submission, kept for a retry of the same body.
import { useRef, useState } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useI18n } from "@/components/i18n-provider";
import { Banner } from "@/components/kit/banner";
import { Button } from "@/components/kit/button";
import type { Problem } from "@/contract/types";
import type { MessageKey } from "@/lib/i18n";
import { CAMPAIGN_NODE_TYPES, CAP_KINDS, CAP_RESETS, campaignErrorKey, campaignField, diffCampaignPatch, validateCampaignForm, type CampaignForm, type FieldError } from "@/lib/admin/campaigns";
import { nextAttempt } from "@/lib/admin/offers";
import { Field, inputClass } from "./kit/field";
import { ReasonField } from "./kit/reason-field";

export interface Option { value: string; label: string }
type NodeType = (typeof CAMPAIGN_NODE_TYPES)[number];
type ProductLevel = "category" | "brand" | "variant" | "sku";
const PRODUCT_LEVELS: readonly ProductLevel[] = ["category", "brand", "variant", "sku"];

export interface CampaignFormProps {
  mode: "create" | "edit";
  campaignId?: number;
  version?: number;
  initial: CampaignForm;
  /** The stored campaign as a form (edit): only the members that differ go in the patch. */
  original?: CampaignForm;
  nodes: Record<NodeType, Option[]>;
  products: Record<ProductLevel, Option[]>;
  /** Draft offers free to attach plus the ones already attached; a failed load keeps the attached ones. */
  offers: Option[];
  offersFailed: boolean;
  backHref: string;
}

const FIELD_OF: Record<string, string> = { code: "code", name_en: "name_en", name_bn: "name_bn", valid_from: "valid_from", valid_to: "valid_to", scope: "scope", products: "products", offer_ids: "offer_ids", limits: "limits", reason: "reason" };

export function CampaignFormView({ mode, campaignId, version, initial, original, nodes, products, offers, offersFailed, backHref }: CampaignFormProps) {
  const { t, problem } = useI18n();
  const router = useRouter();
  const [f, setF] = useState<CampaignForm>(initial);
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [banner, setBanner] = useState<{ tone: "danger" | "success"; text: string } | null>(null);
  const [busy, setBusy] = useState(false);
  const attempt = useRef<{ key: string; uuid: string } | null>(null);
  const [nType, setNType] = useState<NodeType>("wing");
  const [nItem, setNItem] = useState("");
  const [pLevel, setPLevel] = useState<ProductLevel>("sku");
  const [pItem, setPItem] = useState("");
  const [oItem, setOItem] = useState("");
  const set = <K extends keyof CampaignForm>(k: K, v: CampaignForm[K]) => setF((s) => ({ ...s, [k]: v }));
  const setLimit = (k: keyof CampaignForm["limits"], v: string) => setF((s) => ({ ...s, limits: { ...s.limits, [k]: v } }));
  const err = (name: string): string | null => errors[name] ?? null;

  const labelOfNode = (type: string, id: number): string => nodes[type as NodeType]?.find((o) => o.value === String(id))?.label ?? `#${id}`;
  const labelOfProduct = (level: string, id: number): string => products[level as ProductLevel]?.find((o) => o.value === String(id))?.label ?? `#${id}`;
  const labelOfOffer = (id: number): string => offers.find((o) => o.value === String(id))?.label ?? `#${id}`;

  async function submit(e: React.FormEvent) {
    e.preventDefault();
    setBanner(null);
    const { errors: errs, body } = validateCampaignForm(f);
    const map: Record<string, string> = {};
    for (const x of errs as FieldError[]) map[x.field] = t(`camp.err.${x.code}` as MessageKey);
    setErrors(map);
    if (!body || Object.keys(map).length > 0) return;
    const key = `${mode}:${campaignId ?? ""}:${JSON.stringify(body)}`;
    attempt.current = nextAttempt(attempt.current, key);
    const uuid = attempt.current.uuid;
    let payload: Record<string, unknown>;
    if (mode === "edit") {
      const patch = original ? diffCampaignPatch(original, body, uuid) : null;
      if (!patch) {
        setBanner({ tone: "danger", text: t("camp.err.no_change") });
        return;
      }
      payload = { ...patch, version };
    } else payload = { ...body, request_uuid: uuid };
    setBusy(true);
    try {
      const res = await fetch(mode === "create" ? "/api/bff/admin/campaigns" : `/api/bff/admin/campaigns/${campaignId}`, { method: mode === "create" ? "POST" : "PATCH", headers: { "Content-Type": "application/json" }, credentials: "same-origin", body: JSON.stringify(payload) });
      const data = (await res.json().catch(() => ({}))) as { id?: number } & Partial<Problem>;
      if (res.ok) {
        attempt.current = null;
        router.push(`/admin/campaigns/${mode === "create" ? data.id : campaignId}?saved=${mode}`);
        router.refresh();
        return;
      }
      const serverErrors: Record<string, string> = {};
      for (const pe of (data.errors ?? []) as { pointer: string; code?: string }[]) {
        const field = FIELD_OF[campaignField(pe.pointer)];
        if (field) serverErrors[field] = t(campaignErrorKey(pe.code));
      }
      setErrors(serverErrors);
      setBanner({ tone: "danger", text: res.status === 409 ? t("camp.draft_only") : res.status === 412 ? t("camp.srv.campaign_state") : problem(data.code) });
    } catch {
      setBanner({ tone: "danger", text: t("error.network") });
    } finally {
      setBusy(false);
    }
  }

  const sel = (id: string, value: string, onChange: (v: string) => void, options: readonly Option[], placeholder = true) => (
    <select id={id} value={value} onChange={(ev) => onChange(ev.target.value)} className={inputClass}>
      {placeholder ? <option value="">{t("disc.form.pick")}</option> : null}
      {options.map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
    </select>
  );
  const addNode = () => {
    const id = Number(nItem);
    if (!id || f.scope.some((s) => s.node_type === nType && s.node_id === id)) return;
    set("scope", [...f.scope, { node_type: nType, node_id: id }]);
    setNItem("");
  };
  const addProduct = () => {
    const id = Number(pItem);
    if (!id || f.products.some((p) => p.product_level === pLevel && p.product_id === id)) return;
    set("products", [...f.products, { product_level: pLevel, product_id: id }]);
    setPItem("");
  };
  const addOffer = () => {
    const id = Number(oItem);
    if (!id || f.offer_ids.includes(id)) return;
    set("offer_ids", [...f.offer_ids, id]);
    setOItem("");
  };
  const capValueLabel = f.limits.cap_kind === "value_per_outlet" ? t("camp.limits.cap_value_taka") : t("camp.limits.cap_value_uses");
  const pickable = offers.filter((o) => !f.offer_ids.includes(Number(o.value)));

  return (
    <form onSubmit={submit} noValidate className="space-y-4" data-testid="campaign-form">
      {banner ? <Banner tone={banner.tone} role={banner.tone === "danger" ? "alert" : "status"} testId="campaign-form-banner">{banner.text}</Banner> : null}

      <section className="glass-card space-y-4 p-(--card-pad)" aria-labelledby="cf-main-h">
        <h2 id="cf-main-h" className="text-heading text-primary">{t("camp.detail.name_en")}</h2>
        <div className="grid gap-4 md:grid-cols-2">
          <Field label={t("camp.form.code")} htmlFor="cf-code" required hint={t("camp.form.code_hint")} error={err("code")}>
            <input id="cf-code" value={f.code} onChange={(ev) => set("code", ev.target.value)} maxLength={40} className={inputClass} autoComplete="off" />
          </Field>
          <div />
          <Field label={t("camp.form.name_en")} htmlFor="cf-name-en" required error={err("name_en")}>
            <input id="cf-name-en" value={f.name_en} onChange={(ev) => set("name_en", ev.target.value)} maxLength={200} className={inputClass} />
          </Field>
          <Field label={t("camp.form.name_bn")} htmlFor="cf-name-bn" error={err("name_bn")}>
            <input id="cf-name-bn" value={f.name_bn} onChange={(ev) => set("name_bn", ev.target.value)} maxLength={200} lang="bn" className={inputClass} />
          </Field>
          <Field label={t("camp.form.valid_from")} htmlFor="cf-from" required error={err("valid_from")}>
            <input id="cf-from" type="date" value={f.valid_from} onChange={(ev) => set("valid_from", ev.target.value)} className={inputClass} />
          </Field>
          <Field label={t("camp.form.valid_to")} htmlFor="cf-to" required error={err("valid_to")}>
            <input id="cf-to" type="date" value={f.valid_to} onChange={(ev) => set("valid_to", ev.target.value)} className={inputClass} />
          </Field>
        </div>
      </section>

      <section className="glass-card space-y-4 p-(--card-pad)" aria-labelledby="cf-scope-h">
        <div>
          <h2 id="cf-scope-h" className="text-heading text-primary">{t("camp.form.scope")}</h2>
          <p className="text-caption text-secondary">{t("camp.form.scope_hint")}</p>
        </div>
        {err("scope") ? <p role="alert" className="text-xs font-medium text-red-700" data-testid="error-scope">{err("scope")}</p> : null}
        {f.scope.length === 0 ? <p className="text-body text-secondary" data-testid="cf-scope-none">{t("camp.form.scope_none")}</p> : (
          <ul className="space-y-1" data-testid="cf-scope">
            {f.scope.map((s) => (
              <li key={`${s.node_type}:${s.node_id}`} className="flex items-center justify-between gap-2 [overflow-wrap:anywhere]">
                <span>{t(`disc.node.${s.node_type}` as MessageKey)} · {labelOfNode(s.node_type, s.node_id)}</span>
                <Button type="button" variant="text" onClick={() => set("scope", f.scope.filter((x) => x !== s))} aria-label={t("camp.form.remove", { name: labelOfNode(s.node_type, s.node_id) })}>×</Button>
              </li>
            ))}
          </ul>
        )}
        <div className="grid items-end gap-3 md:grid-cols-[12rem_1fr_auto]">
          <Field label={t("camp.form.node_type")} htmlFor="cf-ntype">{sel("cf-ntype", nType, (v) => { setNType(v as NodeType); setNItem(""); }, CAMPAIGN_NODE_TYPES.map((x) => ({ value: x, label: t(`disc.node.${x}` as MessageKey) })), false)}</Field>
          <Field label={t("camp.form.node")} htmlFor="cf-nitem">{sel("cf-nitem", nItem, setNItem, nodes[nType] ?? [])}</Field>
          <Button type="button" variant="secondary" onClick={addNode} testId="cf-add-node">{t("camp.form.add")}</Button>
        </div>
      </section>

      <section className="glass-card space-y-4 p-(--card-pad)" aria-labelledby="cf-prod-h">
        <div>
          <h2 id="cf-prod-h" className="text-heading text-primary">{t("camp.form.products")}</h2>
          <p className="text-caption text-secondary">{t("camp.form.products_hint")}</p>
        </div>
        {err("products") ? <p role="alert" className="text-xs font-medium text-red-700" data-testid="error-products">{err("products")}</p> : null}
        {f.products.length === 0 ? <p className="text-body text-secondary" data-testid="cf-products-none">{t("camp.form.products_none")}</p> : (
          <ul className="space-y-1" data-testid="cf-products">
            {f.products.map((p) => (
              <li key={`${p.product_level}:${p.product_id}`} className="flex items-center justify-between gap-2 [overflow-wrap:anywhere]">
                <span>{t(`disc.plevel.${p.product_level}` as MessageKey)} · {labelOfProduct(p.product_level, p.product_id)}</span>
                <Button type="button" variant="text" onClick={() => set("products", f.products.filter((x) => x !== p))} aria-label={t("camp.form.remove", { name: labelOfProduct(p.product_level, p.product_id) })}>×</Button>
              </li>
            ))}
          </ul>
        )}
        <div className="grid items-end gap-3 md:grid-cols-[12rem_1fr_auto]">
          <Field label={t("camp.form.product_level")} htmlFor="cf-plevel">{sel("cf-plevel", pLevel, (v) => { setPLevel(v as ProductLevel); setPItem(""); }, PRODUCT_LEVELS.map((x) => ({ value: x, label: t(`disc.plevel.${x}` as MessageKey) })), false)}</Field>
          <Field label={t("camp.form.product")} htmlFor="cf-pitem">{sel("cf-pitem", pItem, setPItem, products[pLevel] ?? [])}</Field>
          <Button type="button" variant="secondary" onClick={addProduct} testId="cf-add-product">{t("camp.form.add")}</Button>
        </div>
      </section>

      <section className="glass-card space-y-4 p-(--card-pad)" aria-labelledby="cf-offers-h">
        <div>
          <h2 id="cf-offers-h" className="text-heading text-primary">{t("camp.form.offers")}</h2>
          <p className="text-caption text-secondary">{t("camp.form.offers_hint")}</p>
        </div>
        {offersFailed ? <Banner tone="warning" role="alert" testId="cf-offers-failed">{t("camp.form.offers_failed")}</Banner> : null}
        {err("offer_ids") ? <p role="alert" className="text-xs font-medium text-red-700" data-testid="error-offer_ids">{err("offer_ids")}</p> : null}
        {f.offer_ids.length === 0 ? <p className="text-body text-secondary" data-testid="cf-offers-none">{t("camp.detail.offers_empty")}</p> : (
          <ul className="space-y-1" data-testid="cf-offers">
            {f.offer_ids.map((id) => (
              <li key={id} className="flex items-center justify-between gap-2 [overflow-wrap:anywhere]">
                <span>{labelOfOffer(id)}</span>
                <Button type="button" variant="text" onClick={() => set("offer_ids", f.offer_ids.filter((x) => x !== id))} aria-label={t("camp.form.remove", { name: labelOfOffer(id) })}>×</Button>
              </li>
            ))}
          </ul>
        )}
        {pickable.length === 0 && !offersFailed ? <p className="text-caption text-secondary" data-testid="cf-offers-free-none">{t("camp.form.offers_none")}</p> : (
          <div className="grid items-end gap-3 md:grid-cols-[1fr_auto]">
            <Field label={t("camp.form.offers")} htmlFor="cf-offer">{sel("cf-offer", oItem, setOItem, pickable)}</Field>
            <Button type="button" variant="secondary" onClick={addOffer} testId="cf-add-offer">{t("camp.form.add")}</Button>
          </div>
        )}
      </section>

      <section className="glass-card space-y-4 p-(--card-pad)" aria-labelledby="cf-limits-h">
        <div>
          <h2 id="cf-limits-h" className="text-heading text-primary">{t("camp.form.limits")}</h2>
          <p className="text-caption text-secondary" data-testid="cf-limits-note">{t("camp.limits.inactive")}</p>
        </div>
        <div className="grid gap-4 md:grid-cols-2">
          <Field label={t("camp.limits.cap_kind")} htmlFor="cf-cap-kind" error={err("cap_kind")}>
            {sel("cf-cap-kind", f.limits.cap_kind, (v) => setLimit("cap_kind", v), CAP_KINDS.map((k) => ({ value: k, label: t(`camp.cap.${k}` as MessageKey) })))}
          </Field>
          <Field label={capValueLabel} htmlFor="cf-cap-value" error={err("cap_value")}>
            <input id="cf-cap-value" inputMode="decimal" value={f.limits.cap_value} onChange={(ev) => setLimit("cap_value", ev.target.value)} disabled={f.limits.cap_kind === "once_per_outlet"} className={inputClass} />
          </Field>
          <Field label={t("camp.limits.cap_reset")} htmlFor="cf-cap-reset">
            {sel("cf-cap-reset", f.limits.cap_reset, (v) => setLimit("cap_reset", v), CAP_RESETS.map((k) => ({ value: k, label: t(`camp.reset.${k}` as MessageKey) })))}
          </Field>
          <div />
          <Field label={t("camp.limits.budget_taka")} htmlFor="cf-budget-taka" error={err("budget_taka")}>
            <input id="cf-budget-taka" inputMode="decimal" value={f.limits.budget_taka} onChange={(ev) => setLimit("budget_taka", ev.target.value)} className={inputClass} />
          </Field>
          <Field label={t("camp.limits.budget_qty")} htmlFor="cf-budget-qty" error={err("budget_qty_base")}>
            <input id="cf-budget-qty" inputMode="numeric" value={f.limits.budget_qty_base} onChange={(ev) => setLimit("budget_qty_base", ev.target.value)} className={inputClass} />
          </Field>
        </div>
        {err("limits") ? <p role="alert" className="text-xs font-medium text-red-700" data-testid="error-limits">{err("limits")}</p> : null}
      </section>

      <section className="glass-card space-y-4 p-(--card-pad)">
        <ReasonField id="cf-reason" value={f.reason} onChange={(v) => set("reason", v)} error={err("reason")} />
      </section>

      <div className="flex flex-wrap items-center gap-3">
        <Button type="submit" aria-disabled={busy || undefined} testId="cf-submit">{busy ? t("camp.form.saving") : mode === "create" ? t("camp.form.save_draft") : t("camp.form.save_changes")}</Button>
        <Link href={backHref} className="text-body-strong text-accent hover:underline">{t("camp.back_detail")}</Link>
      </div>
    </form>
  );
}
