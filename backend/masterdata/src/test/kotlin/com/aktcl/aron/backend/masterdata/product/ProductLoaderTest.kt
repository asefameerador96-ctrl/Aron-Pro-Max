package com.aktcl.aron.backend.masterdata.product

import com.aktcl.aron.backend.masterdata.AccountsException
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.FreshDb
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The product load on a fresh database with INVENTED products only (no real name, code or price). */
class ProductLoaderTest {
    private val t0: Instant = Instant.parse("2027-01-10T04:00:00Z")   // Sunday, Dhaka 10:00
    private val t1: Instant = Instant.parse("2027-01-11T04:00:00Z")   // Monday

    private class Env(val fresh: FreshDb, val dir: Path) : AutoCloseable {
        fun scalar(s: String): String = fresh.dataSource.connection.use { c -> c.createStatement().use { st -> st.executeQuery(s).use { rs -> rs.next(); rs.getObject(1)?.toString() ?: "null" } } }
        fun sql(s: String) = fresh.dataSource.connection.use { c -> c.createStatement().use { it.execute(s) } }
        var n = 0
        fun file(text: String): Path = Files.writeString(dir.resolve("products-${n++}.csv"), text)
        override fun close() { fresh.close(); dir.toFile().deleteRecursively() }
    }

    private fun env() = Env(FreshDb.create(), Files.createTempDirectory("aron-products-"))

    private val header = ProductLoader.COLUMNS.joinToString(",")
    private fun csv(vararg rows: String) = (listOf(header) + rows).joinToString("\n") + "\n"

    private val a20 = "ZT-A20,ZT-A20,Cigarette,Zed Mid,Zed Brand,Zed Variant,20,HLP,1,active,9200,9200,7935,9200"
    private val a10 = "ZT-A10,ZT-A10,Cigarette,Zed Mid,Zed Brand,Zed Variant,10,HLP,2,active,9200,,7935,"
    private val m1 = "ZT-M1,ZT-M1,Match,Zed Match,Zed Flame,Zed Flame,1,Dozen,3,active,28000,28000,27500,28000"
    private val none = "ZT-N1,ZT-N1,Cigarette,Zed Mid,Zed Brand,Zed Unpriced,10,HLP,4,inactive,,,,"

    private fun loader(e: Env, at: Instant) = ProductLoader(e.fresh.db, AronClock { at })
    private fun apply(e: Env, text: String, at: Instant = t0): ProductLoader.Result {
        val f = e.file(text)
        val dry = loader(e, at).run(ProductLoader.Args(f))
        return loader(e, at).run(ProductLoader.Args(f, apply = true, confirm = dry.token))
    }

    @Test
    fun dryRunWritesNothingAndApplyNeedsItsToken() = env().use { e ->
        val f = e.file(csv(a20, a10, m1, none))
        val dry = loader(e, t0).run(ProductLoader.Args(f))
        assertTrue(dry.dryRun)
        assertEquals(2, dry.entities.getValue("category").created)
        assertEquals(4, dry.entities.getValue("sku").created)
        assertEquals(0, dry.rowsRejected)
        assertEquals("0", e.scalar("SELECT count(*) FROM app.product_node"))
        assertEquals("0", e.scalar("SELECT count(*) FROM app.sku"))
        assertEquals("0", e.scalar("SELECT count(*) FROM app.price_batch"))
        assertFailsWith<AccountsException> { loader(e, t0).run(ProductLoader.Args(f, apply = true)) }
        assertFailsWith<AccountsException> { loader(e, t0).run(ProductLoader.Args(f, apply = true, confirm = "0".repeat(64))) }
        // The token binds the business date too.
        assertFailsWith<AccountsException> { loader(e, t0).run(ProductLoader.Args(f, apply = true, confirm = dry.token, businessDate = LocalDate.parse("2027-01-12"))) }
        // A business date in the past is refused.
        assertFailsWith<AccountsException> { loader(e, t0).run(ProductLoader.Args(f, businessDate = LocalDate.parse("2027-01-09"))) }
    }

