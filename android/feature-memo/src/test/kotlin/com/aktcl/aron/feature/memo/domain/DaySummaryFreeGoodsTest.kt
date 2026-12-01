package com.aktcl.aron.feature.memo.domain

import org.junit.Assert.assertEquals
import org.junit.Test

/** D-OWNER-PROMO-01: the day summary counts SALE lines only (as the Sales Submit table and the server do); the free goods of an offer come off the return, and every identity still holds. */
class DaySummaryFreeGoodsTest {
    private val price = 8_000L
    private val skus = mapOf(100L to SummarySku(100, "cigarette"))

    /** 45 sticks bought, 4 given free: gross counts the free line, the free_goods row offsets it, the net is the bought goods only. */
    private val memo = SummaryMemo(
        "m1", null,
        listOf(SummaryLine(100, 45, 45 * price), SummaryLine(100, 4, 4 * price, "promo_free")),
        listOf(SummaryDiscount(100, 4 * price, "free_goods")),
        0, 45 * price,
    )

    @Test fun soldValueAndDiscountAreTheSaleLinesAndTheFreeGoodsComeOffTheReturn() {
        val s = DaySummaryCalculator.compute(listOf(memo), skus, issuedBase = mapOf(100L to 100L))
        val row = s.skus.single()
        assertEquals(45L, row.qtyBase)
        assertEquals(45 * price, row.valueMtk)
        assertEquals(0L, row.discountMtk)
        assertEquals(100L - 45L - 4L, row.returnQtyBase)
        assertEquals(1, row.memoCount)
        assertEquals(45 * price, s.grossMtk)
        assertEquals(45 * price, s.grandTotalMtk)
        assertEquals("gross minus net: the free goods cancel", 0L, s.discountAndOthersMtk)
    }

    @Test fun aMemoWithoutFreeGoodsIsUnchanged() {
        val plain = SummaryMemo("m2", null, listOf(SummaryLine(100, 10, 10 * price)), emptyList(), 0, 10 * price)
        val s = DaySummaryCalculator.compute(listOf(plain), skus, issuedBase = mapOf(100L to 30L))
        assertEquals(10L, s.skus.single().qtyBase); assertEquals(20L, s.skus.single().returnQtyBase); assertEquals(10 * price, s.grossMtk)
    }
}
