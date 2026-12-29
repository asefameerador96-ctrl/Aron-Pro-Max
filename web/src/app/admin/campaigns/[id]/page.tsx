import Link from "next/link";
import { Forbidden } from "@/components/forbidden";
import { Banner } from "@/components/kit/banner";
import { buttonClass } from "@/components/kit/button";
import { StatusChip, type ChipTone } from "@/components/kit/chip";
import { CampaignLifecyclePanel } from "@/components/admin/campaign-lifecycle-panel";
import { CampaignSimulator } from "@/components/admin/campaign-simulator";
import { Card, NextLink, PageHeading, one, qs, type SearchParams } from "@/components/admin/kit/page";
import { apiClient, outcome } from "@/lib/api/client";
import { loadGrants } from "@/lib/admin/modules";
import { formatMtkExact } from "@/lib/admin/money";
import { campaignEditable, campaignMoves, canReadCampaigns, canWriteCampaigns, type Campaign, type CampaignPhase } from "@/lib/admin/campaigns";
import { loadCampaignRefs } from "@/lib/admin/campaigns-load";
import { statusLabel, typeLabel } from "@/lib/admin/offers-view";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { formatBusinessDate, formatDateTime, t, type MessageKey } from "@/lib/i18n";

const TONE: Record<CampaignPhase, ChipTone> = { draft: "warning", pending: "warning", scheduled: "accent", live: "success", paused: "quiet", ended: "quiet" };
const HISTORY_PAGE = 20;

