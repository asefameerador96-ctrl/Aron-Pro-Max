import Link from "next/link";
import { Forbidden } from "@/components/forbidden";
import { Banner } from "@/components/kit/banner";
import { buttonClass } from "@/components/kit/button";
import { StatusChip, type ChipTone } from "@/components/kit/chip";
import { AudienceEvidenceTable } from "@/components/admin/audience-preview";
import { Card, NextLink, PageHeading, one, qs, type SearchParams } from "@/components/admin/kit/page";
import { apiClient, outcome } from "@/lib/api/client";
import { AUDIENCE_KEY_RE, canReadAudiences, canWriteAudiences, leafSentence, leafUnits, monthLabel, refusalKey, runState, windowMonths, type AudienceVersion, type RunState } from "@/lib/admin/audiences";
import { loadAudienceRefs } from "@/lib/admin/audiences-load";
import { loadGrants } from "@/lib/admin/modules";
import { statusLabel } from "@/lib/admin/offers-view";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { formatDateTime, formatNumber, t, type MessageKey } from "@/lib/i18n";

const TONE: Record<RunState, ChipTone> = { pending: "warning", complete: "success", refused: "danger" };
const MEMBERS_PAGE = 50;

// One audience (getAudience, listAudienceMembers): the rule in plain words, the state of each version's one membership run (being calculated,
// ready, refused with the reason), the member outlets of a version with the figures that qualified them, and the programmes that name each version.
export default async function AudienceDetailPage({ params, searchParams }: { params: Promise<{ key: string }>; searchParams: Promise<SearchParams> }) {
  const [session, locale, { key }, sp] = await Promise.all([requireSession(), getLocale(), params, searchParams]);
  const grants = await loadGrants(session.at, session.user.role);
  if (!canReadAudiences(session.user.role, grants)) return <Forbidden locale={locale} />;
  const api = apiClient(session.at);
  const r = AUDIENCE_KEY_RE.test(key) ? await outcome(api.GET("/v1/admin/audiences/{key}", { params: { path: { key } } })) : null;
  const back = <Link href="/admin/audiences" className="text-body-strong text-accent hover:underline">{t(locale, "aud.back")}</Link>;
  const latest = r && r.ok ? r.data.versions[0] : undefined;
  if (!r || !r.ok || !latest) {
    const offline = r !== null && !r.ok && (r.status >= 500 || r.status === 0);
    return (
      <div className="space-y-4" data-testid="audience-missing">
        <Banner tone={offline ? "offline" : "danger"} role="alert">{t(locale, offline ? "aud.offline" : "aud.not_found")}</Banner>
        {back}
      </div>
    );
  }
  const detail = r.data;
  const wanted = Number(one(sp.v) ?? "");
  const shown: AudienceVersion = detail.versions.find((v) => v.version === wanted) ?? latest;
  const cursor = one(sp.cursor, 200);
  const [loaded, members] = await Promise.all([
    loadAudienceRefs(session.at),
    shown.run?.status === "complete" ? outcome(api.GET("/v1/admin/audiences/{key}/versions/{version}/members", { params: { path: { key, version: shown.version }, query: { limit: MEMBERS_PAGE, cursor } } })) : null,
  ]);
  const refs = loaded.refs;
  const canWrite = canWriteAudiences(session.user.role, grants);
  const saved = one(sp.saved);
  const num = (n: number) => formatNumber(locale, n);
  const nameOf = (v: AudienceVersion) => (locale === "bn" && v.label_bn ? v.label_bn : v.label_en);
  const dl = (label: string, value: string) => (
    <div className="min-w-0"><dt className="text-label text-secondary">{label}</dt><dd className="text-body text-primary [overflow-wrap:anywhere]">{value}</dd></div>
  );
  const rule = (v: AudienceVersion) => (
    <ul className="space-y-1" data-testid="audience-rule">
      {v.tree.items.map((leaf, i) => <li key={i} className="text-body-strong text-primary [overflow-wrap:anywhere]">{leafSentence(locale, leaf, v.lookback_months, refs)}</li>)}
    </ul>
  );
  /** The membership of a version in words: being calculated, refused (with the reason, and that it is final) or ready (count, window, freshness). */
  const runBlock = (v: AudienceVersion) => {
    const run = v.run;
    if (run === null) return <Banner tone="info" role="status" testId="audience-run-pending">{t(locale, "aud.run.pending_note")}</Banner>;
    if (run.status === "refused") {
      const reason = refusalKey(run.refusal_code);
      return (
        <Banner tone="danger" role="alert" testId="audience-run-refused">
          {t(locale, "aud.run.refused_note", { reason: reason ? t(locale, reason) : (run.refusal_code ?? "") })} {t(locale, "aud.run.refused_final")}
        </Banner>
      );
    }
    const months = windowMonths(run.as_of_month, v.lookback_months);
    return (
      <dl className="grid gap-4 md:grid-cols-2 lg:grid-cols-4" data-testid="audience-run-complete">
        {dl(t(locale, "aud.run.members"), t(locale, "aud.preview.count_of", { count: num(run.member_count), total: num(run.evaluated_outlets) }))}
        {dl(t(locale, "aud.run.window"), months.length > 0 ? t(locale, "aud.run.window_value", { from: monthLabel(locale, months[0]!), to: monthLabel(locale, months[months.length - 1]!) }) : monthLabel(locale, run.as_of_month))}
        {dl(t(locale, "aud.run.computed"), formatDateTime(locale, run.created_at))}
        {dl(t(locale, "aud.run.fresh"), run.watermark_at ? formatDateTime(locale, run.watermark_at) : t(locale, "aud.fresh.unknown"))}
      </dl>
    );
  };
  const state = runState(latest);
  return (
    <div className="space-y-4" data-testid="audience-detail-page">
      <PageHeading
        title={nameOf(latest)}
        caption={<StatusChip tone={TONE[state]} testId="audience-state">{t(locale, `aud.run.${state}` as MessageKey)}</StatusChip>}
        actions={<>{back}{canWrite ? <Link href={`/admin/audiences/${key}/edit`} className={buttonClass("secondary")} data-testid="audience-edit">{t(locale, "aud.new_version")}</Link> : null}</>}
      />
      {saved === "create" || saved === "version" ? <Banner tone="success" role="status" testId="audience-saved">{t(locale, saved === "create" ? "aud.saved_create" : "aud.saved_version", { n: num(latest.version) })}</Banner> : null}
      {detail.pending_approval_request_id !== null ? (
        <Banner tone="warning" role="note" testId="audience-pending-note">
          {t(locale, "aud.pending_note")}{" "}
          <Link href={`/admin/approvals/${detail.pending_approval_request_id}`} className="text-body-strong underline" data-testid="audience-pending-link">{t(locale, "aud.approval_open", { id: detail.pending_approval_request_id })}</Link>
        </Banner>
      ) : null}
      {!detail.approval_required ? <Banner tone="warning" role="note" testId="audience-direct-banner">{t(locale, "aud.direct_banner")}</Banner> : null}
      {loaded.failed ? <Banner tone="warning" role="alert" testId="aud-refs-failed">{t(locale, "aud.refs_failed")}</Banner> : null}

      <Card title={t(locale, "aud.detail.latest", { n: num(latest.version) })} testId="audience-summary">
        {rule(latest)}
        {latest.tree.items.length > 1 ? <p className="text-caption text-secondary">{t(locale, "aud.form.all_note")}</p> : null}
        <dl className="grid gap-4 md:grid-cols-2 lg:grid-cols-3">
          {dl(t(locale, "aud.form.key"), detail.key)}
          {dl(t(locale, "aud.form.label_en"), latest.label_en)}
          {dl(t(locale, "aud.form.label_bn"), latest.label_bn ?? "—")}
          {dl(t(locale, "aud.detail.published"), formatDateTime(locale, latest.created_at))}
          {dl(t(locale, "aud.detail.reason"), latest.change_reason)}
        </dl>
        {runBlock(latest)}
        <p className="text-caption text-secondary" data-testid="audience-frozen-note">{t(locale, "aud.detail.frozen_note")}</p>
      </Card>

      <Card title={t(locale, "aud.members.title", { n: num(shown.version) })} testId="audience-members" data>
        {shown.run === null ? <p className="text-body text-secondary" data-testid="audience-members-pending">{t(locale, "aud.members.pending")}</p>
          : shown.run.status === "refused" ? <p className="text-body text-secondary" data-testid="audience-members-refused">{t(locale, "aud.members.refused")}</p>
            : !members || !members.ok ? <p role="alert" className="text-body text-secondary" data-testid="audience-members-failed">{t(locale, "aud.members.failed")}</p>
              : members.data.items.length === 0 ? <p className="text-body text-secondary" data-testid="audience-members-none">{t(locale, cursor ? "aud.members.no_more" : "aud.members.none")}</p>
                : (
                  <>
                    <p className="text-caption text-secondary">{t(locale, "aud.members.hint")}</p>
                    <AudienceEvidenceTable members={members.data.items} asOfMonth={shown.run.as_of_month} units={shown.tree.items.map((leaf) => leafUnits(leaf, refs))} caption={t(locale, "aud.members.title", { n: num(shown.version) })} testId="audience-members-table" />
                    <NextLink href={members.data.next_cursor ? `/admin/audiences/${key}${qs({ v: shown.version, cursor: members.data.next_cursor })}` : null} label={t(locale, "aud.members.more")} />
                  </>
                )}
      </Card>

      <Card title={t(locale, "aud.versions.title")} testId="audience-versions" data>
        <ol className="space-y-4">
          {detail.versions.map((v) => {
            const s = runState(v);
            const offers = v.offers ?? [];
            const older = v.version !== detail.latest_version;
            return (
              <li key={v.audience_version_id} className="space-y-2 border-l-2 border-divider ps-3" data-testid="audience-version">
                <p className="flex flex-wrap items-center gap-2 text-body-strong text-primary">
                  <span>{t(locale, "aud.versions.version_n", { n: num(v.version) })}{older ? "" : ` · ${t(locale, "aud.versions.is_latest")}`} · <time dateTime={v.created_at}>{formatDateTime(locale, v.created_at)}</time></span>
                  <StatusChip tone={TONE[s]} testId={`audience-version-state-${v.version}`}>{t(locale, `aud.run.${s}` as MessageKey)}</StatusChip>
                </p>
                {older ? rule(v) : null}
                {older ? runBlock(v) : null}
                <p className="text-body text-primary [overflow-wrap:anywhere]">{t(locale, "aud.detail.reason")}: {v.change_reason}</p>
                {v.approval_request_id !== null ? <p className="text-body"><Link href={`/admin/approvals/${v.approval_request_id}`} className="text-accent underline">{t(locale, "aud.versions.approved_by", { id: v.approval_request_id })}</Link></p> : null}
                {s === "complete" && v.version !== shown.version ? <p><Link href={`/admin/audiences/${key}${qs({ v: v.version })}`} className="text-body-strong text-accent hover:underline" data-testid={`audience-version-members-${v.version}`}>{t(locale, "aud.versions.show_members")}</Link></p> : null}
                {offers.length === 0 ? <p className="text-caption text-secondary" data-testid={`audience-version-offers-none-${v.version}`}>{t(locale, "aud.versions.offers_none")}</p> : (
                  <div className="space-y-1" data-testid={`audience-version-offers-${v.version}`}>
                    <h3 className="text-label text-secondary">{t(locale, "aud.versions.offers")}</h3>
                    <ul className="space-y-1">
                      {offers.map((o) => (
                        <li key={o.offer_id} className="[overflow-wrap:anywhere]">
                          <Link href={`/admin/discounts/${o.offer_id}`} className="text-body-strong text-accent hover:underline">{o.code}</Link> · {o.title_en} · {statusLabel(locale, o.status)}
                        </li>
                      ))}
                    </ul>
                    {older ? <Banner tone="warning" role="note" testId={`audience-version-pinned-${v.version}`}>{t(locale, "aud.versions.pinned_note", { n: num(v.version) })}</Banner> : null}
                  </div>
                )}
              </li>
            );
          })}
        </ol>
      </Card>
    </div>
  );
}
