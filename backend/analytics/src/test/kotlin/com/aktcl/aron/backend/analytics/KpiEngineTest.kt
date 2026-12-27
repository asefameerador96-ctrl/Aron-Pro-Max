package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.analytics.KpiEngine.Line
import com.aktcl.aron.backend.analytics.KpiEngine.Pair2
import com.aktcl.aron.backend.analytics.KpiEngine.Reason
import com.aktcl.aron.rules.KpiPayout.Display
import com.aktcl.aron.rules.KpiPayout.Status
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The rules of the FF-KPI module, one test per rule with its ties and its exact thresholds (docs/reports/15-ff-kpi.md). */
class KpiEngineTest {
    private val rules = KpiEngine.Rules(
        workingDays = null, leading = Pair2("marise", "black_diamond"), halveBelow = 500_000, kept = Pair2("sunmoon", "supreme"),
        minSales = mapOf("maxim" to 1L, "esse" to 1L, "avon" to 30_000L, "aris" to 20_000L), memo = Pair2("m_black_diamond", "m_marise"), cpr = KpiEngine.CprBands(5_000, 1_000, 8_000, 9_000),
    )
    private val lines = listOf(
        Line("maxim", 1_150_000), Line("avon", 300_000), Line("aris", 300_000), Line("marise", 500_000), Line("black_diamond", 500_000), Line("sunmoon", 150_000), Line("supreme", 150_000), Line("esse", 0),
    )
    private val strong = mapOf("maxim" to 900_000L, "avon" to 30_000L, "aris" to 20_000L, "marise" to 600_000L, "black_diamond" to 599_999L, "sunmoon" to 10L, "supreme" to 9L, "esse" to 1L)

    private fun decide(sales: Map<String, Long>, territory: Long = sales.values.sum()) = KpiEngine.salesDecisions(rules, lines, sales, territory).associateBy { it.key }
    private fun Map<String, KpiEngine.Decision>.show(k: String) = getValue(k).let { Triple(it.reason, it.amountMtk, it.bonusMtk) }

    @Test fun everyBrandAtItsExactThresholdIsEligible() {
        val d = decide(strong)
        assertEquals(Triple(Reason.ELIGIBLE, 1_150_000L, 0L), d.show("maxim")); assertEquals(Triple(Reason.ELIGIBLE, 300_000L, 0L), d.show("avon")); assertEquals(Triple(Reason.ELIGIBLE, 300_000L, 0L), d.show("aris"))
        assertEquals(Triple(Reason.LEADING, 500_000L, 0L), d.show("marise")); assertEquals(Triple(Reason.REMOVED, 0L, 0L), d.show("black_diamond"))
        assertEquals(Triple(Reason.ELIGIBLE, 150_000L, 0L), d.show("sunmoon")); assertEquals(Triple(Reason.REMOVED, 0L, 0L), d.show("supreme")); assertEquals(Triple(Reason.ELIGIBLE, 0L, 0L), d.show("esse"))
        assertEquals(2_400_000L, d.values.sumOf { it.amountMtk })
    }

    @Test fun oneBelowTheThresholdGivesTheAmountToTheLeadingBrand() {
        val d = decide(strong + mapOf("avon" to 29_999L, "aris" to 19_999L))
        assertEquals(Triple(Reason.NOT_ELIGIBLE, 0L, 0L), d.show("avon")); assertEquals(Triple(Reason.NOT_ELIGIBLE, 0L, 0L), d.show("aris"))
        assertEquals(Triple(Reason.LEADING, 1_100_000L, 600_000L), d.show("marise"))
        assertEquals(2_400_000L, d.values.sumOf { it.amountMtk })
    }

