package com.aktcl.aron.backend.analytics

import com.aktcl.aron.contract.Role
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The vendor SR Efficiency (AIR) report, all thirteen sheets (docs/reports/04, lane reports-sr, contract 1.43.0) on SYNTHETIC data: the seeded day of [ReportFixture]
 * (2026-10-04, a Sunday, three SRs on three routes in two zones) with three scripted changes, so every figure below is hand-computed:
 *  - a bidi SKU line on sr002's memo (it then has a BLM item), the memo of sr003 captured offline, and sr003's call lasts 30 seconds.
 * Dhaka local times: sr001 calls 10:00 and 11:00 (memos 10:10, 11:10; two cigarette SKUs in the second; one force sale), sr002 calls 10:30 (memo 10:40),
 * sr003 calls 13:00 (memo 13:10). Every call lasts 5 minutes except sr003's. Flags: late start = first call after 10:00 (sr002, sr003), short average (sr003).
 * AIR: sr001 = (0.5 + 1)/5 = 30 %; sr002 = (1 + 0 + 1)/5 = 40 %; sr003 = (1 + 1 + 1 + 1)/5 = 80 %; zone 1 = (2/3 + 2/3 + 1/2)/5 = 36.67 %; company = (2/3 + 3/4 + 3/4 + 1/3 + 0)/5 = 50 %.
 */
class SrAirReportsTest : ReportFixture() {
    // D-REPORTS-PARITY-04: the defaults are now the previous system's (flag at 14 days, every calendar day). This class keeps pinning the other value of both settings
    // (more than half of the days worked, working days only) on its one-day fixture; the defaults are pinned by SrAirFlagRuleTest.
    override val configOverrides: Map<String, kotlinx.serialization.json.JsonElement> = mapOf(
        "cfg.report.air_flag_rule" to kotlinx.serialization.json.JsonPrimitive("share_of_days"),
        "cfg.report.air_working_days_only" to kotlinx.serialization.json.JsonPrimitive(true),
    )
    public override val extraSql = """
INSERT INTO app.product_node (level, code, name) VALUES ('category','CATB','Bidi');
INSERT INTO app.product_node (level, code, name, parent_id) VALUES ('segment','SEGB','BidiSeg',(SELECT id FROM app.product_node WHERE code='CATB'));
INSERT INTO app.product_node (level, code, name, parent_id) VALUES ('brand','BB','BidiBrand',(SELECT id FROM app.product_node WHERE code='SEGB'));
INSERT INTO app.product_node (level, code, name, parent_id) VALUES ('variant','VB','BidiVar',(SELECT id FROM app.product_node WHERE code='BB'));
INSERT INTO app.sku (code, variant_id, category_code, name, short_name, base_unit, base_per_pack, entry_unit_default)
  SELECT 'SKU3', id, 'bidi', 'Sku Three', 'S3', 'stick', 10, 'stick' FROM app.product_node WHERE code='VB';
SELECT pg_temp.line('00000000-0000-4000-8000-0000000000a4', 2, 'SKU3', 4, 500, 'sale');
ALTER TABLE app.memo DISABLE TRIGGER USER;
UPDATE app.memo SET captured_offline = true WHERE client_uuid = '00000000-0000-4000-8000-0000000000a5';
ALTER TABLE app.memo ENABLE TRIGGER USER;
ALTER TABLE app.visit DISABLE TRIGGER USER;
UPDATE app.visit SET ended_at = opened_at + interval '30 seconds' WHERE client_uuid = '00000000-0000-4000-8000-000000000005';
ALTER TABLE app.visit ENABLE TRIGGER USER;
-- An AMO Control Call with a sale (one cigarette SKU) on sr001's route: its memo is an AMO's, so it is in no SR sheet.
INSERT INTO app.app_user (username, full_name, role, must_change_password) VALUES ('amo001','AMO One','AMO',false);
ALTER TABLE app.visit DISABLE TRIGGER USER;
ALTER TABLE app.memo DISABLE TRIGGER USER;
SELECT pg_temp.visit('00000000-0000-4000-8000-000000000006', 'amo001', 'R1', 'O2', 9, TIMESTAMPTZ '2026-10-04 04:20Z', 'in_range', 'sale_allowed', false, 'sold');
UPDATE app.visit SET visit_kind = 'amo_control_call' WHERE client_uuid = '00000000-0000-4000-8000-000000000006';
SELECT pg_temp.memo('00000000-0000-4000-8000-0000000000a7', '00000000-0000-4000-8000-000000000006', 'amo001', 'R1', 'O2', 'amo001-261004-001', TIMESTAMPTZ '2026-10-04 04:25Z', 8000, 8000, 1, 'active');
SELECT pg_temp.line('00000000-0000-4000-8000-0000000000a7', 1, 'SKU1', 10, 800, 'sale');
ALTER TABLE app.memo ENABLE TRIGGER USER;
ALTER TABLE app.visit ENABLE TRIGGER USER;
    """.trimIndent()

