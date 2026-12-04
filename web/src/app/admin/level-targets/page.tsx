import Link from "next/link";
import { LevelTargetsEditor } from "@/components/admin/level-targets-editor";
import { onApiFailure } from "@/components/admin/crud/pages";
import { DataTable, type Column } from "@/components/admin/kit/data-table";
import { FilterBar } from "@/components/admin/kit/filter-bar";
import { apiGet, Card, one, PageHeading, qs, type SearchParams } from "@/components/admin/kit/page";
import { Forbidden } from "@/components/forbidden";
import { canOp } from "@/lib/admin/access";
import { emptyLookups, LEVELS, previousMonth, type LevelTarget, type Lookups, type TargetRevision, type Unit } from "@/lib/admin/level-targets";
import { canSee, canWriteModule, loadGrants } from "@/lib/admin/modules";
import { ADMIN_PORTAL_ROLES, hasRole } from "@/lib/auth/roles";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { businessDate, formatNumber, t, type MessageKey } from "@/lib/i18n";

interface Page<T> {
  items: T[];
  next_cursor: string | null;
}
interface GeoNode {
  id: number;
  code: string;
  name: string;
  is_active?: boolean;
}
interface SkuRow {
  id: number;
  code: string;
  name: string;
  base_unit: Unit;
  status?: string;
}
interface NodeRow {
  id: number;
  code: string | null;
  name: string;
}

const MAX_PAGES = 20;

/** Every page of a list (codes become ids in the editor); a failed page fails the whole load. */
async function loadAll<T>(path: string, token: string, query: Record<string, string | number | undefined> = {}) {
  const items: T[] = [];
  let cursor: string | undefined;
  for (let i = 0; i < MAX_PAGES; i++) {
    const r = await apiGet<Page<T>>(path, token, { ...query, limit: 500, cursor });
    if (!r.ok) return r;
    items.push(...r.data.items);
    if (!r.data.next_cursor) return { ok: true as const, data: items };
    cursor = r.data.next_cursor;
  }
  return { ok: true as const, data: items };
}

const REV_KEYS: Record<string, MessageKey> = {
  pending_approval: "ltg.rev.pending_approval",
  approved: "ltg.rev.approved",
  rejected: "ltg.rev.rejected",
  superseded: "ltg.rev.superseded",
  draft: "ltg.rev.draft",
};

