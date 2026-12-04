// Server-side reference data of the audience screens (lane audience-rules): the brands and the active SKUs for the pickers, the names and the units
// of a rule, and the audience versions a programme may name. A failed load never blocks reading an audience: the ids show, and the form says so.
import { loadAllRows } from "@/components/admin/crud/server";
import { apiClient, outcome } from "@/lib/api/client";
import { choiceOf, type AudienceChoice, type AudienceRefs, type BaseUnitName } from "./audiences";
import { loadOfferRefs } from "./offers-load";

const PAGES = 10; // pilot size: far fewer than 1000 audiences

/** The brands (with the one base unit their SKUs count in, when they share one) and the active SKUs with their pack units. */
export async function loadAudienceRefs(token: string): Promise<{ refs: AudienceRefs; failed: boolean }> {
  const [offerRefs, brandRows, variantRows, skuRows] = await Promise.all([
    loadOfferRefs(token, { skus: true, productLevels: [], nodeTypes: [] }),
    loadAllRows("/v1/admin/product-nodes/brand", token),
    loadAllRows("/v1/admin/product-nodes/variant", token),
    loadAllRows("/v1/admin/skus", token, { status: "active" }),
  ]);
  const brandOfVariant = new Map<number, number>(variantRows.rows.map((r) => [Number(r.id), Number(r.parent_id)]));
  const unitOfSku = new Map<number, BaseUnitName>(offerRefs.skus.map((s) => [s.id, s.unit.base_unit]));
  const basesOfBrand = new Map<number, Set<BaseUnitName>>();
  for (const r of skuRows.rows) {
    const brand = brandOfVariant.get(Number(r.variant_id));
    const base = unitOfSku.get(Number(r.id));
    if (brand === undefined || base === undefined) continue;
    basesOfBrand.set(brand, (basesOfBrand.get(brand) ?? new Set<BaseUnitName>()).add(base));
  }
  const brands = brandRows.rows.map((r) => {
    const bases = basesOfBrand.get(Number(r.id));
    return { id: Number(r.id), label: String(r.name ?? r.code ?? r.id), base: bases && bases.size === 1 ? [...bases][0]! : null };
  });
  return { refs: { brands, skus: offerRefs.skus }, failed: offerRefs.failed || brandRows.failed || variantRows.failed || skuRows.failed };
}

/** The audience versions the programme form offers: the latest version of each audience whose membership run is complete, plus the version the
 *  programme already names (an older or a not-ready one stays selectable so an edit never drops it silently). */
export async function loadAudienceChoices(token: string, currentVersionId?: number | null): Promise<{ choices: AudienceChoice[]; failed: boolean }> {
  const api = apiClient(token);
  const choices: AudienceChoice[] = [];
  let failed = false;
  let cursor: string | undefined;
  for (let i = 0; i < PAGES; i++) {
    const r = await outcome(api.GET("/v1/admin/audiences", { params: { query: { limit: 100, cursor } } }));
    if (!r.ok) { failed = true; break; }
    for (const item of r.data.items) {
      const c = choiceOf(item.version);
      if (c.ready) choices.push(c);
    }
    if (!r.data.next_cursor) break;
    cursor = r.data.next_cursor;
  }
  if (currentVersionId != null && !choices.some((c) => c.id === currentVersionId)) {
    const held = await loadAudienceChoice(token, currentVersionId);
    if (held.choice) choices.unshift(held.choice);
    else failed ||= held.failed;
  }
  return { choices, failed };
}

/** The one audience version an id names (an old version included), for the programme pages; null when the id is unknown. */
export async function loadAudienceChoice(token: string, versionId: number): Promise<{ choice: AudienceChoice | null; failed: boolean }> {
  const r = await outcome(apiClient(token).GET("/v1/admin/audiences", { params: { query: { version_id: versionId, limit: 1 } } }));
  if (!r.ok) return { choice: null, failed: true };
  const item = r.data.items[0];
  return { choice: item ? choiceOf(item.version) : null, failed: false };
}
