package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.FreshDb
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import java.sql.Connection
import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * V0218, D-WEBENTRY-READ-01 (owner D-OWNER-GAPS-01 item 4): rows of `app.web_entry_*` reach the route, SKU, brand, segment, variant and zone aggregates (and so every
 * dashboard and report that reads them) through ONE shared view pair, `dw.v_route_day_sku_sales` / `dw.v_route_day_sales`, with the overlap rule behind
 * `cfg.web.entry_sales_overlap` (default `vendor_per_sku`: the web figure replaces the app figure PER SKU; `app_wins`: any app memo of the route-day shadows the web entry).
 *
 * The seeded day (`seed_day.sql`, control totals in AggregationTest): R1 sold SKU1 30 (2 memos, 24 000) and SKU2 10 (1 memo, 10 000), 100 issued and 10 returned of SKU1;
 * R2 SKU2 5 (5 000); R3 (zone 2) SKU1 30 (24 000). Outlet prices of the test: SKU1 800, SKU2 1 000 milli-taka per base unit. R4 (zone 1) has no app record at all.
 */
class WebEntrySalesTest {
    private val day = LocalDate.parse("2026-10-04")
    private val clock = AronClock { Instant.parse("2026-10-06T06:00:00Z") }   // 12:00 in Dhaka, two days after the seeded day
    private lateinit var fresh: FreshDb
    private lateinit var conn: Connection

    @BeforeEach
    fun setUp() {
        fresh = FreshDb.create()
        conn = fresh.dataSource.connection
        exec(resource("seed_day.sql"))
        exec(resource("login_extra.sql"))
        for ((uuid, type) in listOf(
            "00000000-0000-4000-8000-0000000000a1" to "memo.created", "00000000-0000-4000-8000-0000000000a2" to "memo.created",
            "00000000-0000-4000-8000-0000000000a4" to "memo.created", "00000000-0000-4000-8000-0000000000a5" to "memo.created",
            "00000000-0000-4000-8000-000000000003" to "visit.closed",
        )) conn.prepareStatement(
            "INSERT INTO app.domain_event (event_type, aggregate_type, aggregate_id, business_date, source_client_uuid, payload) VALUES (?, split_part(?, '.', 1), ?, ?::date, ?::uuid, '{}'::jsonb)",
        ).use { it.setString(1, type); it.setString(2, type); it.setString(3, uuid); it.setString(4, day.toString()); it.setString(5, uuid); it.executeUpdate() }
        exec("INSERT INTO app.route (code, name, zone_id, kind, visit_kind, visit_days_mask) SELECT 'R4', 'Route4', id, 'sr', 'daily', 127 FROM app.zone WHERE code = 'Z1'")
        exec(
            "INSERT INTO app.sku_price (sku_id, price_type, amount_mtk, per_base_qty, valid_from) " +
                "SELECT id, 'outlet', CASE code WHEN 'SKU1' THEN 800 ELSE 1000 END, 1, DATE '2026-10-01' FROM app.sku WHERE code IN ('SKU1', 'SKU2')",
        )
        fresh.db.jdbi.useHandle<Exception> { Aggregator.refreshDimensions(it) }   // the dimension copy (dw.dim_geo) the stable views join: R4 is new
        worker().runUntilIdle()
    }

    @AfterEach
    fun tearDown() { conn.close(); fresh.close() }

    private fun resource(n: String) = checkNotNull(javaClass.classLoader.getResourceAsStream(n)).bufferedReader().readText()
    private fun exec(sql: String) = conn.createStatement().use { it.execute(sql) }
    /** The first column of the first row, 0 when there is no row (an aggregate row that does not exist reads as zero, as a dashboard shows it). */
    private fun long(sql: String): Long = conn.createStatement().use { s -> s.executeQuery(sql).use { rs -> if (rs.next()) rs.getLong(1) else 0L } }
    private fun text(sql: String): String = conn.createStatement().use { s -> s.executeQuery(sql).use { rs -> rs.next(); rs.getString(1) ?: "" } }
    private fun worker() = AggregationWorker(fresh.db, clock, "w1")
    private fun routeId(code: String) = long("SELECT id FROM app.route WHERE code = '$code'")

