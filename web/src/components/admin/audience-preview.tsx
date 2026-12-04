"use client";
// The inline preview of an audience rule (lane audience-rules; previewAudience) and the table of the figures that qualified each outlet. The server
// counts the outlets the rule selects NOW over the active outlets and answers a sample of at most 50 with the quantity of each month; nothing is
// stored and nothing binds a later save to it. This component never judges a rule itself: it shows the answer, in the unit the rule was typed in.
import { useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import { Banner } from "@/components/kit/banner";
import { Button } from "@/components/kit/button";
import type { Problem } from "@/contract/types";
import { audienceErrorKey, evidenceFigures, figureUnitWord, monthLabel, RULE_WIDE_CODES, windowMonths, type AudienceMember, type AudiencePreview, type AudiencePreviewRequest, type LeafUnits } from "@/lib/admin/audiences";
import { TableScroll } from "./kit/table-scroll";

/** The members with their figures: one row per outlet and condition, a column per month of the window (oldest first) and the total. */
export function AudienceEvidenceTable({ members, asOfMonth, units, caption, testId = "audience-evidence" }: { members: readonly AudienceMember[]; asOfMonth: string; units: readonly LeafUnits[]; caption: string; testId?: string }) {
  const { t, locale, number } = useI18n();
  const n = members[0]?.evidence.n ?? 0;
  const months = windowMonths(asOfMonth, n);
  const many = (members[0]?.evidence.leaves.length ?? 0) > 1;
  const th = "whitespace-nowrap px-3 text-label text-secondary";
  return (
    <TableScroll className="glass-data max-h-[28rem] min-h-0 text-primary focus-visible:outline-(length:--focus-w) focus-visible:outline-offset-2 outline-focus" tabIndex={0} role="region" aria-label={caption}>
      <table className="min-w-full text-table" data-testid={testId}>
        <caption className="sr-only">{caption}</caption>
        <thead>
          <tr>
            <th scope="col" className={`${th} text-start`}>{t("aud.ev.outlet")}</th>
            {many ? <th scope="col" className={`${th} text-start`}>{t("aud.ev.condition")}</th> : null}
            {Array.from({ length: n }, (_, j) => (
              <th key={j} scope="col" className={`${th} text-end`}>{months[j] ? monthLabel(locale, months[j], "short") : t("aud.ev.month_n", { n: number(j + 1) })}</th>
            ))}
            <th scope="col" className={`${th} text-end`}>{t("aud.ev.total")}</th>
            <th scope="col" className={`${th} text-start`}>{t("aud.ev.unit")}</th>
          </tr>
        </thead>
        <tbody>
          {members.flatMap((m) =>
            m.evidence.leaves.map((leaf, k) => {
              const f = evidenceFigures(leaf, units[leaf.i] ?? { entry: null, display: null });
              return (
                <tr key={`${m.outlet_id}:${leaf.i}`} data-testid="audience-evidence-row">
                  <td className="px-3 py-2 align-top text-start">{k === 0 ? t("aud.ev.outlet_id", { id: m.outlet_id }) : ""}</td>
                  {many ? <td className="px-3 py-2 align-top text-start">{t("aud.ev.condition_n", { n: number(leaf.i + 1) })}</td> : null}
                  {f.months.map((v, j) => <td key={j} className="px-3 py-2 align-top text-end tabular-nums">{number(v)}</td>)}
                  <td className="px-3 py-2 align-top text-end text-body-strong tabular-nums">{number(f.total)}</td>
                  <td className="px-3 py-2 align-top text-start text-secondary">{figureUnitWord(locale, f.unit)}</td>
                </tr>
              );
            }),
          )}
        </tbody>
      </table>
    </TableScroll>
  );
}

/** `request` builds the preview request from the form as it stands (null = the form shows its own field errors); `units` are the units of the
 *  form's conditions, in order. `initial` shows a stored answer (tests). */
export function AudiencePreviewPanel({ request, units, initial }: { request: () => AudiencePreviewRequest | null; units: readonly LeafUnits[]; initial?: AudiencePreview }) {
  const { t, problem, locale, number, dateTime } = useI18n();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [result, setResult] = useState<AudiencePreview | null>(initial ?? null);
  // the units of the rule the answer belongs to (the form may change after a preview)
  const [shownUnits, setShownUnits] = useState<readonly LeafUnits[]>(units);

  async function run() {
    const body = request();
    if (!body) {
      setResult(null);
      setError(t("aud.preview.fix_first"));
      return;
    }
    setError(null);
    setBusy(true);
    try {
      const res = await fetch("/api/bff/admin/audiences/preview", { method: "POST", headers: { "Content-Type": "application/json" }, credentials: "same-origin", body: JSON.stringify(body) });
      const data = (await res.json().catch(() => ({}))) as Partial<AudiencePreview> & Partial<Problem>;
      if (res.ok) {
        setShownUnits(units);
        setResult(data as AudiencePreview);
      } else {
        setResult(null);
        const wide = ((data.errors ?? []) as { code?: string }[]).find((e) => RULE_WIDE_CODES.includes(e.code ?? ""));
        const first = ((data.errors ?? []) as { code?: string }[])[0];
        setError(wide ? t(audienceErrorKey(wide.code)) : first?.code ? t(audienceErrorKey(first.code)) : problem(data.code));
      }
    } catch {
      setError(t("error.network"));
    } finally {
      setBusy(false);
    }
  }

  const months = result ? windowMonths(result.as_of_month, result.sample[0]?.evidence.n ?? 0) : [];
  return (
    <section className="glass-card space-y-4 p-(--card-pad)" aria-labelledby="aud-preview-h" data-testid="audience-preview">
      <div>
        <h2 id="aud-preview-h" className="text-heading text-primary">{t("aud.preview.heading")}</h2>
        <p className="text-caption text-secondary">{t("aud.preview.intro")}</p>
      </div>
      <Button type="button" variant="secondary" onClick={() => void run()} aria-disabled={busy || undefined} testId="audience-preview-run">{busy ? t("aud.preview.running") : t("aud.preview.run")}</Button>
      {error ? <Banner tone="danger" role="alert" testId="audience-preview-error">{error}</Banner> : null}
      {result ? (
        <div className="space-y-3" data-testid="audience-preview-result" aria-live="polite">
          <p className="text-numeral text-primary tabular-nums" data-testid="audience-preview-count">{number(result.member_count)}</p>
          <p className="text-body text-primary">{t("aud.preview.count_of", { count: number(result.member_count), total: number(result.evaluated_outlets) })}</p>
          <p className="text-caption text-secondary" data-testid="audience-preview-window">
            {months.length > 0 ? t("aud.preview.window", { from: monthLabel(locale, months[0]!), to: monthLabel(locale, months[months.length - 1]!) }) : t("aud.preview.as_of", { month: monthLabel(locale, result.as_of_month) })}{" "}
            {result.watermark_at ? t("aud.fresh.at", { at: dateTime(result.watermark_at) }) : t("aud.fresh.unknown")}
          </p>
          {result.member_count === 0 ? <p className="text-body text-secondary" data-testid="audience-preview-none">{t("aud.preview.none")}</p> : (
            <>
              <h3 className="text-label text-secondary">{result.member_count > result.sample.length ? t("aud.preview.sample_first", { n: number(result.sample.length) }) : t("aud.preview.sample_all")}</h3>
              <AudienceEvidenceTable members={result.sample} asOfMonth={result.as_of_month} units={shownUnits} caption={t("aud.preview.sample_caption")} testId="audience-preview-sample" />
            </>
          )}
          <p className="text-caption text-secondary">{t("aud.preview.not_binding")}</p>
        </div>
      ) : null}
    </section>
  );
}
