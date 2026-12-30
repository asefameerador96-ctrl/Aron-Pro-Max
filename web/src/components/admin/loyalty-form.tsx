"use client";
// Create-draft and edit-draft form of a loyalty programme (portal-loyalty-web, D-LOY-WEB-01): kind, code, names, period, dates, tier
// editor (STD thresholds as stored, rising by tier), outlet channels and the mandatory reason. One request_uuid per submission, kept
// for a retry of the same body. The browser sends no scope: the API derives it from the token.
import { IdListPicker } from "@/components/admin/kit/id-list-picker";
import { useRef, useState } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useI18n } from "@/components/i18n-provider";
import { Banner } from "@/components/kit/banner";
import { Button } from "@/components/kit/button";
import type { Problem } from "@/contract/types";
import type { MessageKey } from "@/lib/i18n";
import type { CampaignRules } from "@/lib/admin/loyalty-campaign";
import { isCampaignKind, PROGRAMME_KINDS, emptyTier, failureKey, starFor, fieldErrorsOf, unplacedText, nextAttempt, programmeUnchanged, validateForm, type FieldError, type LoyaltyForm, type Programme, type ProgrammePatch } from "@/lib/admin/loyalty";
import { STAR_CATEGORIES, STAR_MAX_BANDS, STAR_MAX_SLABS, emptyBand, emptySlab, type BandRow, type SlabRow, type StarForm } from "@/lib/admin/loyalty-ladder";
import { Field, inputClass } from "./kit/field";
import { PairPicker, type PickOption } from "./kit/pair-picker";
import { ReasonField } from "./kit/reason-field";

/** Names for the pickers, loaded on the server. */
export interface LoyaltyRefs { nodes: Record<string, PickOption[]>; products: Record<string, PickOption[]>; failed: boolean }
const NODE_LEVELS = ["wing", "division", "territory", "zone", "route", "sub_channel"] as const;
const PRODUCT_LEVELS = ["sku", "variant", "brand", "category"] as const;

