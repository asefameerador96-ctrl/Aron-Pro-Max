package com.aktcl.aron.backend.analytics

import com.aktcl.aron.contract.Role

/**
 * Report handlers, batch F (lane reports-master, D-OWNER-GAPS-01; spec docs/reports/00-product-master.md): the nine sheets of the vendor's Product Master workbook, each its own
 * report (the engine is one sheet per report): `product-guide`, `product-master`, `product-categories`, `product-segments`, `product-brands`, `product-variants`,
 * `product-tree`, `product-price-types`, `product-data-issues`. Everything is read from the versioned reference data: the product tree (`app.product_node`, `app.sku`) and
 * the effective-dated price versions (`app.sku_price`) valid at the END of the period (`to`; default today), so a past date shows the prices of that day.
 * Prices are integer milli-taka of `price_per_qty` base units. Not for BRAND (a brand user reads promotion by its brands only; the whole catalogue is not its scope).
 * The prices other than the outlet price, the distributor gap and its percentage are personal-class columns (the role's price types, docs/21), masked without the pii claim,
 * exactly as `sku-list` masks the trade price.
 */
internal object ProductMasterSql {
    /** One row per SKU with its four ancestors; `in_tree` = every level of the chain is active. */
    const val TREE = """
        tree AS (
          SELECT s.id AS sku_id, s.code AS sku_code, s.name AS sku_name, s.short_name, s.pack_type, s.base_per_pack, s.status AS sku_status, s.sort AS sku_sort, s.thumbnail_media_uuid,
                 c.id AS category_id, c.name AS category, c.status AS category_status, sg.id AS segment_id, sg.name AS segment, b.id AS brand_id, b.name AS brand, v.id AS variant_id, v.name AS variant,
                 (c.status = 'active' AND sg.status = 'active' AND b.status = 'active' AND v.status = 'active') AS in_tree
            FROM app.sku s JOIN app.product_node v ON v.id = s.variant_id JOIN app.product_node b ON b.id = v.parent_id
            JOIN app.product_node sg ON sg.id = b.parent_id JOIN app.product_node c ON c.id = sg.parent_id)
        """

    /** The five price types of every SKU in force on `:to`. */
    const val PRICES = """
        px AS (
          SELECT p.sku_id,
                 max(p.amount_mtk) FILTER (WHERE p.price_type = 'outlet') AS outlet, max(p.per_base_qty) FILTER (WHERE p.price_type = 'outlet') AS outlet_per,
                 max(p.amount_mtk) FILTER (WHERE p.price_type = 'cc') AS cc,
                 max(p.amount_mtk) FILTER (WHERE p.price_type = 'distributor') AS distributor, max(p.per_base_qty) FILTER (WHERE p.price_type = 'distributor') AS distributor_per,
                 max(p.amount_mtk) FILTER (WHERE p.price_type = 'reporting') AS reporting, max(p.amount_mtk) FILTER (WHERE p.price_type = 'nto') AS nto
            FROM app.sku_price p WHERE p.valid_from <= CAST(:to AS date) AND (p.valid_to IS NULL OR p.valid_to > CAST(:to AS date)) GROUP BY p.sku_id)
        """

