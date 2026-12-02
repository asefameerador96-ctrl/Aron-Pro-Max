// Call detail (D-CALLDETAIL-01): the facts of one call: the place check, the force-sale distance against its limit, the connection the phone had when the call
// closed, and the phone's own position. Presentational: the page reads the API and passes the outcome, so every state (error, not found, rows with and without
// connection facts) is testable without a server. Long Bangla names wrap (overflow-wrap anywhere), nothing is cut.
import Link from "next/link";
import type { ReactNode } from "react";
import { RetryButton } from "@/components/dash/table-actions";
import { Banner } from "@/components/kit/banner";
import { ButtonLink } from "@/components/kit/button";
import { StatusChip, type ChipTone } from "@/components/kit/chip";
import { EmptyState } from "@/components/kit/empty-state";
import type { ApiOutcome } from "@/lib/api/client";
import type { CallDetail } from "@/lib/dash/calls";
import { formatBusinessDate, formatDateTime, formatNumber, problemMessage, t, type Locale, type MessageKey } from "@/lib/i18n";
import { distance } from "@/lib/national/fmt";

type Conn = NonNullable<CallDetail["connection"]>;

const VERDICT_TONE: Record<string, ChipTone> = { in_range: "success", out_of_range: "warning", accuracy_too_low: "warning", no_fix: "offline", mocked: "danger", no_outlet_location: "warning" };
const ACTION_TONE: Record<string, ChipTone> = { sale_allowed: "success", force_sale: "warning", blocked: "danger" };

/** A coded value in the language of the page; a value the server may add later is shown as given, never a missing key. */
function coded(locale: Locale, prefix: string, known: readonly string[], v: string): string {
  return known.includes(v) ? t(locale, `${prefix}.${v}` as MessageKey) : v;
}
const VERDICTS = ["in_range", "out_of_range", "accuracy_too_low", "no_fix", "mocked", "no_outlet_location"] as const;
const ACTIONS = ["sale_allowed", "force_sale", "blocked"] as const;
const BASES = ["master", "provisional", "placeholder", "none"] as const;
const KINDS = ["sr_call", "amo_control_call", "amo_joint_call", "tso_visit", "web_entry"] as const;
const NETS = ["wifi", "cellular", "ethernet", "other", "none"] as const;

const dash = <span className="text-secondary">—</span>;
const yesNo = (locale: Locale, v: boolean | null | undefined): ReactNode => (v === null || v === undefined ? t(locale, "calls.f.unknown") : t(locale, v ? "common.yes" : "common.no"));
const coordText = (locale: Locale, v: number): string => formatNumber(locale, v, { useGrouping: false, maximumFractionDigits: 6 });
const coord = (locale: Locale, v: number | null | undefined): ReactNode => (v === null || v === undefined ? dash : coordText(locale, v));

function Facts({ items, testId }: { items: { label: string; value: ReactNode; testId?: string }[]; testId?: string }) {
  return (
    <dl className="grid grid-cols-1 gap-x-6 gap-y-3 min-[560px]:grid-cols-2" data-testid={testId}>
      {items.map((i) => (
        <div key={i.label} className="min-w-0" data-testid={i.testId}>
          <dt className="text-label text-secondary">{i.label}</dt>
          <dd className="text-body text-primary [overflow-wrap:anywhere]">{i.value}</dd>
        </div>
      ))}
    </dl>
  );
}

function Section({ title, testId, children }: { title: string; testId: string; children: ReactNode }) {
  return (
    <section className="glass-card space-y-3 p-(--card-pad)" data-testid={testId} aria-label={title}>
      <h2 className="text-body-strong text-accent">{title}</h2>
      {children}
    </section>
  );
}

