package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.platform.audience.AudienceEval
import com.aktcl.aron.backend.platform.audience.AudienceMeasures
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * What the audience tests sell (lane audience-rules), written straight into `dw.agg_daily_outlet_sku` for products of their own, so no other row of the seed counts:
 *  - brand 1 holds SKU 1 (stick); brand 2 holds SKU 3 (stick) and SKU 4 (piece), so a rule over brand 2 mixes units;
 *  - outlet [a] bought 10 of SKU 1 in each of the three months before [asOf] (the last month as two days of 4 and 6) and 7 of SKU 3 in the last month;
 *  - outlet [b] bought 5 three months back, nothing two months back and 30 in the last month, and 100 inside the as-of month (outside every window);
 *  - a closed outlet bought 50 in each month; it is never a member.
 * Every date is derived from the world clock.
 */
class AudienceFixture(val world: TsoWorld) {
    val asOf: LocalDate = AudienceEval.asOfMonth(world.clock.now())
    val a: Long
    val b: Long
    val closed: Long
    val routeOfA: Long
    val brand1: Long
    val brand2: Long
    val sku1: Long
    val sku3: Long
    val sku4: Long

    init {
        with(world) {
            val two = longs("SELECT id FROM app.outlet WHERE status = 'active' AND route_id IS NOT NULL ORDER BY id LIMIT 2")
            a = two[0]; b = two[1]
            routeOfA = one("SELECT route_id FROM app.outlet WHERE id = $a")
            exec("INSERT INTO app.outlet (code, name, owner_name, zone_id, route_id, cluster_id, channel, status) SELECT 'AUD-CLOSED', 'Closed outlet', 'Owner', zone_id, route_id, cluster_id, channel, 'closed' FROM app.outlet WHERE id = $a")
            closed = one("SELECT id FROM app.outlet WHERE code = 'AUD-CLOSED'")
            exec("INSERT INTO app.product_node (level, code, name) VALUES ('category', 'C-AUD', 'Audience category')")
            exec("INSERT INTO app.product_node (level, parent_id, code, name) SELECT 'segment', id, 'S-AUD', 'Audience segment' FROM app.product_node WHERE code = 'C-AUD'")
            for (n in listOf("1", "2")) {
                exec("INSERT INTO app.product_node (level, parent_id, code, name) SELECT 'brand', id, 'B-AUD$n', 'Audience brand $n' FROM app.product_node WHERE code = 'S-AUD'")
                exec("INSERT INTO app.product_node (level, parent_id, code, name) SELECT 'variant', id, 'V-AUD$n', 'Audience variant $n' FROM app.product_node WHERE code = 'B-AUD$n'")
            }
            fun sku(code: String, variant: String, category: String, unit: String, perPack: Int): Long {
                exec("INSERT INTO app.sku (code, variant_id, category_code, name, short_name, base_unit, base_per_pack, entry_unit_default, report_unit) SELECT '$code', id, '$category', 'Sku $code', '$code', '$unit', $perPack, '$unit', '$unit' FROM app.product_node WHERE code = '$variant'")
                return one("SELECT id FROM app.sku WHERE code = '$code'")
            }
            sku1 = sku("AUD1", "V-AUD1", "cigarette", "stick", 20)
            sku3 = sku("AUD3", "V-AUD2", "cigarette", "stick", 20)
            sku4 = sku("AUD4", "V-AUD2", "lighter", "piece", 1)
            brand1 = one("SELECT id FROM app.product_node WHERE code = 'B-AUD1'")
            brand2 = one("SELECT id FROM app.product_node WHERE code = 'B-AUD2'")
        }
        val m1 = asOf.minusMonths(1); val m2 = asOf.minusMonths(2); val m3 = asOf.minusMonths(3)
        sold(a, sku1, m1.plusDays(2), 4); sold(a, sku1, m1.plusDays(9), 6); sold(a, sku1, m2.plusDays(4), 10); sold(a, sku1, m3, 10)
        sold(a, sku3, m1.plusDays(5), 7); sold(a, sku4, m1.plusDays(5), 2)
        sold(b, sku1, m3.plusDays(1), 5); sold(b, sku1, asOf.minusDays(1), 30); sold(b, sku1, asOf, 100)
        for (m in listOf(m1, m2, m3)) sold(closed, sku1, m.plusDays(3), 50)
    }