    private val sheets = listOf(
        "sr-air-summary", "sr-air-top-division", "sr-air-top-territory", "sr-air-top-zone", "sr-air-top-sr", "sr-air-raw", "sr-air-first-call", "sr-air-memo-one-sku",
        "sr-air-memo-two-sku", "sr-air-memo-no-blm", "sr-air-memo-no-internet", "sr-air-short-calls", "sr-air-outside-geo",
    )

    @Test
    fun theThirteenSheetsAreRegisteredWithTheSpecColumnsInOrder() {
        val keys = ReportHandlers.all.map { it.definition.report_key }
        for (s in sheets) assertTrue(s in keys, s)
        fun cols(k: String) = ReportHandlers.all.single { it.definition.report_key == k }.definition.columns.map { it.label_en }
        assertEquals(listOf("No", "Head", "SR", "Call Number", "%", "Grade"), cols("sr-air-summary"))
        assertEquals(listOf("Wing", "Division", "AIR %"), cols("sr-air-top-division"))
        assertEquals(listOf("Wing", "Division", "Territory Name", "AIR %"), cols("sr-air-top-territory"))
        assertEquals(listOf("Wing", "Division", "Territory Name", "Zone", "AIR %"), cols("sr-air-top-zone"))
        assertEquals(listOf("Wing", "Division", "Territory Name", "Zone", "SR Name", "AIR %", "Username"), cols("sr-air-top-sr"))
        val raw = listOf(
            "Date", "Wing_Code", "Wing", "Division_Code", "Division", "Territory_Code", "Territory", "House_Code", "House", "Zone_Code", "Zone", "Route_Code", "Route", "Username", "Sr_Name",
            "Service_Start_Time", "First_Call_Time", "Min_Call_Duration", "Max_Call_Duration", "Avg_Call_Duration", "Successfull_Call", "Memo_With_1_Sku(Cigarette)", "Memo_With_2_Sku(Cigarette)",
            "Memo_With_No_Blm", "Memo_With_No_Internet", "Call_Done_Under_1_Min", "Memo_9_11_Am", "Memo_11_01_Pm", "Memo_01_03_Pm", "Memo_03_05_Pm", "Sr_Inactive_More_Than_2_Hour", "Outside_Geo_Sales",
        )
        for (s in sheets.drop(5)) assertEquals(raw, cols(s), s) // Raw Data and the seven exception sheets share one header
        // The old report keeps its key and now has its own clear name.
        assertEquals("SR Productivity by Route", ReportHandlers.all.single { it.definition.report_key == "sr-efficiency" }.definition.title_en)
    }

