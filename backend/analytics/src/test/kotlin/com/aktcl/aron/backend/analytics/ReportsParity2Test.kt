package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.Reach
import com.aktcl.aron.backend.platform.RegistryDefaults
import com.aktcl.aron.contract.Role
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.util.zip.ZipFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Lane reports-parity-2 (D-REPORTS-PARITY-01..08) on SYNTHETIC data only: the seeded day of [ReportFixture] (2026-10-04, a Sunday). The older classes keep pinning
 * the setting values they were written for; the classes here pin the new defaults, the per-role limits, the subtotal rows and the one-file workbooks.
 */
class SubtotalRowsTest {
    private fun row(zone: String, route: Int, day: Int): Map<String, JsonElement> = mapOf(
        "wing_code" to JsonPrimitive("W1"), "wing" to JsonPrimitive("Wing"), "division_code" to JsonPrimitive("D1"), "division" to JsonPrimitive("Div"),
        "territory_code" to JsonPrimitive("T1"), "territory" to JsonPrimitive("Terr"), "zone_code" to JsonPrimitive(zone), "zone" to JsonPrimitive("Zone $zone"),
        "route_code" to JsonPrimitive("R$route"), "day" to JsonPrimitive(day), "p1_std" to JsonPrimitive(1), "p1_memo" to JsonPrimitive(2),
    )

    /** The spec's example (M-32): 2 zones x 11 routes x 30 days with the header on sheet row 9 give `ZONE (...) TOTAL` on sheet rows 340 and 671, then the upper totals. */
    @Test
    fun zoneTotalsFollowTheZonesLastRowAndTheUpperLevelsCloseAtTheEnd() {
        val spec = ReportOutputs.SubtotalSpec(
            listOf(
                ReportOutputs.SubtotalLevel("WING", "wing_code", "wing"), ReportOutputs.SubtotalLevel("DIVISION", "division_code", "division"),
                ReportOutputs.SubtotalLevel("TERRITORY", "territory_code", "territory"), ReportOutputs.SubtotalLevel("ZONE", "zone_code", "zone"),
            ),
            listOf("p1_std", "p1_memo"), "wing_code",
        )
        val t = ReportOutputs.SubtotalRows(spec)
        val out = mutableListOf<Map<String, JsonElement>>()
        for (z in listOf("Z1", "Z2")) for (r in 1..11) for (d in 1..30) { val x = row(z, r, d); out += t.before(x); out += x }
        out += t.end()
        fun label(i: Int) = out[i].getValue("wing_code").jsonPrimitive.content
        fun sheetRow(i: Int) = i + 10                                                        // data starts on sheet row 10
        assertEquals(660 + 6, out.size)
        assertEquals("ZONE (ZONE Z1) TOTAL", label(330)); assertEquals(340, sheetRow(330))
        assertEquals("ZONE (ZONE Z2) TOTAL", label(661)); assertEquals(671, sheetRow(661))
        assertEquals(listOf("TERRITORY (TERR) TOTAL", "DIVISION (DIV) TOTAL", "WING (WING) TOTAL", "GRAND TOTAL"), (662..665).map { label(it) })
        assertEquals(330L, out[330].getValue("p1_std").jsonPrimitive.content.toLong()); assertEquals(660L, out[661].getValue("p1_memo").jsonPrimitive.content.toLong())
        assertEquals(660L, out[665].getValue("p1_std").jsonPrimitive.content.toLong()); assertEquals(1320L, out[665].getValue("p1_memo").jsonPrimitive.content.toLong())
        assertFalse(out[330].containsKey("route_code"), "a total row carries its text and the sums only")
    }
}

/** V0403: the export row limit and the personal-data day budget are read for the caller's role. */
class ReportRoleLimitsTest : ReportFixture() {
    override val keepRoleLimits = true
    override val configOverrides: Map<String, JsonElement> = mapOf("cfg.ops.report_sync_max_rows" to JsonPrimitive(1), "cfg.ops.report_export_max_rows" to JsonPrimitive(1))

    @Test
    fun aNationalRoleExportsAboveTheGlobalLimitAndATerritoryRoleIsHeldToIt() = app {
        val q = """{"period":{"date":"2026-10-04"},"output":{"format":"xlsx","page_size":500}}"""
        // ANALYST: three route rows, the global limit is 1, the role's own value (1,000,000) decides: an export job.
        assertEquals(HttpStatusCode.Accepted, run(10, Role.ANALYST, "std-memo-by-route", q).status)
        // TSO of zone 1: two route rows, no value for the role on this key, so the global limit (1) refuses it.
        val tso = run(11, Role.TSO, "std-memo-by-route", q)
        assertEquals(HttpStatusCode.PayloadTooLarge, tso.status); assertTrue(tso.result().toString().contains("ERR_REPORT_TOO_LARGE"))
    }