    /** One live web entry of [route] on [date] with the lines (sku code, issue, return, memos), saved the way the API saves it (new entry; [supersedes] closes the old one first). */
    private fun webEntry(uuid: String, route: String, date: String, vararg lines: Triple<String, Pair<Int, Int>, Int>, supersedes: String? = null) {
        if (supersedes != null) exec("UPDATE app.web_entry_route_day SET replaced_at = now(), replaced_by = (SELECT id FROM app.app_user WHERE username = 'sr001') WHERE client_uuid = '$supersedes'")
        exec(
            "INSERT INTO app.web_entry_route_day (client_uuid, supersedes_client_uuid, route_id, business_date, successful_calls, target_outlets, change_reason, entered_by) " +
                "SELECT '$uuid', ${if (supersedes != null) "'$supersedes'::uuid" else "NULL::uuid"}, r.id, DATE '$date', 3, 6, ${if (supersedes != null) "'Corrected after the paper check'" else "NULL"}, u.id " +
                "FROM app.route r, app.app_user u WHERE r.code = '$route' AND u.username = 'sr001'",
        )
        for ((sku, io, memos) in lines) exec(
            "INSERT INTO app.web_entry_line (entry_client_uuid, route_id, business_date, sku_id, issue_qty_base, return_qty_base, memo_count) " +
                "SELECT '$uuid', r.id, DATE '$date', s.id, ${io.first}, ${io.second}, $memos FROM app.route r, app.sku s WHERE r.code = '$route' AND s.code = '$sku'",
        )
        exec("SELECT app.mark_dirty('route_day_agg', ${routeId(route)}, DATE '$date', 'web_entry')")
    }

    private fun voidEntry(uuid: String, route: String, date: String) {
        exec("UPDATE app.web_entry_route_day SET voided_at = now() WHERE client_uuid = '$uuid'")
        exec("UPDATE app.web_entry_line SET voided_at = now() WHERE entry_client_uuid = '$uuid'")
        exec("SELECT app.mark_dirty('route_day_agg', ${routeId(route)}, DATE '$date', 'data_void')")
    }

    /** Writes the global value as the config service does: the open row is closed a second ago, the new one starts then (one valid row per key and scope). */
    private fun setOverlap(value: String) {
        val v = long("INSERT INTO app.cfg_version (config_version, kind, committed_by, summary) SELECT (SELECT max(config_version) + 1 FROM app.cfg_version), 'change', id, 'overlap test' FROM app.app_user WHERE username = 'aron.system' RETURNING config_version")
        exec("UPDATE app.cfg_value SET effective_to = now() - interval '1 second', superseded_in_version = $v WHERE key = 'cfg.web.entry_sales_overlap' AND scope_type = 'global' AND effective_to IS NULL")
        exec(
            "INSERT INTO app.cfg_value (key, scope_type, scope_id, value, effective_from, config_version, created_by, reason) " +
                "SELECT 'cfg.web.entry_sales_overlap', 'global', 0, '\"$value\"'::jsonb, now() - interval '1 second', $v, id, 'overlap test' FROM app.app_user WHERE username = 'aron.system'",
        )
    }

    private fun route(code: String, col: String, d: String = day.toString()) = long("SELECT $col FROM dw.agg_daily_route a JOIN app.route r ON r.id = a.route_id WHERE r.code = '$code' AND a.business_date = '$d'")
    private fun zone(code: String, col: String, d: String = day.toString()) = long("SELECT $col FROM dw.agg_daily_zone a JOIN app.zone z ON z.id = a.zone_id WHERE z.code = '$code' AND a.business_date = '$d'")
    private fun sku(route: String, sku: String, col: String, d: String = day.toString()) =
        long("SELECT $col FROM dw.agg_daily_route_sku a JOIN app.sku s ON s.id = a.sku_id JOIN app.route r ON r.id = a.route_id WHERE r.code = '$route' AND s.code = '$sku' AND a.business_date = '$d'")
    private fun skuRows(route: String, d: String = day.toString()) = long("SELECT count(*) FROM dw.agg_daily_route_sku a JOIN app.route r ON r.id = a.route_id WHERE r.code = '$route' AND a.business_date = '$d'")
    private fun rollup(table: String, keyCol: String, routeCode: String, nodeCode: String, col: String) =
        long("SELECT $col FROM dw.$table a JOIN app.product_node n ON n.id = a.$keyCol JOIN app.route r ON r.id = a.route_id WHERE r.code = '$routeCode' AND n.code = '$nodeCode' AND a.business_date = '$day'")

    private fun settle() { worker().runUntilIdle() }

