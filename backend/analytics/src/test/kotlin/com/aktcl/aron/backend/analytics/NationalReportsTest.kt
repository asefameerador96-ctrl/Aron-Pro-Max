package com.aktcl.aron.backend.analytics

import com.aktcl.aron.contract.Role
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
        assertEquals(null, o1.str("sales_criteria_achieved"), "no rule for the criteria in the evidence: null")
        // the date range feeds the achievement only: a day without sales still lists every enrolment
        val later = run(10, Role.ANALYST, "maxim-trend-setter", day("2026-12-06")).result().rows()
        assertEquals(4, later.size); assertTrue(later.all { it.num("std_achievement") == 0.0 })
        // a programme of another month answers no rows
        val nov = run(10, Role.ANALYST, "report-pick-list", pick("maxim_trend_setter")).result().rows().by("label", "Maxim Trend Setter (November)").num("id").toLong()
        assertEquals(emptyList(), run(10, Role.ANALYST, "maxim-trend-setter", day(extra = ""","programme":$nov""")).result().rows())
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
        assertEquals(listOf("Super Star (September)"), run(10, Role.ANALYST, "report-pick-list", pick("superstar")).result().rows().map { it.str("label")!! })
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
}
