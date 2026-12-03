import Link from "next/link";
import { Forbidden } from "@/components/forbidden";
import { Banner } from "@/components/kit/banner";
import { CampaignFormView } from "@/components/admin/campaign-form";
import { PageHeading } from "@/components/admin/kit/page";
import { apiClient, outcome } from "@/lib/api/client";
import { loadGrants } from "@/lib/admin/modules";
import { campaignEditable, canWriteCampaigns, formFromCampaign } from "@/lib/admin/campaigns";
import { loadCampaignRefs, loadOfferChoices } from "@/lib/admin/campaigns-load";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { t } from "@/lib/i18n";

// Edit a draft campaign: each save is a new row version (updateCampaign, If-Match). Only a draft can be edited (409 otherwise): clone it instead.
export default async function EditCampaignPage({ params }: { params: Promise<{ id: string }> }) {
  const [session, locale, { id }] = await Promise.all([requireSession(), getLocale(), params]);
  const grants = await loadGrants(session.at, session.user.role);
  if (!canWriteCampaigns(session.user.role, grants)) return <Forbidden locale={locale} />;
  const back = `/admin/campaigns/${id}`;
  const r = /^\d{1,15}$/.test(id) ? await outcome(apiClient(session.at).GET("/v1/admin/campaigns/{id}", { params: { path: { id: Number(id) } } })) : null;
  if (!r || !r.ok) {
    const offline = r !== null && (r.status >= 500 || r.status === 0);
    return <Banner tone={offline ? "offline" : "danger"} role="alert" testId="campaign-missing">{t(locale, offline ? "camp.offline" : "camp.not_found")} <Link href="/admin/campaigns" className="underline">{t(locale, "camp.back")}</Link></Banner>;
  }
  const c = r.data;
  if (!campaignEditable(c.status)) {
    return <Banner tone="warning" role="alert" testId="campaign-not-draft">{t(locale, "camp.draft_only")} <Link href={back} className="underline">{t(locale, "camp.back_detail")}</Link></Banner>;
  }
  const [refs, offers] = await Promise.all([loadCampaignRefs(session.at), loadOfferChoices(session.at, c)]);
  const etag = r.response.headers.get("etag")?.match(/\d+/)?.[0];
  const version = etag ? Number(etag) : c.version;
  const form = formFromCampaign(c);
  return (
    <div className="space-y-4" data-testid="campaign-edit-page">
      <PageHeading title={t(locale, "camp.edit.title", { code: c.code })} actions={<Link href={back} className="text-body-strong text-accent hover:underline">{t(locale, "camp.back_detail")}</Link>} />
      {refs.failed ? <Banner tone="warning" role="alert" testId="camp-refs-failed">{t(locale, "error.ref_load")}</Banner> : null}
      <CampaignFormView mode="edit" campaignId={c.id} version={version} initial={form} original={form} nodes={refs.nodes} products={refs.products} offers={offers.options} offersFailed={offers.failed} backHref={back} />
    </div>
  );
}
