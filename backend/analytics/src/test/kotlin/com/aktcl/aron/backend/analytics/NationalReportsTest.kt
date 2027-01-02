package com.aktcl.aron.backend.analytics

import com.aktcl.aron.contract.Role
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The national report pages (lane national-reports, contract 1.68.0) on synthetic data (national_reports_extra.sql, business date 2026-10-04).
 * Hand-computed: the October Trend Setter campaign enrols O1 (gold, base 80), O2 (silver, 40) and O5 (zone 2, gold, 60) and holds targets for O1 (std 100, memo 5) and
 * O3 (std 10, memo 3); O1's campaign SKU is SKU1, sold x20 in one memo on the 4th: std achievement 20, memo achievement 1.
 */
class NationalReportsTest : ReportFixture() {
    override val extraSql: String get() = javaClass.classLoader.getResourceAsStream("national_reports_extra.sql")!!.bufferedReader().readText()

    private fun day(date: String = "2026-10-04", extra: String = "") = """{"period":{"from":"$date","to":"$date"},"output":{"format":"json","page_size":500}$extra}"""
    private fun keys(r: JsonObject) = (r["columns"] as JsonArray).map { it.jsonObject.str("key")!! }
    private fun labels(r: JsonObject) = (r["columns"] as JsonArray).map { it.jsonObject.str("label_en")!! }
    private fun pick(list: String) = day(extra = ""","pick_list":"$list"""")

    @Test
    fun campaignRowsAreTheEnrolmentAndTheTargetsWithTheAchievementOfTheDays() = app {
        val res = run(10, Role.ANALYST, "maxim-trend-setter", day()).result()
        assertEquals(listOf("O1", "O2", "O3", "O5"), res.rows().map { it.str("outlet_code")!! }, "enrolled or targeted outlets, default = the first programme (October)")
        val o1 = res.rows().by("outlet_code", "O1")
        assertEquals("gold", o1.str("incentive_slab")); assertEquals(100.0, o1.num("std_target")); assertEquals(5.0, o1.num("memo_target"))
        assertEquals(20.0, o1.num("std_achievement")); assertEquals(1.0, o1.num("memo_achievement")); assertEquals(80.0, o1.num("base_target"))
        val o2 = res.rows().by("outlet_code", "O2")
        assertEquals(null, o2.str("std_target"), "enrolled without a target"); assertEquals(0.0, o2.num("std_achievement"))
        assertTrue(res.rows().all { it.str("sales_criteria_achieved") == "Yes" }, "a campaign that sets no criteria: every member meets it, as on the vendor's sheet")
        // the date range feeds the achievement only: a day without sales still lists every enrolment
        val later = run(10, Role.ANALYST, "maxim-trend-setter", day("2026-12-06")).result().rows()
        assertEquals(4, later.size); assertTrue(later.all { it.num("std_achievement") == 0.0 })
        // a programme of another month answers no rows
        val nov = run(10, Role.ANALYST, "report-pick-list", pick("maxim_trend_setter")).result().rows().by("label", "Maxim Trend Setter (November)").num("id").toLong()
        assertEquals(emptyList(), run(10, Role.ANALYST, "maxim-trend-setter", day(extra = ""","programme":$nov""")).result().rows())
    }

    @Test
    fun aPageReadsTheSalesOfItsOwnShopsAndEqualsTheWholeReport() = app {
        twelveMoreOutlets()
        fresh.db.jdbi.useHandle<Exception> { h ->
            h.execute("INSERT INTO app.programme_enrolment (programme_id, outlet_id, tier_code, base_target, valid_from) SELECT p.id, o.id, 'gold', 10, DATE '2026-10-01' " +
                "FROM app.programme p, app.outlet o WHERE p.code IN ('NR-MTS-OCT', 'NR-SS-A') AND o.code LIKE 'N%'")
        }
        val maxim = pagesAreTheWholeReport(10, Role.ANALYST, "maxim-trend-setter", "2026-10-01", "2026-10-31", "std_achievement")
        assertEquals(16, maxim.size); assertEquals("O1", maxim[12].str("outlet_code")); assertEquals(20.0, maxim[12].num("std_achievement"), "a shop of the second page has its sales")
        assertEquals(15, pagesAreTheWholeReport(11, Role.TSO, "maxim-trend-setter", "2026-10-01", "2026-10-31", "memo_achievement").size, "the caller's own area")
        val ssA = run(10, Role.ANALYST, "report-pick-list", pick("superstar")).result().rows().by("label", "Super Star (October A)").num("id").toLong()
        val star = pagesAreTheWholeReport(10, Role.ANALYST, "superstar-campaign", "2026-10-01", "2026-10-31", "sales_criteria_achieved", ""","programme":$ssA""")
        assertEquals("Yes", star.by("outlet_code", "O1").str("sales_criteria_achieved")); assertEquals("No", star.by("outlet_code", "N01").str("sales_criteria_achieved"))
        fresh.db.jdbi.useHandle<Exception> { h ->
            h.execute("INSERT INTO app.programme (kind, code, name_en, active_from, active_to, status) VALUES ('campaign', 'NR-TS-OCT', 'Trend Setter (October)', DATE '2026-10-01', DATE '2026-10-31', 'active')")
            h.execute("INSERT INTO app.outlet_campaign_target (programme_id, month, outlet_id, std_target, memo_target, batch_uuid) SELECT p.id, DATE '2026-10-01', o.id, 10, 1, '00000000-0000-4000-8000-0000000000d1' " +
                "FROM app.programme p, app.outlet o WHERE p.code = 'NR-TS-OCT' AND (o.code LIKE 'N%' OR o.code = 'O1')")
            h.execute("INSERT INTO app.outlet_campaign_sku_target (programme_id, month, outlet_id, sku_id, qty_base, batch_uuid) SELECT p.id, DATE '2026-10-01', o.id, s.id, 10, '00000000-0000-4000-8000-0000000000d1' " +
                "FROM app.programme p, app.outlet o, app.sku s WHERE p.code = 'NR-TS-OCT' AND o.code = 'O1' AND s.code = 'SKU1'")
        }
        val trend = pagesAreTheWholeReport(10, Role.ANALYST, "trend-setter", "2026-10-01", "2026-10-31", "achievement")
        assertEquals(13, trend.size); assertEquals(20.0, trend.by("outlet_code", "O1").num("achievement"))
        // the narrowing itself: without O1 among the keys its sales are not read
        assertEquals(listOf(20L, 0L), listOf("O1", "N01").map { k -> salesRead(MaximTrendSetterReport, "std_achievement", "O1", listOf(k)) })
    }

    @Test
    fun theCampaignSettingsDecideTheCriteriaTheCheckpointTheSlabAndTheReward() = app {
        val progs = run(10, Role.ANALYST, "report-pick-list", pick("superstar")).result().rows()
        suspend fun rows(name: String) = run(10, Role.ANALYST, "superstar-reward", day(extra = ""","programme":${progs.by("label", name).num("id").toLong()}""")).result().rows()
        fun JsonObject.told() = listOf("sales_criteria_achieved", "eligible_40", "reward_eligible", "final_slab", "is_delivered").map { str(it) }
        val a = rows("Super Star (October A)"); val a1 = a.by("outlet_code", "O1")
        assertEquals("Achiever", a1.str("initial_slab"), "the label of the slab, not its code"); assertEquals(20.0, a1.num("std_achievement"), "the campaign's products count without a target per SKU")
        assertEquals(listOf("Yes", "Yes", "Yes", "Runner", "No"), a1.told()); assertEquals(750.0, a1.num("reward_amount"), "paid by the slab reached, not the slab enrolled")
        assertEquals(listOf("No", "No", "No", "Not Eligible", "No"), a.by("outlet_code", "O4").told()); assertEquals(0.0, a.by("outlet_code", "O4").num("reward_amount"))
        // the memo is one stick short, the smaller size does not count SKU1, and the sale came after the checkpoint day
        val b1 = rows("Super Star (October B)").by("outlet_code", "O1")
        assertEquals(listOf("No", "No", "No", "Not Eligible", "No"), b1.told()); assertEquals(20.0, b1.num("std_achievement")); assertEquals(0.0, b1.num("reward_amount"))
    }

    @Test
    fun theVendorColumnsKeepTheirPlaceAndThePersonalOneIsNullWithoutTheReveal() = app {
        val res = run(10, Role.ANALYST, "maxim-trend-setter", day()).result()
        assertEquals(
            listOf("Wing", "Division", "Territory Code", "Territory", "House", "Zone Code", "Zone", "Route Code", "Route", "Outlet Code", "Outlet Name", "Owner Name", "Incentive Slab",
                "Submitted By", "Is Sales Criteria Achieved", "Base Target", "Std Target", "Memo Target", "Std Achievement", "Memo Achievement"),
            labels(res),
        )
        assertTrue(res.rows().all { it.containsKey("owner_name") && it.str("owner_name") == null })
        assertEquals("Owner", run(10, Role.ANALYST, "maxim-trend-setter", day(), pii = true).result().rows().by("outlet_code", "O1").str("owner_name"))
        assertEquals(17, keys(run(10, Role.ANALYST, "trend-setter", day()).result()).size)
        assertEquals(30, keys(run(10, Role.ANALYST, "superstar-reward", day()).result()).size)
    }

    @Test
    fun scopeAndRolesAreEnforcedOnTheServer() = app {
        assertEquals(listOf("O1", "O2", "O3"), run(11, Role.TSO, "maxim-trend-setter", day()).result().rows().map { it.str("outlet_code")!! })
        assertEquals(listOf("O5"), run(14, Role.TSO, "maxim-trend-setter", day()).result().rows().map { it.str("outlet_code")!! })
        assertEquals(HttpStatusCode.Forbidden, run(11, Role.TSO, "maxim-trend-setter", day(extra = ""","geo":{"zone":[$z2]}""")).status)
        for (key in listOf("maxim-trend-setter", "trend-setter", "superstar-campaign", "outlet-reach", "browse-retailer", "unique-memo", "tri-max-reward")) {
            assertEquals(HttpStatusCode.Forbidden, run(10, Role.BRAND, key, day()).status, "$key is refused for a brand user")
        }
    }

    @Test
    fun pickListsAreDataDrivenAndInOrder() = app {
        val progs = run(10, Role.ANALYST, "report-pick-list", pick("maxim_trend_setter")).result().rows()
        assertEquals(listOf("Maxim Trend Setter (October)", "Maxim Trend Setter (November)"), progs.map { it.str("label")!! })
        assertEquals(listOf("Super Star (September)", "Super Star (October A)", "Super Star (October B)"), run(10, Role.ANALYST, "report-pick-list", pick("superstar")).result().rows().map { it.str("label")!! })
        val subs = run(10, Role.ANALYST, "report-pick-list", pick("sub_channel")).result().rows()
        assertTrue(subs.isNotEmpty() && subs.all { it.num("id") > 0 && !it.str("label").isNullOrBlank() }, "the options of the Sub Channel filter")
        assertTrue(run(10, Role.ANALYST, "report-pick-list", pick("category")).result().rows().any { it.str("label") == "Cigarettes" })
        assertFalse(run(10, Role.ANALYST, "report-pick-list", day()).status.isSuccess(), "a pick-list request names its list")
    }

    @Test
    fun browseRetailerHasTwentyFiveColumnsHeaderSearchAndTheActionColumn() = app {
        val res = run(10, Role.ANALYST, "browse-retailer", day()).result()
        assertEquals(25, keys(res).size); assertEquals("action", keys(res).last())
        assertEquals(listOf("O1", "O2", "O3", "O4", "O5"), res.rows().map { it.str("outlet_code")!! })
        assertTrue(res.rows().all { it.str("nid") == null && it.str("tin") == null && it.str("trade_license") == null })
        assertEquals(null, res.rows().by("outlet_code", "O1").str("contact_number"), "personal columns keep their place and are null without the reveal")
        val withPii = run(10, Role.ANALYST, "browse-retailer", day(), pii = true).result().rows().by("outlet_code", "O1")
        assertEquals("01700000001", withPii.str("contact_number")); assertEquals("Synthetic address", withPii.str("address"))
        assertEquals(listOf("O3"), run(10, Role.ANALYST, "browse-retailer", day(extra = ""","column_filters":{"outlet_code":"o3"}""")).result().rows().map { it.str("outlet_code")!! })
        assertEquals(listOf("O5"), run(14, Role.TSO, "browse-retailer", day()).result().rows().map { it.str("outlet_code")!! })
        assertFalse(run(10, Role.ANALYST, "browse-retailer", day(extra = ""","column_filters":{"no_such_column":"x"}""")).status.isSuccess())
        assertFalse(run(10, Role.ANALYST, "browse-retailer", day(extra = ""","column_filters":{"contact_number":"017"}""")).status.isSuccess(), "no search on a personal column that is not revealed")
    }

    @Test
    fun reachAndUniqueMemoAnswerWithTheVendorColumns() = app {
        val reach = run(10, Role.ANALYST, "outlet-reach", day()).result()
        assertEquals(
            listOf("Wing", "Division", "Territory Code", "Territory", "Zone", "Route Code", "Route", "Target Outlet", "Visited Outlet", "Non Visited Outlet", "Successful Call", "Zero Memo Outlet"),
            labels(reach),
        )
        val unique = run(10, Role.ANALYST, "unique-memo", day(extra = ""","location":"division"""")).result()
        assertEquals(listOf("Division", "Unique_Memo"), labels(unique))
        assertTrue(unique.rows().sumOf { it.num("unique_memo") } >= 1.0)
    }

    @Test
    fun matchBoxCountsTheSalesTheTargetTheProjectionAndTheIncentivePerSr() = app {
        val rows = run(10, Role.ANALYST, "match-box-lifting-star", day()).result().rows()
        val sr = rows.by("route_1_id", "R1")
        assertEquals(listOf("R2", null, "sr001", "SR One"), listOf(sr.str("route_2_id"), sr.str("route_3_id"), sr.str("sr_id"), sr.str("sr_name")), "one row per SR, its routes side by side")
        assertEquals(setOf("R1", "R3"), rows.map { it.str("route_1_id") }.toSet(), "R4M has no sale in the two months before")
        // 240 dozen = 20 gross in each month before: base 20, target 23. 36 dozen = 3 gross in 3 of 26 days: projection 26, achievement 26 / 23, ADS 1 against 20 / 26.
        for ((k, v) in mapOf("sales_prev2" to 20.0, "sales_prev1" to 20.0, "avg_base_sales" to 20.0, "target_15" to 23.0, "program_target" to 23.0, "month_sales" to 3.0, "projection" to 26.0,
            "achievement" to 1.130435, "ads_prev" to 0.7692, "ads_month" to 1.0, "growth" to 0.3, "slab_amount" to 15.0, "total_incentive" to 390.0)) assertEquals(v, sr.num(k), 0.0001, k)
        assertEquals("Winner" to "Silver", sr.str("status") to sr.str("achieved_slab"))
        // Base 15 gross: the target is the floor of 20. Projection 34.67: Gold.
        val r3 = rows.by("route_1_id", "R3")
        assertEquals(null, r3.str("sr_id")); assertEquals(20.0, r3.num("program_target")); assertEquals("Gold", r3.str("achieved_slab")); assertEquals(624.0, r3.num("total_incentive"), 0.01)
        // After a month without a sale the SR is not a winner.
        val later = run(10, Role.ANALYST, "match-box-lifting-star", day("2026-10-31")).result().rows().by("route_1_id", "R1")
        assertEquals("Keep Pushing" to "-", later.str("status") to later.str("achieved_slab")); assertEquals(3.0, later.num("projection")); assertEquals(0.0, later.num("total_incentive"))
    }

    @Test
    fun theMatchBoxFileIsTheVendorsSheetWithTwoHeadingRows() = app {
        val x = run(10, Role.ANALYST, "match-box-lifting-star", day().replace("\"json\"", "\"xlsx\""))
        assertEquals(HttpStatusCode.OK, x.status)
        assertTrue(x.headers["Content-Disposition"]!!.contains("SR Wise Match Box Lifting Star (October-2026).xlsx"))
        val f = java.io.File.createTempFile("matchbox", ".xlsx").also { it.deleteOnExit(); it.writeBytes(x.bodyAsBytes()) }
        val z = java.util.zip.ZipFile(f).use { z -> z.entries().asSequence().associate { it.name to z.getInputStream(it).readBytes().decodeToString() } }
        val sheet = z.getValue("xl/worksheets/sheet1.xml"); val strings = z.getValue("xl/sharedStrings.xml")
        for (m in listOf("D2:H3", "B6:B7", "O6:P6", "W6:Y6", "AA6:AC6")) assertTrue(sheet.contains("<mergeCell ref=\"$m\"/>"), "$m: $sheet")
        for (t in listOf("SR Wise Match Box Lifting Star Program(Oct-26)", "Aug-26", "Sep-26", "Oct-26_Sales", "Projection (Oct-26)", "Ads_Oct-26")) assertTrue(strings.contains(">$t<"), t)
        assertTrue(Regex("<c r=\"K4\"[^>]*><v>3</v>").containsMatchIn(sheet), "three working days are over"); assertTrue(sheet.contains("r=\"B8\"") && !sheet.contains("r=\"A8\""))
    }
}
