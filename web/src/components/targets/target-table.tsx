import { Meter } from "@/components/kit/meter";
import { formatLakhCrore } from "@/lib/dash/lakh";
import { formatNumber, t, type Locale, type MessageKey } from "@/lib/i18n";
import { pctBp } from "@/lib/national/fmt";
import { dec3 } from "@/lib/targets/view";
import type { TargetAchievement } from "@/lib/targets/server";

type Row = TargetAchievement["rows"][number];

const UNIT_KEY: Record<string, MessageKey> = { pack: "tgt.unit.pack", box: "tgt.unit.box", dozen: "tgt.unit.dozen", stick: "tgt.unit.stick", piece: "tgt.unit.piece" };

/** A field-unit quantity ("12,345.5 packets"); the base-unit figure sits in the next line so both units are visible (docs/34 s4.2). */
function field(locale: Locale, r: Row, v: string | undefined): string {
  const n = dec3(v);
  const unit = r.report_unit ?? r.unit;
  return n === null ? "—" : `${formatNumber(locale, n, { maximumFractionDigits: 3 })} ${t(locale, UNIT_KEY[unit] ?? "tgt.unit.piece")}`;
}

/** The base-unit figure the way the current portal prints it (lane portal-familiarity, D-PORTAL-FAM-12): sticks, pieces or dozens in Lakh and
 *  Cr ("3.61 Cr sticks"), exact below one lakh. Integer maths on the server value; nothing is recomputed. */
function base(locale: Locale, r: Row, v: number): string {
  return `${formatLakhCrore(locale, v, { lakh: t(locale, "unit.lakh"), crore: t(locale, "unit.crore") })} ${t(locale, UNIT_KEY[r.unit] ?? "tgt.col.base")}`;
}

/** The rows of one node: target, achieved, till-date and remaining, base unit in Lakh/Cr first, field unit (packets, boxes) below (integers from the server, never recomputed). */
export function TargetTable({ locale, rows, testId = "tgt-table" }: { locale: Locale; rows: Row[]; testId?: string }) {
  if (rows.length === 0) return <p className="text-body text-secondary" data-testid={`${testId}-empty`}>{t(locale, "tgt.empty")}</p>;
  const th = "px-3 py-2 text-start text-caption text-secondary";
  return (
    <div className="overflow-x-auto">
      <table className="w-full text-body" data-testid={testId}>
        <thead>
          <tr className="border-b border-divider">
            <th scope="col" className={th}>{t(locale, "tgt.col.product")}</th>
            <th scope="col" className={th}>{t(locale, "tgt.col.target")}</th>
            <th scope="col" className={th}>{t(locale, "tgt.col.achieved")}</th>
            <th scope="col" className={th}>{t(locale, "tgt.col.pct")}</th>
            <th scope="col" className={th}>{t(locale, "tgt.col.tilldate")}</th>
            <th scope="col" className={th}>{t(locale, "tgt.col.tilldate_pct")}</th>
            <th scope="col" className={th}>{t(locale, "tgt.col.remaining")}</th>
          </tr>
        </thead>
        <tbody>
          {rows.map((r) => {
            const bp = r.achievement_pct_bp ?? null;
            const text = pctBp(locale, bp, 1);
            return (
              <tr key={`${r.product_level}-${r.product_id}`} className="border-b border-divider align-top" data-testid={`tgt-row-${r.category_code}`}>
                <th scope="row" className="px-3 py-2 text-start text-body-strong">{r.name}</th>
                <td className="px-3 py-2 tabular-nums">
                  <div data-testid={`tgt-target-base-${r.category_code}`}>{base(locale, r, r.target_qty_base)}</div>
                  <div className="text-caption text-secondary">{field(locale, r, r.target_qty_report)}</div>
                </td>
                <td className="px-3 py-2 tabular-nums">
                  <div data-testid={`tgt-achieved-base-${r.category_code}`}>{base(locale, r, r.achieved_qty_base)}</div>
                  <div className="text-caption text-secondary">{field(locale, r, r.achieved_qty_report)}</div>
                </td>
                <td className="min-w-32 px-3 py-2">
                  <Meter pct={bp === null ? null : bp / 100} valueText={text} label={`${r.name} ${t(locale, "tgt.col.pct")}`} />
                  <span className="text-body-strong tabular-nums" data-testid={`tgt-pct-${r.category_code}`}>{text}</span>
                </td>
                <td className="px-3 py-2 tabular-nums">
                  {r.tilldate_target_qty_base === null || r.tilldate_target_qty_base === undefined ? "—" : formatNumber(locale, r.tilldate_target_qty_base)}
                </td>
                <td className="px-3 py-2 tabular-nums">{pctBp(locale, r.tilldate_achievement_pct_bp ?? null, 1)}</td>
                <td className="px-3 py-2 tabular-nums">
                  <div data-testid={`tgt-remaining-base-${r.category_code}`}>{base(locale, r, r.remaining_qty_base)}</div>
                  <div className="text-caption text-secondary">{field(locale, r, r.remaining_qty_report)}</div>
                </td>
              </tr>
            );
          })}
        </tbody>
      </table>
    </div>
  );
}
