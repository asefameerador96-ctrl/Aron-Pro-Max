package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.Reach
import com.aktcl.aron.contract.Role
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The `promotion` report of docs/reports/09-promotion.md (lane reports-master): date x route x promotion x discount type, per category, on synthetic memos of 2026-10-04
 * (promo_report_extra.sql). Control totals, in milli-taka and base units:
 *   R1 (zone 1): P-CASH / Absolute Cash / cigarette 2 400 (b1 1 600 + stacked b3 800); P-STACK / Absolute Cash / cigarette 200 (the second row of the stack, a row of its own);
 *   P-GIFT / Gift / cigarette volume 2; P-CROSS / Product Discount / LIGHTER volume 1 (the free match box counts under the lighter that was bought); P-MEMO / Absolute Cash / lighter 1 000
 *   (an entire-memo row names no line: the lighter side of the memo is larger). R3 (zone 2): P-CASH 4 000. A voided memo (99 999), a data-voided row (55 555) and the web-entry-only route R4 add nothing.
 *   Sum of the Value column 7 600 = the sum of the effective offer rows (1 600 + 800 + 200 + 1 000 + 4 000): nothing is counted twice.
 */
class PromotionSpecReportTest : ReportFixture() {
    override val extraSql: String get() = javaClass.classLoader.getResourceAsStream("promo_report_extra.sql")!!.bufferedReader().readText()
    override val configOverrides: Map<String, JsonElement> = mapOf("cfg.ops.report_sync_max_rows" to JsonPrimitive(3))   // an xlsx of more than three rows is a job

    private fun brandUser(id: Long, brandCode: String?) {
        fresh.db.jdbi.useHandle<Exception> { h ->
            h.execute("INSERT INTO app.app_user (id, username, full_name, role, must_change_password) OVERRIDING SYSTEM VALUE VALUES ($id, 'user$id', 'User $id', 'BRAND', false)")
            if (brandCode != null) h.execute("INSERT INTO app.user_brand_scope (user_id, brand_id, granted_by) SELECT $id, id, 13 FROM app.product_node WHERE code = '$brandCode' AND level = 'brand'")
        }
        reaches[id] = Reach(id, Role.BRAND, day, true, emptySet(), emptySet(), false, emptyList())
    }

    private fun node(code: String): Long = fresh.db.jdbi.withHandle<Long, Exception> { it.createQuery("SELECT id FROM app.product_node WHERE code = '$code'").mapTo(Long::class.java).one() }

    private fun JsonObject.key(): String = "${str("route_code")}|${str("brand")}|${str("discount_type")}|${str("category")}"
    private fun JsonObject.vol(): Long = num("volume").toLong()
    private fun JsonObject.value(): Long = num("value_mtk").toLong()

    @Test
    fun oneRowPerDateRoutePromotionAndDiscountTypeWithTheSpecsColumnsInOrder() = app {
        val res = run(10, Role.ANALYST, "promotion").result()
        assertEquals(
            listOf("business_date", "wing_code", "wing", "division_code", "division", "territory_code", "territory", "house_code", "house", "zone_code", "zone", "route_code", "route", "brand", "discount_type", "volume", "value_mtk", "category"),
            res["columns"]!!.let { c -> (c as kotlinx.serialization.json.JsonArray).map { it.jsonObject.str("key")!! } },
        )
        val rows = res.rows().associateBy { it.key() }
        assertEquals(
            setOf("R1|Cash offer|Absolute Cash|cigarette", "R1|Per stick|Absolute Cash|cigarette", "R1|Gift offer|Gift|cigarette", "R1|Lighter with a match box|Product Discount|lighter", "R1|Entire memo offer|Absolute Cash|lighter", "R3|Cash offer|Absolute Cash|cigarette"),
            rows.keys, "no zero rows, no voided or data-voided row, nothing from the web-entry-only route R4",
        )
        assertEquals(2_400L to 0L, rows.getValue("R1|Cash offer|Absolute Cash|cigarette").let { it.value() to it.vol() })
        assertEquals(200L, rows.getValue("R1|Per stick|Absolute Cash|cigarette").value())
        assertEquals(0L to 2L, rows.getValue("R1|Gift offer|Gift|cigarette").let { it.value() to it.vol() })
        assertEquals(0L to 1L, rows.getValue("R1|Lighter with a match box|Product Discount|lighter").let { it.value() to it.vol() })
        assertEquals(1_000L, rows.getValue("R1|Entire memo offer|Absolute Cash|lighter").value())
        assertEquals(4_000L, rows.getValue("R3|Cash offer|Absolute Cash|cigarette").value())
        assertEquals(7_600L, res.total("value_mtk"), "the column adds up to the effective offer rows: each counted once")
        val r1 = rows.getValue("R1|Cash offer|Absolute Cash|cigarette")
        assertEquals("2026-10-04", r1.str("business_date")); assertEquals("W1", r1.str("wing_code")); assertEquals("Wing", r1.str("wing")); assertEquals("Z1", r1.str("zone_code")); assertEquals("Route1", r1.str("route"))
    }

