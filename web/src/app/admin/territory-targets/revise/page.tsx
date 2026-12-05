import Link from "next/link";
import { DataTable, type Column } from "@/components/admin/kit/data-table";
import { FilterBar } from "@/components/admin/kit/filter-bar";
import { apiGet, Card, one, PageHeading, type SearchParams } from "@/components/admin/kit/page";
import { onApiFailure } from "@/components/admin/crud/pages";
import { Forbidden } from "@/components/forbidden";
import { ScopeFilter } from "@/components/reports/scope-filter";
import { ReportPager } from "@/components/reports/report-pager";
import type { TargetRevision } from "@/lib/admin/level-targets";
import { canSee, loadGrants } from "@/lib/admin/modules";
import { monthOr, TARGET_REVISE_ROLES } from "@/lib/admin/territory-targets";
import { hasRole } from "@/lib/auth/roles";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { businessDate, formatDateTime, formatNumber, t, type MessageKey } from "@/lib/i18n";

interface Page<T> {
  items: T[];
  next_cursor: string | null;
}

const STATUS: Record<string, MessageKey> = {
  pending_approval: "ltg.rev.pending_approval",
  approved: "ltg.rev.approved",
  rejected: "ltg.rev.rejected",
  superseded: "ltg.rev.superseded",
  draft: "ltg.rev.draft",
};

// Target > Target Revise List (lane portal-familiarity, D-PORTAL-FAM-04): the revisions of the level targets of a month (wing,
// division, territory, zone), read from `listTargetRevisions`. A list only: a revision is entered on the level targets page by
// the Target Portal Owner and decided on its approval request.
export default async function TargetReviseListPage({ searchParams }: { searchParams: Promise<SearchParams> }) {
  const [session, locale, sp] = await Promise.all([requireSession(), getLocale(), searchParams]);
  const role = session.user.role;
  if (!hasRole(role, TARGET_REVISE_ROLES)) return <Forbidden locale={locale} />;
  if (role === "NATIONAL") return <NationalRevisePanel token={session.at} scope={session.scope} locale={locale} sp={sp} />;
  const grants = await loadGrants(session.at, role);
  if (!canSee(grants, "targets")) return <Forbidden locale={locale} />;
  const month = monthOr(one(sp.month, 7), businessDate().slice(0, 7));
  const revs = await apiGet<Page<TargetRevision>>("/v1/admin/target-revisions", session.at, { month, limit: 200 });
  if (!revs.ok) return onApiFailure(revs.status, revs.problem, locale);
  const canOpen = hasRole(role, ["DMO", "WM", "ADMIN", "SUPERADMIN"]);
  const columns: Column<TargetRevision>[] = [
    { key: "no", header: t(locale, "ltg.history_col.number"), render: (r) => String(r.revision_id) },
    { key: "month", header: t(locale, "pf.tgt.month"), render: (r) => r.month },
    { key: "scope", header: t(locale, "ltg.history_col.scope"), render: (r) => r.scope_summary ?? "" },
    { key: "rows", header: t(locale, "ltg.history_col.rows"), align: "right", render: (r) => formatNumber(locale, r.rows) },
    { key: "status", header: t(locale, "ltg.history_col.status"), render: (r) => t(locale, STATUS[r.status] ?? "ltg.rev.other") },
    { key: "reason", header: t(locale, "ltg.history_col.reason"), render: (r) => r.change_reason ?? "" },
    { key: "made", header: t(locale, "ltg.history_col.made"), render: (r) => formatDateTime(locale, r.created_at) },
    {
      key: "action",
      header: t(locale, "pf.tgt.col.action"),
      render: (r) => (r.approval_request_id && canOpen ? <Link href={`/admin/approvals/${r.approval_request_id}`} className="underline" data-testid={`trev-open-${r.revision_id}`}>{t(locale, "pf.tgt.view")}</Link> : ""),
    },
  ];
  return (
    <div className="space-y-4">
      <PageHeading title={t(locale, "pf.menu.target_revise")} intro={t(locale, "pf.tgt.revise_intro")} />
      <Card data>
        <FilterBar controls={[{ param: "month", label: t(locale, "pf.tgt.month"), kind: "month", value: month }]} applyLabel={t(locale, "pf.tgt.view")} clearLabel={t(locale, "common.clear")} allLabel={t(locale, "common.all")} clearHref="/admin/territory-targets/revise" />
        <DataTable columns={columns} rows={revs.data.items} rowKey={(r) => String(r.revision_id)} empty={t(locale, "pf.tgt.revise_empty")} caption={t(locale, "pf.menu.target_revise")} />
      </Card>
    </div>
  );
}

/**
 * Target Revise Panel as the national user sees it (portal capture, November 2026): Wing, Division and Territory only (no month), a View button, the plain
 * text "Target Revise List is empty." until View is pressed, then Region | Area | Territory | Approval Status | Status | Action, a numbered pager with no
 * "x-y of N" text and no totals. The model keeps no per-territory DMO/WMO approval chain (a revision is approved as a whole, see `target_revision`), so the
 * list has no rows to read: after View it stays empty and Action is empty for this role.
 */
function NationalRevisePanel({ token, scope, locale, sp }: { token: string; scope: Awaited<ReturnType<typeof requireSession>>["scope"]; locale: Parameters<typeof t>[0]; sp: SearchParams }) {
  const viewed = one(sp.view, 1) === "1";
  const heads = ["region", "area", "territory", "approval", "status", "action"] as const;
  return (
    <div className="space-y-4" data-testid="target-revise-panel">
      <PageHeading title={t(locale, "natrep.revise.title")} />
      <Card data>
        <form method="get" className="flex flex-wrap items-end gap-3" data-testid="report-filters">
          <ScopeFilter token={token} scope={scope} locale={locale} params={sp} levels={["wing", "division", "territory"]} />
          <button type="submit" name="view" value="1" className="rounded px-4 py-1.5 text-sm font-semibold text-white" style={{ backgroundColor: "rgb(52,195,143)" }} data-testid="revise-view">
            {t(locale, "natrep.revise.view")}
          </button>
        </form>
      </Card>
      {viewed ? (
        <div className="space-y-2">
          <table className="w-full border-collapse text-sm" data-testid="revise-table">
            <thead>
              <tr>
                {heads.map((h) => (
                  <th key={h} className="border-b border-slate-300 px-2 py-1 text-left" data-col={h}>{t(locale, `natrep.revise.${h}` as const)}</th>
                ))}
              </tr>
            </thead>
            <tbody />
          </table>
          <p data-testid="revise-empty">{t(locale, "natrep.revise.empty")}</p>
          <ReportPager locale={locale} mode="pages" page={1} size={10} total={0} href={() => "?view=1"} hidden={[]} />
        </div>
      ) : (
        <p data-testid="revise-empty">{t(locale, "natrep.revise.empty")}</p>
      )}
    </div>
  );
}
