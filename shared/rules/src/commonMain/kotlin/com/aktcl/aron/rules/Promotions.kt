package com.aktcl.aron.rules

import kotlinx.datetime.LocalDate

/**
 * Promotions that change the memo price (D-OWNER-PROMO-01), the ONE calculation shared by the phone and the server re-check.
 * Pure integer maths on milli-taka; every discount is rounded ONCE per line, half up ([Money.divHalfUp]); no floats.
 *
 * v1 rules (S-PROMO1 proposal): the `offer_type`s of the offer table with no new type: percent of the line gross, milli-taka per
 * base unit, and free goods of the SAME SKU (buy X get Y free, repeating). A quantity slab is a percent or per-unit offer with
 * [PromoSlabStep]s (tiers by quantity in base units, D-PROMO-SLAB-01): the rate of the ONE tier the line quantity falls in applies to the WHOLE line quantity (not marginal); free-goods
 * offers take tiers too (free units per block of the threshold). Rounding: every line value is rounded ONCE, half up, on integer milli-taka ([Money.divHalfUp]); no floating point. Stacking is exclusive:
 * at most ONE offer per line, the largest value wins, a tie goes to the lowest offer id, then version id.
 * The offer total is the exact sum of the line values, so [MemoMath] is unchanged: `net = roundToPaisa(gross - offer - drp - qc)`.
 *
 * Scope rule (S1-R1): an offer's scope nodes fall into three groups: geography (`wing`, `division`, `territory`, `zone`, `route`), `channel` and `sub_channel`.
 * The outlet must match AT LEAST ONE node of EVERY group the offer names (AND across the groups present, OR within a group). `outletNodes` must therefore carry the
 * outlet's FULL ancestor chain (its wing, division, territory, zone and route) plus its channel and sub-channel; a missing ancestor makes an offer scoped at that level
 * not match. Free-goods lines never earn an offer. Extreme numbers never throw: a discount is capped at the line gross and free units at the bought quantity.
 */
enum class PromoType(val wire: String) { PCT_DISCOUNT("pct_discount"), AMOUNT_PER_UNIT("amount_per_unit"), FREE_QTY("free_qty"), LADDER("ladder") }

/** Where an offer applies: to ONE sale line (`line`), or to the whole memo once a memo threshold is met (`memo`, "Entire Memo", D-PROMO-MECH-01). */
enum class PromoLevel(val wire: String) { LINE("line"), MEMO("memo") }

/** A product node a line belongs to or an offer qualifies on: [level] is `category`, `brand`, `variant` or `sku`. */
data class ProductRef(val level: String, val id: Long)

/** A geography/channel node an offer is scoped to or an outlet sits in: [type] is `wing`, `division`, `territory`, `zone`, `route`, `channel`, `sub_channel`. */
data class ScopeRef(val type: String, val id: Long)

/**
 * One quantity TIER (slab step) of an offer, in BASE units (D-PROMO-SLAB-01). The tier applies to a line whose bought quantity q has [fromQtyBase] <= q and, when [toQtyBase] is set, q <= [toQtyBase]
 * (both ends inclusive; null = open-ended, the top tier). The benefit is exactly one of: [bp] (percent of the line gross, basis points), [mtkPerUnit] (milli-taka off per base unit), or
 * [rewardQtyBase] (free-goods units of the SAME SKU per `thresholdQtyBase` bought, repeating). A step with no [toQtyBase] that is not the last one is the LEGACY form: it runs up to the next step.
 */
data class PromoSlabStep(
    val fromQtyBase: Long, val bp: Int? = null, val mtkPerUnit: Long? = null,
    val toQtyBase: Long? = null, val rewardQtyBase: Long? = null,
) {
    init {
        require(fromQtyBase >= 1) { "fromQtyBase must be >= 1" }
        require(toQtyBase == null || toQtyBase >= fromQtyBase) { "toQtyBase must be >= fromQtyBase" }
        require(listOfNotNull(bp, mtkPerUnit, rewardQtyBase).size == 1) { "a slab step has exactly one of bp / mtkPerUnit / rewardQtyBase" }
        require(bp == null || bp in 1..10_000) { "bp must be 1..10000" }
        require(mtkPerUnit == null || mtkPerUnit >= 1) { "mtkPerUnit must be >= 1" }
        require(rewardQtyBase == null || rewardQtyBase >= 1) { "rewardQtyBase must be >= 1" }
    }

    /** True when a line of [qtyBase] falls in this tier. */
    fun contains(qtyBase: Long): Boolean = qtyBase >= fromQtyBase && (toQtyBase == null || qtyBase <= toQtyBase)
}