    @Test
    fun theCategoryFilterFollowsTheBoughtLineNotTheRewardSku() = app {
        val lighter = run(10, Role.ANALYST, "promotion", body(""","category":[${node("CAT2")}]""")).result().rows().map { it.key() }.toSet()
        assertEquals(setOf("R1|Lighter with a match box|Product Discount|lighter", "R1|Entire memo offer|Absolute Cash|lighter"), lighter)
        val cig = run(10, Role.ANALYST, "promotion", body(""","category":[${node("CAT")}]""")).result()
        assertEquals(4, cig.rows().size); assertEquals(2_400L + 200L + 4_000L, cig.total("value_mtk"))
        assertEquals(emptyList(), run(10, Role.ANALYST, "promotion", body(""","category":[${node("CAT3")}]""")).result().rows(), "the free match box is not a Match promotion: the lighter was bought")
    }

    @Test
    fun scopeIsDerivedOnTheServerAndAForeignZoneIsRefused() = app {
        val own = run(11, Role.TSO, "promotion").result()
        assertEquals(5, own.rows().size); assertTrue(own.rows().none { it.str("route_code") == "R3" }); assertEquals(3_600L, own.total("value_mtk"))
        val other = run(14, Role.TSO, "promotion").result()
        assertEquals(listOf("R3"), other.rows().map { it.str("route_code")!! }); assertEquals(4_000L, other.total("value_mtk"))
        assertEquals(HttpStatusCode.Forbidden, run(11, Role.TSO, "promotion", body(""","geo":{"zone":[$z2]}""")).status)
    }

    @Test
    fun aBrandUserReadsOnlyItsOwnBrandsLiveFromItsScope() = app {
        brandUser(15, "B1"); brandUser(16, "B4"); brandUser(17, null)
        val b1 = run(15, Role.BRAND, "promotion").result()
        assertEquals(setOf("R1|Cash offer|Absolute Cash|cigarette", "R1|Per stick|Absolute Cash|cigarette", "R1|Gift offer|Gift|cigarette", "R3|Cash offer|Absolute Cash|cigarette"), b1.rows().map { it.key() }.toSet())
        assertEquals(2_400L + 200L + 4_000L, b1.total("value_mtk"), "no figure of another brand's rows, no entire-memo row (it names no brand)")
        // the free match box is the reward SKU of brand B4: that brand owner sees it, the brand of the bought lighter (B3) would not
        assertEquals(listOf("R1|Lighter with a match box|Product Discount|lighter"), run(16, Role.BRAND, "promotion").result().rows().map { it.key() })
        assertEquals(emptyList(), run(17, Role.BRAND, "promotion").result().rows(), "a brand user with no brand scope reads nothing (fails closed)")
    }

    @Test
    fun theWebEntryOnlyRouteAndTheDateEdgesAddNothing() = app {
        // 2026-10-03 and 2026-10-05 hold no promotion rows: the Dhaka business date is the filter
        assertEquals(emptyList(), run(10, Role.ANALYST, "promotion", """{"period":{"from":"2026-10-05","to":"2026-10-06"},"output":{"format":"json","page_size":500}}""").result().rows())
        val span = run(10, Role.ANALYST, "promotion", """{"period":{"from":"2026-10-03","to":"2026-10-05"},"output":{"format":"json","page_size":500}}""").result()
        assertEquals(7_600L, span.total("value_mtk")); assertTrue(span.rows().none { it.str("route_code") == "R4" })
    }

