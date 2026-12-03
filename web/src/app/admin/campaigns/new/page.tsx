import Link from "next/link";
import { Forbidden } from "@/components/forbidden";
import { Banner } from "@/components/kit/banner";
import { CampaignFormView } from "@/components/admin/campaign-form";
import { PageHeading } from "@/components/admin/kit/page";
import { loadGrants } from "@/lib/admin/modules";
import { canWriteCampaigns, emptyCampaignForm } from "@/lib/admin/campaigns";
import { loadCampaignRefs, loadOfferChoices } from "@/lib/admin/campaigns-load";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { t } from "@/lib/i18n";

// Create a draft campaign (createCampaign: always a draft, row version 1).
export default async function NewCampaignPage() {
  const [session, locale] = await Promise.all([requireSession(), getLocale()]);
  const grants = await loadGrants(session.at, session.user.role);
  if (!canWriteCampaigns(session.user.role, grants)) return <Forbidden locale={locale} />;
  const [refs, offers] = await Promise.all([loadCampaignRefs(session.at), loadOfferChoices(session.at, null)]);
  return (
    <div className="space-y-4" data-testid="campaign-new-page">
      <PageHeading title={t(locale, "camp.new.title")} actions={<Link href="/admin/campaigns" className="text-body-strong text-accent hover:underline">{t(locale, "camp.back")}</Link>} />
      {refs.failed ? <Banner tone="warning" role="alert" testId="camp-refs-failed">{t(locale, "error.ref_load")}</Banner> : null}
      <CampaignFormView mode="create" initial={emptyCampaignForm()} nodes={refs.nodes} products={refs.products} offers={offers.options} offersFailed={offers.failed} backHref="/admin/campaigns" />
    </div>
  );
}
