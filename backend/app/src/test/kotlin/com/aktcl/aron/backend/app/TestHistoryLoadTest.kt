package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.analytics.RouteDayBulk
import com.aktcl.aron.backend.platform.FreshDb
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The test-history loader (D-TEST-HISTORY-01) on hand-made rows over the Mirpur fixture: totals, geo, idempotence, unknown codes, and the refused dates. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TestHistoryLoadTest {
    private lateinit var fresh: FreshDb
    private val day = LocalDate.parse("2026-10-05") // a Monday
    private val out = (1..4).map { "MIR-D-%03d".format(it) }
    private var sku = ""

    private val REPORT_TABLES = listOf(
        "fact_visit", "fact_memo", "fact_memo_line", "fact_attendance", "agg_daily_route", "agg_daily_route_sku", "agg_daily_route_brand", "agg_daily_route_segment",
        "agg_daily_route_variant", "agg_daily_outlet", "agg_daily_outlet_sku", "agg_daily_sr_efficiency", "agg_daily_route_category", "agg_daily_zone", "agg_hourly_zone",
    )

    private fun gz(s: String) = ByteArrayOutputStream().also { b -> GZIPOutputStream(b).use { it.write(s.toByteArray()) } }.toByteArray()
    private fun q(sql: String) = fresh.db.jdbi.withHandle<Long, Exception> { h -> h.createQuery(sql).mapTo(Long::class.java).one() }

    private fun files(d: LocalDate) = mapOf(
        "days-$d.tsv.gz" to "MIR-SR-D\tsr1001\t20\t4\t2\t17:30:00\n",
        // one in range and sold, one out of range and sold, one in range without a sale; the fourth outlet has a sale and no visit row
        "visits-$d.tsv.gz" to "MIR-SR-D\tsr1001\t${out[0]}\t09:00:00\t1\t23.8\t90.36\t10\t12\t100\nMIR-SR-D\tsr1001\t${out[1]}\t09:10:00\t0\t23.8\t90.36\t10\t900\t100\n" +
            "MIR-SR-D\tsr1001\t${out[2]}\t09:20:00\t1\t23.8\t90.36\t10\t15\t100\n",
        "lines-$d.tsv.gz" to "MIR-SR-D\tsr1001\t${out[0]}\t$sku\t20\t6200\t09:00:30\nMIR-SR-D\tsr1001\t${out[1]}\t$sku\t40\t6200\t09:10:30\n" +
            "MIR-SR-D\tleft01\t${out[3]}\t$sku\t10\t833\t10:00:00\nMIR-SR-D\tsr1001\tNO-SUCH\t$sku\t10\t6200\t10:01:00\n",
        "attendance-$d.tsv.gz" to "sr1001\tcheck_in\t08:40:00\t23.8\t90.36\nsr1001\tcheck_out\t18:00:00\t23.8\t90.36\n",
    )

    private fun loader(d: LocalDate, set: String = "t1", stampByTrigger: Boolean = false) =
        files(d).mapValues { gz(it.value) }.let { f -> TestHistoryLoad(fresh.db, set, { n -> f[n]?.let(::ByteArrayInputStream) }, {}, LocalDate.parse("2026-12-29"), stampByTrigger) }

    @BeforeAll
    fun setUp() {
        fresh = FreshDb.create()
        for (s in listOf("01_geography_people", "02_products", "03_outlets_and_plans", "04_dev_config_and_codes")) {
            val sql = File("../../db/seed/$s.sql").readText()
            fresh.dataSource.connection.use { c -> c.createStatement().use { it.execute(sql) } }
        }
        sku = fresh.db.jdbi.withHandle<String, Exception> { h -> h.createQuery("SELECT short_name FROM app.sku WHERE status = 'active' AND base_unit = 'stick' ORDER BY id LIMIT 1").mapTo(String::class.java).one() }
    }

    @AfterAll
    fun tearDown() = fresh.close()

    @Test
    fun `a day is loaded once, its figures reach the report tables, and unknown codes are counted`() {
        val c = loader(day).load(day)
        assertEquals(listOf(3L, 3L, 4L, 1L, 2L), listOf(c.lines, c.memos, c.visits, c.routeDays, c.attendance).map { it.toLong() }, "lines, memos, visits, route-days, attendance")
        assertEquals(mapOf("line_outlet" to 1L, "line_user" to 1L), c.unknown, "the unknown outlet is left out; the account that left falls back to the route's SR")
        assertTrue(loader(day).load(day).skipped, "the second run changes nothing")

        assertEquals(1, loader(day).aggregate(day, 2))
        val a = "FROM dw.agg_daily_route a JOIN app.route r ON r.id = a.route_id WHERE r.code = 'MIR-SR-D' AND a.business_date = DATE '$day'"
        assertEquals(3, q("SELECT active_memo_count $a"))
        assertEquals(20, q("SELECT target_outlets $a"), "the day's own target, not today's outlet count")
        assertEquals(4, q("SELECT visited_outlets $a"))
        assertEquals(2, q("SELECT geo_valid_visits $a"))
        assertEquals(60 * 6200L + 10 * 833L, q("SELECT gross_mtk $a"))
        assertEquals(70, q("SELECT sum(sold_qty_base) FROM dw.agg_daily_route_sku WHERE business_date = DATE '$day'"))
        assertEquals(0, q("SELECT count(*) FROM app.memo WHERE net_mtk % 10 <> 0 OR due_mtk <> 0"))
    }

    @Test
    fun `the set-based stamps equal the triggers' stamps, and the triggers are on again afterwards`() {
        val a = LocalDate.parse("2026-10-06"); val b = LocalDate.parse("2026-10-07")
        loader(a, "t2").load(a); loader(b, "t3", stampByTrigger = true).load(b)
        fun rows(sql: String) = fresh.db.jdbi.withHandle<List<String>, Exception> { h -> h.createQuery(sql).mapTo(String::class.java).list() }
        val ctx = "o.code || '|' || concat_ws('|', x.zone_id, x.cluster_id, x.outlet_channel, x.outlet_geo_class, x.data_origin)"
        for (t in listOf("visit", "memo")) {
            fun of(d: LocalDate) = rows("SELECT $ctx FROM app.$t x JOIN app.outlet o ON o.id = x.outlet_id WHERE x.business_date = DATE '$d' ORDER BY 1")
            assertTrue(of(a).isNotEmpty()); assertEquals(of(b), of(a), t)
        }
        fun lines(d: LocalDate) = rows("SELECT qty_base || '|' || gross_mtk || '|' || data_origin FROM app.memo_line WHERE business_date = DATE '$d' ORDER BY 1")
        assertEquals(lines(b), lines(a))
        assertEquals(0, q("SELECT count(*) FROM pg_trigger WHERE NOT tgisinternal AND tgenabled = 'D' AND tgrelid::regclass::text LIKE 'app.%'"))
    }

    @Test
    fun `route-days built together equal route-days built one by one, in every report table`() {
        val d = LocalDate.parse("2026-10-08")
        loader(d, "t4").load(d)
        fun snapshot() = REPORT_TABLES.associateWith { t ->
            fresh.db.jdbi.withHandle<List<String>, Exception> { h ->
                h.createQuery("SELECT (to_jsonb(x) - 'updated_at' - 'last_event_id')::text FROM dw.$t x WHERE x.business_date = DATE '$d' ORDER BY 1").mapTo(String::class.java).list()
            }
        }
        loader(d, "t4").aggregate(d, 1, bulk = false)
        val single = snapshot()
        val route = q("SELECT id FROM app.route WHERE code = 'MIR-SR-D'")
        assertEquals(listOf(route), fresh.db.jdbi.withHandle<List<Long>, Exception> { h -> RouteDayBulk.plain(h, d, loader(d, "t4").batchOf(d), listOf(route)) }, "the route-day is plain, so the next run builds it in bulk")
        assertEquals(emptyList(), fresh.db.jdbi.withHandle<List<Long>, Exception> { h -> RouteDayBulk.plain(h, d, loader(d, "other").batchOf(d), listOf(route)) }, "rows of another source are never built in bulk")
        loader(d, "t4").aggregate(d, 1)
        val bulk = snapshot()
        for (t in REPORT_TABLES) { assertTrue(single.getValue(t).isNotEmpty(), t); assertEquals(single[t], bulk[t], t) }
        loader(d, "t4").aggregate(d, 1, bulk = false)
        assertEquals(single, snapshot(), "and one by one again over the rows built together")
        assertEquals(0, q("SELECT count(*) FROM pg_trigger WHERE NOT tgisinternal AND tgenabled = 'D' AND tgrelid::regclass::text LIKE 'dw.%'"))
    }

    @Test
    fun `Fridays, today and future dates are refused`() {
        for (d in listOf("2026-10-02", "2026-12-29", "2027-01-04")) assertFailsWith<IllegalArgumentException>(d) { loader(LocalDate.parse(d)).load(LocalDate.parse(d)) }
        assertEquals(0, q("SELECT count(*) FROM app.visit WHERE extract(isodow FROM business_date) = 5 OR business_date >= DATE '2026-12-29'"))
    }
}
