package com.aktcl.aron.rules

/**
 * The ladder calculation (lane promo-engine-2, D-PROMO2-01..05), the same on the phone and in the server re-check. For one ladder offer on one memo:
 *
 *  1. Qualifying lines: sale lines (never free lines) of quantity >= 1 that meet the offer's products (none listed = every product). Every `mustInclude` product must be on one of them.
 *  2. Unit: each qualifying line alone (`line`), or all of them together (`group`, `day`); q = the unit's quantity. `day` measures Q = q + the outlet's earlier quantity of the day.
 *  3. Below `minQtyBase`: nothing. The measured quantity counts up to `maxQtyBase`.
 *  4. Tier = the highest tier whose `from` is reached. Above that tier's `to`: nothing when it is the LAST tier (closed top); otherwise the quantity is in a hole and `gapRule` decides.
 *  5. Times = 1 (`flat`) or floor(quantity / block) (`rate`; below 1: nothing).
 *  6. Benefits, each x times: cash, free units of a SKU, gift pieces; a prize is ONE entry picked by [PrizeDraw] and then paid like cash, SKU or gift (no seed: the prize gives nothing).
 *  7. `day` pays the difference between what Q earns and what the earlier quantity earned, per component, never below 0.
 *  8. Cap (only when set): cash = min(cash, limit - cash the outlet already got today from the same offer group), never below 0.
 *  9. Never below zero: cash = min(cash, what the unit's lines still cost, what the whole memo still costs).
 * 10. Rows: cash is spread over the unit's lines pro rata by what each still costs (floor; the milli-taka left go one each to the lines in ascending order that still have room), one
 *     `offer` row per line with a share; free units are ONE `free_goods` row on the unit's first line, valued at the reward SKU's list price (no price: nothing); a gift is ONE
 *     `free_goods` row with no SKU, the gift id, value 0 (no memo line). Every row carries the tier number, a prize row the prize number, and the priors used.
 *
 * Between offers: ladders are grouped by `groupCode`, groups in order of their lowest offer id. In a group the best EXCLUSIVE ladder applies first (the largest total value, a tie to
 * the lowest offer id, then version id), then every ADDITIVE ladder in (offer id, version id) order. Different groups never compete. An arithmetic overflow gives that offer nothing.
 */
internal object PromoLadder {
    private class Goods(val sku: Boolean, val id: Long, val qty: Long, val prizeNo: Int?)
    private class Outcome(val tierNo: Int, val cashMtk: Long, val goods: List<Goods>, val cashPrizeNo: Int?)

    private val ORDER = compareBy<PromoOffer>({ it.offerId }, { it.offerVersionId })

    fun rows(lines: List<PromoLine>, applied: List<PromoApplied>, offers: List<PromoOffer>, rewardPrices: Map<Long, PromoPrice>, ctx: PromoDayContext): List<PromoApplied> {
        val out = ArrayList<PromoApplied>()
        val groups = offers.filter { it.type == PromoType.LADDER && it.scheme != null }.groupBy { it.groupCode }.values.sortedBy { g -> g.minOf { it.offerId } }
        for (g in groups) {
            val base = applied + out
            var best: List<PromoApplied>? = null
            var bestValue = -1L
            for (o in g.filter { !it.additive }.sortedWith(ORDER)) {
                val r = offerRows(o, lines, base, rewardPrices, ctx)
                if (r.isEmpty()) continue
                val v = runCatching { r.fold(0L) { a, p -> checkedAdd(a, p.valueMtk) } }.getOrNull() ?: continue
                if (v > bestValue) { best = r; bestValue = v }
            }
            best?.let { out += it }
            for (o in g.filter { it.additive }.sortedWith(ORDER)) out += offerRows(o, lines, applied + out, rewardPrices, ctx)
        }
        return out
    }

    /** What a measured quantity earns under [s], or null. */
    private fun outcome(o: PromoOffer, s: PromoScheme, measured: Long, ctx: PromoDayContext): Outcome? {
        if (s.minQtyBase != null && measured < s.minQtyBase) return null
        val m = if (s.maxQtyBase != null) minOf(measured, s.maxQtyBase) else measured
        val idx = s.tiers.indexOfLast { it.fromQtyBase <= m }
        if (idx < 0) return null
        val t = s.tiers[idx]
        if (t.toQtyBase != null && m > t.toQtyBase && (idx == s.tiers.lastIndex || s.gapRule == GapRule.NOTHING)) return null
        val times = if (t.kind == TierKind.FLAT) 1L else m / (t.blockQtyBase ?: return null)
        if (times < 1L) return null
        val tierNo = idx + 1
        var cash = 0L
        var cashPrizeNo: Int? = null
        val goods = ArrayList<Goods>()
        for (b in t.benefits) {
            when (b.kind) {
                BenefitKind.CASH -> cash = checkedAdd(cash, checkedMul(times, b.amountMtk ?: return null))
                BenefitKind.SKU -> goods += Goods(true, b.skuId ?: return null, checkedMul(times, b.qty ?: return null), null)
                BenefitKind.GIFT -> goods += Goods(false, b.giftId ?: return null, checkedMul(times, b.qty ?: return null), null)
                BenefitKind.PRIZE -> {
                    val hi = ctx.seedHi
                    val lo = ctx.seedLo
                    if (hi != null && lo != null && b.prizes.isNotEmpty()) {
                        val n = PrizeDraw.pick(hi, lo, o.offerVersionId, tierNo, b.prizes.map { it.weight })
                        val p = b.prizes[n]
                        if (p.amountMtk != null) { cash = checkedAdd(cash, checkedMul(times, p.amountMtk)); cashPrizeNo = n + 1 }
                        else if (p.skuId != null) goods += Goods(true, p.skuId, checkedMul(times, p.qty ?: return null), n + 1)
                        else if (p.giftId != null) goods += Goods(false, p.giftId, checkedMul(times, p.qty ?: return null), n + 1)
                    }
                }
            }
        }
        return Outcome(tierNo, cash, goods, cashPrizeNo)
    }