    /** The overlap rule in force as the shared views report it (R1 has app memos, so its route-day is always a row). */
    private fun rule() = text("SELECT overlap_rule FROM dw.v_route_day_sales WHERE route_id = ${routeId("R1")} AND business_date = '$day'")

    /** Every aggregate row as comparable text, without the two bookkeeping columns that move on each run. */
    private fun snapshot(): String = conn.createStatement().use { s ->
        listOf("agg_daily_route", "agg_daily_route_sku", "agg_daily_route_brand", "agg_daily_route_segment", "agg_daily_route_variant", "agg_daily_zone").joinToString("\n") { t ->
            s.executeQuery("SELECT coalesce(string_agg((to_jsonb(x) - 'updated_at' - 'last_event_id')::text, '|' ORDER BY (to_jsonb(x) - 'updated_at' - 'last_event_id')::text), '') FROM dw.$t x")
                .use { rs -> rs.next(); t + "=" + rs.getString(1) }
        }
    }

    private val sku1 = "SKU1"
    private val sku2 = "SKU2"

    // ---------- the per-route-day read stays per-route-day (V0219) ----------

    /** The plan of a read as text; sequential scans are priced out, so a seq scan left in the plan means no index path could serve the filter. */
    private fun plan(sql: String): String {
        exec("SET enable_seqscan = off")
        try {
            return conn.createStatement().use { s -> s.executeQuery("EXPLAIN (COSTS OFF) $sql").use { rs -> buildList { while (rs.next()) add(rs.getString(1)) }.joinToString("\n") } }
        } finally { exec("RESET enable_seqscan") }
    }

    @Test
    fun aRouteDayReadOfTheSalesViewsIsFilteredInsideTheBaseTableScansNotAfterAFullHistoryAggregate() {
        val r = routeId("R1")
        val reads = listOf(
            "SELECT * FROM dw.v_route_day_sku_sales v WHERE v.route_id = $r AND v.business_date = DATE '$day'",
            "SELECT * FROM dw.v_route_day_sales v WHERE v.route_id = $r AND v.business_date = DATE '$day'",
        )
        for (sql in reads) {
            val p = plan(sql)
            // A CTE read twice is materialised (PostgreSQL 12+) and then no filter reaches it: it would be a CTE Scan over the whole history. V0219 marks them NOT MATERIALIZED.
            assertTrue("CTE Scan" !in p, "a materialised CTE sits in the plan of: $sql\n$p")
            // The history tables are read through their indexes, never by a sequential scan of all rows.
            val seq = Regex("Seq Scan on (memo|memo_line|stock_movement|web_entry_line|web_entry_route_day)\\w*").findAll(p).map { it.value }.toList()
            assertTrue(seq.isEmpty(), "full scans of $seq in the plan of: $sql\n$p")
            // The route filter is an index condition on the tables of the read (memo, stock movements, web entry lines).
            assertTrue(Regex("Index Cond: \\(?\\(?(\\w+\\.)?route_id = ").containsMatchIn(p), "no route_id index condition in the plan of: $sql\n$p")
        }
        // The same figures as before the change (R1 app sales: 34 000 gross over SKU1 and SKU2).
        assertEquals(34_000, long("SELECT gross_mtk FROM dw.v_route_day_sales WHERE route_id = $r AND business_date = DATE '$day'"))
        assertEquals(34_000, long("SELECT sum(gross_mtk) FROM dw.v_route_day_sku_sales WHERE route_id = $r AND business_date = DATE '$day'"))
    }

    // ---------- memo count per SKU counts SOLD lines only (V0276, D-VENDOR-KPI-FOLLOW-14, reconcile row 80) ----------

    /** A second memo of R2's SR to O4 on the seeded day that carries one FREE line of [skuCode] and no sale line (gross 0). The seed's pg_temp helpers live on this connection. */
    private fun freeOnlyMemo(vararg lines: Pair<String, Int>) {
        exec("SELECT pg_temp.memo('00000000-0000-4000-8000-0000000000b1', '00000000-0000-4000-8000-000000000004', 'sr002', 'R2', 'O4', 'sr002-261004-009', TIMESTAMPTZ '2026-10-04 09:10Z', 0, 0, ${lines.size}, 'active')")
        lines.forEachIndexed { i, (skuCode, qty) -> exec("SELECT pg_temp.line('00000000-0000-4000-8000-0000000000b1', ${i + 1}, '$skuCode', $qty, 0, 'promo_free')") }
        exec("SELECT app.mark_dirty('route_day_agg', ${routeId("R2")}, DATE '$day', 'memo')")
    }

