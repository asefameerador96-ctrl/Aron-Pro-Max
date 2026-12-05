import { defaultWorkDate } from "@/lib/dates";
import Link from "next/link";
import { Banner } from "@/components/kit/banner";
import { Forbidden } from "@/components/forbidden";
import { PromotionView } from "@/components/promotions/promotion-view";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { businessDate, problemMessage, t, type MessageKey } from "@/lib/i18n";
import { getFilters } from "@/lib/national/server";
import { CATEGORIES, MAX_RANGE_DAYS, getPromotionReport, parsePromoQuery } from "@/lib/promotions/view";
import { drillChoices } from "@/lib/targets/view";

// Promotion report (D-OWNER-PROMO-01, contract 1.30.0): the offers the phones applied on memos, by programme, day or route. The node and its reach come from the
// token on the server; this page only passes the level and node id the user clicked (403 outside the reach), never a scope list.
export default async function PromotionsPage({ searchParams }: { searchParams: Promise<Record<string, string | string[] | undefined>> }) {
  const [sp, locale, session] = await Promise.all([searchParams, getLocale(), requireSession()]);
  const q = parsePromoQuery(sp, defaultWorkDate(businessDate())); // a Friday opens on Thursday (D-PORTAL-FAM-08)
  // The offer is chosen by name (lane portal-familiarity, D-PORTAL-FAM-09): the list is the offers applied in the chosen period, category and
  // node, read from the same report grouped by offer, so it holds exactly what the caller may see.
  const offers = q.rangeError ? null : await getPromotionReport(session.at, { ...q, group: "offer", offerId: null, cursor: undefined });
  const offerOptions = offers?.ok ? offers.data.items.flatMap((r) => (r.offer_id ? [{ id: r.offer_id, label: `${(locale === "bn" ? r.offer_title_bn : null) ?? r.offer_title_en ?? r.offer_code ?? r.offer_id}${r.offer_code ? ` (${r.offer_code})` : ""}` }] : [])) : [];
  if (q.offerId !== null && !offerOptions.some((o) => o.id === q.offerId)) offerOptions.unshift({ id: q.offerId, label: String(q.offerId) });
  const heading = <h1 className="text-title text-accent">{t(locale, "promo.title")}</h1>;
  const form = (
    <form method="get" className="flex flex-wrap items-end gap-3" data-testid="promo-form">
      <label className="text-caption text-secondary">{t(locale, "promo.from")}<input type="date" name="from" defaultValue={q.from} className="ms-2 rounded-card border border-divider bg-raised px-2 py-1 text-body text-primary" /></label>
      <label className="text-caption text-secondary">{t(locale, "promo.to")}<input type="date" name="to" defaultValue={q.to} className="ms-2 rounded-card border border-divider bg-raised px-2 py-1 text-body text-primary" /></label>
      <label className="text-caption text-secondary">{t(locale, "promo.offer")}
        <select name="offer_id" defaultValue={q.offerId ?? ""} className="ms-2 max-w-64 rounded-card border border-divider bg-raised px-2 py-1 text-body text-primary" data-testid="promo-offer">
          <option value="">{t(locale, "common.all")}</option>
          {offerOptions.map((o) => (<option key={o.id} value={o.id}>{o.label}</option>))}
        </select>
      </label>
      <label className="text-caption text-secondary">{t(locale, "promo.category")}
        <select name="category" defaultValue={q.category ?? ""} className="ms-2 rounded-card border border-divider bg-raised px-2 py-1 text-body text-primary" data-testid="promo-category">
          <option value="">{t(locale, "promo.category.all")}</option>
          {CATEGORIES.map((c) => (<option key={c} value={c}>{t(locale, `promo.category.${c}` as MessageKey)}</option>))}
        </select>
      </label>
      <input type="hidden" name="group_by" value={q.group} />
      {q.level && q.nodeId !== null ? (<><input type="hidden" name="level" value={q.level} /><input type="hidden" name="node_id" value={q.nodeId} /></>) : null}
      <button type="submit" className="rounded-card bg-accent px-3 py-1 text-body-strong text-on-accent">{t(locale, "promo.apply")}</button>
      <Link href="/promotions" className="text-body text-accent hover:underline">{t(locale, "promo.reset")}</Link>
    </form>
  );
  const intro = <p className="text-body text-secondary">{t(locale, "promo.intro")}</p>;
  if (q.rangeError) {
    return (
      <div className="space-y-4" data-testid="promotions-page">{heading}{intro}{form}
        <Banner tone="danger" role="alert" testId="promo-range-error">{t(locale, q.rangeError === "order" ? "promo.range_order" : "promo.range_long", { n: MAX_RANGE_DAYS })}</Banner>
      </div>
    );
  }
  const [res, filters] = await Promise.all([getPromotionReport(session.at, q), getFilters(session.at)]);
  if (!res.ok && res.status === 403) return <Forbidden locale={locale} />;
  if (!res.ok) return <div className="space-y-4" data-testid="promotions-page">{heading}{intro}{form}<Banner tone="danger" role="alert" testId="promo-error">{problemMessage(locale, res.problem.code)}</Banner></div>;
  const d = res.data;
  const drill = filters.ok ? drillChoices(filters.data, d.node) : [];
  return (
    <div className="space-y-4" data-testid="promotions-page">
      {heading}
      {intro}
      {form}
      <h2 className="text-heading" data-testid="promo-node">{t(locale, `promo.level.${d.node.type}` as MessageKey)}: {d.node.name ?? d.node.code ?? "—"}</h2>
      <PromotionView locale={locale} q={q} d={d} drill={drill} />
    </div>
  );
}
