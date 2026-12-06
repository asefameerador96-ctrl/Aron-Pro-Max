package com.aktcl.aron.feature.memo.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HomeKpiTest {
    private val skus = mapOf(103L to SummarySku(103, "lighter"), 105L to SummarySku(105, "match"), 106L to SummarySku(106, "match"))

    @Test fun sixOfSixtyIsTenPercentAndNothingPlannedIsNull() {
        assertEquals(1000, KpiStripBuilder.strikeRateHundredths(6, 60))
        assertEquals(3333, KpiStripBuilder.strikeRateHundredths(1, 3))
        assertEquals(6666, KpiStripBuilder.strikeRateHundredths(2, 3)) // cut, not rounded (vendor rule, D-OWNER-FOLLOW-APSIS-01)
        assertNull(KpiStripBuilder.strikeRateHundredths(0, 0))
        assertEquals(9999, KpiStripBuilder.strikeRateHundredths(19_999, 20_000)) // never rounds up to 100 %
    }

    @Test fun strikeRateCountsSoldOutletsNotVisitedAndPrintsTheWholePercentCut() {
        // 39 visited, 30 sold, 70 planned: 30/70 = 42.85 -> 42 %; the old visited/planned figure (55 %) is gone.
        val k = KpiStripBuilder.build(70, 39, 30, emptyMap(), emptyMap(), emptyMap()) { "" }
        assertEquals(4285, k.strikeRateHundredths); assertEquals(9, k.noSaleOutlets)
        assertEquals("42", com.aktcl.aron.feature.memo.ui.percentText(k.strikeRateHundredths))
        // vendor example: 39 successful calls of 70 target outlets is 55 %
        assertEquals("55", com.aktcl.aron.feature.memo.ui.percentText(KpiStripBuilder.strikeRateHundredths(39, 70)))
    }

    @Test fun issueAndStockTotalsAreOneBaseUnitFigureEach() {
        val k = KpiStripBuilder.build(70, 39, 30, mapOf(103L to 400L), mapOf(103L to 25L), skus, issueTotalBase = 12_148, currentTotalBase = 10_621) { "piece" }
        assertEquals(12_148L, k.issueTotalBase); assertEquals(10_621L, k.currentTotalBase)
    }

    @Test fun aZeroSaleIsACallNotAStrike() {
        val k = KpiStripBuilder.build(10, 4, 0, emptyMap(), emptyMap(), emptyMap()) { "" }
        assertEquals(0, k.strikeRateHundredths); assertEquals(4, k.noSaleOutlets)
    }

    @Test fun stripFromSeededDay() {
        val k = KpiStripBuilder.build(60, 6, 6, mapOf(103L to 400L, 105L to 200L, 106L to 200L), mapOf(103L to 25L, 105L to 197L, 106L to 197L), skus) { if (it == "match") "dozen" else "piece" }
        assertEquals(54, k.nonVisitOutlets); assertEquals(0, k.noSaleOutlets); assertEquals(1000, k.strikeRateHundredths) // 6 sold of 60
        assertEquals(KpiCategory("lighter", 400, 25, "piece"), k.categories[0]); assertEquals(KpiCategory("match", 400, 394, "dozen"), k.categories[1])
    }

    private fun memo(id: String, lines: List<MemoItem>, discounts: List<MemoDiscountItem>, qc: List<MemoQcItem>, net: Long, drp: Long = 0, offer: Long = 0, qcTotal: Long = 0, sup: String? = null) =
        StoredMemo(id, id, 1, "2026-10-05", "t", sup, lines, discounts, qc, lines.sumOf { it.grossMtk }, offer, drp, qcTotal, net, net, 0)

    @Test fun moneyCardsGiveTheSeededTotals() {
        val aster = memo("a", listOf(MemoItem(103, 375, 12_500, 4_687_500)), listOf(MemoDiscountItem(103, 35, 437_500, "offer")), emptyList(), 4_250_000, offer = 437_500)
        val fb = memo("b", listOf(MemoItem(105, 3, 28_000, 84_000)), emptyList(), emptyList(), 84_000)
        val sl = memo("c", listOf(MemoItem(106, 3, 19_000, 57_000)), emptyList(), emptyList(), 57_000)
        val m = HomeMoneyBuilder.build(listOf(aster, fb, sl), skus)
        assertEquals(4_828_500, m.grossMtk); assertEquals(437_500, m.totalDiscountMtk); assertEquals(4_391_000, m.grandTotalMtk)
        assertEquals(MoneyCategory("lighter", 4_687_500, 437_500, 0, 0, 4_250_000), m.categories[0])
        assertEquals(MoneyCategory("match", 141_000, 0, 0, 0, 141_000), m.categories[1])
    }

    @Test fun drpAndQcAppearInTheirOwnLinesAndAnEditIsCountedOnce() {
        val old = memo("o", listOf(MemoItem(105, 10, 28_000, 280_000)), emptyList(), emptyList(), 280_000)
        val new = memo("n", listOf(MemoItem(105, 10, 28_000, 280_000)), listOf(MemoDiscountItem(105, 1, 28_000, "drp")), listOf(MemoQcItem(105, 1, 14_000)), 238_000, drp = 28_000, qcTotal = 14_000, sup = "o")
        val m = HomeMoneyBuilder.build(listOf(old, new), skus)
        assertEquals(280_000, m.grossMtk); assertEquals(28_000, m.drpDiscountMtk); assertEquals(14_000, m.totalQcMtk); assertEquals(238_000, m.grandTotalMtk)
        assertEquals(MoneyCategory("match", 280_000, 0, 28_000, 14_000, 238_000), m.categories.single())
    }
}

class JourneyTest {
    @org.junit.Test fun statusesAndCountsMatchTheKpiStrip() {
        val planned = (1L..5L).map { PlannedOutlet(it, "o$it", it.toInt()) }
        val visits = listOf(JourneyVisit(1, "sold"), JourneyVisit(2, "closed"), JourneyVisit(3, "abandoned"), JourneyVisit(1, "refused"))
        val j = JourneyBuilder.build(planned, visits)
        org.junit.Assert.assertEquals(listOf(JourneyStatus.Sold, JourneyStatus.Visited, JourneyStatus.NotVisited, JourneyStatus.NotVisited, JourneyStatus.NotVisited), j.rows.map { it.status })
        org.junit.Assert.assertEquals(Triple(2, 1, 3), Triple(j.visited, j.sold, j.notVisited))
        val k = KpiStripBuilder.build(5, j.visited, j.sold, emptyMap(), emptyMap(), emptyMap()) { "" }
        org.junit.Assert.assertEquals(j.notVisited, k.nonVisitOutlets); org.junit.Assert.assertEquals(j.visited - j.sold, k.noSaleOutlets)
    }
    @org.junit.Test fun anOutletOutsideTheRouteIsNotListed() {
        val j = JourneyBuilder.build(listOf(PlannedOutlet(1, "a", 1)), listOf(JourneyVisit(99, "sold")))
        org.junit.Assert.assertEquals(JourneyStatus.NotVisited, j.rows.single().status)
    }
}
