# 00 Product Master

Source: sample workbook `00 Product Master - Report.xlsx` only. There is no logic document for it; the workbook is a hand-made capture of the product pages of the current portal (its own Guide sheet says so). Column meanings below that are not obvious from the title are **inferred from the title** and marked.

## Purpose

Reference list of everything the company sells, with the five product levels and the price types. Used by whoever maintains products and prices, and by every other report: product columns in reports 02, 03 and 07 appear "in product master order".

## Filters / parameters

None. It is a full listing.

## Grain

Sheet `Product Master`: one row per SKU (42 rows). The other sheets are one row per category, segment, brand, variant, and tree node.

## Columns

### Sheet `Product Master`

| Column title | Meaning | Derivation | Unit |
|---|---|---|---|
| SKU Code | SKU code | master | - |
| SKU ID | Internal id of the SKU in the current system | master | - |
| Short Name | Short name; this is the name used as the column title in reports 02, 03, 07 | master | - |
| Category | Cigarette, Bidi, Lighter or Match | master | - |
| Segment | Segment under the category | master | - |
| Brand | Brand | master | - |
| Variant | Variant (called "Product Name" on the Variants sheet) | master | - |
| Pack Size | Units per pack (inferred) | master | sticks / pieces |
| Pack Type | Kind of pack (inferred) | master | - |
| Outlet Price (BDT) | Price to the outlet | price list | taka |
| C&C Price (BDT) | Unclear in source (the name suggests cash-and-carry) | price list | taka |
| Distributor Price (BDT) | Price to the distributor house | price list | taka |
| Reporting Price (BDT) | Unclear in source | price list | taka |
| NTO Price (BDT) | Unclear in source | price list | taka |
| Distributor Gap (BDT) | Inferred: Outlet Price minus Distributor Price | derived | taka |
| Distributor Gap % | Inferred: gap as a share (base not stated) | derived | % |
| In Product Tree | Whether the SKU appears in the product tree | master | yes/no |
| Status | Active or not | master | - |
| Sort | Display order ("product master order") | master | - |
| Image Key | Key of the pack picture | master | - |
| Category ID, Segment ID, Brand ID, Variant ID | Ids of the parent levels | master | - |
| Flags | Notes of the person who made the capture | - | - |

### Other sheets (header rows)

| Sheet | Header row |
|---|---|
| Guide | Level, What it means, Count |
| Categories | Category ID, Category, Status, Sort, Segments, Brands, Variants, SKUs, SKUs in Tree |
| Segments | Segment ID, Category, Segment, Status, Sort, Brands, Variants, SKUs, Placeholder (same name as category) |
| Brands | Brand ID, Category, Segment, Brand, Status, Sort, Variants, SKUs, Priced SKUs |
| Variants | Variant ID, Category, Segment, Brand, Variant ("Product Name"), Status, Sort, SKUs, SKUs in Tree, Same name as brand |
| Product Tree | Level, ID, Parent ID, Name, Image Key, Children, Path (from parent links) |
| Price Types | Price Type, Column in Product Master, Shown on SKU page, Likely purpose (my reading of the name), SKUs above 0, SKUs at 0, SKUs equal to Outlet Price |
| Data Issues | #, Issue, Evidence, Why it matters, Suggested fix |

## Business rules and edge cases

- Five levels: Category > Segment > Brand > Variant > SKU.
- Five price types per SKU. Only the outlet price is explained elsewhere in the source documents (it prices the memo).
- From report 02: three SKUs have price 0 in the master and have no sales; a SKU with no price should not be sellable.
- The Data Issues sheet lists master-data problems found in the capture; its rows were not read (header only).

## Source tables in Apsis terms

Not named in the source. The workbook title row says the capture came from the portal's product pages (category, segment, brand, variant, SKU and product tree).

## Sample workbook profile

| Sheet | Header row | Rows under header |
|---|---|---|
| Guide | 6 | 37 |
| Product Master | 1 | 42 |
| Categories | 1 | 4 |
| Segments | 1 | 6 |
| Brands | 1 | 17 |
| Variants | 1 | 30 |
| Product Tree | 1 | 97 |
| Price Types | 1 | 5 |
| Data Issues | 1 | 8 |

The Guide sheet has a title row naming the capture date and the capturing login; the login is not recorded here.

## Status in our rebuild

**Partly.**

- Have: the `sku-list` report (code, name, category, unit, retail price, trade price, price per, status) in `backend/analytics/src/main/kotlin/com/aktcl/aron/backend/analytics/ReportHandlersD.kt`, web page `/reports/skus` (`web/src/lib/reports/catalog.ts`); product level pages `web/src/app/(dashboards)/products/[level]/page.tsx` and `web/src/app/(dashboards)/products/tree/page.tsx`; all five price types exist in the schema (`db/migrations/V0003__products_prices_offers.sql`, `price_type IN ('outlet','cc','distributor','reporting','nto')`); `dw.v_dim_product`.
- Missing for this exact listing: one flat SKU export with segment, brand, variant, pack size and type, all five prices side by side, the distributor gap, the in-tree flag, sort and image key.

## Open questions

- What C&C, Reporting and NTO prices are used for (the workbook's own Price Types sheet calls its reading a guess).
- Base of "Distributor Gap %".

### Update (lane reports-master, 2026-12-02, contract 1.44.0)

**Built:** nine reports, one per sheet (the engine is one sheet per report): `product-guide`, `product-master`, `product-categories`, `product-segments`, `product-brands`, `product-variants`, `product-tree`, `product-price-types`, `product-data-issues` (`ReportHandlersF.kt`). All five price types are read from the effective-dated price versions in force on the end date of the period; the other prices and the gap are personal-class columns. The Data Issues sheet is computed from the data (no outlet price, distributor above outlet, missing price types, duplicate short names, active SKU under an inactive level, placeholder segment and variant). Not for BRAND.

**Still missing:** a single workbook with all nine sheets in one file (each sheet downloads on its own); the vendor's Guide sheet text; `Distributor Gap %` uses the outlet price as its base (the spec does not state it); a trailing `Price per (base units)` column tells what quantity the prices are for.
