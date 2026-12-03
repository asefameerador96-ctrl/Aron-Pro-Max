// Approval policies (D-APPROVAL-CORE-05): one row per kind of change, the policy in force, and (for a Super Admin) the editor of the
// selected kind. A read-only view for the other roles that open the page. Server rendered; the editor is the client island.
import Link from "next/link";
import { DataTable, type Column } from "@/components/admin/kit/data-table";
import { Card, PageHeading } from "@/components/admin/kit/page";
import { levelsText, type ApprovalPolicyDetail, type ApprovalPolicyList } from "@/lib/admin/approvals";
import { formatBusinessDate, formatNumber, t, type Locale } from "@/lib/i18n";
import { subjectLabel } from "./approvals-view";
import { PolicyEditor } from "./policy-editor";

type Row = ApprovalPolicyList["items"][number];

export function PoliciesView({ locale, rows, selected, detail, canEdit, today }: { locale: Locale; rows: Row[]; selected: string | null; detail: ApprovalPolicyDetail | null; canEdit: boolean; today: string }) {
  const columns: Column<Row>[] = [
    { key: "subject", header: t(locale, "appr.pol.col.subject"), render: (r) => <span className="font-medium">{subjectLabel(locale, r.subject_type)}</span> },
    { key: "mode", header: t(locale, "appr.pol.col.mode"), render: (r) => t(locale, r.policy.mode === "direct" ? "appr.pol.mode.direct" : "appr.pol.mode.maker_checker") },
    { key: "levels", header: t(locale, "appr.pol.col.levels"), render: (r) => (r.policy.mode === "direct" ? "" : levelsText(r.policy)) },
    { key: "version", header: t(locale, "appr.pol.col.version"), align: "right", render: (r) => formatNumber(locale, r.latest_version, { useGrouping: false }) },
    { key: "pending", header: t(locale, "appr.pol.col.pending"), align: "right", render: (r) => formatNumber(locale, r.pending_count) },
    {
      key: "edit",
      header: t(locale, "appr.pol.col.edit"),
      render: (r) => (
        <Link href={`/admin/approvals/policies?type=${encodeURIComponent(r.subject_type)}`} className="text-accent underline" data-testid={`policy-${r.subject_type}`}>
          {t(locale, canEdit ? "appr.pol.edit" : "appr.pol.view")}
        </Link>
      ),
    },
  ];
  return (
    <div className="space-y-4" data-testid="policies-page">
      <PageHeading title={t(locale, "appr.pol.title")} intro={t(locale, "appr.pol.intro")} actions={<Link href="/admin/approvals" className="text-accent underline">{t(locale, "appr.back")}</Link>} />
      <Card>
        <DataTable columns={columns} rows={rows} rowKey={(r) => r.subject_type} empty={t(locale, "appr.pol.empty")} caption={t(locale, "appr.pol.title")} />
      </Card>
      {selected && detail ? (
        <Card title={t(locale, "appr.pol.editor", { subject: subjectLabel(locale, selected) })} testId="policy-editor-card">
          {canEdit ? <PolicyEditor key={`${selected}-${detail.latest_version}`} subjectType={selected} policy={detail.policy} latestVersion={detail.latest_version} today={today} /> : <p className="text-secondary" data-testid="policy-readonly">{t(locale, "appr.pol.readonly")}</p>}
          <h3 className="mt-6 text-label text-secondary">{t(locale, "appr.pol.history")}</h3>
          {detail.history.length === 0 ? (
            <p className="mt-1 text-secondary">{t(locale, "appr.pol.history_empty")}</p>
          ) : (
            <ul className="mt-1 space-y-1" data-testid="policy-history">
              {detail.history.map((h) => (
                <li key={h.version} className="break-words">
                  {t(locale, "appr.pol.history_row", { version: h.version, mode: t(locale, h.mode === "direct" ? "appr.pol.mode.direct" : "appr.pol.mode.maker_checker"), date: h.effective_from ? formatBusinessDate(locale, h.effective_from) : "" })}
                  {h.mode === "maker_checker" ? <span className="text-secondary"> · {levelsText({ ...h, version: h.version })}</span> : null}
                  <span className="block text-secondary">{h.change_reason}</span>
                </li>
              ))}
            </ul>
          )}
        </Card>
      ) : null}
    </div>
  );
}
