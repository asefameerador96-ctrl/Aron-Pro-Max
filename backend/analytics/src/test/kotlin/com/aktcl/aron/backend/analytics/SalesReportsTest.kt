package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.Reach
import com.aktcl.aron.contract.Role
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The sales reports of docs/reports/02, 03, 07 and 11 (D-REPORTS-SALES-01) on synthetic data: seed_day.sql (2026-10-04) plus
 *   R4  web only: SKU1 issue 100, return 20, 4 memos (sold 80); SKU2 issue 30, return 5, 2 memos (sold 25)             (route in zone 1, never planned)
 *   R1  web SKU1 issue 50, return 10, 3 memos (sold 40) replaces the app SKU1 (30, 2 memos); SKU2 stays app (10, 1 memo)
 *   memo a2 (R1, O2: SKU1 10 + SKU2 10) captured offline; a new outlet O6 on R2 with a completed zero-sale call, captured offline.
 * Hand-computed control totals of 2026-10-04 (route: target outlets, successful calls | SKU1 std/memos, SKU2 std/memos | category std/memos):
 *   R1: 3, 2 (3 with the Web Entry calls in report 07) | 40/3, 10/1 | 50/3     R2: 1, 1 | 0/0, 5/1 | 5/1     R3 (zone 2): 1, 1 | 30/1, 0/0 | 30/1     R4: web only | 80/4, 25/2 | 105/4
 * Cigarette sticks on device memos: R1 online 20 (a1) and offline 20 (a2), R2 online 5, R3 online 30. Completed SR calls: R1 2, R2 2 (one offline), R3 1.
 */
class SalesReportsTest : ReportFixture() {
    override val extraSql = """
INSERT INTO app.route (code, name, zone_id, kind, visit_kind, visit_days_mask) SELECT 'R4', 'Route4', id, 'sr', 'daily', 127 FROM app.zone WHERE code = 'Z1';
INSERT INTO app.sku_price (sku_id, price_type, amount_mtk, per_base_qty, valid_from)
  SELECT id, 'outlet', CASE code WHEN 'SKU1' THEN 800 ELSE 1000 END, 1, DATE '2026-10-01' FROM app.sku WHERE code IN ('SKU1', 'SKU2');
INSERT INTO app.web_entry_route_day (client_uuid, route_id, business_date, successful_calls, target_outlets, entered_by)
  SELECT e.u::uuid, r.id, DATE '2026-10-04', 3, 6, usr.id FROM (VALUES ('00000000-0000-4000-8000-00000000f001', 'R4'), ('00000000-0000-4000-8000-00000000f002', 'R1')) e(u, rc)
    JOIN app.route r ON r.code = e.rc, app.app_user usr WHERE usr.username = 'sr001';
INSERT INTO app.web_entry_line (entry_client_uuid, route_id, business_date, sku_id, issue_qty_base, return_qty_base, memo_count)
  SELECT l.u::uuid, r.id, DATE '2026-10-04', s.id, l.i, l.r, l.m
    FROM (VALUES ('00000000-0000-4000-8000-00000000f001', 'R4', 'SKU1', 100, 20, 4), ('00000000-0000-4000-8000-00000000f001', 'R4', 'SKU2', 30, 5, 2),
                 ('00000000-0000-4000-8000-00000000f002', 'R1', 'SKU1', 50, 10, 3)) l(u, rc, sc, i, r, m)
    JOIN app.route r ON r.code = l.rc JOIN app.sku s ON s.code = l.sc;
ALTER TABLE app.memo DISABLE TRIGGER USER;
UPDATE app.memo SET captured_offline = true WHERE client_uuid = '00000000-0000-4000-8000-0000000000a2';
ALTER TABLE app.memo ENABLE TRIGGER USER;
INSERT INTO app.outlet (code, name, owner_name, zone_id, route_id, cluster_id, channel)
  SELECT 'O6', 'Outlet 6', 'Owner', r.zone_id, r.id, (SELECT id FROM app.cluster WHERE zone_id = r.zone_id), 'GT' FROM app.route r WHERE r.code = 'R2';
INSERT INTO app.visit (client_uuid, family_uuid, business_date, user_id, route_id, captured_at, config_version, visit_kind, outlet_id, opened_at, sequence_no, planned, fix_is_mock,
                       verdict, radius_m_used, max_accuracy_m_used, location_basis, geo_action, close_client_uuid, outcome_code, ended_at, captured_offline)
  SELECT '00000000-0000-4000-8000-000000000006', '00000000-0000-4000-8000-000000000006', DATE '2026-10-04', u.id, r.id, TIMESTAMPTZ '2026-10-04 08:00Z', 1, 'sr_call', o.id,
         TIMESTAMPTZ '2026-10-04 08:00Z', 2, true, false, 'in_range', 50, 100, 'master', 'sale_allowed', gen_random_uuid(), 'zero_sale_stock_ok', TIMESTAMPTZ '2026-10-04 08:05Z', true
    FROM app.app_user u, app.route r, app.outlet o WHERE u.username = 'sr002' AND r.code = 'R2' AND o.code = 'O6';
    """.trimIndent()

    private fun q(extra: String = "", from: String = "2026-10-04", to: String = from, format: String = "json") =
        """{"period":{"from":"$from","to":"$to"},"output":{"format":"$format","page_size":500}$extra}"""

    private fun one(sql: String): Long = fresh.db.jdbi.withHandle<Long, Exception> { it.createQuery(sql).mapTo(Long::class.java).one() }
    private fun sku(code: String) = one("SELECT id FROM app.sku WHERE code = '$code'")
    private fun node(code: String) = one("SELECT id FROM app.product_node WHERE code = '$code'")