// One campaign: header and phase, lifecycle panel, member programmes, area, products, the stored (inactive) caps and budget, the preview on a sample
// basket, and the change history (listCampaignEvents, append-only).
export default async function CampaignDetailPage({ params, searchParams }: { params: Promise<{ id: string }>; searchParams: Promise<SearchParams> }) {
  const [session, locale, { id }, sp] = await Promise.all([requireSession(), getLocale(), params, searchParams]);
  const grants = await loadGrants(session.at, session.user.role);
  if (!canReadCampaigns(session.user.role, grants)) return <Forbidden locale={locale} />;
  const api = apiClient(session.at);
  const numeric = /^\d{1,15}$/.test(id) ? Number(id) : null;
  const r = numeric === null ? null : await outcome(api.GET("/v1/admin/campaigns/{id}", { params: { path: { id: numeric } } }));
  const back = <Link href="/admin/campaigns" className="text-body-strong text-accent hover:underline">{t(locale, "camp.back")}</Link>;
  if (!r || !r.ok) {
    const offline = r !== null && (r.status >= 500 || r.status === 0);
    return (
      <div className="space-y-4" data-testid="campaign-missing">
        <Banner tone={offline ? "offline" : "danger"} role="alert">{t(locale, offline ? "camp.offline" : "camp.not_found")}</Banner>
        {back}
      </div>
    );
  }
  const c: Campaign = r.data;
  const histCursor = one(sp.hist, 200);
  const [events, refs] = await Promise.all([
    outcome(api.GET("/v1/admin/campaigns/{id}/events", { params: { path: { id: c.id }, query: { limit: HISTORY_PAGE, cursor: histCursor } } })),
    loadCampaignRefs(session.at, { nodeTypes: [...new Set(c.scope.map((s) => s.node_type))].filter((x) => ["wing", "division", "territory", "zone", "route", "sub_channel"].includes(x)) }),
  ]);
  const role = session.user.role;
  const canWrite = canWriteCampaigns(role, grants);
  const moves = campaignMoves(c.phase, role, grants);
  const saved = one(sp.saved);
  const productLabel = (level: string, pid: number): string => refs.products[level as keyof typeof refs.products]?.find((o) => o.value === String(pid))?.label ?? `#${pid}`;
  const nodeLabel = (type: string, nid: number): string => (refs.nodes as Record<string, { value: string; label: string }[]>)[type]?.find((o) => o.value === String(nid))?.label ?? `#${nid}`;
  const dl = (label: string, value: string) => (
    <div className="min-w-0"><dt className="text-label text-secondary">{label}</dt><dd className="text-body text-primary [overflow-wrap:anywhere]">{value}</dd></div>
  );
  const l = c.limits;
  const hasLimits = l.cap_kind !== null || l.cap_value !== null || l.cap_reset !== null || l.budget_mtk !== null || l.budget_qty_base !== null;
  return (
    <div className="space-y-4" data-testid="campaign-detail-page">
      <PageHeading
        title={t(locale, "camp.detail.title", { code: c.code })}
        caption={<StatusChip tone={TONE[c.phase]} testId="campaign-phase">{t(locale, `camp.phase.${c.phase}` as MessageKey)}</StatusChip>}
        actions={<>{back}{canWrite && campaignEditable(c.status) ? <Link href={`/admin/campaigns/${c.id}/edit`} className={buttonClass("secondary")} data-testid="campaign-edit">{t(locale, "camp.edit")}</Link> : null}</>}
      />
      {saved === "create" || saved === "edit" || saved === "clone" ? <Banner tone="success" role="status" testId="campaign-saved">{saved === "create" ? t(locale, "camp.saved_create") : saved === "clone" ? t(locale, "camp.saved_clone") : t(locale, "camp.saved_edit", { n: c.version })}</Banner> : null}
      <Card title={locale === "bn" && c.name_bn ? c.name_bn : c.name_en} testId="campaign-summary">
        <dl className="grid gap-4 md:grid-cols-2 lg:grid-cols-3">
          {dl(t(locale, "camp.detail.name_en"), c.name_en)}
          {dl(t(locale, "camp.detail.name_bn"), c.name_bn ?? "—")}
          {dl(t(locale, "camp.detail.period"), `${formatBusinessDate(locale, c.valid_from)} – ${formatBusinessDate(locale, c.valid_to)}`)}
          {c.cloned_from ? dl(t(locale, "camp.detail.cloned_from", { id: c.cloned_from }), "") : null}
          {dl(t(locale, "camp.detail.created"), formatDateTime(locale, c.created_at))}
          {dl(t(locale, "camp.detail.updated"), formatDateTime(locale, c.updated_at))}
        </dl>
      </Card>
      {canWrite ? <CampaignLifecyclePanel campaignId={c.id} phase={c.phase} moves={moves} approvalRequestId={c.approval_request_id} madeByYou={c.made_by_you} /> : null}
      <Card title={t(locale, "camp.detail.offers")} testId="campaign-offers" data>
        {c.offers.length === 0 ? <p className="text-body text-secondary" data-testid="campaign-offers-none">{t(locale, "camp.detail.offers_empty")}</p> : (
          <ul className="space-y-2">
            {c.offers.map((o) => (
              <li key={o.offer_id} className="flex flex-wrap items-center gap-2 [overflow-wrap:anywhere]" data-testid="campaign-offer">
                <Link href={`/admin/discounts/${o.offer_id}`} className="text-body-strong text-accent hover:underline">{o.code}</Link>
                <span>{locale === "bn" && o.title_bn ? o.title_bn : o.title_en}</span>
                <span className="text-secondary">{typeLabel(locale, o.offer_type)} · {formatBusinessDate(locale, o.valid_from)} – {formatBusinessDate(locale, o.valid_to)} · {statusLabel(locale, o.status)}</span>
              </li>
            ))}
          </ul>
        )}
        <p className="text-caption text-secondary">{t(locale, "camp.detail.offers_managed")}</p>
      </Card>
      <Card title={t(locale, "camp.detail.scope")} testId="campaign-scope">
        {c.scope.length === 0 ? <p className="text-body text-secondary">{t(locale, "camp.detail.scope_all")}</p> : (
          <ul className="space-y-1">{c.scope.map((s) => <li key={`${s.node_type}:${s.node_id}`} className="[overflow-wrap:anywhere]">{t(locale, `disc.node.${s.node_type}` as MessageKey)} · {nodeLabel(s.node_type, s.node_id)}</li>)}</ul>
        )}
        <h3 className="text-label text-secondary">{t(locale, "camp.detail.products")}</h3>
        {c.products.length === 0 ? <p className="text-body text-secondary">{t(locale, "camp.detail.products_all")}</p> : (
          <ul className="space-y-1">{c.products.map((p) => <li key={`${p.product_level}:${p.product_id}`} className="[overflow-wrap:anywhere]">{t(locale, `disc.plevel.${p.product_level}` as MessageKey)} · {productLabel(p.product_level, p.product_id)}</li>)}</ul>
        )}
      </Card>
      <Card title={t(locale, "camp.detail.limits")} testId="campaign-limits">
        <div className="flex flex-wrap items-center gap-2">
          <StatusChip tone="quiet" icon={null} testId="campaign-limits-badge">{t(locale, "camp.limits.badge")}</StatusChip>
          <p className="text-caption text-secondary">{t(locale, "camp.limits.inactive")}</p>
        </div>
        {!hasLimits ? <p className="text-body text-secondary">{t(locale, "camp.detail.limits_none")}</p> : (
          <dl className="grid gap-4 md:grid-cols-2 lg:grid-cols-3">
            {l.cap_kind ? dl(t(locale, "camp.limits.cap_kind"), t(locale, `camp.cap.${l.cap_kind}` as MessageKey)) : null}
            {l.cap_value !== null ? dl(l.cap_kind === "value_per_outlet" ? t(locale, "camp.limits.cap_value_taka") : t(locale, "camp.limits.cap_value_uses"), l.cap_kind === "value_per_outlet" ? formatMtkExact(locale, l.cap_value) : String(l.cap_value)) : null}
            {l.cap_reset ? dl(t(locale, "camp.limits.cap_reset"), t(locale, `camp.reset.${l.cap_reset}` as MessageKey)) : null}
            {l.budget_mtk !== null ? dl(t(locale, "camp.limits.budget_taka"), formatMtkExact(locale, l.budget_mtk)) : null}
            {l.budget_qty_base !== null ? dl(t(locale, "camp.limits.budget_qty"), String(l.budget_qty_base)) : null}
          </dl>
        )}
      </Card>
      <CampaignSimulator campaignId={c.id} />
      <Card title={t(locale, "camp.history")} testId="campaign-history" data>
        {!events.ok ? <p role="alert" className="text-body text-secondary" data-testid="campaign-history-failed">{t(locale, "camp.history_failed")}</p> : events.data.items.length === 0 ? <p className="text-body text-secondary">{t(locale, "camp.history_empty")}</p> : (
          <ol className="space-y-3">
            {events.data.items.map((e) => (
              <li key={e.id} className="border-l-2 border-divider ps-3" data-testid="campaign-event">
                <p className="text-body-strong text-primary">{t(locale, `camp.event.${e.event}` as MessageKey)} · <time dateTime={e.at}>{formatDateTime(locale, e.at)}</time>{e.actor_username ? ` · ${t(locale, "camp.history_by", { name: e.actor_username })}` : ""}</p>
                <p className="text-body text-primary [overflow-wrap:anywhere]">{t(locale, "camp.event.reason")}: {e.reason}</p>
              </li>
            ))}
          </ol>
        )}
        {events.ok ? <NextLink href={events.data.next_cursor ? `/admin/campaigns/${c.id}${qs({ hist: events.data.next_cursor })}` : null} label={t(locale, "camp.history_more")} /> : null}
      </Card>
    </div>
  );
}