    fun sold(outlet: Long, sku: Long, day: LocalDate, qty: Int) =
        world.exec("INSERT INTO dw.agg_daily_outlet_sku (business_date, outlet_id, route_id, sku_id, sold_qty_base, memo_count) SELECT DATE '$day', id, route_id, $sku, $qty, 1 FROM app.outlet WHERE id = $outlet")

    fun leaf(measure: String, id: Long, mode: String, threshold: Long) = AudienceMeasures.Leaf(measure, listOf(id), mode, threshold)

    /** Inserts a published audience version as the API would have (the tables are insert-only) and returns its id. */
    fun version(key: String, tree: AudienceMeasures.Tree, lookback: Int, createdAt: java.time.Instant): Long {
        world.exec("INSERT INTO app.audience_def (def_key) VALUES ('$key')")
        return world.one(
            "INSERT INTO app.audience_def_version (audience_def_id, version, label_en, tree, lookback_months, content_sha256, change_reason, request_uuid, created_at) " +
                "SELECT id, 1, 'Audience $key', CAST('${tree.toJson()}' AS jsonb), $lookback, sha256(''::bytea), 'Seeded by the test', CAST('${UUID.randomUUID()}' AS uuid), TIMESTAMPTZ '$createdAt' " +
                "FROM app.audience_def WHERE def_key = '$key' RETURNING id",
        )
    }
}