/** The most items one combo may list (D-PROMO-COMBO-01). */
const val MAX_COMBO_ITEMS: Int = 10

/** The most sets a per-set combo may be bounded at (D-PROMO-COMBO-01). */
const val MAX_SETS_LIMIT: Int = 1_000

/**
 * One item of a COMBO offer (D-PROMO-COMBO-01): [qtyBase] base units of [skuId] that must be bought in the SAME memo, together with the other items, for one complete set.
 */
data class ComboItem(val skuId: Long, val qtyBase: Long) {
    init {
        require(skuId >= 1) { "a combo item names a SKU" }
        require(qtyBase in 1..Promotions.MAX_FREE_QTY_BASE) { "a combo item quantity is 1..10,000,000 base units" }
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
    /**
     * Free goods only (D-PROMO-MECH-01): true = the reward SKU is a DIFFERENT product from the bought line (buy A, get B free). False (the default, and every offer made before 1.36.0) keeps
     * the same-SKU rule: a line of another SKU than the reward earns nothing.
     */
    val crossSku: Boolean = false,
    /** `line` (the default) or `memo` (D-PROMO-MECH-01). */
    val level: PromoLevel = PromoLevel.LINE,
    /** Memo level only: the memo's qualifying gross (before any offer) must reach this many milli-taka. [thresholdQtyBase] is then the qualifying memo QUANTITY; at least one of the two is set, and when both are, both must hold. */
    val memoMinValueMtk: Long? = null,
    /**
     * True when the offer is flagged `stackable` (the stored `stacking` member, D-PROMO-MECH-01): on ONE line a stackable percent offer and a stackable per-unit offer apply together,
     * the percent first, then the per-unit amount on what is left. Every offer made before is `exclusive` (false), so nothing changes for it. A memo-level offer never stacks on a line; free goods stack BESIDE the cash rows since 1.51.0 (D-MONEY-01).
     */
    val stackable: Boolean = false,
    /**
     * COMBO (D-PROMO-COMBO-01): a memo-level offer (level `memo`) whose condition is this list of SKUs with quantities that must ALL be bought together in one memo (2 to [MAX_COMBO_ITEMS] items, one per SKU).
     * Empty (the default, every offer made before 1.38.0) = not a combo. A combo has no threshold, no value threshold, no qualifying products and no tiers; its benefit is [discountBp] (percent of the
     * combo units' payable value), [discountMtkPerUnit] (the whole amount off PER SET) or free goods ([rewardSkuId] x [rewardQtyBase] per set, valued at the reward SKU's list price).
     */
    val combo: List<ComboItem> = emptyList(),
    /** Combo only: false (the default) = the benefit applies ONCE to a complete set; true = once per complete set, sets = floor of the smallest bought/needed ratio, at most [maxSets]. */
    val perSet: Boolean = false,
    /** Combo with [perSet] only: the most sets one memo can earn (1 to [MAX_SETS_LIMIT]); null otherwise. */
    val maxSets: Int? = null,
    /** LADDER only (lane promo-engine-2): the ladder of tiers; null for every other type. A scheme [PromoSchemes.validate] refuses makes the constructor throw. */
    val scheme: PromoScheme? = null,
    /** Stacking `additive` ("always adds", G-20): the offer is given on top of whatever else applies, capped at what the line or memo still costs. Never together with [stackable]. */
    val additive: Boolean = false,
    /** The offer's group (`offer.group_code`): ladders of one group compete (exclusive) and share the daily cap; other types ignore it. */
    val groupCode: String = "",
) {
    init {
        require(validTo >= validFrom) { "validTo must be >= validFrom" }
        require(!(additive && stackable)) { "an offer is additive or stackable, not both" }
        require((type == PromoType.LADDER) == (scheme != null)) { "a ladder offer carries a scheme, no other type does" }
        if (type == PromoType.LADDER) {
            require(level == PromoLevel.MEMO && !stackable) { "a ladder is stored at memo level and is exclusive or additive" }
            require(thresholdQtyBase == null && discountBp == null && discountMtkPerUnit == null && rewardSkuId == null && rewardQtyBase == null && slabs.isEmpty() && combo.isEmpty() && !crossSku && memoMinValueMtk == null) { "a ladder has only its scheme" }
            val issue = scheme?.let { PromoSchemes.validate(it, qualifying) }
            require(issue == null) { "ladder scheme refused: ${issue?.code} at tier ${issue?.index}" }
        } else {
            require(!additive || level == PromoLevel.LINE) { "an additive offer of an old type is a line offer" }
        }
        require(thresholdQtyBase == null || thresholdQtyBase >= 1) { "thresholdQtyBase must be >= 1" }
        require(!crossSku || (type == PromoType.FREE_QTY && rewardSkuId != null)) { "crossSku needs a free_qty offer with a reward SKU" }
        require(combo.isNotEmpty() || (!perSet && maxSets == null)) { "perSet and maxSets are for a combo" }
        if (combo.isNotEmpty()) {
            require(level == PromoLevel.MEMO) { "a combo is a memo-level offer" }
            require(combo.size in 2..MAX_COMBO_ITEMS && combo.map { it.skuId }.distinct().size == combo.size) { "a combo has 2 to $MAX_COMBO_ITEMS items, one per SKU" }
            require(thresholdQtyBase == null && memoMinValueMtk == null && qualifying.isEmpty() && slabs.isEmpty() && !crossSku) { "a combo has no threshold, no value threshold, no qualifying products, no tiers and no cross_sku flag" }
            require(perSet == (maxSets != null) && (maxSets == null || maxSets in 1..MAX_SETS_LIMIT)) { "a per-set combo needs maxSets 1..$MAX_SETS_LIMIT, a once-only combo has none" }
        }
        require(memoMinValueMtk == null || memoMinValueMtk >= 1) { "memoMinValueMtk must be >= 1" }
        require(level == PromoLevel.MEMO || memoMinValueMtk == null) { "memoMinValueMtk is for a memo-level offer" }
        if (level == PromoLevel.MEMO && type != PromoType.LADDER) {
            require(type != PromoType.FREE_QTY || combo.isNotEmpty()) { "a memo-level offer is a percent or amount benefit (free goods only for a combo)" }
            require(slabs.isEmpty()) { "a memo-level offer has no quantity tiers" }
            require(combo.isNotEmpty() || thresholdQtyBase != null || memoMinValueMtk != null) { "a memo-level offer needs a quantity or a value threshold" }
        }
        require(slabs.zipWithNext().all { (a, b) -> a.fromQtyBase < b.fromQtyBase && (a.toQtyBase == null || a.toQtyBase < b.fromQtyBase) }) { "slab steps must ascend strictly and not overlap" }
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
                require(slabs.all { it.rewardQtyBase != null }) { "free_qty slab steps carry rewardQtyBase" }
                require(if (combo.isNotEmpty()) rewardSkuId != null && (rewardQtyBase ?: 0) >= 1 else thresholdQtyBase != null && (slabs.isNotEmpty() || (rewardQtyBase ?: 0) >= 1)) { "free_qty needs thresholdQtyBase and rewardQtyBase (or slabs); a combo needs a reward SKU and quantity" }
            }
            PromoType.LADDER -> Unit
        }
    }

    /**
     * False for a version the calculator ignores (publish refuses the same shapes): a percent or per-unit rate together with slabs, or a member foreign to the type
     * (a per-unit rate or reward on a percent offer, a percent or reward on a per-unit offer, a rate on a free-goods offer, a flat reward beside free-goods tiers).
     */
    val wellFormed: Boolean
        get() = when (type) {
            PromoType.PCT_DISCOUNT -> (slabs.isEmpty() || discountBp == null) && discountMtkPerUnit == null && rewardSkuId == null && rewardQtyBase == null
            PromoType.AMOUNT_PER_UNIT -> (slabs.isEmpty() || discountMtkPerUnit == null) && discountBp == null && rewardSkuId == null && rewardQtyBase == null
            PromoType.FREE_QTY -> discountBp == null && discountMtkPerUnit == null && (slabs.isEmpty() || rewardQtyBase == null)
            PromoType.LADDER -> scheme != null
        }
}