    /** The master-data problems found in the data itself (the vendor sheet "Data Issues" listed the ones its author found by hand). `sku_id` is null for a problem of a tree node. */
    const val ISSUES = """
        issues AS (
          SELECT 'no_outlet_price' AS code, 'SKU without an outlet price' AS issue, t.sku_id AS sku_id,
                 'SKU ' || t.sku_code || ' is active and has no outlet price on ' || to_char(CAST(:to AS date), 'YYYY-MM-DD') AS evidence,
                 'A SKU with no outlet price cannot be priced on a memo and must not be sellable' AS why, 'Publish an outlet price, or make the SKU inactive' AS fix
            FROM tree t LEFT JOIN px ON px.sku_id = t.sku_id WHERE t.sku_status = 'active' AND coalesce(px.outlet, 0) = 0
          UNION ALL
          SELECT 'distributor_above_outlet', 'Distributor price above the outlet price', t.sku_id,
                 'SKU ' || t.sku_code || ': distributor ' || px.distributor || ' mtk, outlet ' || px.outlet || ' mtk',
                 'The distributor gap is negative, so the distributor would earn less than nothing', 'Check both prices with Trade Marketing and republish'
            FROM tree t JOIN px ON px.sku_id = t.sku_id
           WHERE t.sku_status = 'active' AND px.outlet > 0 AND px.distributor > px.outlet AND px.outlet_per = px.distributor_per
          UNION ALL
          SELECT 'price_type_missing', 'Price type missing or zero', t.sku_id,
                 'SKU ' || t.sku_code || ': ' || array_to_string(array_remove(ARRAY[CASE WHEN coalesce(px.cc, 0) = 0 THEN 'cc' END, CASE WHEN coalesce(px.distributor, 0) = 0 THEN 'distributor' END,
                                                                                    CASE WHEN coalesce(px.reporting, 0) = 0 THEN 'reporting' END, CASE WHEN coalesce(px.nto, 0) = 0 THEN 'nto' END], NULL), ', '),
                 'Reports that use these price types read zero for the SKU', 'Publish the missing price types, or confirm that the SKU does not use them'
            FROM tree t JOIN px ON px.sku_id = t.sku_id
           WHERE t.sku_status = 'active' AND px.outlet > 0 AND (coalesce(px.cc, 0) = 0 OR coalesce(px.distributor, 0) = 0 OR coalesce(px.reporting, 0) = 0 OR coalesce(px.nto, 0) = 0)
          UNION ALL
          SELECT 'short_name_duplicate', 'Short name used by more than one active SKU', t.sku_id,
                 'SKU ' || t.sku_code || ' shares the short name "' || t.short_name || '"',
                 'The short name is the column title of the product reports, so two SKUs would look like one', 'Give each active SKU its own short name'
            FROM tree t WHERE t.sku_status = 'active' AND EXISTS (SELECT 1 FROM tree t2 WHERE t2.sku_id <> t.sku_id AND t2.sku_status = 'active' AND lower(t2.short_name) = lower(t.short_name))
          UNION ALL
          SELECT 'not_in_tree', 'Active SKU under an inactive level', t.sku_id,
                 'SKU ' || t.sku_code || ' sits under ' || t.category || ' > ' || t.segment || ' > ' || t.brand || ' > ' || t.variant || ', one of which is inactive',
                 'The SKU does not appear in the product tree of the apps', 'Activate the level or make the SKU inactive'
            FROM tree t WHERE t.sku_status = 'active' AND NOT t.in_tree
          UNION ALL
          SELECT 'segment_named_as_category', 'Segment has the name of its category', NULL::bigint,
                 'Segment "' || sg.name || '" under category "' || c.name || '"',
                 'A placeholder level adds a click and a column to every product report without saying anything', 'Name the segment, or accept it as the placeholder of a category with one segment'
            FROM app.product_node sg JOIN app.product_node c ON c.id = sg.parent_id WHERE sg.level = 'segment' AND lower(sg.name) = lower(c.name)
          UNION ALL
          SELECT 'variant_named_as_brand', 'Variant has the name of its brand', NULL::bigint,
                 'Variant "' || v.name || '" under brand "' || b.name || '"',
                 'A placeholder level adds a click and a column to every product report without saying anything', 'Name the variant, or accept it as the placeholder of a brand with one variant'
            FROM app.product_node v JOIN app.product_node b ON b.id = v.parent_id WHERE v.level = 'variant' AND lower(v.name) = lower(b.name))
        """

    fun withClauses(vararg ctes: String): String = "WITH " + ctes.joinToString(",\n")
}

private val NO_BRAND_ROLES: Set<Role> = REPORT_ROLES - Role.BRAND

