package com.aktcl.aron.rules

import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

/**
 * The SR KPI payout rule against the owner's numbers (rulings 2026-12-04 sections 4 and 4a; lane kpi-payout). Every vector is the mid-month sample:
 * 30 days, 15 elapsed, threshold 80 %, cap 120 %. The people are SR-A, SR-B and SR-C: no name and no row of the owner's workbook is in the repo.
 */
class KpiPayoutTest {
    private val eff = KpiPayout.Display.EFFECTIVE
    private val raw = KpiPayout.Display.RAW

    private fun run(t: Long, a: Long, amountTaka: Long, display: KpiPayout.Display, projected: Boolean = true, e: Int = 15, d: Int = 30, h: Int = 8_000, c: Int = 12_000) =
        KpiPayout.compute(KpiPayout.Input(t, a, amountTaka * 1_000L, h, c, d, e, projected, display))

    /** section | target | actual | amount taka | projection | raw bp | printed bp | earned milli-taka */
    private val vectors = """
        S|24000|4020|1150|8040|3350|0|0
        S|16000|1860|300|3720|2325|0|0
        S|4000|460|300|920|2300|0|0
        S|188590|68200|500|136400|7233|0|0
        S|400|0|150|0|0|0|0
        M|194|184|1100|368|18969|18969|1320000
        M|149|81|350|162|10872|10872|380540
        M|86|23|350|46|5349|5349|0
        M|1270|445|600|890|7008|7008|0
        M|1242|361|0|722|5813|5813|0
        B|2900|11400|300|22800|78621|12000|360000
        B|891|244|150|488|5477|0|0
        B|576|116|150|232|4028|0|0
        C|8237|6305|600|-|7654|7654|0
        S|20000|6680|1150|13360|6680|0|0
        S|12000|2740|300|5480|4567|0|0
        S|4000|740|300|1480|3700|0|0
        S|226530|113670|500|227340|10036|10036|501790
        M|226|152|1100|304|13451|13451|1320000
        M|172|20|350|40|2326|2326|0
        M|37|11|350|22|5946|5946|0
        M|1312|644|600|1288|9817|9817|589020
        M|1312|641|0|1282|9771|9771|0
        B|1000|2000|300|4000|40000|12000|360000
        B|891|125|150|250|2806|0|0
        B|576|61|150|122|2118|0|0
        C|9000|9231|600|-|10257|10257|615400
        S|24000|5240|1150|10480|4367|0|0
        S|15000|1440|300|2880|1920|0|0
        S|4000|680|300|1360|3400|0|0
        S|352210|85550|500|171100|4858|0|0
        M|492|180|1100|360|7317|7317|0
        M|126|25|350|50|3968|3968|0
        M|51|14|350|28|5490|5490|0
        M|2041|733|600|1466|7183|7183|0
        M|2041|716|0|1432|7016|7016|0
        B|5900|525|300|1050|1780|0|0
        B|891|525|150|1050|11785|11785|176770
        B|576|37|150|74|1285|0|0
        C|9000|6951|600|-|7723|7723|0
    """.trimIndent().lines()

    @Test
    fun everyComponentOfTheOwnersSampleIsReproduced() {
        assertEquals(40, vectors.size)
        var earned = 0L
        for (line in vectors) {
            val f = line.split('|')
            val cpr = f[0] == "C"
            val r = run(f[1].toLong(), f[2].toLong(), f[3].toLong(), if (f[0] == "S" || f[0] == "B") eff else raw, projected = !cpr)
            assertEquals(if (cpr) null else f[4].toLong() * 1_000L, r.projectionMilli, "projection $line")
            assertEquals(f[5].toLong(), r.rawBp, "raw $line")
            assertEquals(f[6].toLong(), r.printedBp, "printed $line")
            assertEquals(f[7].toLong(), r.earnedMtk, "earned $line")
            earned += r.earnedMtk
        }
        // SR-A 2,060.54 + SR-B 3,386.21 + SR-C 176.77
        assertEquals(2_060_540L + 3_386_210L + 176_770L, earned)
    }

