package com.aktcl.aron.rules

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.datetime.minus

/**
 * The SR KPI payout rule (lane kpi-payout, D-KPI-PAY-01..04; owner rulings 2026-12-04 sections 4 and 4a). One pure function on integers, shared by the
 * server and the phone so both print the same figure. Nothing here knows an amount: the KPI plan of the month supplies it (the total doubled in
 * November 2026, so no amount is ever a constant).
 *
 * Per component, with target T, actual to date A, KPI amount K (integer milli-taka), threshold H and cap C (basis points), D days in the period and
 * e elapsed days:
 * 1. the ratio is the exact fraction N / M: a projected component N = A x D, M = e x T (Monthly_Projection = A x D / e over T); a rate (CPR) is not
 *    projected, N = A, M = T;
 * 2. Monthly_Projection = half_up(A x D x 1000 / e) in thousandths (0 before the first elapsed day); once the month is over e = D, so it is the actual;
 * 3. Achievement = half_up(N x 10000 / M) basis points, for print only;
 * 4. the component qualifies when N x 10000 >= H x M and is capped when N x 10000 >= C x M: both on the EXACT ratio, never on the printed percentage;
 * 5. Earned = 0 when it does not qualify, or K = 0, or T = 0; K x C / 10000 when capped; else K x N / M: from the unrounded ratio, rounded ONCE half up
 *    to 10 milli-taka (two decimals of a taka);
 * 6. the printed Achievement of the Cigarette Sales and BLM sections ([Display.EFFECTIVE]) is 0 when nothing is earned, else the ratio limited to the
 *    cap; Cigarette Memo and CPR ([Display.RAW]) print the real percentage.
 * Long arithmetic with overflow checks ([checkedMul]); the bounds below keep every product far inside Long. No floating point.
 */
object KpiPayout {
    enum class Display(val wire: String) {
        EFFECTIVE("effective"), RAW("raw");

        companion object { fun fromWire(s: String?): Display = entries.firstOrNull { it.wire == s } ?: RAW }
    }

    enum class Status(val wire: String) {
        NO_TARGET("no_target"), NOT_STARTED("not_started"), NO_AMOUNT("no_amount"), BELOW_THRESHOLD("below_threshold"), EARNING("earning"), CAPPED("capped")
    }

    /** One component's inputs. [target] and [actual] are base units, memos, or basis points for a rate; [projected] is false for a rate (CPR). */
    data class Input(
        val target: Long, val actual: Long, val amountMtk: Long, val thresholdBp: Int, val capBp: Int,
        val daysTotal: Int, val daysElapsed: Int, val projected: Boolean, val display: Display,
    )

    /** [projectionMilli] is null for a rate. [rawBp] is the real percentage, [printedBp] what the Achievement cell shows. */
    data class Result(val projectionMilli: Long?, val rawBp: Long, val printedBp: Long, val earnedMtk: Long, val status: Status)

    const val MAX_QUANTITY: Long = 1_000_000_000L
    const val MAX_AMOUNT_MTK: Long = 100_000_000L
    const val DEFAULT_THRESHOLD_BP: Int = 8_000
    const val DEFAULT_CAP_BP: Int = 12_000

    /** round_half_up(n / d) for n >= 0, d > 0. */
    private fun halfUp(n: Long, d: Long): Long = checkedAdd(checkedMul(2L, n), d) / checkedMul(2L, d)

    fun compute(i: Input): Result {
        require(i.target in 0..MAX_QUANTITY) { "target out of range: ${i.target}" }
        require(i.actual in 0..MAX_QUANTITY) { "actual out of range: ${i.actual}" }
        require(i.amountMtk in 0..MAX_AMOUNT_MTK) { "amount out of range: ${i.amountMtk}" }
        require(i.thresholdBp in 0..20_000) { "threshold out of range: ${i.thresholdBp}" }
        require(i.capBp in 10_000..100_000) { "cap out of range: ${i.capBp}" }
        require(i.daysTotal in 1..31 && i.daysElapsed in 0..i.daysTotal) { "days out of range: ${i.daysElapsed}/${i.daysTotal}" }
        val started = !i.projected || i.daysElapsed > 0
        // Monthly_Projection does not depend on the target (a component with no target still shows where the month is heading).
        val projection = if (!i.projected) null else if (!started) 0L else halfUp(checkedMul(checkedMul(i.actual, i.daysTotal.toLong()), 1_000L), i.daysElapsed.toLong())
        if (i.target == 0L) return Result(projection, 0L, 0L, 0L, Status.NO_TARGET)
        if (!started) return Result(projection, 0L, 0L, 0L, Status.NOT_STARTED)
        val n = if (i.projected) checkedMul(i.actual, i.daysTotal.toLong()) else i.actual
        val m = if (i.projected) checkedMul(i.daysElapsed.toLong(), i.target) else i.target
        val scaled = checkedMul(n, 10_000L)
        val rawBp = halfUp(scaled, m)
        val qualifies = scaled >= checkedMul(i.thresholdBp.toLong(), m)
        val capped = scaled >= checkedMul(i.capBp.toLong(), m)
        val earned = when {
            !qualifies || i.amountMtk == 0L -> 0L
            capped -> halfUp(checkedMul(i.amountMtk, i.capBp.toLong()), 100_000L) * 10L
            else -> halfUp(checkedMul(i.amountMtk, n), checkedMul(m, 10L)) * 10L
        }
        val printed = when (i.display) {
            Display.RAW -> rawBp
            Display.EFFECTIVE -> if (earned == 0L) 0L else minOf(rawBp, i.capBp.toLong())
        }
        val status = when {
            i.amountMtk == 0L -> Status.NO_AMOUNT
            !qualifies -> Status.BELOW_THRESHOLD
            capped -> Status.CAPPED
            else -> Status.EARNING
        }
        return Result(projection, rawBp, printed, earned, status)
    }

    /** Earned over amount in basis points (the month card's percentage); null when no amount is assigned. */
    fun achievementBp(totalEarnedMtk: Long, totalAmountMtk: Long): Long? = Percent.bp(totalEarnedMtk, totalAmountMtk)

    /**
     * The day fraction of [month] seen on business date [today]. The default (owner ruling 4a) is calendar days with today NOT counted: on 11 November
     * it is 10/30; on the 1st nothing has elapsed; after the month it is the whole month, so the projection is the actual. [includeToday] counts today.
     * The working-days basis needs [cal] (Friday off and the marked days). The calendar basis ignores holidays.
     */
    fun days(basis: TillDateBasis, month: YearMonth, today: LocalDate, includeToday: Boolean = false, cal: NodeCalendar? = null): TillDateDays =
        Targets.days(basis, month, if (includeToday) today else today.minus(DatePeriod(days = 1)), cal)

    /** A KPI amount times [multiplierBp] / 10000, half up to 10 milli-taka ("copy last month with a multiplier": 20000 doubles). */
    fun scaleAmount(amountMtk: Long, multiplierBp: Int): Long {
        require(amountMtk >= 0L) { "amount must be >= 0: $amountMtk" }
        require(multiplierBp in 1..1_000_000) { "multiplier out of range: $multiplierBp" }
        return halfUp(checkedMul(amountMtk, multiplierBp.toLong()), 100_000L) * 10L
    }
}