export function LoyaltyFormView({ mode, programmeId, version, initial, original, refs, backHref }: { mode: "create" | "edit"; programmeId?: number; version?: number; initial: LoyaltyForm; original?: Programme; refs: LoyaltyRefs; backHref: string }) {
  const { t, problem } = useI18n();
  const router = useRouter();
  const [f, setF] = useState<LoyaltyForm>(initial);
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [banner, setBanner] = useState<{ tone: "danger" | "success"; text: string } | null>(null);
  const [busy, setBusy] = useState(false);
  const attempt = useRef<{ key: string; uuid: string } | null>(null);
  const set = <K extends keyof LoyaltyForm>(k: K, v: LoyaltyForm[K]) => setF((s) => ({ ...s, [k]: v }));
  const setTier = (i: number, patch: Partial<LoyaltyForm["tiers"][number]>) => setF((s) => ({ ...s, tiers: s.tiers.map((x, j) => (j === i ? { ...x, ...patch } : x)) }));
  const err = (name: string): string | null => errors[name] ?? null;
  const campaign = isCampaignKind(f.kind) && f.camp ? f.camp : null;
  const setCamp = (patch: Partial<CampaignRules>) => setF((s) => (s.camp ? { ...s, camp: { ...s.camp, ...patch } } : s));
  const star: StarForm | null = f.star;
  const setStar = (patch: Partial<StarForm>) => setF((s) => (s.star ? { ...s, star: { ...s.star, ...patch } } : s));
  const setSlab = (i: number, patch: Partial<SlabRow>) => star && setStar({ slabs: star.slabs.map((x, j) => (j === i ? { ...x, ...patch } : x)) });
  const setBand = (i: number, patch: Partial<BandRow>) => star && setStar({ bands: star.bands.map((x, j) => (j === i ? { ...x, ...patch } : x)) });

  async function submit(e: React.FormEvent) {
    e.preventDefault();
    setBanner(null);
    const checked = validateForm(f, mode, "00000000-0000-4000-8000-000000000000");
    const map: Record<string, string> = {};
    for (const x of checked.errors as FieldError[]) map[x.field] = t(`loy.err.${x.code}` as MessageKey);
    setErrors(map);
    if (!checked.body || Object.keys(map).length > 0) {
      if (Object.keys(map).length > 0) setBanner({ tone: "danger", text: t("loy.form.errors_summary") });
      return;
    }
    // The server answers 400 no_change to a save that changes nothing: say so here and send nothing.
    if (mode === "edit" && original && programmeUnchanged(original, checked.body as ProgrammePatch)) {
      setBanner({ tone: "danger", text: t("loy.err.no_change") });
      return;
    }
    const { request_uuid: _drop, ...rest } = checked.body;
    void _drop;
    attempt.current = nextAttempt(attempt.current, `${mode}:${programmeId ?? ""}:${JSON.stringify(rest)}`);
    const payload = mode === "create" ? { ...rest, request_uuid: attempt.current.uuid } : { ...rest, request_uuid: attempt.current.uuid, version };
    setBusy(true);
    try {
      const res = await fetch(mode === "create" ? "/api/bff/admin/loyalty" : `/api/bff/admin/loyalty/${programmeId}`, { method: mode === "create" ? "POST" : "PATCH", headers: { "Content-Type": "application/json" }, credentials: "same-origin", body: JSON.stringify(payload) });
      const data = (await res.json().catch(() => ({}))) as { programme_id?: number } & Partial<Problem>;
      if (res.ok) {
        attempt.current = null;
        router.push(`/admin/loyalty/${mode === "create" ? data.programme_id : programmeId}?saved=${mode}`);
        router.refresh();
        return;
      }
      const { byField, rest: unplaced } = fieldErrorsOf(data.errors as { pointer: string; code: string }[] | undefined, "programme");
      setErrors(Object.fromEntries(Object.entries(byField).map(([f, c]) => [f, t(`loy.err.${c}` as MessageKey)])));
      const key = failureKey(res.status, data.code, data.errors as { pointer: string; code: string }[] | undefined, mode === "edit" ? "programme-edit" : "programme-create");
      setBanner({ tone: "danger", text: key ? t(key) : unplaced.length > 0 ? unplacedText(unplaced, (c) => t(`loy.err.${c}` as MessageKey)) : Object.keys(byField).length > 0 ? t("loy.form.errors_summary") : problem(data.code) });
    } catch {
      setBanner({ tone: "danger", text: t("error.network") });
    } finally {
      setBusy(false);
    }
  }

  return (
    <form onSubmit={submit} noValidate className="space-y-5" data-testid="loyalty-form" aria-busy={busy}>
      {banner ? <Banner tone={banner.tone} role="alert" testId="loyalty-form-banner">{banner.text}</Banner> : null}
      <section className="glass-card space-y-4 p-(--card-pad)">
        <div className="grid gap-4 md:grid-cols-2">
          <Field label={t("loy.form.kind")} htmlFor="lf-kind">
            <select id="lf-kind" value={f.kind} onChange={(ev) => { const kind = ev.target.value as LoyaltyForm["kind"]; setF((s) => ({ ...s, kind, star: starFor(kind, s.star) })); }} disabled={mode === "edit"} className={inputClass}>
              {PROGRAMME_KINDS.map((k) => <option key={k} value={k}>{t(`loy.kind.${k}` as MessageKey)}</option>)}
            </select>
          </Field>
          <Field label={t("loy.form.code")} htmlFor="lf-code" required hint={t("loy.form.code_hint")} error={err("code")}>
            <input id="lf-code" value={f.code} onChange={(ev) => set("code", ev.target.value)} disabled={mode === "edit"} maxLength={40} className={inputClass} autoComplete="off" />
          </Field>
          <Field label={t("loy.form.name_en")} htmlFor="lf-name-en" required error={err("name_en")}>
            <input id="lf-name-en" value={f.name_en} onChange={(ev) => set("name_en", ev.target.value)} maxLength={120} className={inputClass} />
          </Field>
          <Field label={t("loy.form.name_bn")} htmlFor="lf-name-bn" error={err("name_bn")}>
            <input id="lf-name-bn" value={f.name_bn} onChange={(ev) => set("name_bn", ev.target.value)} maxLength={120} className={inputClass} lang="bn" />
          </Field>
          <Field label={t("loy.form.period")} htmlFor="lf-period" hint={t("loy.form.period_hint")} error={err("period_label")}>
            <input id="lf-period" value={f.period_label} onChange={(ev) => set("period_label", ev.target.value)} maxLength={40} className={inputClass} />
          </Field>
          <span aria-hidden="true" className="hidden md:block" />
          <Field label={t("loy.form.active_from")} htmlFor="lf-from" required error={err("active_from")}>
            <input id="lf-from" type="date" value={f.active_from} onChange={(ev) => set("active_from", ev.target.value)} className={inputClass} />
          </Field>
          <Field label={t("loy.form.active_to")} htmlFor="lf-to" required error={err("active_to")}>
            <input id="lf-to" type="date" value={f.active_to} onChange={(ev) => set("active_to", ev.target.value)} className={inputClass} />
          </Field>
        </div>
      </section>

      <section className="glass-card space-y-4 p-(--card-pad)" aria-labelledby="lf-tiers-h">
        <div>
          <h2 id="lf-tiers-h" className="text-heading text-primary">{t("loy.form.tiers")}</h2>
          <p className="text-caption text-secondary">{t("loy.form.tiers_hint")}</p>
        </div>
        {err("tiers") ? <p role="alert" data-testid="error-tiers" className="text-xs font-medium text-red-700">{err("tiers")}</p> : null}
        {f.tiers.length === 0 ? <p className="text-body text-secondary" data-testid="lf-tiers-none">{t("loy.form.tiers_none")}</p> : (
          <ol className="space-y-4" data-testid="lf-tiers">
            {f.tiers.map((tier, i) => (
              <li key={i} className="space-y-3 rounded-card border border-divider p-3" data-testid={`lf-tier-${i}`}>
                <div className="flex items-center justify-between gap-2">
                  <p className="text-body-strong text-primary">{t("loy.form.tier_n", { n: i + 1 })}</p>
                  <Button type="button" variant="text" onClick={() => set("tiers", f.tiers.filter((_, j) => j !== i))} aria-label={t("loy.form.remove_tier", { n: i + 1 })}>×</Button>
                </div>
                <div className="grid gap-3 md:grid-cols-2">
                  <Field label={t("loy.form.tier_code")} htmlFor={`lf-tier-${i}-code`} required error={err(`tier.${i}.tier_code`)}>
                    <input id={`lf-tier-${i}-code`} value={tier.tier_code} onChange={(ev) => setTier(i, { tier_code: ev.target.value })} maxLength={41} className={inputClass} autoComplete="off" />
                  </Field>
                  <Field label={t("loy.form.threshold")} htmlFor={`lf-tier-${i}-threshold`} hint={t("loy.unit.std")} error={err(`tier.${i}.threshold`)}>
                    <input id={`lf-tier-${i}-threshold`} inputMode="decimal" value={tier.threshold} onChange={(ev) => setTier(i, { threshold: ev.target.value })} className={inputClass} />
                  </Field>
                  <Field label={t("loy.form.tier_label_en")} htmlFor={`lf-tier-${i}-en`} required error={err(`tier.${i}.label_en`)}>
                    <input id={`lf-tier-${i}-en`} value={tier.label_en} onChange={(ev) => setTier(i, { label_en: ev.target.value })} maxLength={80} className={inputClass} />
                  </Field>
                  <Field label={t("loy.form.tier_label_bn")} htmlFor={`lf-tier-${i}-bn`} error={err(`tier.${i}.label_bn`)}>
                    <input id={`lf-tier-${i}-bn`} value={tier.label_bn} onChange={(ev) => setTier(i, { label_bn: ev.target.value })} maxLength={80} className={inputClass} lang="bn" />
                  </Field>
                  {campaign ? (
                    <Field label={t("loy.camp.reward")} htmlFor={`lf-tier-${i}-reward`} error={err(`tier.${i}.reward`)}>
                      <input id={`lf-tier-${i}-reward`} inputMode="numeric" value={tier.reward ?? ""} onChange={(ev) => setTier(i, { reward: ev.target.value })} className={inputClass} />
                    </Field>
                  ) : null}
                </div>
              </li>
            ))}
          </ol>
        )}
        <Button type="button" variant="secondary" onClick={() => set("tiers", [...f.tiers, emptyTier()])} testId="lf-add-tier">{t("loy.form.add_tier")}</Button>
      </section>

      {campaign ? (
        <section className="glass-card space-y-4 p-(--card-pad)" aria-labelledby="lf-camp-h" data-testid="lf-camp">
          <div>
            <h2 id="lf-camp-h" className="text-heading text-primary">{t("loy.camp.heading")}</h2>
            <p className="text-caption text-secondary">{t("loy.camp.hint")}</p>
          </div>
          <div className="grid gap-4 md:grid-cols-2">
            <Field label={t("loy.camp.memo_qty")} htmlFor="lf-camp-memo" hint={t("loy.camp.memo_qty_hint")} error={err("camp.memoQty")}>
              <input id="lf-camp-memo" inputMode="numeric" value={campaign.memoQty} onChange={(ev) => setCamp({ memoQty: ev.target.value })} className={inputClass} />
            </Field>
            <Field label={t("loy.camp.memo_qty_high")} htmlFor="lf-camp-memo-high" hint={t("loy.camp.memo_qty_high_hint")} error={err("camp.memoQtyHigh")}>
              <input id="lf-camp-memo-high" inputMode="numeric" value={campaign.memoQtyHigh} onChange={(ev) => setCamp({ memoQtyHigh: ev.target.value })} className={inputClass} />
            </Field>
            <Field label={t("loy.camp.check_day")} htmlFor="lf-camp-day" hint={t("loy.camp.check_hint")} error={err("camp.checkpointDay")}>
              <input id="lf-camp-day" inputMode="numeric" value={campaign.checkpointDay} onChange={(ev) => setCamp({ checkpointDay: ev.target.value })} className={inputClass} />
            </Field>
            <Field label={t("loy.camp.check_pct")} htmlFor="lf-camp-pct" error={err("camp.checkpointPct")}>
              <input id="lf-camp-pct" inputMode="numeric" value={campaign.checkpointPct} onChange={(ev) => setCamp({ checkpointPct: ev.target.value })} className={inputClass} />
            </Field>
          </div>
          <h3 className="text-body-strong text-primary">{t("loy.camp.low_skus")}</h3>
          <PairPicker id="lf-low" value={campaign.lowSkuIds.map((id) => ({ level: "sku", id }))} onChange={(v) => setCamp({ lowSkuIds: v.map((p) => p.id) })} options={refs.products} levels={["sku"]} levelKey={(l) => `disc.plevel.${l}`} max={100} emptyText={t("loy.camp.low_none")} levelLabel={t("camp.form.product_level")} itemLabel={t("camp.form.product")} />
        </section>
      ) : null}

      {f.qualifying ? (
        <section className="glass-card space-y-4 p-(--card-pad)" aria-labelledby="lf-qual-h">
          <h2 id="lf-qual-h" className="text-heading text-primary">{t("loy.detail.qualifying")}</h2>
          <PairPicker id="lf-qual" value={f.qualifying.map((q) => ({ level: q.product_level, id: q.product_id }))} onChange={(v) => set("qualifying", v.map((p) => ({ product_level: p.level as NonNullable<LoyaltyForm["qualifying"]>[number]["product_level"], product_id: p.id })))} options={refs.products} levels={PRODUCT_LEVELS} levelKey={(l) => `disc.plevel.${l}`} max={100} emptyText={t("loy.detail.qualifying_all")} levelLabel={t("camp.form.product_level")} itemLabel={t("camp.form.product")} error={err("qualifying")} />
        </section>
      ) : null}

      {f.scope ? (
        <section className="glass-card space-y-4 p-(--card-pad)" aria-labelledby="lf-scope-h">
          <h2 id="lf-scope-h" className="text-heading text-primary">{t("loy.detail.scope")}</h2>
          <PairPicker id="lf-scope" value={f.scope.map((n) => ({ level: n.node_type, id: n.node_id }))} onChange={(v) => set("scope", v.map((p) => ({ node_type: p.level as NonNullable<LoyaltyForm["scope"]>[number]["node_type"], node_id: p.id })))} options={refs.nodes} levels={NODE_LEVELS} levelKey={(l) => `loy.node.${l}`} max={200} emptyText={t("loy.detail.scope_all")} levelLabel={t("camp.form.node_type")} itemLabel={t("loy.camp.place")} error={err("scope")} />
        </section>
      ) : null}

      {star ? (
        <section className="glass-card space-y-4 p-(--card-pad)" aria-labelledby="lf-star-h" data-testid="lf-star">
          <div>
            <h2 id="lf-star-h" className="text-heading text-primary">{t("loy.star.heading")}</h2>
            <p className="text-caption text-secondary">{t("loy.star.hint")}</p>
          </div>
          <div className="grid gap-4 md:grid-cols-2">
            <Field label={t("loy.star.divisor")} htmlFor="lf-star-divisor" error={err("star.unitDivisor")}>
              <input id="lf-star-divisor" inputMode="numeric" value={star.unitDivisor} onChange={(ev) => setStar({ unitDivisor: ev.target.value })} className={inputClass} />
            </Field>
            <Field label={t("loy.star.category")} htmlFor="lf-star-category" error={err("star.category")}>
              <select id="lf-star-category" value={star.category} onChange={(ev) => setStar({ category: ev.target.value })} className={inputClass}>
                <option value="">{t("loy.star.category_any")}</option>
                {STAR_CATEGORIES.map((c) => <option key={c} value={c}>{c}</option>)}
              </select>
            </Field>
            <Field label={t("loy.star.sku_ids")} htmlFor="lf-star-skus" error={err("star.skuIds")}>
              <IdListPicker id="lf-star-skus" kind="sku" value={star.skuIds} onChange={(v) => setStar({ skuIds: v })} className={inputClass} />
            </Field>
          </div>

          <h3 className="text-body-strong text-primary">{t("loy.star.slabs")}</h3>
          {err("star.slabs") ? <p role="alert" className="text-xs font-medium text-red-700">{err("star.slabs")}</p> : null}
          {star.slabs.length === 0 ? <p className="text-body text-secondary" data-testid="lf-star-slabs-none">{t("loy.star.none")}</p> : (
            <ol className="space-y-3" data-testid="lf-star-slabs">
              {star.slabs.map((sl, i) => (
                <li key={i} className="space-y-3 rounded-card border border-divider p-3" data-testid={`lf-slab-${i}`}>
                  <div className="flex items-center justify-between gap-2">
                    <p className="text-body-strong text-primary">{t("loy.star.slab_n", { n: i + 1 })}</p>
                    <Button type="button" variant="text" onClick={() => setStar({ slabs: star.slabs.filter((_, j) => j !== i) })} aria-label={t("loy.star.remove", { n: i + 1 })}>×</Button>
                  </div>
                  <div className="grid gap-3 md:grid-cols-3">
                    <Field label={t("loy.star.slab_label")} htmlFor={`lf-slab-${i}-label`} error={err(`star.slab.${i}.label`)}>
                      <input id={`lf-slab-${i}-label`} value={sl.label} onChange={(ev) => setSlab(i, { label: ev.target.value })} maxLength={41} className={inputClass} />
                    </Field>
                    <Field label={t("loy.star.min_pct")} htmlFor={`lf-slab-${i}-pct`} error={err(`star.slab.${i}.minPct`)}>
                      <input id={`lf-slab-${i}-pct`} inputMode="decimal" value={sl.minPct} onChange={(ev) => setSlab(i, { minPct: ev.target.value })} className={inputClass} />
                    </Field>
                    <Field label={t("loy.star.amount")} htmlFor={`lf-slab-${i}-amt`} error={err(`star.slab.${i}.amountTk`)}>
                      <input id={`lf-slab-${i}-amt`} inputMode="decimal" value={sl.amountTk} onChange={(ev) => setSlab(i, { amountTk: ev.target.value })} className={inputClass} />
                    </Field>
                  </div>
                </li>
              ))}
            </ol>
          )}
          <Button type="button" variant="secondary" aria-disabled={star.slabs.length >= STAR_MAX_SLABS || undefined} onClick={() => { if (star.slabs.length < STAR_MAX_SLABS) setStar({ slabs: [...star.slabs, emptySlab()] }); }} testId="lf-add-slab">{t("loy.star.add_slab")}</Button>

          <h3 className="text-body-strong text-primary">{t("loy.star.bands")}</h3>
          {err("star.bands") ? <p role="alert" className="text-xs font-medium text-red-700">{err("star.bands")}</p> : null}
          {star.bands.length === 0 ? <p className="text-body text-secondary" data-testid="lf-star-bands-none">{t("loy.star.none")}</p> : (
            <ol className="space-y-3" data-testid="lf-star-bands">
              {star.bands.map((b, i) => (
                <li key={i} className="space-y-3 rounded-card border border-divider p-3" data-testid={`lf-band-${i}`}>
                  <div className="flex items-center justify-between gap-2">
                    <p className="text-body-strong text-primary">{t("loy.star.band_n", { n: i + 1 })}</p>
                    <Button type="button" variant="text" onClick={() => setStar({ bands: star.bands.filter((_, j) => j !== i) })} aria-label={t("loy.star.remove", { n: i + 1 })}>×</Button>
                  </div>
                  <div className="grid gap-3 md:grid-cols-3">
                    <Field label={t("loy.star.min_pct")} htmlFor={`lf-band-${i}-pct`} error={err(`star.band.${i}.minPct`)}>
                      <input id={`lf-band-${i}-pct`} inputMode="decimal" value={b.minPct} onChange={(ev) => setBand(i, { minPct: ev.target.value })} className={inputClass} />
                    </Field>
                    <Field label={t("loy.star.band_en")} htmlFor={`lf-band-${i}-en`} error={err(`star.band.${i}.en`)}>
                      <input id={`lf-band-${i}-en`} value={b.en} onChange={(ev) => setBand(i, { en: ev.target.value })} maxLength={81} className={inputClass} />
                    </Field>
                    <Field label={t("loy.star.band_bn")} htmlFor={`lf-band-${i}-bn`} error={err(`star.band.${i}.bn`)}>
                      <input id={`lf-band-${i}-bn`} value={b.bn} onChange={(ev) => setBand(i, { bn: ev.target.value })} maxLength={81} className={inputClass} lang="bn" />
                    </Field>
                  </div>
                </li>
              ))}
            </ol>
          )}
          <Button type="button" variant="secondary" aria-disabled={star.bands.length >= STAR_MAX_BANDS || undefined} onClick={() => { if (star.bands.length < STAR_MAX_BANDS) setStar({ bands: [...star.bands, emptyBand()] }); }} testId="lf-add-band">{t("loy.star.add_band")}</Button>
        </section>
      ) : null}

      <section className="glass-card space-y-4 p-(--card-pad)">
        <ReasonField id="lf-reason" value={f.reason} onChange={(v) => set("reason", v)} error={err("reason")} />
      </section>

      <div className="flex flex-wrap items-center gap-3">
        <Button type="submit" aria-disabled={busy || undefined} testId="lf-submit">{busy ? t("loy.form.saving") : mode === "create" ? t("loy.form.save_draft") : t("loy.form.save_changes")}</Button>
        <Link href={backHref} className="text-body-strong text-accent hover:underline">{t("loy.back_detail")}</Link>
      </div>
    </form>
  );
}
