import { ReportPager } from "@/components/reports/report-pager";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { listTutorials } from "@/lib/dash/server";
import { formatNumber, problemMessage, t } from "@/lib/i18n";

// Tutorial (F-WEB-035): the manuals and videos the portal manages for the caller's role. The list is the server's, so a video added in
// the admin portal shows here on the next load with no deploy. Files open from their own links (online only).
export default async function TutorialPage() {
  const [locale, session] = await Promise.all([getLocale(), requireSession()]);
  const r = await listTutorials(session.at);
  const items = r.ok ? [...r.data.items].sort((a, b) => a.sort - b.sort) : [];
  const group = (kind: "manual" | "video") => items.filter((i) => i.kind === kind);
  return (
    <div className="vp-card vp-card-list space-y-6 md:-mx-2.5" data-testid="tutorial">
      <h1 className="text-[18px] font-bold text-(--vp-ink) md:sr-only">{t(locale, "pf.title.tutorial")}</h1>
      {!r.ok ? (
        <p role="alert" className="rounded bg-red-50 p-3 text-red-900">
          {problemMessage(locale, r.problem.code)}
        </p>
      ) : (
        // The current portal lists the manuals only; the videos added in our admin portal follow in a table of their own when there are any.
        (["manual", "video"] as const).filter((k) => k === "manual" || group(k).length > 0).map((k) => (
          <div key={k} role="region" aria-label={t(locale, k === "manual" ? "tutorial.manuals" : "tutorial.videos")} tabIndex={0} className="overflow-x-auto focus-visible:outline-(length:--focus-w) focus-visible:outline-offset-2 outline-focus" data-testid={`tutorial-${k}`}>
            <table className="vp-table vp-table-lg min-w-full">
              <thead>
                <tr>
                  <th scope="col" className="w-20">{t(locale, "pf.tutorial.sl")}</th>
                  <th scope="col">{t(locale, k === "manual" ? "pf.tutorial.manual" : "tutorial.videos")}</th>
                  <th scope="col" className="w-36">{t(locale, "pf.tutorial.action")}</th>
                </tr>
              </thead>
              <tbody>
                {group(k).length === 0 ? (
                  <tr><td colSpan={3}>{t(locale, "common.empty")}</td></tr>
                ) : group(k).map((i, at) => {
                  const title = locale === "bn" ? (i.title_bn ?? i.title_en) : i.title_en;
                  return (
                    <tr key={i.tutorial_id} data-tutorial={i.tutorial_id}>
                      <td>{formatNumber(locale, at + 1)}</td>
                      <td>{title}</td>
                      <td>
                        <a href={i.url} target="_blank" rel="noreferrer" className="vp-link-btn" aria-label={`${t(locale, k === "manual" ? "pf.tutorial.download" : "pf.tutorial.watch")}: ${title}`}>
                          {t(locale, k === "manual" ? "pf.tutorial.download" : "pf.tutorial.watch")}
                        </a>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
            {k === "manual" && group(k).length > 0 ? <div className="pt-4"><ReportPager locale={locale} mode="pages" page={1} size={Math.max(10, group(k).length)} total={group(k).length} href={() => "/tutorial"} hidden={[]} /></div> : null}
          </div>
        ))
      )}
    </div>
  );
}
