import Link from "next/link";
import { Forbidden } from "@/components/forbidden";
import { Banner } from "@/components/kit/banner";
import { AudienceFormView } from "@/components/admin/audience-form";
import { PageHeading } from "@/components/admin/kit/page";
import { apiClient, outcome } from "@/lib/api/client";
import { AUDIENCE_KEY_RE, canWriteAudiences, formFromVersion } from "@/lib/admin/audiences";
import { loadAudienceRefs } from "@/lib/admin/audiences-load";
import { loadGrants } from "@/lib/admin/modules";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { t } from "@/lib/i18n";

// The next version of an audience (putAudience with If-Match = the latest version read). A version is never edited: the form starts from the
// latest one and a save appends a new version with its own, new membership. Programmes that name an earlier version keep it.
export default async function EditAudiencePage({ params }: { params: Promise<{ key: string }> }) {
  const [session, locale, { key }] = await Promise.all([requireSession(), getLocale(), params]);
  const grants = await loadGrants(session.at, session.user.role);
  if (!canWriteAudiences(session.user.role, grants)) return <Forbidden locale={locale} />;
  const api = apiClient(session.at);
  const r = AUDIENCE_KEY_RE.test(key) ? await outcome(api.GET("/v1/admin/audiences/{key}", { params: { path: { key } } })) : null;
  const latest = r && r.ok ? r.data.versions[0] : undefined;
  if (!r || !r.ok || !latest) {
    const offline = r !== null && !r.ok && (r.status >= 500 || r.status === 0);
    return <Banner tone={offline ? "offline" : "danger"} role="alert" testId="audience-missing">{t(locale, offline ? "aud.offline" : "aud.not_found")} <Link href="/admin/audiences" className="underline">{t(locale, "aud.back")}</Link></Banner>;
  }
  const back = `/admin/audiences/${key}`;
  const [loaded, catalogue] = await Promise.all([loadAudienceRefs(session.at), outcome(api.GET("/v1/admin/audience-measures"))]);
  const etag = r.response.headers.get("etag")?.match(/\d+/)?.[0];
  const latestVersion = etag ? Number(etag) : r.data.latest_version;
  return (
    <div className="space-y-4" data-testid="audience-edit-page">
      <PageHeading title={t(locale, "aud.edit.title", { name: locale === "bn" && latest.label_bn ? latest.label_bn : latest.label_en })} intro={t(locale, "aud.edit.intro")} actions={<Link href={back} className="text-body-strong text-accent hover:underline">{t(locale, "aud.back_detail")}</Link>} />
      {r.data.pending_approval_request_id !== null ? (
        <Banner tone="warning" role="note" testId="audience-pending-note">
          {t(locale, "aud.pending_note")}{" "}
          <Link href={`/admin/approvals/${r.data.pending_approval_request_id}`} className="text-body-strong underline">{t(locale, "aud.approval_open", { id: r.data.pending_approval_request_id })}</Link>
        </Banner>
      ) : null}
      {loaded.failed || !catalogue.ok ? <Banner tone="warning" role="alert" testId="aud-refs-failed">{t(locale, "aud.refs_failed")}</Banner> : null}
      <AudienceFormView mode="version" initial={formFromVersion(latest, loaded.refs)} original={{ label_en: latest.label_en, label_bn: latest.label_bn, tree: latest.tree, lookback_months: latest.lookback_months }} latestVersion={latestVersion} refs={loaded.refs} catalogue={catalogue.ok ? catalogue.data : null} backHref={back} />
    </div>
  );
}