    @Test
    fun theSeededRoleValuesAreTheOwnersTiers() {
        val now = Instant.parse("2026-10-04T12:00:00Z")
        val cfg = RegistryDefaults()
        fun v(key: String, role: Role) = fresh.db.jdbi.withHandle<Int, Exception> { ReportLimits.int(it, cfg, key, role, now, -1) }
        fun roleValue(key: String, role: String) = fresh.db.jdbi.withHandle<Int, Exception> {
            it.createQuery("SELECT count(*) FROM app.cfg_value v JOIN app.role_def r ON r.ordinal = v.scope_id WHERE v.scope_type = 'role' AND v.key = :k AND r.role = :r").bind("k", key).bind("r", role).mapTo(Int::class.java).one()
        }
        assertEquals(1_000_000, v("cfg.ops.report_export_max_rows", Role.NATIONAL)); assertEquals(1_000_000, v("cfg.ops.report_export_max_rows", Role.SUPERADMIN))
        assertEquals(0, roleValue("cfg.ops.report_export_max_rows", "TSO"), "no role value: the global value decides")
        assertEquals(2_000_000, v("cfg.pii.export_rows_per_day", Role.NATIONAL)); assertEquals(400_000, v("cfg.pii.export_rows_per_day", Role.WM))
        assertEquals(100_000, v("cfg.pii.export_rows_per_day", Role.DMO)); assertEquals(20_000, v("cfg.pii.export_rows_per_day", Role.TSO))
        assertEquals(0, roleValue("cfg.pii.export_rows_per_day", "AMO"), "no role value: the global value decides")
    }
}

/** The SR Efficiency defaults of the previous system (G-39): a flag needs 14 days of the period; on the one-day fixture of [SrAirReportsTest] no SR is flagged. */
class SrAirFlagRuleTest : ReportFixture() {
    override val extraSql = SrAirReportsTest().extraSql

    @Test
    fun withTheDefaultRuleADayOfLateStartFlagsNoSr() = app {
        val sr = run(10, Role.ANALYST, "sr-air-top-sr").result().rows()
        // share_of_days gives 30, 40 and 80 on the same data (SrAirReportsTest); min_days = 14 drops the SR-basis flags (late start: sr002, sr003; short calls: sr003).
        assertEquals(listOf("sr001" to 30.0, "sr002" to 20.0, "sr003" to 40.0), sr.map { it.str("username")!! to it.num("air_pct") }.sortedBy { it.first })
    }

    /** D-REPORTS-SRAIR-07: the Summary and the unit sheets count SR-days with the issue / working days, a half to the even number; the SR sheet keeps its 14 days. */
    @Test
    fun theSummaryAndTheUnitsCountTheSrsOfAnAverageWorkingDay() = app {
        suspend fun air(k: String, to: String) = run(10, Role.ANALYST, k, """{"period":{"from":"2026-10-04","to":"$to"},"output":{"format":"json","page_size":500}}""").result().rows()
        suspend fun counts(to: String) = air("sr-air-summary", to).filter { it.str("no") in setOf("3", "6", "7") }.map { it.num("sr").toInt() }
        // One day: two late SRs, one with short calls. The days after the last call of the period do not divide it.
        assertEquals(listOf(2, 1, 0), counts("2026-10-04")); assertEquals(listOf(2, 1, 0), counts("2026-10-08"))
        assertEquals(50.0, air("sr-air-top-division", "2026-10-08").single().num("air_pct"))
        // A second working day on which only sr001 calls, in time: 2 late SR-days / 2 = 1; 1 short SR-day / 2 = a half = 0.
        fresh.dataSource.connection.use { c ->
            c.createStatement().use {
                it.execute(
                    "INSERT INTO dw.agg_daily_sr_efficiency SELECT (jsonb_populate_record(e, jsonb_build_object('business_date', '2026-10-05', 'first_call_at', '2026-10-05T03:00:00Z'))).* " +
                        "FROM dw.agg_daily_sr_efficiency e JOIN app.app_user u ON u.id = e.user_id WHERE u.username = 'sr001'",
                )
            }
        }
        assertEquals(listOf(1, 0, 0), counts("2026-10-08"))
        // 6 calls: 4 with one cigarette SKU, 5 without bidi, lighter or match; one late SR of three.
        assertEquals(36.67, air("sr-air-top-division", "2026-10-08").single().num("air_pct"))
        assertEquals(20.0, air("sr-air-top-sr", "2026-10-08").by("username", "sr002").num("air_pct"))
    }
}