    @Test
    fun createsTheTreeTheSkusAndOnePublishedPriceBatchAndASecondRunChangesNothing() = env().use { e ->
        val r = apply(e, csv(a20, a10, m1, none))
        assertTrue(!r.dryRun)
        assertEquals(listOf(2, 2, 2, 3, 4), listOf("category", "segment", "brand", "variant", "sku").map { r.entities.getValue(it).created })
        assertEquals("2", e.scalar("SELECT count(*) FROM app.product_node WHERE level = 'category'"))
        assertEquals("3", e.scalar("SELECT count(*) FROM app.product_node WHERE level = 'variant'"))
        assertEquals("4", e.scalar("SELECT count(*) FROM app.sku"))
        assertEquals("inactive", e.scalar("SELECT status FROM app.sku WHERE code = 'ZT-N1'"))
        assertEquals("pack", e.scalar("SELECT entry_unit_default FROM app.sku WHERE code = 'ZT-A20'"))
        assertEquals("dozen", e.scalar("SELECT base_unit FROM app.sku WHERE code = 'ZT-M1'"))
        // Three priced SKUs: 4 + 2 + 4 price rows; the inactive SKU has none.
        assertEquals("10", e.scalar("SELECT count(*) FROM app.sku_price"))
        assertEquals("0", e.scalar("SELECT count(*) FROM app.sku_price p JOIN app.sku s ON s.id = p.sku_id WHERE s.code = 'ZT-N1'"))
        assertEquals("7935", e.scalar("SELECT p.amount_mtk FROM app.sku_price p JOIN app.sku s ON s.id = p.sku_id WHERE s.code = 'ZT-A20' AND p.price_type = 'distributor'"))
        assertEquals("2027-01-10", e.scalar("SELECT min(valid_from) FROM app.sku_price"))
        assertEquals(1, r.priceBatches)
        assertEquals("published", e.scalar("SELECT status FROM app.price_batch"))
        assertEquals("10", e.scalar("SELECT row_count FROM app.price_batch"))
        assertEquals("aron.system", e.scalar("SELECT u.username FROM app.price_batch b JOIN app.app_user u ON u.id = b.submitted_by"))
        assertTrue(e.scalar("SELECT price_list_version FROM app.price_batch").toLong() >= 1)
        assertEquals("1", e.scalar("SELECT count(*) FROM app.audit_log WHERE entity = 'price_batch' AND action = 'publish'"))
        assertEquals("1", e.scalar("SELECT count(*) FROM app.audit_log WHERE entity = 'product_load'"))
        // The same file again: nothing created, updated or batched.
        val again = apply(e, csv(a20, a10, m1, none))
        assertEquals(0, again.priceBatches)
        for ((k, c) in again.entities) assertEquals(0, c.created + c.updated, k)
        assertEquals(4, again.entities.getValue("sku").unchanged)
        assertEquals(10, again.entities.getValue("price").unchanged)
        assertEquals("10", e.scalar("SELECT count(*) FROM app.sku_price"))
        assertEquals("1", e.scalar("SELECT count(*) FROM app.price_batch"))
    }

    @Test
    fun aChangedPriceClosesTheOldRowAndOpensANewEffectiveOneFromTheBusinessDate() = env().use { e ->
        apply(e, csv(a20))
        val changed = "ZT-A20,ZT-A20,Cigarette,Zed Mid,Zed Brand,Zed Variant,20,HLP,1,active,9500,9200,7935,9200"
        val r = apply(e, csv(changed), at = t1)
        assertEquals(1, r.entities.getValue("price").updated)
        assertEquals(3, r.entities.getValue("price").unchanged)
        assertEquals(1, r.priceBatches)
        assertEquals("2", e.scalar("SELECT count(*) FROM app.sku_price WHERE price_type = 'outlet'"))
        assertEquals("2027-01-11", e.scalar("SELECT valid_to FROM app.sku_price WHERE price_type = 'outlet' AND amount_mtk = 9200"))
        assertEquals("9500", e.scalar("SELECT amount_mtk FROM app.sku_price WHERE price_type = 'outlet' AND valid_to IS NULL"))
        assertEquals("2027-01-11", e.scalar("SELECT valid_from FROM app.sku_price WHERE price_type = 'outlet' AND valid_to IS NULL"))
        // Another value on the day the price started is a conflict, counted, not a failure.
        val clash = "ZT-A20,ZT-A20,Cigarette,Zed Mid,Zed Brand,Zed Variant,20,HLP,1,active,9600,9200,7935,9200"
        val c = apply(e, csv(clash), at = t1)
        assertEquals(1, c.notes["price_start_conflict"])
        assertEquals("9500", e.scalar("SELECT amount_mtk FROM app.sku_price WHERE price_type = 'outlet' AND valid_to IS NULL"))
    }

