import Link from "next/link";
import { TerritoryTargetUpload } from "@/components/admin/territory-target-upload";
import { DataTable, type Column } from "@/components/admin/kit/data-table";
import { FilterBar } from "@/components/admin/kit/filter-bar";
import { apiGet, Card, one, PageHeading, qs, type SearchParams } from "@/components/admin/kit/page";
import { onApiFailure } from "@/components/admin/crud/pages";
import { Forbidden } from "@/components/forbidden";
import { canSee, canWriteModule, loadGrants } from "@/lib/admin/modules";
import { idOf, monthOr, statusTone, TERRITORY_TARGET_ROLES, TERRITORY_TARGET_SUBMIT_ROLES, type AllocationList, type AllocationRow } from "@/lib/admin/territory-targets";
import { hasRole } from "@/lib/auth/roles";
import { requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { businessDate, formatNumber } from "@/lib/i18n";
import { tp } from "@/lib/i18n/messages-targets-parity";

const TONE = { ok: "text-success-on-container", bad: "text-danger-on-container", wait: "text-slate-800", none: "text-slate-500" } as const;

// Territory target set (lane targets-parity, owner ruling 2 of 2026-12-04): the Target Allocation Report of a month, the workbook
// download and upload for the TSO, and the way into the approval of each submission for the DMO, the Wing Manager and the
// Target Portal Owner. The API gives one row per territory in the caller's reach; the page only filters and shows them.
export default async function TerritoryTargetsPage({ searchParams }: { searchParams: Promise<SearchParams> }) {
  const [session, locale, sp] = await Promise.all([requireSession(), getLocale(), searchParams]);
  const role = session.user.role;
  if (!hasRole(role, TERRITORY_TARGET_ROLES)) return <Forbidden locale={locale} />;
  const grants = await loadGrants(session.at, role);
  if (!canSee(grants, "targets")) return <Forbidden locale={locale} />;
  const t = (key: Parameters<typeof tp>[1], vars?: Record<string, string | number>) => tp(locale, key, vars);
  const month = monthOr(one(sp.month, 7), businessDate().slice(0, 7));
  const wingId = idOf(one(sp.wing_id, 15));
  const divisionId = idOf(one(sp.division_id, 15));
  const territoryId = idOf(one(sp.territory_id, 15));
  // One read of the month; the geo filters are applied here so their option lists stay complete (the export sends them to the API).
  const list = await apiGet<AllocationList>("/v1/admin/territory-target-sets", session.at, { month });
  if (!list.ok) return onApiFailure(list.status, list.problem, locale);
  const all = list.data.items;
  const rows = all.filter((r) => (!wingId || r.wing.id === wingId) && (!divisionId || r.division.id === divisionId) && (!territoryId || r.territory.id === territoryId));
  const options = (pick: (r: AllocationRow) => { id: number; name: string }) => [...new Map(all.map((r) => [pick(r).id, pick(r).name])).entries()].sort((a, b) => a[1].localeCompare(b[1])).map(([id, name]) => ({ value: String(id), label: name }));
  const canSubmit = hasRole(role, TERRITORY_TARGET_SUBMIT_ROLES) && canWriteModule(grants, "targets");
  const mine = canSubmit ? all.filter((r) => r.can_submit).map((r) => r.territory) : [];
  const status = (cell: string) => <span className={TONE[statusTone(cell)]}>{cell}</span>;
  const columns: Column<AllocationRow>[] = [
    { key: "wing", header: "Wing", render: (r) => r.wing.name },
    { key: "division", header: "Division", render: (r) => r.division.name },
    { key: "territory", header: "Territory", render: (r) => r.territory.name },
    {
      key: "name",
      header: "Target Name",
      render: (r) => (
        <>
          {r.target_name}
          {r.set_id !== null ? <span className="block text-caption text-slate-600">{t("tts.lines", { lines: formatNumber(locale, r.lines), total: formatNumber(locale, r.total_qty_base) })}</span> : null}
          {r.reject_reason ? <span className="block text-caption text-danger-on-container" data-testid={`tts-reason-${r.territory.id}`}>{t("tts.reject_reason", { reason: r.reject_reason })}</span> : null}
        </>
      ),
    },
    { key: "start", header: "Start Date", render: (r) => r.start_date },
    { key: "end", header: "End Date", render: (r) => r.end_date },
    { key: "dmo", header: "DMO Status", render: (r) => status(r.dmo_status) },
    { key: "wm", header: "WM Status", render: (r) => status(r.wm_status) },
    { key: "national", header: "National Status", render: (r) => status(r.national_status) },
    { key: "upload", header: "Upload Status", render: (r) => r.upload_status },
    {
      key: "action",
      header: t("tts.col.action"),
      render: (r) => (
        <span className="flex flex-col gap-1">
          {r.approval_request_id !== null ? (
            <Link href={`/admin/approvals/${r.approval_request_id}`} className="underline" data-testid={`tts-review-${r.territory.id}`}>
              {r.can_decide ? t("tts.review_decide") : t("tts.review")}
            </Link>
          ) : null}
          <a href={`/api/bff/territory-targets/template${qs({ territory_id: r.territory.id, month })}`} className="underline" data-testid={`tts-template-${r.territory.id}`} download>
            {t("tts.download")}
          </a>
        </span>
      ),
    },
  ];
  const exportHref = `/api/bff/territory-targets/report${qs({ month, wing_id: wingId, division_id: divisionId, territory_id: territoryId })}`;
  return (
    <div className="space-y-4">
      <PageHeading title={t("tts.title")} intro={t("tts.intro")} />
      {mine.length > 0 ? (
        <Card>
          <TerritoryTargetUpload territories={mine} month={month} />
        </Card>
      ) : (
        <p className="text-sm text-slate-600" data-testid="tts-read-only">{t("tts.read_only")}</p>
      )}
      <Card title={t("tts.report_title")} data>
        <FilterBar
          controls={[
            { param: "month", label: t("tts.month"), kind: "search", value: month },
            { param: "wing_id", label: t("tts.wing"), kind: "enum", value: wingId ? String(wingId) : "", options: options((r) => r.wing) },
            { param: "division_id", label: t("tts.division"), kind: "enum", value: divisionId ? String(divisionId) : "", options: options((r) => r.division) },
            { param: "territory_id", label: t("tts.territory"), kind: "enum", value: territoryId ? String(territoryId) : "", options: options((r) => r.territory) },
          ]}
          applyLabel={t("tts.apply")}
          clearLabel={t("tts.all")}
          allLabel={t("tts.all")}
          clearHref="/admin/territory-targets"
        >
          <a href={exportHref} className="rounded border border-slate-300 px-3 py-1.5 text-sm font-semibold text-slate-800" data-testid="tts-export" download>
            {t("tts.export")}
          </a>
        </FilterBar>
        <DataTable columns={columns} rows={rows} rowKey={(r) => String(r.territory.id)} empty={t("tts.empty")} caption={t("tts.report_title")} />
      </Card>
    </div>
  );
}