export function ConnectionFacts({ locale, c }: { locale: Locale; c: Conn }) {
  const printPos = c.print_lat !== null && c.print_lat !== undefined && c.print_lng !== null && c.print_lng !== undefined
    ? `${coordText(locale, c.print_lat)}, ${coordText(locale, c.print_lng)}${c.print_accuracy_m !== null && c.print_accuracy_m !== undefined ? ` (± ${formatNumber(locale, c.print_accuracy_m, { maximumFractionDigits: 0 })} ${t(locale, "nat.unit.m")})` : ""}`
    : null;
  return (
    <Facts
      testId="call-connection-facts"
      items={[
        { label: t(locale, "calls.f.net"), value: <span data-testid="call-net">{coded(locale, "calls.net", NETS, c.net_type)}</span> },
        { label: t(locale, "calls.f.online"), value: yesNo(locale, c.online), testId: "call-online" },
        { label: t(locale, "calls.f.signal"), value: c.signal_dbm === null || c.signal_dbm === undefined ? dash : t(locale, "calls.f.dbm", { n: formatNumber(locale, c.signal_dbm, { useGrouping: false }) }), testId: "call-signal" },
        { label: t(locale, "calls.f.printer"), value: yesNo(locale, c.printer_connected), testId: "call-printer" },
        { label: t(locale, "calls.f.print_pos"), value: printPos ?? dash, testId: "call-print-pos" },
      ]}
    />
  );
}

export interface CallDetailViewProps {
  locale: Locale;
  result: ApiOutcome<CallDetail>;
  /** The review list the back link returns to (the day of the call when known). */
  backHref: string;
}