/**
 * D-REPORTS-SRAIR-08: Memo With No BLM counts only in the listed territories. Three of the four calls of the fixture have no bidi, lighter or match; they are in territory T1,
 * which is not listed here, so every sheet reads 0 while the calls stay counted. [SrAirFlagRuleTest] and [SrAirReportsTest] keep the empty list (everywhere).
 */
class SrAirNoBlmOtherTerritoryTest : ReportFixture() {
    override val extraSql = SrAirReportsTest().extraSql
    override val configOverrides: Map<String, JsonElement> = mapOf("cfg.report.no_blm_territories" to kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive(9999), JsonPrimitive("x'; --"))))

    @Test
    fun aTerritoryThatIsNotListedReadsZeroInEverySheet() = app {
        val s = run(10, Role.ANALYST, "sr-air-summary").result().rows()
        val nb = s.single { it.str("head") == "Memo With No BLM" }
        assertEquals(0, nb.num("call_number").toInt()); assertEquals(0.0, nb.num("pct")); assertEquals(4, s.single { it.str("head") == "Total Successful Call" }.num("call_number").toInt())
        assertEquals(35.0, s.single { it.str("head") == "AIR %" }.num("pct")) // 50 with the three memos: (2/3 + 3/4 + 0 + 1/3 + 0) / 5
        assertEquals(35.0, run(10, Role.ANALYST, "sr-air-top-division").result().rows().single().num("air_pct"))
        assertTrue(run(10, Role.ANALYST, "sr-air-raw").result().rows().all { it.num("memo_with_no_blm").toInt() == 0 })
        assertEquals(0, run(10, Role.ANALYST, "sr-air-memo-no-blm").result().rows().size)
    }
}

/** The same with T1 in the list, and with a list but the rule `all_territories`: both count the three memos. */
class SrAirNoBlmListedTest : ReportFixture() {
    override val extraSql = SrAirReportsTest().extraSql
    override val configOverrides: Map<String, JsonElement> = mapOf("cfg.report.no_blm_territories" to kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive(9999), JsonPrimitive("T1"))))

    @Test
    fun aListedTerritoryCounts() = app {
        assertEquals(3, run(10, Role.ANALYST, "sr-air-summary").result().rows().single { it.str("head") == "Memo With No BLM" }.num("call_number").toInt())
        assertEquals(2, run(10, Role.ANALYST, "sr-air-memo-no-blm").result().rows().size)
    }
}

class SrAirNoBlmEverywhereTest : ReportFixture() {
    override val extraSql = SrAirReportsTest().extraSql
    override val configOverrides: Map<String, JsonElement> = mapOf(
        "cfg.report.no_blm_territories" to kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive(9999))), "cfg.report.no_blm_rule" to JsonPrimitive("all_territories"),
    )

    @Test
    fun theOtherRuleIgnoresTheList() = app {
        assertEquals(3, run(10, Role.ANALYST, "sr-air-summary").result().rows().single { it.str("head") == "Memo With No BLM" }.num("call_number").toInt())
        assertEquals(50.0, run(10, Role.ANALYST, "sr-air-top-division").result().rows().single().num("air_pct"))
    }
}

/** V0430: the cut-offs and grade bands are settings. Fixture: first calls 10:00, 10:30 and 13:00, average calls of 5 minutes (sr001, sr002) and less (sr003). */
class SrAirThresholdSettingsTest : ReportFixture() {
    override val extraSql = SrAirReportsTest().extraSql
    override val configOverrides: Map<String, JsonElement> = mapOf(
        "cfg.report.air_flag_rule" to JsonPrimitive("share_of_days"), "cfg.report.air_first_call_cutoff" to JsonPrimitive("09:30"),
        "cfg.report.air_short_call_seconds" to JsonPrimitive(301), "cfg.report.air_outside_geo_calls" to JsonPrimitive(25),
        "cfg.report.air_grade_a_max_pct" to JsonPrimitive(60), "cfg.report.air_grade_b_max_pct" to JsonPrimitive(80),
    )