    @Test
    fun theXlsxIsAJobAboveTheSyncLimitAndHoldsTheScreensRows() = app {
        val screen = run(10, Role.ANALYST, "promotion").result()["total_rows"]!!.jsonPrimitive.content.toInt()
        assertEquals(6, screen)
        val r = run(10, Role.ANALYST, "promotion", body(format = "xlsx"))
        assertEquals(HttpStatusCode.Accepted, r.status)
        val id = r.result().str("export_id")!!
        assertEquals(1, exports.runUntilIdle())
        val done = Json.parseToJsonElement(client.get("/v1/report-exports/$id") { bearerAuth(TestTokens.web(10, Role.ANALYST)) }.bodyAsText()).jsonObject
        assertEquals("done", done.str("status")); assertEquals(screen, done.str("row_count")!!.toInt())
        // a brand user's job is cut by the same live scope, not by a token claim the job never had
        brandUser(15, "B1")
        val bid = run(15, Role.BRAND, "promotion", body(format = "xlsx")).let { assertEquals(HttpStatusCode.Accepted, it.status); it.result().str("export_id")!! }
        assertEquals(1, exports.runUntilIdle())
        val bdone = Json.parseToJsonElement(client.get("/v1/report-exports/$bid") { bearerAuth(TestTokens.web(15, Role.BRAND)) }.bodyAsText()).jsonObject
        assertEquals("done", bdone.str("status")); assertEquals(4, bdone.str("row_count")!!.toInt())
    }

    @Test
    fun theSharedDefinitionGivesTheTotalsByDiscountType() = app {
        // the report and getPromotionReport read one definition (PromotionSpecSql; the dashboard side is in PromotionReportApiTest): the totals by discount type
        val byType = fresh.db.readJdbi.withHandle<Map<String, Long>, Exception> { h ->
            h.createQuery("WITH ${PromotionSpecSql.prCte("v.business_date = DATE '2026-10-04'")} SELECT discount_type, coalesce(sum(value_mtk) FILTER (WHERE kind = 'offer'), 0) + coalesce(sum(qty_base) FILTER (WHERE kind = 'free_goods'), 0) AS n FROM pr GROUP BY discount_type")
                .map { rs, _ -> rs.getString(1) to rs.getLong(2) }.list().toMap()
        }
        assertEquals(mapOf("Absolute Cash" to 7_600L, "Gift" to 2L, "Product Discount" to 1L), byType)
    }

    private fun zipText(bytes: ByteArray, entry: String): String {
        val f = java.io.File.createTempFile("promo", ".xlsx").also { it.writeBytes(bytes) }
        try { java.util.zip.ZipFile(f).use { z -> return z.getInputStream(z.getEntry(entry)).readBytes().decodeToString() } } finally { f.delete() }
    }

