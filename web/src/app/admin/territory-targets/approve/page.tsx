import Link from "next/link";
import { DataTable, type Column } from "@/components/admin/kit/data-table";
import { FilterBar } from "@/components/admin/kit/filter-bar";
import { apiGet, Card, one, PageHeading, qs, type SearchParams } from "@/components/admin/kit/page";
import { onApiFailure } from "@/components/admin/crud/pages";
import { TerritoryTargetDecision } from "@/components/admin/territory-target-decision";
import { Forbidden } from "@/components/forbidden";
import { canSee, loadGrants } from "@/lib/admin/modules";
import { cellKey } from "@/lib/admin/territory-target-grid";
import { loadTargetGrid } from "@/lib/admin/territory-target-grid-server";
import { approvalStatusKey, growthBp, idOf, monthOr, statusTone, TARGET_APPROVE_ROLES, type AllocationList, type AllocationRow } from "@/lib/admin/territory-targets";
import { hasRole } from "@/lib/auth/roles";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { businessDate, formatNumber, t, type MessageKey } from "@/lib/i18n";

const TONE = { ok: "text-success-on-container", bad: "text-danger-on-container", wait: "text-slate-800", none: "text-slate-500" } as const;

interface Line {
  key: string;
  routeCode: string;
  routeName: string;
  sr: string;
  variant: string;
  category: string;
  unit: string;
  lastTarget: number;
  lastSale: number;
  qty: number;
}