    /** D-OWNER-FOLLOW-APSIS-01 row 34: the sale is attributed to the channel the outlet had on the memo date, totals unchanged. */
    @Test
    fun byOutletProductAttributesTheSaleToTheChannelOfTheMemoDate() = app {
        val s1 = sku("SKU1")
        // O2 moves to MT on 2026-10-05: the master and the dimension say MT today, the memo of 2026-10-04 was made while it was GT
        fresh.db.jdbi.useHandle<Exception> { h ->
            h.execute("UPDATE app.outlet_class_history SET valid_to = DATE '2026-10-05' WHERE status = 'active' AND valid_to IS NULL AND outlet_id = (SELECT id FROM app.outlet WHERE code = 'O2')")
            h.execute("INSERT INTO app.outlet_class_history (outlet_id, zone_id, channel, outlet_kind, price_type, status, valid_from) SELECT id, zone_id, 'MT', outlet_kind, price_type, 'active', DATE '2026-10-05' FROM app.outlet WHERE code = 'O2'")
            h.execute("UPDATE app.outlet SET channel = 'MT' WHERE code = 'O2'")
            h.execute("UPDATE dw.dim_outlet SET channel = 'MT' WHERE outlet_code = 'O2'")
        }
        val rows = run(10, Role.ANALYST, "by-outlet-product", q()).result().rows()
        val o2 = rows.filter { it.str("outlet_code") == "O2" }
        assertEquals(1, o2.size, "all of O2's sales are on one day: one placement, one row")
        assertEquals("GT", o2.single().str("channel"), "the channel on the memo date (GT), not today's (MT)")
        assertEquals(10, o2.single().num("p${s1}_std").toLong(), "totals unchanged")
        assertEquals(listOf("O1", "O2", "O3", "O4", "O5", "O6"), rows.map { it.str("outlet_code")!! }.sorted(), "no outlet gains or loses a row")
        assertEquals("GT", rows.single { it.str("outlet_code") == "O1" }.str("channel"))
    }

    private fun keys(r: JsonObject) = r["columns"]!!.jsonArray.map { it.jsonObject["key"]!!.jsonPrimitive.content }
    private fun List<JsonObject>.byRoute(code: String) = single { it.str("route_code") == code }
    private fun near(expected: Double, actual: Double) = assertTrue(kotlin.math.abs(expected - actual) < 1e-9, "expected $expected but was $actual")

    // ------------------------------------------------------------------------------------------------------------------------------------------ 02

    @Test
    fun stdMemoByRoutePerSkuWithWebEntryAndCategoryTotals() = app {
        val s1 = sku("SKU1"); val s2 = sku("SKU2"); val cat = node("CAT")
        val r = run(10, Role.ANALYST, "std-memo-by-route", q()).result()
        val rows = r.rows()
        assertEquals(listOf("R1", "R2", "R3", "R4"), rows.map { it.str("route_code")!! }.sorted())
        fun cell(route: String, col: String) = rows.byRoute(route).num(col).toLong()
        // column order: the identity columns of the spec, then std and memo per product, then the category totals
        val k = keys(r)
        assertEquals(listOf("wing_code", "wing", "division_code", "division", "territory_code", "territory", "house_code", "house", "zone_code", "zone", "route_code", "route", "username"), k.take(13))
        assertEquals(listOf("p${s1}_std", "p${s1}_memo", "p${s2}_std", "p${s2}_memo", "c${cat}_std", "c${cat}_memo"), k.drop(13))
        assertFalse("sr_name" in k, "the SR's name is personal data: masked without the pii claim")
        assertEquals(40, cell("R1", "p${s1}_std")); assertEquals(3, cell("R1", "p${s1}_memo"))   // the web figure replaced the app figure per SKU
        assertEquals(10, cell("R1", "p${s2}_std")); assertEquals(1, cell("R1", "p${s2}_memo"))   // a SKU the entry does not list keeps its app figure
        assertEquals(50, cell("R1", "c${cat}_std")); assertEquals(3, cell("R1", "c${cat}_memo"))  // category memos: greater of the app memos (1) and the web memos (3), never the sum
        assertEquals(0, cell("R2", "p${s1}_std")); assertEquals(5, cell("R2", "p${s2}_std")); assertEquals(1, cell("R2", "p${s2}_memo")); assertEquals(1, cell("R2", "c${cat}_memo"))
        assertEquals(30, cell("R3", "p${s1}_std")); assertEquals(1, cell("R3", "c${cat}_memo"))
        assertEquals(80, cell("R4", "p${s1}_std")); assertEquals(4, cell("R4", "p${s1}_memo")); assertEquals(25, cell("R4", "p${s2}_std")); assertEquals(2, cell("R4", "p${s2}_memo"))
        assertEquals(105, cell("R4", "c${cat}_std")); assertEquals(4, cell("R4", "c${cat}_memo"))
        assertEquals("sr001", rows.byRoute("R1").str("username"))
        assertEquals(40 + 0 + 30 + 80, r.total("p${s1}_std"))
        // the category memo is a distinct count: not the sum of its products' memos (R1: 3 + 1)
        assertTrue(cell("R1", "c${cat}_memo") < cell("R1", "p${s1}_memo") + cell("R1", "p${s2}_memo"))
        // personal columns arrive only with the pii claim
        val withPii = run(10, Role.ANALYST, "std-memo-by-route", q(), pii = true).result()
        assertEquals("SR One", withPii.rows().byRoute("R1").str("sr_name"))
    }