    /** The rows [o] gives on the memo given the rows already [applied]; empty when it gives nothing (or on an arithmetic overflow). */
    fun offerRows(o: PromoOffer, lines: List<PromoLine>, applied: List<PromoApplied>, rewardPrices: Map<Long, PromoPrice>, ctx: PromoDayContext): List<PromoApplied> =
        runCatching { compute(o, lines, applied, rewardPrices, ctx) }.getOrNull() ?: emptyList()

    private fun compute(o: PromoOffer, lines: List<PromoLine>, applied: List<PromoApplied>, rewardPrices: Map<Long, PromoPrice>, ctx: PromoDayContext): List<PromoApplied> {
        val s = o.scheme ?: return emptyList()
        val idx = lines.indices.filter { i -> val l = lines[i]; !l.free && l.qtyBase >= 1 && (o.qualifying.isEmpty() || o.qualifying.any { it in l.productRefs }) }
        if (idx.isEmpty()) return emptyList()
        if (s.mustInclude.any { ref -> idx.none { ref in lines[it].productRefs } }) return emptyList()
        val units: List<List<Int>> = if (s.basis == QtyBasis.LINE) idx.map { listOf(it) } else listOf(idx)
        val capPrior = if (s.capLimitMtk != null) maxOf(0L, ctx.capPriorMtk[o.groupCode] ?: 0L) else null
        var capLeft = if (s.capLimitMtk != null) maxOf(0L, s.capLimitMtk - (capPrior ?: 0L)) else Long.MAX_VALUE
        val prior = if (s.basis == QtyBasis.DAY) maxOf(0L, ctx.dayPriorQty[o.offerVersionId] ?: 0L) else null
        val mine = ArrayList<PromoApplied>()
        for (unit in units) {
            var q = 0L
            for (i in unit) q = checkedAdd(q, lines[i].qtyBase)
            val now = outcome(o, s, checkedAdd(q, prior ?: 0L), ctx) ?: continue
            val before = if (prior != null && prior > 0L) outcome(o, s, prior, ctx) else null
            var cash = maxOf(0L, now.cashMtk - (before?.cashMtk ?: 0L))
            val goods = now.goods.mapNotNull { g ->
                val had = before?.goods?.filter { it.sku == g.sku && it.id == g.id }?.fold(0L) { a, x -> checkedAdd(a, x.qty) } ?: 0L
                if (g.qty - had < 1L) null else Goods(g.sku, g.id, g.qty - had, g.prizeNo)
            }
            // cap, then what the unit's lines and the whole memo still cost
            cash = minOf(cash, capLeft)
            val seen = applied + mine
            val payable = unit.map { i -> maxOf(0L, lines[i].grossMtk - seen.filter { it.kind == DiscountKind.OFFER && it.lineIndex == i }.fold(0L) { a, p -> checkedAdd(a, p.valueMtk) }) }
            val unitPayable = payable.fold(0L) { a, p -> checkedAdd(a, p) }
            val memoGross = lines.filter { !it.free }.fold(0L) { a, l -> checkedAdd(a, l.grossMtk) }
            val memoRoom = maxOf(0L, memoGross - seen.filter { it.kind == DiscountKind.OFFER }.fold(0L) { a, p -> checkedAdd(a, p.valueMtk) })
            cash = minOf(cash, unitPayable, memoRoom)
            if (cash >= 1L) {
                val share = LongArray(unit.size) { n -> checkedMul(cash, payable[n]) / unitPayable }
                var left = cash - share.sum()
                while (left > 0L) {
                    var moved = false
                    for (n in unit.indices) if (left > 0L && share[n] < payable[n]) { share[n] = share[n] + 1L; left -= 1L; moved = true }
                    if (!moved) break
                }
                unit.forEachIndexed { n, i ->
                    if (share[n] >= 1L) mine += PromoApplied(i, o.offerId, o.offerVersionId, DiscountKind.OFFER, lines[i].skuId, lines[i].qtyBase, share[n], q,
                        tierNo = now.tierNo, prizeNo = now.cashPrizeNo, priorQtyBase = prior, priorValueMtk = capPrior)
                }
                if (s.capLimitMtk != null) capLeft -= cash
            }
            val first = unit.first()
            for (g in goods) {
                if (g.qty > Promotions.MAX_FREE_QTY_BASE) continue
                if (g.sku) {
                    val price = rewardPrices[g.id] ?: continue
                    mine += PromoApplied(first, o.offerId, o.offerVersionId, DiscountKind.FREE_GOODS, g.id, g.qty, Money.lineGrossMtk(g.qty, price.unitPriceMtk, price.pricePerQty), q,
                        price.unitPriceMtk, price.pricePerQty, tierNo = now.tierNo, prizeNo = g.prizeNo, priorQtyBase = prior, priorValueMtk = capPrior)
                } else {
                    mine += PromoApplied(first, o.offerId, o.offerVersionId, DiscountKind.FREE_GOODS, 0L, g.qty, 0L, q,
                        tierNo = now.tierNo, prizeNo = g.prizeNo, giftId = g.id, priorQtyBase = prior, priorValueMtk = capPrior)
                }
            }
        }
        return mine
    }
}