/**
 * Lane audience-rules: [AudienceEval], the one evaluation the preview, the write and the materialise job share, against a real database: both modes, a month with no sale
 * counts as 0, the window ends before the as-of month, a closed outlet is never a member, every leaf must hold, mixed units carry no member, the member count is of all members
 * while the list is capped, and the watermark is the projector's freshness row.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AudienceEvalTest {
    private val repoRoot = File(System.getProperty("aron.repoRoot") ?: "../..")
    private lateinit var world: TsoWorld
    private lateinit var fx: AudienceFixture

    @BeforeAll fun setUp() { world = TsoWorld(repoRoot); fx = AudienceFixture(world) }
    @AfterAll fun tearDown() = world.close()

    private fun eval(limit: Int, vararg leaves: AudienceMeasures.Leaf, n: Int = 3): AudienceEval.Result =
        world.fresh.db.jdbi.withHandle<AudienceEval.Result, Exception> { h -> AudienceEval.evaluate(h, AudienceMeasures.Tree(leaves.toList()), n, fx.asOf, limit) }

    private fun AudienceEval.Member.months(i: Int = 0) = evidence.getValue("leaves").jsonArray[i].jsonObject.getValue("months").jsonArray.map { it.jsonPrimitive.content.toLong() }
    private fun AudienceEval.Member.total(i: Int = 0) = evidence.getValue("leaves").jsonArray[i].jsonObject.getValue("total").jsonPrimitive.content.toLong()

    @Test
    fun everyMonthNeedsTheThresholdInEachMonthAndAMonthWithNoSaleCountsAsZero() {
        val r = eval(100, fx.leaf(AudienceMeasures.BRAND_QTY, fx.brand1, AudienceMeasures.EVERY_MONTH, 10))
        assertFalse(r.mixedUnits)
        assertEquals(listOf(fx.a), r.members.map { it.outletId }, "b missed a month; the closed outlet is never a member")
        assertEquals(1, r.memberCount)
        assertEquals(listOf(10L, 10L, 10L), r.members.single().months()); assertEquals(30L, r.members.single().total())
        assertEquals(world.one("SELECT count(*) FROM app.outlet WHERE status = 'active'").toInt(), r.evaluated)
        assertTrue(r.membersSha.contentEquals(AudienceEval.sha256OfIds(listOf(fx.a))))
        // One more in each month and nobody qualifies; over the last month alone b does (30) and a does too (4 + 6).
        assertTrue(eval(100, fx.leaf(AudienceMeasures.BRAND_QTY, fx.brand1, AudienceMeasures.EVERY_MONTH, 11)).members.isEmpty())
        assertEquals(listOf(fx.a, fx.b), eval(100, fx.leaf(AudienceMeasures.BRAND_QTY, fx.brand1, AudienceMeasures.EVERY_MONTH, 10), n = 1).members.map { it.outletId })
    }

    @Test
    fun totalAddsTheWindowUpAndNothingOfTheAsOfMonthCounts() {
        val r = eval(100, fx.leaf(AudienceMeasures.SKU_QTY, fx.sku1, AudienceMeasures.TOTAL, 30))
        assertEquals(listOf(fx.a, fx.b), r.members.map { it.outletId })
        val b = r.members.single { it.outletId == fx.b }
        assertEquals(listOf(5L, 0L, 30L), b.months(), "oldest month first; the 100 sold inside the as-of month is outside the window"); assertEquals(35L, b.total())
        assertTrue(eval(100, fx.leaf(AudienceMeasures.SKU_QTY, fx.sku1, AudienceMeasures.TOTAL, 36)).members.isEmpty())
        // The list is capped, the count is of every member, and the hash is of the list.
        val capped = eval(1, fx.leaf(AudienceMeasures.SKU_QTY, fx.sku1, AudienceMeasures.TOTAL, 30))
        assertEquals(listOf(fx.a), capped.members.map { it.outletId }); assertEquals(2, capped.memberCount)
    }

    @Test
    fun everyLeafMustHoldAndMixedUnitsCarryNoMember() {
        val both = eval(100, fx.leaf(AudienceMeasures.SKU_QTY, fx.sku1, AudienceMeasures.TOTAL, 30), fx.leaf(AudienceMeasures.SKU_QTY, fx.sku3, AudienceMeasures.TOTAL, 1))
        assertEquals(listOf(fx.a), both.members.map { it.outletId }, "b bought nothing of the second SKU")
        assertEquals(listOf(0L, 0L, 7L), both.members.single().months(1)); assertEquals(30L, both.members.single().total(0))
        // Brand 2 holds a stick SKU and a piece SKU that both sold in the window: the sum has no unit, so there is no member.
        val mixed = eval(100, fx.leaf(AudienceMeasures.BRAND_QTY, fx.brand2, AudienceMeasures.TOTAL, 1))
        assertTrue(mixed.mixedUnits); assertTrue(mixed.members.isEmpty()); assertEquals(0, mixed.memberCount)
        assertTrue(mixed.membersSha.contentEquals(AudienceEval.sha256OfIds(emptyList())))
        assertFalse(eval(100, fx.leaf(AudienceMeasures.SKU_QTY, fx.sku3, AudienceMeasures.TOTAL, 1)).mixedUnits)
    }

    @Test
    fun theAsOfMonthTurnsOnDayTwoAtTwoInDhakaAndTheWatermarkIsTheFreshnessRow() {
        val dhaka = ZoneOffset.ofHours(6)
        val first = fx.asOf
        assertEquals(first.minusMonths(1), AudienceEval.asOfMonth(first.plusDays(1).atTime(1, 59).toInstant(dhaka)), "the last day of the previous month is not aggregated yet")
        assertEquals(first, AudienceEval.asOfMonth(first.plusDays(1).atTime(2, 0).toInstant(dhaka)))
        assertEquals(first.minusMonths(3), AudienceEval.windowFrom(first, 3))
        val at = world.clock.now().minusSeconds(600)
        world.exec("INSERT INTO dw.summary_freshness (table_name, last_updated_at, last_event_id) VALUES ('agg_daily_outlet_sku', TIMESTAMPTZ '$at', 0) ON CONFLICT (table_name) DO UPDATE SET last_updated_at = EXCLUDED.last_updated_at")
        assertEquals(at, world.fresh.db.jdbi.withHandle<java.time.Instant?, Exception> { h -> AudienceEval.watermark(h) })
    }
}
