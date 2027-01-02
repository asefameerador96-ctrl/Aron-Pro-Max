import { apiClient, outcome } from "@/lib/api/client";
// Server-side reference data of the discount screens (portal-discount-web): the SKUs with their pack units, product nodes and
// geography/route nodes for the pickers and for the labels of ids. A failed load never blocks reading a programme: the ids show.
import type { RefMeta } from "@/components/admin/crud/meta";
import { loadAllRows, loadRefOptionsChecked } from "@/components/admin/crud/server";
import type { Option, SkuOption } from "@/components/admin/offer-form";
import type { OfferSkuUnit, SkuUnit } from "./offers";
import { PACK_LABEL, BASE_UNIT_OF, type SkuCategory } from "./sku-pack";
import { SCOPE_NODE_TYPES } from "./offers";

type NodeType = (typeof SCOPE_NODE_TYPES)[number];

/** The server's field unit (contract 1.12.1, OfferSkuUnit): `pack` for cigarettes, bidi and lighters, `dozen` for matches, the SKU's own
 *  base unit for any other category. The display word (packet / box) is derived in lib/admin/offers.ts displayUnit. */
function unitOfSku(row: Record<string, unknown>): SkuUnit {
  const cat = String(row.category_code) as SkuCategory;
  const known = cat in PACK_LABEL;
  const base = (known ? BASE_UNIT_OF[cat] : String(row.base_unit)) as OfferSkuUnit["base_unit"];
  return { sku_id: Number(row.id), base_unit: base, pack_factor: Number(row.base_per_pack ?? 1), field_unit: !known ? base : cat === "match" ? "dozen" : "pack", category_code: cat };
}

export interface OfferRefs {
  skus: SkuOption[];
  productNodes: Record<"category" | "brand" | "variant", Option[]>;
  nodes: Record<NodeType, Option[]>;
  failed: boolean;
}

export async function loadOfferRefs(token: string, want: { skus?: boolean; productLevels?: readonly string[]; nodeTypes?: readonly string[] } = { skus: true, productLevels: ["category", "brand", "variant"], nodeTypes: SCOPE_NODE_TYPES }): Promise<OfferRefs> {
  let failed = false;
  const nodesLoad = loadNodes(token, want.nodeTypes); // beside the products: the route list alone takes seconds
  const skuRows = want.skus === false ? { rows: [], failed: false } : await loadAllRows("/v1/admin/skus", token, { status: "active" });
  failed ||= skuRows.failed;
  const skus: SkuOption[] = skuRows.rows.map((r) => ({ id: Number(r.id), label: `${String(r.code)} · ${String(r.name)}`, unit: unitOfSku(r) }));
  const productNodes = { category: [], brand: [], variant: [] } as OfferRefs["productNodes"];
  for (const level of ["category", "brand", "variant"] as const) {
    if (want.productLevels && !want.productLevels.includes(level)) continue;
    const rows = await loadAllRows(`/v1/admin/product-nodes/${level}`, token);
    failed ||= rows.failed;
    productNodes[level] = rows.rows.map((r) => ({ value: String(r.id), label: String(r.name ?? r.code ?? r.id) }));
  }
  const n = await nodesLoad;
  return { skus, productNodes, nodes: n.nodes, failed: failed || n.failed };
}

const refOf = (type: NodeType): RefMeta =>
  type === "route" ? { path: "/v1/admin/routes", label: ["code", "name"] }
  : type === "sub_channel" ? { path: "/v1/admin/code-lists", codeList: "sub_channel", label: ["label_en"] }
  : { path: "/v1/admin/geo/{level}", params: { level: type }, label: ["code", "name"] };

async function loadNodes(token: string, wanted?: readonly string[]): Promise<{ nodes: OfferRefs["nodes"]; failed: boolean }> {
  const nodes = Object.fromEntries(SCOPE_NODE_TYPES.map((x) => [x, []])) as unknown as OfferRefs["nodes"];
  const got = await Promise.all(SCOPE_NODE_TYPES.filter((x) => !wanted || wanted.includes(x)).map(async (type) => {
    const r = await loadRefOptionsChecked(refOf(type), token);
    nodes[type] = r.options;
    return r.failed;
  }));
  return { nodes, failed: got.some(Boolean) };
}

/** The gifts a ladder can give, by name. Empty when the caller may not read the gift catalogue (module `loyalty`): the builder then takes the gift's number. */
export async function loadGiftOptions(token: string): Promise<{ value: string; label: string }[]> {
  const r = await outcome(apiClient(token).GET("/v1/admin/gifts", { params: { query: { status: "active" } } }));
  return r.ok ? r.data.items.map((g) => ({ value: String(g.gift_id), label: `${g.name_en} (${g.code})` })) : [];
}