/** The list price of a REWARD SKU that is not the bought line's own (cross-SKU free goods, D-PROMO-MECH-01): the same two numbers a sale line is priced with. */
data class PromoPrice(val unitPriceMtk: Long, val pricePerQty: Long = 1L) {
    init { require(unitPriceMtk >= 0 && pricePerQty >= 1) { "a price is >= 0 per >= 1 base units" } }
}

/** One sale line as the offers see it: [productRefs] must hold the line's sku, variant, brand and category refs. */
data class PromoLine(
    val skuId: Long,
    val qtyBase: Long,
    val grossMtk: Long,
    val unitPriceMtk: Long,
    val pricePerQty: Long = 1L,
    val productRefs: Set<ProductRef> = setOf(ProductRef("sku", skuId)),
    /** A free-goods (or any non-sale) line: it never earns an offer. */
    val free: Boolean = false,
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
    /**
     * Free goods only: the unit price and `price_per_qty` the free units are valued at (the bought line's own for same-SKU free goods, the REWARD SKU's list price for cross-SKU
     * free goods). A discount row leaves them at their defaults.
     */
    val unitPriceMtk: Long = 0L,
    val pricePerQty: Long = 1L,
    /** Ladder rows (lane promo-engine-2): the 1-based tier that paid; null on every other row. */
    val tierNo: Int? = null,
    /** The 1-based prize entry drawn, on a row a prize gave; null otherwise. */
    val prizeNo: Int? = null,
    /** A gift row (free_goods with no SKU): the gift of the catalogue; [qtyBase] is then pieces and [valueMtk] 0, and there is no memo line. */
    val giftId: Long? = null,
    /** Day-total basis: the outlet's earlier qualifying quantity of the day the row was computed with; null otherwise. */
    val priorQtyBase: Long? = null,
    /** Capped ladder: the cash the outlet already got that day from the offer group, as the row was computed with; null otherwise. */
    val priorValueMtk: Long? = null,
) {
    /** A memo-level row (Entire Memo) belongs to no line and no SKU: [lineIndex] is -1 and [skuId] 0 (the stored row carries no `sku_id` and no `line_no`). */
    val memoLevel: Boolean get() = lineIndex < 0

    fun toDiscountLine(): DiscountLine = DiscountLine(skuId.takeIf { it > 0L }, qtyBase, valueMtk, kind)

    // The valuation price is derived (valueMtk = qtyBase x price), so two rows are equal when the row itself is: the stored fields, as before 1.36.0.
    override fun equals(other: Any?): Boolean = other is PromoApplied && lineIndex == other.lineIndex && offerId == other.offerId && offerVersionId == other.offerVersionId &&
        kind == other.kind && skuId == other.skuId && qtyBase == other.qtyBase && valueMtk == other.valueMtk && basisQtyBase == other.basisQtyBase &&
        tierNo == other.tierNo && prizeNo == other.prizeNo && giftId == other.giftId && priorQtyBase == other.priorQtyBase && priorValueMtk == other.priorValueMtk
    override fun hashCode(): Int = listOf(lineIndex, offerId, offerVersionId, kind, skuId, qtyBase, valueMtk, basisQtyBase, tierNo, prizeNo, giftId, priorQtyBase, priorValueMtk).hashCode()
}