/** The pii-class price columns shared by the master sheet. */
object ProductMasterReport : ReportHandler {
    override val roles = NO_BRAND_ROLES
    override val definition = definition(
        "product-master", "Product Master", "sales", "sku",
        listOf(
            col("sku_code", "SKU Code", "string"), col("sku_id", "SKU ID", "integer"), col("short_name", "Short Name", "string"), col("category", "Category", "string"), col("segment", "Segment", "string"),
            col("brand", "Brand", "string"), col("variant", "Variant", "string"), col("pack_size", "Pack Size", "integer", unit = "base units"), col("pack_type", "Pack Type", "string"),
            col("outlet_price_mtk", "Outlet Price (BDT)", "mtk", unit = "mtk"), col("cc_price_mtk", "C&C Price (BDT)", "mtk", pii = true, unit = "mtk"),
            col("distributor_price_mtk", "Distributor Price (BDT)", "mtk", pii = true, unit = "mtk"), col("reporting_price_mtk", "Reporting Price (BDT)", "mtk", pii = true, unit = "mtk"),
            col("nto_price_mtk", "NTO Price (BDT)", "mtk", pii = true, unit = "mtk"), col("distributor_gap_mtk", "Distributor Gap (BDT)", "mtk", pii = true, unit = "mtk"),
            col("distributor_gap_pct", "Distributor Gap %", "pct", pii = true, unit = "%"), col("in_product_tree", "In Product Tree", "bool"), col("status", "Status", "string"), col("sort", "Sort", "integer"),
            col("image_key", "Image Key", "string"), col("category_id", "Category ID", "integer"), col("segment_id", "Segment ID", "integer"), col("brand_id", "Brand ID", "integer"),
            col("variant_id", "Variant ID", "integer"), col("flags", "Flags", "string"), col("price_per_qty", "Price per (base units)", "integer", unit = "base units"),
        ),
        listOf("active_status"),
    )

    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        ${ProductMasterSql.withClauses(ProductMasterSql.TREE, ProductMasterSql.PRICES, ProductMasterSql.ISSUES)}
        SELECT t.sku_code, t.sku_id, t.short_name, t.category, t.segment, t.brand, t.variant, t.base_per_pack AS pack_size, t.pack_type,
               px.outlet AS outlet_price_mtk, px.cc AS cc_price_mtk, px.distributor AS distributor_price_mtk, px.reporting AS reporting_price_mtk, px.nto AS nto_price_mtk,
               CASE WHEN px.outlet IS NOT NULL AND px.distributor IS NOT NULL AND px.outlet_per = px.distributor_per THEN px.outlet - px.distributor END AS distributor_gap_mtk,
               CASE WHEN px.outlet > 0 AND px.distributor IS NOT NULL AND px.outlet_per = px.distributor_per THEN round(100::numeric * (px.outlet - px.distributor) / px.outlet, 2) END AS distributor_gap_pct,
               t.in_tree AS in_product_tree, t.sku_status AS status, t.sku_sort AS sort, coalesce(t.thumbnail_media_uuid::text, '') AS image_key,
               t.category_id, t.segment_id, t.brand_id, t.variant_id,
               coalesce((SELECT string_agg(i.code, '; ' ORDER BY i.code) FROM issues i WHERE i.sku_id = t.sku_id), '') AS flags, px.outlet_per AS price_per_qty
          FROM tree t LEFT JOIN px ON px.sku_id = t.sku_id
         WHERE (:astatus = 'all' OR (:astatus = 'active' AND t.sku_status = 'active') OR (:astatus = 'inactive' AND t.sku_status <> 'active'))
        """,
        mapOf("astatus" to ctx.query.active_status),
    )
}

object ProductGuideReport : ReportHandler {
    override val roles = NO_BRAND_ROLES
    override val definition = definition(
        "product-guide", "Product Master Guide", "sales", "level",
        listOf(col("level", "Level", "string"), col("meaning", "What it means", "string"), col("item_count", "Count", "integer")),
        emptyList(),
    )

    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        ${ProductMasterSql.withClauses(ProductMasterSql.TREE, ProductMasterSql.PRICES)}
        SELECT '1 Category' AS level, 'The kind of product: Cigarette, Bidi, Lighter or Match' AS meaning, (SELECT count(*) FROM app.product_node WHERE level = 'category')::int AS item_count
        UNION ALL SELECT '2 Segment', 'A group of brands inside a category', (SELECT count(*) FROM app.product_node WHERE level = 'segment')::int
        UNION ALL SELECT '3 Brand', 'The brand; a family of variants', (SELECT count(*) FROM app.product_node WHERE level = 'brand')::int
        UNION ALL SELECT '4 Variant', 'A variant of a brand (the Product Name of the product pages)', (SELECT count(*) FROM app.product_node WHERE level = 'variant')::int
        UNION ALL SELECT '5 SKU', 'What the SR sells: one pack, with its code, short name and five prices', (SELECT count(*) FROM tree)::int
        UNION ALL SELECT 'SKU in the product tree', 'An active SKU whose category, segment, brand and variant are all active', (SELECT count(*) FROM tree WHERE in_tree AND sku_status = 'active')::int
        UNION ALL SELECT 'SKU with an outlet price', 'An active SKU with an outlet price above zero on the date of the report', (SELECT count(*) FROM tree t JOIN px ON px.sku_id = t.sku_id WHERE t.sku_status = 'active' AND px.outlet > 0)::int
        """,
    )
}

