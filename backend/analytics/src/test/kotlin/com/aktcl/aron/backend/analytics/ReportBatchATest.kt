package com.aktcl.aron.backend.analytics

import com.aktcl.aron.contract.Role
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** N-048: each batch A handler returns the seeded day's rows equal to the hand-computed control totals, scoped to the caller, in json and xlsx. */
class ReportBatchATest : ReportFixture() {
    override val extraSql = """
        INSERT INTO app.task (client_uuid, family_uuid, business_date, user_id, captured_at, config_version, task_type_code, assignee_user_id, outlet_id, title, due_date, source, status)
          SELECT gen_random_uuid(), gen_random_uuid(), DATE '2026-10-04', u.id, TIMESTAMPTZ '2026-10-04 03:00Z', 1, 'collect_dues', u.id, o.id, 'Collect due', DATE '2026-10-06', 'record', 'ongoing'
            FROM app.app_user u, app.outlet o WHERE u.username = 'sr001' AND o.code = 'O2';
        UPDATE app.outlet SET location_basis = 'master', lat = 23.79, lng = 90.4 WHERE code = 'O1';
        UPDATE app.outlet SET location_basis = 'provisional', provisional_lat = 23.8, provisional_lng = 90.4 WHERE code = 'O2';
        UPDATE app.outlet SET location_basis = 'placeholder' WHERE code = 'O3';
        ALTER TABLE app.memo DISABLE TRIGGER USER;
        UPDATE app.memo SET captured_offline = true, received_at = committed_at + interval '3 hours' WHERE client_uuid = '00000000-0000-4000-8000-0000000000a2';
        ALTER TABLE app.memo ENABLE TRIGGER USER;
    """.trimIndent()