    @Test
    fun anExistingSkuIsUpdatedButKeepsItsNameAndNeverChangesCategory() = env().use { e ->
        apply(e, csv(a20))
        e.sql("UPDATE app.sku SET name = 'Improved name' WHERE code = 'ZT-A20'")
        val moved = "ZT-A20,ZT-A20X,Cigarette,Zed Mid,Zed Brand,Zed Variant,20,Soft Pack,7,active,9200,9200,7935,9200"
        val r = apply(e, csv(moved))
        assertEquals(1, r.entities.getValue("sku").updated)
        assertEquals("Improved name", e.scalar("SELECT name FROM app.sku WHERE code = 'ZT-A20'"))
        assertEquals("ZT-A20X", e.scalar("SELECT short_name FROM app.sku WHERE code = 'ZT-A20'"))
        assertEquals("Soft Pack", e.scalar("SELECT pack_type FROM app.sku WHERE code = 'ZT-A20'"))
        val other = "ZT-A20,ZT-A20,Bidi,Zed Bidi,Zed Bidi Brand,Zed Bidi Variant,25,Soft Pack,1,active,900,,,"
        val r2 = apply(e, csv(other))
        assertEquals(mapOf("sku_category_differs" to 1), r2.rejects)
        assertEquals("cigarette", e.scalar("SELECT category_code FROM app.sku WHERE code = 'ZT-A20'"))
    }

    @Test
    fun rejectedRowsAreCountedByReasonAndTheOthersLoad() = env().use { e ->
        val r = apply(
            e,
            csv(
                a20,
                "bad code,x,Cigarette,S,B,V,20,HLP,1,active,100,,,",
                "ZT-B1,x,Gadget,S,B,V,20,HLP,1,active,100,,,",
                "ZT-B2,x,Cigarette,S,B,V,20,HLP,1,active,,,,",
                "ZT-B3,x,Cigarette,S,B,V,0,HLP,1,active,100,,,",
                "ZT-B4,x,Match,S,B,V,12,Dozen,1,active,100,,,",
                "ZT-B5,x,Cigarette,S,B,V,20,HLP,1,inactive,100,,,",
                "ZT-B6,x,Cigarette,S,B,V,20,HLP,1,active,12.5,,,",
                "ZT-A20,again,Cigarette,S,B,V,20,HLP,1,active,100,,,",
                "ZT-B7,a-name-that-is-far-too-long,Cigarette,S,B,V,20,HLP,1,active,100,,,",
                "ZT-B8,x,Cigarette,S,B,V,20,HLP,1,paused,100,,,",
                "too,few",
            ),
        )
        assertEquals(
            mapOf(
                "sku_code_pattern" to 1, "category_unknown" to 1, "active_without_outlet_price" to 1, "pack_size_range" to 1, "pack_size_match" to 1,
                "inactive_with_price" to 1, "price_invalid" to 1, "sku_code_duplicate" to 1, "short_name_length" to 1, "status_invalid" to 1, "cells" to 1,
            ),
            r.rejects,
        )
        assertEquals(1, r.entities.getValue("sku").created)
        assertEquals("1", e.scalar("SELECT count(*) FROM app.sku"))
    }

    @Test
    fun aFileWithAnotherHeaderIsRefused() = env().use { e ->
        assertFailsWith<AccountsException> { loader(e, t0).run(ProductLoader.Args(e.file("sku_code,name\nZT-1,x\n"))) }
    }
}
