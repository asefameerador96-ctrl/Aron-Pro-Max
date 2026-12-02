package com.aktcl.aron.backend.analytics

import com.aktcl.aron.contract.Role
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The nine sheets of docs/reports/00-product-master.md (lane reports-master) on a synthetic catalogue: CAT Cigarettes > segments Premium (B1, B2) and Cigarettes (a placeholder named as its category;
 * brand B9 "Nine" with variant V9 "Nine", a placeholder named as its brand) with SKU1 (S1), SKU2 (S2) and SKU3 (short name S1 again, no price). Prices (milli-taka, per 1 stick):
 *   SKU1 outlet 800 (until 2026-10-10, then 900), distributor 760, cc 790, reporting 800, nto 780; SKU2 outlet 1 000, distributor 1 100 (above the outlet price); SKU3 none.
 */
class ProductMasterReportsTest : ReportFixture() {
    override val extraSql = """
INSERT INTO app.product_node (level, code, name, parent_id) SELECT 'segment', 'SEG9', 'Cigarettes', id FROM app.product_node WHERE code = 'CAT';
INSERT INTO app.product_node (level, code, name, parent_id) SELECT 'brand', 'B9', 'Nine', id FROM app.product_node WHERE code = 'SEG9';
INSERT INTO app.product_node (level, code, name, parent_id) SELECT 'variant', 'V9', 'Nine', id FROM app.product_node WHERE code = 'B9';
INSERT INTO app.sku (code, variant_id, category_code, name, short_name, base_unit, base_per_pack, entry_unit_default, pack_type)
  SELECT 'SKU3', id, 'cigarette', 'Sku Three', 'S1', 'stick', 20, 'pack', 'Soft Pack' FROM app.product_node WHERE code = 'V9';
INSERT INTO app.sku_price (sku_id, price_type, amount_mtk, per_base_qty, valid_from, valid_to)
  SELECT s.id, p.t, p.a, 1, p.f::date, p.v::date FROM app.sku s JOIN (VALUES
      ('SKU1', 'outlet', 800, '2026-10-01', '2026-10-10'), ('SKU1', 'outlet', 900, '2026-10-10', NULL), ('SKU1', 'distributor', 760, '2026-10-01', NULL), ('SKU1', 'cc', 790, '2026-10-01', NULL),
      ('SKU1', 'reporting', 800, '2026-10-01', NULL), ('SKU1', 'nto', 780, '2026-10-01', NULL), ('SKU2', 'outlet', 1000, '2026-10-01', NULL), ('SKU2', 'distributor', 1100, '2026-10-01', NULL)) p(c, t, a, f, v) ON p.c = s.code;
    """.trimIndent()

    private fun at(date: String) = """{"period":{"date":"$date"},"output":{"format":"json","page_size":500}}"""
    private fun keys(r: JsonObject) = (r["columns"] as JsonArray).map { it.jsonObject.str("key")!! }
    private fun JsonObject.long(k: String) = num(k).toLong()

    @Test
    fun theMasterSheetCarriesTheFivePricesOfTheDateTheGapAndTheFlags() = app {
        val res = run(10, Role.ANALYST, "product-master", at("2026-10-04"), pii = true).result()
        assertEquals(
            listOf("sku_code", "sku_id", "short_name", "category", "segment", "brand", "variant", "pack_size", "pack_type", "outlet_price_mtk", "cc_price_mtk", "distributor_price_mtk", "reporting_price_mtk", "nto_price_mtk",
                "distributor_gap_mtk", "distributor_gap_pct", "in_product_tree", "status", "sort", "image_key", "category_id", "segment_id", "brand_id", "variant_id", "flags", "price_per_qty"), keys(res),
        )
        val rows = res.rows().associateBy { it.str("sku_code") }
        val s1 = rows.getValue("SKU1")
        assertEquals(800L, s1.long("outlet_price_mtk")); assertEquals(790L, s1.long("cc_price_mtk")); assertEquals(760L, s1.long("distributor_price_mtk")); assertEquals(800L, s1.long("reporting_price_mtk")); assertEquals(780L, s1.long("nto_price_mtk"))
        assertEquals(40L, s1.long("distributor_gap_mtk")); assertEquals(5.0, s1.num("distributor_gap_pct")); assertEquals("short_name_duplicate", s1.str("flags"))
        assertEquals("Cigarettes", s1.str("category")); assertEquals("Premium", s1.str("segment")); assertEquals("BrandOne", s1.str("brand")); assertEquals("Var1", s1.str("variant"))
        val s2 = rows.getValue("SKU2")
        assertEquals(-100L, s2.long("distributor_gap_mtk")); assertEquals(-10.0, s2.num("distributor_gap_pct")); assertEquals("distributor_above_outlet; price_type_missing", s2.str("flags"))
        val s3 = rows.getValue("SKU3")
        assertEquals(null, s3.str("outlet_price_mtk")); assertEquals(20L, s3.long("pack_size")); assertEquals("Soft Pack", s3.str("pack_type")); assertEquals("no_outlet_price; short_name_duplicate", s3.str("flags"))
        assertEquals(true, s3["in_product_tree"]!!.toString().toBoolean())
        // versioned reference data: the price in force on the END of the period, whatever the price is today
        assertEquals(900L, run(10, Role.ANALYST, "product-master", at("2026-10-12")).result().rows().by("sku_code", "SKU1").long("outlet_price_mtk"))
        assertEquals(null, run(10, Role.ANALYST, "product-master", at("2026-09-30")).result().rows().by("sku_code", "SKU1").str("outlet_price_mtk"), "before the first price version there is no price")
    }