    @Test
    fun aMemoWithOnlyAFreeLineOfASkuIsNotAMemoOfThatSkuButKeepsItsFreeQuantity() {
        assertEquals(1, sku("R2", sku2, "memo_count"))           // seeded: one sale memo of SKU2 on R2
        freeOnlyMemo(sku1 to 3, sku2 to 2)
        settle()
        assertEquals(0, sku("R2", sku1, "memo_count"), "a free-only memo is no SKU memo")
        assertEquals(3, sku("R2", sku1, "free_qty_base")); assertEquals(0, sku("R2", sku1, "sold_qty_base"))
        assertEquals(1, sku("R2", sku2, "memo_count"), "the free line of the second memo does not add a memo to a SKU that is sold on another memo")
        assertEquals(2, sku("R2", sku2, "free_qty_base"))
        assertEquals(0, long("SELECT app_memo_count FROM dw.v_route_day_sku_sales WHERE route_id = ${routeId("R2")} AND business_date = DATE '$day' AND sku_id = (SELECT id FROM app.sku WHERE code = '$sku1')"))
        // idempotent: a second run of the day changes nothing
        val before = snapshot(); exec("SELECT app.mark_dirty('route_day_agg', ${routeId("R2")}, DATE '$day', 'replay')"); settle()
        assertEquals(before, snapshot())
    }

    @Test
    fun aSkuShadowedByTheAppRuleKeepsItsRowForAFreeOnlyAppLine() {
        setOverlap("app_wins")
        webEntry("00000000-0000-4000-8000-00000000e101", "R2", day.toString(), Triple(sku1, 10 to 2, 4))
        freeOnlyMemo(sku1 to 3)
        settle()
        assertEquals("web_shadowed", text("SELECT source FROM dw.v_route_day_sku_sales WHERE route_id = ${routeId("R2")} AND business_date = DATE '$day' AND sku_id = (SELECT id FROM app.sku WHERE code = '$sku1')"))
        assertEquals(1, long("SELECT count(*) FROM dw.agg_daily_route_sku a JOIN app.sku s ON s.id = a.sku_id WHERE a.route_id = ${routeId("R2")} AND a.business_date = DATE '$day' AND s.code = '$sku1'"), "the free quantity is not lost")
        assertEquals(3, sku("R2", sku1, "free_qty_base")); assertEquals(0, sku("R2", sku1, "memo_count"))
    }

    // ---------- a route with only a web entry is no longer zero ----------

