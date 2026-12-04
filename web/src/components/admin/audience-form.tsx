"use client";
// The audience form (lane audience-rules; putAudience): a new audience (its key is typed, If-Match 0) or the next version of one (If-Match = the
// latest version read). A rule is a short list of conditions that must ALL hold, each a choice from the fixed catalogue: there is no expression
// field. Quantities are typed in the unit the field counts in (packets, boxes, dozens for chosen products; sticks or pieces for a brand) and sent
// as base units. One request_uuid per submission, kept for a retry of the same body. The API repeats every rule and decides whether the version
// is published at once or waits for approval.
import { useMemo, useRef, useState } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useI18n } from "@/components/i18n-provider";
import { Banner } from "@/components/kit/banner";
import { Button } from "@/components/kit/button";
import type { Problem } from "@/contract/types";
import type { MessageKey } from "@/lib/i18n";
import {
  AUDIENCE_MEASURES, AUDIENCE_MODES, DEFAULT_LIMITS, LABEL_MAX, RULE_WIDE_CODES, audienceErrorKey, audienceField, emptyLeaf, entryUnitWord, leafSentence, leafThresholdBase, leafUnits, nextAttempt, reunitLeaf,
  ruleOfForm, sameContent, validateAudienceForm, type AudienceForm, type AudienceLeafForm, type AudienceMeasureCatalogue, type AudienceRefs, type AudienceVersion, type AudienceWriteResult, type FieldError,
} from "@/lib/admin/audiences";
import { qtyText } from "@/lib/admin/offers-view";
import { AudiencePreviewPanel } from "./audience-preview";
import { Field, inputClass } from "./kit/field";
import { ReasonField } from "./kit/reason-field";

type Original = Pick<AudienceVersion, "label_en" | "label_bn" | "tree" | "lookback_months">;

