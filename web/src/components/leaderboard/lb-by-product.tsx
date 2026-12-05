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
      <Link key={level} href={tabHref[level]} aria-current={on ? "page" : undefined} data-testid={`lb-tab-${level}`} className={`inline-flex items-center gap-2 rounded-chip px-4 py-2 text-body-strong ${on ? "bg-[rgb(1,82,156)] text-white" : "bg-black/5 text-primary"} focus-visible:outline-(length:--focus-w) focus-visible:outline-offset-2 outline-focus`}>
        {t(`lb.${level}` as never)}
        {on ? <span className="rounded-full bg-white/20 px-2 text-caption tabular-nums" data-testid="lb-counter">{counter}</span> : null}
      </Link>
    );
  };
  return (
    <section aria-labelledby="lb-bp-title" className="space-y-3 rounded-card bg-raised p-4 shadow-card" data-testid="lb-by-product">
      <h2 id="lb-bp-title" className="text-body-strong text-primary">📊 {t("lb.by_product")}</h2>
      <div className="flex gap-2">{tab("division")}{tab("territory")}</div>
      {filter}
      <div className="overflow-x-auto">
        <table className="w-full min-w-[40rem] border-collapse text-caption">
          <thead>
            <tr className="text-white" style={{ background: "rgb(1,82,156)" }}>
              <th scope="col" className="px-2 py-2 text-left">{t("lb.col.rank")}</th>
              <th scope="col" className="px-2 py-2 text-left">{t("lb.col.name")}</th>
              {CATS.map((c, i) => (
                <th key={c.key} scope="col" aria-sort={key === i ? "descending" : "none"} className="px-2 py-2 text-right">
                  <button type="button" onClick={() => setKey(i as SortKey)} aria-label={t("lb.sort_by", { name: t(c.key) })} data-testid={`lb-sort-${i}`} className="inline-flex items-center gap-1 font-semibold uppercase focus-visible:outline-(length:--focus-w) outline-focus">
                    {c.icon} {t(c.key)} <span aria-hidden="true">{key === i ? "▼" : "⇅"}</span>
                  </button>
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {rows.map((r, i) => (
              <tr key={r.id} className="border-b border-black/10" data-row={r.id}>
                <td className="px-2 py-2"><span className="inline-flex h-6 w-6 items-center justify-center rounded-full text-[11px] font-bold" style={{ background: i === 0 ? "rgb(251,191,36)" : i === 1 ? "rgb(209,213,219)" : i === 2 ? "rgb(217,119,6)" : "rgba(0,0,0,0.08)" }}>{i + 1}</span></td>
                <td className="px-2 py-2"><p className="font-semibold text-primary">{r.name}</p>{r.parent ? <p className="text-[11px] text-secondary">{r.parent}</p> : null}</td>
                {CATS.map((c, ci) => {
                  const cell = r.cells[ci];
                  return (
                    <td key={c.key} className="px-2 py-2 text-right tabular-nums" data-cell={ci}>
                      {cell ? (
                        <>
                          <span>{volText(locale, cell.actual)}</span>{" "}
                          <span className="rounded-full bg-black/10 px-1.5 py-0.5 text-[11px] font-semibold">{pillText(locale, cell.mtd_bp)}</span>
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
