import Link from "next/link";
import { Forbidden } from "@/components/forbidden";
import { Banner } from "@/components/kit/banner";
import { buttonClass } from "@/components/kit/button";
import { StatusChip, type ChipTone } from "@/components/kit/chip";
import { DataTable, type Column } from "@/components/admin/kit/data-table";
import { FilterBar, type FilterControl } from "@/components/admin/kit/filter-bar";
import { NextLink, PageHeading, one, qs, type SearchParams } from "@/components/admin/kit/page";
import { apiClient, outcome } from "@/lib/api/client";
import { loadGrants } from "@/lib/admin/modules";
import { CAMPAIGN_STATUSES, canReadCampaigns, canWriteCampaigns, type Campaign, type CampaignPhase } from "@/lib/admin/campaigns";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { formatBusinessDate, t, type MessageKey } from "@/lib/i18n";

const PAGE = 25;
const SEARCH_PAGES = 10; // a search reads at most this many pages of 100 (pilot size: far fewer campaigns than that)
const TONE: Record<CampaignPhase, ChipTone> = { draft: "warning", pending: "warning", scheduled: "accent", live: "success", paused: "quiet", ended: "quiet" };
const DAY = /^\d{4}-\d{2}-\d{2}$/;

// Campaigns list (lane promo-portal). listCampaigns has no text search: `q` filters the loaded pages here.
export default async function CampaignsPage({ searchParams }: { searchParams: Promise<SearchParams> }) {
  const [session, locale, sp] = await Promise.all([requireSession(), getLocale(), searchParams]);
  const grants = await loadGrants(session.at, session.user.role);
  if (!canReadCampaigns(session.user.role, grants)) return <Forbidden locale={locale} />;
  const canWrite = canWriteCampaigns(session.user.role, grants);
  const status = (CAMPAIGN_STATUSES as readonly string[]).includes(one(sp.status) ?? "") ? (one(sp.status) as Campaign["status"]) : undefined;
  const validOnRaw = one(sp.valid_on) ?? "";
  const validOn = DAY.test(validOnRaw) ? validOnRaw : undefined;
  const q = (one(sp.q) ?? "").trim();
  const cursor = one(sp.cursor, 200);

  let items: Campaign[] = [];
  let next: string | null = null;
  let failed: { offline: boolean } | null = null;
  const api = apiClient(session.at);
  if (q.length === 0) {
    const r = await outcome(api.GET("/v1/admin/campaigns", { params: { query: { status, valid_on: validOn, limit: PAGE, cursor } } }));
    if (r.ok) ({ items, next_cursor: next } = r.data);
    else failed = { offline: r.status >= 500 || r.status === 0 };
  } else {
    let c: string | undefined;
    for (let i = 0; i < SEARCH_PAGES; i++) {
      const r = await outcome(api.GET("/v1/admin/campaigns", { params: { query: { status, valid_on: validOn, limit: 100, cursor: c } } }));
      if (!r.ok) {
        failed = { offline: r.status >= 500 || r.status === 0 };
        break;
      }
      items.push(...r.data.items);
      if (!r.data.next_cursor) break;
      c = r.data.next_cursor;
    }
    const needle = q.toLowerCase();
    items = items.filter((x) => x.code.toLowerCase().includes(needle) || x.name_en.toLowerCase().includes(needle) || (x.name_bn ?? "").toLowerCase().includes(needle));
  }

  const controls: FilterControl[] = [
    { param: "q", label: t(locale, "camp.filter.search"), kind: "search", value: q },
    { param: "status", label: t(locale, "camp.filter.status"), kind: "enum", value: status ?? "", options: CAMPAIGN_STATUSES.map((s) => ({ value: s, label: t(locale, `camp.status.${s}` as MessageKey) })) },
  ];
  const columns: Column<Campaign>[] = [
    { key: "code", header: t(locale, "camp.col.code"), render: (c) => <Link href={`/admin/campaigns/${c.id}`} className="text-body-strong text-accent hover:underline" data-testid={`campaign-link-${c.code}`}>{c.code}</Link> },
    { key: "name", header: t(locale, "camp.col.name"), render: (c) => (locale === "bn" && c.name_bn ? c.name_bn : c.name_en) },
    { key: "valid", header: t(locale, "camp.col.period"), render: (c) => `${formatBusinessDate(locale, c.valid_from)} – ${formatBusinessDate(locale, c.valid_to)}` },
    { key: "offers", header: t(locale, "camp.col.offers"), align: "right", render: (c) => String(c.offers.length) },
    { key: "phase", header: t(locale, "camp.col.phase"), render: (c) => <StatusChip tone={TONE[c.phase]} testId={`campaign-phase-${c.code}`}>{t(locale, `camp.phase.${c.phase}` as MessageKey)}</StatusChip> },
    { key: "version", header: t(locale, "camp.col.version"), align: "right", render: (c) => String(c.version) },
  ];
  const filtered = status !== undefined || q.length > 0 || validOn !== undefined;
  return (
    <div className="space-y-4" data-testid="campaigns-page">
      <PageHeading title={t(locale, "camp.title")} intro={t(locale, "camp.intro")} actions={canWrite ? <Link href="/admin/campaigns/new" className={buttonClass("primary")} data-testid="campaign-new">{t(locale, "camp.new")}</Link> : undefined} />
      <FilterBar controls={controls} applyLabel={t(locale, "common.filter")} clearLabel={t(locale, "common.clear")} allLabel={t(locale, "camp.filter.all")} clearHref="/admin/campaigns" />
      {failed ? (
        <Banner tone={failed.offline ? "offline" : "danger"} role="alert" testId="campaigns-error" action={<Link href={`/admin/campaigns${qs({ status, q, valid_on: validOn, cursor })}`} className="text-body-strong underline">{t(locale, "camp.reload")}</Link>}>
          {t(locale, failed.offline ? "camp.offline" : "camp.error_load")}
        </Banner>
      ) : (
        <>
          <DataTable columns={columns} rows={items} rowKey={(c) => String(c.id)} empty={t(locale, filtered ? "camp.empty_filtered" : "camp.empty")} caption={t(locale, "camp.title")} />
          {q.length === 0 ? <NextLink href={next ? `/admin/campaigns${qs({ status, valid_on: validOn, cursor: next })}` : null} label={t(locale, "camp.next_page")} /> : null}
        </>
      )}
    </div>
  );
}
