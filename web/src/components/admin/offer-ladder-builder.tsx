"use client";
// The ladder builder of the Promotion Portal Owner (lane promo-engine-2 PART 3; contract 1.59.0 `LadderRule` on createOffer / updateOffer). One form for every
// shape of the vendor's promotion master: a preset fills the ladder with the vendor's own numbers and the user changes what differs. Quantities are BASE units
// (sticks, pieces, dozens: a vendor ladder starts at 30 or 210 sticks, D-PROMO2-03), money is taka on screen and integer milli-taka on the wire. The form refuses
// what the shared rule refuses (`validateScheme`, the same codes) and the API stays the authority. One request_uuid per submission, kept for a retry of the same body.
import { useRef, useState } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useI18n } from "@/components/i18n-provider";
import { Banner } from "@/components/kit/banner";
import { Button } from "@/components/kit/button";
import type { Problem, Schemas } from "@/contract/types";
import type { MessageKey } from "@/lib/i18n";
import { CODE_PATTERN, mtkText, nextAttempt, REASON_MIN } from "@/lib/admin/offers";
import {
  cloneRule, highestFlatCash, LADDER_PRESETS, MAX_BENEFITS, MAX_PRIZES, MAX_TIERS, presetOf, prizeShares, schemeErrorKey, schemeWarnings, serverSchemeIssue, validateScheme, wireRule,
  type LadderBenefit, type LadderDraft, type LadderPrize, type LadderRule, type LadderTier, type Ref,
} from "@/lib/admin/offer-scheme";
import { digitsOnly, takaToMtk } from "@/lib/admin/taka";
import { Field, inputClass } from "./kit/field";
import { ReasonField } from "./kit/reason-field";

export interface LadderOption { value: string; label: string }
export type { LadderDraft };
type Level = "category" | "brand" | "variant" | "sku";
const LEVELS: readonly Level[] = ["sku", "variant", "brand", "category"];
const DAY = /^\d{4}-\d{2}-\d{2}$/;
const small = `${inputClass} !w-28`;

/** A number box that keeps what was typed: whole base units, or taka (up to three decimals) handed on as milli-taka. Null = empty or unreadable. */
function Num({ value, onChange, taka, label, testId, id }: { value: number | null | undefined; onChange: (v: number | null) => void; taka?: boolean; label: string; testId?: string; id?: string }) {
  const [text, setText] = useState(value === null || value === undefined ? "" : taka ? mtkText(value) : String(value));
  return (
    <input
      id={id} className={small} inputMode={taka ? "decimal" : "numeric"} aria-label={label} title={label} placeholder={label} data-testid={testId} value={text}
      onChange={(e) => {
        const raw = e.target.value;
        setText(raw);
        if (!raw.trim()) onChange(null);
        else if (taka) onChange(takaToMtk(raw));
        else { const d = digitsOnly(raw); onChange(d && d.length <= 12 ? Number(d) : null); }
      }}
    />
  );
}