export function CallDetailView({ locale, result, backHref }: CallDetailViewProps) {
  const header = (title: string, sub?: string) => (
    <header className="flex flex-wrap items-end justify-between gap-3">
      <div className="min-w-0">
        <h1 className="text-heading text-primary">{title}</h1>
        {sub ? <p className="text-body text-secondary [overflow-wrap:anywhere]">{sub}</p> : null}
      </div>
      <ButtonLink href={backHref} variant="secondary" icon="chevron-left" testId="call-back">{t(locale, "calls.detail.back")}</ButtonLink>
    </header>
  );
  if (!result.ok) {
    return (
      <div className="space-y-4" data-testid="call-detail">
        {header(t(locale, "calls.detail.title"))}
        {result.status === 404 ? (
          <EmptyState testId="call-not-found" icon="info" title={t(locale, "calls.detail.not_found")} body={t(locale, "calls.detail.not_found_body")} />
        ) : (
          <Banner tone="danger" role="alert" testId="call-error" action={result.status === 403 || result.status === 400 ? undefined : <RetryButton msg={t(locale, "table.retry")} />}>
            {problemMessage(locale, result.problem.code)}
          </Banner>
        )}
      </div>
    );
  }
  const d = result.data;
  const limit = distance(locale, d.force_sale_max_m);
  const measured = d.distance_m ?? null;
  return (
    <div className="space-y-4" data-testid="call-detail">
      {header(t(locale, "calls.detail.title"), `${d.outlet_name} · ${formatBusinessDate(locale, d.business_date)}`)}
      {d.reason_code_unlisted ? <Banner tone="info" role="note" testId="call-unlisted">{t(locale, "calls.unlisted")}</Banner> : null}
      <Section title={t(locale, "calls.sec.call")} testId="call-sec-call">
        <Facts
          items={[
            { label: t(locale, "calls.f.outlet"), value: d.outlet_name },
            { label: t(locale, "calls.f.user"), value: d.user_name },
            { label: t(locale, "calls.f.route"), value: d.route_id === null ? t(locale, "calls.f.no_route") : formatNumber(locale, d.route_id, { useGrouping: false }) },
            { label: t(locale, "calls.f.kind"), value: coded(locale, "calls.kind", KINDS, d.visit_kind) },
            { label: t(locale, "calls.f.date"), value: formatBusinessDate(locale, d.business_date) },
            { label: t(locale, "calls.f.opened"), value: formatDateTime(locale, d.opened_at) },
            { label: t(locale, "calls.f.ended"), value: d.ended_at ? formatDateTime(locale, d.ended_at) : t(locale, "calls.f.not_closed") },
            { label: t(locale, "calls.f.outcome"), value: d.outcome_code ?? dash },
            { label: t(locale, "calls.f.declined"), value: yesNo(locale, d.call_declined) },
            { label: t(locale, "calls.f.zero_sale"), value: yesNo(locale, d.is_zero_sale) },
          ]}
        />
      </Section>
      <Section title={t(locale, "calls.sec.place")} testId="call-sec-place">
        <Facts
          items={[
            { label: t(locale, "calls.f.phone_verdict"), value: <StatusChip tone={VERDICT_TONE[d.geo_verdict] ?? "quiet"} data-verdict={d.geo_verdict}>{coded(locale, "calls.verdict", VERDICTS, d.geo_verdict)}</StatusChip> },
            { label: t(locale, "calls.f.server_verdict"), value: d.server_verdict ? <StatusChip tone={VERDICT_TONE[d.server_verdict] ?? "quiet"} data-verdict={d.server_verdict}>{coded(locale, "calls.verdict", VERDICTS, d.server_verdict)}</StatusChip> : t(locale, "calls.f.server_pending") },
            { label: t(locale, "calls.f.action"), value: <StatusChip tone={ACTION_TONE[d.geo_action] ?? "quiet"} data-action={d.geo_action}>{coded(locale, "calls.action", ACTIONS, d.geo_action)}</StatusChip> },
            { label: t(locale, "calls.f.distance"), value: measured === null ? dash : distance(locale, measured), testId: "call-distance" },
            { label: t(locale, "calls.f.server_distance"), value: d.server_distance_m === null || d.server_distance_m === undefined ? dash : distance(locale, d.server_distance_m) },
            { label: t(locale, "calls.f.radius"), value: distance(locale, d.radius_m_used) },
            { label: t(locale, "calls.f.basis"), value: coded(locale, "calls.basis", BASES, d.location_basis) },
            {
              label: t(locale, "calls.f.basis_now"),
              value: d.outlet_location_basis ? (
                <StatusChip tone={d.outlet_location_basis === "provisional" ? "warning" : "quiet"} data-basis={d.outlet_location_basis}>{coded(locale, "calls.basis", BASES, d.outlet_location_basis)}</StatusChip>
              ) : dash,
              testId: "call-basis-now",
            },
          ]}
        />
        {d.outlet_location_basis === "provisional" ? (
          <Banner tone="warning" role="note" testId="call-provisional" action={<Link href="/admin/outlet-requests?flag=provisional_base" className="text-body-strong text-accent underline" data-testid="call-provisional-link">{t(locale, "calls.provisional.open_queue")}</Link>}>
            {t(locale, "calls.provisional.note")}
          </Banner>
        ) : null}
      </Section>
      {d.force_sale ? (
        <Section title={t(locale, "calls.sec.force")} testId="call-sec-force">
          <p className="text-body [overflow-wrap:anywhere]" data-testid="call-force-line">
            {measured === null ? t(locale, "calls.force.no_distance") : t(locale, "calls.force.line", { distance: distance(locale, measured), limit })}
          </p>
          {d.beyond_force_limit ? <Banner tone="warning" role="note" testId="call-force-beyond">{t(locale, "calls.force.beyond")}</Banner> : measured !== null ? <Banner tone="success" role="note" testId="call-force-within">{t(locale, "calls.force.within")}</Banner> : null}
          <Facts
            items={[
              { label: t(locale, "calls.f.limit"), value: limit, testId: "call-force-limit" },
              { label: t(locale, "calls.f.reason"), value: d.force_reason_code ?? dash, testId: "call-force-reason" },
            ]}
          />
        </Section>
      ) : null}
      <Section title={t(locale, "calls.sec.connection")} testId="call-sec-connection">
        {d.connection ? <ConnectionFacts locale={locale} c={d.connection} /> : <p className="text-body text-secondary" data-testid="call-conn-none">{t(locale, "calls.conn.none")}</p>}
      </Section>
      <Section title={t(locale, "calls.sec.fix")} testId="call-sec-fix">
        <Facts
          items={[
            { label: t(locale, "calls.f.lat"), value: coord(locale, d.fix_lat) },
            { label: t(locale, "calls.f.lng"), value: coord(locale, d.fix_lng) },
            { label: t(locale, "calls.f.accuracy"), value: d.fix_accuracy_m === null || d.fix_accuracy_m === undefined ? dash : distance(locale, d.fix_accuracy_m) },
            { label: t(locale, "calls.f.mock"), value: yesNo(locale, d.fix_is_mock) },
          ]}
        />
      </Section>
    </div>
  );
}
