// Call review (D-CALLDETAIL-01): a row per call of the day in the caller's reach, each opening its detail. Presentational, like the flagged memos view:
// the page reads the API and passes the outcome, so every state (error, empty, rows, paging, a date that has not come) is testable without a server.
import Link from "next/link";
import { RetryButton } from "@/components/dash/table-actions";
import { DataTable, type Column } from "@/components/admin/kit/data-table";
import { Banner } from "@/components/kit/banner";
import { ButtonLink } from "@/components/kit/button";
import { StatusChip } from "@/components/kit/chip";
import { EmptyState } from "@/components/kit/empty-state";
import type { ApiOutcome } from "@/lib/api/client";
import type { CallReviewPage, CallReviewRow, CallsQuery } from "@/lib/dash/calls";
import { formatBusinessDate, problemMessage, t, type Locale, type MessageKey } from "@/lib/i18n";
import { clock, distance } from "@/lib/national/fmt";

export interface CallsViewProps {
  locale: Locale;
  today: string;
  query: CallsQuery;
  /** null when the date was refused before asking (`query.future`). */
  result: ApiOutcome<CallReviewPage> | null;
  firstHref: string | null;
  nextHref: string | null;
  resetHref: string;
}

const NETS = ["wifi", "cellular", "ethernet", "other", "none"] as const;

function connectionCell(locale: Locale, c: CallReviewRow["connection"]) {
  if (!c) return <span className="text-secondary" data-testid="call-row-conn-none">{t(locale, "calls.conn.none")}</span>;
  const net = (NETS as readonly string[]).includes(c.net_type) ? t(locale, `calls.net.${c.net_type}` as MessageKey) : c.net_type;
  return (
    <StatusChip tone={c.online ? "success" : "offline"} icon={null} data-net={c.net_type} data-testid="call-row-conn">
      {net}
    </StatusChip>
  );
}

function photoCell(locale: Locale, r: CallReviewRow) {
  if (r.photo_uuid) return t(locale, "calls.photo.has");
  if (r.skip_reason) return `${t(locale, "calls.photo.skipped")} · ${r.skip_reason}`;
  return t(locale, "calls.photo.missing");
}

export function CallsView({ locale, today, query, result, firstHref, nextHref, resetHref }: CallsViewProps) {
  const columns: Column<CallReviewRow>[] = [
    { key: "time", header: t(locale, "calls.col.time"), render: (r) => <span className="tabular-nums">{clock(locale, r.opened_at)}</span> },
    {
      key: "outlet",
      header: t(locale, "calls.col.outlet"),
      render: (r) => (
        <Link href={`/calls/${r.visit_uuid}`} className="text-accent underline [overflow-wrap:anywhere]" data-testid={`call-open-${r.visit_uuid}`} aria-label={`${t(locale, "calls.open")}: ${r.outlet_name}`}>
          {r.outlet_name}
        </Link>
      ),
    },
    { key: "user", header: t(locale, "calls.col.user"), render: (r) => r.user_name },
    { key: "distance", header: t(locale, "calls.col.distance"), align: "right", render: (r) => (r.distance_m === null ? <span className="text-secondary">—</span> : distance(locale, r.distance_m)) },
    { key: "conn", header: t(locale, "calls.col.connection"), render: (r) => connectionCell(locale, r.connection) },
    { key: "photo", header: t(locale, "calls.col.photo"), render: (r) => photoCell(locale, r) },
    {
      key: "flags",
      header: t(locale, "calls.col.flags"),
      render: (r) => (
        <span className="flex flex-wrap gap-1">
          {r.fix_is_mock ? <StatusChip tone="danger" icon={null}>{t(locale, "calls.flag.mock")}</StatusChip> : null}
          {r.reason_code_unlisted ? <StatusChip tone="accent" icon={null}>{t(locale, "calls.flag.unlisted")}</StatusChip> : null}
        </span>
      ),
    },
  ];
  return (
    <div className="space-y-4" data-testid="calls">
      <header className="min-w-0">
        <h1 className="text-heading text-primary">{t(locale, "calls.title")}</h1>
        <p className="text-body text-secondary">{t(locale, "calls.intro")}</p>
      </header>
      <form method="get" className="glass-card flex flex-wrap items-end gap-3 p-(--card-pad)" data-testid="calls-filter">
        <label className="text-label text-secondary">
          {t(locale, "calls.date")}
          <input type="date" name="date" defaultValue={query.date} max={today} className="mt-1 block min-h-(--ctl-h) rounded-chip border border-input bg-raised px-3 text-body text-primary focus-visible:outline-(length:--focus-w) focus-visible:outline-offset-2 outline-focus" />
        </label>
        <div className="flex flex-wrap gap-2">
          <button type="submit" className="inline-flex min-h-(--ctl-h) items-center justify-center rounded-full border border-divider bg-raised px-5 text-body-strong text-accent hover:bg-pressed focus-visible:outline-(length:--focus-w) focus-visible:outline-offset-2 outline-focus">
            {t(locale, "common.filter")}
          </button>
          <Link href={resetHref} data-testid="calls-reset" className="inline-flex min-h-(--ctl-h) items-center rounded-full px-4 text-body-strong text-accent hover:bg-pressed focus-visible:outline-(length:--focus-w) focus-visible:outline-offset-2 outline-focus">
            {t(locale, "dashboard.filter.reset")}
          </Link>
        </div>
      </form>
      {query.future ? (
        <Banner tone="warning" role="alert" testId="calls-future">{t(locale, "calls.date_future")}</Banner>
      ) : result === null ? null : !result.ok ? (
        <Banner tone="danger" role="alert" testId="calls-error" action={result.status === 403 || result.status === 400 ? undefined : <RetryButton msg={t(locale, "table.retry")} />}>
          {problemMessage(locale, result.problem.code)}
        </Banner>
      ) : result.data.items.length === 0 ? (
        <EmptyState testId="calls-empty" icon="inbox" title={t(locale, "calls.empty.title")} body={t(locale, "calls.empty.body")} />
      ) : (
        <>
          <p className="text-caption text-secondary">{formatBusinessDate(locale, query.date)}</p>
          <DataTable columns={columns} rows={result.data.items} rowKey={(r) => r.visit_uuid} empty={t(locale, "common.empty")} caption={t(locale, "calls.title")} />
          <nav className="flex flex-wrap items-center justify-between gap-2" aria-label={t(locale, "calls.paging")} data-testid="calls-paging">
            {firstHref ? <ButtonLink href={firstHref} variant="secondary" testId="calls-first">{t(locale, "calls.first_page")}</ButtonLink> : <span />}
            {nextHref ? <ButtonLink href={nextHref} variant="secondary" testId="calls-next">{t(locale, "common.next")}</ButtonLink> : <span className="text-caption text-secondary" data-testid="calls-end">{t(locale, "calls.end")}</span>}
          </nav>
        </>
      )}
    </div>
  );
}
