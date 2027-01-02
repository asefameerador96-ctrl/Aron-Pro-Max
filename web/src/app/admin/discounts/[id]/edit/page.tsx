import Link from "next/link";
import { Forbidden } from "@/components/forbidden";
import { Banner } from "@/components/kit/banner";
import { OfferFormView } from "@/components/admin/offer-form";
import { OfferLadderBuilder } from "@/components/admin/offer-ladder-builder"; // promo-engine-2
import { PageHeading } from "@/components/admin/kit/page";
import { apiClient, outcome } from "@/lib/api/client";
import { loadGrants } from "@/lib/admin/modules";
import { canWriteOffers, formFromOffer, OFFER_TYPES, ruleOf } from "@/lib/admin/offers";
import { loadGiftOptions, loadOfferRefs } from "@/lib/admin/offers-load";
import { loadAudienceChoices } from "@/lib/admin/audiences-load";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { t } from "@/lib/i18n";

// Edit a draft programme: every save appends an immutable version (updateOffer). Only a draft can be edited (409 otherwise).
export default async function EditDiscountPage({ params }: { params: Promise<{ id: string }> }) {
  const [session, locale, { id }] = await Promise.all([requireSession(), getLocale(), params]);
  const grants = await loadGrants(session.at, session.user.role);
  if (!canWriteOffers(session.user.role, grants)) return <Forbidden locale={locale} />;
  const back = `/admin/discounts/${id}`;
  const r = /^\d{1,15}$/.test(id) ? await outcome(apiClient(session.at).GET("/v1/admin/offers/{id}", { params: { path: { id: Number(id) } } })) : null;
  if (!r || !r.ok) {
    return <Banner tone={r && r.status >= 500 ? "offline" : "danger"} role="alert" testId="discount-missing">{t(locale, r && r.status >= 500 ? "disc.offline" : "disc.not_found")} <Link href="/admin/discounts" className="underline">{t(locale, "disc.back")}</Link></Banner>;
  }
  const offer = r.data;
  if (offer.status !== "draft") {
    return <Banner tone="warning" role="alert" testId="discount-not-draft">{t(locale, "disc.draft_only")} <Link href={back} className="underline">{t(locale, "disc.back_detail")}</Link></Banner>;
  }
  // promo-engine-2: a ladder is edited in its own builder (its whole rule is `rule`); the saved scope is kept as it is
  if (offer.offer_type === "ladder" && offer.rule) {
    const [lr, groups, gifts] = await Promise.all([loadOfferRefs(session.at, { skus: true, productLevels: ["category", "brand", "variant"], nodeTypes: [] }), outcome(apiClient(session.at).GET("/v1/admin/offer-groups")), loadGiftOptions(session.at)]);
    const etagL = r.response.headers.get("etag")?.match(/\d+/)?.[0];
    return (
      <div className="space-y-4" data-testid="ladder-edit-page">
        <PageHeading title={t(locale, "disc.edit.title", { code: offer.code })} actions={<Link href={back} className="text-body-strong text-accent hover:underline">{t(locale, "disc.back_detail")}</Link>} />
        {lr.failed || !groups.ok ? <Banner tone="warning" role="alert" testId="disc-refs-failed">{t(locale, "error.ref_load")}</Banner> : null}
        <OfferLadderBuilder
          mode="edit" offerId={offer.id} version={etagL ? Number(etagL) : offer.version} backHref={back} skus={lr.skus.map((s) => ({ value: String(s.id), label: s.label }))} gifts={gifts} productNodes={lr.productNodes} groups={groups.ok ? groups.data.items : []}
          initial={{ code: offer.code, group_code: offer.group_code, title_en: offer.title_en, title_bn: offer.title_bn ?? "", valid_from: offer.valid_from, valid_to: offer.valid_to, stacking: offer.stacking === "additive" ? "additive" : "exclusive", qualifying: offer.qualifying, scope: offer.scope, rule: offer.rule }}
        />
      </div>
    );
  }
  if (!(OFFER_TYPES as readonly string[]).includes(offer.offer_type)) {
    return <Banner tone="warning" role="alert" testId="discount-type-unsupported">{t(locale, "disc.edit_unsupported_type")} <Link href={back} className="underline">{t(locale, "disc.back_detail")}</Link></Banner>;
  }
  const [refs, aud] = await Promise.all([loadOfferRefs(session.at), loadAudienceChoices(session.at, offer.scope.find((s) => s.node_type === "audience")?.node_id ?? null)]);
  // An inactive SKU is not in the active SKU list: keep its unit from the offer so the entered quantities stay in the same unit.
  for (const u of offer.sku_units ?? []) if (!refs.skus.some((x) => x.id === u.sku_id)) refs.skus.push({ id: u.sku_id, label: `#${u.sku_id}`, unit: u });
  // ONE unit source for opening and saving: the SKU list (client list plus the offer's own sku_units when the server sends them).
  const unitOf = (id: number) => refs.skus.find((x) => x.id === id)?.unit;
  const etag = r.response.headers.get("etag")?.match(/\d+/)?.[0];
  const version = etag ? Number(etag) : offer.version;
  return (
    <div className="space-y-4" data-testid="discount-edit-page">
      <PageHeading title={t(locale, "disc.edit.title", { code: offer.code })} actions={<Link href={back} className="text-body-strong text-accent hover:underline">{t(locale, "disc.back_detail")}</Link>} />
      {refs.failed ? <Banner tone="warning" role="alert" testId="disc-refs-failed">{t(locale, "error.ref_load")}</Banner> : null}
      <OfferFormView mode="edit" offerId={offer.id} version={version} initial={formFromOffer(offer, unitOf)} original={ruleOf(offer)} skus={refs.skus} productNodes={refs.productNodes} nodes={refs.nodes} audiences={aud.choices} audiencesFailed={aud.failed} backHref={back} />
    </div>
  );
}
