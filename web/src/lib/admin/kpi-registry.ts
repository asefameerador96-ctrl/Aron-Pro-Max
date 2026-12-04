// KPI registry (lane kpi-registry, D-OWNER-CONFIG-PORTALS-01, contract 1.54.0). Pure logic, no I/O: wire types from the generated
// contract, the fixed vocabularies, and the editor's draft -> request body with the same shape rules the API repeats. The server is
// the authority (the one-slot rule, the effective month, the approval policy); nothing here is an expression or SQL.
import type { Schemas } from "@/contract/types";
import type { MessageKey } from "@/lib/i18n";

export type KpiDefVersion = Schemas["KpiDefVersion"];
export type KpiDefList = Schemas["KpiDefList"];
export type KpiDefListItem = Schemas["KpiDefListItem"];
export type KpiDefDetail = Schemas["KpiDefDetail"];
export type KpiDefWrite = Schemas["KpiDefWrite"];
export type KpiMeasure = Schemas["KpiMeasure"];
export type KpiMeasureCatalogue = Schemas["KpiMeasureCatalogue"];
type KpiFilters = Schemas["KpiDefFilters"];

export const KPI_KEY_RE = /^[a-z][a-z0-9_]{1,47}$/;
export const KPI_CATEGORIES = ["cigarette", "bidi", "lighter", "match"] as const;
export const REASON_MIN = 10;
export const REASON_MAX = 500;

export const UNIT_KEYS: Record<string, MessageKey> = {
  base_qty: "kreg.unit.base_qty",
  memos: "kreg.unit.memos",
  mtk: "kreg.unit.mtk",
  bp: "kreg.unit.bp",
  mixed: "kreg.unit.mixed",
};
export const MEASURE_KEYS: Record<string, MessageKey> = {
  brand_rows: "kreg.measure.brand_rows",
  volume_total: "kreg.measure.volume_total",
  memo_total: "kreg.measure.memo_total",
  category_volume: "kreg.measure.category_volume",
  month_allocation: "kreg.measure.month_allocation",
  cpr_block: "kreg.measure.cpr_block",
};

/** The label key of a measure or unit code, or null for a code this portal build does not know (the API's own label is shown then). */
export const measureKey = (code: string): MessageKey | null => MEASURE_KEYS[code] ?? null;
export const unitKey = (code: string): MessageKey | null => UNIT_KEYS[code] ?? null;

export interface KpiDraft {
  key: string;
  labelEn: string;
  labelBn: string;
  measure: string;
  brandIds: string; // comma or space separated ids
  skuIds: string;
  categories: string[];
  roles: string[];
  displayOrder: string;
  active: boolean;
  effectiveMonth: string; // yyyy-MM
  reason: string;
}

export type DraftError = "key" | "labels" | "measure" | "ids" | "category" | "roles" | "order" | "month" | "reason";

/** The first Dhaka month a version may take: the month after the current one (yyyy-MM). `today` is yyyy-MM-dd. */
export function nextMonth(today: string): string {
  const y = Number(today.slice(0, 4));
  const m = Number(today.slice(5, 7));
  return m === 12 ? `${y + 1}-01` : `${y}-${String(m + 1).padStart(2, "0")}`;
}

export function emptyDraft(today: string, roles: readonly string[]): KpiDraft {
  return { key: "", labelEn: "", labelBn: "", measure: "brand_rows", brandIds: "", skuIds: "", categories: [], roles: [...roles], displayOrder: "0", active: true, effectiveMonth: nextMonth(today), reason: "" };
}

/** A new-version draft from the version it revises: same content, the next possible month, an empty reason. */
export function draftOf(v: KpiDefVersion, today: string): KpiDraft {
  return {
    key: v.key,
    labelEn: v.label_en,
    labelBn: v.label_bn,
    measure: v.measure,
    brandIds: (v.filters.brand_ids ?? []).join(", "),
    skuIds: (v.filters.sku_ids ?? []).join(", "),
    categories: [...(v.filters.category_codes ?? [])],
    roles: [...v.roles],
    displayOrder: String(v.display_order),
    active: v.active,
    effectiveMonth: nextMonth(today),
    reason: "",
  };
}

/** Ids typed as a list: null when one is not a positive integer, the list repeats an id or is longer than `max`. Empty text is an empty list. */
export function parseIds(text: string, max: number): number[] | null {
  const parts = text.split(/[\s,;]+/).filter(Boolean);
  if (parts.length > max) return null;
  const ids: number[] = [];
  for (const p of parts) {
    if (!/^[0-9]{1,15}$/.test(p) || Number(p) < 1) return null;
    ids.push(Number(p));
  }
  return new Set(ids).size === ids.length ? ids : null;
}

export type KpiBody = KpiDefWrite & { change_reason: string };

export function kpiBody(d: KpiDraft, catalogue: KpiMeasureCatalogue, requestUuid: string, keyRequired: boolean): { ok: true; body: KpiBody } | { ok: false; error: DraftError } {
  if (keyRequired && !KPI_KEY_RE.test(d.key)) return { ok: false, error: "key" };
  const labelEn = d.labelEn.trim();
  const labelBn = d.labelBn.trim();
  if (!labelEn || !labelBn || labelEn.length > 80 || labelBn.length > 160) return { ok: false, error: "labels" };
  const m = catalogue.measures.find((x) => x.code === d.measure);
  if (!m) return { ok: false, error: "measure" };
  const filters: KpiFilters = {};
  if (m.filters.includes("brand_ids")) {
    const ids = parseIds(d.brandIds, 200);
    if (!ids) return { ok: false, error: "ids" };
    if (ids.length) filters.brand_ids = ids;
  }
  if (m.filters.includes("sku_ids")) {
    const ids = parseIds(d.skuIds, 2000);
    if (!ids) return { ok: false, error: "ids" };
    if (ids.length) filters.sku_ids = ids;
  }
  if (m.categories.length) {
    // a category row names exactly one category
    if (m.code === "category_volume" && d.categories.length !== 1) return { ok: false, error: "category" };
    if (d.categories.some((c) => !(m.categories as readonly string[]).includes(c))) return { ok: false, error: "category" };
    if (d.categories.length) filters.category_codes = d.categories as NonNullable<KpiFilters["category_codes"]>;
  }
  const roles = catalogue.roles.filter((r) => d.roles.includes(r));
  if (roles.length === 0) return { ok: false, error: "roles" };
  if (!/^[0-9]{1,4}$/.test(d.displayOrder)) return { ok: false, error: "order" };
  if (!/^\d{4}-(0[1-9]|1[0-2])$/.test(d.effectiveMonth)) return { ok: false, error: "month" };
  const reason = d.reason.trim();
  const n = [...reason].length;
  if (n < REASON_MIN || n > REASON_MAX) return { ok: false, error: "reason" };
  return {
    ok: true,
    body: {
      request_uuid: requestUuid,
      label_en: labelEn,
      label_bn: labelBn,
      measure: m.code,
      unit: m.unit,
      filters,
      period: "month",
      roles,
      display_order: Number(d.displayOrder),
      active: d.active,
      effective_month: d.effectiveMonth,
      change_reason: reason,
    },
  };
}

/** Only a Super Admin or an Admin may write; the API repeats it and also needs the targets module at w. */
export function canWriteKpi(role: string): boolean {
  return role === "ADMIN" || role === "SUPERADMIN";
}
