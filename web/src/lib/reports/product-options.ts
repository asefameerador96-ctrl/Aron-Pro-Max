// The options of the product filter group (D-PORTAL-PARITY-05): every product of a level with its category and whether it still sells, from the
// product tree and the SKU list. A product is active when one of its SKUs is; one with no SKU at all has no column in a report and is left out.
export const PRODUCT_LEVELS = ["category", "segment", "brand", "variant", "sku"] as const;
export type ProductLevel = (typeof PRODUCT_LEVELS)[number];

export interface ProductOption {
  id: number;
  name: string;
  category: number;
  active: boolean;
}
export type ProductOptions = Record<ProductLevel, ProductOption[]>;

interface Node { id: number; level: string; parent_id?: number | null; name: string; sort?: number }
interface SkuLike { id: number; short_name: string; code: string; variant_id: number; status: string; sort?: number }

export function productOptions(nodes: readonly Node[], skus: readonly SkuLike[]): ProductOptions {
  const byId = new Map(nodes.map((n) => [`${n.level}:${n.id}`, n]));
  const out: ProductOptions = { category: [], segment: [], brand: [], variant: [], sku: [] };
  const seen = new Map<string, ProductOption>();
  const UP: Record<string, ProductLevel | undefined> = { variant: "brand", brand: "segment", segment: "category" };
  for (const s of skus) {
    const chain: { level: ProductLevel; node: Node }[] = [];
    let level: ProductLevel | undefined = "variant";
    let id: number | null | undefined = s.variant_id;
    while (level && id) {
      const node = byId.get(`${level}:${id}`);
      if (!node) break;
      chain.push({ level, node });
      id = node.parent_id;
      level = UP[level];
    }
    const top = chain[chain.length - 1];
    if (top?.level !== "category") continue; // a SKU outside the tree belongs to no category
    const active = s.status === "active";
    out.sku.push({ id: s.id, name: s.short_name || s.code, category: top.node.id, active });
    for (const { level: l, node } of chain) {
      const had = seen.get(`${l}:${node.id}`);
      if (had) had.active ||= active;
      else {
        const o = { id: node.id, name: node.name, category: top.node.id, active };
        seen.set(`${l}:${node.id}`, o);
        out[l].push(o);
      }
    }
  }
  const order = new Map([...nodes.map((n): [string, number] => [`${n.level}:${n.id}`, n.sort || Number.MAX_SAFE_INTEGER]), ...skus.map((s): [string, number] => [`sku:${s.id}`, s.sort || Number.MAX_SAFE_INTEGER])]);
  for (const l of PRODUCT_LEVELS) out[l].sort((a, b) => order.get(`${l}:${a.id}`)! - order.get(`${l}:${b.id}`)! || a.id - b.id);
  return out;
}

/** The category the current portal opens on: Cigarette, else the first one. */
export const defaultCategory = (o: ProductOptions): string => String((o.category.find((c) => /cigarette/i.test(c.name)) ?? o.category[0])?.id ?? "");