    @Test
    fun theSheetsAndTheSummaryFollowTheSettings() = app {
        assertEquals(3, run(10, Role.ANALYST, "sr-air-first-call").result().rows().size) // two with the default 10:00
        assertEquals(3, run(10, Role.ANALYST, "sr-air-short-calls").result().rows().size) // one with the default 180 seconds
        val s = run(10, Role.ANALYST, "sr-air-summary").result().rows()
        assertEquals(3, s.single { it.str("head") == "First Call After 9:30 AM" }.num("sr").toInt())
        assertEquals(3, s.single { it.str("head") == "Avg Call < 301 Sec" }.num("sr").toInt())
        assertEquals(0, s.single { it.str("head") == "Outside Geo > 25 Calls" }.num("sr").toInt())
        val air = s.single { it.str("head") == "AIR %" }
        assertEquals(70.0, air.num("pct")); assertEquals("B", air.str("grade")) // C with the default bands
    }
}

/** Geo Fencing Progression, default layout `both` (G-38): the old daily % (covered / Total Outlets, a fraction of 1) beside the scheduled-basis percentage. */
class GeoProgressionLayoutTest : ReportFixture() {
    override val extraSql = GeoCallReportsTest().extraSql
    override val configOverrides: Map<String, JsonElement> = mapOf("cfg.report.geo_count_rule" to JsonPrimitive("in_radius"))
    private val d = "d20261004"

    @Test
    fun theDefaultLayoutCarriesBothPercentages() = app {
        val res = run(10, Role.ANALYST, "geo-fencing-progression").result()
        val keys = res["columns"]!!.jsonArray.map { it.jsonObject["key"]!!.jsonPrimitive.content }
        assertEquals(listOf("${d}_total_outlets", "${d}_covered_outlets", "${d}_total_cover_pct", "${d}_scheduled_outlets", "${d}_cover_pct"), keys.subList(12, 17))
        assertEquals(listOf("tot_total_outlets", "tot_any_time", "tot_any_cover_pct", "tot_covered", "amo_visit", "flag"), keys.drop(17))
        val r1 = res.rows().by("route_code", "R1")                                           // 3 outlets, 2 geo-fenced
        assertEquals(2.0 / 3.0, r1.num("${d}_total_cover_pct"), 0.0001); assertEquals(66.67, r1.num("${d}_cover_pct"), 0.001)
        assertEquals(2.0 / 3.0, r1.num("tot_any_cover_pct"), 0.0001); assertEquals(null, r1.str("amo_visit"))
        assertEquals(1.0, res.rows().by("route_code", "R2").num("${d}_total_cover_pct"), 0.0001)
    }
}

/** The same report in the `vendor` layout: exactly the previous system's columns. */
class GeoProgressionVendorLayoutTest : ReportFixture() {
    override val extraSql = GeoCallReportsTest().extraSql
    override val configOverrides: Map<String, JsonElement> = mapOf("cfg.report.geo_progression_layout" to JsonPrimitive("vendor"))

    @Test
    fun theVendorLayoutHasThreeColumnsPerDayTheTotalBlockAndAmoVisit() = app {
        val res = run(10, Role.ANALYST, "geo-fencing-progression").result()
        val keys = res["columns"]!!.jsonArray.map { it.jsonObject["key"]!!.jsonPrimitive.content }
        assertEquals(listOf("d20261004_total_outlets", "d20261004_covered_outlets", "d20261004_total_cover_pct", "tot_total_outlets", "tot_any_time", "tot_any_cover_pct", "amo_visit"), keys.drop(12))
    }
}

/** The default rule of a captured call (`cfg.report.geo_count_rule` = `any_location`, D-GEO-COUNT-01): a call outside the radius counts as in the previous system, a mocked position never does. */
class GeoCountRuleTest : ReportFixture() {
    override val extraSql = GeoCallReportsTest().extraSql

    @Test
    fun aCallOutsideTheRadiusCountsInBothGeoReportsAndAMockedOneDoesNot() = app {
        val r1 = run(10, Role.ANALYST, "geo-fencing-progression").result().rows().by("route_code", "R1")
        assertEquals(3.0, r1.num("d20261004_covered_outlets"), "O1 and O3 in range, O2 outside the radius")
        assertEquals(3.0, r1.num("tot_any_time"))
        val rows = run(10, Role.ANALYST, "by-outlet-geo-capture").result().rows()
        assertEquals(1.0, rows.by("outlet_code", "O2").num("capture_count")); assertEquals(1.0, rows.by("outlet_code", "O1").num("capture_count"))
    }
}