object ProductCategoriesReport : ReportHandler {
    override val roles = NO_BRAND_ROLES
    override val definition = definition(
        "product-categories", "Product Categories", "sales", "category",
        listOf(
            col("category_id", "Category ID", "integer"), col("category", "Category", "string"), col("status", "Status", "string"), col("sort", "Sort", "integer"), col("segments", "Segments", "integer"),
            col("brands", "Brands", "integer"), col("variants", "Variants", "integer"), col("skus", "SKUs", "integer"), col("skus_in_tree", "SKUs in Tree", "integer"),
        ),
        emptyList(),
    )

    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        ${ProductMasterSql.withClauses(ProductMasterSql.TREE)}
        SELECT c.id AS category_id, c.name AS category, c.status, c.sort,
               (SELECT count(*) FROM app.product_node x WHERE x.level = 'segment' AND x.parent_id = c.id)::int AS segments,
               (SELECT count(*) FROM app.product_node x JOIN app.product_node y ON y.id = x.parent_id WHERE x.level = 'brand' AND y.parent_id = c.id)::int AS brands,
               (SELECT count(*) FROM app.product_node x JOIN app.product_node y ON y.id = x.parent_id JOIN app.product_node z ON z.id = y.parent_id WHERE x.level = 'variant' AND z.parent_id = c.id)::int AS variants,
               (SELECT count(*) FROM tree t WHERE t.category_id = c.id)::int AS skus, (SELECT count(*) FROM tree t WHERE t.category_id = c.id AND t.in_tree)::int AS skus_in_tree
          FROM app.product_node c WHERE c.level = 'category'
        """,
    )
}

object ProductSegmentsReport : ReportHandler {
    override val roles = NO_BRAND_ROLES
    override val definition = definition(
        "product-segments", "Product Segments", "sales", "segment",
        listOf(
            col("segment_id", "Segment ID", "integer"), col("category", "Category", "string"), col("segment", "Segment", "string"), col("status", "Status", "string"), col("sort", "Sort", "integer"),
            col("brands", "Brands", "integer"), col("variants", "Variants", "integer"), col("skus", "SKUs", "integer"), col("placeholder", "Placeholder", "bool"),
        ),
        emptyList(),
    )

    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        ${ProductMasterSql.withClauses(ProductMasterSql.TREE)}
        SELECT sg.id AS segment_id, c.name AS category, sg.name AS segment, sg.status, sg.sort,
               (SELECT count(*) FROM app.product_node x WHERE x.level = 'brand' AND x.parent_id = sg.id)::int AS brands,
               (SELECT count(*) FROM app.product_node x JOIN app.product_node y ON y.id = x.parent_id WHERE x.level = 'variant' AND y.parent_id = sg.id)::int AS variants,
               (SELECT count(*) FROM tree t WHERE t.segment_id = sg.id)::int AS skus, (lower(sg.name) = lower(c.name)) AS placeholder
          FROM app.product_node sg JOIN app.product_node c ON c.id = sg.parent_id WHERE sg.level = 'segment'
        """,
    )
}

