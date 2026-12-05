package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.FreshDb
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import java.sql.Connection
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * D-SCALE-02 (scale audit finding 4, V0410) on real PostgreSQL: a date range on `dw.v_sr_efficiency_day` (the read of the thirteen SR Efficiency sheets)
 * reaches the visit and memo scans. Before V0410 the view's `ca` and `ma` CTEs were read twice, so PostgreSQL materialised them and aggregated every
 * visit and memo of the whole history before the range applied. The figures of the view are pinned by `SrAirReportsTest`; this class pins the plan.
 */
class SrEfficiencyViewPlanTest {
    private lateinit var fresh: FreshDb
    private lateinit var conn: Connection

    @BeforeEach
    fun setUp() { fresh = FreshDb.create(); conn = fresh.dataSource.connection }

    @AfterEach
    fun tearDown() { conn.close(); fresh.close() }

    private fun plan(sql: String): String = conn.createStatement().use { s ->
        s.executeQuery("EXPLAIN (COSTS OFF) $sql").use { rs -> buildList { while (rs.next()) add(rs.getString(1)) }.joinToString("\n") }
    }

    @Test
    fun aDateRangeOnTheViewPrunesTheVisitAndMemoScansToTheMonthsOfTheRange() {
        val reads = listOf(
            "SELECT * FROM dw.v_sr_efficiency_day e WHERE e.business_date BETWEEN DATE '2026-10-04' AND DATE '2026-10-08'",
            "SELECT e.user_id, sum(e.successful_calls) FROM dw.v_sr_efficiency_day e WHERE e.business_date BETWEEN DATE '2026-10-04' AND DATE '2026-10-08' AND e.route_id = 1 GROUP BY 1",
        )
        // A monthly partition of the visit or memo tables (the source tables or their facts, whichever the dw views read), by its name in the plan.
        val month = Regex("\\b(?:fact_)?(?:visit|memo)_y(\\d{4}m\\d{2})")
        for (sql in reads) {
            val p = plan(sql)
            assertTrue("CTE Scan" !in p, "a materialised CTE sits in the plan of: $sql\n$p")
            val months = month.findAll(p).map { it.groupValues[1] }.toSet()
            assertTrue(months == setOf("2026m10"), "the visit and memo scans should read October 2026 only, but read $months in the plan of: $sql\n$p")
        }
    }
}