    @Test
    fun stdMemoByRouteLocationAndProductLevelsAndTheReach() = app {
        val s1 = sku("SKU1"); val s2 = sku("SKU2"); val b1 = node("B1"); val b2 = node("B2"); val cat = node("CAT")
        // zone level: the memos of the routes add up (a memo belongs to one route); the zone row carries its codes, no route or SR columns
        val zone = run(10, Role.ANALYST, "std-memo-by-route", q(""","location":"zone"""")).result()
        assertFalse("route_code" in keys(zone)); assertFalse("username" in keys(zone))
        val z1 = zone.rows().single { it.str("zone_code") == "Z1" }
        assertEquals(120, z1.num("p${s1}_std").toLong()); assertEquals(7, z1.num("p${s1}_memo").toLong())
        assertEquals(40, z1.num("p${s2}_std").toLong()); assertEquals(4, z1.num("p${s2}_memo").toLong())
        assertEquals(160, z1.num("c${cat}_std").toLong()); assertEquals(8, z1.num("c${cat}_memo").toLong())
        assertEquals(30, zone.rows().single { it.str("zone_code") == "Z2" }.num("p${s1}_std").toLong())
        // brand level: one column pair per brand, memos distinct per brand
        val brand = run(10, Role.ANALYST, "std-memo-by-route", q(""","product_type":"brand"""")).result()
        assertEquals(listOf("p${b1}_std", "p${b1}_memo", "p${b2}_std", "p${b2}_memo", "c${cat}_std", "c${cat}_memo"), keys(brand).drop(13))
        assertEquals(40, brand.rows().byRoute("R1").num("p${b1}_std").toLong()); assertEquals(3, brand.rows().byRoute("R1").num("p${b1}_memo").toLong())
        assertEquals(10, brand.rows().byRoute("R1").num("p${b2}_std").toLong()); assertEquals(1, brand.rows().byRoute("R1").num("p${b2}_memo").toLong())
        // category level and a product selection
        val category = run(10, Role.ANALYST, "std-memo-by-route", q(""","product_type":"category"""")).result()
        assertEquals(50, category.rows().byRoute("R1").num("p${cat}_std").toLong()); assertEquals(3, category.rows().byRoute("R1").num("p${cat}_memo").toLong())
        val picked = run(10, Role.ANALYST, "std-memo-by-route", q(""","product_type":"sku","products":[$s2]""")).result()
        assertEquals(listOf("p${s2}_std", "p${s2}_memo"), keys(picked).drop(13).take(2)); assertFalse("p${s1}_std" in keys(picked))
        // server-side scope: the TSO of zone 1 never sees R3, the TSO of zone 2 sees R3 only; a foreign zone selector is refused
        assertEquals(listOf("R1", "R2", "R4"), run(11, Role.TSO, "std-memo-by-route", q()).result().rows().map { it.str("route_code")!! }.sorted())
        assertEquals(listOf("R3"), run(14, Role.TSO, "std-memo-by-route", q()).result().rows().map { it.str("route_code")!! })
        assertEquals(HttpStatusCode.Forbidden, run(11, Role.TSO, "std-memo-by-route", q(""","geo":{"zone":[$z2]}""")).status)
    }

    @Test
    fun stdMemoByRouteByDayListsEveryRouteAndDayWithZerosAndRefusesBadQueries() = app {
        val s1 = sku("SKU1")
        val r = run(10, Role.ANALYST, "std-memo-by-route", q(""","date_grouping":"day"""", from = "2026-10-03", to = "2026-10-05")).result()
        val rows = r.rows()
        assertEquals(12, rows.size, "4 routes x 3 calendar days, the days with no sale included")
        assertEquals("business_date", keys(r)[13], "the Date column follows the SR columns")
        fun day(route: String, d: String) = rows.single { it.str("route_code") == route && it.str("business_date") == d }
        assertEquals(40, day("R1", "2026-10-04").num("p${s1}_std").toLong())
        assertEquals(0, day("R1", "2026-10-03").num("p${s1}_std").toLong()); assertEquals(0, day("R1", "2026-10-05").num("p${s1}_std").toLong())
        assertEquals("sr001", day("R1", "2026-10-04").str("username")); assertEquals(null, day("R1", "2026-10-03").str("username"))
        assertEquals(9, run(11, Role.TSO, "std-memo-by-route", q(""","date_grouping":"day"""", from = "2026-10-03", to = "2026-10-05")).result().rows().size)
        assertEquals(HttpStatusCode.BadRequest, run(10, Role.ANALYST, "std-memo-by-route", q(""","location":"outlet"""")).status)
        assertEquals(HttpStatusCode.BadRequest, run(10, Role.ANALYST, "std-memo-by-route", q(from = "2026-10-05", to = "2026-10-03")).status)
    }

    /** D-PORTAL-PARITY-06: week, month and year are rows of their own (they came back as one total before), the house is a level, and the report type drops a column of each pair. */
    @Test
    fun stdMemoByRouteGroupsByWeekMonthAndYearByHouseAndByReportType() = app {
        val s1 = sku("SKU1")
        suspend fun periods(g: String) = run(10, Role.ANALYST, "std-memo-by-route", q(""","date_grouping":"$g"""", from = "2026-10-03", to = "2026-10-05")).result().rows().filter { it.str("route_code") == "R1" }
        assertEquals(setOf("2026"), periods("year").map { it.str("business_date") }.toSet())
        assertEquals(setOf("2026-10"), periods("month").map { it.str("business_date") }.toSet())
        assertTrue(periods("week").all { it.str("business_date")!!.matches(Regex("""\d{4}-\d{2}-\d{2}""")) })
        for (g in listOf("week", "month", "year")) assertEquals(40, periods(g).sumOf { it.num("p${s1}_std").toLong() }, "$g adds up to the total")
        val house = run(10, Role.ANALYST, "std-memo-by-route", q(""","location":"house","std_memo_type":"std"""")).result()
        assertTrue("house" in keys(house) && "zone" !in keys(house) && "p${s1}_std" in keys(house) && keys(house).none { it.endsWith("_memo") })
        assertTrue(keys(run(10, Role.ANALYST, "std-memo-by-route", q(""","std_memo_type":"memo"""")).result()).none { it.endsWith("_std") })
        assertEquals(HttpStatusCode.BadRequest, run(10, Role.ANALYST, "std-memo-by-route", q(""","std_memo_type":"x"""")).status)
        assertEquals(HttpStatusCode.BadRequest, run(10, Role.ANALYST, "route-memo", q(""","date_grouping":"year"""")).status)
    }

    @Test
    fun theSalesReportsRefuseABrandUser() = app {
        fresh.db.jdbi.useHandle<Exception> { it.execute("INSERT INTO app.app_user (id, username, full_name, role, must_change_password) OVERRIDING SYSTEM VALUE VALUES (16, 'user16', 'User 16', 'BRAND', false)") }
        reaches[16] = Reach(16, Role.BRAND, day, true, emptySet(), emptySet(), false, emptyList())
        for (key in listOf("std-memo-by-route", "by-outlet-product", "cpr-bsr-by-route", "route-std-live", "online-offline-sales", "online-offline-calls")) {
            val r = run(16, Role.BRAND, key, q())
            assertEquals(HttpStatusCode.Forbidden, r.status, key)
            assertTrue(r.bodyAsText().contains("ERR_FORBIDDEN"), key)
        }
    }

    // ------------------------------------------------------------------------------------------------------------------------------ route-std-live

    @Test
    fun routeStdLiveHasOneRowPerRouteWithTheSoldQuantityOfEachProductAndTheCategoryTotal() = app {
        val s1 = sku("SKU1"); val s2 = sku("SKU2")
        val r = run(10, Role.ANALYST, "route-std-live", q()).result()
        val cat = keys(r).last()
        assertEquals(listOf("wing", "division", "territory", "zone", "route", "p${s1}_std", "p${s2}_std", cat), keys(r))
        assertTrue(cat.startsWith("c") && cat.endsWith("_std"))
        val rows = r.rows().associateBy { it.str("route") }
        assertEquals(4, rows.size)
        fun figures(route: String) = listOf("p${s1}_std", "p${s2}_std", cat).map { rows.getValue(route).num(it).toLong() }
        assertEquals(listOf(40L, 10L, 50L), figures("Route1")); assertEquals(listOf(0L, 5L, 5L), figures("Route2"))
        assertEquals(listOf(30L, 0L, 30L), figures("Route3")); assertEquals(listOf(80L, 25L, 105L), figures("Route4"))
        // the category level: one product column and its total, the same figure
        val c = run(10, Role.ANALYST, "route-std-live", q(""","product_type":"category"""")).result()
        assertEquals(7, keys(c).size)
        for (x in c.rows()) assertEquals(x.num(keys(c)[5]).toLong(), x.num(keys(c)[6]).toLong())
        // scope: a TSO reads his own routes, and a zone outside is refused
        assertEquals(listOf("Route1", "Route2", "Route4"), run(11, Role.TSO, "route-std-live", q()).result().rows().map { it.str("route")!! }.sorted())
        assertEquals(HttpStatusCode.Forbidden, run(11, Role.TSO, "route-std-live", q(""","geo":{"zone":[${one("SELECT id FROM app.zone WHERE code = 'Z2'")}]}""")).status)
    }

    @Test
    fun activeStatusNarrowsTheProductColumnsAndLeavesTheFiguresAlone() = app {
        val s1 = sku("SKU1"); val s2 = sku("SKU2")
        fresh.db.jdbi.useHandle<Exception> { it.execute("UPDATE app.sku SET status = 'inactive' WHERE code = 'SKU2'") }
        for (key in listOf("route-std-live", "std-memo-by-route", "cpr-bsr-by-route")) {
            val active = keys(run(10, Role.ANALYST, key, q(""","active_status":"active"""")).result())
            assertTrue(active.any { it.startsWith("p${s1}_") }, key); assertFalse(active.any { it.startsWith("p${s2}_") }, key)
            val inactive = keys(run(10, Role.ANALYST, key, q(""","active_status":"inactive"""")).result())
            assertTrue(inactive.any { it.startsWith("p${s2}_") }, key); assertFalse(inactive.any { it.startsWith("p${s1}_") }, key)
        }
        val r1 = run(10, Role.ANALYST, "route-std-live", q(""","active_status":"active"""")).result().rows().single { it.str("route") == "Route1" }
        assertEquals(40, r1.num("p${s1}_std").toLong())
    }

    // ------------------------------------------------------------------------------------------------------------------------------------------ 07

    @Test
    fun cprAndBsrAreDividedByTargetOutletsAndLeaveOutUnplannedAndManualRoutes() = app {
        val s1 = sku("SKU1"); val s2 = sku("SKU2")
        val r = run(10, Role.ANALYST, "cpr-bsr-by-route", q()).result()
        val rows = r.rows()
        assertEquals(listOf("R1", "R2", "R3"), rows.map { it.str("route_code")!! }.sorted(), "R4 (web only, never planned) is not a target route")
        assertEquals(listOf("wing", "division", "territory_code", "territory", "zone", "route_code", "route", "target_outlets", "successful_calls", "cpr"), keys(r).take(10))
        assertEquals(listOf("p${s1}_memo", "p${s1}_bsr", "p${s2}_memo", "p${s2}_bsr"), keys(r).drop(10))
        val r1 = rows.byRoute("R1")
        assertEquals(3, r1.num("target_outlets").toLong()); assertEquals(3, r1.num("successful_calls").toLong()); near(1.0, r1.num("cpr"))   // 2 app calls, 3 on the live Web Entry: the greater counts
        assertEquals(3, r1.num("p${s1}_memo").toLong()); near(1.0, r1.num("p${s1}_bsr"))
        assertEquals(1, r1.num("p${s2}_memo").toLong()); near(0.333333, r1.num("p${s2}_bsr"))   // 1 memo / 3 Target Outlets (the older bsr_pct divides by the route's memos)
        near(1.0, rows.byRoute("R2").num("cpr")); near(1.0, rows.byRoute("R2").num("p${s2}_bsr")); near(0.0, rows.byRoute("R2").num("p${s1}_bsr"))
        // a higher level sums the counts and divides: zone 1 = R1 + R2 (target 4, calls 3 + 1, SKU2 memos 2)
        val zone = run(10, Role.ANALYST, "cpr-bsr-by-route", q(""","location":"zone"""")).result()
        val z1 = zone.rows().single { it.str("zone") == "Zone1" }
        assertEquals(4, z1.num("target_outlets").toLong()); assertEquals(4, z1.num("successful_calls").toLong()); near(1.0, z1.num("cpr"))
        assertEquals(2, z1.num("p${s2}_memo").toLong()); near(0.5, z1.num("p${s2}_bsr")); near(0.75, z1.num("p${s1}_bsr"))
        // scope
        assertEquals(listOf("R1", "R2"), run(11, Role.TSO, "cpr-bsr-by-route", q()).result().rows().map { it.str("route_code")!! }.sorted())
        assertEquals(listOf("R3"), run(14, Role.TSO, "cpr-bsr-by-route", q()).result().rows().map { it.str("route_code")!! })
        // a manual route (no internet, keyed on the web) is left out
        fresh.db.jdbi.useHandle<Exception> { h ->
            h.execute("UPDATE app.route SET route_class = 'manual' WHERE code = 'R2'")
            h.execute("DO $$ DECLARE t text; BEGIN FOR t IN SELECT history_table FROM app.master_history_map LOOP EXECUTE format('DELETE FROM app.%I', t); END LOOP; END $$")
            Aggregator.refreshDimensions(h)
        }
        assertEquals(listOf("R1", "R3"), run(10, Role.ANALYST, "cpr-bsr-by-route", q()).result().rows().map { it.str("route_code")!! }.sorted())
    }

    // ------------------------------------------------------------------------------------------------------------------------------------------ 11

    @Test
    fun onlineOfflineSalesSplitsCigaretteSticksByTheDeviceFlag() = app {
        val r = run(10, Role.ANALYST, "online-offline-sales", q()).result()
        assertEquals(
            listOf("wing", "division", "territory", "territory_code", "house", "zone", "zone_code", "route", "route_code", "username", "total_std", "offline_std", "online_std", "offline_std_percentage", "online_std_percentage"),
            keys(r),
        )
        val rows = r.rows()
        val r1 = rows.byRoute("R1")
        assertEquals(40, r1.num("total_std").toLong()); assertEquals(20, r1.num("offline_std").toLong()); assertEquals(20, r1.num("online_std").toLong())
        near(0.5, r1.num("offline_std_percentage")); near(0.5, r1.num("online_std_percentage"))
        assertEquals(5, rows.byRoute("R2").num("total_std").toLong()); assertEquals(0, rows.byRoute("R2").num("offline_std").toLong()); near(0.0, rows.byRoute("R2").num("offline_std_percentage"))
        assertEquals(0, rows.byRoute("R4").num("total_std").toLong(), "a Web Entry has no device, so no flag: not in this report")
        for (row in rows) assertEquals(row.num("total_std").toLong(), row.num("offline_std").toLong() + row.num("online_std").toLong(), "Total = Offline + Online")
        // the territory sheet: the routes add up and the percentages are recalculated from the sums (not averaged)
        val t = run(10, Role.ANALYST, "online-offline-sales", q(""","location":"territory"""")).result()
        val t1 = t.rows().single()
        assertEquals(75, t1.num("total_std").toLong()); assertEquals(20, t1.num("offline_std").toLong()); near(0.266667, t1.num("offline_std_percentage")); near(0.733333, t1.num("online_std_percentage"))
        // scope: the TSO of zone 2 reads R3's 30 sticks only
        assertEquals(30, run(14, Role.TSO, "online-offline-sales", q()).result().rows().single { it.str("route_code") == "R3" }.num("total_std").toLong())
        assertEquals(HttpStatusCode.BadRequest, run(10, Role.ANALYST, "online-offline-sales", q(""","location":"zone"""")).status)
    }

    @Test
    fun onlineOfflineCallsCountEveryCompletedCallIncludingZeroSaleOnes() = app {
        val r = run(10, Role.ANALYST, "online-offline-calls", q()).result()
        assertEquals(listOf("total_call", "offline_call", "online_call", "offline_call_percentage", "online_call_percentage"), keys(r).takeLast(5))
        val rows = r.rows()
        // R1: two sold calls, the abandoned one is not a completed call; R2: one sold and one zero-sale call made offline
        assertEquals(2, rows.byRoute("R1").num("total_call").toLong()); assertEquals(0, rows.byRoute("R1").num("offline_call").toLong())
        val r2 = rows.byRoute("R2")
        assertEquals(2, r2.num("total_call").toLong()); assertEquals(1, r2.num("offline_call").toLong()); assertEquals(1, r2.num("online_call").toLong()); near(0.5, r2.num("offline_call_percentage"))
        // more calls than Successful Call of the CPR report: the difference is the zero-sale call
        val cpr = run(10, Role.ANALYST, "cpr-bsr-by-route", q()).result().rows().byRoute("R2")
        assertEquals(2, r2.num("total_call").toLong()); assertEquals(1, cpr.num("successful_calls").toLong())
        val t = run(10, Role.ANALYST, "online-offline-calls", q(""","location":"territory"""")).result().rows().single()
        assertEquals(5, t.num("total_call").toLong()); assertEquals(1, t.num("offline_call").toLong()); near(0.2, t.num("offline_call_percentage"))
        assertEquals(listOf("R3"), run(14, Role.TSO, "online-offline-calls", q()).result().rows().map { it.str("route_code")!! })
    }

    // ------------------------------------------------------------------------------------------------------------------------------------------ 03

    /** D-PORTAL-PARITY-15: a row per channel or sub channel; the quantities add up to the row of `total` at every product level, and the Web Entry (no outlet) is not classified. */
    @Test
    fun stdMemoByRouteSplitsByChannelAndSubChannelAndAddsUpToTheTotal() = app {
        val s1 = sku("SKU1"); val s2 = sku("SKU2")
        fresh.db.jdbi.useHandle<Exception> { h ->
            h.execute("INSERT INTO app.sub_channel (channel, code, name) VALUES ('GT', 'SR-TEST', 'Test Sub Channel')")
            h.execute("UPDATE dw.dim_outlet SET sub_channel_id = (SELECT id FROM app.sub_channel WHERE code = 'SR-TEST') WHERE outlet_code = 'O2'")
        }
        for (level in listOf("sku", "brand", "category")) for (place in listOf("route", "wing")) {
            val more = ""","product_type":"$level","location":"$place""""
            val total = run(10, Role.ANALYST, "std-memo-by-route", q(more)).result()
            for (by in listOf("channel", "sub_channel")) {
                val split = run(10, Role.ANALYST, "std-memo-by-route", q("""$more,"classification":"$by"""")).result()
                assertTrue("classification" in keys(split) && "classification" !in keys(total))
                for (k in keys(total).filter { it.endsWith("_std") }) assertEquals(total.rows().sumOf { it.num(k).toLong() }, split.rows().sumOf { it.num(k).toLong() }, "$k by $by, $level per $place")
            }
        }
        val r1 = run(10, Role.ANALYST, "std-memo-by-route", q(""","classification":"sub_channel"""")).result().rows().filter { it.str("route_code") == "R1" }.associateBy { it.str("classification")!! }
        assertEquals(setOf("Not classified", "Test Sub Channel"), r1.keys)
        assertEquals(40, r1.getValue("Not classified").num("p${s1}_std").toLong()); assertEquals(0, r1.getValue("Not classified").num("p${s2}_std").toLong())
        assertEquals(10, r1.getValue("Test Sub Channel").num("p${s2}_std").toLong()); assertEquals(1, r1.getValue("Test Sub Channel").num("p${s2}_memo").toLong())
        assertEquals(HttpStatusCode.BadRequest, run(10, Role.ANALYST, "std-memo-by-route", q(""","classification":"x"""")).status)
        assertEquals(HttpStatusCode.BadRequest, run(10, Role.ANALYST, "route-memo", q(""","classification":"channel"""")).status)
        assertEquals(listOf("R3"), run(14, Role.TSO, "std-memo-by-route", q(""","classification":"channel"""")).result().rows().map { it.str("route_code")!! }.distinct())
    }

    /**
     * D-PORTAL-PARITY-12, by hand. O1 gets one memo and one visit on 2026-09-06 made from those of 2026-10-04: net and quantity x 0.9, opened two hours earlier.
     * Three-month averages: net 0.3 of October's (+233.33 %, a spike), SKU1 18 / 3 = 6 against 20 (a spike, all of its products), one memo a buying day in both, time off by 2 h.
     * Score 2 (sales) + 2 (SKU) + 2 (overstock) + 1 (time) = 7. The other five outlets have no earlier months: listed, score 0.
     */
    @Test
    fun gigoFlagsAnOutletAgainstItsThreeMonthsBeforeAndNeverOneWithoutHistory() = app {
        fun copy(table: String, change: Map<String, String>, where: String) = fresh.db.jdbi.useHandle<Exception> { h ->
            val cols = h.createQuery("SELECT column_name FROM information_schema.columns WHERE table_schema = 'dw' AND table_name = :t AND is_generated = 'NEVER' ORDER BY ordinal_position").bind("t", table).mapTo(String::class.java).list()
            assertEquals(1, h.execute("INSERT INTO dw.$table (${cols.joinToString()}) SELECT ${cols.joinToString { change[it] ?: it }} FROM dw.$table WHERE $where"), table)
        }
        val o1 = one("SELECT id FROM app.outlet WHERE code = 'O1'")
        val old = "'00000000-0000-4000-8000-0000000000e1'::uuid"
        val day = "business_date" to "DATE '2026-09-06'"
        // The memo first: its trigger drops lines it does not find in app.memo_line.
        copy("fact_memo", mapOf(day, "memo_client_uuid" to old, "memo_no" to "memo_no || '-9'", "net_mtk" to "net_mtk * 9 / 10"), "outlet_id = $o1 AND business_date = DATE '2026-10-04'")
        copy("fact_memo_line", mapOf(day, "line_client_uuid" to "gen_random_uuid()", "memo_client_uuid" to old, "qty_base" to "qty_base * 9 / 10"), "outlet_id = $o1 AND business_date = DATE '2026-10-04' AND line_kind = 'sale'")
        copy("fact_visit", mapOf(day, "visit_client_uuid" to "gen_random_uuid()", "opened_at" to "opened_at - interval '28 days 2 hours'"), "outlet_id = $o1 AND business_date = DATE '2026-10-04' AND visit_kind = 'sr_call'")

        val month = q(from = "2026-10-01", to = "2026-10-31")
        val rows = run(10, Role.ANALYST, "gigo-outlets", month, pii = true).result().rows()
        assertEquals(listOf("O1", "O2", "O3", "O4", "O5", "O6"), rows.map { it.str("outlet_code")!! }.sorted())
        val r = rows.single { it.str("outlet_code") == "O1" }
        assertEquals(233.33, r.num("sales_delta_pct").toDouble()); assertEquals("Yes", r.str("sku_spike")); assertEquals(100.0, r.num("sku_spike_pct").toDouble())
        assertEquals(0.0, r.num("memo_delta_pct").toDouble()); assertEquals("02:00:00", r.str("time_deviation")); assertEquals(0, r.num("sequence_days").toLong())
        assertEquals(7, r.num("score").toLong()); assertEquals("2026-10-31", r.str("business_date"))
        for (x in rows.filter { it.str("outlet_code") != "O1" }) { assertEquals(0, x.num("score").toLong(), x.str("outlet_code")); assertEquals("No", x.str("sku_spike")) }

        val sum = run(10, Role.ANALYST, "gigo-summary", month).result().rows()
        assertEquals(6, sum.sumOf { it.num("outlets").toLong() }); assertEquals(1, sum.count { it.str("sales_spike") != "0.00%" }); assertTrue(sum.all { it.str("rating") == "A" })
        // the SR's name only with the claim; the caller's reach; one calendar month
        assertTrue(run(10, Role.ANALYST, "gigo-outlets", month).result().rows().all { it.str("sr_name") == null })
        assertEquals(listOf("O5"), run(14, Role.TSO, "gigo-outlets", month).result().rows().map { it.str("outlet_code")!! })
        assertEquals(HttpStatusCode.BadRequest, run(10, Role.ANALYST, "gigo-outlets", q()).status)
        assertEquals(HttpStatusCode.BadRequest, run(10, Role.ANALYST, "gigo-outlets", q(from = "2026-10-01", to = "2026-11-01")).status)
    }

    /** D-PORTAL-PARITY-11: Report Type and Sub Channel of By Outlet; By Outlet By Day with a Product Type has one STD column per day. */
    @Test
    fun byOutletTakesReportTypeAndSubChannelAndByDayHasAColumnPerDay() = app {
        val s1 = sku("SKU1"); val b1 = node("B1"); val b2 = node("B2")
        assertEquals(listOf("p${b1}_std", "p${b2}_std"), keys(run(10, Role.ANALYST, "by-outlet-product", q(""","product_type":"brand","std_memo_type":"std"""")).result()).drop(24))
        assertEquals(listOf("p${s1}_memo"), keys(run(10, Role.ANALYST, "by-outlet-product", q(""","products":[$s1],"std_memo_type":"memo"""")).result()).drop(24))
        assertEquals(0, run(10, Role.ANALYST, "by-outlet-product", q(""","sub_channels":[999999]""")).result().rows().size)

        fun days(extra: String) = """{"period":{"from":"2026-10-04","to":"2026-10-05"},"output":{"format":"json","page_size":500}$extra}"""
        val one = run(10, Role.ANALYST, "by-outlet-by-day", days(""","product_type":"brand","products":[$b1]""")).result()
        assertEquals(listOf("p${b1}_d20261004", "p${b1}_d20261005"), keys(one).drop(24))
        assertEquals(listOf("4th october", "5th october"), one["columns"]!!.jsonArray.drop(24).map { it.jsonObject["label_en"]!!.jsonPrimitive.content })
        val o1 = one.rows().single { it.str("outlet_code") == "O1" }
        assertEquals(20, o1.num("p${b1}_d20261004").toLong()); assertEquals(0, o1.num("p${b1}_d20261005").toLong())
        assertEquals(6, one.rows().size, "every outlet, also one that bought nothing")
        assertEquals(4, keys(run(10, Role.ANALYST, "by-outlet-by-day", days(""","product_type":"brand"""")).result()).drop(24).size, "two brands, two days")
        assertEquals(listOf("O5"), run(14, Role.TSO, "by-outlet-by-day", days(""","product_type":"brand"""")).result().rows().map { it.str("outlet_code")!! })
        assertEquals("business_date", keys(run(10, Role.ANALYST, "by-outlet-by-day", days("")).result()).first(), "without a Product Type the earlier layout stays")

        // the by-day layout with the SR's name and phone is logged as a personal-data export; without the claim, or in the earlier layout, it is not
        fun file(extra: String) = days(extra).replace("\"json\"", "\"xlsx\"")
        assertEquals(HttpStatusCode.OK, run(10, Role.ANALYST, "by-outlet-by-day", file(""","product_type":"brand""""), pii = true).status)
        assertEquals(HttpStatusCode.OK, run(10, Role.ANALYST, "by-outlet-by-day", file(""","product_type":"brand"""")).status)
        assertEquals(HttpStatusCode.OK, run(10, Role.ANALYST, "by-outlet-by-day", file(""), pii = true).status)
        val logged = fresh.db.jdbi.withHandle<List<Boolean>, Exception> { h ->
            h.createQuery("SELECT pii_included FROM app.report_export WHERE report_key = 'by-outlet-by-day' AND format = 'xlsx'").mapTo(Boolean::class.javaObjectType).list()
        }
        assertEquals(listOf(false, false, true), logged.sorted())
    }

    @Test
    fun byOutletProductListsEveryOutletWithStdAndMemoPerProduct() = app {
        val s1 = sku("SKU1"); val s2 = sku("SKU2")
        val r = run(10, Role.ANALYST, "by-outlet-product", q()).result()
        val k = keys(r)
        assertEquals("wing_code", k.first())
        assertEquals(listOf("visit_frequency", "visit_day", "sales_rep_id", "status", "latitude", "longitude"), k.slice(12..17), "Sales_Rep_Name and Phone_No are masked without the pii claim")
        assertEquals(listOf("outlet_code", "outlet_name", "cluster", "cluster_type", "sub_channel", "channel"), k.slice(18..23))
        assertEquals(listOf("p${s1}_std", "p${s1}_memo", "p${s2}_std", "p${s2}_memo"), k.drop(24))
        assertFalse("phone_no" in k); assertFalse("sales_rep_name" in k)
        val rows = r.rows()
        assertEquals(listOf("O1", "O2", "O3", "O4", "O5", "O6"), rows.map { it.str("outlet_code")!! }.sorted(), "every outlet of the master, zero rows included")
        fun o(code: String) = rows.single { it.str("outlet_code") == code }
        assertEquals(20, o("O1").num("p${s1}_std").toLong()); assertEquals(1, o("O1").num("p${s1}_memo").toLong())
        assertEquals(10, o("O2").num("p${s1}_std").toLong()); assertEquals(10, o("O2").num("p${s2}_std").toLong()); assertEquals(1, o("O2").num("p${s2}_memo").toLong())
        assertEquals(0, o("O3").num("p${s1}_std").toLong()); assertEquals(0, o("O3").num("p${s2}_memo").toLong())   // its memo was voided
        assertEquals(5, o("O4").num("p${s2}_std").toLong()); assertEquals(30, o("O5").num("p${s1}_std").toLong())
        assertEquals(6, o("O2").num("visit_frequency").toLong()); assertTrue(o("O2").str("visit_day")!!.startsWith("Sat, Sun"))
        assertEquals("sr001", o("O2").str("sales_rep_id")); assertEquals("active", o("O2").str("status")); assertEquals("GT", o("O2").str("channel"))
        // the criteria apply to the outlet totals and list only the buying outlets: STD in thousands, memos as entered
        val big = run(10, Role.ANALYST, "by-outlet-product", q(""","std_criteria":{"op":">","value":0.025}""")).result().rows()
        assertEquals(listOf("O5"), big.map { it.str("outlet_code")!! })
        val buying = run(10, Role.ANALYST, "by-outlet-product", q(""","memo_criteria":{"op":">=","value":1}""")).result().rows()
        assertEquals(listOf("O1", "O2", "O4", "O5"), buying.map { it.str("outlet_code")!! }.sorted())
        assertEquals(listOf("O2"), run(10, Role.ANALYST, "by-outlet-product", q(""","outlet_code":"O2"""")).result().rows().map { it.str("outlet_code")!! })
        assertEquals(0, run(10, Role.ANALYST, "by-outlet-product", q(""","active_status":"inactive"""")).result().rows().size)
        // brand level: a memo with two SKUs of one brand counts once; personal columns with the pii claim
        val b2 = node("B2")
        val brandResp = run(10, Role.ANALYST, "by-outlet-product", q(""","product_type":"brand""""))
        assertEquals(HttpStatusCode.OK, brandResp.status, brandResp.bodyAsText())
        val brand = brandResp.result().rows().single { it.str("outlet_code") == "O2" }
        assertEquals(10, brand.num("p${b2}_std").toLong()); assertEquals(1, brand.num("p${b2}_memo").toLong())
        val piiResp = run(10, Role.ANALYST, "by-outlet-product", q(), pii = true)
        assertEquals(HttpStatusCode.OK, piiResp.status, piiResp.bodyAsText())
        assertEquals("SR One", piiResp.result().rows().single { it.str("outlet_code") == "O2" }.str("sales_rep_name"))
        // scope: zone 1 outlets for the TSO of zone 1, O5 only for the TSO of zone 2
        assertEquals(listOf("O1", "O2", "O3", "O4", "O6"), run(11, Role.TSO, "by-outlet-product", q()).result().rows().map { it.str("outlet_code")!! }.sorted())
        assertEquals(listOf("O5"), run(14, Role.TSO, "by-outlet-product", q()).result().rows().map { it.str("outlet_code")!! })
    }

    // ---- dss-by-route (WEB-S-23, D-WEBPORTAL-15) ----

    @Test
    fun dssByRouteHasOneRowPerRouteAClassRowPerChannelAndATotalRow() = app {
        val s1 = sku("SKU1"); val s2 = sku("SKU2")
        val r = run(10, Role.ANALYST, "dss-by-route", q()).result()
        val rows = r.rows()
        assertEquals(listOf("section", "route_code", "route", "username", "target_outlets", "memos", "p${s1}_std", "p${s2}_std"), keys(r).filter { it != "sr_name" })
        val routes = rows.filter { it.str("section") == "Route" }
        assertEquals(listOf("R1", "R2", "R3", "R4"), routes.map { it.str("route_code")!! }.sorted())
        assertEquals(40, routes.byRoute("R1").num("p${s1}_std").toLong()); assertEquals(10, routes.byRoute("R1").num("p${s2}_std").toLong())   // as std-memo-by-route: the Web Entry is inside
        assertEquals(80, routes.byRoute("R4").num("p${s1}_std").toLong()); assertEquals(25, routes.byRoute("R4").num("p${s2}_std").toLong())
        assertEquals("sr001", routes.byRoute("R1").str("username"))
        // the Total row is last and sums the route rows; the class rows sit between
        assertEquals(listOf("Route", "Outlet class", "Total"), rows.map { it.str("section")!! }.distinct())
        val total = rows.last(); assertEquals("Total", total.str("section"))
        assertEquals(40 + 0 + 30 + 80, total.num("p${s1}_std").toLong()); assertEquals(10 + 5 + 0 + 25, total.num("p${s2}_std").toLong())
        assertEquals(routes.sumOf { it.num("memos").toLong() }, total.num("memos").toLong()); assertEquals(routes.sumOf { it.num("target_outlets").toLong() }, total.num("target_outlets").toLong())
        // the class rows are app sales of the outlet's channel only: a Web Entry has no outlet, so they stay below the Total
        val classes = rows.filter { it.str("section") == "Outlet class" }
        assertTrue(classes.isNotEmpty() && classes.all { it.str("route")!!.startsWith("Total ") })
        assertTrue(classes.sumOf { it.num("p${s1}_std").toLong() } <= 40 + 30, "class rows never carry the Web Entry quantity")
        // Scope: zone 2's TSO sees its own route and total only; a BRAND user is refused like the other sales reports.
        val z2 = run(14, Role.TSO, "dss-by-route", q()).result().rows()
        assertEquals(listOf("R3"), z2.filter { it.str("section") == "Route" }.map { it.str("route_code")!! })
        assertEquals(30, z2.last().num("p${s1}_std").toLong())
        assertEquals(HttpStatusCode.Forbidden, run(10, Role.BRAND, "dss-by-route", q()).status)
        assertEquals(HttpStatusCode.OK, run(10, Role.ANALYST, "dss-by-route", q(format = "xlsx")).status, "a small Excel export is answered at once")
    }
}

/** An export above the synchronous limit runs as a job over the run's own (wide) columns and streams every row. */
class SalesReportsJobTest : ReportFixture() {
    override val configOverrides = mapOf("cfg.ops.report_sync_max_rows" to JsonPrimitive(1))

    @Test
    fun aWideXlsxExportRunsAsAJobWithTheRunsOwnColumns() = app {
        val r = run(10, Role.ANALYST, "std-memo-by-route", """{"period":{"date":"2026-10-04"},"output":{"format":"xlsx","page_size":500}}""")
        assertEquals(HttpStatusCode.Accepted, r.status)
        val id = r.result()["export_id"]!!.jsonPrimitive.content
        exports.runUntilIdle()
        val job = client.get("/v1/report-exports/$id") { bearerAuth(TestTokens.web(10, Role.ANALYST)) }.result()
        assertEquals("done", job["status"]!!.jsonPrimitive.content, job.toString())
        assertEquals(3, job["row_count"]!!.jsonPrimitive.content.toInt())
        assertTrue(storedExports.values.any { it.size > 100 })
    }
}