object ProductBrandsReport : ReportHandler {
    override val roles = NO_BRAND_ROLES
    override val definition = definition(
        "product-brands", "Product Brands", "sales", "brand",
        listOf(
            col("brand_id", "Brand ID", "integer"), col("category", "Category", "string"), col("segment", "Segment", "string"), col("brand", "Brand", "string"), col("status", "Status", "string"),
            col("sort", "Sort", "integer"), col("variants", "Variants", "integer"), col("skus", "SKUs", "integer"), col("priced_skus", "Priced SKUs", "integer"),
        ),
        emptyList(),
    )

    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        ${ProductMasterSql.withClauses(ProductMasterSql.TREE, ProductMasterSql.PRICES)}
        SELECT b.id AS brand_id, c.name AS category, sg.name AS segment, b.name AS brand, b.status, b.sort,
               (SELECT count(*) FROM app.product_node x WHERE x.level = 'variant' AND x.parent_id = b.id)::int AS variants,
               (SELECT count(*) FROM tree t WHERE t.brand_id = b.id)::int AS skus,
               (SELECT count(*) FROM tree t JOIN px ON px.sku_id = t.sku_id WHERE t.brand_id = b.id AND px.outlet > 0)::int AS priced_skus
          FROM app.product_node b JOIN app.product_node sg ON sg.id = b.parent_id JOIN app.product_node c ON c.id = sg.parent_id WHERE b.level = 'brand'
        """,
    )
}

object ProductVariantsReport : ReportHandler {
    override val roles = NO_BRAND_ROLES
    override val definition = definition(
        "product-variants", "Product Variants", "sales", "variant",
        listOf(
            col("variant_id", "Variant ID", "integer"), col("category", "Category", "string"), col("segment", "Segment", "string"), col("brand", "Brand", "string"), col("variant", "Variant", "string"),
            col("status", "Status", "string"), col("sort", "Sort", "integer"), col("skus", "SKUs", "integer"), col("skus_in_tree", "SKUs in Tree", "integer"), col("same_name_as_brand", "Same name as brand", "bool"),
        ),
        emptyList(),
    )

    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        ${ProductMasterSql.withClauses(ProductMasterSql.TREE)}
        SELECT v.id AS variant_id, c.name AS category, sg.name AS segment, b.name AS brand, v.name AS variant, v.status, v.sort,
               (SELECT count(*) FROM tree t WHERE t.variant_id = v.id)::int AS skus, (SELECT count(*) FROM tree t WHERE t.variant_id = v.id AND t.in_tree)::int AS skus_in_tree,
               (lower(v.name) = lower(b.name)) AS same_name_as_brand
          FROM app.product_node v JOIN app.product_node b ON b.id = v.parent_id JOIN app.product_node sg ON sg.id = b.parent_id JOIN app.product_node c ON c.id = sg.parent_id WHERE v.level = 'variant'
        """,
    )
}

