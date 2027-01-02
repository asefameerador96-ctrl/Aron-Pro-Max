package com.aktcl.aron.backend.analytics

import com.aktcl.aron.contract.Role
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The `astha` report of docs/reports/08-astha-outlet.md (lane reports-master) on synthetic memos of 2026-10-04 (astha_report_extra.sql); the period 2026-10-01 to 2026-10-31 is the month.
 * Hand-computed control totals (volume in sticks, value in milli-taka):
 *   O1 (R1): volume target 150 (B1 100 + B2 50), till date 20 (the lighter-only memo is not cigarette) = 13.33 %, remaining 130; value target 1 000 000, till date 13 900 = 16 000 less the 1 600 line offer and the 500 entire-memo offer
 *            (a cigarette-only memo: all of it is on the cigarette line) = 1.39 %, remaining 986 100; memo target 5, till date 1 (cigarette memos only) = 20.00 %, remaining 4; brands with a target 2, reached 0.
 *   O3 (R1): a voided memo and a zero sale count nothing: till date 0 = 0.00 %; value target 0 has no percentage. O4 (R2): 5 of 10 = 50.00 %, value till date 4 500 (a mixed memo: the 1 000 entire-memo offer is split by gross, 500 on the cigarette line). O5 (R3, zone 2): 30 of 30 = 100.00 %, remaining 0, brand reached.
 */
class AsthaOutletReportTest : ReportFixture() {
    override val extraSql: String get() = javaClass.classLoader.getResourceAsStream("astha_report_extra.sql")!!.bufferedReader().readText()
    /** This class pins the net value; the default (list-price value) is pinned by [AsthaListValueTest]. */
    override val configOverrides = mapOf<String, kotlinx.serialization.json.JsonElement>("cfg.kpi.value_net_of_discount" to kotlinx.serialization.json.JsonPrimitive(true))

    private fun month(extra: String = "") = """{"period":{"from":"2026-10-01","to":"2026-10-31"},"output":{"format":"json","page_size":500}$extra}"""
    private fun JsonObject.long(k: String) = num(k).toLong()

    @Test
    fun oneRowPerAsthaOutletWithTargetTillDateAchievementAndRemainingForVolumeValueAndMemo() = app {
        val res = run(10, Role.ANALYST, "astha", month()).result()
        val rows = res.rows().associateBy { it.str("outlet_code") }
        assertEquals(listOf("O1", "O3", "O4", "O5"), res.rows().map { it.str("outlet_code")!! }, "ordered by territory, route and outlet; SL follows")
        assertEquals(listOf(1L, 2L, 3L, 4L), res.rows().map { it.long("sl") })
        val o1 = rows.getValue("O1")
        assertEquals(150L, o1.long("volume_target")); assertEquals(20L, o1.long("volume_till_date")); assertEquals(13.33, o1.num("volume_achievement_pct")); assertEquals(130L, o1.long("volume_remaining"))
        assertEquals(1_000_000L, o1.long("value_target_mtk")); assertEquals(13_900L, o1.long("value_till_date_mtk")); assertEquals(1.39, o1.num("value_achievement_pct")); assertEquals(986_100L, o1.long("value_remaining_mtk"))
        assertEquals(5L, o1.long("memo_target")); assertEquals(1L, o1.long("memo_till_date")); assertEquals(20.0, o1.num("memo_achievement_pct")); assertEquals(4L, o1.long("memo_remaining"))
        assertEquals(2L, o1.long("brands_with_target")); assertEquals(0L, o1.long("brands_reached"))
        assertEquals("R1", o1.str("route_code")); assertEquals("T1", o1.str("territory_code")); assertEquals(6L, o1.long("route_frequency"), "a daily route is six visits a week")
        val o3 = rows.getValue("O3")
        assertEquals(0L, o3.long("volume_till_date")); assertEquals(0.0, o3.num("volume_achievement_pct")); assertEquals(10L, o3.long("volume_remaining"))
        assertEquals(null, o3.str("value_achievement_pct"), "no value target, no percentage"); assertEquals(0L, o3.long("memo_till_date")); assertEquals(3L, o3.long("memo_remaining"))
        val o4 = rows.getValue("O4")
        assertEquals(5L, o4.long("volume_till_date")); assertEquals(4_500L, o4.long("value_till_date_mtk"), "mixed memo: 5 000 cigarette gross less half of the 1 000 entire-memo offer"); assertEquals(50.0, o4.num("volume_achievement_pct")); assertEquals(1L, o4.long("memo_till_date")); assertEquals(50.0, o4.num("memo_achievement_pct"))
        val o5 = rows.getValue("O5")
        assertEquals(100.0, o5.num("volume_achievement_pct")); assertEquals(0L, o5.long("volume_remaining")); assertEquals(1L, o5.long("brands_reached")); assertEquals(100.0, o5.num("memo_achievement_pct"))
    }