data class PromoResult(val applied: List<PromoApplied>) {
    /** Sum of every applied value: the memo's `offer_discount_mtk` (free-goods values are offset by their free line's gross). */
    val offerDiscountMtk: Long get() = applied.fold(0L) { a, p -> checkedAdd(a, p.valueMtk) }
    /** Distinct offer version ids, ascending: the memo's `offer_version_ids`. */
    val offerVersionIds: List<Long> get() = applied.map { it.offerVersionId }.distinct().sorted()
    fun discountLines(): List<DiscountLine> = applied.map { it.toDiscountLine() }
}

object Promotions {
    private val GEOGRAPHY = setOf("wing", "division", "territory", "zone", "route")

    /**
     * True when [o] is live on [businessDate] (inclusive both ends) and its scope matches [outletNodes]: AND across the groups the scope names (geography, channel,
     * sub_channel), OR within a group; an empty scope is everywhere.
     */
    fun eligible(o: PromoOffer, businessDate: LocalDate, outletNodes: Set<ScopeRef>): Boolean {
        if (businessDate < o.validFrom || businessDate > o.validTo) return false
        if (o.scope.isEmpty()) return true
        val groups = o.scope.groupBy { if (it.type in GEOGRAPHY) "geography" else it.type }
        return groups.values.all { nodes -> nodes.any { it in outletNodes } }
    }