    @Test
    fun theDailyTableEqualsTheStableViewRowByRow() = app {
        val cols = "business_date, route_id, user_id, first_call_at, min_call_s, max_call_s, avg_call_s, calls_under_1_min, inactive_over_2h, outside_geo_calls, successful_calls, " +
            "memo_1_sku_cigarette, memo_2_sku_cigarette, memo_no_blm, memo_no_internet, memo_9_11, memo_11_13, memo_13_15, memo_15_17"
        fun rows(from: String) = fresh.db.jdbi.withHandle<List<String>, Exception> { h -> h.createQuery("SELECT to_jsonb(x)::text FROM (SELECT $cols FROM $from) x ORDER BY 1").mapTo(String::class.java).list() }
        assertEquals(3, rows("dw.v_sr_efficiency_day").size)
        assertEquals(rows("dw.v_sr_efficiency_day"), rows("dw.agg_daily_sr_efficiency"))
        // Days filled by the older rules of V0428 become equal to the view with the refresh of this table alone (the loader's `efficiency` phase).
        val sql = generateSequence(java.io.File("").absoluteFile) { it.parentFile }.map { it.resolve("db/migrations/V0428__daily_sr_efficiency.sql") }.first { it.isFile }.readText().replace("\r\n", "\n")
        fresh.dataSource.connection.use { c ->
            c.createStatement().use { st ->
                st.execute("TRUNCATE dw.agg_daily_sr_efficiency")
                st.execute(sql.substring(sql.indexOf("DO \$do\$"), sql.indexOf("END \$do\$;") + "END \$do\$;".length))
            }
        }
        assertTrue(rows("dw.v_sr_efficiency_day") != rows("dw.agg_daily_sr_efficiency"))
        fresh.db.jdbi.useTransaction<Exception> { h ->
            val days = h.createQuery("SELECT DISTINCT business_date FROM dw.fact_visit").mapTo(java.time.LocalDate::class.java).list()
            val routes = h.createQuery("SELECT id FROM app.route").mapTo(Long::class.java).list()
            assertEquals(3, days.sumOf { RouteDayBulk.efficiency(h, it, routes) })
        }
        assertEquals(rows("dw.v_sr_efficiency_day"), rows("dw.agg_daily_sr_efficiency"))
    }

    @Test
    fun rawDataRowsAreOnePerRouteSrAndDayWithTheSpecFigures() = app {
        val r = run(10, Role.ANALYST, "sr-air-raw").result()
        assertEquals(3, r.rows().size)
        val a = r.rows().by("username", "sr001")
        assertEquals("2026-10-04", a.str("business_date")); assertEquals("W1", a.str("wing_code")); assertEquals("Div", a.str("division")); assertEquals("T1", a.str("territory_code"))
        assertEquals("Z1", a.str("zone_code")); assertEquals("Zone1", a.str("zone")); assertEquals("R1", a.str("route_code")); assertNull(a.str("house_code"))
        assertEquals("10:00 AM", a.str("first_call_time")); assertEquals("00:05:00", a.str("min_call_duration")); assertEquals("00:05:00", a.str("max_call_duration")); assertEquals("00:05:00", a.str("avg_call_duration"))
        assertEquals(2, a.num("successful_call").toInt()); assertEquals(1, a.num("memo_with_1_sku_cigarette").toInt()); assertEquals(1, a.num("memo_with_2_sku_cigarette").toInt())
        assertEquals(2, a.num("memo_with_no_blm").toInt()); assertEquals(0, a.num("memo_with_no_internet").toInt()); assertEquals(0, a.num("call_done_under_1_min").toInt())
        assertEquals(1, a.num("memo_9_11_am").toInt()); assertEquals(1, a.num("memo_11_01_pm").toInt()); assertEquals(0, a.num("memo_01_03_pm").toInt()); assertEquals(0, a.num("memo_03_05_pm").toInt())
        assertEquals("Yes", a.str("sr_inactive_more_than_2_hour")) // no memo from 1 to 5 PM: the previous portal's rule (V0433)
        assertEquals(1, a.num("outside_geo_sales").toInt())
        // The voided memo and the zero-line memo of sr001 are no successful call; the abandoned call is no completed call.
        val b = r.rows().by("username", "sr002")
        assertEquals(1, b.num("successful_call").toInt()); assertEquals(0, b.num("memo_with_no_blm").toInt()) // the bidi line makes it a BLM memo
        assertEquals(1, b.num("memo_with_1_sku_cigarette").toInt()); assertEquals(1, b.num("memo_9_11_am").toInt())
        val c = r.rows().by("username", "sr003")
        assertEquals("00:00:30", c.str("avg_call_duration")); assertEquals(1, c.num("call_done_under_1_min").toInt()); assertEquals(1, c.num("memo_with_no_internet").toInt()); assertEquals(1, c.num("memo_01_03_pm").toInt())
        assertEquals("Zone2", c.str("zone"))
    }

