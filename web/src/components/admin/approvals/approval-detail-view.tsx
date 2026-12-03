// One approval request (D-APPROVAL-CORE-05): what changes (summary and before/after), the policy it was made under, the timeline, and the
// decision controls. Server rendered; the controls are the one client island.
import Link from "next/link";
import { Card, PageHeading } from "@/components/admin/kit/page";
import { StatusChip } from "@/components/kit/chip";
import { levelStates, roleKey, STATUS_KEYS, STATUS_TONE, summaryDiff, summaryRows, type ApprovalRequest, type ApprovalTimelineEvent } from "@/lib/admin/approvals";
import { formatBusinessDate, formatDateTime, formatNumber, t, type Locale, type MessageKey } from "@/lib/i18n";
import { ApprovalActions } from "./approval-actions";
import { subjectLabel } from "./approvals-view";

function eventText(locale: Locale, e: ApprovalTimelineEvent): string {
  const by = e.username ? ` ${t(locale, "appr.tl.by", { name: e.username })}` : "";
  switch (e.kind) {
    case "approved_level": return t(locale, "appr.tl.approved_level", { level: e.level ?? 0 }) + by;
    case "rejected": return t(locale, "appr.tl.rejected", { level: e.level ?? 0 }) + by;
    case "superseded": return t(locale, "appr.tl.superseded", { id: e.superseded_by ?? 0 });
    case "submitted": return t(locale, "appr.tl.submitted") + by;
    case "withdrawn": return t(locale, "appr.tl.withdrawn");
    case "expired": return t(locale, "appr.tl.expired");
    case "applied": return t(locale, "appr.tl.applied");
  }
}

export function ApprovalDetailView({ locale, r, viewerId }: { locale: Locale; r: ApprovalRequest; viewerId: number }) {
  const num = (n: bigint) => formatNumber(locale, Number(n));
  const diff = summaryDiff(r.subject_type, r.summary);
  const states = levelStates(r);
  const stateKey: Record<string, MessageKey> = { now: "appr.detail.level_now", skipped: "appr.detail.level_skipped", done: "appr.detail.level", later: "appr.detail.level" };
  return (
    <div className="space-y-4" data-testid="approval-detail">
      <PageHeading
        title={t(locale, "appr.detail.title", { id: r.request_id })}
        intro={subjectLabel(locale, r.subject_type)}
        actions={<Link href="/admin/approvals" className="text-accent underline">{t(locale, "appr.back")}</Link>}
      />
      <Card>
        <div className="flex flex-wrap items-center gap-3">
          <StatusChip tone={STATUS_TONE[r.status]} testId="detail-status">{t(locale, STATUS_KEYS[r.status])}</StatusChip>
          {r.status === "pending" ? <span>{t(locale, "appr.level_of", { level: r.current_level, total: r.levels_required })}</span> : null}
          <span className="text-secondary">{t(locale, "appr.detail.maker")}: {r.maker_username ?? `#${r.maker_user_id}`} ({t(locale, roleKey(r.maker_role))})</span>
          <span className="text-secondary">{formatBusinessDate(locale, r.business_date)}</span>
        </div>
        <p className="mt-3 break-words"><span className="font-medium">{t(locale, "appr.detail.reason")}: </span>{r.reason}</p>
        {r.value_mtk !== null ? <p className="mt-1">{t(locale, "appr.detail.value")}: {formatNumber(locale, r.value_mtk)}</p> : null}
        {r.expires_at ? <p className="mt-1 text-secondary">{t(locale, "appr.detail.expires")}: {formatDateTime(locale, r.expires_at)}</p> : null}
      </Card>

      <Card title={t(locale, "appr.detail.summary")} testId="summary">
        <dl className="grid grid-cols-1 gap-x-6 gap-y-2 sm:grid-cols-2">
          {summaryRows(r.summary, num).map((row) => (
            <div key={row.key} className="min-w-0">
              <dt className="text-label text-secondary">{t(locale, row.labelKey)}</dt>
              <dd className="break-words tabular-nums">{row.value}</dd>
            </div>
          ))}
        </dl>
        {diff ? (
          <div className="mt-4" data-testid="diff">
            <h3 className="text-label text-secondary">{t(locale, "appr.diff.title")}</h3>
            <table className="mt-1 text-table">
              <tbody>
                <tr><th scope="row" className="pe-4 text-start font-normal">{t(locale, "appr.diff.before")}</th><td className="tabular-nums" data-testid="diff-before">{num(diff.before)}</td></tr>
                <tr><th scope="row" className="pe-4 text-start font-normal">{t(locale, "appr.diff.after")}</th><td className="tabular-nums" data-testid="diff-after">{num(diff.after)}</td></tr>
                <tr><th scope="row" className="pe-4 text-start font-normal">{t(locale, "appr.diff.delta")}</th><td className="tabular-nums" data-testid="diff-delta">{diff.delta > 0n ? "+" : ""}{num(diff.delta)}</td></tr>
              </tbody>
            </table>
          </div>
        ) : null}
        <p className="mt-3 break-all text-xs text-secondary">{t(locale, "appr.detail.hash")}: {r.payload_hash}</p>
      </Card>

      <Card title={t(locale, "appr.detail.policy")} testId="policy-card">
        <p className="text-secondary">{t(locale, "appr.detail.policy_version", { version: r.policy_version })}</p>
        <ol className="mt-2 space-y-1">
          {states.map((s) => (
            <li key={s.level} data-state={s.state} className={s.state === "now" ? "font-semibold" : s.state === "skipped" ? "text-secondary" : ""}>
              {t(locale, stateKey[s.state]!, { level: s.level })}: {r.policy.levels[s.level - 1]!.roles.map((x) => t(locale, roleKey(x))).join(", ")}
            </li>
          ))}
        </ol>
      </Card>

      <Card title={t(locale, "appr.detail.timeline")} testId="timeline">
        <ol className="space-y-2">
          {r.timeline.map((e, i) => (
            <li key={i} className="min-w-0" data-kind={e.kind}>
              <span className="font-medium">{eventText(locale, e)}</span>
              <span className="text-secondary"> · {formatDateTime(locale, e.at)}</span>
              {e.comment ? <p className="break-words text-secondary">{e.comment}</p> : null}
            </li>
          ))}
        </ol>
      </Card>

      <Card>
        <ApprovalActions requestId={r.request_id} rowVersion={r.row_version} canDecide={r.can_decide} canWithdraw={r.can_withdraw} isMaker={r.maker_user_id === viewerId} pending={r.status === "pending"} />
      </Card>
    </div>
  );
}