    @Test
    fun aRouteWithOnlyAWebEntryIsNoLongerZeroInEveryAggregate() {
        assertEquals(0, route("R4", "gross_mtk")); assertEquals(0, skuRows("R4"))   // the baseline: before the entry the route shows nothing
        webEntry("00000000-0000-4000-8000-00000000e001", "R4", "2026-10-04", Triple(sku1, 100 to 20, 4), Triple(sku2, 30 to 5, 2))
        settle()
        // Sold = issue - return, priced at the outlet price of the date: SKU1 80 x 800 = 64 000, SKU2 25 x 1 000 = 25 000. A web sale has no discount: net = gross; no payment is known: paid and due stay 0.
        assertEquals(89_000, route("R4", "gross_mtk")); assertEquals(89_000, route("R4", "net_mtk")); assertEquals(4, route("R4", "active_memo_count"))
        assertEquals(0, route("R4", "paid_mtk")); assertEquals(0, route("R4", "due_mtk"))
        assertEquals(80, sku("R4", sku1, "sold_qty_base")); assertEquals(100, sku("R4", sku1, "issued_qty_base")); assertEquals(20, sku("R4", sku1, "returned_qty_base"))
        assertEquals(64_000, sku("R4", sku1, "gross_mtk")); assertEquals(4, sku("R4", sku1, "memo_count"))
        assertEquals(25, sku("R4", sku2, "sold_qty_base")); assertEquals(25_000, sku("R4", sku2, "gross_mtk")); assertEquals(2, sku("R4", sku2, "memo_count"))
        // Brand, segment and variant rollups (SKU1 is brand B1, variant V1; SKU2 brand B2, variant V2; both in segment SEG).
        assertEquals(80, rollup("agg_daily_route_brand", "brand_id", "R4", "B1", "sold_qty_base")); assertEquals(64_000, rollup("agg_daily_route_brand", "brand_id", "R4", "B1", "gross_mtk"))
        assertEquals(4, rollup("agg_daily_route_brand", "brand_id", "R4", "B1", "memo_count")); assertEquals(25_000, rollup("agg_daily_route_brand", "brand_id", "R4", "B2", "gross_mtk"))
        assertEquals(105, rollup("agg_daily_route_segment", "segment_id", "R4", "SEG", "sold_qty_base")); assertEquals(89_000, rollup("agg_daily_route_segment", "segment_id", "R4", "SEG", "gross_mtk"))
        assertEquals(4, rollup("agg_daily_route_segment", "segment_id", "R4", "SEG", "memo_count"), "the memo count of a rollup is the largest web line count, never the sum of the lines")
        assertEquals(80, rollup("agg_daily_route_variant", "variant_id", "R4", "V1", "sold_qty_base")); assertEquals(25, rollup("agg_daily_route_variant", "variant_id", "R4", "V2", "sold_qty_base"))
        // The zone-day (zone 1 = R1 + R2 + R4: 34 000 + 5 000 + 89 000) and the stable views the dashboards and other products read; zone 2 is untouched.
        assertEquals(128_000, zone("Z1", "gross_mtk")); assertEquals(128_000, zone("Z1", "net_mtk")); assertEquals(7, zone("Z1", "active_memo_count"))
        assertEquals(24_000, zone("Z2", "gross_mtk")); assertEquals(1, zone("Z2", "active_memo_count"))
        assertEquals(89_000, long("SELECT gross_mtk FROM dw.v_daily_route WHERE route_code = 'R4' AND business_date = '$day'"))
        assertEquals(80, long("SELECT sold_qty_base FROM dw.v_daily_sku WHERE route_code = 'R4' AND sku_code = 'SKU1' AND business_date = '$day'"))
        assertEquals(89_000, long("SELECT gross_mtk FROM dw.v_route_day WHERE route_id = ${routeId("R4")} AND business_date = '$day'"))
        // The shared view itself: source and figures per SKU.
        assertEquals("web", text("SELECT source FROM dw.v_route_day_sku_sales v JOIN app.sku s ON s.id = v.sku_id WHERE v.route_id = ${routeId("R4")} AND s.code = 'SKU1'"))
        assertEquals(89_000, long("SELECT gross_mtk FROM dw.v_route_day_sales WHERE route_id = ${routeId("R4")} AND business_date = '$day'"))
        // Nothing of the entry sits in the outlet-level aggregates (a web entry has no outlet).
        assertEquals(0, long("SELECT count(*) FROM dw.agg_daily_outlet WHERE route_id = ${routeId("R4")}"))
        // D-OWNER-FOLLOW-APSIS-01 row 62: the entry's successful calls (3) count in CPR; a rebuild replay keeps the figure (idempotent, never doubled).
        assertEquals(3, route("R4", "successful_calls"))
        worker().requestRebuild(day); settle()
        assertEquals(3, route("R4", "successful_calls"), "a replayed rebuild changes nothing")
    }

    // ---------- the overlap rule, both settings ----------

