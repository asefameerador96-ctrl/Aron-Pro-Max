package com.aktcl.aron.backend.sync

import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals

/** D-VENDOR-KPI-FOLLOW-14 (reconcile row 80): the memo count of a SKU is the memos with a SOLD line of it; a free-only memo counts 0 and adds no quantity. */
class SrMemoFiguresSkuMemoTest {
    private fun m() = UUID.randomUUID()

    @Test
    fun aFreeOnlyMemoIsNotAMemoOfTheSku() {
        val a = m(); val b = m(); val c = m()
        val f = SrMemoFigures.Figures(
            listOf(
                SrMemoFigures.Line(a, 1, 10, 1),   // sold
                SrMemoFigures.Line(b, 1, 0, 0),    // only a free line of SKU 1: no memo, no quantity
                SrMemoFigures.Line(b, 2, 5, 1),    // the same memo sold SKU 2
                SrMemoFigures.Line(c, 3, 0, 0),    // a SKU that only ever appears as a free line
            ),
            Instant.EPOCH,
        )
        assertEquals(mapOf(1L to (10L to 1), 2L to (5L to 1), 3L to (0L to 0)), f.bySku())
    }

    @Test
    fun theCountIsDistinctPerMemoAndStableWhenReplayed() {
        val a = m(); val b = m()
        val lines = listOf(SrMemoFigures.Line(a, 1, 4, 2), SrMemoFigures.Line(b, 1, 6, 1))
        assertEquals(mapOf(1L to (10L to 2)), SrMemoFigures.Figures(lines, Instant.EPOCH).bySku())
        assertEquals(SrMemoFigures.Figures(lines, Instant.EPOCH).bySku(), SrMemoFigures.Figures(lines, Instant.EPOCH).bySku())
    }
}
