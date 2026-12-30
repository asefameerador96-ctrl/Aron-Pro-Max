package com.aktcl.aron.backend.analytics

import com.aktcl.aron.contract.Role
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Lane reports-geo (D-GEOREP-01): the geo and call reports of docs/reports/01, 10 and 12 on synthetic data (the seeded day 2026-10-04, a Sunday, plus the calls below).
 *
 * Calls of the day (all on 2026-10-04; the first five come from seed_day.sql):
 *   O1 (R1)  03:00 zero call (Insufficient Cash), then 04:00 sold in range           -> final call is a sale
 *   O2 (R1)  05:00 force sale (out of range, sold), then 08:00 zero call out of range, OFFLINE (network none)
 *   O3 (R1)  06:00 abandoned (mocked fix), then 07:00 zero call in range (Stock Available), OFFLINE (cellular)
 *   O4 (R2)  04:30 sold in range, then 06:00 zero call in range (Absence of owner)
 *   O5 (R3, zone 2) 07:00 sold in range
 * Geo-fenced = completed, in range: O1 (twice, counts once), O3, O4 (twice), O5. R1 has 3 outlets and 2 covered; R2 1 of 1; R3 1 of 1.
 */
class GeoCallReportsTest : ReportFixture() {
    // D-REPORTS-PARITY-07: the default Geo Fencing Progression layout is now `both` (the old daily % beside the new one). This class keeps pinning the layout it was
    // written for, which is the setting value `new`; `both` and `vendor` are pinned by GeoProgressionLayoutTest.
    override val configOverrides: Map<String, kotlinx.serialization.json.JsonElement> = mapOf("cfg.report.geo_progression_layout" to kotlinx.serialization.json.JsonPrimitive("new"),
        "cfg.report.geo_count_rule" to kotlinx.serialization.json.JsonPrimitive("in_radius")) // the rule this class pins; the default is pinned by GeoCountRuleTest
    public override val extraSql = """
        INSERT INTO app.outlet_placement_history (outlet_id, route_id, cluster_id, valid_from) SELECT id, route_id, cluster_id, DATE '2026-01-01' FROM app.outlet;
        CREATE FUNCTION pg_temp.zero_call(p_uuid uuid, p_user text, p_route text, p_outlet text, p_seq int, p_opened timestamptz, p_verdict text, p_action text, p_outcome text,
                                          p_reason text, p_offline boolean, p_conn jsonb) RETURNS void LANGUAGE sql AS $$
          INSERT INTO app.visit (client_uuid, family_uuid, business_date, user_id, route_id, captured_at, captured_offline, config_version, visit_kind, outlet_id, opened_at,
                                 sequence_no, planned, fix_is_mock, verdict, radius_m_used, max_accuracy_m_used, location_basis, geo_action,
                                 close_client_uuid, outcome_code, ended_at, is_zero_sale, zero_sale_reason_code, call_connection)
          SELECT p_uuid, p_uuid, DATE '2026-10-04', u.id, r.id, p_opened, p_offline, 1, 'sr_call', o.id, p_opened, p_seq, true, false, p_verdict, 50, 100, 'master', p_action,
                 gen_random_uuid(), p_outcome, p_opened + interval '5 minutes', true, p_reason, p_conn
            FROM app.app_user u, app.route r, app.outlet o WHERE u.username = p_user AND r.code = p_route AND o.code = p_outlet
        $$;
        SELECT pg_temp.zero_call('00000000-0000-4000-8000-000000000008', 'sr001', 'R1', 'O1', 4, TIMESTAMPTZ '2026-10-04 03:00Z', 'in_range', 'sale_allowed', 'zero_sale_stock_ok', 'insufficient_cash', false, '{"net_type":"cellular","online":true}');
        SELECT pg_temp.zero_call('00000000-0000-4000-8000-000000000006', 'sr001', 'R1', 'O3', 5, TIMESTAMPTZ '2026-10-04 07:00Z', 'in_range', 'sale_allowed', 'zero_sale_stock_ok', 'stock_available', true, '{"net_type":"cellular","online":false}');
        SELECT pg_temp.zero_call('00000000-0000-4000-8000-000000000007', 'sr002', 'R2', 'O4', 2, TIMESTAMPTZ '2026-10-04 06:00Z', 'in_range', 'sale_allowed', 'owner_absent', 'absence_of_owner', false, '{"net_type":"wifi","online":true}');
        SELECT pg_temp.zero_call('00000000-0000-4000-8000-00000000000b', 'sr001', 'R1', 'O2', 6, TIMESTAMPTZ '2026-10-04 08:00Z', 'out_of_range', 'force_sale', 'closed', 'outlet_closed_during_visit', true, '{"net_type":"none","online":false}');
    """.trimIndent()