    /**
     * Applies [offers] to the [lines] of one memo on [businessDate] (the Dhaka date of the commit) for an outlet in [outletNodes]. At most one applied row per line, except a stackable pair (percent then per-unit) and a stackable free-goods row beside the cash rows (D-MONEY-01); the
     * result is sorted by line index and does not depend on the order of [offers]. Ignored, deterministically: a version that is not [PromoOffer.wellFormed], every version of an
     * offer id that has TWO live versions on the date, and free goods of another SKU than the line when [rewardPrices] holds no price for that SKU (cross-SKU free goods, D-PROMO-MECH-01:
     * the caller passes the list price of every reward SKU it can price; [freeGoodsBesideCash] false is the rule of phones before 1.51.0 (no free goods beside cash rows), kept so the server can still accept their claims; the phone and the server read the same price list day, so a missing price means "give nothing", never a guess).
     */
    fun apply(
        lines: List<PromoLine>, offers: List<PromoOffer>, businessDate: LocalDate, outletNodes: Set<ScopeRef>,
        rewardPrices: Map<Long, PromoPrice> = emptyMap(), freeGoodsBesideCash: Boolean = true,
        ctx: PromoDayContext = PromoDayContext(),
    ): PromoResult {
        val everyLive = offers.filter { it.wellFormed && eligible(it, businessDate, outletNodes) }.groupBy { it.offerId }.filterValues { it.size == 1 }.values.flatten()
        // Pass A (unchanged since before lane promo-engine-2): the old types with stacking exclusive or stackable. With no additive and no ladder offer the result is exactly this pass.
        val liveAll = everyLive.filter { it.type != PromoType.LADDER && !it.additive }
        val out = legacy(lines, liveAll, rewardPrices, freeGoodsBesideCash)
        // Pass B (G-20): old-type LINE offers flagged additive, in (offer id, version id) order: always added, cash capped at what the line still costs.
        val additive = everyLive.filter { it.type != PromoType.LADDER && it.additive && it.level == PromoLevel.LINE }.sortedWith(compareBy({ it.offerId }, { it.offerVersionId }))
        if (additive.isNotEmpty()) {
            for (i in lines.indices) {
                val line = lines[i]
                if (line.free) continue
                for (o in additive) {
                    val c = runCatching { candidate(i, line, o, rewardPrices) }.getOrNull() ?: continue
                    if (c.kind != DiscountKind.OFFER) { out += c; continue }
                    val taken = out.filter { it.kind == DiscountKind.OFFER && it.lineIndex == i }.fold(0L) { a, p -> a + p.valueMtk }
                    val v = minOf(c.valueMtk, maxOf(0L, line.grossMtk - taken))
                    if (v >= 1L) out += PromoApplied(c.lineIndex, c.offerId, c.offerVersionId, c.kind, c.skuId, c.qtyBase, v, c.basisQtyBase)
                }
            }
        }
        // Pass C: the ladders (PromoLadder).
        val ladders = everyLive.filter { it.type == PromoType.LADDER }
        if (ladders.isNotEmpty()) out += PromoLadder.rows(lines, out, ladders, rewardPrices, ctx)
        return PromoResult(out)
    }

    private fun legacy(lines: List<PromoLine>, liveAll: List<PromoOffer>, rewardPrices: Map<Long, PromoPrice>, freeGoodsBesideCash: Boolean): ArrayList<PromoApplied> {
        val live = liveAll.filter { it.level == PromoLevel.LINE }
        val out = ArrayList<PromoApplied>()
        lines.forEachIndexed { i, line ->
            if (line.free) return@forEachIndexed
            var best: PromoApplied? = null
            val cands = ArrayList<Pair<PromoOffer, PromoApplied>>()
            for (o in live) {
                val c = runCatching { candidate(i, line, o, rewardPrices) }.getOrNull() ?: continue // an arithmetic overflow never stops a sale: that offer simply gives nothing
                cands += o to c
                if (better(c, best)) best = c
            }
            // Stacking (D-PROMO-MECH-01): the best stackable percent offer takes its percent of the line gross, then the best stackable per-unit offer takes its amount off what is left
            // (capped at what is left). The pair applies only when it is worth STRICTLY more than the best single offer (an exclusive or free-goods offer, or either of the two alone).
            val pct = cands.filter { (o, _) -> o.stackable && o.type == PromoType.PCT_DISCOUNT }.map { it.second }.fold(null as PromoApplied?) { a, c -> if (better(c, a)) c else a }
            var amt: PromoApplied? = null
            if (pct != null) {
                val left = line.grossMtk - pct.valueMtk
                for ((o, _) in cands) {
                    if (!o.stackable || o.type != PromoType.AMOUNT_PER_UNIT) continue
                    val c = runCatching { amountRow(i, line, o, left) }.getOrNull() ?: continue
                    if (better(c, amt)) amt = c
                }
            }
            val pairRaw = if (pct != null && amt != null) listOf(pct, amt) else null
            val pair = pairRaw?.takeIf { checkedAdd(it[0].valueMtk, it[1].valueMtk) > (best?.valueMtk ?: 0L) }
            // Free goods beside cash (D-MONEY-01, the vendor's rule: several offers run on one product at once and all add up): a stackable free-goods offer gives its free units IN ADDITION to the stackable
            // cash rows of the line (the pair, else the best single stackable percent or per-unit offer). Order of the rows: percent, per-unit on what is left, free goods. The bundle applies
            // when it is worth strictly more than the best NON-stackable offer of the line (a non-stackable offer keeps largest-wins); otherwise the line falls back to the rule above, unchanged.
            val fg = cands.filter { (o, _) -> o.stackable && o.type == PromoType.FREE_QTY }.map { it.second }.fold(null as PromoApplied?) { a, c -> if (better(c, a)) c else a }
            val cash: List<PromoApplied>? = pairRaw ?: cands.filter { (o, _) -> o.stackable && o.type != PromoType.FREE_QTY }.map { it.second }.fold(null as PromoApplied?) { a, c -> if (better(c, a)) c else a }?.let { listOf(it) }
            if (freeGoodsBesideCash && fg != null && cash != null) {
                val rival = cands.filter { (o, _) -> !o.stackable }.map { it.second }.fold(null as PromoApplied?) { a, c -> if (better(c, a)) c else a }
                val total = cash.fold(fg.valueMtk) { a, r -> checkedAdd(a, r.valueMtk) }
                if (total > (rival?.valueMtk ?: 0L)) { out += cash; out += fg; return@forEachIndexed }
            }
            if (pair != null) { out += pair; return@forEachIndexed }
            best?.let { out += it }
        }
        // Entire Memo (D-PROMO-MECH-01): at most ONE memo-level offer per memo, after the line offers, on what the qualifying lines still cost
        memoRow(lines, out, liveAll.filter { it.level == PromoLevel.MEMO }, rewardPrices)?.let { out += it }
        return out
    }