    @Test
    fun theVendorLayoutGroupsByTheLocationTypeNamesTheBrandByItsOfferGroupAndExportsTheVendorsSheet() = app {
        // lane promo-engine-2 (contract 1.59.0): the offers of the fixture share the group T; once the group is named the Brand column is that name
        fresh.db.jdbi.useHandle<Exception> { it.execute("INSERT INTO app.offer_group (group_code, name_en) VALUES ('T', 'Trade brand')") }
        val byDay = run(10, Role.ANALYST, "promotion", body(""","location":"wing","date_grouping":"day"""")).result()
        assertEquals(
            listOf("business_date", "location_code", "location", "brand", "discount_type", "volume", "value_mtk", "sales_volume"),
            (byDay["columns"] as kotlinx.serialization.json.JsonArray).map { it.jsonObject.str("key")!! },
        )
        assertEquals(listOf("Date", "Wing_Code", "Wing", "Brand", "Discount_Type", "Volume", "Value", "Sales_Volume"), (byDay["columns"] as kotlinx.serialization.json.JsonArray).map { it.jsonObject.str("label_en")!! })
        val rows = byDay.rows()
        assertEquals(setOf("Trade brand"), rows.map { it.str("brand") }.toSet())
        assertEquals(setOf("2026-10-04"), rows.map { it.str("business_date") }.toSet())
        assertEquals(setOf("Absolute Cash", "Gift", "Product Discount"), rows.map { it.str("discount_type") }.toSet())
        assertEquals(7_600L, rows.filter { it.str("discount_type") == "Absolute Cash" }.sumOf { it.value() }, "the same money as the route layout, each row once")
        assertEquals(2L, rows.filter { it.str("discount_type") == "Gift" }.sumOf { it.vol() })
        assertEquals(1L, rows.filter { it.str("discount_type") == "Product Discount" }.sumOf { it.vol() })
        assertEquals(7_600L, byDay.total("value_mtk"))
        // Sales_Volume of offers that store no basis: the bought line, once per memo, offer and line (b1 20, b3 20 for each of its two offers, b6 20; the entire-memo row names no line)
        val sold = rows.groupBy { it.str("discount_type") }.mapValues { (_, r) -> r.sumOf { it.num("sales_volume").toLong() } }
        assertEquals(mapOf<String?, Long>("Absolute Cash" to 80L, "Gift" to 20L, "Product Discount" to 10L), sold, "the bought quantity, not the free units")
        // Total: no Date column, the same figures
        val total = run(10, Role.ANALYST, "promotion", body(""","location":"route"""")).result()
        assertEquals("location_code", (total["columns"] as kotlinx.serialization.json.JsonArray).first().jsonObject.str("key"))
        assertEquals(setOf("R1", "R3"), total.rows().map { it.str("location_code") }.toSet()); assertEquals(7_600L, total.total("value_mtk"))
        // the route layout keeps its columns and takes the group name too
        assertTrue(run(10, Role.ANALYST, "promotion").result().rows().all { it.str("brand") == "Trade brand" })
        // one promotion (the vendor's single select): the cash offer alone
        val cashId = fresh.db.jdbi.withHandle<Long, Exception> { it.createQuery("SELECT id FROM app.offer WHERE code = 'P-CASH'").mapTo(Long::class.java).one() }
        assertEquals(6_400L, run(10, Role.ANALYST, "promotion", body(""","location":"wing","promotion":$cashId""")).result().total("value_mtk"))
        // a location or a grouping the vendor's report does not have is refused
        assertEquals(HttpStatusCode.BadRequest, run(10, Role.ANALYST, "promotion", body(""","location":"outlet"""")).status)
        assertEquals(HttpStatusCode.BadRequest, run(10, Role.ANALYST, "promotion", body(""","location":"wing","date_grouping":"week"""")).status)
        // the xlsx of the vendor layout is the vendor's sheet (one wing: at most three rows, so it is answered at once)
        val x = run(10, Role.ANALYST, "promotion", body(""","location":"wing","date_grouping":"day","promotion":$cashId""", format = "xlsx"))
        assertEquals(HttpStatusCode.OK, x.status)
        assertTrue(x.headers["Content-Disposition"]!!.contains("Promotion-report-by-All-by-wing-by-date-(2026-10-04-to-2026-10-04).xlsx"), x.headers["Content-Disposition"])
        val bytes = x.bodyAsBytes()
        assertTrue(zipText(bytes, "xl/workbook.xml").contains("name=\"Promotion report\""))
        val sheet = zipText(bytes, "xl/worksheets/sheet1.xml")
        assertTrue(sheet.contains("<mergeCell ref=\"B2:F3\"/>"), "the title is merged over B2:F3")
        assertTrue(sheet.contains("r=\"B6\"") && sheet.contains("r=\"I6\"") && !sheet.contains("r=\"A6\"") && !sheet.contains("r=\"J6\""), "the header is on row 6 from column B, eight columns")
        assertTrue(sheet.contains("r=\"B7\""), "the rows follow the header")
    }
}
