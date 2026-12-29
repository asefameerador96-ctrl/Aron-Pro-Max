"use client";
// The two shop-list uploads (D-CAMPAIGN-SHOPS-01): the shops of one campaign and the Astha retailers of a quarter, on the shared sheet flow (preview first, then commit with a reason).
import Link from "next/link";
import { useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import type { Schemas } from "@/contract/types";
import type { MessageKey } from "@/lib/i18n";
import { asthaTemplate, monthsOfQuarter, parseAsthaList, parseShopList, shopTemplate } from "@/lib/admin/shop-list";
import { Field, inputClass } from "./kit/field";
import { SheetImport, type PreviewBase } from "./sheet-import";

type ShopPreview = Schemas["ProgrammeShopsResult"];

export function ProgrammeShopsUpload({ programmeId, month, slabs, targets }: { programmeId: number; month: string; slabs: string[]; targets: boolean }) {
  const { t } = useI18n();
  const [memo, setMemo] = useState("");
  const [fromTarget, setFromTarget] = useState(false);
  return (
    <div className="space-y-4" data-testid="shop-list">
      <p className="text-body text-secondary">{t("shl.intro")}</p>
      <div className="grid gap-4 md:grid-cols-2">
        {targets ? (
          <Field label={t("shl.memo_every")} htmlFor="shl-memo" hint={t("shl.memo_every_hint")}>
            <input id="shl-memo" inputMode="numeric" value={memo} onChange={(e) => setMemo(e.target.value)} className={inputClass} />
          </Field>
        ) : null}
        {slabs.length > 0 ? (
          <label className="flex min-h-11 items-center gap-2 text-body text-primary">
            <input type="checkbox" data-testid="shl-from-target" checked={fromTarget} onChange={(e) => setFromTarget(e.target.checked)} className="size-5" />
            <span>{t("shl.slab_from_target")}</span>
          </label>
        ) : null}
      </div>
      {/* a changed option reads the file again: the key gives the flow a clean start */}
      <SheetImport<ShopPreview & PreviewBase>
        key={`${memo}|${fromTarget}`}
        cfg={{
          tid: "shl",
          parse: (cells) => parseShopList(cells, { memoTarget: memo, slabFromTarget: fromTarget }),
          validateOp: "programme-shops.validate",
          commitOp: "programme-shops.commit",
          params: { id: programmeId },
          template: () => shopTemplate(month, slabs[0] ?? ""),
          templateFile: "campaign-shops-template.xlsx",
          columnsText: t("shl.cols"),
          columnLabel: (c) => t(`shl.col.${c}` as MessageKey),
          problemKey: (c) => `shl.problem.${c}`,
          summaryText: (p, n) => t("shl.summary", { rows: n(p.rows), inserted: n(p.inserted), updated: n(p.updated), unchanged: n(p.unchanged), targets: n(p.targets) }),
          committedKey: "shl.committed",
          skippedKey: "shl.skipped",
          flags: [{ member: "skip_errors", value: true, labelKey: "shl.skip", skipsBadRows: true }],
        }}
      />
    </div>
  );
}

type AsthaPreview = PreviewBase & { inserted: number; updated: number; unchanged: number; shops_changed?: number };

export function AsthaListUpload({ current }: { current: string }) {
  const { t } = useI18n();
  const year = Number(current.slice(0, 4));
  const options = [year - 1, year, year + 1].flatMap((y) => [1, 2, 3, 4].map((q) => `${y}-Q${q}`));
  const [quarter, setQuarter] = useState(current);
  return (
    <div className="space-y-4" data-testid="astha-list">
      <Field label={t("shl.astha.quarter")} htmlFor="astha-quarter" hint={monthsOfQuarter(quarter).join(", ")}>
        <select id="astha-quarter" value={quarter} onChange={(e) => setQuarter(e.target.value)} className={inputClass}>
          {options.map((q) => <option key={q} value={q}>{q}</option>)}
        </select>
      </Field>
      <SheetImport<AsthaPreview>
        key={quarter}
        cfg={{
          tid: "ast",
          parse: (cells) => parseAsthaList(cells, quarter),
          validateOp: "astha-targets.validate",
          commitOp: "astha-targets.commit",
          // this upload is previewed by a query flag and always wants a reason; a preview stores nothing, the reason of the commit is the one kept
          bodyOf: (dry, base) => ({ batch_uuid: base.batch_uuid, rows: base.rows, quarter, ...(dry ? { change_reason: "Preview of the list, nothing stored" } : {}) }),
          previewOf: (d) => ({ ...(d as AsthaPreview), errors: [] }),
          template: () => asthaTemplate(quarter),
          templateFile: "astha-retailers-template.xlsx",
          columnsText: t("shl.astha.cols"),
          columnLabel: (c) => t(`shl.col.${c}` as MessageKey),
          problemKey: (c) => `shl.problem.${c}`,
          summaryText: (p, n) => t("shl.astha.summary", { inserted: n(p.inserted), updated: n(p.updated), unchanged: n(p.unchanged) }) + (p.shops_changed === undefined ? "" : ` ${t("shl.astha.shops", { n: n(p.shops_changed) })}`),
          committedKey: "shl.astha.committed",
          pendingKey: "shl.astha.pending",
          leaveOutKey: "shl.leave_out",
        }}
      />
      <p className="text-body text-secondary">{t("shl.astha.where")} <Link href="/reports/astha-outlet" className="text-accent hover:underline">{t("shl.astha.report")}</Link></p>
    </div>
  );
}
