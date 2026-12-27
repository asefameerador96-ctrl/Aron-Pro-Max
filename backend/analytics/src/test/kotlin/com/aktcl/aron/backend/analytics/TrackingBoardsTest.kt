package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.FreshDb
import com.aktcl.aron.backend.platform.Reach
import com.aktcl.aron.backend.platform.ReachNode
import com.aktcl.aron.backend.platform.RegistryDefaults
import com.aktcl.aron.contract.Role
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Lane national-tracking: the Daily Tracking route-by-brand grid and the Performance Leaderboard over the target_status.sql catalogue and targets.
 * October 2026 has 26 working days (Fridays 2, 9, 16, 23, 30 off), November 2026 has 26 (Fridays 6, 13, 20, 27). Every expectation is hand computed from
 * the integers: pace (thousandths) = (2 q 1000 w + W) div 2W per route, brand and month (per zone in the leaderboard), percentage in basis points =
 * round_half_up(10000 n / d), projection = (2 actual days_in_month + e) div 2e, calendar days, today not counted.
 * Added here on top of the catalogue: brand rows of dw.agg_daily_route_brand (sales and memo counts) and memo targets of app.route_brand_kpi_target.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TrackingBoardsTest {
    private lateinit var fresh: FreshDb
    private val clock = AronClock { Instant.parse("2026-10-25T06:00:00Z") }
    private val ids = mutableMapOf<String, Long>()
    private lateinit var boards: TrackingBoards
    private lateinit var national: NationalCaller
    private lateinit var tso: NationalCaller

    @BeforeAll
    fun setUp() {
        fresh = FreshDb.create()
        fresh.dataSource.connection.use { c -> c.createStatement().use { it.execute(javaClass.classLoader.getResourceAsStream("target_status.sql")!!.bufferedReader().readText()) } }
        fresh.db.jdbi.useHandle<Exception> { h ->
            Aggregator.refreshDimensions(h)
            for (t in listOf("zone", "territory", "route", "division", "wing")) h.createQuery("SELECT code, id FROM app.$t").map { rs, _ -> "$t:" + rs.getString(1) to rs.getLong(2) }.list().forEach { (k, v) -> ids[k] = v }
            h.execute(
                """
                INSERT INTO dw.agg_daily_route_brand (business_date, route_id, brand_id, memo_count, sold_qty_base)
                SELECT d.bd::date, r.id, b.id, d.memos, d.q FROM (VALUES
                  ('2026-10-24', 'R1', 'B-MAX', 2, 80), ('2026-10-25', 'R1', 'B-MAX', 1, 20), ('2026-10-25', 'R2', 'B-MAX', 1, 50), ('2026-10-25', 'R1', 'B-SUN', 1, 10),
                  ('2026-10-20', 'R1', 'B-MAX', 9, 999), ('2026-11-02', 'R1', 'B-MAX', 0, 3100), ('2026-11-02', 'R3', 'B-MAX', 0, 2700)) d(bd, rc, bc, memos, q)
                  JOIN app.route r ON r.code = d.rc JOIN app.product_node b ON b.level = 'brand' AND b.code = d.bc
                """,
            )
            // Planned routes: R1, R2 and R4 on 24 October, R3 only on the 25th; on the 26th R2 runs on an approved exception and is not a planned route.
            h.execute(
                """
                INSERT INTO dw.agg_daily_route (business_date, route_id, zone_id, planned, exception_approved)
                SELECT d.bd::date, r.id, r.zone_id, d.pl, d.ex FROM (VALUES
                  ('2026-10-24', 'R1', true, false), ('2026-10-24', 'R2', true, false), ('2026-10-24', 'R3', false, false), ('2026-10-24', 'R4', true, false), ('2026-10-25', 'R3', true, false),
                  ('2026-10-26', 'R1', true, false), ('2026-10-26', 'R2', true, true),
                  ('2026-11-02', 'R1', true, false), ('2026-11-02', 'R2', true, false), ('2026-11-02', 'R3', true, false), ('2026-11-02', 'R4', true, false)) d(bd, rc, pl, ex)
                  JOIN app.route r ON r.code = d.rc
                """,
            )
            h.execute(
                """
                INSERT INTO app.route_brand_kpi_target (route_id, brand_id, month, memo_target, batch_uuid)
                SELECT r.id, b.id, DATE '2026-10-01', d.q, '00000000-0000-4000-8000-0000000000b2' FROM (VALUES ('R1', 'B-MAX', 26), ('R2', 'B-MAX', 13)) d(rc, bc, q)
                  JOIN app.route r ON r.code = d.rc JOIN app.product_node b ON b.level = 'brand' AND b.code = d.bc
                """,
            )
        }
        boards = TrackingBoards(NationalDashboardService(fresh.db, clock, RegistryDefaults()))
        val day = LocalDate.parse("2026-10-25")
        national = NationalCaller(Reach(1, Role.NATIONAL, day, true, emptySet(), emptySet(), false, listOf(ReachNode("national", 0))))
        tso = NationalCaller(Reach(21, Role.TSO, day, false, setOf(ids.getValue("zone:Z1"), ids.getValue("zone:Z2")), emptySet(), false, listOf(ReachNode("territory", ids.getValue("territory:T1"), "T1", "Apsis"))))
    }

    @AfterAll
    fun tearDown() = fresh.close()

    private fun grid(from: String, to: String, caller: NationalCaller = national, filter: NationalDashboardFilter = NationalDashboardFilter()) = boards.grid(caller, TrackingGridRequest(from, to, filter))

    private fun TrackingGrid.cell(route: String, brand: String): List<Long> {
        val i = brands.indexOfFirst { it.name == brand }
        val r = rows.first { it.route_name == "Route $route" }
        return r.v.subList(i * 6, i * 6 + 6)
    }

    @Test
    fun theGridCarriesPaceTargetsAchievementsAndPercentagesPerRouteAndBrandInTheMasterOrder() {
        val g = grid("2026-10-24", "2026-10-25")
        assertEquals(listOf("Maxim", "Marise", "Black Diamond", "Sunmoon", "Abul", "Flame", "Dhaka Match"), g.brands.map { it.name }, "the product master's order: category, segment, brand sort")
        assertEquals(listOf("Route R1", "Route R2", "Route R3", "Route R4"), g.rows.map { it.route_name })
        assertEquals(listOf("Apsis", "Apsis", "Apsis", "Other"), g.rows.map { it.territory })
        assertEquals(7 * 6, g.rows.first().v.size)
        assertEquals(2, g.working_days, "Saturday 24 and Sunday 25 October are working days")
        assertEquals(26, g.month_working_days)
        // R1 Maxim: monthly 1600 (600 + 1000): pace milli (2 x 1600 x 1000 x 2 + 26) div 52 = 123,077 -> 123; sales 80 + 20 (the 20 October row is outside the window) -> 100 / 123.077 = 8125 bp.
        // Memo: monthly 26 -> pace milli 2,000 -> 2; 2 + 1 memos -> 15,000 bp.
        assertEquals(listOf(123L, 100L, 8125L, 2L, 3L, 15000L), g.cell("R1", "Maxim"))
        // R2 Maxim: monthly 10,400 -> 800,000 milli -> 800; 50 sold -> 625 bp. Memo monthly 13 -> 1,000 milli -> 1; 1 memo -> 10,000 bp.
        assertEquals(listOf(800L, 50L, 625L, 1L, 1L, 10000L), g.cell("R2", "Maxim"))
        // R1 Sunmoon: monthly 5000 -> 384,615 milli -> 385; 10 sold -> 260 bp; no memo target: 0, one memo, no percentage.
        assertEquals(listOf(385L, 10L, 260L, 0L, 1L, NO_PCT), g.cell("R1", "Sunmoon"))
        assertEquals(listOf(0L, 0L, NO_PCT, 0L, 0L, NO_PCT), g.cell("R3", "Maxim"), "a route with no October target and no sale: zeros and no percentage")
    }

    @Test
    fun theTotalRowSumsTheThousandthsBeforeItRoundsAndTheBandsCountTheRoutes() {
        val g = grid("2026-10-24", "2026-10-25")
        val total = g.total.subList(0, 6)
        // Maxim: 123,077 + 800,000 + 384,615 (R4) = 1,307,692 milli -> 1308 (the sum of the rounded cells is 1307); sales 150 -> 1147 bp; memo milli 3,000 -> 3, 4 memos -> 13,333 bp.
        assertEquals(listOf(1308L, 150L, 1147L, 3L, 4L, 13333L), total)
        assertEquals(7 * 6, g.total.size)
        assertEquals(4, g.routes)
        // Sales: every route is far below 80 % of its pace target over all brands. Memo: R1 (4 memos against 2) and R2 (1 against 1) reach 100 %; R3 and R4 have no target.
        assertEquals(TrackingBands(listOf(0, 0, 0, 4), listOf(0L, 0L, 0L, 10000L)), g.sales_bands)
        assertEquals(TrackingBands(listOf(2, 0, 0, 2), listOf(5000L, 0L, 0L, 5000L)), g.memo_bands)
    }

    @Test
    fun onlyTheRoutesPlannedInTheWindowAreListedAndCounted() {
        val one = grid("2026-10-24", "2026-10-24")
        assertEquals(listOf("Route R1", "Route R2", "Route R4"), one.rows.map { it.route_name }, "R3 is not planned on the 24th")
        assertEquals(3, one.routes); assertEquals(3, one.sales_bands.counts.sum()); assertEquals(3, one.memo_bands.counts.sum())
        assertEquals(4, grid("2026-10-24", "2026-10-25").routes, "a route planned on any day of the window counts once")
        assertEquals(listOf("Route R1"), grid("2026-10-26", "2026-10-26").rows.map { it.route_name }, "an approved exception is not a planned route")
        assertEquals(0, grid("2026-10-23", "2026-10-23").routes, "a day without planned routes")
    }

    @Test
    fun aFullMonthWindowGivesTheMonthlyTargetAndEveryBand() {
        val g = grid("2026-11-01", "2026-11-30")
        assertEquals(26, g.working_days)
        assertEquals(listOf(3100L, 3100L, 10000L, 0L, 0L, NO_PCT), g.cell("R1", "Maxim"), "100 % of the November target")
        assertEquals(listOf(3000L, 2700L, 9000L, 0L, 0L, NO_PCT), g.cell("R3", "Maxim"))
        assertEquals(TrackingBands(listOf(1, 1, 0, 2), listOf(2500L, 2500L, 0L, 5000L)), g.sales_bands, "A, B, and two routes without a target below 80")
        assertEquals(TrackingBands(listOf(0, 0, 0, 4), listOf(0L, 0L, 0L, 10000L)), g.memo_bands)
    }

    @Test
    fun theBandEdgesAreTheCapturesOneHundredNinetyAndEighty() {
        assertEquals(listOf(0, 1, 1, 2, 2, 3, 3, 3), listOf(10000L, 9999L, 9000L, 8999L, 8000L, 7999L, 0L, null).map { pctBand(it) })
        assertEquals("21.7%", boards.pctText(2174)); assertEquals("0.0%", boards.pctText(0)); assertEquals("100.0%", boards.pctText(10000)); assertEquals("-", boards.pctText(NO_PCT))
        assertEquals("81.3%", boards.pctText(8125), "half up on the tenth")
    }

    @Test
    fun theWorkbookHasTheThreeHeaderRowsAndTheTotalRow() {
        val bytes = boards.gridXlsx(grid("2026-10-24", "2026-10-25"))
        assertTrue(bytes.size > 100 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte(), "an xlsx (zip) file")
        val only = boards.grid(national, TrackingGridRequest("2026-10-24", "2026-10-25", brand_ids = listOf(brandId("B-SUN"))))
        assertEquals(listOf("Sunmoon"), only.brands.map { it.name }, "the brand selection narrows the columns")
        assertEquals(6, only.total.size)
    }

    private fun brandId(code: String): Long = fresh.db.jdbi.withHandle<Long, Exception> { h -> h.createQuery("SELECT id FROM app.product_node WHERE level = 'brand' AND code = :c").bind("c", code).mapTo(Long::class.java).one() }

    @Test
    fun anOutOfRangeOrBackwardsWindowIsRefused() {
        assertFailsWith<ApiProblem> { grid("2026-10-25", "2026-10-24") }
        assertFailsWith<ApiProblem> { grid("2026-01-01", "2026-12-31") }
        assertFailsWith<ApiProblem> { grid("not-a-date", "2026-10-24") }
    }

    private fun lb(level: String = "national", node: Long? = null, caller: NationalCaller = national, productLevel: String = "category", code: String? = null) =
        boards.performance(caller, LeaderboardRequest("2026-10-01", "2026-10-25", productLevel, code, level, node))

    @Test
    fun theNationalFiguresAreThePaceTargetTheActualAndTheOwnersProjection() {
        val v = lb()
        assertEquals("cigarette", v.product_code, "no code: the first pill of the level")
        assertEquals(listOf("Cigarette", "Bidi", "Lighter", "Match"), v.options.map { it.name })
        // 1..25 October: 21 working days of 26. Cigarette monthly 40,999 (Banani zone) + 5,000 (Agrabad zone) = 45,999; pace milli per zone 33,114,577 + 4,038,462.
        // Actual 1030 + 999 = 2029. Elapsed calendar days 24 (the 25th is today), 31 days in the month: (2 x 2029 x 31 + 24) div 48 = 2621.
        val n = v.node
        assertEquals("All Wings", n.name)
        assertEquals(listOf(45999L, 37153L, 2029L, 2621L), listOf(n.monthly_target, n.pace_target, n.actual, n.projection))
        assertEquals(546L, n.mtd_bp); assertEquals(441L, n.full_bp)
        assertEquals(24, v.elapsed_days); assertEquals(31, v.days_in_month); assertEquals(21, v.working_days); assertEquals(26, v.month_working_days)
        assertEquals(60, v.amber_from); assertEquals(80, v.blue_from, "the inferred cut-offs are the defaults")
        assertEquals(listOf("wing", "division", "territory"), v.levels.map { it.level })
        val div = v.levels.first { it.level == "division" }.items.associateBy { it.name }
        // Dhaka: 40,999 -> pace 33,115, actual 1030, 311 bp, projection 1330; Ctg: 5,000 -> 4,038, 999, 2474 bp, projection 1290. Shares of the 2029: 5076 and 4924 bp.
        assertEquals(listOf(40999L, 33115L, 1030L, 1330L, 311L, 5076L), div.getValue("Dhaka").let { listOf(it.monthly_target, it.pace_target, it.actual, it.projection, it.mtd_bp, it.share_bp) })
        assertEquals(listOf(5000L, 4038L, 999L, 1290L, 2474L, 4924L), div.getValue("Ctg").let { listOf(it.monthly_target, it.pace_target, it.actual, it.projection, it.mtd_bp, it.share_bp) })
        assertEquals("Wing", div.getValue("Ctg").parent); assertEquals("Wing", div.getValue("Ctg").wing); assertEquals("Ctg", div.getValue("Ctg").division); assertNull(div.getValue("Ctg").territory, "levels below the node show no name")
        val terr = v.levels.first { it.level == "territory" }.items.associateBy { it.name }
        assertEquals("Ctg", terr.getValue("Other").parent); assertEquals("Other", terr.getValue("Other").territory); assertEquals("Ctg", terr.getValue("Other").division)
    }

    @Test
    fun aNodeGivesItsOwnFiguresAndTheLevelsBelowAndTheProductPillsFollowTheLevel() {
        val dhaka = ids.getValue("division:D1")
        val v = lb("division", dhaka)
        assertEquals("Dhaka", v.node.name); assertEquals(1030L, v.node.actual); assertEquals(33115L, v.node.pace_target)
        assertEquals(listOf("territory", "zone"), v.levels.map { it.level })
        assertEquals(listOf("Banani - Test", "Gulshan - Test"), v.levels.first { it.level == "zone" }.items.map { it.name }, "the territory's zones, in the structure order")
        val zone = v.levels.first { it.level == "zone" }.items
        assertEquals(1030L, zone.first().actual); assertEquals(0L, zone.last().actual); assertNull(zone.last().mtd_bp, "no target: no percentage"); assertNull(zone.last().full_bp)
        val bidi = lb(code = "bidi")
        assertEquals(listOf(11000L, 50L), listOf(bidi.node.monthly_target, bidi.node.actual), "the bidi target of the catalogue (R1 11,000) and its 50 sold")
        val brandView = lb(productLevel = "brand")
        assertTrue(brandView.options.map { it.name }.containsAll(listOf("Maxim", "Abul")), "the brand pills are the brands of the catalogue")
        val maxim = lb(productLevel = "brand", code = "B-MAX")
        assertEquals("B-MAX", maxim.product_code)
        // Maxim brand: sales rows of the aggregate table by SKU: MR20 200 + 150 + R4 999, MB20 330, MDB20 20 = 1699.
        assertEquals(1699L, maxim.node.actual)
    }

    @Test
    fun aScopedCallerSeesOnlyItsReachAndCannotNameAnotherNode() {
        val v = lb(caller = tso)
        assertEquals(1030L, v.node.actual, "the TSO's national view is its own territory")
        assertEquals(listOf("Dhaka"), v.levels.first { it.level == "division" }.items.map { it.name })
        assertFailsWith<ApiProblem> { lb("division", ids.getValue("division:D2"), tso) }
        assertFailsWith<ApiProblem> { lb("wing", 999_999L, national) }
        assertFailsWith<ApiProblem> { lb("division", null, national) }
        val g = grid("2026-10-24", "2026-10-25", tso, NationalDashboardFilter(wing_ids = listOf(ids.getValue("wing:W1"))))
        assertEquals(listOf("Route R1", "Route R2", "Route R3"), g.rows.map { it.route_name }, "the client cannot widen the reach: no Agrabad route")
    }

    @Test
    fun theByProductTableHasAColumnPerCategoryAndTheTabCounterIsSelectedOverTotal() {
        val all = boards.byProduct(national, LbByProductRequest("2026-10-01", "2026-10-25", "division"))
        assertEquals(listOf("cigarette", "bidi", "lighter", "match"), all.categories)
        assertEquals(2, all.total); assertEquals(0, all.selected)
        val dhaka = all.items.first { it.name == "Dhaka" }
        assertEquals(listOf(1030L, 33115L, 311L), dhaka.cells[0].let { listOf(it.actual, it.pace_target, it.mtd_bp) })
        assertEquals(50L, dhaka.cells[1].actual, "bidi sold 50")
        val one = boards.byProduct(national, LbByProductRequest("2026-10-01", "2026-10-25", "territory", NationalDashboardFilter(territory_ids = listOf(ids.getValue("territory:T2")))))
        assertEquals(listOf("Other"), one.items.map { it.name })
        assertEquals(2, one.total); assertEquals(1, one.selected)
        assertEquals(999L, one.items.single().cells[0].actual)
        assertEquals(1, boards.byProduct(tso, LbByProductRequest("2026-10-01", "2026-10-25", "territory")).total, "the counter total is the caller's reach")
        assertFailsWith<ApiProblem> { boards.byProduct(national, LbByProductRequest("2026-10-01", "2026-10-25", "zone")) }
    }

    @Test
    fun theNewReadsAreAdmittedAsReadsAndTheModuleGrantsFollowTheirPaths() {
        val a = AdmissionControl()
        for (p in listOf("/v1/dashboards/tracking/route-brand-grid", "/v1/dashboards/tracking/route-brand-grid/xlsx", "/v1/leaderboard/performance", "/v1/leaderboard/by-product"))
            assertEquals(LoadClass.READ, a.classify("POST", p), p)
    }

    /** The scope case of the route registry (scope-cases.txt): POST /v1/dashboards/tracking/route-brand-grid, POST /v1/dashboards/tracking/route-brand-grid/xlsx, POST /v1/leaderboard/performance and POST /v1/leaderboard/by-product answer within the caller's reach. */
    @Test
    fun scopeCasePostDashboardsTrackingRouteBrandGridAndLeaderboardAreCutToTheReach() {
        // The routes this case stands for (the registry names the path in the body of the case).
        val paths = listOf("/v1/dashboards/tracking/route-brand-grid", "/v1/dashboards/tracking/route-brand-grid/xlsx", "/v1/leaderboard/performance", "/v1/leaderboard/by-product")
        assertEquals(4, paths.size)
        assertNotNull(grid("2026-10-24", "2026-10-25", tso).rows.firstOrNull())
        assertTrue(grid("2026-10-24", "2026-10-25", tso).rows.none { it.route_name == "Route R4" })
        assertEquals(1030L, lb(caller = tso).node.actual)
        assertEquals(1, boards.byProduct(tso, LbByProductRequest("2026-10-01", "2026-10-25", "division")).items.size)
    }
}