    @Test fun theLeadingTieGoesToMariseAlsoAtZero() {
        assertEquals(Reason.LEADING, decide(strong + ("black_diamond" to 600_000L)).getValue("marise").reason)
        val zero = decide(strong + mapOf("marise" to 0L, "black_diamond" to 0L))
        assertEquals(Triple(Reason.HALVED, 250_000L, 0L), zero.show("marise")); assertEquals(Reason.REMOVED, zero.getValue("black_diamond").reason)
        val bd = decide(strong + ("black_diamond" to 600_001L))
        assertEquals(Triple(Reason.LEADING, 500_000L, 0L), bd.show("black_diamond")); assertEquals(Triple(Reason.REMOVED, 0L, 0L), bd.show("marise"))
    }

    @Test fun theLeadingBrandIsHalvedOnlyBelowTheLimitAndKeepsTheWholeBonus() {
        assertEquals(Triple(Reason.LEADING, 500_000L, 0L), decide(strong + mapOf("marise" to 500_000L, "black_diamond" to 0L)).show("marise"))
        assertEquals(Triple(Reason.HALVED, 250_000L, 0L), decide(strong + mapOf("marise" to 499_999L, "black_diamond" to 0L)).show("marise"))
        assertEquals(Triple(Reason.HALVED, 550_000L, 300_000L), decide(strong + mapOf("marise" to 499_999L, "black_diamond" to 0L, "avon" to 0L)).show("marise"))
        assertEquals(262_000L, KpiEngine.halve(525_000)); assertEquals(0L, KpiEngine.halve(1_000))
    }

    @Test fun ofSunmoonAndSupremeTheHigherStaysAndATieKeepsSunmoon() {
        assertEquals(Reason.REMOVED, decide(strong + mapOf("sunmoon" to 9L, "supreme" to 10L)).getValue("sunmoon").reason)
        assertEquals(Triple(Reason.ELIGIBLE, 150_000L, 0L), decide(strong + mapOf("sunmoon" to 9L, "supreme" to 10L)).show("supreme"))
        assertEquals(Reason.ELIGIBLE, decide(strong + mapOf("sunmoon" to 10L, "supreme" to 10L)).getValue("sunmoon").reason)
        val none = decide(strong + mapOf("sunmoon" to 0L, "supreme" to 0L))
        assertEquals(Triple(Reason.NOT_ELIGIBLE, 0L, 0L), none.show("sunmoon")); assertEquals(Reason.REMOVED, none.getValue("supreme").reason)
        assertEquals(150_000L, none.getValue("marise").bonusMtk)
    }

    @Test fun maximAndEsseNeedAnySaleAndANewLineToo() {
        val d = decide(strong + mapOf("maxim" to 0L, "esse" to 0L))
        assertEquals(Reason.NOT_ELIGIBLE, d.getValue("maxim").reason); assertEquals(Reason.NOT_ELIGIBLE, d.getValue("esse").reason); assertEquals(1_150_000L, d.getValue("marise").bonusMtk)
        assertEquals(Reason.NOT_ELIGIBLE, KpiEngine.salesDecisions(rules, listOf(Line("other", 100_000)), emptyMap(), 5).single().reason)
    }

    @Test fun aTerritoryWithoutCigaretteSalesHasNoCigaretteKpi() {
        assertEquals(setOf(Reason.REMOVED), decide(emptyMap(), 0).values.map { it.reason }.toSet())
    }

    @Test fun theMemoTieGoesToBlackDiamondAndNothingIsHalvedOrMoved() {
        val memo = listOf(Line("m_maxim", 1_100_000), Line("m_avon", 350_000), Line("m_aris", 350_000), Line("m_marise", 600_000), Line("m_black_diamond", 600_000))
        fun carrier(marise: Long, bd: Long) = KpiEngine.memoDecisions(rules, memo, mapOf("m_marise" to marise, "m_black_diamond" to bd)).filter { it.amountMtk == 600_000L }.map { it.key }
        assertEquals(listOf("m_black_diamond"), carrier(10, 10)); assertEquals(listOf("m_black_diamond"), carrier(0, 0)); assertEquals(listOf("m_marise"), carrier(11, 10)); assertEquals(listOf("m_black_diamond"), carrier(10, 11))
        val all = KpiEngine.memoDecisions(rules, memo, emptyMap())
        assertEquals(2_400_000L, all.sumOf { it.amountMtk }); assertEquals(5, all.count { it.shown }); assertEquals(0L, all.sumOf { it.bonusMtk })
    }

