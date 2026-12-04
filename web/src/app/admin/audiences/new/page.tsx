import Link from "next/link";
import { Forbidden } from "@/components/forbidden";
import { Banner } from "@/components/kit/banner";
import { AudienceFormView } from "@/components/admin/audience-form";
import { PageHeading } from "@/components/admin/kit/page";
import { apiClient, outcome } from "@/lib/api/client";
import { canWriteAudiences, emptyAudienceForm } from "@/lib/admin/audiences";
import { loadAudienceRefs } from "@/lib/admin/audiences-load";
import { loadGrants } from "@/lib/admin/modules";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { t } from "@/lib/i18n";

// A new audience (putAudience with If-Match "0"): published at once under the direct policy, or sent for approval.
export default async function NewAudiencePage() {
  const [session, locale] = await Promise.all([requireSession(), getLocale()]);
  const grants = await loadGrants(session.at, session.user.role);
  if (!canWriteAudiences(session.user.role, grants)) return <Forbidden locale={locale} />;
  const [loaded, catalogue] = await Promise.all([loadAudienceRefs(session.at), outcome(apiClient(session.at).GET("/v1/admin/audience-measures"))]);
  return (
    <div className="space-y-4" data-testid="audience-new-page">
      <PageHeading title={t(locale, "aud.new.title")} intro={t(locale, "aud.new.intro")} actions={<Link href="/admin/audiences" className="text-body-strong text-accent hover:underline">{t(locale, "aud.back")}</Link>} />
      {loaded.failed || !catalogue.ok ? <Banner tone="warning" role="alert" testId="aud-refs-failed">{t(locale, "aud.refs_failed")}</Banner> : null}
      <AudienceFormView mode="create" initial={emptyAudienceForm()} latestVersion={0} refs={loaded.refs} catalogue={catalogue.ok ? catalogue.data : null} backHref="/admin/audiences" />
    </div>
  );
}
