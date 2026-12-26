package com.aktcl.aron.backend.masterdata

import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.math.RoundingMode
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth

/**
 * The rules of the route-wise monthly target grid (lane portal-parity, D-TARGET-ENGINE-01..04), with no database access: what a territory's history and the
 * target of the level above give per route and variant. Quantities are base units (sticks, pieces, dozens). `TargetGrid` feeds it and stores what it answers.
 *
 * Sales: Avg = the mean of the three months before the target month, a missing month counted as 0. Cont = the route's Avg / the territory's Avg (0 when the
 * territory sold nothing). Prefilled = Cont x the territory's target, whole units, the rounding remainder on the largest route so the routes add up exactly.
 * Memo: the highest of the three months, plus the uplift, never above the cap (a share of the planned visits), rounded half to even.
 */
object TargetEngine {
    const val HISTORY_MONTHS = 3
    const val DEFAULT_UPLIFT_PCT = 10
    const val DEFAULT_CAP_PCT = 90

    /** One route's history of one variant, oldest month first (M-3, M-2, M-1). */
    data class History(val sales: List<Long>, val memos: List<Long>) {
        init {
            require(sales.size == HISTORY_MONTHS && memos.size == HISTORY_MONTHS) { "three months of history" }
            require(sales.all { it >= 0 } && memos.all { it >= 0 }) { "history is never negative" }
        }

        /** Three times the average: exact, so Cont needs no rounding on the way. */
        val salesSum: Long get() = sales.sum()
    }

    /** The answer for one route. [prefilled] is null when the level above set no target for the variant (the TSO then types every figure). */
    data class Cell(val avg: BigDecimal, val cont: BigDecimal, val prefilled: Long?, val memoTarget: Long)

    fun average(h: History): BigDecimal = BigDecimal(h.salesSum).divide(BigDecimal(HISTORY_MONTHS), MathContext.DECIMAL64)

    /**
     * Shares [territoryTarget] over the routes in the proportion of their sales. Each share is rounded down and the remainder goes to the route with the
     * largest sales (the first of equals). Nothing sold in the territory gives every route 0: there is no proportion to share by.
     */
    fun prefill(salesSums: List<Long>, territoryTarget: Long?): List<Long?> {
        if (territoryTarget == null) return salesSums.map { null }
        require(territoryTarget >= 0) { "a target is never negative" }
        val total = salesSums.fold(BigInteger.ZERO) { a, b -> a + b.toBigInteger() }
        if (total.signum() == 0) return salesSums.map { 0L }
        val shares = salesSums.map { (it.toBigInteger() * territoryTarget.toBigInteger() / total).toLong() }.toMutableList()
        shares[salesSums.indices.maxByOrNull { salesSums[it] }!!] += territoryTarget - shares.sum()
        return shares
    }

    fun memoTarget(memos: List<Long>, plannedVisits: Long, upliftPct: Int = DEFAULT_UPLIFT_PCT, capPct: Int = DEFAULT_CAP_PCT): Long {
        val hundred = BigDecimal(100)
        val raised = BigDecimal(memos.max()) * BigDecimal(100 + upliftPct) / hundred
        val cap = BigDecimal(plannedVisits) * BigDecimal(capPct) / hundred
        return raised.min(cap).setScale(0, RoundingMode.HALF_EVEN).toLong()
    }

    /** One variant over the routes of a territory, in the order given. [plannedVisits] is per route. */
    fun variant(routes: List<History>, plannedVisits: List<Long>, territoryTarget: Long?, upliftPct: Int = DEFAULT_UPLIFT_PCT, capPct: Int = DEFAULT_CAP_PCT): List<Cell> {
        require(routes.size == plannedVisits.size) { "planned visits per route" }
        val total = BigDecimal(routes.fold(BigInteger.ZERO) { a, r -> a + r.salesSum.toBigInteger() })
        val prefilled = prefill(routes.map { it.salesSum }, territoryTarget)
        return routes.mapIndexed { i, r ->
            val cont = if (total.signum() == 0) BigDecimal.ZERO else BigDecimal(r.salesSum).divide(total, MathContext.DECIMAL64)
            Cell(average(r), cont, prefilled[i], memoTarget(r.memos, plannedVisits[i], upliftPct, capPct))
        }
    }

    /** Bit of a date in `app.route.visit_days_mask`: 0 Saturday, 1 Sunday, ... 6 Friday. */
    private fun bitOf(day: DayOfWeek): Int = (day.value + 1) % 7

    /**
     * Visit days of a route in [month]: the days of its mask, without Fridays (the weekend) and without the [holidays] of its territory.
     * A daily route carries 127 and still rests on Friday.
     */
    fun visitDays(mask: Int, month: YearMonth, holidays: Set<LocalDate> = emptySet()): Int =
        (1..month.lengthOfMonth()).map(month::atDay).count { it.dayOfWeek != DayOfWeek.FRIDAY && it !in holidays && (mask shr bitOf(it.dayOfWeek)) and 1 == 1 }
}