    @Test
    fun anAmoControlCallMemoIsNotAnSrRowNorCountedInAnySrFigure() = app {
        val raw = run(10, Role.ANALYST, "sr-air-raw").result().rows()
        assertTrue(raw.none { it.str("username") == "amo001" })
        assertEquals(2, raw.by("username", "sr001").num("successful_call").toInt()) // the AMO's memo on R1 is not sr001's
        val s = run(10, Role.ANALYST, "sr-air-summary").result().rows()
        assertEquals(3, s.single { it.str("head") == "Total SR" }.num("sr").toInt()); assertEquals(4, s.single { it.str("head") == "Total Successful Call" }.num("call_number").toInt())
        assertEquals(50.0, s.single { it.str("head") == "AIR %" }.num("pct"))
        assertEquals(setOf("sr001", "sr002", "sr003"), run(10, Role.ANALYST, "sr-air-top-sr").result().rows().map { it.str("username")!! }.toSet())
    }

    @Test
    fun theRoleIsTheOneOnTheBusinessDateForCallsAndMemosAlike() = app {
        // D-REPORTS-ASWAS-01: sr002 is promoted to AMO and amo001 demoted to SR AFTER the seeded day (the history trigger opens the new periods today).
        fresh.dataSource.connection.use { c ->
            c.createStatement().use {
                it.execute("UPDATE app.app_user SET role = 'AMO' WHERE username = 'sr002'")
                it.execute("UPDATE app.app_user SET role = 'SR' WHERE username = 'amo001'")
            }
        }
        val raw = run(10, Role.ANALYST, "sr-air-raw").result().rows()
        val b = raw.by("username", "sr002") // still an SR on 2026-10-04: its call AND its memo stay together
        assertEquals(1, b.num("successful_call").toInt()); assertEquals("10:30 AM", b.str("first_call_time"))
        assertTrue(raw.none { it.str("username") == "amo001" }) // an AMO on that day: neither its Control Call nor its memo is an SR figure
        val s = run(10, Role.ANALYST, "sr-air-summary").result().rows()
        assertEquals(3, s.single { it.str("head") == "Total SR" }.num("sr").toInt()); assertEquals(4, s.single { it.str("head") == "Total Successful Call" }.num("call_number").toInt())
    }

    @Test
    fun exceptionSheetsAreTheRawRowsThatMeetTheirCondition() = app {
        suspend fun users(k: String) = run(10, Role.ANALYST, k).result().rows().map { it.str("username")!! }.toSet()
        assertEquals(setOf("sr002", "sr003"), users("sr-air-first-call"))   // first call after 10:00 (sr001's is exactly 10:00:00: not late)
        assertEquals(setOf("sr001", "sr002", "sr003"), users("sr-air-memo-one-sku"))
        assertEquals(setOf("sr001"), users("sr-air-memo-two-sku"))
        assertEquals(setOf("sr001", "sr003"), users("sr-air-memo-no-blm"))
        assertEquals(setOf("sr003"), users("sr-air-memo-no-internet"))
        assertEquals(setOf("sr003"), users("sr-air-short-calls"))
        assertEquals(emptySet(), users("sr-air-outside-geo"))               // one force sale is not more than ten
    }

    @Test
    fun summaryHasTheFiveIndicatorsAirAndGrade() = app {
        val s = run(10, Role.ANALYST, "sr-air-summary").result().rows()
        fun row(head: String) = s.single { it.str("head") == head }
        assertEquals(3, row("Total SR").num("sr").toInt()); assertEquals(4, row("Total Successful Call").num("call_number").toInt())
        assertEquals(2, row("First Call After 10 AM").num("sr").toInt()); assertEquals(66.67, row("First Call After 10 AM").num("pct"))
        assertEquals(3, row("Memo With 1 SKU (Cigarette)").num("call_number").toInt()); assertEquals(75.0, row("Memo With 1 SKU (Cigarette)").num("pct"))
        assertEquals(3, row("Memo With No BLM").num("call_number").toInt()); assertEquals(75.0, row("Memo With No BLM").num("pct"))
        assertEquals(1, row("Avg Call < 3 Min").num("sr").toInt()); assertEquals(33.33, row("Avg Call < 3 Min").num("pct"))
        assertEquals(0, row("Outside Geo > 10 Calls").num("sr").toInt()); assertEquals(0.0, row("Outside Geo > 10 Calls").num("pct"))
        assertEquals(50.0, row("AIR %").num("pct")); assertEquals("C", row("AIR %").str("grade")) // above 40 %
        assertEquals(1, row("Memo With 2 SKU (Cigarette), not in AIR").num("call_number").toInt()); assertEquals(1, row("Memo With No Internet, not in AIR").num("call_number").toInt())
        assertEquals(1, row("Call Under 1 Min, not in AIR").num("call_number").toInt())
    }

