package com.aktcl.aron.backend.analytics

import com.aktcl.aron.rules.KpiPayout

/**
 * The rules of the FF-KPI module (lane portal-parity, D-KPI-ENGINE-01..08; docs/reports/15-ff-kpi.md) with no database access: the territory decisions of a month,
 * the CPR target, and the achievement and payout of one line. `KpiEngineService` feeds them and stores what they answer. Every amount, threshold and percentage
 * comes from the month's plan; nothing here knows one. Money is integer milli-taka and a percentage integer basis points; no floating point.
 *
 * Rounding, step by step: a halved amount is rounded DOWN to a whole taka; a CPR and a CPR target are rounded half up to one basis point (two decimals of a per
 * cent); the payout is taken from the exact ratio and rounded once, half up, to two decimals of a taka ([KpiPayout]).
 */
object KpiEngine {
    /** The total working days of a month whose setting is empty. */
    const val DEFAULT_WORKING_DAYS = 26

    /** The first key of a pair wins a tie. */
    data class Pair2(val first: String, val second: String) { operator fun contains(key: String) = key == first || key == second }

    data class CprBands(val floorBp: Int, val raiseBp: Int, val keepAboveBp: Int, val capBp: Int)

    /**
     * [leading] carries the cigarette bonus and is halved below [halveBelow]; of [kept] only the higher seller stays; [minSales] is the least previous-month sales
     * that makes a brand eligible (a brand without an entry needs sales above 0); of [memo] one carries the amount.
     */
    data class Rules(
        val workingDays: Int?, val leading: Pair2?, val halveBelow: Long, val kept: Pair2?, val minSales: Map<String, Long>, val memo: Pair2?, val cpr: CprBands,
    ) { val daysTotal: Int get() = workingDays ?: DEFAULT_WORKING_DAYS }

    enum class Reason(val wire: String) {
        ELIGIBLE("eligible"), NOT_ELIGIBLE("not_eligible"), REMOVED("removed"), LEADING("leading"), HALVED("halved");

        companion object { fun fromWire(s: String): Reason = entries.first { it.wire == s } }
    }

    /** A line of the plan with its amount at the territory. */
    data class Line(val key: String, val amountMtk: Long)

    /** [amountMtk] includes [bonusMtk]. A [Reason.REMOVED] line is not shown at all. */
    data class Decision(val key: String, val previousSales: Long, val amountMtk: Long, val bonusMtk: Long, val reason: Reason) { val shown: Boolean get() = reason != Reason.REMOVED }

    /** The higher seller of a pair; the first one on a tie. A pair with only one line in the plan is that line. */
    private fun winner(p: Pair2, sales: Map<String, Long>, present: Set<String>): String? = when {
        p.first !in present -> p.second.takeIf { it in present }
        p.second !in present -> p.first
        else -> if ((sales[p.second] ?: 0L) > (sales[p.first] ?: 0L)) p.second else p.first
    }

    /**
     * KPI 1 of one territory. [sales] is last month's quantity per line, [territorySales] all its cigarettes: none sold means no cigarette KPI. A brand that is not
     * eligible gives its amount to the leading brand; the amount of a removed brand goes nowhere.
     */
    fun salesDecisions(rules: Rules, lines: List<Line>, sales: Map<String, Long>, territorySales: Long): List<Decision> {
        fun sold(key: String) = sales[key] ?: 0L
        if (territorySales <= 0L) return lines.map { Decision(it.key, sold(it.key), 0L, 0L, Reason.REMOVED) }
        val present = lines.map { it.key }.toSet()
        val leading = rules.leading?.let { winner(it, sales, present) }
        val kept = rules.kept?.let { winner(it, sales, present) }
        val reasons = lines.associate { l ->
            l.key to when {
                l.key == leading -> if (sold(l.key) < rules.halveBelow) Reason.HALVED else Reason.LEADING
                rules.leading != null && l.key in rules.leading -> Reason.REMOVED
                rules.kept != null && l.key in rules.kept && l.key != kept -> Reason.REMOVED
                sold(l.key) >= (rules.minSales[l.key] ?: 1L) -> Reason.ELIGIBLE
                else -> Reason.NOT_ELIGIBLE
            }
        }
        val bonus = if (leading == null) 0L else lines.filter { reasons[it.key] == Reason.NOT_ELIGIBLE }.sumOf { it.amountMtk }
        return lines.map { l ->
            when (val r = reasons.getValue(l.key)) {
                Reason.LEADING -> Decision(l.key, sold(l.key), l.amountMtk + bonus, bonus, r)
                Reason.HALVED -> Decision(l.key, sold(l.key), halve(l.amountMtk) + bonus, bonus, r)
                Reason.ELIGIBLE -> Decision(l.key, sold(l.key), l.amountMtk, 0L, r)
                Reason.NOT_ELIGIBLE, Reason.REMOVED -> Decision(l.key, sold(l.key), 0L, 0L, r)
            }
        }
    }

    /** Half of an amount, rounded down to a whole taka. */
    fun halve(amountMtk: Long): Long = amountMtk / 2_000L * 1_000L

    /** KPI 4 of one territory: of the memo pair the higher seller carries the amount, the other is shown with 0; no halving and no bonus. */
    fun memoDecisions(rules: Rules, lines: List<Line>, sales: Map<String, Long>): List<Decision> {
        val carrier = rules.memo?.let { winner(it, sales, lines.map { l -> l.key }.toSet()) }
        return lines.map { l ->
            val sold = sales[l.key] ?: 0L
            when {
                rules.memo == null || l.key !in rules.memo -> Decision(l.key, sold, l.amountMtk, 0L, Reason.ELIGIBLE)
                l.key == carrier -> Decision(l.key, sold, l.amountMtk, 0L, Reason.LEADING)
                else -> Decision(l.key, sold, 0L, 0L, Reason.NOT_ELIGIBLE)
            }
        }
    }

    /** Successful calls over planned visits in basis points, half up; null when nothing was planned. */
    fun cprBp(calls: Long, planned: Long): Int? = if (planned <= 0L) null else ((calls * 20_000L + planned) / (planned * 2L)).toInt()

    /** The CPR target from last month's CPR: below the floor the floor; up to `keepAbove` raised by a share of itself; above that the same; never above the cap. */
    fun cprTargetBp(previousBp: Int, b: CprBands): Int = when {
        previousBp < b.floorBp -> b.floorBp
        previousBp <= b.keepAboveBp -> ((previousBp.toLong() * (10_000L + b.raiseBp) * 2L + 10_000L) / 20_000L).toInt()
        else -> previousBp
    }.coerceAtMost(b.capBp)

    /** Company days with a sale, never above the working days of the month. */
    fun daysElapsed(daysWithSales: Int, daysTotal: Int): Int = daysWithSales.coerceIn(0, daysTotal)

    /** Achievement and payout of one line: the projection for a sale or a memo line, the plain ratio for the CPR. */
    fun line(target: Long, actual: Long, amountMtk: Long, thresholdBp: Int, capBp: Int, daysTotal: Int, daysElapsed: Int, cpr: Boolean, display: KpiPayout.Display): KpiPayout.Result =
        KpiPayout.compute(KpiPayout.Input(target.coerceIn(0L, KpiPayout.MAX_QUANTITY), actual.coerceIn(0L, KpiPayout.MAX_QUANTITY), amountMtk, thresholdBp, capBp, daysTotal, daysElapsed, !cpr, display))
}
