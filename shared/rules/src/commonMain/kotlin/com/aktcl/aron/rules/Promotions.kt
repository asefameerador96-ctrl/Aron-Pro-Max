package com.aktcl.aron.rules

import kotlinx.datetime.LocalDate

/**
 * Promotions that change the memo price (D-OWNER-PROMO-01), the ONE calculation shared by the phone and the server re-check.
 * Pure integer maths on milli-taka; every discount is rounded ONCE per line, half up ([Money.divHalfUp]); no floats.
 *
 * v1 rules (S-PROMO1 proposal): the `offer_type`s of the offer table with no new type: percent of the line gross, milli-taka per
 * base unit, and free goods of the SAME SKU (buy X get Y free, repeating). A quantity slab is a percent or per-unit offer with
 * [PromoSlabStep]s: the rate of the highest step reached applies to the WHOLE line quantity (not marginal). Stacking is exclusive:
 * at most ONE offer per line, the largest value wins, a tie goes to the lowest offer id, then version id.
 * The offer total is the exact sum of the line values, so [MemoMath] is unchanged: `net = roundToPaisa(gross - offer - drp - qc)`.
 */
enum class PromoType(val wire: String) { PCT_DISCOUNT("pct_discount"), AMOUNT_PER_UNIT("amount_per_unit"), FREE_QTY("free_qty") }

/** A product node a line belongs to or an offer qualifies on: [level] is `category`, `brand`, `variant` or `sku`. */
data class ProductRef(val level: String, val id: Long)

/** A geography/channel node an offer is scoped to or an outlet sits in: [type] is `wing`, `division`, `territory`, `zone`, `route`, `channel`, `sub_channel`. */
data class ScopeRef(val type: String, val id: Long)

/** One quantity step of a slab: from [fromQtyBase] base units the rate applies (exactly one of [bp] / [mtkPerUnit], matching the offer type). */
data class PromoSlabStep(val fromQtyBase: Long, val bp: Int? = null, val mtkPerUnit: Long? = null) {
    init {
        require(fromQtyBase >= 1) { "fromQtyBase must be >= 1" }
        require((bp != null) != (mtkPerUnit != null)) { "a slab step has exactly one of bp / mtkPerUnit" }
        require(bp == null || bp in 1..10_000) { "bp must be 1..10000" }
        require(mtkPerUnit == null || mtkPerUnit >= 1) { "mtkPerUnit must be >= 1" }
    }
}

/** One published offer VERSION (immutable once active); [offerVersionId] is what a memo records in `offer_version_ids`. */
data class PromoOffer(
    val offerId: Long,
    val offerVersionId: Long,
    val type: PromoType,
    val validFrom: LocalDate,
    val validTo: LocalDate,
    val thresholdQtyBase: Long? = null,
    val discountBp: Int? = null,
    val discountMtkPerUnit: Long? = null,
    val rewardSkuId: Long? = null,
    val rewardQtyBase: Long? = null,
    /** Empty = every product. */
    val qualifying: Set<ProductRef> = emptySet(),
    /** Empty = everywhere. */
    val scope: Set<ScopeRef> = emptySet(),
    /** Ascending steps; non-empty turns a percent or per-unit offer into a slab. */
    val slabs: List<PromoSlabStep> = emptyList(),
) {
    init {
        require(validTo >= validFrom) { "validTo must be >= validFrom" }
        require(thresholdQtyBase == null || thresholdQtyBase >= 1) { "thresholdQtyBase must be >= 1" }
        require(slabs.zipWithNext().all { (a, b) -> a.fromQtyBase < b.fromQtyBase }) { "slab steps must ascend strictly" }
        when (type) {
            PromoType.PCT_DISCOUNT -> {
                require(slabs.isNotEmpty() || (discountBp ?: 0) in 1..10_000) { "pct_discount needs discountBp or slabs" }
                require(slabs.all { it.bp != null }) { "pct_discount slab steps carry bp" }
            }
            PromoType.AMOUNT_PER_UNIT -> {
                require(slabs.isNotEmpty() || (discountMtkPerUnit ?: 0) >= 1) { "amount_per_unit needs discountMtkPerUnit or slabs" }
                require(slabs.all { it.mtkPerUnit != null }) { "amount_per_unit slab steps carry mtkPerUnit" }
            }
            PromoType.FREE_QTY -> {
                require(slabs.isEmpty()) { "free_qty has no slabs" }
                require(thresholdQtyBase != null && (rewardQtyBase ?: 0) >= 1) { "free_qty needs thresholdQtyBase and rewardQtyBase" }
            }
        }
    }
}

