// Approvals list (D-APPROVAL-CORE-05): the inbox (waiting for me), my requests, and everything in my reach. Server rendered; the scope is the API's.
import Link from "next/link";
import { DataTable, type Column } from "@/components/admin/kit/data-table";
import { Card, NextLink, PageHeading } from "@/components/admin/kit/page";
import { StatusChip } from "@/components/kit/chip";
import { APPROVAL_STATUSES, APPROVAL_VIEWS, STATUS_KEYS, STATUS_TONE, SUBJECT_KEYS, summaryLine, type ApprovalStatus, type ApprovalSummary, type ApprovalView } from "@/lib/admin/approvals";
import { formatBusinessDate, formatNumber, t, type Locale, type MessageKey } from "@/lib/i18n";

const VIEW_KEYS: Record<ApprovalView, MessageKey> = { inbox: "appr.tab.inbox", mine: "appr.tab.mine", all: "appr.tab.all" };
const EMPTY_KEYS: Record<ApprovalView, MessageKey> = { inbox: "appr.empty.inbox", mine: "appr.empty.mine", all: "appr.empty.all" };

export const subjectLabel = (locale: Locale, type: string): string => t(locale, SUBJECT_KEYS[type] ?? "appr.subject.other") + (SUBJECT_KEYS[type] ? "" : ` (${type})`);

function href(view: ApprovalView, status?: ApprovalStatus, cursor?: string | null): string {
  const q = new URLSearchParams();
  if (view !== "inbox") q.set("view", view);
  if (status && view !== "inbox") q.set("status", status);
  if (cursor) q.set("cursor", cursor);
  const s = q.toString();
  return `/admin/approvals${s ? `?${s}` : ""}`;
}

export function ApprovalsView({ locale, view, status, rows, nextCursor, canSeePolicies }: { locale: Locale; view: ApprovalView; status?: ApprovalStatus; rows: ApprovalSummary[]; nextCursor: string | null; canSeePolicies: boolean }) {
  const fmt = (n: bigint) => formatNumber(locale, Number(n));
  const columns: Column<ApprovalSummary>[] = [
    { key: "subject", header: t(locale, "appr.col.subject"), render: (r) => <span className="font-medium">{subjectLabel(locale, r.subject_type)}</span> },
    { key: "summary", header: t(locale, "appr.col.summary"), render: (r) => summaryLine(r.summary, (k) => t(locale, k), fmt) },
    { key: "maker", header: t(locale, "appr.col.maker"), render: (r) => r.maker_username ?? `#${r.maker_user_id}` },
    { key: "status", header: t(locale, "appr.col.status"), render: (r) => <StatusChip tone={STATUS_TONE[r.status]} testId={`status-${r.request_id}`}>{t(locale, STATUS_KEYS[r.status])}</StatusChip> },
    { key: "level", header: t(locale, "appr.col.level"), render: (r) => (r.status === "pending" ? t(locale, "appr.level_of", { level: r.current_level, total: r.levels_required }) : "") },
    { key: "date", header: t(locale, "appr.col.date"), render: (r) => formatBusinessDate(locale, r.business_date) },
    { key: "open", header: t(locale, "appr.col.open"), render: (r) => <Link href={`/admin/approvals/${r.request_id}`} className="text-accent underline" data-testid={`open-${r.request_id}`}>{t(locale, "appr.open")}</Link> },
  ];
  return (
    <div className="space-y-4" data-testid="approvals-page">
      <PageHeading title={t(locale, "appr.title")} intro={t(locale, "appr.intro")} actions={canSeePolicies ? <Link href="/admin/approvals/policies" className="text-accent underline" data-testid="policies-link">{t(locale, "appr.policies_link")}</Link> : undefined} />
      <nav aria-label={t(locale, "appr.title")} className="flex flex-wrap gap-2" data-testid="approvals-tabs">
        {APPROVAL_VIEWS.map((v) => (
          <Link key={v} href={href(v)} aria-current={v === view ? "page" : undefined} className={`rounded-full border px-3 py-1.5 text-sm ${v === view ? "border-brand-600 bg-brand-600 text-white" : "border-slate-300 text-slate-800 hover:bg-slate-100"}`} data-testid={`tab-${v}`}>
            {t(locale, VIEW_KEYS[v])}
          </Link>
        ))}
      </nav>
      {view !== "inbox" ? (
        <nav aria-label={t(locale, "appr.filter.status")} className="flex flex-wrap items-center gap-2 text-sm" data-testid="status-filter">
          <span className="text-secondary">{t(locale, "appr.filter.status")}</span>
          {[undefined, ...APPROVAL_STATUSES].map((s) => (
            <Link key={s ?? "any"} href={href(view, s)} aria-current={s === status ? "true" : undefined} className={`rounded border px-2 py-1 ${s === status ? "border-brand-600 font-semibold" : "border-slate-300"}`}>
              {s ? t(locale, STATUS_KEYS[s]) : t(locale, "appr.filter.any")}
            </Link>
          ))}
        </nav>
      ) : null}
      <Card>
        <DataTable columns={columns} rows={rows} rowKey={(r) => String(r.request_id)} empty={t(locale, EMPTY_KEYS[view])} caption={t(locale, VIEW_KEYS[view])} />
      </Card>
      <NextLink href={nextCursor ? href(view, status, nextCursor) : null} label={t(locale, "common.next")} />
    </div>
  );
}