    @Test
    fun earnedComesFromTheUnroundedRatioRoundedOnceHalfUp() {
        // 500 x 227,340 / 226,530 = 501.788: the printed 100.36 % would give 501.80 and cutting would give 501.78.
        assertEquals(501_790L, run(226_530, 113_670, 500, eff).earnedMtk)
        assertNotEquals(500_000L * 10_036L / 10_000L, 501_790L)
        // 350 x 162 / 149 = 380.537 (the printed 108.72 % gives 380.52); 150 x 1,050 / 891 = 176.768 (117.85 % gives 176.78).
        assertEquals(380_540L, run(149, 81, 350, raw).earnedMtk)
        assertEquals(176_770L, run(891, 525, 150, eff).earnedMtk)
        // The CPR is a rate and is not projected: 600 x 92.31 / 90 = 615.40, while the printed 102.57 % would give 615.42.
        assertEquals(615_400L, run(9_000, 9_231, 600, raw, projected = false).earnedMtk)
        // An exact half goes up: 1 taka x 80.005 % = 0.80005 -> 0.80; 0.805 taka -> 0.81 (805 milli-taka x 100 %).
        assertEquals(810L, KpiPayout.compute(KpiPayout.Input(100, 100, 805, 8_000, 12_000, 30, 30, true, raw)).earnedMtk)
    }

    @Test
    fun thresholdAndCapAreJudgedOnTheExactRatio() {
        // Exactly 80.00 % qualifies; one unit below does not, although it prints 80.00 %.
        val at = run(100_000, 40_000, 1_000, raw)
        assertEquals(8_000L, at.rawBp); assertEquals(800_000L, at.earnedMtk); assertEquals(KpiPayout.Status.EARNING, at.status)
        val below = run(1_000_000, 399_998, 1_000, raw)
        assertEquals(8_000L, below.rawBp); assertEquals(0L, below.earnedMtk); assertEquals(KpiPayout.Status.BELOW_THRESHOLD, below.status)
        // Exactly 120 % and far above both pay 120 % of the amount; the effective display prints the cap, the raw one the real figure.
        val capped = run(100, 60, 1_000, eff)
        assertEquals(1_200_000L, capped.earnedMtk); assertEquals(12_000L, capped.printedBp); assertEquals(KpiPayout.Status.CAPPED, capped.status)
        assertEquals(1_200_000L, run(100, 400, 1_000, raw).earnedMtk)
        assertEquals(80_000L, run(100, 400, 1_000, raw).printedBp)
        // A component's own threshold and cap: 50 % qualifies at a 50 % threshold; a 100 % cap pays the amount and no more.
        assertEquals(500_000L, run(100, 25, 1_000, raw, h = 5_000).earnedMtk)
        assertEquals(1_000_000L, run(100, 400, 1_000, raw, c = 10_000).earnedMtk)
    }

    @Test
    fun noTargetNoAmountAndAMonthThatHasNotStartedEarnNothing() {
        val noTarget = run(0, 500, 300, eff)
        assertEquals(KpiPayout.Status.NO_TARGET, noTarget.status); assertEquals(0L, noTarget.earnedMtk); assertEquals(0L, noTarget.printedBp)
        assertEquals(1_000_000L, noTarget.projectionMilli, "the projection does not depend on the target")
        val noAmount = run(100, 60, 0, raw)
        assertEquals(KpiPayout.Status.NO_AMOUNT, noAmount.status); assertEquals(0L, noAmount.earnedMtk); assertEquals(12_000L, noAmount.rawBp)
        val notStarted = run(100, 0, 300, eff, e = 0)
        assertEquals(KpiPayout.Status.NOT_STARTED, notStarted.status); assertEquals(0L, notStarted.projectionMilli); assertEquals(0L, notStarted.earnedMtk)
        // A rate needs no elapsed day.
        assertEquals(300_000L, run(9_000, 9_000, 300, raw, projected = false, e = 0).earnedMtk)
    }

