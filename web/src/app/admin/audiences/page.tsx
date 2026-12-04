import Link from "next/link";
import { Forbidden } from "@/components/forbidden";
import { Banner } from "@/components/kit/banner";
import { buttonClass } from "@/components/kit/button";
import { StatusChip, type ChipTone } from "@/components/kit/chip";
import { DataTable, type Column } from "@/components/admin/kit/data-table";
import { NextLink, PageHeading, one, qs, type SearchParams } from "@/components/admin/kit/page";
import { apiClient, outcome } from "@/lib/api/client";
import { canReadAudiences, canWriteAudiences, leafSentence, runState, type AudienceListItem, type RunState } from "@/lib/admin/audiences";
import { loadAudienceRefs } from "@/lib/admin/audiences-load";
import { loadGrants } from "@/lib/admin/modules";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { formatNumber, t, type MessageKey } from "@/lib/i18n";

const PAGE = 25;
const TONE: Record<RunState, ChipTone> = { pending: "warning", complete: "success", refused: "danger" };

// Outlet audiences (lane audience-rules; listAudiences): one row per audience with its latest version, the state of that version's membership
// and any change waiting for approval. The list has no search: audiences are few and are ordered by key.
export default async function AudiencesPage({ searchParams }: { searchParams: Promise<SearchParams> }) {
  const [session, locale, sp] = await Promise.all([requireSession(), getLocale(), searchParams]);
  const grants = await loadGrants(session.at, session.user.role);
  if (!canReadAudiences(session.user.role, grants)) return <Forbidden locale={locale} />;
  const canWrite = canWriteAudiences(session.user.role, grants);
  const cursor = one(sp.cursor, 200);
  const [r, loaded] = await Promise.all([outcome(apiClient(session.at).GET("/v1/admin/audiences", { params: { query: { limit: PAGE, cursor } } })), loadAudienceRefs(session.at)]);
  const refs = loaded.refs;
  const columns: Column<AudienceListItem>[] = [
    {
      key: "label", header: t(locale, "aud.col.name"),
      render: (a) => (
        <>
          <Link href={`/admin/audiences/${a.key}`} className="text-body-strong text-accent hover:underline" data-testid={`audience-link-${a.key}`}>{locale === "bn" && a.version.label_bn ? a.version.label_bn : a.version.label_en}</Link>
          <span className="block text-caption text-secondary">{a.key}</span>
        </>
      ),
    },
    {
      key: "rule", header: t(locale, "aud.col.rule"),
      render: (a) => (
        <ul className="space-y-1">
          {a.version.tree.items.map((leaf, i) => <li key={i} className="[overflow-wrap:anywhere]">{leafSentence(locale, leaf, a.version.lookback_months, refs)}</li>)}
        </ul>
      ),
    },
    { key: "version", header: t(locale, "aud.col.version"), align: "right", render: (a) => formatNumber(locale, a.latest_version) },
    {
      key: "state", header: t(locale, "aud.col.state"),
      render: (a) => {
        const state = runState(a.version);
        return (
          <div className="space-y-1">
            <StatusChip tone={TONE[state]} testId={`audience-state-${a.key}`}>{t(locale, `aud.run.${state}` as MessageKey)}</StatusChip>
            {a.pending_approval_request_id !== null ? <Link href={`/admin/approvals/${a.pending_approval_request_id}`} className="block text-caption text-accent underline" data-testid={`audience-pending-${a.key}`}>{t(locale, "aud.pending_change")}</Link> : null}
          </div>
        );
      },
    },
    { key: "members", header: t(locale, "aud.col.members"), align: "right", render: (a) => (a.version.run?.status === "complete" ? formatNumber(locale, a.version.run.member_count) : "—") },
  ];
  return (
    <div className="space-y-4" data-testid="audiences-page">
      <PageHeading title={t(locale, "aud.title")} intro={t(locale, "aud.intro")} actions={canWrite ? <Link href="/admin/audiences/new" className={buttonClass("primary")} data-testid="audience-new">{t(locale, "aud.new")}</Link> : undefined} />
      <Banner tone="info" role="note" testId="audience-release-note">{t(locale, "aud.release_note")}</Banner>
      {!r.ok ? (
        <Banner tone={r.status >= 500 || r.status === 0 ? "offline" : "danger"} role="alert" testId="audiences-error" action={<Link href={`/admin/audiences${qs({ cursor })}`} className="text-body-strong underline">{t(locale, "aud.reload")}</Link>}>
          {t(locale, r.status >= 500 || r.status === 0 ? "aud.offline" : "aud.error_load")}
        </Banner>
      ) : (
        <>
          {!r.data.approval_required ? <Banner tone="warning" role="note" testId="audience-direct-banner">{t(locale, "aud.direct_banner")}</Banner> : null}
          {loaded.failed ? <Banner tone="warning" role="alert" testId="aud-refs-failed">{t(locale, "aud.refs_failed")}</Banner> : null}
          <DataTable columns={columns} rows={r.data.items} rowKey={(a) => a.key} empty={t(locale, "aud.empty")} caption={t(locale, "aud.title")} />
          <NextLink href={r.data.next_cursor ? `/admin/audiences${qs({ cursor: r.data.next_cursor })}` : null} label={t(locale, "aud.next_page")} />
        </>
      )}
    </div>
  );
}