export function OfferLadderBuilder({ mode, offerId, version, initial, skus, gifts, productNodes, groups, backHref }: {
  mode: "create" | "edit"; offerId?: number; version?: number; initial: LadderDraft; skus: LadderOption[]; /** the gifts of the gift catalogue; empty when they could not be read, then the number is typed */ gifts: LadderOption[]; productNodes: Record<"category" | "brand" | "variant", LadderOption[]>;
  groups: Schemas["OfferGroup"][]; backHref: string;
}) {
  const { t, problem, number } = useI18n();
  const router = useRouter();
  const [d, setD] = useState<LadderDraft>(initial);
  const [gen, setGen] = useState(0); // bumped when rows are added, removed or replaced, so the number boxes start again from the stored values
  const [preset, setPreset] = useState(mode === "create" ? "fixed" : "");
  const nameOf = (code: string) => groups.find((g) => g.group_code === code)?.name_en ?? "";
  const [groupName, setGroupName] = useState(nameOf(initial.group_code));
  const [reason, setReason] = useState("");
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [banner, setBanner] = useState<{ tone: "danger" | "success"; text: string } | null>(null);
  const [busy, setBusy] = useState(false);
  const [pLevel, setPLevel] = useState<Level>("sku");
  const [pItem, setPItem] = useState("");
  const attempt = useRef<{ key: string; uuid: string } | null>(null);

  const set = <K extends keyof LadderDraft>(k: K, v: LadderDraft[K]) => setD((s) => ({ ...s, [k]: v }));
  const setRule = (patch: Partial<LadderRule>) => setD((s) => ({ ...s, rule: { ...s.rule, ...patch } }));
  const setTier = (i: number, patch: Partial<LadderTier>) => setD((s) => ({ ...s, rule: { ...s.rule, tiers: s.rule.tiers.map((x, k) => (k === i ? { ...x, ...patch } : x)) } }));
  const setBenefit = (i: number, j: number, b: LadderBenefit) => setTier(i, { benefits: d.rule.tiers[i]!.benefits.map((x, k) => (k === j ? b : x)) });
  const restructure = (rule: LadderRule) => { setD((s) => ({ ...s, rule })); setGen((g) => g + 1); };
  const optionsOf = (level: Level): LadderOption[] => (level === "sku" ? skus : productNodes[level]);
  const productLabel = (r: Ref): string => optionsOf(r.product_level as Level).find((o) => o.value === String(r.product_id))?.label ?? `#${r.product_id}`;
  const isMust = (r: Ref) => (d.rule.must_include ?? []).some((m) => m.product_level === r.product_level && m.product_id === r.product_id);
  const same = (a: Ref, b: Ref) => a.product_level === b.product_level && a.product_id === b.product_id;

  function pickPreset(key: string) {
    setPreset(key);
    const p = presetOf(key);
    if (!p) return;
    setD((s) => ({ ...s, stacking: p.stacking, rule: { ...cloneRule(p.rule), must_include: [] } }));
    setGen((g) => g + 1);
  }

  function addProduct() {
    const id = Number(pItem);
    if (!pItem || !Number.isInteger(id) || d.qualifying.some((q) => same(q, { product_level: pLevel, product_id: id }))) return;
    set("qualifying", [...d.qualifying, { product_level: pLevel, product_id: id }]);
    setPItem("");
  }
  function removeProduct(r: Ref) {
    setD((s) => ({ ...s, qualifying: s.qualifying.filter((q) => !same(q, r)), rule: { ...s.rule, must_include: (s.rule.must_include ?? []).filter((m) => !same(m as Ref, r)) } }));
  }
  const toggleMust = (r: Ref) => setRule({ must_include: isMust(r) ? (d.rule.must_include ?? []).filter((m) => !same(m as Ref, r)) : [...(d.rule.must_include ?? []), { product_level: r.product_level as Level, product_id: r.product_id }] });

  const newBenefit = (kind: LadderBenefit["kind"]): LadderBenefit =>
    kind === "cash" ? { kind, amount_mtk: null } : kind === "sku" ? { kind, sku_id: null, qty: null } : kind === "gift" ? { kind, gift_id: null, qty: null } : { kind, prizes: [{ weight: 1, amount_mtk: null }, { weight: 1, amount_mtk: null }] };
  const prizeKind = (p: LadderPrize): "cash" | "sku" | "gift" => ("sku_id" in p && p.sku_id !== undefined ? "sku" : "gift_id" in p && p.gift_id !== undefined ? "gift" : "cash");
  const newPrize = (kind: "cash" | "sku" | "gift", weight: number): LadderPrize => (kind === "cash" ? { weight, amount_mtk: null } : kind === "sku" ? { weight, sku_id: null, qty: null } : { weight, gift_id: null, qty: null });

  function addTier() {
    const last = d.rule.tiers[d.rule.tiers.length - 1];
    const from = last ? (last.to_qty_base ?? last.from_qty_base * 2 - 1) + 1 : 1;
    const tiers = d.rule.tiers.map((x, k) => (k === d.rule.tiers.length - 1 && x.to_qty_base == null ? { ...x, to_qty_base: from - 1 } : x));
    restructure({ ...d.rule, tiers: [...tiers, { from_qty_base: from, to_qty_base: null, kind: "flat", block_qty_base: null, benefits: [newBenefit("cash")] }] });
  }

  const wire = wireRule(d.rule);
  const warnings = schemeWarnings(wire);
  const cashTop = highestFlatCash(wire);

  /** What goes on one benefit or prize entry: the value boxes of its kind. */
  function valueBoxes(kind: "cash" | "sku" | "gift", v: { amount_mtk?: number | null; sku_id?: number | null; gift_id?: number | null; qty?: number | null }, onChange: (patch: Partial<LadderPrize>) => void, id: string) {
    if (kind === "cash") return <Num key={`${id}-a`} taka value={v.amount_mtk} onChange={(n) => onChange({ amount_mtk: n })} label={t("lad.b.amount")} testId={`${id}-amount`} />;
    return (
      <>
        {kind === "sku" ? (
          <select className={`${inputClass} !w-56`} aria-label={t("lad.b.sku")} data-testid={`${id}-sku`} value={v.sku_id ? String(v.sku_id) : ""} onChange={(e) => onChange({ sku_id: e.target.value ? Number(e.target.value) : null })}>
            <option value="">{t("lad.b.sku")}</option>
            {skus.map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
          </select>
        ) : gifts.length > 0 ? (
          <select className={`${inputClass} !w-56`} aria-label={t("lad.b.gift")} data-testid={`${id}-gift`} value={v.gift_id ? String(v.gift_id) : ""} onChange={(e) => onChange({ gift_id: e.target.value ? Number(e.target.value) : null })}>
            <option value="">{t("lad.b.gift")}</option>
            {v.gift_id && !gifts.some((o) => o.value === String(v.gift_id)) ? <option value={String(v.gift_id)}>{t("lad.gift_no", { id: v.gift_id })}</option> : null}
            {gifts.map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
          </select>
        ) : <Num key={`${id}-g`} value={v.gift_id} onChange={(n) => onChange({ gift_id: n })} label={t("lad.b.gift_id")} testId={`${id}-gift`} />}
        <Num key={`${id}-q`} value={v.qty} onChange={(n) => onChange({ qty: n })} label={t("lad.b.qty")} testId={`${id}-qty`} />
      </>
    );
  }

  async function submit(e: React.FormEvent) {
    e.preventDefault();
    setBanner(null);
    const errs: Record<string, string> = {};
    if (mode === "create" && !CODE_PATTERN.test(d.code)) errs.code = t("lad.err.code");
    if (d.group_code && !CODE_PATTERN.test(d.group_code)) errs.group_code = t("lad.err.code");
    if (!d.title_en.trim() || d.title_en.length > 200) errs.title_en = t("lad.err.title");
    if (!DAY.test(d.valid_from)) errs.valid_from = t("lad.err.date");
    if (!DAY.test(d.valid_to) || (DAY.test(d.valid_from) && d.valid_to < d.valid_from)) errs.valid_to = t("lad.err.date");
    if (Array.from(reason.trim()).length < REASON_MIN) errs.reason = t("disc.err.reason_short");
    const issue = validateScheme(wire, d.qualifying);
    if (issue) errs.rule = `${issue.index >= 0 ? `${t("lad.step_n", { n: issue.index + 1 })}: ` : ""}${t(schemeErrorKey(issue.code))}`;
    setErrors(errs);
    if (Object.keys(errs).length > 0) return;

    const members = { level: "memo" as const, title_en: d.title_en.trim(), title_bn: d.title_bn.trim() || null, valid_from: d.valid_from, valid_to: d.valid_to, qualifying: d.qualifying, stacking: d.stacking, rule: wire };
    let body: Record<string, unknown>;
    if (mode === "create") {
      body = { code: d.code, group_code: d.group_code || d.code, offer_type: "ladder", ...members, scope: d.scope, threshold_qty_base: null, discount_bp: null, discount_mtk_per_unit: null, reward_sku_id: null, reward_qty_base: null };
    } else {
      const before = { level: "memo", title_en: initial.title_en, title_bn: initial.title_bn.trim() || null, valid_from: initial.valid_from, valid_to: initial.valid_to, qualifying: initial.qualifying, stacking: initial.stacking, rule: wireRule(initial.rule) } as Record<string, unknown>;
      body = Object.fromEntries(Object.entries(members).filter(([k, v]) => JSON.stringify(v) !== JSON.stringify(before[k])));
      if (Object.keys(body).length === 0 && groupName.trim() === nameOf(d.group_code)) { setBanner({ tone: "danger", text: t("disc.err.no_change") }); return; }
    }
    const key = `${mode}:${offerId ?? ""}:${JSON.stringify(body)}:${reason.trim()}`;
    attempt.current = nextAttempt(attempt.current, key);
    setBusy(true);
    try {
      const group = d.group_code || d.code;
      if (groupName.trim() && groupName.trim() !== nameOf(group)) {
        const g = await fetch(`/api/bff/admin/offer-groups/${encodeURIComponent(group)}`, { method: "PUT", headers: { "Content-Type": "application/json" }, credentials: "same-origin", body: JSON.stringify({ name_en: groupName.trim() }) });
        if (!g.ok) { setBanner({ tone: "danger", text: t("lad.err.group_name") }); return; }
      }
      if (mode === "edit" && Object.keys(body).length === 0) { router.push(`${backHref}?saved=edit`); router.refresh(); return; }
      const payload = { ...body, change_reason: reason.trim(), request_uuid: attempt.current.uuid, ...(mode === "edit" ? { version } : {}) };
      const res = await fetch(mode === "create" ? "/api/bff/admin/offers" : `/api/bff/admin/offers/${offerId}`, { method: mode === "create" ? "POST" : "PATCH", headers: { "Content-Type": "application/json" }, credentials: "same-origin", body: JSON.stringify(payload) });
      const data = (await res.json().catch(() => ({}))) as { id?: number } & Partial<Problem>;
      if (res.ok) {
        attempt.current = null;
        router.push(`/admin/discounts/${mode === "create" ? data.id : offerId}?saved=${mode}`);
        router.refresh();
        return;
      }
      const server: Record<string, string> = {};
      for (const pe of (data.errors ?? []) as { pointer: string; code?: string }[]) {
        const s = serverSchemeIssue(pe.pointer, pe.code);
        if (s) server.rule = `${s.tierNo ? `${t("lad.step_n", { n: s.tierNo })}: ` : ""}${t(schemeErrorKey(s.code))}`;
      }
      setErrors(server);
      setBanner({ tone: "danger", text: res.status === 409 && mode === "edit" ? t("disc.draft_only") : res.status === 409 ? t("lad.err.code_taken") : problem(data.code) });
    } catch {
      setBanner({ tone: "danger", text: t("error.network") });
    } finally {
      setBusy(false);
    }
  }

  const section = "space-y-3 rounded-[var(--radius-card)] border border-slate-200 bg-white p-4";
  return (
    <form onSubmit={submit} noValidate className="space-y-4" data-testid="ladder-form">
      {banner ? <Banner tone={banner.tone} role="alert" testId="ladder-banner">{banner.text}</Banner> : null}
      <section className={section} aria-label={t("lad.sec.basics")}>
        {mode === "create" ? (
          <Field label={t("lad.preset")} htmlFor="lad-preset" hint={t("lad.preset_hint")}>
            <select id="lad-preset" data-testid="lad-preset" className={inputClass} value={preset} onChange={(e) => pickPreset(e.target.value)}>
              {LADDER_PRESETS.map((p) => <option key={p.key} value={p.key}>{t(`lad.preset.${p.key}` as MessageKey)}</option>)}
            </select>
          </Field>
        ) : null}
        <div className="grid gap-4 md:grid-cols-2">
          {mode === "create" ? (
            <Field label={t("disc.form.code")} htmlFor="lad-code" required hint={t("disc.form.code_hint")} error={errors.code}>
              <input id="lad-code" data-testid="lad-code" className={inputClass} value={d.code} maxLength={40} onChange={(e) => set("code", e.target.value)} />
            </Field>
          ) : null}
          <Field label={t("lad.group")} htmlFor="lad-group" hint={t("lad.group_hint")} error={errors.group_code}>
            <input id="lad-group" data-testid="lad-group" className={inputClass} list="lad-groups" value={d.group_code} maxLength={40} disabled={mode === "edit"} onChange={(e) => { set("group_code", e.target.value); setGroupName(nameOf(e.target.value)); }} />
            <datalist id="lad-groups">{groups.map((g) => <option key={g.group_code} value={g.group_code}>{g.name_en ?? g.group_code}</option>)}</datalist>
          </Field>
          <Field label={t("lad.group_name")} htmlFor="lad-group-name" hint={t("lad.group_name_hint")}>
            <input id="lad-group-name" data-testid="lad-group-name" className={inputClass} value={groupName} maxLength={120} onChange={(e) => setGroupName(e.target.value)} />
          </Field>
          <Field label={t("disc.form.title_en")} htmlFor="lad-title-en" required error={errors.title_en}>
            <input id="lad-title-en" data-testid="lad-title-en" className={inputClass} value={d.title_en} maxLength={200} onChange={(e) => set("title_en", e.target.value)} />
          </Field>
          <Field label={t("disc.form.title_bn")} htmlFor="lad-title-bn">
            <input id="lad-title-bn" data-testid="lad-title-bn" className={inputClass} lang="bn" value={d.title_bn} maxLength={200} onChange={(e) => set("title_bn", e.target.value)} />
          </Field>
          <Field label={t("disc.form.valid_from")} htmlFor="lad-from" required error={errors.valid_from}>
            <input id="lad-from" data-testid="lad-from" type="date" className={inputClass} value={d.valid_from} onChange={(e) => set("valid_from", e.target.value)} />
          </Field>
          <Field label={t("disc.form.valid_to")} htmlFor="lad-to" required error={errors.valid_to}>
            <input id="lad-to" data-testid="lad-to" type="date" className={inputClass} value={d.valid_to} onChange={(e) => set("valid_to", e.target.value)} />
          </Field>
        </div>
      </section>

      <section className={section} aria-label={t("disc.form.products")}>
        <h2 className="text-body-strong text-primary">{t("disc.form.products")}</h2>
        <p className="text-caption text-secondary">{t("lad.products_hint")}</p>
        {d.qualifying.length > 0 ? (
          <ul className="space-y-1" data-testid="lad-products">
            {d.qualifying.map((q) => (
              <li key={`${q.product_level}:${q.product_id}`} className="flex flex-wrap items-center gap-3 text-body text-primary">
                <span className="[overflow-wrap:anywhere]">{t(`disc.plevel.${q.product_level}` as MessageKey)} · {productLabel(q)}</span>
                <label className="flex items-center gap-1 text-caption text-secondary"><input type="checkbox" checked={isMust(q)} onChange={() => toggleMust(q)} data-testid={`lad-must-${q.product_level}-${q.product_id}`} /> {t("lad.must")}</label>
                <Button type="button" variant="text" onClick={() => removeProduct(q)} aria-label={t("disc.form.remove", { name: productLabel(q) })}>×</Button>
              </li>
            ))}
          </ul>
        ) : null}
        <div className="flex flex-wrap items-end gap-2">
          <select className={`${inputClass} !w-40`} aria-label={t("lad.product_level")} data-testid="lad-plevel" value={pLevel} onChange={(e) => { setPLevel(e.target.value as Level); setPItem(""); }}>
            {LEVELS.map((l) => <option key={l} value={l}>{t(`disc.plevel.${l}` as MessageKey)}</option>)}
          </select>
          <select className={`${inputClass} !w-72`} aria-label={t("lad.product_item")} data-testid="lad-pitem" value={pItem} onChange={(e) => setPItem(e.target.value)}>
            <option value="">—</option>
            {optionsOf(pLevel).map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
          </select>
          <Button type="button" variant="secondary" onClick={addProduct} testId="lad-add-product">{t("disc.form.add")}</Button>
        </div>
      </section>

      <section className={section} aria-label={t("lad.sec.count")}>
        <h2 className="text-body-strong text-primary">{t("lad.sec.count")}</h2>
        <div className="grid gap-4 md:grid-cols-2">
          <Field label={t("lad.basis")} htmlFor="lad-basis" hint={t(`lad.basis.${d.rule.basis}_hint` as MessageKey)}>
            <select id="lad-basis" data-testid="lad-basis" className={inputClass} value={d.rule.basis} onChange={(e) => setRule({ basis: e.target.value as LadderRule["basis"] })}>
              {(["group", "line", "day"] as const).map((b) => <option key={b} value={b}>{t(`lad.basis.${b}` as MessageKey)}</option>)}
            </select>
          </Field>
          <Field label={t("disc.form.stacking")} htmlFor="lad-stacking" hint={t("lad.stacking_hint")}>
            <select id="lad-stacking" data-testid="lad-stacking" className={inputClass} value={d.stacking} onChange={(e) => set("stacking", e.target.value as LadderDraft["stacking"])}>
              <option value="exclusive">{t("disc.stacking.exclusive" as MessageKey)}</option>
              <option value="additive">{t("disc.stacking.additive")}</option>
            </select>
          </Field>
          <Field label={t("lad.gap")} htmlFor="lad-gap" hint={t("lad.gap_hint")}>
            <select id="lad-gap" data-testid="lad-gap" className={inputClass} value={d.rule.gap_rule ?? "lower_tier"} onChange={(e) => setRule({ gap_rule: e.target.value as "lower_tier" | "nothing" })}>
              <option value="lower_tier">{t("lad.gap.lower_tier")}</option>
              <option value="nothing">{t("lad.gap.nothing")}</option>
            </select>
          </Field>
          <div className="flex flex-wrap items-end gap-3">
            <Field label={t("lad.min")} htmlFor="lad-min"><Num key={`min-${gen}`} value={d.rule.min_qty_base} onChange={(n) => setRule({ min_qty_base: n })} label={t("lad.min")} testId="lad-min" id="lad-min" /></Field>
            <Field label={t("lad.max")} htmlFor="lad-max"><Num key={`max-${gen}`} value={d.rule.max_qty_base} onChange={(n) => setRule({ max_qty_base: n })} label={t("lad.max")} testId="lad-max" id="lad-max" /></Field>
          </div>
        </div>
        <p className="text-caption text-secondary">{t("lad.units_note")}</p>
      </section>

      <section className={section} aria-label={t("lad.sec.steps")}>
        <h2 className="text-body-strong text-primary">{t("lad.sec.steps")}</h2>
        <ol className="space-y-3" data-testid="lad-tiers">
          {d.rule.tiers.map((tier, i) => (
            <li key={`${gen}-${i}`} className="space-y-2 rounded-[var(--radius-chip)] border border-slate-200 p-3" data-testid={`lad-tier-${i}`}>
              <div className="flex flex-wrap items-center gap-2">
                <span className="text-body-strong text-primary">{t("lad.step_n", { n: i + 1 })}</span>
                <Num value={tier.from_qty_base} onChange={(n) => setTier(i, { from_qty_base: n ?? 0 })} label={t("lad.t.from")} testId={`lad-t${i}-from`} />
                <Num value={tier.to_qty_base} onChange={(n) => setTier(i, { to_qty_base: n })} label={t("lad.t.to")} testId={`lad-t${i}-to`} />
                <select className={`${inputClass} !w-56`} aria-label={t("lad.t.kind")} data-testid={`lad-t${i}-kind`} value={tier.kind} onChange={(e) => setTier(i, e.target.value === "rate" ? { kind: "rate", block_qty_base: tier.block_qty_base ?? null } : { kind: "flat", block_qty_base: null })}>
                  <option value="flat">{t("lad.t.flat")}</option>
                  <option value="rate">{t("lad.t.rate")}</option>
                </select>
                {tier.kind === "rate" ? <Num value={tier.block_qty_base} onChange={(n) => setTier(i, { block_qty_base: n })} label={t("lad.t.block")} testId={`lad-t${i}-block`} /> : null}
                {d.rule.tiers.length > 1 ? <Button type="button" variant="text" onClick={() => restructure({ ...d.rule, tiers: d.rule.tiers.filter((_, k) => k !== i) })} aria-label={t("lad.t.remove", { n: i + 1 })} testId={`lad-t${i}-remove`}>×</Button> : null}
              </div>
              {tier.benefits.map((b, j) => (
                <div key={j} className="flex flex-wrap items-start gap-2 ps-4" data-testid={`lad-t${i}-b${j}`}>
                  <select className={`${inputClass} !w-44`} aria-label={t("lad.b.kind")} data-testid={`lad-t${i}-b${j}-kind`} value={b.kind} onChange={(e) => { setBenefit(i, j, newBenefit(e.target.value as LadderBenefit["kind"])); setGen((g) => g + 1); }}>
                    {(["cash", "sku", "gift", "prize"] as const).map((k) => <option key={k} value={k} disabled={k === "prize" && d.rule.basis === "day"}>{t(`lad.b.${k}` as MessageKey)}</option>)}
                  </select>
                  {b.kind !== "prize" ? valueBoxes(b.kind, b, (patch) => setBenefit(i, j, { ...b, ...patch }), `lad-t${i}-b${j}`) : (
                    <div className="space-y-1">
                      {(b.prizes ?? []).map((p, n) => {
                        const kind = prizeKind(p);
                        const setPrize = (np: LadderPrize) => setBenefit(i, j, { ...b, prizes: (b.prizes ?? []).map((x, k) => (k === n ? np : x)) });
                        const share = prizeShares({ ...tier, benefits: [b] })[n]?.shareBp;
                        return (
                          <div key={n} className="flex flex-wrap items-center gap-2" data-testid={`lad-t${i}-b${j}-p${n}`}>
                            <Num value={p.weight} onChange={(w) => setPrize({ ...p, weight: w ?? 0 })} label={t("lad.p.weight")} testId={`lad-t${i}-b${j}-p${n}-weight`} />
                            <select className={`${inputClass} !w-36`} aria-label={t("lad.b.kind")} value={kind} onChange={(e) => { setPrize(newPrize(e.target.value as "cash" | "sku" | "gift", p.weight)); setGen((g) => g + 1); }}>
                              {(["cash", "sku", "gift"] as const).map((k) => <option key={k} value={k}>{t(`lad.b.${k}` as MessageKey)}</option>)}
                            </select>
                            {valueBoxes(kind, p, (patch) => setPrize({ ...p, ...patch }), `lad-t${i}-b${j}-p${n}`)}
                            {share !== undefined ? <span className="text-caption text-secondary">{t("lad.p.share", { pct: number(share / 100) })}</span> : null}
                            {(b.prizes ?? []).length > 2 ? <Button type="button" variant="text" onClick={() => { setBenefit(i, j, { ...b, prizes: (b.prizes ?? []).filter((_, k) => k !== n) }); setGen((g) => g + 1); }} aria-label={t("lad.p.remove", { n: n + 1 })}>×</Button> : null}
                          </div>
                        );
                      })}
                      {(b.prizes ?? []).length < MAX_PRIZES ? <Button type="button" variant="text" onClick={() => setBenefit(i, j, { ...b, prizes: [...(b.prizes ?? []), newPrize("cash", 1)] })} testId={`lad-t${i}-b${j}-add-prize`}>{t("lad.p.add")}</Button> : null}
                    </div>
                  )}
                  {tier.benefits.length > 1 ? <Button type="button" variant="text" onClick={() => { setTier(i, { benefits: tier.benefits.filter((_, k) => k !== j) }); setGen((g) => g + 1); }} aria-label={t("lad.b.remove", { n: j + 1 })}>×</Button> : null}
                </div>
              ))}
              {tier.benefits.length < MAX_BENEFITS ? <Button type="button" variant="text" onClick={() => setTier(i, { benefits: [...tier.benefits, newBenefit("sku")] })} testId={`lad-t${i}-add-benefit`}>{t("lad.b.add")}</Button> : null}
            </li>
          ))}
        </ol>
        {d.rule.tiers.length < MAX_TIERS ? <Button type="button" variant="secondary" onClick={addTier} testId="lad-add-tier">{t("lad.t.add")}</Button> : null}
        {warnings.length > 0 ? (
          <ul className="space-y-1" data-testid="lad-warnings">
            {warnings.map((w) => <li key={`${w.code}-${w.tierNo}`} className="text-caption text-amber-800">{t(`lad.warn.${w.code}` as MessageKey, { n: w.tierNo })}</li>)}
          </ul>
        ) : null}
        {errors.rule ? <p role="alert" data-testid="lad-rule-error" className="text-sm font-medium text-red-700">{errors.rule}</p> : null}
      </section>

      <section className={section} aria-label={t("lad.sec.memo")}>
        <h2 className="text-body-strong text-primary">{t("lad.sec.memo")}</h2>
        <div className="grid gap-4 md:grid-cols-2">
          <Field label={t("lad.cap")} htmlFor="lad-cap" hint={cashTop !== null ? t("lad.cap_hint", { amount: mtkText(cashTop) }) : t("lad.cap_hint_none")}>
            <div className="flex flex-wrap items-center gap-2">
              <input id="lad-cap" type="checkbox" data-testid="lad-cap-on" checked={d.rule.cap != null} onChange={(e) => { setRule({ cap: e.target.checked ? { limit_mtk: cashTop ?? 0 } : null }); setGen((g) => g + 1); }} />
              {d.rule.cap ? <Num key={`cap-${gen}`} taka value={d.rule.cap.limit_mtk} onChange={(n) => setRule({ cap: { limit_mtk: n ?? 0 } })} label={t("lad.cap_amount")} testId="lad-cap" /> : null}
            </div>
          </Field>
          <div />
          <Field label={t("lad.label_en")} htmlFor="lad-label-en" hint={t("lad.label_hint")}>
            <input id="lad-label-en" data-testid="lad-label-en" className={inputClass} maxLength={60} value={d.rule.memo_label_en ?? ""} onChange={(e) => setRule({ memo_label_en: e.target.value })} />
          </Field>
          <Field label={t("lad.label_bn")} htmlFor="lad-label-bn">
            <input id="lad-label-bn" data-testid="lad-label-bn" className={inputClass} lang="bn" maxLength={60} value={d.rule.memo_label_bn ?? ""} onChange={(e) => setRule({ memo_label_bn: e.target.value })} />
          </Field>
        </div>
      </section>

      <ReasonField value={reason} onChange={setReason} error={errors.reason} />
      <p className="text-caption text-secondary">{t("lad.preview_after_save")}</p>
      <div className="flex flex-wrap items-center gap-3">
        <Button type="submit" disabled={busy} testId="lad-submit">{t(mode === "create" ? "lad.save_draft" : "lad.save_version")}</Button>
        <Link href={backHref} className="text-body-strong text-accent hover:underline">{t("lad.cancel")}</Link>
      </div>
    </form>
  );
}
