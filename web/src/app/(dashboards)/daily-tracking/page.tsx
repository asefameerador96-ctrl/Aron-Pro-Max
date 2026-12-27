import { Banner } from "@/components/kit/banner";
import { RetryButton } from "@/components/dash/table-actions";
import { BandRow } from "@/components/national/tracking-bands";
import { TrackingBoard } from "@/components/national/tracking-board";
import { TrackingFilter } from "@/components/national/tracking-filter";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { defaultWorkDate } from "@/lib/dates";
import { businessDate, problemMessage, t } from "@/lib/i18n";
import { clock } from "@/lib/national/fmt";
import { getFilters } from "@/lib/national/server";
import { getTrackingGrid } from "@/lib/national/tracking-server";
import { packRow } from "@/lib/tracking/format";
import { parseTracking, trackingSearch } from "@/lib/tracking/query";

// Daily Tracking Dashboard of the national user (lane national-tracking): the vendor page rebuilt, with the same title, filter pill, eight
// band cards (sales and memo) and the route-by-brand grid with a pinned TOTAL row and the Excel file. The date range opens on today
// (Thursday on a Friday). Scope is cut on the server from the token; the page sends only the geography the user picked. The older
// route-bucket page with the take-action notes is kept at /daily-tracking/routes.
export default async function DailyTrackingPage({ searchParams }: { searchParams: Promise<Record<string, string | undefined>> }) {
  const [sp, locale, session] = await Promise.all([searchParams, getLocale(), requireSession()]);
  const today = businessDate();
  const q = parseTracking(sp, defaultWorkDate(today), today);
  const [filters, grid] = await Promise.all([getFilters(session.at), getTrackingGrid(session.at, q.from, q.to, { date: q.to, ...q.geo })]);
  return (
    <div className="trk-page min-w-0 max-w-full md:-mx-2.5" data-testid="national-tracking">
      <h1 className="text-[18px] font-bold text-(--vp-ink) md:sr-only">{t(locale, "menu.daily_tracking")}</h1>
      {filters.ok ? <TrackingFilter filters={filters.data} from={q.from} to={q.to} today={today} initial={q.geo} /> : null}
      {grid.ok ? (
        <>
          <p className="sr-only" data-testid="trk-stamp">{t(locale, "trk.as_of", { time: clock(locale, grid.data.as_of) })}</p>
          <BandRow locale={locale} id="sales" title={t(locale, "trk.sales_section")} bands={grid.data.sales_bands} />
          <BandRow locale={locale} id="memo" title={t(locale, "trk.memo_section")} bands={grid.data.memo_bands} />
          <TrackingBoard grid={{ brands: grid.data.brands, total: grid.data.total }} rows={grid.data.rows.map(packRow)} excelQuery={trackingSearch(q.from, q.to, q.geo).toString()} />
        </>
      ) : (
        <Banner tone="danger" role="alert" testId="trk-error">
          <span className="flex flex-wrap items-center gap-3">{problemMessage(locale, grid.problem.code)}<RetryButton msg={t(locale, "nat.card_retry")} /></span>
        </Banner>
      )}
    </div>
  );
}