    @Test
    fun rankingSheetsComputeAirPerUnitAndSortFromTheBestAirDown() = app {
        val sr = run(10, Role.ANALYST, "sr-air-top-sr").result().rows()
        assertEquals(listOf("sr001" to 30.0, "sr002" to 40.0, "sr003" to 80.0), sr.map { it.str("username")!! to it.num("air_pct") })
        assertNull(sr.first().str("sr_name"))                                                        // personal column: masked without the pii claim
        assertEquals("SR One", run(10, Role.ANALYST, "sr-air-top-sr", pii = true).result().rows().by("username", "sr001").str("sr_name"))
        assertEquals(listOf("sr003", "sr002", "sr001"), run(10, Role.ANALYST, "sr-air-top-sr", """{"period":{"date":"2026-10-04"},"output":{"format":"json","page_size":500,"sort":[{"col":"air_pct","dir":"desc"}]}}""").result().rows().map { it.str("username")!! })
        val z = run(10, Role.ANALYST, "sr-air-top-zone").result().rows()
        assertEquals(listOf("Zone1" to 36.67, "Zone2" to 80.0), z.map { it.str("zone")!! to it.num("air_pct") })
        assertEquals(50.0, run(10, Role.ANALYST, "sr-air-top-territory").result().rows().single().num("air_pct"))
        val d = run(10, Role.ANALYST, "sr-air-top-division").result().rows().single()
        assertEquals("Wing", d.str("wing")); assertEquals("Div", d.str("division")); assertEquals(50.0, d.num("air_pct"))
    }

    @Test
    fun scopeIsTheTokensReachNeverTheClientsAndPeopleReportsRefuseTheBrandLevel() = app {
        // TSO of zone 1: only its own SRs, and its AIR is computed over them alone.
        val own = run(11, Role.TSO, "sr-air-top-sr").result().rows()
        assertEquals(setOf("sr001", "sr002"), own.map { it.str("username")!! }.toSet())
        assertEquals(36.67, run(11, Role.TSO, "sr-air-top-zone").result().rows().single().num("air_pct"))
        val sum = run(11, Role.TSO, "sr-air-summary").result().rows()
        assertEquals(2, sum.single { it.str("head") == "Total SR" }.num("sr").toInt()); assertEquals(36.67, sum.single { it.str("head") == "AIR %" }.num("pct"))
        assertEquals(setOf("sr003"), run(14, Role.TSO, "sr-air-raw").result().rows().map { it.str("username")!! }.toSet())
        // A selector outside the reach is refused, not narrowed to nothing.
        assertEquals(HttpStatusCode.Forbidden, run(11, Role.TSO, "sr-air-raw", body(""","geo":{"zone":[$z2]}""")).status)
        // No brand dimension: the Brand User level, and the AMO and SR levels, have no such report.
        for (role in listOf(Role.BRAND, Role.AMO)) for (k in sheets) assertEquals(HttpStatusCode.Forbidden, run(10, role, k).status, "$role $k")
    }

    @Test
    fun aDayThatIsNotAWorkingDayIsInNoSheet() = app {
        fresh.dataSource.connection.use { c ->
            c.createStatement().use { it.execute("INSERT INTO app.calendar_holiday (date, scope_type, scope_id, kind, selling_day, name_en) VALUES (DATE '2026-10-04', 'global', 0, 'holiday', false, 'Test holiday')") }
        }
        assertEquals(0, run(10, Role.ANALYST, "sr-air-raw").result().rows().size)
        val s = run(10, Role.ANALYST, "sr-air-summary").result().rows()
        assertEquals(0, s.single { it.str("head") == "Total SR" }.num("sr").toInt()); assertEquals(0.0, s.single { it.str("head") == "AIR %" }.num("pct"))
        assertEquals(0, run(10, Role.ANALYST, "sr-air-top-zone").result().rows().size)
    }

    @Test
    fun theRawSheetExportsAsAWorkbook() = app {
        val res = run(10, Role.ANALYST, "sr-air-raw", body(format = "xlsx"))
        assertEquals(HttpStatusCode.OK, res.status)
        assertContentEquals(byteArrayOf('P'.code.toByte(), 'K'.code.toByte()), res.bodyAsBytes().copyOfRange(0, 2)) // an xlsx is a zip
    }
}
