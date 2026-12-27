package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.backend.masterdata.TargetEngine.History
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TargetEngineTest {
    private fun h(sales: List<Long>, memos: List<Long> = listOf(0, 0, 0)) = History(sales, memos)

    @Test
    fun `a small territory worked by hand`() {
        // Averages 200, 100, 0: total 300. Target 1000: 666.67, 333.33, 0. The remainder of 1 goes to the largest route.
        val cells = TargetEngine.variant(
            listOf(h(listOf(100, 200, 300), listOf(40, 50, 45)), h(listOf(150, 0, 150), listOf(10, 20, 5)), h(listOf(0, 0, 0))),
            listOf(1000, 1000, 1000), 1000,
        )
        assertEquals(listOf("200", "100", "0"), cells.map { it.avg.stripTrailingZeros().toPlainString() })
        assertEquals(listOf("0.67", "0.33", "0.00"), cells.map { it.cont.setScale(2, RoundingMode.HALF_EVEN).toPlainString() })
        assertEquals(listOf<Long?>(667, 333, 0), cells.map { it.prefilled })
        assertEquals(listOf(55L, 22L, 0L), cells.map { it.memoTarget })
    }

    @Test
    fun `a missing month counts as zero`() = assertEquals(0, BigDecimal(30).compareTo(TargetEngine.average(h(listOf(90, 0, 0)))))

    @Test
    fun `a territory that sold nothing has no contribution and no share`() {
        val cells = TargetEngine.variant(listOf(h(listOf(0, 0, 0)), h(listOf(0, 0, 0))), listOf(10, 10), 500)
        assertEquals(listOf(0, 0), cells.map { it.cont.signum() })
        assertEquals(listOf<Long?>(0, 0), cells.map { it.prefilled })
    }

    @Test
    fun `no target from the level above leaves the prefilled column empty`() =
        TargetEngine.variant(listOf(h(listOf(1, 2, 3))), listOf(10), null).forEach { assertNull(it.prefilled) }

    @Test
    fun `the routes always add up to the territory target`() {
        val sums = listOf(7L, 7L, 7L, 1L, 0L, 999_999_999L)
        for (target in listOf(0L, 1L, 2L, 5L, 100L, 1_000_000_000L)) assertEquals(target, TargetEngine.prefill(sums, target).sumOf { it!! })
        assertEquals(listOf<Long?>(4, 3, 3), TargetEngine.prefill(listOf(5, 5, 5), 10), "the first of equal routes takes the remainder")
    }

    @Test
    fun `memo target is the highest month plus the uplift, half to even`() {
        assertEquals(110, TargetEngine.memoTarget(listOf(100, 90, 80), 10_000))
        assertEquals(16, TargetEngine.memoTarget(listOf(15, 0, 0), 10_000), "16.5 rounds to the even 16")
        assertEquals(28, TargetEngine.memoTarget(listOf(0, 25, 0), 10_000), "27.5 rounds to the even 28")
        assertEquals(100, TargetEngine.memoTarget(listOf(100, 90, 80), 10_000, upliftPct = 0))
    }

    @Test
    fun `memo target never passes the cap of the planned visits`() {
        assertEquals(90, TargetEngine.memoTarget(listOf(100, 90, 80), 100))
        assertEquals(100, TargetEngine.memoTarget(listOf(100, 90, 80), 100, capPct = 100))
        assertEquals(0, TargetEngine.memoTarget(listOf(100, 90, 80), 0))
        assertEquals(22, TargetEngine.memoTarget(listOf(100, 0, 0), 25), "22.5 rounds to the even 22")
    }

    @Test
    fun `visit days follow the mask, never a Friday or a holiday`() {
        // December 2026: 1 is a Tuesday; four Fridays (4, 11, 18, 25), so 27 working days.
        val m = YearMonth.of(2026, 12)
        assertEquals(27, TargetEngine.visitDays(127, m))
        assertEquals(26, TargetEngine.visitDays(127, m, setOf(LocalDate.of(2026, 12, 16))))
        assertEquals(4, TargetEngine.visitDays(1, m), "Saturdays 5, 12, 19, 26")
        assertEquals(0, TargetEngine.visitDays(64, m), "a Friday-only mask has no visit day")
        assertEquals(13, TargetEngine.visitDays(21, m), "Saturday 4, Monday 4, Wednesday 5")
    }
}
