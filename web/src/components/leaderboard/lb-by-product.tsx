"use client";
// "By-Product Leaderboard": tabs Division and Territory with a counter each, the geography filter row and the table
// `# | NAME | CIGARETTE | BIDI | LIGHTER | MATCH`. The four product headers sort the rows (default Cigarette, highest first: "▼" on the active
// one, "⇅" on the others). A cell is the volume in L or K with a percentage pill ("100%+" at or over 100).
import Link from "next/link";
import { useMemo, useState, type ReactNode } from "react";
import { useI18n } from "@/components/i18n-provider";
import type { Schemas } from "@/contract/types";
import { pillText, sortRows, volText, type SortKey } from "@/lib/leaderboard/format";
import { whole } from "@/lib/tracking/format";

const CATS = [
  { key: "lb.cat.cigarette", icon: "🚬" },
  { key: "lb.cat.bidi", icon: "🌿" },
  { key: "lb.cat.lighter", icon: "🔥" },
  { key: "lb.cat.match", icon: "🪓" },
] as const;

export function ByProduct({ data, tabHref, filter }: { data: Schemas["LbByProduct"]; tabHref: { division: string; territory: string }; filter: ReactNode }) {
  const { t, locale } = useI18n();
  const [key, setKey] = useState<SortKey>(0);
  const rows = useMemo(() => sortRows(data.items, key), [data.items, key]);
  const counter = `${whole(locale, data.selected)}/${whole(locale, data.total)}`;
  const tab = (level: "division" | "territory") => {
    const on = data.level === level;
    return (
      <Link key={level} href={tabHref[level]} aria-current={on ? "page" : undefined} data-testid={`lb-tab-${level}`} className="lb-tab">
        {t(`lb.${level}` as never)}
        {on && data.selected > 0 ? <span className="tabular-nums" data-testid="lb-counter">{counter}</span> : null}
      </Link>
    );
  };
  return (
    <section aria-labelledby="lb-bp-title" className="lb-by-product" data-testid="lb-by-product">
      <h2 id="lb-bp-title" className="text-[16px] font-bold leading-6 text-primary">📊 {t("lb.by_product")}</h2>
      <div className="mt-3 mb-4 flex gap-1">{tab("division")}{tab("territory")}</div>
      {filter}
      <div className="lb-card mt-4 overflow-x-auto">
        <table className="lb-table">
          <thead>
            <tr>
              <th scope="col">{t("lb.col.rank")}</th>
              <th scope="col">{t("lb.col.name")}</th>
              {CATS.map((c, i) => (
                <th key={c.key} scope="col" aria-sort={key === i ? "descending" : "none"}>
                  <button type="button" onClick={() => setKey(i as SortKey)} aria-label={t("lb.sort_by", { name: t(c.key) })} data-testid={`lb-sort-${i}`} className="lb-sort">
                    {c.icon} {t(c.key)} <span aria-hidden="true" className="text-[11px]">{key === i ? "▼" : "⇅"}</span>
                  </button>
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {rows.map((r, i) => (
              <tr key={r.id} data-row={r.id}>
                <td><span className="lb-rank" data-rank={i + 1}>{i + 1}</span></td>
                <td>{r.name}</td>
                {CATS.map((c, ci) => {
                  const cell = r.cells[ci];
                  return (
                    <td key={c.key} data-cell={ci}>
                      {cell ? (
                        <>
                          <span className="block">{volText(locale, cell.actual)}</span>
                          <span className="lb-pct" data-low={cell.mtd_bp === null || cell.mtd_bp < 10000 ? "" : undefined}>{pillText(locale, cell.mtd_bp)}</span>
                        </>
                      ) : "-"}
                    </td>
                  );
                })}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </section>
  );
}
