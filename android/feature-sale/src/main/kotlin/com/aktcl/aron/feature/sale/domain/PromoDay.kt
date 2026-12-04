package com.aktcl.aron.feature.sale.domain

import com.aktcl.aron.rules.ProductRef
import com.aktcl.aron.rules.PromoDayContext
import com.aktcl.aron.rules.PromoOffer
import com.aktcl.aron.rules.QtyBasis

/** One memo of the outlet's business day as stored on this phone: its sale lines (SKU, base quantity) and its cash promotion rows (offer id, milli-taka). */
data class DayMemo(val memoUuid: String, val supersedesUuid: String?, val saleLines: List<Pair<Long, Long>>, val offerRows: List<Pair<Long?, Long>>)

/**
 * Lane promo-engine-2 (D-PROMO2-06): what one outlet already got earlier the same business day, from the memos THIS phone holds (one database per user, so they are the same user's).
 * The phone computes a day-total ladder and a capped ladder with these numbers and states them on each row; the server recomputes the row from what is stated and separately
 * compares the statement with the memos it already holds. Pure: the Room reads that feed it live in the app.
 */
object PromoDay {
    /** True when one of [offers] needs the day's earlier memos at all (a day-total basis or a daily cap): without one, nothing is read. */
    fun needed(offers: List<PromoOffer>): Boolean = offers.any { o -> o.scheme?.let { it.basis == QtyBasis.DAY || it.capLimitMtk != null } == true }

    /**
     * [memos] are the outlet's memos of the business date; a memo that another one supersedes, and the memo being [editing] (it never counts against itself), are left out.
     * Earlier quantity of a day-total ladder: the base quantity of the sale lines that meet the ladder's products ([refs]: the product refs of each SKU). Earlier cash of a capped
     * ladder: the cash rows of every offer of the same group ([groupOf]: offer id to group code, from the served offers; an offer the bundle no longer serves has no known group
     * and is not counted).
     */
    fun context(offers: List<PromoOffer>, groupOf: Map<Long, String>, refs: Map<Long, Set<ProductRef>>, memos: List<DayMemo>, editing: String?): PromoDayContext {
        val superseded = memos.mapNotNull { it.supersedesUuid }.toSet()
        val live = memos.filter { it.memoUuid !in superseded && it.memoUuid != editing }
        val qty = HashMap<Long, Long>()
        val cash = HashMap<String, Long>()
        for (o in offers) {
            val s = o.scheme ?: continue
            if (s.basis == QtyBasis.DAY) {
                qty[o.offerVersionId] = live.sumOf { m ->
                    m.saleLines.filter { (sku, q) -> q >= 1L && (o.qualifying.isEmpty() || o.qualifying.any { it in (refs[sku] ?: setOf(ProductRef("sku", sku))) }) }.sumOf { it.second }
                }
            }
            if (s.capLimitMtk != null && o.groupCode !in cash) {
                cash[o.groupCode] = live.sumOf { m -> m.offerRows.filter { (offerId, _) -> offerId != null && groupOf[offerId] == o.groupCode }.sumOf { it.second } }
            }
        }
        return PromoDayContext(dayPriorQty = qty, capPriorMtk = cash)
    }
}