    /**
     * The best memo-level row, or null. Of each offer: the qualifying SALE lines (a free line never counts; the offer's products, every line when none are listed) give the memo quantity and
     * the memo value (their gross, before any offer); the offer applies once `thresholdQtyBase` (quantity) and `memoMinValueMtk` (value) are met, whichever are set. The benefit is taken on
     * the PAYABLE amount of those lines, their gross less the line offers already applied to them (a percent once, half up; an amount is capped at the payable), so the memo is never discounted
     * below zero. The largest value wins, a tie goes to the lowest offer id, then version id. An arithmetic overflow gives that offer nothing.
     */
    private fun memoRow(lines: List<PromoLine>, applied: List<PromoApplied>, offers: List<PromoOffer>, rewardPrices: Map<Long, PromoPrice>): PromoApplied? {
        var best: PromoApplied? = null
        for (o in offers) {
            val c = runCatching { if (o.combo.isNotEmpty()) comboCandidate(lines, applied, o, rewardPrices) else memoCandidate(lines, applied, o) }.getOrNull() ?: continue
            val b = best
            if (b == null || c.valueMtk > b.valueMtk || (c.valueMtk == b.valueMtk && (c.offerId < b.offerId || (c.offerId == b.offerId && c.offerVersionId < b.offerVersionId)))) best = c
        }
        return best
    }

    private fun memoCandidate(lines: List<PromoLine>, applied: List<PromoApplied>, o: PromoOffer): PromoApplied? {
        val idx = lines.indices.filter { i -> val l = lines[i]; !l.free && l.qtyBase >= 1 && (o.qualifying.isEmpty() || o.qualifying.any { it in l.productRefs }) }
        if (idx.isEmpty()) return null
        var qty = 0L; var gross = 0L
        for (i in idx) { qty = checkedAdd(qty, lines[i].qtyBase); gross = checkedAdd(gross, lines[i].grossMtk) }
        if (o.thresholdQtyBase != null && qty < o.thresholdQtyBase) return null
        if (o.memoMinValueMtk != null && gross < o.memoMinValueMtk) return null
        val taken = applied.filter { it.kind == DiscountKind.OFFER && it.lineIndex in idx }.fold(0L) { a, p -> checkedAdd(a, p.valueMtk) }
        val payable = maxOf(0L, gross - taken)
        val value = when (o.type) {
            PromoType.PCT_DISCOUNT -> minOf(pctOf(payable, o.discountBp ?: return null), payable)
            PromoType.AMOUNT_PER_UNIT -> minOf(o.discountMtkPerUnit ?: return null, payable)
            PromoType.FREE_QTY, PromoType.LADDER -> return null
        }
        return if (value < 1L) null else PromoApplied(-1, o.offerId, o.offerVersionId, DiscountKind.OFFER, 0L, qty, value, qty)
    }