    @Test
    fun theVendorRuleIsTheDefaultAndTheWebFigureReplacesTheAppFigurePerSku() {
        assertEquals("vendor_per_sku", rule())
        assertEquals(34_000, route("R1", "gross_mtk"))
        // R1 already sold SKU1 30 (24 000, 2 memos) and SKU2 10 (10 000, 1 memo) on its phone; the entry lists SKU1 only: 50 issued, 10 returned, 3 memos.
        webEntry("00000000-0000-4000-8000-00000000e002", "R1", "2026-10-04", Triple(sku1, 50 to 10, 3))
        settle()
        // SKU1 is the web figure (40, 32 000, 3 memos, 50 issued, 10 returned); SKU2 keeps its app figure.
        assertEquals(40, sku("R1", sku1, "sold_qty_base")); assertEquals(32_000, sku("R1", sku1, "gross_mtk")); assertEquals(3, sku("R1", sku1, "memo_count"))
        assertEquals(50, sku("R1", sku1, "issued_qty_base")); assertEquals(10, sku("R1", sku1, "returned_qty_base"))
        assertEquals(10, sku("R1", sku2, "sold_qty_base")); assertEquals(10_000, sku("R1", sku2, "gross_mtk")); assertEquals(1, sku("R1", sku2, "memo_count"))
        // The route: app 34 000 minus the replaced SKU1 app gross 24 000 plus the web 32 000 = 42 000; the memos are the greater of 2 app memos and the web 3, never 5.
        assertEquals(42_000, route("R1", "gross_mtk")); assertEquals(42_000, route("R1", "net_mtk")); assertEquals(3, route("R1", "active_memo_count"))
        assertEquals(3, route("R1", "successful_calls"), "row 62: the greater of the app outlets with a memo (2) and the web entry (3), never the sum")
        assertEquals(26_000, route("R1", "paid_mtk"), "payments are app facts: untouched")
        // Brand B1 = the web SKU1 only (the app SKU1 lines are replaced, not added); B2 stays the app SKU2; the segment adds both, its memo count is the larger of the two parts.
        assertEquals(40, rollup("agg_daily_route_brand", "brand_id", "R1", "B1", "sold_qty_base")); assertEquals(32_000, rollup("agg_daily_route_brand", "brand_id", "R1", "B1", "gross_mtk"))
        assertEquals(3, rollup("agg_daily_route_brand", "brand_id", "R1", "B1", "memo_count")); assertEquals(1, rollup("agg_daily_route_brand", "brand_id", "R1", "B2", "memo_count"))
        assertEquals(50, rollup("agg_daily_route_segment", "segment_id", "R1", "SEG", "sold_qty_base")); assertEquals(42_000, rollup("agg_daily_route_segment", "segment_id", "R1", "SEG", "gross_mtk"))
        assertEquals(3, rollup("agg_daily_route_segment", "segment_id", "R1", "SEG", "memo_count"))
        assertEquals(40, rollup("agg_daily_route_variant", "variant_id", "R1", "V1", "sold_qty_base")); assertEquals(10, rollup("agg_daily_route_variant", "variant_id", "R1", "V2", "sold_qty_base"))
        // The zone-day follows: 42 000 + R2 5 000.
        assertEquals(47_000, zone("Z1", "gross_mtk")); assertEquals(4, zone("Z1", "active_memo_count"))
        assertEquals("web_replaces_app", text("SELECT source FROM dw.v_route_day_sku_sales v JOIN app.sku s ON s.id = v.sku_id WHERE v.route_id = ${routeId("R1")} AND s.code = 'SKU1'"))
        assertEquals("app", text("SELECT source FROM dw.v_route_day_sku_sales v JOIN app.sku s ON s.id = v.sku_id WHERE v.route_id = ${routeId("R1")} AND s.code = 'SKU2'"))
    }

    @Test
    fun theAppWinsSettingKeepsTheAppFiguresWhereTheRouteDayHasAppMemosAndStillCountsAWebOnlyRoute() {
        setOverlap("app_wins")
        assertEquals("app_wins", rule())
        webEntry("00000000-0000-4000-8000-00000000e003", "R1", "2026-10-04", Triple(sku1, 50 to 10, 3))
        webEntry("00000000-0000-4000-8000-00000000e004", "R4", "2026-10-04", Triple(sku1, 100 to 20, 4))
        settle()
        // R1 has app memos: its figures are exactly the seeded ones and the web line is only kept, flagged web_shadowed.
        assertEquals(34_000, route("R1", "gross_mtk")); assertEquals(2, route("R1", "active_memo_count"))
        assertEquals(2, route("R1", "successful_calls"), "app_wins: the route-day has app memos, its web calls are not counted")
        assertEquals(30, sku("R1", sku1, "sold_qty_base")); assertEquals(24_000, sku("R1", sku1, "gross_mtk")); assertEquals(100, sku("R1", sku1, "issued_qty_base"))
        assertEquals("web_shadowed", text("SELECT source FROM dw.v_route_day_sku_sales v JOIN app.sku s ON s.id = v.sku_id WHERE v.route_id = ${routeId("R1")} AND s.code = 'SKU1'"))
        assertEquals(40, long("SELECT web_sold_qty_base FROM dw.v_route_day_sku_sales v JOIN app.sku s ON s.id = v.sku_id WHERE v.route_id = ${routeId("R1")} AND s.code = 'SKU1'"))
        assertEquals(39_000, zone("Z1", "gross_mtk") - route("R4", "gross_mtk"))
        // R4 has no app memo: the web entry counts under either setting.
        assertEquals(64_000, route("R4", "gross_mtk")); assertEquals(80, sku("R4", sku1, "sold_qty_base")); assertEquals(4, route("R4", "active_memo_count"))
        // Back to the vendor rule: the next rebuild of the day applies it.
        setOverlap("vendor_per_sku")
        worker().requestRebuild(day); settle()
        assertEquals(42_000, route("R1", "gross_mtk")); assertEquals(40, sku("R1", sku1, "sold_qty_base"))
    }

