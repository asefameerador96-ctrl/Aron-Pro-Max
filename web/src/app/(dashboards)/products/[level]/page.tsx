import { notFound } from "next/navigation";
import { n } from "@/components/dash/tiles";
import { ReportPager } from "@/components/reports/report-pager";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { listProductNodes } from "@/lib/dash/server";
import { LEVELS, isLevel, levelRows, type Level, type Node } from "@/lib/dash/products";
import { problemMessage, t, type MessageKey } from "@/lib/i18n";

const COLS: Record<Level, readonly ("category" | "segment" | "brand" | "variant")[]> = {
  category: ["category"],
  segment: ["category", "segment"],
  brand: ["category", "segment", "brand"],
  variant: ["category", "segment", "brand", "variant"],
};

// Products: Category, Segment, Brand, Variant (F-WEB-004 to F-WEB-007), read-only lists with ancestor columns, status and sort.
// The tree itself is maintained in the admin portal; this page never writes.
const PAGE = 20;

export default async function ProductLevelPage({ params, searchParams }: { params: Promise<{ level: string }>; searchParams: Promise<{ page?: string | string[] }> }) {
  const [{ level }, sp, locale, session] = await Promise.all([params, searchParams, getLocale(), requireSession()]);
  if (!isLevel(level)) notFound();
  const pages = await Promise.all(LEVELS.map((l) => listProductNodes(session.at, l)));
  const failed = pages.find((p) => !p.ok);
  if (failed && !failed.ok)
    return (
      <p role="alert" className="rounded bg-red-50 p-3 text-red-900">
        {problemMessage(locale, failed.problem.code)}
      </p>
    );
  const all = Object.fromEntries(LEVELS.map((l, i) => [l, (pages[i]!.ok ? (pages[i] as { ok: true; data: { items: Node[] } }).data.items : [])])) as Record<Level, Node[]>;
  const rows = levelRows(level, all);
  const cols = COLS[level];
  const last = Math.max(1, Math.trunc((rows.length + PAGE - 1) / PAGE));
  const page = Math.min(last, Math.max(1, Number(sp.page) || 1));
  return (
    <div className="space-y-4 px-1.5 pt-6" data-testid={`products-${level}`}>
      <h1 className="text-[18px] font-bold text-(--vp-ink) md:sr-only">{t(locale, `menu.products.${level}` as MessageKey)}</h1>
      {rows.length === 0 ? (
        <p data-testid="table-empty" className="bg-(--vp-surface) p-6 text-center">
          {t(locale, "natrep.no_data")}
        </p>
      ) : (
        <>
          <div role="region" aria-label={t(locale, "menu.group.products")} tabIndex={0} className="overflow-x-auto bg-(--vp-surface) focus-visible:outline-(length:--focus-w) focus-visible:outline-offset-2 outline-focus">
            <table className="vp-table vp-table-lg min-w-full" data-testid="products-table">
              <thead>
                <tr>
                  {cols.map((c) => (
                    <th key={c} scope="col">{t(locale, `pf.products.${c}`)}</th>
                  ))}
                  <th scope="col">{t(locale, "filter.status")}</th>
                  <th scope="col">{t(locale, "products.sort")}</th>
                </tr>
              </thead>
              <tbody>
                {rows.slice((page - 1) * PAGE, page * PAGE).map((r) => (
                  <tr key={r.id} data-id={r.id}>
                    {cols.map((c) => (
                      <td key={c} data-col={c}>{r[c] ?? "—"}</td>
                    ))}
                    <td>
                      <span className="vp-badge" data-status={r.status}>{t(locale, r.status === "active" ? "entity.status.active" : "entity.status.inactive")}</span>
                    </td>
                    <td>{n(locale, r.sort)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <ReportPager locale={locale} mode="pages" page={page} size={PAGE} total={rows.length} href={(p) => `/products/${level}?page=${p}`} hidden={[]} />
        </>
      )}
    </div>
  );
}