    @Test
    fun onceTheMonthIsOverTheProjectionIsTheActual() {
        val r = run(1_000, 900, 600, eff, e = 30)
        assertEquals(900_000L, r.projectionMilli); assertEquals(9_000L, r.rawBp); assertEquals(540_000L, r.earnedMtk)
        // A third of the way through a 31-day month: 31 / 10 of the actual, in thousandths, half up.
        assertEquals(10_333_333L, run(1_000, 1_000, 600, eff, e = 3, d = 31).projectionMilli)
    }

    @Test
    fun theLargestInputsStayInsideLong() {
        val r = KpiPayout.compute(KpiPayout.Input(KpiPayout.MAX_QUANTITY, KpiPayout.MAX_QUANTITY, KpiPayout.MAX_AMOUNT_MTK, 8_000, 12_000, 31, 1, true, raw))
        assertEquals(KpiPayout.MAX_AMOUNT_MTK / 10 * 12, r.earnedMtk)
        assertFailsWith<IllegalArgumentException> { run(-1, 0, 1, raw) }
        assertFailsWith<IllegalArgumentException> { run(1, 0, 1, raw, e = 31, d = 30) }
    }

    @Test
    fun theDayFractionCountsCalendarDaysWithoutTodayByDefault() {
        val nov = YearMonth(2026, 11)
        val cal = TillDateBasis.CALENDAR_DAYS
        // The owner's KPI Dashboard screen prints "days 10/30" on 11 November.
        assertEquals(TillDateDays(10, 30), KpiPayout.days(cal, nov, LocalDate(2026, 11, 11)))
        assertEquals(TillDateDays(11, 30), KpiPayout.days(cal, nov, LocalDate(2026, 11, 11), includeToday = true))
        assertEquals(TillDateDays(0, 30), KpiPayout.days(cal, nov, LocalDate(2026, 11, 1)))
        assertEquals(TillDateDays(15, 30), KpiPayout.days(cal, nov, LocalDate(2026, 11, 16)))
        assertEquals(TillDateDays(29, 30), KpiPayout.days(cal, nov, LocalDate(2026, 11, 30)))
        // The month is over: the whole month, so the payout is on the month-end actual.
        assertEquals(TillDateDays(30, 30), KpiPayout.days(cal, nov, LocalDate(2026, 12, 1)))
        assertEquals(TillDateDays(30, 30), KpiPayout.days(cal, nov, LocalDate(2026, 12, 3)))
        assertEquals(TillDateDays(0, 30), KpiPayout.days(cal, nov, LocalDate(2026, 10, 28)))
        // Working days (Friday off): 9/26 on the same 11 November (6 November is a Friday); a holiday shortens both, the calendar basis ignores it.
        val fridays = NodeCalendar(setOf(DayOfWeek.FRIDAY), emptySet(), emptySet())
        assertEquals(TillDateDays(9, 26), KpiPayout.days(TillDateBasis.WORKING_DAYS, nov, LocalDate(2026, 11, 11), cal = fridays))
        val holiday = NodeCalendar(setOf(DayOfWeek.FRIDAY), setOf(LocalDate(2026, 11, 9)), emptySet())
        assertEquals(TillDateDays(8, 25), KpiPayout.days(TillDateBasis.WORKING_DAYS, nov, LocalDate(2026, 11, 11), cal = holiday))
        assertEquals(TillDateDays(10, 30), KpiPayout.days(cal, nov, LocalDate(2026, 11, 11), cal = holiday))
    }

    @Test
    fun amountsAreCopiedWithAMultiplierAndTheMonthCardPercentageIsEarnedOverAmount() {
        // November 2026 doubled the month before: 575 -> 1,150, 300 -> 600; nothing is a constant.
        assertEquals(1_150_000L, KpiPayout.scaleAmount(575_000, 20_000))
        assertEquals(600_000L, KpiPayout.scaleAmount(300_000, 20_000))
        assertEquals(300_000L, KpiPayout.scaleAmount(300_000, 10_000))
        assertEquals(75_010L, KpiPayout.scaleAmount(150_010, 5_000), "75.005 goes half up to two decimals of a taka")
        assertEquals(2_700L, KpiPayout.achievementBp(1_539_000, 5_700_000))
        assertNull(KpiPayout.achievementBp(0, 0))
    }
}
