// Server-side reference data of the campaign form (lane promo-portal): the draft programmes a campaign may take (a draft that belongs to no other
// live campaign) with the ones it already holds. A failed load never blocks the form: the attached programmes stay and the form says so.
import { apiClient, outcome } from "@/lib/api/client";
import type { Option } from "@/components/admin/campaign-form";
import { CAMPAIGN_NODE_TYPES, type Campaign } from "./campaigns";
import { loadOfferRefs } from "./offers-load";

const PAGES = 10; // pilot size: far fewer than 1000 programmes or campaigns

/** Pickers of the form: geography nodes and the product levels (SKUs by code and name), reusing the programme screens' loader. */
export async function loadCampaignRefs(token: string, want?: { nodeTypes?: readonly string[] }): Promise<{ nodes: Record<"wing" | "division" | "territory" | "zone" | "route", Option[]>; products: Record<"category" | "brand" | "variant" | "sku", Option[]>; failed: boolean }> {
  const refs = await loadOfferRefs(token, { skus: true, productLevels: ["category", "brand", "variant"], nodeTypes: want?.nodeTypes ?? CAMPAIGN_NODE_TYPES });
  return { nodes: refs.nodes, products: { ...refs.productNodes, sku: refs.skus.map((s) => ({ value: String(s.id), label: s.label })) }, failed: refs.failed };
}

export async function loadOfferChoices(token: string, current: Campaign | null): Promise<{ options: Option[]; failed: boolean }> {
  const api = apiClient(token);
  const held = new Map<string, string>((current?.offers ?? []).map((o) => [String(o.offer_id), `${o.code} · ${o.title_en}`]));
  let failed = false;
  const taken = new Set<string>();
  let cursor: string | undefined;
  for (let i = 0; i < PAGES; i++) {
    const r = await outcome(api.GET("/v1/admin/campaigns", { params: { query: { limit: 100, cursor } } }));
    if (!r.ok) { failed = true; break; }
    for (const c of r.data.items) {
      if (c.id === current?.id || c.status === "ended") continue;
      for (const o of c.offers) taken.add(String(o.offer_id));
    }
    if (!r.data.next_cursor) break;
    cursor = r.data.next_cursor;
  }
  const free: Option[] = [];
  let offerCursor: string | undefined;
  for (let i = 0; i < PAGES; i++) {
    const page = await outcome(api.GET("/v1/admin/offers", { params: { query: { status: "draft", limit: 100, cursor: offerCursor } } }));
    if (!page.ok) { failed = true; break; }
    for (const o of page.data.items) if (!taken.has(String(o.id)) && !held.has(String(o.id))) free.push({ value: String(o.id), label: `${o.code} · ${o.title_en}` });
    if (!page.data.next_cursor) break;
    offerCursor = page.data.next_cursor;
  }
  return { options: [...[...held].map(([value, label]) => ({ value, label })), ...free], failed };
}
