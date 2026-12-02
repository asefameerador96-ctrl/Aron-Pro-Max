import { CallsView } from "@/components/dash/calls-view";
import { Forbidden } from "@/components/forbidden";
import { hasRole } from "@/lib/auth/roles";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { CALL_ROLES, callsHref, getCallReview, parseCallsQuery } from "@/lib/dash/calls";
import { businessDate } from "@/lib/i18n";

// Call review (D-CALLDETAIL-01): the calls of one business day in the caller's reach, read from GET /v1/supervisor/call-photos. Scope comes from the token
// on the server; the page sends only the date and a cursor. A level without call data (BRAND) or a role the server refuses sees the plain error state.
export default async function CallsPage({ searchParams }: { searchParams: Promise<Record<string, string | string[] | undefined>> }) {
  const [sp, locale, session] = await Promise.all([searchParams, getLocale(), requireSession()]);
  if (!hasRole(session.user.role, CALL_ROLES)) return <Forbidden locale={locale} />;
  const today = businessDate();
  const q = parseCallsQuery(sp, today);
  const result = q.future ? null : await getCallReview(session.at, { date: q.date, cursor: q.cursor });
  const cursor = result?.ok ? result.data.next_cursor : null;
  return (
    <CallsView
      locale={locale}
      today={today}
      query={q}
      result={result}
      firstHref={q.cursor ? callsHref(q.date) : null}
      nextHref={cursor ? callsHref(q.date, cursor) : null}
      resetHref="/calls"
    />
  );
}
