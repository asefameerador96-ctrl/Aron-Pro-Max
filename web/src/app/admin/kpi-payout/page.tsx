import { DataTable, type Column } from "@/components/admin/kit/data-table";
import { FilterBar } from "@/components/admin/kit/filter-bar";
import { apiGet, Card, one, PageHeading, qs, type SearchParams } from "@/components/admin/kit/page";
import { onApiFailure } from "@/components/admin/crud/pages";
import { Forbidden } from "@/components/forbidden";
import { bpText, isMonth, KPI_PAYOUT_ROLES, type KpiPayoutReport, type KpiPayoutRow } from "@/lib/admin/kpi-plans";
import { canSee, loadGrants } from "@/lib/admin/modules";
import { formatMtkExact } from "@/lib/admin/money";
import { hasRole } from "@/lib/auth/roles";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { formatNumber } from "@/lib/i18n";
import { geoTree } from "@/lib/reports/server";
import { tk } from "@/lib/i18n/messages-kpi-payout";

const LEVELS = ["wing", "division", "territory", "zone"] as const;

// KPI Report (lane kpi-payout, owner ruling 4 of 2026-12-04): the page of the current portal, a KPI Month List and Get Excel, plus a preview
// of the same rows. The API computes every figure and applies the reach of the caller; the page only shows them. Column titles are the workbook ones.
export default async function KpiPayoutPage({ searchParams }: { searchParams: Promise<SearchParams> }) {
  const [session, locale, sp] = await Promise.all([requireSession(), getLocale(), searchParams]);
  const role = session.user.role;
  if (!hasRole(role, KPI_PAYOUT_ROLES)) return <Forbidden locale={locale} />;
  const grants = await loadGrants(session.at, role);
  if (!canSee(grants, "reports")) return <Forbidden locale={locale} />;
  const t = (key: Parameters<typeof tk>[1], vars?: Record<string, string | number>) => tk(locale, key, vars);
  const months = await apiGet<{ items: { month: string; name: string }[] }>("/v1/dashboards/kpi-payout/months", session.at);
  if (!months.ok) return onApiFailure(months.status, months.problem, locale);
  const asked = one(sp.month, 7);
  const month = isMonth(asked) && months.data.items.some((m) => m.month === asked) ? asked : months.data.items[0]?.month;
  // The area is chosen by name (lane portal-familiarity, D-PORTAL-FAM-09): one list of the wings, divisions, territories and zones in the
  // caller reach, sent as `area=<level>:<id>`. The older `level` and `node_id` of a saved link still work. The API checks the reach.
  const [areaLevel, areaId] = (one(sp.area, 30) ?? "").split(":");
  const level = LEVELS.find((l) => l === (areaLevel || one(sp.level, 12)));
  const nodeRaw = areaId || one(sp.node_id, 15);
  const nodeId = level && nodeRaw && /^[0-9]{1,15}$/.test(nodeRaw) ? Number(nodeRaw) : undefined;
  const heading = <PageHeading title={t("kr.title")} intro={t("kr.intro")} />;
  if (!month) {
    return (
      <div className="space-y-4">
        {heading}
        <p className="text-sm text-slate-600" data-testid="kr-no-months">{t("kr.no_months")}</p>
      </div>
    );
  }
  const node = nodeId !== undefined ? { level, node_id: nodeId } : {};
  const tree = await geoTree(session.at);
  const areas = tree.ok ? LEVELS.flatMap((l) => tree.data[l].map((n) => ({ value: `${l}:${n.id}`, label: `${tk(locale, `kp.scope.${l}`)}: ${n.name}` }))) : [];
  const area = nodeId !== undefined ? `${level}:${nodeId}` : "";
  if (area && !areas.some((a) => a.value === area)) areas.unshift({ value: area, label: `${tk(locale, `kp.scope.${level!}`)}: ${nodeId}` });
  const read = await apiGet<KpiPayoutReport>("/v1/dashboards/kpi-payout", session.at, { month, ...(nodeId !== undefined ? { area_level: level, area_id: nodeId } : {}) });
  if (!read.ok) return onApiFailure(read.status, read.problem, locale);
  const d = read.data;
  const mtk = (v: number) => formatMtkExact(locale, v);
  const components = d.sections.flatMap((s) => s.components);
  const columns: Column<KpiPayoutRow>[] = [
    { key: "wing", header: "Wing", render: (r) => r.wing },
    { key: "division", header: "Division", render: (r) => r.division },
    { key: "territory_code", header: "Territory_Code", render: (r) => r.territory_code },
    { key: "territory", header: "Territory", render: (r) => r.territory },
    { key: "zone_code", header: "Zone_Code", render: (r) => r.zone_code },
    { key: "zone", header: "Zone", render: (r) => r.zone },
    { key: "username", header: "Username", render: (r) => r.username },
    { key: "fullname", header: "Fullname", render: (r) => r.fullname },
    ...components.map((c): Column<KpiPayoutRow> => ({
      key: c.key,
      header: c.label_en,
      align: "right",
      render: (r) => {
        const cell = r.components.find((x) => x.key === c.key);
        if (!cell) return "";
        return (
          <span data-testid={`kr-cell-${r.username}-${c.key}`}>
            {mtk(cell.earned_mtk)}
            <span className="block text-caption text-slate-600">{bpText(cell.printed_bp)} %</span>
          </span>
        );
      },
    })),
    { key: "amount", header: "Total KPI Amount", align: "right", render: (r) => mtk(r.total_amount_mtk) },
    { key: "earned", header: "Total Earned KPI", align: "right", render: (r) => <span data-testid={`kr-earned-${r.username}`}>{mtk(r.total_earned_mtk)}</span> },
  ];
  const exportHref = `/api/bff/kpi-payout/xlsx${qs({ month, ...node })}`;
  return (
    <div className="space-y-4">
      {heading}
      <Card title={d.name} data>
        <FilterBar
          controls={[
            { param: "month", label: t("kr.month"), kind: "enum", value: month, options: months.data.items.map((m) => ({ value: m.month, label: m.name })) },
            ...(areas.length > 0 ? [{ param: "area", label: t("kr.node"), kind: "enum" as const, value: area, options: areas }] : []),
          ]}
          applyLabel={t("kr.apply")}
          clearLabel={t("kr.all")}
          allLabel={t("kr.all")}
          clearHref="/admin/kpi-payout"
        >
          <a href={exportHref} className="rounded border border-slate-300 px-3 py-1.5 text-sm font-semibold text-slate-800" data-testid="kr-excel" download>
            {t("kr.excel")}
          </a>
        </FilterBar>
        <p className="text-sm text-slate-700" data-testid="kr-basis">
          {d.final ? t("kr.final") : d.through_date === null ? t("kr.not_started") : t("kr.projected", { date: d.through_date, elapsed: formatNumber(locale, d.days_elapsed), total: formatNumber(locale, d.days_total) })}
        </p>
        <p className="text-sm text-slate-700" data-testid="kr-totals">{t("kr.totals", { count: formatNumber(locale, d.row_count), amount: mtk(d.total_amount_mtk), earned: mtk(d.total_earned_mtk) })}</p>
        {d.truncated ? <p className="text-sm text-slate-600" data-testid="kr-truncated">{t("kr.truncated", { shown: formatNumber(locale, d.rows.length), count: formatNumber(locale, d.row_count) })}</p> : null}
        <DataTable columns={columns} rows={d.rows} rowKey={(r) => String(r.sr_user_id)} empty={t("kr.empty")} caption={d.name} />
      </Card>
    </div>
  );
}