    /** D-ASTHA-LIST-02: a list without brands sets one volume target on the All Brand row; it counts in a month without a brand target and gives way to one. */
    @Test
    fun aVolumeTargetWithoutABrandCountsWhereNoBrandHasOne() = app {
        fun month(m: String, brand: String, std: Int) = fresh.db.jdbi.useHandle<Exception> { h ->
            h.execute("INSERT INTO app.astha_target (month, route_id, outlet_id, brand_id, std_target, memo_target) SELECT DATE '$m', r.id, o.id, (SELECT id FROM app.product_node WHERE level = 'brand' AND code = '$brand'), $std, 2 FROM app.route r, app.outlet o WHERE r.code = 'R1' AND o.code = 'O1'")
        }
        month("2026-12-01", "", 70); month("2027-01-01", "", 500); month("2027-01-01", "B1", 40)
        suspend fun target(from: String, to: String) = run(10, Role.ANALYST, "astha", """{"period":{"from":"$from","to":"$to"},"output":{"format":"json","page_size":500}}""").result().rows().by("outlet_code", "O1").long("volume_target")
        assertEquals(70L, target("2026-12-01", "2026-12-31")); assertEquals(220L, target("2026-10-01", "2026-12-31")); assertEquals(40L, target("2027-01-01", "2027-01-31"))
    }

    @Test
    fun aPageReadsTheSalesOfItsOwnShopsAndEqualsTheWholeReport() = app {
        twelveMoreOutlets()
        fresh.db.jdbi.useHandle<Exception> { h ->
            h.execute("INSERT INTO app.astha_target (month, route_id, outlet_id, brand_id, std_target, memo_target) SELECT DATE '2026-10-01', route_id, id, NULL, 30, 2 FROM app.outlet WHERE code LIKE 'N%'")
        }
        val rows = pagesAreTheWholeReport(10, Role.ANALYST, "astha", "2026-10-01", "2026-10-31", "volume_till_date")
        assertEquals(16, rows.size); assertEquals((1L..16L).toList(), rows.map { it.long("sl") }); assertEquals("O1", rows[12].str("outlet_code"))
        assertEquals(20L, rows[12].long("volume_till_date"), "a shop of the second page has its sales"); assertEquals(13_900L, rows[12].long("value_till_date_mtk"))
        assertEquals(1L, rows.by("outlet_code", "O5").long("brands_reached"))
        assertEquals(15, pagesAreTheWholeReport(11, Role.TSO, "astha", "2026-10-01", "2026-10-31", "memo_remaining").size, "the caller's own area")
        // the narrowing itself: without O1 among the keys its sales are not read
        assertEquals(listOf(20L, 0L), listOf("O1", "O5").map { k -> salesRead(AsthaOutletReport, "volume_till_date", "O1", listOf(k)) })
        // a header search on a sales column needs every sale: the page cannot be chosen without them
        val found = run(10, Role.ANALYST, "astha", """{"period":{"from":"2026-10-01","to":"2026-10-31"},"output":{"format":"json","page_size":10},"column_filters":{"volume_till_date":"20"}}""").result().rows()
        assertEquals(listOf("O1"), found.map { it.str("outlet_code") })
    }

