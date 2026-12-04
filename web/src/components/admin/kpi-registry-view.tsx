// KPI registry pages (D-OWNER-CONFIG-PORTALS-01): the list of definitions in force with the next scheduled version and any pending
// approval, and the detail of one key with its history and the form for the next version. Server rendered; the form is the client island.
import Link from "next/link";
import { DataTable, type Column } from "@/components/admin/kit/data-table";
import { Card, PageHeading } from "@/components/admin/kit/page";
import { KpiDefEditor } from "@/components/admin/kpi-def-editor";
import { draftOf, measureKey, unitKey, type KpiDefDetail, type KpiDefList, type KpiDefVersion, type KpiMeasureCatalogue } from "@/lib/admin/kpi-registry";
import { formatNumber, t, type Locale } from "@/lib/i18n";
import type { MessageKey } from "@/lib/i18n";

type Row = KpiDefList["items"][number];

export function filtersText(locale: Locale, f: KpiDefVersion["filters"]): string {
  const parts: string[] = [];
  if (f.brand_ids?.length) parts.push(t(locale, "kreg.filter.brands", { ids: f.brand_ids.join(", ") }));
  if (f.sku_ids?.length) parts.push(t(locale, "kreg.filter.skus", { ids: f.sku_ids.length > 8 ? `${f.sku_ids.slice(0, 8).join(", ")}…` : f.sku_ids.join(", ") }));
  if (f.category_codes?.length) parts.push(t(locale, "kreg.filter.categories", { ids: f.category_codes.map((c) => t(locale, `kreg.cat.${c}` as MessageKey)).join(", ") }));
  return parts.length ? parts.join(" · ") : t(locale, "kreg.filter.none");
}

export function rolesText(locale: Locale, roles: readonly string[], all: number): string {
  return roles.length >= all ? t(locale, "kreg.roles.all") : t(locale, "kreg.roles.some", { n: formatNumber(locale, roles.length), list: roles.join(", ") });
}

const label = (locale: Locale, v: KpiDefVersion) => (locale === "bn" ? v.label_bn : v.label_en);
const measureText = (locale: Locale, code: string) => {
  const k = measureKey(code);
  return k ? t(locale, k) : code;
};
const unitText = (locale: Locale, code: string) => {
  const k = unitKey(code);
  return k ? t(locale, k) : code;
};

export function KpiRegistryView({ locale, list, catalogue, canEdit, today }: { locale: Locale; list: KpiDefList; catalogue: KpiMeasureCatalogue; canEdit: boolean; today: string }) {
  const all = catalogue.roles.length;
  const columns: Column<Row>[] = [
    { key: "label", header: t(locale, "kreg.col.label"), render: (r) => <span className="break-words font-medium">{r.current ? label(locale, r.current) : (r.scheduled ? label(locale, r.scheduled) : r.key)}</span> },
    { key: "key", header: t(locale, "kreg.col.key"), render: (r) => <code className="break-all">{r.key}</code> },
    { key: "measure", header: t(locale, "kreg.col.measure"), render: (r) => (r.current ? measureText(locale, r.current.measure) : "") },
    { key: "filters", header: t(locale, "kreg.col.filters"), render: (r) => (r.current ? <span className="break-words">{filtersText(locale, r.current.filters)}</span> : "") },
    { key: "roles", header: t(locale, "kreg.col.roles"), render: (r) => (r.current ? <span className="break-words">{rolesText(locale, r.current.roles, all)}</span> : "") },
    { key: "order", header: t(locale, "kreg.col.order"), align: "right", render: (r) => (r.current ? formatNumber(locale, r.current.display_order, { useGrouping: false }) : "") },
    {
      key: "state",
      header: t(locale, "kreg.col.state"),
      render: (r) => (
        <span className="break-words">
          {r.current ? t(locale, r.current.active ? "kreg.state.active" : "kreg.state.retired") : t(locale, "kreg.state.none")}
          {r.scheduled ? <span className="block text-secondary">{t(locale, "kreg.scheduled", { version: formatNumber(locale, r.scheduled.version, { useGrouping: false }), month: r.scheduled.effective_from.slice(0, 7) })}</span> : null}
          {r.pending_approval_request_id ? (
            <Link href={`/admin/approvals/${r.pending_approval_request_id}`} className="block text-accent underline">
              {t(locale, "kreg.pending")}
            </Link>
          ) : null}
        </span>
      ),
    },
    {
      key: "open",
      header: t(locale, "kreg.col.open"),
      render: (r) => (
        <Link href={`/admin/kpi-registry/${encodeURIComponent(r.key)}`} className="text-accent underline" data-testid={`kpi-open-${r.key}`}>
          {t(locale, "kreg.open")}
        </Link>
      ),
    },
  ];
  return (
    <div className="space-y-4" data-testid="kpi-registry-page">
      <PageHeading title={t(locale, "kreg.title")} intro={t(locale, "kreg.intro")} caption={t(locale, "kreg.as_of", { date: list.as_of })} />
      <Card>
        <DataTable columns={columns} rows={list.items} rowKey={(r) => r.key} empty={t(locale, "kreg.empty")} caption={t(locale, "kreg.title")} />
      </Card>
      {canEdit ? (
        <Card title={t(locale, "kreg.new")} testId="kpi-new-card">
          <p className="mb-3 text-secondary">{t(locale, "kreg.new_intro")}</p>
          <KpiDefEditor catalogue={catalogue} today={today} latestVersion={0} keyEditable />
        </Card>
      ) : (
        <p className="text-secondary" data-testid="kpi-read-only">{t(locale, "kreg.read_only")}</p>
      )}
    </div>
  );
}