    @Test
    fun anUnknownSettingValueReadsAsTheDefault() {
        setOverlap("nonsense")
        assertEquals("vendor_per_sku", rule())
    }

    // ---------- no double count ----------

    @Test
    fun noDoubleCountAcrossRebuildsResavesAndVoids() {
        webEntry("00000000-0000-4000-8000-00000000e005", "R4", "2026-10-04", Triple(sku1, 100 to 20, 4), Triple(sku2, 30 to 5, 2))
        webEntry("00000000-0000-4000-8000-00000000e006", "R1", "2026-10-04", Triple(sku1, 50 to 10, 3))
        val w = worker(); w.runUntilIdle()
        val first = snapshot()
        w.runUntilIdle(); assertEquals(first, snapshot(), "a second pass changes nothing")
        assertEquals(4, w.requestRebuild(day)); w.runUntilIdle(); assertEquals(first, snapshot(), "a rebuild of the day gives the same numbers (the web-only route is found by the rebuild)")
        // A wiped aggregate is recomputed to the same numbers.
        exec("TRUNCATE dw.agg_daily_route, dw.agg_daily_route_sku, dw.agg_daily_route_brand, dw.agg_daily_route_segment, dw.agg_daily_route_variant, dw.agg_daily_zone, dw.agg_hourly_zone, dw.agg_daily_outlet, dw.agg_daily_outlet_sku")
        w.requestRebuild(day); w.runUntilIdle()
        assertEquals(first, snapshot())
        // A re-save closes the old entry: only the new figures count (60 x 800), the old SKU2 line is gone.
        webEntry("00000000-0000-4000-8000-00000000e007", "R4", "2026-10-04", Triple(sku1, 60 to 0, 2), supersedes = "00000000-0000-4000-8000-00000000e005")
        settle()
        assertEquals(48_000, route("R4", "gross_mtk")); assertEquals(60, sku("R4", sku1, "sold_qty_base")); assertEquals(1, skuRows("R4"), "only the SKU1 row is left")
        assertEquals(2, route("R4", "active_memo_count"))
        // A data void of the live entry takes the route back to zero (the route-day row stays, its figures are 0).
        voidEntry("00000000-0000-4000-8000-00000000e007", "R4", "2026-10-04")
        settle()
        assertEquals(0, route("R4", "gross_mtk")); assertEquals(0, route("R4", "active_memo_count")); assertEquals(0, skuRows("R4"))
        // A void of the overlapping entry restores the app figure of R1.
        voidEntry("00000000-0000-4000-8000-00000000e006", "R1", "2026-10-04")
        settle()
        assertEquals(34_000, route("R1", "gross_mtk")); assertEquals(30, sku("R1", sku1, "sold_qty_base")); assertEquals(2, route("R1", "active_memo_count"))
        assertEquals(39_000, zone("Z1", "gross_mtk"))
    }

    // ---------- business date and scope ----------

    @Test
    fun anEntryCountsOnItsOwnBusinessDateOnlyAndOnlyInItsOwnZone() {
        webEntry("00000000-0000-4000-8000-00000000e008", "R4", "2026-10-05", Triple(sku1, 10 to 0, 1))
        settle()
        assertEquals(8_000, route("R4", "gross_mtk", "2026-10-05")); assertEquals(10, sku("R4", sku1, "sold_qty_base", "2026-10-05"))
        assertEquals(0, route("R4", "gross_mtk", "2026-10-04"), "the Dhaka business date of the entry is the only date it counts on")
        assertEquals(0, long("SELECT count(*) FROM dw.agg_daily_route_sku a JOIN app.route r ON r.id = a.route_id WHERE r.code = 'R4' AND a.business_date = '2026-10-04'"))
        assertEquals(8_000, zone("Z1", "gross_mtk", "2026-10-05"))
        assertEquals(0, long("SELECT count(*) FROM dw.agg_daily_zone a JOIN app.zone z ON z.id = a.zone_id WHERE z.code = 'Z2' AND a.business_date = '2026-10-05'"), "zone 2 has nothing on that date")
        assertEquals(39_000, zone("Z1", "gross_mtk", "2026-10-04")); assertEquals(24_000, zone("Z2", "gross_mtk", "2026-10-04"))
    }