    @Test fun theCprTargetFollowsTheBandsWithTheirEdges() {
        fun t(bp: Int) = KpiEngine.cprTargetBp(bp, rules.cpr)
        assertEquals(5_000, t(0)); assertEquals(5_000, t(4_999)); assertEquals(5_500, t(5_000)); assertEquals(8_800, t(8_000)); assertEquals(8_001, t(8_001)); assertEquals(9_000, t(9_000)); assertEquals(9_000, t(9_001))
        assertEquals(7_333, t(6_666)); assertEquals(5_506, t(5_005))   // 73.326 is 73.33 and 55.055 is 55.06: half up
        assertEquals(6_667, KpiEngine.cprBp(2, 3)); assertEquals(0, KpiEngine.cprBp(0, 10)); assertNull(KpiEngine.cprBp(0, 0))
    }

    @Test fun theCprExampleOfTheOwnerPays572Point75() {
        val r = KpiEngine.line(7_333, 7_000, 600_000, 9_000, 12_000, 26, 10, true, Display.RAW)
        assertEquals(9_546L, r.printedBp); assertEquals(572_750L, r.earnedMtk); assertNull(r.projectionMilli)
        assertEquals(0L, KpiEngine.line(10_000, 8_999, 600_000, 9_000, 12_000, 26, 10, true, Display.RAW).earnedMtk)
        assertEquals(540_000L, KpiEngine.line(10_000, 9_000, 600_000, 9_000, 12_000, 26, 10, true, Display.RAW).earnedMtk)
        assertEquals(720_000L, KpiEngine.line(5_000, 6_000, 600_000, 9_000, 12_000, 26, 10, true, Display.RAW).earnedMtk)
        assertEquals(720_000L, KpiEngine.line(5_000, 9_000, 600_000, 9_000, 12_000, 26, 10, true, Display.RAW).earnedMtk)
        assertEquals(18_000L, KpiEngine.line(5_000, 9_000, 600_000, 9_000, 12_000, 26, 10, true, Display.RAW).printedBp)
    }

    @Test fun aSaleLinePaysOnTheProjectionWithItsFloorAndCap() {
        fun sale(target: Long, actual: Long, days: Int = 13) = KpiEngine.line(target, actual, 300_000, 8_950, 12_000, 26, days, false, Display.EFFECTIVE)
        val at = sale(2_000, 895)
        assertEquals(1_790_000L, at.projectionMilli); assertEquals(8_950L, at.printedBp); assertEquals(268_500L, at.earnedMtk)
        assertEquals(0L, sale(20_000, 8_949).earnedMtk); assertEquals(0L, sale(20_000, 8_949).printedBp); assertEquals(8_949L, sale(20_000, 8_949).rawBp)
        assertEquals(360_000L, sale(2_000, 1_200).earnedMtk); assertEquals(360_000L, sale(2_000, 5_000).earnedMtk); assertEquals(12_000L, sale(2_000, 5_000).printedBp)
        assertEquals(Status.NOT_STARTED, sale(2_000, 0, 0).status); assertEquals(0L, sale(2_000, 0, 0).projectionMilli)
        assertEquals(Status.NO_TARGET, sale(0, 500).status); assertEquals(0L, sale(0, 500).earnedMtk)
    }

    @Test fun theDaysWorkedNeverPassTheWorkingDays() {
        assertEquals(26, rules.daysTotal); assertEquals(24, rules.copy(workingDays = 24).daysTotal)
        assertEquals(26, KpiEngine.daysElapsed(27, 26)); assertEquals(0, KpiEngine.daysElapsed(0, 26)); assertEquals(9, KpiEngine.daysElapsed(9, 26))
    }
}
