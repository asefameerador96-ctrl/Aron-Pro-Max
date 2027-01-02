import Link from "next/link";
import { Forbidden } from "@/components/forbidden";
import { Banner } from "@/components/kit/banner";
import { OfferLadderBuilder } from "@/components/admin/offer-ladder-builder";
import { emptyLadderDraft } from "@/lib/admin/offer-scheme";
import { PageHeading } from "@/components/admin/kit/page";
import { apiClient, outcome } from "@/lib/api/client";
import { loadGrants } from "@/lib/admin/modules";
import { canWriteOffers } from "@/lib/admin/offers";
import { loadGiftOptions, loadOfferRefs } from "@/lib/admin/offers-load";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { t } from "@/lib/i18n";

// The ladder builder (lane promo-engine-2 PART 3): createOffer with offer_type "ladder", always a draft, version 1.
export default async function NewLadderPage() {
  const [session, locale] = await Promise.all([requireSession(), getLocale()]);
  const grants = await loadGrants(session.at, session.user.role);
  if (!canWriteOffers(session.user.role, grants)) return <Forbidden locale={locale} />;
  const [refs, groups, gifts] = await Promise.all([loadOfferRefs(session.at, { skus: true, productLevels: ["category", "brand", "variant"], nodeTypes: [] }), outcome(apiClient(session.at).GET("/v1/admin/offer-groups")), loadGiftOptions(session.at)]);
  return (
    <div className="space-y-4" data-testid="ladder-new-page">
      <PageHeading title={t(locale, "lad.new.title")} intro={t(locale, "lad.new.intro")} actions={<Link href="/admin/discounts" className="text-body-strong text-accent hover:underline">{t(locale, "disc.back")}</Link>} />
      {refs.failed || !groups.ok ? <Banner tone="warning" role="alert" testId="disc-refs-failed">{t(locale, "error.ref_load")}</Banner> : null}
      <OfferLadderBuilder mode="create" initial={emptyLadderDraft()} skus={refs.skus.map((s) => ({ value: String(s.id), label: s.label }))} gifts={gifts} productNodes={refs.productNodes} groups={groups.ok ? groups.data.items : []} backHref="/admin/discounts" />
    </div>
  );
}