/** One sale line as the offers see it: [productRefs] must hold the line's sku, variant, brand and category refs. */
data class PromoLine(
    val skuId: Long,
    val qtyBase: Long,
    val grossMtk: Long,
    val unitPriceMtk: Long,
    val pricePerQty: Long = 1L,
    val productRefs: Set<ProductRef> = setOf(ProductRef("sku", skuId)),
) {
    init {
        require(qtyBase >= 0 && grossMtk >= 0 && unitPriceMtk >= 0) { "line numbers must be >= 0" }
        require(pricePerQty >= 1) { "pricePerQty must be >= 1" }
    }
}

/** One applied offer on one line. A free-goods row ([kind] FREE_GOODS) has [qtyBase] = the free units and [valueMtk] = their list value. */
data class PromoApplied(
    val lineIndex: Int,
    val offerId: Long,
    val offerVersionId: Long,
    val kind: DiscountKind,
    val skuId: Long,
    val qtyBase: Long,
    val valueMtk: Long,
    /** The bought quantity the offer was measured on. */
    val basisQtyBase: Long,
) {
    fun toDiscountLine(): DiscountLine = DiscountLine(skuId, qtyBase, valueMtk, kind)
}

data class PromoResult(val applied: List<PromoApplied>) {
    /** Sum of every applied value: the memo's `offer_discount_mtk` (free-goods values are offset by their free line's gross). */
    val offerDiscountMtk: Long get() = applied.fold(0L) { a, p -> checkedAdd(a, p.valueMtk) }
    /** Distinct offer version ids, ascending: the memo's `offer_version_ids`. */
    val offerVersionIds: List<Long> get() = applied.map { it.offerVersionId }.distinct().sorted()
    fun discountLines(): List<DiscountLine> = applied.map { it.toDiscountLine() }
}

object Promotions {
    /** True when [o] is live on [businessDate] (inclusive both ends) and its scope holds [outletNodes] (empty scope = everywhere). */
    fun eligible(o: PromoOffer, businessDate: LocalDate, outletNodes: Set<ScopeRef>): Boolean =
        businessDate >= o.validFrom && businessDate <= o.validTo && (o.scope.isEmpty() || o.scope.any { it in outletNodes })

    /**
     * Applies [offers] to the sale [lines] of one memo on [businessDate] (the Dhaka date of the commit) for an outlet in
     * [outletNodes]. At most one applied row per line; the result is sorted by line index and does not depend on the order of
     * [offers]. Free goods of another SKU than the line (cross-SKU) are not supported in v1: such an offer is ignored.
     */
    fun apply(lines: List<PromoLine>, offers: List<PromoOffer>, businessDate: LocalDate, outletNodes: Set<ScopeRef>): PromoResult {
        val live = offers.filter { eligible(it, businessDate, outletNodes) }
        val out = ArrayList<PromoApplied>()
        lines.forEachIndexed { i, line ->
            var best: PromoApplied? = null
            for (o in live) {
                val c = candidate(i, line, o) ?: continue
                val b = best
                if (b == null || c.valueMtk > b.valueMtk ||
                    (c.valueMtk == b.valueMtk && (c.offerId < b.offerId || (c.offerId == b.offerId && c.offerVersionId < b.offerVersionId)))
                ) best = c
            }
            best?.let { out += it }
        }
        return PromoResult(out)
    }

    private fun candidate(i: Int, line: PromoLine, o: PromoOffer): PromoApplied? {
        if (line.qtyBase < 1) return null
        if (o.qualifying.isNotEmpty() && o.qualifying.none { it in line.productRefs }) return null
        val q = line.qtyBase
        if (o.thresholdQtyBase != null && o.type != PromoType.FREE_QTY && q < o.thresholdQtyBase) return null
        fun row(kind: DiscountKind, qty: Long, value: Long) =
            if (value <= 0L) null else PromoApplied(i, o.offerId, o.offerVersionId, kind, line.skuId, qty, value, q)
        return when (o.type) {
            PromoType.PCT_DISCOUNT -> {
                val bp = if (o.slabs.isNotEmpty()) o.slabs.lastOrNull { q >= it.fromQtyBase }?.bp else o.discountBp
                if (bp == null) null
                else row(DiscountKind.OFFER, q, Money.divHalfUp(checkedMul(line.grossMtk, bp.toLong()), 10_000L))
            }
            PromoType.AMOUNT_PER_UNIT -> {
                val per = if (o.slabs.isNotEmpty()) o.slabs.lastOrNull { q >= it.fromQtyBase }?.mtkPerUnit else o.discountMtkPerUnit
                if (per == null) null
                else row(DiscountKind.OFFER, q, minOf(checkedMul(q, per), line.grossMtk))
            }
            PromoType.FREE_QTY -> {
                if (o.rewardSkuId != null && o.rewardSkuId != line.skuId) return null // cross-SKU: out of v1
                val times = q / o.thresholdQtyBase!!
                if (times < 1) return null
                val free = checkedMul(times, o.rewardQtyBase!!)
                row(DiscountKind.FREE_GOODS, free, Money.lineGrossMtk(free, line.unitPriceMtk, line.pricePerQty))
            }
        }
    }
}
