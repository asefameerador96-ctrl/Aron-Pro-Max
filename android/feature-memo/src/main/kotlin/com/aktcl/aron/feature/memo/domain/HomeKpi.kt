package com.aktcl.aron.feature.memo.domain

/** Home KPI strip (F-SR-010), computed only from Room data so it works in airplane mode. Sales only: no targets (docs/27). */
data class KpiStrip(
    val plannedOutlets: Int,
    val visitedOutlets: Int,
    /** Successful calls / Target Outlets as hundredths of a percent, cut (10.00 % = 1000); the phone prints the whole percent; null when nothing is planned (s7.6). */
    val strikeRateHundredths: Int?,
    val nonVisitOutlets: Int,
    val noSaleOutlets: Int,
    val categories: List<KpiCategory>,
    /** Issue and current stock summed over every SKU in base units (sticks, pieces): the vendor Home shows ONE figure per box. */
    val issueTotalBase: Long = 0L,
    val currentTotalBase: Long = 0L,
)

/**
 * [issueBase] and [currentStockBase] are whole entry units (packets, boxes, dozens; the names predate docs/34 s4.2); [unit] is the
 * unit label key. [issueRemBase] and [currentRemBase] are the base units (sticks, pieces) left over after whole entry units, never dropped.
 */
data class KpiCategory(val categoryCode: String, val issueBase: Long, val currentStockBase: Long, val unit: String, val issueRemBase: Long = 0L, val currentRemBase: Long = 0L)

object KpiStripBuilder {
    /**
     * Vendor rule (D-OWNER-FOLLOW-APSIS-01, supersedes the visited/planned strike rate): `strike = successful calls / Target Outlets`, where a
     * successful call is an outlet with a memo of quantity above zero; a zero sale is a call, not a strike. Cut (not rounded) to hundredths
     * from integers, so 39 of 70 is 55.71 and the phone prints 55 %, and 99.99 never shows as 100 %.
     */
    fun strikeRateHundredths(soldOutlets: Int, planned: Int): Int? =
        if (planned <= 0) null else ((soldOutlets.toLong() * 10_000L) / planned.toLong()).toInt()

    fun build(
        planned: Int,
        visited: Int,
        soldOutlets: Int,
        issueBySku: Map<Long, Long>,
        currentBySku: Map<Long, Long>,
        skus: Map<Long, SummarySku>,
        issueRemBySku: Map<Long, Long> = emptyMap(),
        currentRemBySku: Map<Long, Long> = emptyMap(),
        /** The unit label key of a SKU; a category whose SKUs are counted in different units gets one line per unit (never added across units). */
        skuUnit: (Long) -> String? = { null },
        /** The all-SKU totals in base units (sticks, pieces) for the single Issue and Current stock boxes of the vendor Home. */
        issueTotalBase: Long = 0L,
        currentTotalBase: Long = 0L,
        unitOf: (String) -> String,
    ): KpiStrip {
        val cats = (issueBySku.keys + currentBySku.keys).groupBy { (skus[it]?.categoryCode ?: "") to (skuUnit(it) ?: unitOf(skus[it]?.categoryCode ?: "")) }
            .toSortedMap(compareBy({ it.first }, { it.second })).map { (key, ids) ->
            KpiCategory(key.first, ids.sumOf { issueBySku[it] ?: 0L }, ids.sumOf { currentBySku[it] ?: 0L }, key.second, ids.sumOf { issueRemBySku[it] ?: 0L }, ids.sumOf { currentRemBySku[it] ?: 0L })
        }
        return KpiStrip(planned, visited, strikeRateHundredths(soldOutlets, planned), (planned - visited).coerceAtLeast(0), (visited - soldOutlets).coerceAtLeast(0), cats, issueTotalBase, currentTotalBase)
    }
}

/** One Home money card line per category and the two cards' totals (F-SR-069). */
data class MoneyCategory(val categoryCode: String, val valueMtk: Long, val discountMtk: Long, val drpMtk: Long, val qcMtk: Long, val netMtk: Long)
data class HomeMoney(
    val categories: List<MoneyCategory>,
    val grossMtk: Long,
    val totalDiscountMtk: Long,
    val drpDiscountMtk: Long,
    val totalQcMtk: Long,
    val grandTotalMtk: Long,
)

object HomeMoneyBuilder {
    fun build(memos: List<StoredMemo>, skus: Map<Long, SummarySku>): HomeMoney {
        val superseded = memos.mapNotNull { it.supersedesUuid }.toSet()
        val live = memos.filter { it.memoUuid !in superseded }
        fun cat(skuId: Long?) = skus[skuId]?.categoryCode.orEmpty()
        val lineCats = live.flatMap { m -> m.lines.map { cat(it.skuId) to it } }.groupBy({ it.first }, { it.second })
        // A category appears when it has a sale, a discount or a QC line; memo-level discounts (no SKU) sit in the "" row,
        // so the category rows always add up to the grand total.
        val keys = (lineCats.keys + live.flatMap { m -> m.discounts.map { cat(it.skuId) } + m.qcLines.map { cat(it.skuId) } }).toSortedSet()
        val cats = keys.map { c ->
            val value = lineCats[c].orEmpty().sumOf { it.grossMtk }
            val disc = live.sumOf { m -> m.discounts.filter { cat(it.skuId) == c && it.kind != "drp" }.sumOf { it.valueMtk } }
            val drp = live.sumOf { m -> m.discounts.filter { cat(it.skuId) == c && it.kind == "drp" }.sumOf { it.valueMtk } }
            val qc = live.sumOf { m -> m.qcLines.filter { cat(it.skuId) == c }.sumOf { it.settlementMtk } }
            MoneyCategory(c, value, disc, drp, qc, value - disc - drp - qc)
        }
        return HomeMoney(
            cats, live.sumOf { it.grossMtk }, live.sumOf { it.offerDiscountMtk + it.drpDiscountMtk }, live.sumOf { it.drpDiscountMtk },
            live.sumOf { it.qcDeductionMtk }, live.sumOf { it.netMtk },
        )
    }
}