export function AudienceFormView({ mode, initial, original, latestVersion, refs, catalogue, backHref }: { mode: "create" | "version"; initial: AudienceForm; original?: Original; latestVersion: number; refs: AudienceRefs; catalogue: AudienceMeasureCatalogue | null; backHref: string }) {
  const { t, problem, locale, number } = useI18n();
  const router = useRouter();
  const [f, setF] = useState<AudienceForm>(initial);
  const [picks, setPicks] = useState<Record<number, string>>({});
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [banner, setBanner] = useState<{ tone: "danger" | "success"; text: string } | null>(null);
  const [pending, setPending] = useState<number | null | undefined>(undefined); // the approval request a save is waiting on (null = unknown id)
  const [busy, setBusy] = useState(false);
  const attempt = useRef<{ key: string; uuid: string } | null>(null);
  const limits = catalogue ?? DEFAULT_LIMITS;
  const measures = catalogue ? AUDIENCE_MEASURES.filter((m) => catalogue.measures.some((x) => x.code === m)) : AUDIENCE_MEASURES;
  const modesOf = (measure: string) => AUDIENCE_MODES.filter((m) => catalogue?.measures.find((x) => x.code === measure)?.modes.includes(m) ?? true);
  const set = <K extends keyof AudienceForm>(k: K, v: AudienceForm[K]) => setF((s) => ({ ...s, [k]: v }));
  const setLeaf = (i: number, change: (leaf: AudienceLeafForm) => AudienceLeafForm) => setF((s) => ({ ...s, leaves: s.leaves.map((leaf, k) => (k === i ? change(leaf) : leaf)) }));
  const units = useMemo(() => f.leaves.map((leaf) => leafUnits(leaf, refs)), [f.leaves, refs]);
  const lookback = /^[0-9]+$/.test(f.lookback) ? Number(f.lookback) : 0;

  const showErrors = (errs: readonly FieldError[]) => {
    const map: Record<string, string> = {};
    for (const e of errs) map[e.field] ??= t(`aud.err.${e.code}` as MessageKey);
    setErrors(map);
    return Object.keys(map).length;
  };

  /** The preview request of the rule as it stands; the rule's own field errors show when it is not complete. */
  const previewRequest = () => {
    const rule = ruleOfForm(f, refs, limits);
    showErrors(rule.errors);
    return rule.body;
  };

  async function submit(e: React.FormEvent) {
    e.preventDefault();
    setBanner(null);
    const { errors: errs, body } = validateAudienceForm(f, refs, mode, limits);
    if (showErrors(errs) > 0 || !body) return;
    if (mode === "version" && original && sameContent(body, original)) {
      setBanner({ tone: "danger", text: t("aud.err.no_change") });
      return;
    }
    const key = `${mode}:${f.key}:${JSON.stringify(body)}`;
    attempt.current = nextAttempt(attempt.current, key);
    const uuid = attempt.current.uuid;
    setBusy(true);
    try {
      const url = mode === "create" ? "/api/bff/admin/audiences" : `/api/bff/admin/audiences/${encodeURIComponent(f.key)}`;
      const payload = mode === "create" ? { ...body, key: f.key, request_uuid: uuid } : { ...body, version: latestVersion, request_uuid: uuid };
      const res = await fetch(url, { method: mode === "create" ? "POST" : "PUT", headers: { "Content-Type": "application/json" }, credentials: "same-origin", body: JSON.stringify(payload) });
      const data = (await res.json().catch(() => ({}))) as Partial<AudienceWriteResult> & Partial<Problem>;
      if (res.ok) {
        if (data.status === "pending_approval") {
          // nothing is stored until the last approval: stay here and say so (a new key has no page yet)
          setPending(data.approval_request_id ?? null);
          return;
        }
        attempt.current = null;
        router.push(`/admin/audiences/${encodeURIComponent(f.key)}?saved=${mode}`);
        router.refresh();
        return;
      }
      const list = (data.errors ?? []) as { pointer: string; code?: string }[];
      const serverErrors: Record<string, string> = {};
      for (const pe of list) {
        if (RULE_WIDE_CODES.includes(pe.code ?? "")) continue;
        serverErrors[audienceField(pe.pointer)] ??= t(audienceErrorKey(pe.code));
      }
      setErrors(serverErrors);
      const wide = list.find((pe) => RULE_WIDE_CODES.includes(pe.code ?? ""));
      setBanner({ tone: "danger", text: wide ? t(audienceErrorKey(wide.code)) : res.status === 412 ? t("aud.err.stale") : res.status === 409 ? t("aud.err.conflict") : problem(data.code) });
    } catch {
      setBanner({ tone: "danger", text: t("error.network") });
    } finally {
      setBusy(false);
    }
  }

  const optionsOf = (leaf: AudienceLeafForm) => (leaf.measure === "sku_qty" ? refs.skus : refs.brands).filter((o) => !leaf.ids.includes(o.id));
  const nameOf = (leaf: AudienceLeafForm, id: number): string => (leaf.measure === "sku_qty" ? refs.skus : refs.brands).find((o) => o.id === id)?.label ?? `#${id}`;
  const addId = (i: number) => {
    const id = Number(picks[i] ?? "");
    if (!id) return;
    setLeaf(i, (leaf) => (leaf.ids.includes(id) || leaf.ids.length >= limits.max_ids ? leaf : reunitLeaf(leaf, { ...leaf, ids: [...leaf.ids, id] }, refs)));
    setPicks((p) => ({ ...p, [i]: "" }));
  };

  if (pending !== undefined) {
    return (
      <div className="space-y-4" data-testid="audience-pending">
        <Banner tone="success" role="status" testId="audience-pending-banner">
          {t("aud.saved_pending")}{" "}
          {pending !== null ? <Link href={`/admin/approvals/${pending}`} className="text-body-strong underline" data-testid="audience-pending-link">{t("aud.approval_open", { id: pending })}</Link> : null}
        </Banner>
        <Link href={backHref} className="text-body-strong text-accent hover:underline">{t("aud.back")}</Link>
      </div>
    );
  }

  return (
    <form onSubmit={submit} noValidate className="space-y-5" data-testid="audience-form" aria-busy={busy}>
      {banner ? <Banner tone={banner.tone} role="alert" testId="audience-form-banner">{banner.text}</Banner> : null}
      <section className="glass-card space-y-4 p-(--card-pad)">
        <div className="grid gap-4 md:grid-cols-2">
          <Field label={t("aud.form.label_en")} htmlFor="af-label-en" required hint={t("aud.form.label_hint")} error={errors.label_en}>
            <input id="af-label-en" value={f.label_en} onChange={(ev) => set("label_en", ev.target.value)} maxLength={LABEL_MAX} className={inputClass} />
          </Field>
          <Field label={t("aud.form.label_bn")} htmlFor="af-label-bn" error={errors.label_bn}>
            <input id="af-label-bn" value={f.label_bn} onChange={(ev) => set("label_bn", ev.target.value)} maxLength={LABEL_MAX} className={inputClass} lang="bn" />
          </Field>
          <Field label={t("aud.form.key")} htmlFor="af-key" required={mode === "create"} hint={mode === "create" ? t("aud.form.key_hint") : t("aud.form.key_fixed")} error={errors.key}>
            <input id="af-key" value={f.key} onChange={(ev) => set("key", ev.target.value)} disabled={mode === "version"} maxLength={40} className={inputClass} autoComplete="off" autoCapitalize="none" spellCheck={false} />
          </Field>
        </div>
      </section>

      <section className="glass-card space-y-4 p-(--card-pad)" aria-labelledby="af-rule-h">
        <div>
          <h2 id="af-rule-h" className="text-heading text-primary">{t("aud.form.rule")}</h2>
          <p className="text-caption text-secondary">{t("aud.form.rule_hint")}</p>
        </div>
        <Field label={t("aud.form.lookback")} htmlFor="af-lookback" required hint={t("aud.form.lookback_hint")} error={errors.lookback}>
          <select id="af-lookback" value={f.lookback} onChange={(ev) => set("lookback", ev.target.value)} className={inputClass}>
            {Array.from({ length: limits.max_lookback_months }, (_, k) => k + 1).map((n) => (
              <option key={n} value={String(n)}>{n === 1 ? t("aud.form.lookback_one") : t("aud.form.lookback_n", { n: number(n) })}</option>
            ))}
          </select>
        </Field>
        {errors.leaves ? <p role="alert" data-testid="error-leaves" className="text-xs font-medium text-red-700">{errors.leaves}</p> : null}
        <ol className="space-y-4" data-testid="af-leaves">
          {f.leaves.map((leaf, i) => {
            const u = units[i] ?? { entry: null, display: null };
            const base = leafThresholdBase(leaf, refs);
            const complete = leaf.ids.length > 0 && base !== null && lookback >= 1;
            const unitWord = entryUnitWord(locale, u, leaf.inBase);
            return (
              <li key={i} className="space-y-3 rounded-card border border-divider p-4" data-testid={`af-leaf-${i}`}>
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <h3 className="text-label text-secondary">{t("aud.form.condition_n", { n: number(i + 1) })}</h3>
                  {f.leaves.length > 1 ? <Button type="button" variant="text" onClick={() => { setF((s) => ({ ...s, leaves: s.leaves.filter((_, k) => k !== i) })); setPicks({}); }} testId={`af-leaf-remove-${i}`}>{t("aud.form.condition_remove")}</Button> : null}
                </div>
                <div className="grid gap-3 md:grid-cols-2">
                  <Field label={t("aud.form.measure")} htmlFor={`af-measure-${i}`}>
                    <select id={`af-measure-${i}`} value={leaf.measure} onChange={(ev) => { setLeaf(i, (x) => reunitLeaf(x, { ...x, measure: ev.target.value as AudienceLeafForm["measure"], ids: [] }, refs)); setPicks((p) => ({ ...p, [i]: "" })); }} className={inputClass}>
                      {measures.map((m) => <option key={m} value={m}>{t(`aud.measure.${m}` as MessageKey)}</option>)}
                    </select>
                  </Field>
                  <Field label={t("aud.form.mode")} htmlFor={`af-mode-${i}`}>
                    <select id={`af-mode-${i}`} value={leaf.mode} onChange={(ev) => setLeaf(i, (x) => ({ ...x, mode: ev.target.value as AudienceLeafForm["mode"] }))} className={inputClass}>
                      {modesOf(leaf.measure).map((m) => <option key={m} value={m}>{t(`aud.mode.${m}` as MessageKey)}</option>)}
                    </select>
                  </Field>
                </div>
                <div className="space-y-2">
                  {leaf.ids.length === 0 ? <p className="text-body text-secondary" data-testid={`af-ids-none-${i}`}>{t(leaf.measure === "sku_qty" ? "aud.form.ids_none_sku" : "aud.form.ids_none_brand")}</p> : (
                    <ul className="space-y-1" data-testid={`af-ids-${i}`}>
                      {leaf.ids.map((id) => (
                        <li key={id} className="flex items-center justify-between gap-2 [overflow-wrap:anywhere]">
                          <span>{nameOf(leaf, id)}</span>
                          <Button type="button" variant="text" onClick={() => setLeaf(i, (x) => reunitLeaf(x, { ...x, ids: x.ids.filter((v) => v !== id) }, refs))} aria-label={t("disc.form.remove", { name: nameOf(leaf, id) })}>×</Button>
                        </li>
                      ))}
                    </ul>
                  )}
                  {leaf.ids.length > 1 ? <p className="text-caption text-secondary">{t("aud.form.ids_summed")}</p> : null}
                  <div className="grid items-end gap-3 md:grid-cols-[1fr_auto]">
                    <Field label={t(leaf.measure === "sku_qty" ? "aud.form.pick_sku" : "aud.form.pick_brand")} htmlFor={`af-pick-${i}`} required error={errors[`leaves.${i}.ids`]}>
                      <select id={`af-pick-${i}`} value={picks[i] ?? ""} onChange={(ev) => setPicks((p) => ({ ...p, [i]: ev.target.value }))} className={inputClass}>
                        <option value="">{t("disc.form.pick")}</option>
                        {optionsOf(leaf).map((o) => <option key={o.id} value={String(o.id)}>{o.label}</option>)}
                      </select>
                    </Field>
                    <Button type="button" variant="secondary" onClick={() => addId(i)} testId={`af-add-id-${i}`}>{t("disc.form.add")}</Button>
                  </div>
                </div>
                <Field label={t("aud.form.threshold", { unit: unitWord })} htmlFor={`af-threshold-${i}`} required hint={base !== null && u.display && u.display.packFactor > 1 ? qtyText(locale, base, u.display) : leaf.measure === "brand_qty" ? t("aud.form.threshold_brand_hint") : undefined} error={errors[`leaves.${i}.threshold`]}>
                  <input id={`af-threshold-${i}`} inputMode="numeric" value={leaf.threshold} onChange={(ev) => setLeaf(i, (x) => ({ ...x, threshold: ev.target.value }))} className={inputClass} />
                </Field>
                {complete ? (
                  <p className="text-body-strong text-primary [overflow-wrap:anywhere]" data-testid={`af-sentence-${i}`}>
                    {leafSentence(locale, { measure: leaf.measure, ids: leaf.ids, mode: leaf.mode, threshold: base }, lookback, refs)}
                  </p>
                ) : null}
              </li>
            );
          })}
        </ol>
        {f.leaves.length > 1 ? <p className="text-caption text-secondary" data-testid="af-all-note">{t("aud.form.all_note")}</p> : null}
        {f.leaves.length < limits.max_leaves ? <Button type="button" variant="secondary" onClick={() => set("leaves", [...f.leaves, emptyLeaf()])} testId="af-add-leaf">{t("aud.form.condition_add")}</Button> : null}
      </section>

      <AudiencePreviewPanel request={previewRequest} units={units} />

      <section className="glass-card space-y-4 p-(--card-pad)">
        <p className="text-caption text-secondary" data-testid="af-frozen-note">{t("aud.form.frozen_note")}</p>
        <ReasonField id="af-reason" value={f.reason} onChange={(v) => set("reason", v)} error={errors.reason} />
      </section>

      <div className="flex flex-wrap items-center gap-3">
        <Button type="submit" aria-disabled={busy || undefined} testId="af-submit">{busy ? t("aud.saving") : mode === "create" ? t("aud.save_create") : t("aud.save_version")}</Button>
        <Link href={backHref} className="text-body-strong text-accent hover:underline">{t("aud.back")}</Link>
      </div>
    </form>
  );
}