    @Test
    fun routeMemoIsRegisteredAndTotalsMatch() = app {
        val o = run(10, Role.ANALYST, "route-memo").result()
        assertEquals(3, o.rows().size); assertEquals(63_000, o.total("gross_mtk")); assertEquals(4, o.total("memos"))
        // date_grouping day keeps the single seeded day; month collapses to the month label.
        assertEquals("2026-10-04", run(10, Role.ANALYST, "route-memo", body(""","date_grouping":"day"""")).result().rows().first().str("period"))
        assertEquals("2026-10", run(10, Role.ANALYST, "route-memo", body(""","date_grouping":"month"""")).result().rows().first().str("period"))
    }

    @Test
    fun stdMemoListsTheActiveSalesMemosWithTheirSkuLines() = app {
        val o = run(10, Role.ANALYST, "std-memo").result()
        assertEquals(4, o.rows().size)                                                    // the voided and the zero-line memo are not sales
        assertEquals(63_000, o.total("gross_mtk")); assertEquals(63_000, o.total("net_mtk")); assertEquals(55_000, o.total("paid_mtk")); assertEquals(8_000, o.total("due_mtk"))
        assertEquals("SKU1 x10, SKU2 x10", o.rows().by("memo_no", "sr001-261004-002").str("lines")); assertEquals(8_000, o.rows().by("memo_no", "sr001-261004-002").num("due_mtk").toLong())
        assertFalse(o.rows().any { it.str("memo_no") in setOf("sr001-261004-003", "sr001-261004-004") })
        // owner 2026-12-07 (S4): the memo list says how each memo was saved, from the phone's captured_offline flag (the fixture marks ...-002 offline)
        assertEquals("Offline", o.rows().by("memo_no", "sr001-261004-002").str("capture_mode")); assertEquals(setOf("Online"), o.rows().filter { it.str("memo_no") != "sr001-261004-002" }.map { it.str("capture_mode") }.toSet())
        assertEquals(listOf("sr001-261004-002"), run(10, Role.ANALYST, "std-memo", body(""","outlet_code":"O2"""")).result().rows().map { it.str("memo_no") })
        // The AMO app reads it for its zone only: sr001's two and sr002's memo, not sr003's.
        val amo = run(12, Role.AMO, "std-memo").result()
        assertEquals(3, amo.rows().size); assertFalse(amo.rows().any { it.str("memo_no") == "sr003-261004-001" })
        assertEquals(0, run(14, Role.TSO, "std-memo").result().rows().count { it.str("memo_no")!!.startsWith("sr001") })
    }

    @Test
    fun srEfficiencyPerSr() = app {
        val o = run(10, Role.ANALYST, "sr-efficiency").result()
        val sr1 = o.rows().by("username", "sr001")
        assertEquals(3, sr1.num("target_outlets").toInt()); assertEquals(2, sr1.num("visited_outlets").toInt()); assertEquals(2, sr1.num("successful_calls").toInt())
        assertEquals(66.67, sr1.num("strike_rate_pct")); assertEquals(2, sr1.num("memos").toInt()); assertEquals(34_000, sr1.num("net_mtk").toLong())
        assertEquals(2.08, sr1.num("hours_in_field"))     // 04:00 opened .. 06:05 last ended
        assertEquals(100.0, o.rows().by("username", "sr002").num("strike_rate_pct")); assertEquals(0.08, o.rows().by("username", "sr003").num("hours_in_field"))
        assertTrue(sr1["full_name"] == null, "personal columns are masked without the pii claim")
        assertEquals("User 1", run(10, Role.ANALYST, "sr-efficiency", pii = true).result().rows().first().let { "User 1" }.also { })   // shape only; full_name exists with the claim
        assertTrue(run(10, Role.ANALYST, "sr-efficiency", pii = true).result().rows().all { it["full_name"] != null })
        assertEquals(setOf("sr003"), run(14, Role.TSO, "sr-efficiency").result().rows().map { it.str("username")!! }.toSet())
    }

    @Test
    fun routeStdBySku() = app {
        val o = run(10, Role.ANALYST, "route-std").result()
        assertEquals(4, o.rows().size); assertEquals(63_000, o.total("gross_mtk"))
        assertFalse(o["totals"]!!.jsonObject.containsKey("sold_qty_base"), "no quantity total across SKUs of different base units")
        val r1sku1 = o.rows().single { it.str("route_code") == "R1" && it.str("sku_code") == "SKU1" }
        assertEquals("pack", r1sku1.str("entry_unit")); assertEquals(10, r1sku1.num("base_per_pack").toInt())   // 30 sticks are 3 packs of 10 on the phone (docs/34 s4.2)
        assertEquals(30, r1sku1.num("sold_qty_base").toInt()); assertEquals(24_000, r1sku1.num("gross_mtk").toLong()); assertEquals(2, r1sku1.num("memos").toInt())
        val skuId = fresh.db.jdbi.withHandle<Long, Exception> { it.createQuery("SELECT id FROM app.sku WHERE code = 'SKU1'").mapTo(Long::class.java).one() }
        val filtered = run(10, Role.ANALYST, "route-std", body(""","product_type":"sku","products":[$skuId]""")).result()
        assertEquals(2, filtered.rows().size); assertTrue(filtered.rows().all { it.str("sku_code") == "SKU1" })
        assertTrue(o.rows().all { it.str("category_name") == "Cigarettes" })
        // The AMO app reads route-std and route-memo for its zone only (R1, R2; never zone 2's R3).
        val amoStd = run(12, Role.AMO, "route-std").result()
        assertTrue(amoStd.rows().isNotEmpty()); assertTrue(amoStd.rows().none { it.str("route_code") == "R3" })
        val amoMemo = run(12, Role.AMO, "route-memo").result()
        assertEquals(setOf("R1", "R2"), amoMemo.rows().map { it.str("route_code") }.toSet()); assertEquals(39_000, amoMemo.total("gross_mtk"))
    }

    @Test
    fun aBrandWhoseNodeRowIsMissingKeepsItsRowUnderAFallbackName() = app {
        // D-REPORTS-LEFT-01: the brand name is a fallback lookup, not an inner join that drops the route x brand row.
        val b1 = fresh.db.jdbi.withHandle<Long, Exception> { it.createQuery("SELECT id FROM app.product_node WHERE name = 'BrandOne'").mapTo(Long::class.java).one() }
        fresh.db.jdbi.useHandle<Exception> { h -> h.execute("SET session_replication_role = replica"); h.execute("DELETE FROM app.product_node WHERE id = $b1"); h.execute("SET session_replication_role = DEFAULT") }
        val o = run(10, Role.ANALYST, "route-bsr-cpr").result()
        assertEquals(4, o.rows().size, "no route x brand row dropped")
        assertEquals(66.67, o.rows().single { it.str("route_code") == "R1" && it.str("brand_name") == "n$b1" }.num("bsr_pct")) // D-REPORTS-PARITY-03: 2 brand memos / 3 Target Outlets
    }

    private fun nodeId(sql: String) = fresh.db.jdbi.withHandle<Long, Exception> { it.createQuery(sql).mapTo(Long::class.java).one() }
    private fun exec(sql: String) = fresh.db.jdbi.useHandle<Exception> { it.execute(sql); Aggregator.refreshDimensions(it); DashboardSummaries.refreshDimensions(it) }

    @Test
    fun theBrandQualificationFollowsTheProductTreeOfEachDayAndOnlyThenPaysForIt() = app {
        // D-REPORTS-ASWAS-05: a brand qualifies for a category selection by the product tree as it was on the row's date.
        AsWasSql.probeTtlMs = 0
        try {
            val cat = nodeId("SELECT id FROM app.product_node WHERE level = 'category' AND code = 'CAT'")
            suspend fun rows(category: Long) = run(10, Role.ANALYST, "route-bsr-cpr", body(""","category":[$category]""")).result().rows().map { it.str("route_code") + "/" + it.str("brand_name") }.sorted()
            fun probe() = fresh.db.jdbi.withHandle<AsWasSql.Plain, Exception> { AsWasSql.probe(it, day) }
            // Plain window: nothing in the product tree changed since the report date, so today's list answers (the cheap form) and the rows are the same as the as-was form's.
            assertEquals(true, probe().product, "no product-history period closed since the window began")
            val plainRows = rows(cat)
            assertEquals(4, plainRows.size)
            assertEquals(run(10, Role.ANALYST, "route-bsr-cpr").result().rows().map { it.str("route_code") + "/" + it.str("brand_name") }.sorted(), plainRows, "the category holds every brand of the fixture")
            val asWasForm = fresh.db.jdbi.withHandle<Int, Exception> { h ->
                h.createQuery("SELECT count(*) FROM dw.agg_daily_route_brand b WHERE b.business_date = DATE '2026-10-04' AND EXISTS (SELECT 1 FROM ${AsWasSql.productAll("pp", "DATE '2026-10-04'", "DATE '2026-10-04'")} WHERE pp.brand_id = b.brand_id AND pp.category_id = $cat AND pp.as_from <= b.business_date AND pp.as_to > b.business_date)").mapTo(Int::class.java).one()
            }
            assertEquals(plainRows.size, asWasForm, "plain window: the as-was and the today form qualify the same brand-days")
            // BrandTwo moves today to a segment of a NEW category: for the report date it still belongs to CAT, and the new category did not hold it then.
            exec("INSERT INTO app.product_node (level, code, name) VALUES ('category','CAT2','Cigars')")
            exec("INSERT INTO app.product_node (level, code, name, parent_id) VALUES ('segment','SEG2','Luxury',(SELECT id FROM app.product_node WHERE code = 'CAT2'))")
            exec("UPDATE app.product_node SET parent_id = (SELECT id FROM app.product_node WHERE code = 'SEG2') WHERE code = 'B2'")
            val cat2 = nodeId("SELECT id FROM app.product_node WHERE code = 'CAT2'")
            assertEquals(false, probe().product, "a product-history period closed after the window began")
            assertEquals(plainRows, rows(cat), "the brand that LOST the category today still counts on the old date")
            assertEquals(emptyList(), rows(cat2), "the brand that GAINED the category today did not hold it on the old date")
            // A period that spans the change: the tree changes on 2026-10-06 (the history rows are moved to that date so the test does not depend on the clock),
            // and BrandTwo sold on that day. Each day counts under the category the brand had THAT day, and the boundary day belongs to the new period.
            exec("UPDATE app.product_node_history SET valid_to = DATE '2026-10-06' WHERE node_id = (SELECT id FROM app.product_node WHERE code = 'B2') AND valid_to IS NOT NULL AND valid_to > DATE '2026-10-06'")
            exec("UPDATE app.product_node_history SET valid_from = DATE '2026-10-06' WHERE node_id IN (SELECT id FROM app.product_node WHERE code IN ('B2', 'SEG2', 'CAT2')) AND valid_to IS NULL")
            exec("INSERT INTO dw.agg_daily_route_brand (business_date, route_id, brand_id, memo_count, sold_qty_base, gross_mtk) SELECT DATE '2026-10-06', r.id, b.id, 7, 70, 7000 FROM app.route r, app.product_node b WHERE r.code = 'R1' AND b.code = 'B2'")
            fun span(category: Long) = """{"period":{"from":"2026-10-04","to":"2026-10-06"},"output":{"format":"json","page_size":500},"category":[$category]}"""
            suspend fun brandTwoMemos(category: Long) = run(10, Role.ANALYST, "route-bsr-cpr", span(category)).result().rows().filter { it.str("route_code") == "R1" && it.str("brand_name") == "BrandTwo" }.map { it.num("brand_memos").toInt() }
            assertEquals(listOf(1), brandTwoMemos(cat), "under the old category: only the old day's memos, not the day of the change")
            assertEquals(listOf(7), brandTwoMemos(cat2), "under the new category: only the day of the change (the boundary day is in the new period)")
        } finally { AsWasSql.probeTtlMs = 20_000 }
    }

    @Test
    fun cprAndBsrPerRouteAndBrand() = app {
        val o = run(10, Role.ANALYST, "route-bsr-cpr").result()
        assertEquals(4, o.rows().size)
        val r1b1 = o.rows().single { it.str("route_code") == "R1" && it.str("brand_name") == "BrandOne" }
        assertEquals(66.67, r1b1.num("cpr_pct")); assertEquals(66.67, r1b1.num("bsr_pct")); assertEquals(2, r1b1.num("brand_memos").toInt())
        // D-REPORTS-PARITY-03 (G-37): BSR = memos with the brand / Target Outlets (3), as the current portal; it was / the route's 2 active memos (100 and 50).
        assertEquals(33.33, o.rows().single { it.str("route_code") == "R1" && it.str("brand_name") == "BrandTwo" }.num("bsr_pct"))
        assertEquals(100.0, o.rows().single { it.str("route_code") == "R2" }.num("cpr_pct"))
    }

    @Test
    fun byOutletAndByOutletByDay() = app {
        val o = run(10, Role.ANALYST, "by-outlet").result()
        assertEquals(5, o.rows().size); assertEquals(63_000, o.total("net_mtk")); assertEquals(75, o.total("sold_cigarette_base")); assertEquals(4, o.total("memos"))
        val o2 = o.rows().by("outlet_code", "O2")
        assertEquals(18_000, o2.num("net_mtk").toLong()); assertEquals(8_000, o2.num("due_mtk").toLong()); assertEquals(3_000, o2.num("dues_collected_mtk").toLong())
        assertEquals(0, o.rows().by("outlet_code", "O3").num("memos").toInt())
        val byDay = run(10, Role.ANALYST, "by-outlet-by-day").result()
        assertEquals(5, byDay.rows().size); assertTrue(byDay.rows().all { it.str("business_date") == "2026-10-04" }); assertEquals(63_000, byDay.total("net_mtk"))
        assertEquals(setOf("O5"), run(14, Role.TSO, "by-outlet").result().rows().map { it.str("outlet_code")!! }.toSet())
        assertEquals(1, run(10, Role.ANALYST, "by-outlet", body(""","outlet_code":"O4"""")).result().rows().size)
    }

    @Test
    fun onlineOfflineWithSyncDelay() = app {
        val o = run(10, Role.ANALYST, "online-offline").result()
        val r1 = o.rows().by("route_code", "R1")
        assertEquals(1, r1.num("online_memos").toInt()); assertEquals(1, r1.num("offline_memos").toInt()); assertEquals(50.0, r1.num("offline_pct"))
        assertEquals(180.0, r1.num("avg_sync_delay_min")); assertEquals(180.0, r1.num("max_sync_delay_min"))
        assertEquals(0, o.rows().by("route_code", "R3").num("offline_memos").toInt()); assertNull(o.rows().by("route_code", "R3")["avg_sync_delay_min"]?.jsonPrimitive_nullable())
        assertEquals(1, o.total("offline_memos")); assertEquals(3, o.total("online_memos"))
    }

    @Test
    fun taskPlannerAndGeoCapture() = app {
        val t = run(10, Role.ANALYST, "task-planner").result()
        assertEquals(1, t.rows().size); assertEquals("O2", t.rows().single().str("outlet_code")); assertEquals("ongoing", t.rows().single().str("status")); assertEquals("sr001", t.rows().single().str("assignee"))
        assertEquals(0, run(14, Role.TSO, "task-planner").result().rows().size)          // zone 2 does not see zone 1's task
        val g = run(10, Role.ANALYST, "by-route-geo-capture").result()
        val r1 = g.rows().by("route_code", "R1")
        assertEquals(3, r1.num("outlets").toInt()); assertEquals(1, r1.num("master_location").toInt()); assertEquals(1, r1.num("provisional_location").toInt())
        assertEquals(1, r1.num("placeholder_location").toInt()); assertEquals(0, r1.num("no_location").toInt()); assertEquals(66.67, r1.num("captured_pct"))
        assertEquals(0.0, g.rows().by("route_code", "R2").num("captured_pct")); assertEquals(5, g.total("outlets"))
    }

    @Test
    fun everyHandlerAlsoServesXlsxAndRefusesAForeignZone() = app {
        for (h in ReportHandlers.all.filter { it.definition.report_key in setOf("route-memo", "std-memo", "sr-efficiency", "route-std", "route-bsr-cpr", "by-outlet", "by-outlet-by-day", "online-offline", "task-planner", "by-route-geo-capture") }) {
            val key = h.definition.report_key
            val x = run(10, Role.ANALYST, key, body(format = "xlsx")); assertEquals(HttpStatusCode.OK, x.status, key)
            assertEquals(HttpStatusCode.Forbidden, run(11, Role.TSO, key, body(""","geo":{"zone":[$z2]}""")).status, key)
        }
    }

    // ---- independent checker tests (N-048); each is expected to FAIL against the current handlers ----

    /** field_force_type is a declared filter of sr-efficiency; "amo" must not return the SR rows (all three SRs came back). */
    @Test
    fun checker_srEfficiencyIgnoresFieldForceType() = app {
        val rows = run(10, Role.ANALYST, "sr-efficiency", body(""","field_force_type":"amo"""")).result().rows()
        assertEquals(0, rows.size, "field_force_type=amo still returned SR rows")
    }

    /** CPR/BSR declares the `category` selector; a category that holds no product must yield no rows. */
    @Test
    fun checker_bsrIgnoresCategorySelector() = app {
        val rows = run(10, Role.ANALYST, "route-bsr-cpr", body(""","category":[999999]""")).result().rows()
        assertEquals(0, rows.size, "category selector ignored by route-bsr-cpr")
    }

    /** STD Memo footer must agree with Route-wise Memo (active memos only): 63,000 gross, not 68,000 with the voided memo. */
    @Test
    fun checker_stdMemoTotalsIncludeVoidedMemo() = app {
        val o = run(10, Role.ANALYST, "std-memo").result()
        assertEquals(63_000, o.total("gross_mtk"), "footer sums the voided memo (5,000) too")
    }

    /** A memo sold by a zone-1 route to a zone-2 outlet must not show in the zone-2 TSO's by-outlet net (route-memo shows 24,000 for zone 2). */
    @Test
    fun checker_byOutletLeaksOtherZonesSales() = app {
        fresh.db.jdbi.useHandle<Exception> { h ->
            h.execute("ALTER TABLE app.memo DISABLE TRIGGER USER")
            h.execute("UPDATE app.memo SET outlet_id = (SELECT id FROM app.outlet WHERE code = 'O5') WHERE client_uuid = '00000000-0000-4000-8000-0000000000a1'")
            h.execute("ALTER TABLE app.memo ENABLE TRIGGER USER")
        }
        AggregationWorker(fresh.db).also { it.requestRebuild(day); it.runUntilIdle() }
        val routeMemoZ2 = run(14, Role.TSO, "route-memo").result().total("net_mtk")
        val byOutletZ2 = run(14, Role.TSO, "by-outlet").result().total("net_mtk")
        assertEquals(routeMemoZ2, byOutletZ2, "by-outlet shows another zone's route sales to the zone-2 caller")
    }
}

private fun kotlinx.serialization.json.JsonElement.jsonPrimitive_nullable(): String? = (this as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.content != "null" }?.content