/** SR Efficiency and Online Offline Sales as ONE file each (contract 1.66.0). */
class WorkbookExportTest : ReportFixture() {
    private fun sheetNames(bytes: ByteArray): String {
        // Read through the central directory (a streamed xlsx carries its entry sizes after the data, which a ZipInputStream refuses).
        val f = java.nio.file.Files.createTempFile("aron-test-", ".xlsx")
        try {
            java.nio.file.Files.write(f, bytes)
            ZipFile(f.toFile()).use { z -> return z.getInputStream(z.getEntry("xl/workbook.xml")).readBytes().toString(Charsets.UTF_8) }
        } finally {
            java.nio.file.Files.deleteIfExists(f)
        }
    }

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.export(key: String, query: String = body(format = "xlsx")): ByteArray {
        storedExports.clear()
        val r = run(10, Role.ANALYST, key, query)
        assertEquals(HttpStatusCode.Accepted, r.status, key)
        val id = r.result()["export_id"]!!.jsonPrimitive.content
        exports.runUntilIdle()
        val job = client.get("/v1/report-exports/$id") { bearerAuth(TestTokens.web(10, Role.ANALYST)) }.result()
        assertEquals("done", job["status"]!!.jsonPrimitive.content, job.toString())
        return storedExports.values.single()
    }

    @Test
    fun srEfficiencyIsOneFileOfThirteenSheetsInTheVendorsOrder() = app {
        val xml = sheetNames(export("sr-efficiency-workbook"))
        val order = listOf("Summary", "Top Division", "Top Territory", "Top Zone", "Top SR", "First Call After 10am", "Memo With No BLM", "Memo With No Internet", "Raw Data").map { xml.indexOf("name=\"$it\"") }
        assertTrue(order.all { it >= 0 }, xml); assertEquals(order.sorted(), order)
    }

    @Test
    fun onlineOfflineIsOneFileOfFourSheets() = app {
        val xml = sheetNames(export("online-offline-workbook"))
        for (n in listOf("Territory Sales(Cigarette)", "Route Sales(Cigarette)", "Territory Wise Call", "Route Wise Call")) assertTrue(xml.contains("name=\"$n\""), "$n in $xml")
    }

    @Test
    fun gigoIsOneFileOfEightSheetsInTheVendorsOrder() = app {
        val xml = sheetNames(export("gigo-workbook", """{"period":{"month":"2026-10"},"output":{"format":"xlsx","page_size":50}}"""))
        val order = listOf("Summary", "Sales Spike &gt;150%", "Memo Spike &gt;150%", "Overstock &gt;50% SKU Spike", "Visit Sequence Change &gt;10", "Visit Time 90 Min Deviation", "SKU Spike", "Raw Data")
            .map { n -> xml.replace("name=\"${n.replace("&gt;", ">")}\"", "name=\"$n\"").indexOf("name=\"$n\"") }
        assertTrue(order.all { it >= 0 }, xml); assertEquals(order.sorted(), order)
    }

    @Test
    fun theSrDailyDashboardHasASheetPerBrandBetweenTheSummaryAndTheTotal() = app {
        val xml = sheetNames(export("tso-sr-daily-workbook", """{"period":{"date":"2026-10-04"},"output":{"format":"xlsx","page_size":50}}"""))
        val order = listOf("Summary", "BrandOne Target Missed Outlets", "BrandTwo Target Missed Outlets", "Cigarette Target Missed Outlets", "Total").map { xml.indexOf("name=\"$it\"") }
        assertTrue(order.all { it >= 0 }, xml); assertEquals(order.sorted(), order)
    }

    @Test
    fun aWorkbookIsExcelOnlyAndABrandUserIsRefused() = app {
        assertEquals(HttpStatusCode.BadRequest, run(10, Role.ANALYST, "sr-efficiency-workbook").status)
        fresh.db.jdbi.useHandle<Exception> { it.execute("INSERT INTO app.app_user (id, username, full_name, role, must_change_password) OVERRIDING SYSTEM VALUE VALUES (16, 'user16', 'User 16', 'BRAND', false)") }
        reaches[16] = Reach(16, Role.BRAND, day, true, emptySet(), emptySet(), false, emptyList())
        for (k in listOf("sr-efficiency-workbook", "online-offline-workbook", "gigo-outlets", "gigo-summary", "gigo-workbook", "tso-sr-daily", "tso-sr-daily-missed", "tso-sr-daily-workbook", "std-memo", "route-bsr-cpr")) assertEquals(HttpStatusCode.Forbidden, run(16, Role.BRAND, k, body(format = "xlsx")).status, k)
    }
}