    @Test
    fun theOtherPriceTypesAndTheGapAreMaskedWithoutTheRevealWindowAndTheCatalogueIsNotScoped() = app {
        val plain = run(11, Role.TSO, "product-master", at("2026-10-04")).result()
        assertTrue("outlet_price_mtk" in keys(plain)); assertTrue(keys(plain).none { it in setOf("cc_price_mtk", "distributor_price_mtk", "reporting_price_mtk", "nto_price_mtk", "distributor_gap_mtk", "distributor_gap_pct") })
        assertEquals(3, plain.rows().size, "a TSO reads the whole catalogue: the product master is master data, not a zone figure")
        assertEquals(HttpStatusCode.Forbidden, run(10, Role.BRAND, "product-master", at("2026-10-04")).status, "a brand user reads promotion by its brands only")
        assertEquals(3, run(10, Role.ANALYST, "product-master", body(",\"active_status\":\"active\"")).result().rows().size)
        assertEquals(0, run(10, Role.ANALYST, "product-master", body(",\"active_status\":\"inactive\"")).result().rows().size)
    }

    @Test
    fun theLevelSheetsCountTheTree() = app {
        val cat = run(10, Role.ANALYST, "product-categories", at("2026-10-04")).result().rows().single()
        assertEquals(listOf(2L, 3L, 3L, 3L, 3L), listOf("segments", "brands", "variants", "skus", "skus_in_tree").map { cat.long(it) })
        val seg = run(10, Role.ANALYST, "product-segments", at("2026-10-04")).result().rows().associateBy { it.str("segment") }
        assertEquals(2, seg.size); assertEquals(true, seg.getValue("Cigarettes")["placeholder"]!!.toString().toBoolean()); assertEquals(false, seg.getValue("Premium")["placeholder"]!!.toString().toBoolean())
        val brands = run(10, Role.ANALYST, "product-brands", at("2026-10-04")).result().rows().associateBy { it.str("brand") }
        assertEquals(listOf(1L, 1L, 0L), listOf("BrandOne", "BrandTwo", "Nine").map { brands.getValue(it).long("priced_skus") })
        val variants = run(10, Role.ANALYST, "product-variants", at("2026-10-04")).result().rows().associateBy { it.str("variant") }
        assertEquals(true, variants.getValue("Nine")["same_name_as_brand"]!!.toString().toBoolean()); assertEquals(false, variants.getValue("Var1")["same_name_as_brand"]!!.toString().toBoolean())
    }

    @Test
    fun theTreeHasEveryNodeAndSkuWithItsPathAndTheGuideCountsTheLevels() = app {
        val tree = run(10, Role.ANALYST, "product-tree", at("2026-10-04")).result().rows()
        assertEquals(12, tree.size, "1 category, 2 segments, 3 brands, 3 variants, 3 SKUs")
        assertEquals(mapOf("category" to 1, "segment" to 2, "brand" to 3, "variant" to 3, "sku" to 3), tree.groupingBy { it.str("level")!! }.eachCount())
        assertEquals("Cigarettes > Premium > BrandOne > Var1 > S1", tree.single { it.str("level") == "sku" && it.long("node_id") == skuId("SKU1") }.str("path"))
        assertEquals(1L, tree.single { it.str("level") == "variant" && it.str("name") == "Var1" }.long("children"))
        val guide = run(10, Role.ANALYST, "product-guide", at("2026-10-04")).result().rows().associate { it.str("level")!! to it.long("item_count") }
        assertEquals(mapOf("1 Category" to 1L, "2 Segment" to 2L, "3 Brand" to 3L, "4 Variant" to 3L, "5 SKU" to 3L, "SKU in the product tree" to 3L, "SKU with an outlet price" to 2L), guide)
    }

    @Test
    fun thePriceTypesSheetCountsPricesAboveZeroAtZeroAndEqualToTheOutletPrice() = app {
        val p = run(10, Role.ANALYST, "product-price-types", at("2026-10-04")).result().rows().associateBy { it.str("price_type") }
        assertEquals(setOf("outlet", "cc", "distributor", "reporting", "nto"), p.keys)
        assertEquals(listOf(2L, 1L, 2L), listOf("skus_above_zero", "skus_at_zero", "skus_equal_to_outlet").map { p.getValue("outlet").long(it) })
        assertEquals(listOf(1L, 2L, 0L), listOf("skus_above_zero", "skus_at_zero", "skus_equal_to_outlet").map { p.getValue("cc").long(it) })
        assertEquals(1L, p.getValue("reporting").long("skus_equal_to_outlet"))
        assertEquals("Outlet Price (BDT)", p.getValue("outlet").str("column_in_product_master"))
    }

    @Test
    fun theDataIssuesSheetFindsTheMasterDataProblemsInTheData() = app {
        val issues = run(10, Role.ANALYST, "product-data-issues", at("2026-10-04")).result().rows()
        assertEquals(
            listOf("Distributor price above the outlet price", "SKU without an outlet price", "Price type missing or zero", "Segment has the name of its category", "Short name used by more than one active SKU", "Short name used by more than one active SKU", "Variant has the name of its brand"),
            issues.map { it.str("issue")!! },
        )
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L, 7L), issues.map { it.long("issue_no") })
        assertTrue(issues.first { it.str("issue") == "SKU without an outlet price" }.str("evidence")!!.contains("SKU3"))
        assertTrue(issues.first { it.str("issue") == "Price type missing or zero" }.str("evidence")!!.contains("cc") )
    }

    private fun skuId(code: String): Long = fresh.db.jdbi.withHandle<Long, Exception> { it.createQuery("SELECT id FROM app.sku WHERE code = '$code'").mapTo(Long::class.java).one() }
}