    private val progression = "geo-fencing-progression"
    private fun territoryBody() = body(""","location":"territory"""")
    private fun rangeBody(from: String, to: String, extra: String = "") = """{"period":{"from":"$from","to":"$to"},"output":{"format":"json","page_size":50}$extra}"""
    private val d = "d20261004"

    // ---------------- 01 Geo Fencing Progression ----------------

    @Test
    fun routeProgressionCountsHistoricalOutletsScheduledAndDistinctCoveredOutletsPerRoute() = app {
        val res = run(10, Role.ANALYST, progression).result()
        val rows = res.rows()
        assertEquals(setOf("R1", "R2", "R3"), rows.map { it.str("route_code")!! }.toSet())
        val r1 = rows.by("route_code", "R1")
        assertEquals(3.0, r1.num("${d}_total_outlets")); assertEquals(3.0, r1.num("${d}_scheduled_outlets"))
        assertEquals(2.0, r1.num("${d}_covered_outlets"), "O1 twice counts once, O3 in range; the force sale (O2) and the mocked abandoned call do not")
        assertEquals(66.67, r1.num("${d}_cover_pct"), 0.001)
        assertEquals(3.0, r1.num("tot_total_outlets")); assertEquals(2.0, r1.num("tot_covered")); assertEquals(66.67, r1.num("tot_cover_pct"), 0.001); assertEquals(2.0, r1.num("tot_any_time"))
        val r2 = rows.by("route_code", "R2")
        assertEquals(1.0, r2.num("${d}_covered_outlets")); assertEquals(100.0, r2.num("${d}_cover_pct"), 0.001)
        assertEquals("Wing", r1.str("wing")); assertEquals("W1", r1.str("wing_code")); assertEquals("T1", r1.str("territory_code")); assertEquals("Z1", r1.str("zone_code"))
        assertNull(r1.str("flag"))
        assertEquals(5L, res.total("tot_total_outlets")); assertEquals(4L, res.total("tot_covered"))
        // the identifying columns come first, in the spec's order, then the day block, then the Total block and the flag
        val keys = res["columns"]!!.jsonArray.map { it.jsonObject["key"]!!.jsonPrimitive.content }
        assertEquals(listOf("wing_code", "wing", "division_code", "division", "territory_code", "territory", "house_code", "house", "zone_code", "zone", "route_code", "route"), keys.take(12))
        assertEquals(listOf("${d}_total_outlets", "${d}_scheduled_outlets", "${d}_covered_outlets", "${d}_cover_pct"), keys.subList(12, 16))
        assertEquals(listOf("tot_total_outlets", "tot_covered", "tot_cover_pct", "tot_any_time", "flag"), keys.drop(16))
    }

    @Test
    fun territoryProgressionIsTheSumOfItsRoutesWithPercentagesRecomputed() = app {
        val rows = run(10, Role.ANALYST, progression, territoryBody()).result().rows()
        val t = rows.single()
        assertEquals("T1", t.str("territory_code"))
        assertEquals(5.0, t.num("${d}_total_outlets")); assertEquals(4.0, t.num("${d}_covered_outlets")); assertEquals(80.0, t.num("${d}_cover_pct"), 0.001, "4 / 5, not the average of 66.67, 100 and 100")
        assertEquals(5.0, t.num("tot_total_outlets")); assertEquals(4.0, t.num("tot_covered")); assertEquals(80.0, t.num("tot_cover_pct"), 0.001)
        assertFalse(t.containsKey("route_code") || t.containsKey("flag"), "the territory layout has no route columns")
        assertEquals(HttpStatusCode.BadRequest, run(10, Role.ANALYST, progression, body(""","location":"wing"""")).status)
    }

    @Test
    fun theDayBlocksSkipFridayAndAWideLayoutIsOneMonthAtMost() = app {
        val res = run(10, Role.ANALYST, progression, rangeBody("2026-10-01", "2026-10-07")).result()
        val keys = res["columns"]!!.jsonArray.map { it.jsonObject["key"]!!.jsonPrimitive.content }
        assertEquals(listOf("d20261001", "d20261003", "d20261004", "d20261005", "d20261006", "d20261007"), keys.filter { it.endsWith("_total_outlets") && it.startsWith("d") }.map { it.substringBefore("_") }, "2026-10-02 is a Friday: no block")
        assertFalse(keys.any { it.startsWith("d20261002") })
        // a month-end Total block for a period that crosses days with no call: the covered count is still a distinct count of the period
        val r1 = res.rows().by("route_code", "R1")
        assertEquals(3.0, r1.num("d20261001_total_outlets")); assertEquals(0.0, r1.num("d20261001_covered_outlets")); assertEquals(0.0, r1.num("d20261001_cover_pct"), 0.001)
        assertEquals(2.0, r1.num("tot_covered"))
        val long = run(10, Role.ANALYST, progression, rangeBody("2026-08-01", "2026-10-04"))
        assertEquals(HttpStatusCode.BadRequest, long.status); assertTrue(long.bodyAsText().contains("ERR_REPORT_INVALID_QUERY"))
    }

    @Test
    fun anOutletClosedDuringThePeriodIsInTheDayBlocksUntilItClosesAndNotInTheMonthEndTotal() = app {
        fresh.db.jdbi.useHandle<Exception> { h ->
            h.execute("UPDATE app.outlet_class_history SET valid_to = DATE '2026-10-04' WHERE status = 'active' AND outlet_id = (SELECT id FROM app.outlet WHERE code = 'O2')")
            h.execute("INSERT INTO app.outlet_class_history (outlet_id, zone_id, channel, outlet_kind, price_type, status, valid_from) SELECT id, zone_id, channel, outlet_kind, price_type, 'closed', DATE '2026-10-04' FROM app.outlet WHERE code = 'O2'")
        }
        val r1 = run(10, Role.ANALYST, progression, rangeBody("2026-10-03", "2026-10-04")).result().rows().by("route_code", "R1")
        assertEquals(3.0, r1.num("d20261003_total_outlets"), "O2 was still active on the 3rd: the count is as it was, not today's list")
        assertEquals(2.0, r1.num("d20261004_total_outlets")); assertEquals(2.0, r1.num("tot_total_outlets"), "the month-end total is the outlets active on the last day")
    }

    @Test
    fun theScheduleOfTheRouteDecidesTheScheduledOutletsAndAZeroScheduleReadsNoPercentage() = app {
        // R2 is planned on Mondays only (bit 2 of the mask: Sat 0, Sun 1, Mon 2): the 4th (a Sunday) is not a scheduled day.
        fresh.db.jdbi.useHandle<Exception> { h -> h.execute("INSERT INTO app.route_planned (route_id, visit_kind, visit_days_mask, valid_from) SELECT id, NULL, 4, DATE '2026-01-01' FROM app.route WHERE code = 'R2'") }
        val r2 = run(10, Role.ANALYST, progression).result().rows().by("route_code", "R2")
        assertEquals(1.0, r2.num("${d}_total_outlets")); assertEquals(0.0, r2.num("${d}_scheduled_outlets")); assertEquals(1.0, r2.num("${d}_covered_outlets"))
        assertNull(r2.str("${d}_cover_pct"), "no scheduled outlet: no percentage")
    }

    @Test
    fun theFlagNamesNeverGeoFencedAndManualRoutesAndNoOutletRoutes() = app {
        fresh.db.jdbi.useHandle<Exception> { h ->
            h.execute("UPDATE app.route SET route_class = 'manual' WHERE code = 'R2'")
            h.execute("INSERT INTO app.route (code, name, zone_id, kind, visit_kind, visit_days_mask) SELECT 'R9', 'Empty route', id, 'sr', 'daily', 127 FROM app.zone WHERE code = 'Z1'")
            h.execute("INSERT INTO app.route (code, name, zone_id, kind, visit_kind, visit_days_mask, route_class) SELECT 'RB', 'Dummy BR', id, 'sr', 'daily', 127, 'dummy_br' FROM app.zone WHERE code = 'Z1'")
            Aggregator.refreshDimensions(h)
        }
        val rows = run(10, Role.ANALYST, progression).result().rows()
        assertEquals("manual_route", rows.by("route_code", "R2").str("flag"))
        assertEquals("no_outlets", rows.by("route_code", "R9").str("flag"))
        assertEquals(0.0, rows.by("route_code", "R9").num("tot_total_outlets"))
        assertNull(rows.by("route_code", "R9").str("tot_cover_pct"), "a route with no outlets reads no percentage")
        assertFalse(rows.any { it.str("route_code") == "RB" }, "dummy routes never download and have no outlets of their own")
    }

    @Test
    fun scopeFollowsTheTokenForEveryPortalLevelAndBrandIsRefused() = app {
        assertEquals(setOf("R1", "R2"), run(11, Role.TSO, progression).result().rows().map { it.str("route_code")!! }.toSet())
        assertEquals(setOf("R3"), run(14, Role.TSO, progression).result().rows().map { it.str("route_code")!! }.toSet())
        assertEquals(HttpStatusCode.Forbidden, run(11, Role.TSO, progression, body(""","geo":{"zone":[$z2]}""")).status, "a selector outside the reach is 403")
        assertEquals(setOf("R3"), run(10, Role.ANALYST, progression, body(""","geo":{"zone":[$z2]}""")).result().rows().map { it.str("route_code")!! }.toSet())
        assertEquals(HttpStatusCode.Forbidden, run(10, Role.BRAND, progression).status, "outlet-level call facts cannot be cut by brand")
        assertEquals(HttpStatusCode.Forbidden, run(10, Role.SUPPORT, progression).status)
        assertEquals(HttpStatusCode.BadRequest, run(11, Role.TSO, progression, body(""","scope_ids":[1]""")).status, "the client sends no scope ids")
        for (key in listOf("by-outlet-geo-capture", "by-outlet-zero-memo-reasoning", "by-outlet-no-internet-memo")) assertEquals(HttpStatusCode.Forbidden, run(10, Role.BRAND, key).status, key)
    }

    // ---------------- 10 By Outlet Geo Capture ----------------

    @Test
    fun captureCountIsTheDistinctDaysInsideTheFenceAndIsBaseUpdateFollowsTheApprovedLocationHistory() = app {
        val rows = run(10, Role.ANALYST, "by-outlet-geo-capture").result().rows()
        assertEquals(setOf("O1", "O2", "O3", "O4", "O5"), rows.map { it.str("outlet_code")!! }.toSet(), "every outlet of the routes, bought or not")
        assertEquals(1.0, rows.by("outlet_code", "O1").num("capture_count"), "two in-range calls on one day count once")
        assertEquals(0.0, rows.by("outlet_code", "O2").num("capture_count"), "a force sale is outside the fence")
        assertEquals(1.0, rows.by("outlet_code", "O3").num("capture_count")); assertEquals(1.0, rows.by("outlet_code", "O4").num("capture_count"))
        assertTrue(rows.all { it.str("is_base_update") == "No" })
        assertEquals("R1", rows.by("outlet_code", "O1").str("route_code")); assertEquals("Z1", rows.by("outlet_code", "O1").str("zone_code")); assertEquals("T1", rows.by("outlet_code", "O1").str("territory_code"))
        assertEquals("active", rows.by("outlet_code", "O1").str("outlet_status"))
        // Link to report 01: outlets with Capture_Count > 0 are the covered outlets of the period.
        assertEquals(4, rows.count { it.num("capture_count") > 0 })
        assertEquals(4L, run(10, Role.ANALYST, "by-outlet-geo-capture").result().total("capture_count"))
    }

    @Test
    fun callsCountOnlyFromTheDateOfTheFirstApprovedBaseUpdateAndAMigratedLocationIsNotAnUpdate() = app {
        fresh.db.jdbi.useHandle<Exception> { h ->
            h.execute("INSERT INTO app.outlet_location_history (outlet_id, lat, lng, source, basis, valid_from) SELECT id, 23.7, 90.4, 'base_update', 'master', TIMESTAMPTZ '2026-10-05 00:00+06' FROM app.outlet WHERE code = 'O1'")
            h.execute("INSERT INTO app.outlet_location_history (outlet_id, lat, lng, source, basis, valid_from) SELECT id, 23.7, 90.4, 'migration', 'master', TIMESTAMPTZ '2026-01-01 00:00+06' FROM app.outlet WHERE code = 'O4'")
            h.execute("INSERT INTO app.outlet_location_history (outlet_id, lat, lng, source, basis, valid_from) SELECT id, 23.7, 90.4, 'capture', 'provisional', TIMESTAMPTZ '2026-10-01 00:00+06' FROM app.outlet WHERE code = 'O3'")
        }
        val rows = run(10, Role.ANALYST, "by-outlet-geo-capture").result().rows()
        val o1 = rows.by("outlet_code", "O1")
        assertEquals("Yes", o1.str("is_base_update")); assertEquals(0.0, o1.num("capture_count"), "the calls of the 4th are before the base was set on the 5th")
        assertEquals("No", rows.by("outlet_code", "O4").str("is_base_update")); assertEquals(1.0, rows.by("outlet_code", "O4").num("capture_count"), "a migrated location counts from the start of the period")
        assertEquals("No", rows.by("outlet_code", "O3").str("is_base_update"), "a provisional point is not an approved update")
    }

    @Test
    fun anOutletClosedInThePeriodIsListedWithItsStatusAndOneOutsideTheReachIsNot() = app {
        fresh.db.jdbi.useHandle<Exception> { h ->
            h.execute("UPDATE app.outlet_class_history SET valid_to = DATE '2026-10-04' WHERE status = 'active' AND outlet_id = (SELECT id FROM app.outlet WHERE code = 'O2')")
            h.execute("INSERT INTO app.outlet_class_history (outlet_id, zone_id, channel, outlet_kind, price_type, status, valid_from) SELECT id, zone_id, channel, outlet_kind, price_type, 'closed', DATE '2026-10-04' FROM app.outlet WHERE code = 'O2'")
            h.execute("UPDATE dw.dim_outlet SET status = 'closed' WHERE outlet_code = 'O2'")
        }
        // Period of the 3rd and 4th: O2 was active on the 3rd, so it is listed, with its (current) status.
        val rows = run(10, Role.ANALYST, "by-outlet-geo-capture", rangeBody("2026-10-03", "2026-10-04")).result().rows()
        assertEquals("closed", rows.by("outlet_code", "O2").str("outlet_status"))
        // Period of the 4th alone: O2 is already closed on the whole period, so it has no row.
        assertFalse(run(10, Role.ANALYST, "by-outlet-geo-capture").result().rows().any { it.str("outlet_code") == "O2" })
        assertEquals(setOf("O1", "O3", "O4"), run(11, Role.TSO, "by-outlet-geo-capture").result().rows().map { it.str("outlet_code")!! }.toSet())
        assertEquals(setOf("O5"), run(14, Role.TSO, "by-outlet-geo-capture").result().rows().map { it.str("outlet_code")!! }.toSet())
        assertEquals(HttpStatusCode.Forbidden, run(11, Role.TSO, "by-outlet-geo-capture", body(""","geo":{"zone":[$z2]}""")).status)
    }

    // ---------------- 12 SR Call Details ----------------

    @Test
    fun zeroMemoReasoningShowsTheFinalCallOfTheDayWhenItIsAZeroCallWithItsReason() = app {
        val res = run(10, Role.ANALYST, "by-outlet-zero-memo-reasoning").result()
        val rows = res.rows()
        assertEquals(setOf("O2", "O3", "O4"), rows.map { it.str("outlet_code")!! }.toSet(), "O1 sold after its zero call, O5 sold: neither shows; O4 sold and then ended a later call without a sale: its final call is a zero call")
        assertEquals("Outlet Closed during visit", rows.by("outlet_code", "O2").str("${d}_reason"))
        assertEquals("Stock Available", rows.by("outlet_code", "O3").str("${d}_reason"))
        assertEquals("Absence of owner", rows.by("outlet_code", "O4").str("${d}_reason"))
        assertTrue(rows.all { it.str("${d}_sales_status") == "new_sale" })
        assertEquals("sr001", rows.by("outlet_code", "O3").str("sr_id")); assertEquals("R1", rows.by("outlet_code", "O3").str("route_code")); assertEquals("T1", rows.by("outlet_code", "O3").str("territory_code"))
        val keys = res["columns"]!!.jsonArray.map { it.jsonObject["key"]!!.jsonPrimitive.content }
        assertEquals(listOf("wing", "division", "territory_code", "territory", "zone", "route_code", "route", "sr_id", "outlet_code", "outlet_name"), keys.take(10))
        assertFalse("owner_name" in keys, "the owner's name is a personal column")
        assertEquals(listOf("${d}_sales_status", "${d}_reason"), keys.drop(10))
        val pii = run(10, Role.ANALYST, "by-outlet-zero-memo-reasoning", pii = true).result()
        assertEquals("Owner", pii.rows().by("outlet_code", "O3").str("owner_name"))
    }

    @Test
    fun aDayWithNoZeroCallReadsDashesAndAFridayHasNoColumn() = app {
        val res = run(10, Role.ANALYST, "by-outlet-zero-memo-reasoning", rangeBody("2026-10-01", "2026-10-07")).result()
        val o3 = res.rows().by("outlet_code", "O3")
        assertEquals("--", o3.str("d20261003_sales_status")); assertEquals("--", o3.str("d20261003_reason")); assertEquals("Stock Available", o3.str("d20261004_reason"))
        assertFalse(res["columns"]!!.jsonArray.any { it.jsonObject["key"]!!.jsonPrimitive.content.startsWith("d20261002") })
        assertEquals(HttpStatusCode.BadRequest, run(10, Role.ANALYST, "by-outlet-zero-memo-reasoning", rangeBody("2026-08-01", "2026-10-04")).status)
    }

    @Test
    fun noInternetMemoListsTheOfflineCallsWithTheConnectionFactsAndNoSpeed() = app {
        val res = run(10, Role.ANALYST, "by-outlet-no-internet-memo").result()
        val rows = res.rows()
        assertEquals(setOf("O2", "O3"), rows.map { it.str("outlet_code")!! }.toSet(), "only outlets with a call created offline")
        val o3 = rows.by("outlet_code", "O3"); val o2 = rows.by("outlet_code", "O2")
        assertEquals("Yes", o3.str("${d}_data_connection"), "cellular: mobile data was on")
        assertEquals("No", o2.str("${d}_data_connection"), "no network at the close")
        assertEquals("Yes", o3.str("${d}_zero_sale")); assertEquals("Yes", o2.str("${d}_zero_sale"))
        assertEquals("new_sale", o3.str("${d}_sale_status"))
        assertEquals("0", o3.str("${d}_internet_speed"), "no internet, as the previous system prints it")
        val keys = res["columns"]!!.jsonArray.map { it.jsonObject["key"]!!.jsonPrimitive.content }
        assertEquals(listOf("${d}_sale_status", "${d}_internet_speed", "${d}_data_connection", "${d}_zero_sale"), keys.drop(10))
        // zone scope
        assertEquals(setOf("O2", "O3"), run(11, Role.TSO, "by-outlet-no-internet-memo").result().rows().map { it.str("outlet_code")!! }.toSet())
        assertEquals(emptyList(), run(14, Role.TSO, "by-outlet-no-internet-memo").result().rows())
    }

    // ---------------- export ----------------

    @Test
    fun theWideReportsExportToXlsxWithTheColumnsOfTheRun() = app {
        for (key in listOf(progression, "by-outlet-zero-memo-reasoning", "by-outlet-no-internet-memo", "by-outlet-geo-capture")) {
            val r = run(10, Role.ANALYST, key, body(format = "xlsx"))
            assertEquals(HttpStatusCode.OK, r.status, key)
            assertTrue(r.headers["Content-Disposition"]!!.contains("$key-2026-10-04_2026-10-04.xlsx"), key)
        }
        // a sort on a column that only exists in this run (a day block) is accepted; an unknown one is not
        fun sorted(col: String) = """{"period":{"date":"2026-10-04"},"output":{"format":"json","page_size":50,"sort":[{"col":"$col","dir":"desc"}]}}"""
        val byCovered = run(10, Role.ANALYST, progression, sorted("${d}_covered_outlets")).result().rows()
        assertEquals(1.0, byCovered.last().num("${d}_covered_outlets"), "descending by the covered outlets of the day: the routes with one come last")
        assertEquals(HttpStatusCode.BadRequest, run(10, Role.ANALYST, progression, sorted("d20261009_covered_outlets")).status)
    }
}