    @Test
    fun aWebLineWithNoOutletPriceCountsMoneyZeroAndIsFlagged() {
        exec("UPDATE app.sku_price SET valid_to = DATE '2026-10-04' WHERE sku_id = (SELECT id FROM app.sku WHERE code = 'SKU2')")   // no price on 2026-10-04 for SKU2
        webEntry("00000000-0000-4000-8000-00000000e009", "R4", "2026-10-04", Triple(sku2, 30 to 5, 2))
        settle()
        assertEquals(25, sku("R4", sku2, "sold_qty_base")); assertEquals(0, sku("R4", sku2, "gross_mtk")); assertEquals(0, route("R4", "gross_mtk"))
        assertEquals("true", text("SELECT web_price_missing::text FROM dw.v_route_day_sku_sales v JOIN app.sku s ON s.id = v.sku_id WHERE v.route_id = ${routeId("R4")} AND s.code = 'SKU2'"))
        assertEquals(1, long("SELECT web_no_price_sku_count FROM dw.v_route_day_sales WHERE route_id = ${routeId("R4")}"))
    }

    // ---------- the nightly reconcile reads the same view ----------

    @Test
    fun theReconcileAgreesWithTheViewAndHealsAnAggregateAfterTheSettingChanged() {
        webEntry("00000000-0000-4000-8000-00000000e00a", "R1", "2026-10-04", Triple(sku1, 50 to 10, 3))
        webEntry("00000000-0000-4000-8000-00000000e00b", "R4", "2026-10-04", Triple(sku1, 100 to 20, 4))
        settle()
        val clean = Reconciler(fresh.db, clock).run()
        assertEquals(0, clean.findings, "web entries are part of the source figures: $clean")
        // The setting moves; the aggregates still hold the vendor-rule figures of R1 until the day is rebuilt: the reconcile sees exactly that route and queues it.
        setOverlap("app_wins")
        val drift = Reconciler(fresh.db, clock).run()
        assertEquals(3, drift.findings, "memo_count, gross and net of R1: $drift"); assertEquals(3, drift.reEnqueued)
        assertEquals(1, long("SELECT count(DISTINCT key_id) FROM dw.agg_reconcile WHERE grain = 'route' AND resolved_at IS NULL"))
        settle()
        assertEquals(34_000, route("R1", "gross_mtk")); assertEquals(64_000, route("R4", "gross_mtk"))
        assertEquals(0, Reconciler(fresh.db, clock).run().findings)
        assertTrue(long("SELECT count(*) FROM dw.agg_restatement_log WHERE grain = 'route' AND key1 = ${routeId("R1")} AND reason = 'reconcile'") >= 1)
    }

    @Test
    fun aSavedEntryOfAClosedDayIsRestatedWithTheReasonWebEntry() {
        webEntry("00000000-0000-4000-8000-00000000e00c", "R4", "2026-10-04", Triple(sku1, 100 to 20, 4))
        // The day is closed (clock: 6 Oct); the dirty key carries the reason the API writes.
        settle()
        assertEquals(1, long("SELECT count(*) FROM dw.agg_restatement_log WHERE grain = 'route' AND key1 = ${routeId("R4")} AND reason = 'web_entry'"))
        assertEquals(64_000, long("SELECT (delta ->> 'gross_mtk')::bigint FROM dw.agg_restatement_log WHERE grain = 'route' AND key1 = ${routeId("R4")} AND reason = 'web_entry'"))
    }

    // ---------- the stable views are readable by the reader roles ----------

    @Test
    fun theReaderRolesCanReadTheViews() {
        for (role in listOf("bi_reader", "web_ro", "api_rw", "worker_rw")) {
            assertEquals("true", text("SELECT has_table_privilege('$role', 'dw.v_route_day_sku_sales', 'SELECT')::text"), role)
            assertEquals("true", text("SELECT has_table_privilege('$role', 'dw.v_route_day_sales', 'SELECT')::text"), role)
        }
        assertEquals("1.15", text("SELECT dw.view_contract_version()"))
    }
}