    /**
     * COMBO (D-PROMO-COMBO-01): the row [o] gives on a memo, or null. Every item of [PromoOffer.combo] must be bought in full: the SALE lines of the item's SKU (a free line never counts) give the bought
     * quantity, and the complete sets are the floor of the smallest bought / needed ratio. Fewer than one set gives nothing (a partial set earns nothing). Sets applied: ONE by default, or all complete
     * sets up to [PromoOffer.maxSets] when [PromoOffer.perSet]. The benefit is taken after the line offers, on what the combo's units still cost:
     *  - the combo units of an item (sets x its quantity) are valued at the item's PAYABLE (its lines' gross less the line OFFER rows already applied to them), pro rata `divHalfUp(payable x units, bought)`;
     *  - percent: once, half up, of the sum of those values, never above it; amount: `min(discountMtkPerUnit x sets, that sum)` (`discountMtkPerUnit` is the whole amount off PER SET);
     *  - free goods: `sets x rewardQtyBase` units of the reward SKU at its list price from [rewardPrices] (no price: nothing; beyond [MAX_FREE_QTY_BASE]: nothing; a price of 0 still gives the units).
     * The row of a percent or amount is memo-level (no line, no SKU), quantity = the combo units. The row of free goods sits on the first line of the combo, names the reward SKU and carries its price, like cross-SKU
     * free goods. A value below 1 (percent or amount) gives nothing.
     */
    private fun comboCandidate(lines: List<PromoLine>, applied: List<PromoApplied>, o: PromoOffer, rewardPrices: Map<Long, PromoPrice>): PromoApplied? {
        val perItem = o.combo.map { item -> item to lines.indices.filter { i -> val l = lines[i]; !l.free && l.qtyBase >= 1 && l.skuId == item.skuId } }
        var complete = Long.MAX_VALUE
        val bought = ArrayList<Long>()
        for ((item, idx) in perItem) {
            if (idx.isEmpty()) return null
            val q = idx.fold(0L) { a, i -> checkedAdd(a, lines[i].qtyBase) }
            bought += q
            complete = minOf(complete, q / item.qtyBase)
        }
        if (complete < 1L) return null
        val sets = if (o.perSet) minOf(complete, o.maxSets!!.toLong()) else 1L
        var units = 0L
        for ((item, _) in perItem) units = checkedAdd(units, checkedMul(sets, item.qtyBase))
        if (o.type == PromoType.FREE_QTY) {
            val reward = o.rewardQtyBase ?: return null
            val rsku = o.rewardSkuId ?: return null
            val price = rewardPrices[rsku] ?: return null
            if (reward > MAX_FREE_QTY_BASE / sets) return null
            val free = sets * reward
            val first = perItem.minOf { it.second.min() }
            return PromoApplied(first, o.offerId, o.offerVersionId, DiscountKind.FREE_GOODS, rsku, free, Money.lineGrossMtk(free, price.unitPriceMtk, price.pricePerQty), units, price.unitPriceMtk, price.pricePerQty)
        }
        var base = 0L
        perItem.forEachIndexed { n, (item, idx) ->
            val gross = idx.fold(0L) { a, i -> checkedAdd(a, lines[i].grossMtk) }
            val taken = applied.filter { it.kind == DiscountKind.OFFER && it.lineIndex in idx }.fold(0L) { a, p -> checkedAdd(a, p.valueMtk) }
            val payable = maxOf(0L, gross - taken)
            val mine = checkedMul(sets, item.qtyBase)
            base = checkedAdd(base, if (mine == bought[n]) payable else Money.divHalfUp(checkedMul(payable, mine), bought[n]))
        }
        val value = when (o.type) {
            PromoType.PCT_DISCOUNT -> minOf(pctOf(base, o.discountBp ?: return null), base)
            PromoType.AMOUNT_PER_UNIT -> minOf(checkedMul(o.discountMtkPerUnit ?: return null, sets), base)
            PromoType.FREE_QTY, PromoType.LADDER -> return null
        }
        return if (value < 1L) null else PromoApplied(-1, o.offerId, o.offerVersionId, DiscountKind.OFFER, 0L, units, value, units)
    }

    /** The ONE tier of [o] that a line of [qtyBase] falls in (null = below the first tier, in a gap of a legacy list, or past a closed last tier). Validated tiers never overlap, so at most one matches; of legacy steps the highest reached wins. */
    fun tierFor(o: PromoOffer, qtyBase: Long): PromoSlabStep? = o.slabs.lastOrNull { it.contains(qtyBase) }

    /** `divHalfUp(gross x bp, 10000)` without overflow: the whole multiples of 10,000 of the gross are exact, only the remainder is rounded. */
    private fun pctOf(gross: Long, bp: Int): Long {
        val whole = gross / 10_000L; val rest = gross % 10_000L
        return checkedAdd(checkedMul(whole, bp.toLong()), Money.divHalfUp(rest * bp.toLong(), 10_000L))
    }

    /** True when [c] beats [b] (null = nothing yet): the larger value, then the lower offer id, then the lower version id. */
    private fun better(c: PromoApplied, b: PromoApplied?): Boolean =
        b == null || c.valueMtk > b.valueMtk || (c.valueMtk == b.valueMtk && (c.offerId < b.offerId || (c.offerId == b.offerId && c.offerVersionId < b.offerVersionId)))