// Target > Target Approve List (lane portal-familiarity, D-PORTAL-FAM-04; the current portal's "Target Approval Panel"): the
// uploaded targets of the month in the caller's reach under the vendor's columns, the status in the vendor's words ("WMO approval
// pending"), "View" for the route lines and "Download" for the workbook. The DMO, the Wing Manager and the Target Portal Owner
// approve or reject here, each at his own level; the TSO follows his own upload. The API decides who may decide (`can_decide`)
// and judges every decision again.
export default async function TargetApproveListPage({ searchParams }: { searchParams: Promise<SearchParams> }) {
  const [session, locale, sp] = await Promise.all([requireSession(), getLocale(), searchParams]);
  const role = session.user.role;
  if (!hasRole(role, TARGET_APPROVE_ROLES)) return <Forbidden locale={locale} />;
  const grants = await loadGrants(session.at, role);
  if (!canSee(grants, "targets")) return <Forbidden locale={locale} />;
  const month = monthOr(one(sp.month, 7), businessDate().slice(0, 7));
  const wingId = idOf(one(sp.wing_id, 15));
  const divisionId = idOf(one(sp.division_id, 15));
  const territoryId = idOf(one(sp.territory_id, 15));
  const viewId = idOf(one(sp.view, 15));
  const list = await apiGet<AllocationList>("/v1/admin/territory-target-sets", session.at, { month });
  if (!list.ok) return onApiFailure(list.status, list.problem, locale);
  const all = list.data.items;
  const rows = all.filter((r) => r.set_id !== null && (!wingId || r.wing.id === wingId) && (!divisionId || r.division.id === divisionId) && (!territoryId || r.territory.id === territoryId));
  const options = (pick: (r: AllocationRow) => { id: number; name: string }) => [...new Map(all.map((r) => [pick(r).id, pick(r).name])).entries()].sort((a, b) => a[1].localeCompare(b[1])).map(([id, name]) => ({ value: String(id), label: name }));
  const filters = { month, wing_id: wingId, division_id: divisionId, territory_id: territoryId };
  const status = (cell: string) => <span className={TONE[statusTone(cell)]}>{cell}</span>;
  const columns: Column<AllocationRow>[] = [
    {
      key: "name",
      header: t(locale, "pf.tgt.col.name"),
      render: (r) => (
        <>
          {r.target_name}
          {r.reject_reason ? <span className="block text-caption text-danger-on-container" data-testid={`tappr-returned-${r.territory.id}`}>{t(locale, "pf.tgt.returned", { reason: r.reject_reason })}</span> : null}
        </>
      ),
    },
    { key: "ptype", header: t(locale, "pf.tgt.product_type"), render: () => t(locale, "pf.tgt.all_products") },
    { key: "ttype", header: t(locale, "pf.tgt.col.target_type"), render: () => t(locale, "pf.tgt.route_wise") },
    { key: "start", header: t(locale, "pf.tgt.col.start"), render: (r) => r.start_date },
    { key: "end", header: t(locale, "pf.tgt.col.end"), render: (r) => r.end_date },
    { key: "approval", header: t(locale, "pf.tgt.col.approval"), render: (r) => <span data-testid={`tappr-status-${r.territory.id}`}>{t(locale, `pf.tgt.st.${approvalStatusKey(r)}` as MessageKey)}</span> },
    { key: "dmo", header: t(locale, "pf.tgt.col.dmo"), render: (r) => status(r.dmo_status) },
    { key: "wm", header: t(locale, "pf.tgt.col.wm"), render: (r) => status(r.wm_status) },
    {
      key: "action",
      header: t(locale, "pf.tgt.col.action"),
      render: (r) => (
        <span className="flex flex-col gap-1">
          <Link href={`/admin/territory-targets/approve${qs({ ...filters, view: r.territory.id })}`} className="underline" data-testid={`tappr-view-${r.territory.id}`} data-request-id={r.approval_request_id ?? undefined}>
            {t(locale, r.can_decide ? "pf.tgt.view_decide" : "pf.tgt.view")}
          </Link>
          <a href={`/api/bff/territory-targets/template${qs({ territory_id: r.territory.id, month })}`} className="underline" data-testid={`tappr-download-${r.territory.id}`} download>
            {t(locale, "pf.tgt.download")}
          </a>
        </span>
      ),
    },
  ];

  const viewed = viewId ? all.find((r) => r.territory.id === viewId && r.set_id !== null) : undefined;
  const grid = viewed ? await loadTargetGrid(session.at, viewed.territory.id, month) : null;
  const lines: Line[] = [];
  if (grid?.ok) {
    const g = grid.grid;
    for (const route of g.routes)
      for (const v of g.variants) {
        const c = g.cells[cellKey(route.code, v.id)];
        if (c && c.qty !== null && c.qty > 0) lines.push({ key: cellKey(route.code, v.id), routeCode: route.code, routeName: route.name, sr: route.sr, variant: v.name, category: v.category, unit: v.unit, lastTarget: c.lastTarget, lastSale: c.lastSale, qty: c.qty });
      }
  }
  const num = (n: number) => formatNumber(locale, n);
  const lineColumns: Column<Line>[] = [
    { key: "rcode", header: t(locale, "pf.tgt.line.route_code"), render: (l) => l.routeCode },
    { key: "rname", header: t(locale, "pf.tgt.line.route_name"), render: (l) => l.routeName },
    { key: "sr", header: t(locale, "pf.tgt.sr"), render: (l) => l.sr },
    { key: "variant", header: t(locale, "pf.tgt.line.variant"), render: (l) => l.variant },
    { key: "category", header: t(locale, "pf.tgt.line.category"), render: (l) => l.category },
    { key: "unit", header: t(locale, "pf.tgt.line.unit"), render: (l) => l.unit },
    { key: "lt", header: t(locale, "pf.tgt.line.last_target"), align: "right", render: (l) => num(l.lastTarget) },
    { key: "ls", header: t(locale, "pf.tgt.line.last_sale"), align: "right", render: (l) => num(l.lastSale) },
    { key: "new", header: t(locale, "pf.tgt.line.new_target"), align: "right", render: (l) => num(l.qty) },
    {
      key: "growth",
      header: t(locale, "pf.tgt.line.growth"),
      align: "right",
      render: (l) => {
        const bp = growthBp(l.qty, l.lastTarget);
        return bp === null ? "" : `${formatNumber(locale, bp / 100, { minimumFractionDigits: 2, maximumFractionDigits: 2 })}%`;
      },
    },
  ];
  return (
    <div className="space-y-4">
      <PageHeading title={t(locale, "pf.menu.target_approve")} intro={t(locale, "pf.tgt.approve_intro")} />
      <Card data>
        <FilterBar
          controls={[
            { param: "wing_id", label: t(locale, "pf.geo.wing"), kind: "enum", value: wingId ? String(wingId) : "", options: options((r) => r.wing) },
            { param: "division_id", label: t(locale, "pf.geo.division"), kind: "enum", value: divisionId ? String(divisionId) : "", options: options((r) => r.division) },
            { param: "territory_id", label: t(locale, "pf.geo.territory"), kind: "enum", value: territoryId ? String(territoryId) : "", options: options((r) => r.territory) },
            { param: "month", label: t(locale, "pf.tgt.month"), kind: "month", value: month },
          ]}
          applyLabel={t(locale, "pf.tgt.view")}
          clearLabel={t(locale, "common.all")}
          allLabel={t(locale, "common.all")}
          clearHref="/admin/territory-targets/approve"
        />
        <DataTable columns={columns} rows={rows} rowKey={(r) => String(r.territory.id)} empty={t(locale, "pf.tgt.approve_empty")} caption={t(locale, "pf.menu.target_approve")} />
      </Card>
      {viewed ? (
        <Card title={viewed.target_name} data testId="tappr-detail">
          <p className="text-sm text-slate-700" data-testid="tappr-detail-status">
            {t(locale, "pf.tgt.detail_status", { status: t(locale, `pf.tgt.st.${approvalStatusKey(viewed)}` as MessageKey), lines: num(viewed.lines), total: num(viewed.total_qty_base) })}
          </p>
          {!grid?.ok ? (
            <p role="alert" className="text-sm text-danger-on-container">{t(locale, "pf.tgt.grid_failed")}</p>
          ) : (
            <DataTable columns={lineColumns} rows={lines} rowKey={(l) => l.key} empty={t(locale, "pf.tgt.no_lines")} caption={t(locale, "pf.tgt.lines_caption")} />
          )}
          {viewed.approval_request_id !== null && viewed.approval_row_version !== null ? (
            <TerritoryTargetDecision key={viewed.approval_request_id} requestId={viewed.approval_request_id} rowVersion={viewed.approval_row_version} canDecide={viewed.can_decide} />
          ) : null}
        </Card>
      ) : null}
    </div>
  );
}
