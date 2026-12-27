"use client";
import { useState } from "react";
import { MultiSelect } from "@/components/national/multi-select";
import { useI18n } from "@/components/i18n-provider";
import { PRODUCT_LEVELS, type ProductLevel, type ProductOptions } from "@/lib/reports/product-options";

export interface ProductGroupText {
  category: string;
  productType: string;
  levels: Record<ProductLevel, string>;
  activeStatus: string;
  all: string;
  active: string;
  products: string;
}

/** The product filter group of the current portal: Category, Product Type, Active Status, Select Products. The product list follows the other three;
 *  changing one of them clears the products, and nothing chosen means every product the list shows. */
export function ProductGroup({ options, text, initial, outletStatus }: { options: ProductOptions; text: ProductGroupText; initial: { category: string[]; level: ProductLevel; active: boolean; products: string[] }; /** Active Status is the outlet's here: three choices, and the product list does not follow it. */ outletStatus?: { value: string; options: [string, string][] } }) {
  const { t } = useI18n();
  const [category, setCategory] = useState(initial.category);
  const [level, setLevel] = useState(initial.level);
  const [active, setActive] = useState(initial.active);
  const [products, setProducts] = useState(initial.products);
  const list = options[level].filter((o) => (category.length === 0 || category.includes(String(o.category))) && (!active || o.active));
  const shown = products.filter((p) => list.some((o) => String(o.id) === p));
  const words = (n: number) => ({ allText: t("nat.f.all_selected", { n }), someText: (k: number) => t("nat.f.some_selected", { n: k }), clearLabel: t("nat.f.clear"), searchLabel: t("nat.f.search"), noneText: t("nat.f.none_found") });
  return (
    <>
      <div className="vp-item">
        <MultiSelect testId="filter-category" label={text.category} options={options.category.map((o) => ({ id: String(o.id), name: o.name }))} value={category} onChange={(v) => { setCategory(v); setProducts([]); }} {...words(options.category.length)} showNames="plain" alwaysClear />
        <input type="hidden" name="category" value={category.join(",")} />
      </div>
      <label className="vp-item">
        <span className="vp-label">{text.productType}</span>
        <select name="product_type" value={level} onChange={(e) => { setLevel(e.target.value as ProductLevel); setProducts([]); }} className="vp-control" data-testid="filter-product-type">
          {PRODUCT_LEVELS.map((l) => (
            <option key={l} value={l}>{text.levels[l]}</option>
          ))}
        </select>
      </label>
      <label className="vp-item">
        <span className="vp-label">{text.activeStatus}</span>
        {outletStatus ? (
          <select name="status" defaultValue={outletStatus.value} className="vp-control" data-testid="filter-active-status">
            {outletStatus.options.map(([v, label]) => <option key={v} value={v}>{label}</option>)}
          </select>
        ) : <select name="status" value={active ? "active" : ""} onChange={(e) => { setActive(e.target.value === "active"); setProducts([]); }} className="vp-control" data-testid="filter-active-status">
          <option value="">{text.all}</option>
          <option value="active">{text.active}</option>
        </select>}
      </label>
      <div className="vp-item vp-item-products">
        <MultiSelect testId="filter-products" label={text.products} options={list.map((o) => ({ id: String(o.id), name: o.name }))} value={shown} onChange={setProducts} {...words(list.length)} alwaysClear />
        {shown.length > 0 ? <input type="hidden" name="products" value={shown.join(",")} /> : null}
      </div>
    </>
  );
}