    /** The per-unit offer [o] on [line] when only [left] milli-taka of the line gross is left (after a stacked percent): `min(q x per, left)`, capped before multiplying; null below 1. */
    private fun amountRow(i: Int, line: PromoLine, o: PromoOffer, left: Long): PromoApplied? {
        val q = line.qtyBase
        if (q < 1 || left < 1L) return null
        if (o.qualifying.isNotEmpty() && o.qualifying.none { it in line.productRefs }) return null
        if (o.thresholdQtyBase != null && q < o.thresholdQtyBase) return null
        val per = (if (o.slabs.isNotEmpty()) tierFor(o, q)?.mtkPerUnit else o.discountMtkPerUnit) ?: return null
        val v = if (per > left / q) left else q * per
        return if (v < 1L) null else PromoApplied(i, o.offerId, o.offerVersionId, DiscountKind.OFFER, line.skuId, q, v, q)
    }

    /** A cross-SKU free-goods row never carries more free units than a memo line may hold (`memo_line.qty_base` <= 10,000,000): beyond it the offer gives nothing, as for an arithmetic overflow. */
    const val MAX_FREE_QTY_BASE: Long = 10_000_000L

    private fun candidate(i: Int, line: PromoLine, o: PromoOffer, rewardPrices: Map<Long, PromoPrice>): PromoApplied? {
        if (line.qtyBase < 1) return null
        if (o.qualifying.isNotEmpty() && o.qualifying.none { it in line.productRefs }) return null
        val q = line.qtyBase
        if (o.thresholdQtyBase != null && o.type != PromoType.FREE_QTY && q < o.thresholdQtyBase) return null
        fun row(kind: DiscountKind, qty: Long, value: Long, allowZero: Boolean = false, sku: Long = line.skuId, price: PromoPrice? = null) =
            if (value < 0L || (value == 0L && !allowZero)) null
            else PromoApplied(i, o.offerId, o.offerVersionId, kind, sku, qty, value, q, price?.unitPriceMtk ?: 0L, price?.pricePerQty ?: 1L)
        return when (o.type) {
            PromoType.PCT_DISCOUNT -> {
                val bp = if (o.slabs.isNotEmpty()) tierFor(o, q)?.bp else o.discountBp
                if (bp == null) null else row(DiscountKind.OFFER, q, minOf(pctOf(line.grossMtk, bp), line.grossMtk))
            }
            PromoType.AMOUNT_PER_UNIT -> {
                val per = if (o.slabs.isNotEmpty()) tierFor(o, q)?.mtkPerUnit else o.discountMtkPerUnit
                // cap BEFORE multiplying: per > gross / q means q x per > gross
                if (per == null) null else row(DiscountKind.OFFER, q, if (per > line.grossMtk / q) line.grossMtk else q * per)
            }
            PromoType.FREE_QTY -> {
                val cross = o.rewardSkuId != null && o.rewardSkuId != line.skuId
                if (cross && !o.crossSku) return null // same-SKU free goods (the rule of every offer made before 1.36.0): a line of another SKU than the reward earns nothing
                // cross-SKU free goods (D-PROMO-MECH-01): the reward SKU's own list price values the free units; no price, no free goods
                val price = if (cross) (rewardPrices[o.rewardSkuId] ?: return null) else PromoPrice(line.unitPriceMtk, line.pricePerQty)
                val times = q / o.thresholdQtyBase!!
                if (times < 1) return null
                // tiers: the quantity tier of the whole line picks the free units per block of `thresholdQtyBase` (D-PROMO-SLAB-01); no tier, no free goods
                val reward = if (o.slabs.isNotEmpty()) (tierFor(o, q)?.rewardQtyBase ?: return null) else o.rewardQtyBase!!
                // same SKU: never more free than bought (a bound against a bad offer; publish also bounds the reward), cap before multiplying.
                // Cross-SKU: the free units are of ANOTHER pack, so the bought quantity is no bound; the bound is the memo line limit (beyond it the offer gives nothing).
                val free = if (cross) { if (reward > MAX_FREE_QTY_BASE / times) return null else times * reward } else if (reward > q / times) q else times * reward
                // a zero-priced SKU still gives its free units, valued 0 (lead ruling S1-R1)
                row(DiscountKind.FREE_GOODS, free, Money.lineGrossMtk(free, price.unitPriceMtk, price.pricePerQty), allowZero = true, sku = if (cross) o.rewardSkuId!! else line.skuId, price = price)
            }
            PromoType.LADDER -> null
        }
    }
}