    @Test
    fun theColumnsAreTheVendorsInOrderAndThePhoneIsPersonal() = app {
        fun keys(r: JsonObject) = (r["columns"] as JsonArray).map { it.jsonObject.str("key")!! }
        val plain = keys(run(10, Role.ANALYST, "astha", month()).result())
        assertEquals(
            listOf("sl", "wing", "division", "territory_code", "territory", "zone", "route_code", "route", "route_frequency", "outlet_name", "outlet_code", "mobile_no", "astha_category",
                "volume_target", "volume_till_date", "volume_achievement_pct", "volume_remaining", "value_target_mtk", "value_till_date_mtk", "value_achievement_pct", "value_remaining_mtk",
                "memo_target", "memo_till_date", "memo_achievement_pct", "memo_remaining", "brands_with_target", "brands_reached"),
            plain, "Mobile No sits after Outlet Code in the vendor report; it is a personal column, so it keeps its place and stays empty without the reveal window",
        )
        val withPii = run(10, Role.ANALYST, "astha", month(), pii = true).result()
        assertEquals("mobile_no", keys(withPii)[11])
        assertEquals("01700000001", withPii.rows().by("outlet_code", "O1").str("mobile_no"))
        assertTrue(run(10, Role.ANALYST, "astha", month()).result().rows().all { it.containsKey("mobile_no") && it.str("mobile_no") == null }, "the column keeps its place, the number is never sent")
    }

    @Test
    fun scopeAndRolesAndThePeriodAreEnforcedOnTheServer() = app {
        assertEquals(listOf("O1", "O3", "O4"), run(11, Role.TSO, "astha", month()).result().rows().map { it.str("outlet_code")!! })
        assertEquals(listOf("O5"), run(14, Role.TSO, "astha", month()).result().rows().map { it.str("outlet_code")!! })
        assertEquals(HttpStatusCode.Forbidden, run(11, Role.TSO, "astha", month(""","geo":{"zone":[$z2]}""")).status)
        // a brand user is refused: a total-cigarette figure would carry other brands
        assertEquals(HttpStatusCode.Forbidden, run(10, Role.BRAND, "astha", month()).status)
        // the till-date window is the period's own days: after the sales the targets stand and nothing is achieved; a month with no target has no row
        val later = run(10, Role.ANALYST, "astha", """{"period":{"from":"2026-10-05","to":"2026-10-31"},"output":{"format":"json","page_size":500}}""").result().rows()
        assertEquals(4, later.size); assertTrue(later.all { it.long("volume_till_date") == 0L && it.long("memo_till_date") == 0L })
        assertEquals(emptyList(), run(10, Role.ANALYST, "astha", """{"period":{"from":"2026-11-01","to":"2026-11-30"},"output":{"format":"json","page_size":500}}""").result().rows())
    }
}

/** The default of `cfg.kpi.value_net_of_discount` (off, D-ASTHA-VALUE-01): the Astha value is the value of the sales at their price, offers not taken off; volume and memos are the same. */
class AsthaListValueTest : ReportFixture() {
    override val extraSql: String get() = javaClass.classLoader.getResourceAsStream("astha_report_extra.sql")!!.bufferedReader().readText()

    @Test
    fun theValueIsTheSalesAtTheirPriceWithoutTheOffers() = app {
        val rows = run(10, Role.ANALYST, "astha", """{"period":{"from":"2026-10-01","to":"2026-10-31"},"output":{"format":"json","page_size":500}}""").result().rows()
        val o1 = rows.by("outlet_code", "O1"); val o4 = rows.by("outlet_code", "O4")
        assertEquals(16_000L, o1.num("value_till_date_mtk").toLong()); assertEquals(984_000L, o1.num("value_remaining_mtk").toLong()); assertEquals(20L, o1.num("volume_till_date").toLong())
        assertEquals(5_000L, o4.num("value_till_date_mtk").toLong()); assertEquals(1L, o1.num("memo_till_date").toLong())
    }
}