object ProductTreeReport : ReportHandler {
    override val roles = NO_BRAND_ROLES
    override val definition = definition(
        "product-tree", "Product Tree", "sales", "tree node",
        listOf(
            col("level", "Level", "string"), col("node_id", "ID", "integer"), col("parent_id", "Parent ID", "integer"), col("name", "Name", "string"), col("image_key", "Image Key", "string"),
            col("children", "Children", "integer"), col("path", "Path", "string"),
        ),
        emptyList(),
    )

    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        SELECT 'category' AS level, c.id AS node_id, NULL::bigint AS parent_id, c.name AS name, '' AS image_key,
               (SELECT count(*) FROM app.product_node x WHERE x.parent_id = c.id)::int AS children, c.name AS path
          FROM app.product_node c WHERE c.level = 'category'
        UNION ALL
        SELECT 'segment', sg.id, c.id, sg.name, '', (SELECT count(*) FROM app.product_node x WHERE x.parent_id = sg.id)::int, c.name || ' > ' || sg.name
          FROM app.product_node sg JOIN app.product_node c ON c.id = sg.parent_id WHERE sg.level = 'segment'
        UNION ALL
        SELECT 'brand', b.id, sg.id, b.name, '', (SELECT count(*) FROM app.product_node x WHERE x.parent_id = b.id)::int, c.name || ' > ' || sg.name || ' > ' || b.name
          FROM app.product_node b JOIN app.product_node sg ON sg.id = b.parent_id JOIN app.product_node c ON c.id = sg.parent_id WHERE b.level = 'brand'
        UNION ALL
        SELECT 'variant', v.id, b.id, v.name, '', (SELECT count(*) FROM app.sku s WHERE s.variant_id = v.id)::int, c.name || ' > ' || sg.name || ' > ' || b.name || ' > ' || v.name
          FROM app.product_node v JOIN app.product_node b ON b.id = v.parent_id JOIN app.product_node sg ON sg.id = b.parent_id JOIN app.product_node c ON c.id = sg.parent_id WHERE v.level = 'variant'
        UNION ALL
        SELECT 'sku', s.id, v.id, s.short_name, coalesce(s.thumbnail_media_uuid::text, ''), 0, c.name || ' > ' || sg.name || ' > ' || b.name || ' > ' || v.name || ' > ' || s.short_name
          FROM app.sku s JOIN app.product_node v ON v.id = s.variant_id JOIN app.product_node b ON b.id = v.parent_id JOIN app.product_node sg ON sg.id = b.parent_id JOIN app.product_node c ON c.id = sg.parent_id
        """,
    )
}

object ProductPriceTypesReport : ReportHandler {
    override val roles = NO_BRAND_ROLES
    override val definition = definition(
        "product-price-types", "Product Price Types", "sales", "price type",
        listOf(
            col("price_type", "Price Type", "string"), col("column_in_product_master", "Column in Product Master", "string"), col("shown_on_sku_page", "Shown on SKU page", "string"),
            col("likely_purpose", "Likely purpose", "string"), col("skus_above_zero", "SKUs above 0", "integer"), col("skus_at_zero", "SKUs at 0", "integer"), col("skus_equal_to_outlet", "SKUs equal to Outlet Price", "integer"),
        ),
        emptyList(),
    )

    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        ${ProductMasterSql.withClauses(ProductMasterSql.TREE, ProductMasterSql.PRICES,
            "base AS (SELECT p.price_type, p.amt, px.outlet FROM tree t LEFT JOIN px ON px.sku_id = t.sku_id CROSS JOIN LATERAL (VALUES ('outlet', px.outlet), ('cc', px.cc), ('distributor', px.distributor), ('reporting', px.reporting), ('nto', px.nto)) p(price_type, amt) WHERE t.sku_status = 'active')")}
        SELECT d.price_type, d.col_name AS column_in_product_master, d.shown AS shown_on_sku_page, d.purpose AS likely_purpose,
               (count(b.price_type) FILTER (WHERE coalesce(b.amt, 0) > 0))::int AS skus_above_zero, (count(b.price_type) FILTER (WHERE coalesce(b.amt, 0) = 0))::int AS skus_at_zero,
               (count(b.price_type) FILTER (WHERE b.amt IS NOT NULL AND b.amt = b.outlet))::int AS skus_equal_to_outlet
          FROM (VALUES ('outlet', 'Outlet Price (BDT)', 'yes', 'The price that prices the memo (what the outlet pays)'),
                       ('cc', 'C&C Price (BDT)', 'yes', 'Reading of the name: cash-and-carry price (not confirmed)'),
                       ('distributor', 'Distributor Price (BDT)', 'yes', 'The price to the distributor house'),
                       ('reporting', 'Reporting Price (BDT)', 'yes', 'Reading of the name: the price reports value sales at (not confirmed)'),
                       ('nto', 'NTO Price (BDT)', 'yes', 'Reading of the name: not confirmed')) d(price_type, col_name, shown, purpose)
          LEFT JOIN base b ON b.price_type = d.price_type
         GROUP BY d.price_type, d.col_name, d.shown, d.purpose
        """,
    )
}

object ProductDataIssuesReport : ReportHandler {
    override val roles = NO_BRAND_ROLES
    override val definition = definition(
        "product-data-issues", "Product Data Issues", "sales", "issue",
        listOf(
            col("issue_no", "#", "integer"), col("issue", "Issue", "string"), col("evidence", "Evidence", "string"), col("why_it_matters", "Why it matters", "string"), col("suggested_fix", "Suggested fix", "string"),
        ),
        emptyList(),
    )

    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        ${ProductMasterSql.withClauses(ProductMasterSql.TREE, ProductMasterSql.PRICES, ProductMasterSql.ISSUES)}
        SELECT (row_number() OVER (ORDER BY i.code, i.evidence))::int AS issue_no, i.issue, i.evidence, i.why AS why_it_matters, i.fix AS suggested_fix FROM issues i
        """,
    )
}

/** The product master sheets, in the order of the workbook. */
internal val PRODUCT_MASTER_REPORTS: List<ReportHandler> = listOf(
    ProductGuideReport, ProductMasterReport, ProductCategoriesReport, ProductSegmentsReport, ProductBrandsReport, ProductVariantsReport, ProductTreeReport, ProductPriceTypesReport, ProductDataIssuesReport,
)