// Wing, division, territory and zone targets (D-TARGET-PORTAL-10..13): read for the targets module, entry for ADMIN and SUPERADMIN with the targets module at w.
export default async function LevelTargetsPage({ searchParams }: { searchParams: Promise<SearchParams> }) {
  const [session, locale, sp] = await Promise.all([requireSession(), getLocale(), searchParams]);
  if (!hasRole(session.user.role, ADMIN_PORTAL_ROLES)) return <Forbidden locale={locale} />;
  const grants = await loadGrants(session.at, session.user.role);
  if (!canSee(grants, "targets")) return <Forbidden locale={locale} />;
  const current = businessDate().slice(0, 7);
  const m = one(sp.month, 7);
  const month = m && /^\d{4}-(0[1-9]|1[0-2])$/.test(m) ? m : current;
  const prev = previousMonth(month);
  const canWrite = canOp("level-targets.commit", session.user.role) && canWriteModule(grants, "targets");

  const live = await loadAll<LevelTarget>("/v1/admin/targets", session.at, { month });
  if (!live.ok) return onApiFailure(live.status, live.problem, locale);
  const liveRows = live.data.filter((r) => (LEVELS as readonly string[]).includes(r.scope_type));
  const revs = await apiGet<Page<TargetRevision>>("/v1/admin/target-revisions", session.at, { month, limit: 50 });

  const lookups: Lookups = emptyLookups();
  let previous: LevelTarget[] = [];
  if (canWrite) {
    const [geo, skus, brands, prevRows] = await Promise.all([
      Promise.all(LEVELS.map((l) => loadAll<GeoNode>(`/v1/admin/geo/${l === "zone" ? "zone" : l}`, session.at, { status: "active" }))),
      loadAll<SkuRow>("/v1/admin/skus", session.at, { status: "active" }),
      loadAll<NodeRow>("/v1/admin/product-nodes/brand", session.at, { status: "active" }),
      loadAll<LevelTarget>("/v1/admin/targets", session.at, { month: prev }),
    ]);
    for (const [i, g] of geo.entries()) {
      if (!g.ok) return onApiFailure(g.status, g.problem, locale);
      for (const n of g.data) lookups.scopes[LEVELS[i]!][n.code] = { id: n.id, name: n.name };
    }
    if (!skus.ok) return onApiFailure(skus.status, skus.problem, locale);
    for (const s of skus.data) lookups.skus[s.code] = { id: s.id, unit: s.base_unit, name: s.name };
    if (!brands.ok) return onApiFailure(brands.status, brands.problem, locale);
    for (const b of brands.data) if (b.code) lookups.brands[b.code] = { id: b.id, name: b.name };
    previous = prevRows.ok ? prevRows.data.filter((r) => (LEVELS as readonly string[]).includes(r.scope_type)) : [];
  }

  const names = (level: string) => (id: number) => Object.entries(lookups.scopes[level as (typeof LEVELS)[number]]).find(([, v]) => v.id === id)?.[0] ?? String(id);
  const columns: Column<LevelTarget>[] = [
    { key: "level", header: t(locale, "ltg.col.level"), render: (r) => t(locale, `ltg.level.${r.scope_type}` as MessageKey) },
    { key: "scope", header: t(locale, "ltg.col.scope"), render: (r) => (canWrite ? names(r.scope_type)(r.scope_id) : String(r.scope_id)) },
    { key: "product", header: t(locale, "ltg.col.product"), render: (r) => `${t(locale, `ltg.plevel.${r.product_level === "brand" ? "brand" : "sku"}` as MessageKey)} ${r.product_id}` },
    { key: "qty", header: t(locale, "ltg.col.quantity"), align: "right", render: (r) => r.std_target },
    { key: "unit", header: t(locale, "ltg.col.unit"), render: (r) => t(locale, `ltg.unit.${r.std_unit}` as MessageKey) },
    { key: "memo", header: t(locale, "ltg.col.memo"), align: "right", render: (r) => formatNumber(locale, r.memo_target) },
  ];
  const revColumns: Column<TargetRevision>[] = [
    { key: "no", header: t(locale, "ltg.history_col.number"), render: (r) => String(r.revision_id) },
    { key: "status", header: t(locale, "ltg.history_col.status"), render: (r) => t(locale, REV_KEYS[r.status] ?? "ltg.rev.other") },
    { key: "rows", header: t(locale, "ltg.history_col.rows"), align: "right", render: (r) => formatNumber(locale, r.rows) },
    { key: "scope", header: t(locale, "ltg.history_col.scope"), render: (r) => r.scope_summary ?? "" },
    { key: "reason", header: t(locale, "ltg.history_col.reason"), render: (r) => r.change_reason ?? "" },
    { key: "made", header: t(locale, "ltg.history_col.made"), render: (r) => r.created_at.slice(0, 16).replace("T", " ") },
    {
      key: "request",
      header: t(locale, "ltg.history_col.request"),
      render: (r) => (r.approval_request_id ? <Link href={`/admin/approvals/${r.approval_request_id}`} className="underline" data-testid={`ltg-rev-request-${r.revision_id}`}>{t(locale, "ltg.open_request")}</Link> : "-"),
    },
  ];

  return (
    <div className="space-y-4">
      <PageHeading title={t(locale, "ltg.title")} intro={t(locale, "ltg.intro")} />
      <Card>
        <FilterBar controls={[{ param: "month", label: t(locale, "ltg.month"), kind: "search", value: month }]} applyLabel={t(locale, "ltg.show")} clearLabel={t(locale, "common.clear")} allLabel={t(locale, "common.all")} clearHref={`/admin/level-targets${qs({})}`} />
      </Card>
      {canWrite ? (
        <Card>
          <LevelTargetsEditor month={month} lookups={lookups} previous={previous} previousMonth={prev} />
        </Card>
      ) : (
        <p className="text-sm text-slate-600">{t(locale, "ltg.read_only")}</p>
      )}
      <Card title={t(locale, "ltg.live_title")} data>
        <DataTable columns={columns} rows={liveRows} rowKey={(r) => String(r.id)} empty={t(locale, "ltg.live_empty")} caption={t(locale, "ltg.live_title")} />
      </Card>
      <Card title={t(locale, "ltg.history_title")} data>
        {revs.ok ? (
          <DataTable columns={revColumns} rows={revs.data.items} rowKey={(r) => String(r.revision_id)} empty={t(locale, "ltg.history_empty")} caption={t(locale, "ltg.history_title")} />
        ) : (
          <p role="alert" className="text-sm text-red-800">{t(locale, "ltg.error_load")}</p>
        )}
      </Card>
    </div>
  );
}