export function KpiDetailView({ locale, detail, catalogue, canEdit, today }: { locale: Locale; detail: KpiDefDetail; catalogue: KpiMeasureCatalogue; canEdit: boolean; today: string }) {
  const all = catalogue.roles.length;
  const latest = detail.versions[0];
  const columns: Column<KpiDefVersion>[] = [
    { key: "version", header: t(locale, "kreg.col.version"), align: "right", render: (v) => formatNumber(locale, v.version, { useGrouping: false }) },
    { key: "from", header: t(locale, "kreg.col.from"), render: (v) => v.effective_from.slice(0, 7) },
    { key: "label", header: t(locale, "kreg.col.label"), render: (v) => <span className="break-words">{label(locale, v)}</span> },
    { key: "measure", header: t(locale, "kreg.col.measure"), render: (v) => measureText(locale, v.measure) },
    { key: "unit", header: t(locale, "kreg.col.unit"), render: (v) => unitText(locale, v.unit) },
    { key: "filters", header: t(locale, "kreg.col.filters"), render: (v) => <span className="break-words">{filtersText(locale, v.filters)}</span> },
    { key: "roles", header: t(locale, "kreg.col.roles"), render: (v) => <span className="break-words">{rolesText(locale, v.roles, all)}</span> },
    { key: "order", header: t(locale, "kreg.col.order"), align: "right", render: (v) => formatNumber(locale, v.display_order, { useGrouping: false }) },
    { key: "state", header: t(locale, "kreg.col.state"), render: (v) => t(locale, v.active ? "kreg.state.active" : "kreg.state.retired") },
    { key: "reason", header: t(locale, "kreg.col.reason"), render: (v) => <span className="break-words text-secondary">{v.change_reason ?? ""}</span> },
  ];
  return (
    <div className="space-y-4" data-testid="kpi-detail-page">
      <PageHeading title={latest ? label(locale, latest) : detail.key} intro={detail.key} actions={<Link href="/admin/kpi-registry" className="text-accent underline">{t(locale, "kreg.back")}</Link>} />
      {detail.pending_approval_request_id ? (
        <p className="rounded border border-slate-300 p-3" role="status" data-testid="kpi-pending">
          {t(locale, "kreg.pending")}{" "}
          <Link href={`/admin/approvals/${detail.pending_approval_request_id}`} className="text-accent underline">{t(locale, "kreg.pending_link")}</Link>
        </p>
      ) : null}
      <Card title={t(locale, "kreg.history")}>
        <DataTable columns={columns} rows={detail.versions} rowKey={(v) => String(v.version)} empty={t(locale, "kreg.history_empty")} caption={t(locale, "kreg.history")} />
      </Card>
      {canEdit && latest ? (
        <Card title={t(locale, "kreg.revise")} testId="kpi-revise-card">
          <p className="mb-3 text-secondary">{t(locale, "kreg.revise_intro")}</p>
          <KpiDefEditor key={`${detail.key}-${detail.latest_version}`} catalogue={catalogue} initial={draftOf(latest, today)} today={today} latestVersion={detail.latest_version} keyEditable={false} testId="kpi-revise" />
        </Card>
      ) : (
        <p className="text-secondary">{t(locale, "kreg.read_only")}</p>
      )}
    </div>
  );
}
