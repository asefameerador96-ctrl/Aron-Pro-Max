package com.aktcl.aron.rules

/**
 * The rule of a LADDER offer (lane promo-engine-2, D-PROMO2-01): a ladder of quantity tiers; a tier is paid once (`flat`) or per whole block (`rate`) and carries one to three
 * benefits (cash, free units of a SKU, gift pieces, or a prize drawn from a weighted list). Stored in `offer_version.rule -> 'scheme'`, served to the phone as the offer member `rule`.
 * These classes hold the values as read; [PromoSchemes.validate] is the ONE judge of a scheme (the server at save, and [PromoOffer] at construction, so a scheme the rules refuse
 * never becomes an offer on the phone or in the re-check).
 */
enum class QtyBasis(val wire: String) { LINE("line"), GROUP("group"), DAY("day") }

enum class TierKind(val wire: String) { FLAT("flat"), RATE("rate") }

/** What a quantity in a hole between two tiers earns: the tier below it (`lower_tier`, the vendor's "highest slab reached") or nothing. */
enum class GapRule(val wire: String) { LOWER_TIER("lower_tier"), NOTHING("nothing") }

enum class BenefitKind(val wire: String) { CASH("cash"), SKU("sku"), GIFT("gift"), PRIZE("prize") }

/** One entry of a prize list: its [weight] and exactly one of [amountMtk], [skuId] with [qty] (base units), or [giftId] with [qty] (pieces). */
data class SchemePrize(val weight: Int, val amountMtk: Long? = null, val skuId: Long? = null, val giftId: Long? = null, val qty: Long? = null)

/** One benefit of a tier: cash ([amountMtk]), free units ([skuId] x [qty] base units), gift pieces ([giftId] x [qty]) or a prize list ([prizes]). */
data class SchemeBenefit(
    val kind: BenefitKind, val amountMtk: Long? = null, val skuId: Long? = null, val giftId: Long? = null, val qty: Long? = null,
    val prizes: List<SchemePrize> = emptyList(),
)

/** One tier: quantities [fromQtyBase]..[toQtyBase] (inclusive; null = open), paid once (`flat`) or per whole [blockQtyBase] (`rate`). */
data class SchemeTier(val fromQtyBase: Long, val toQtyBase: Long? = null, val kind: TierKind = TierKind.FLAT, val blockQtyBase: Long? = null, val benefits: List<SchemeBenefit> = emptyList())

data class PromoScheme(
    val basis: QtyBasis,
    val tiers: List<SchemeTier>,
    /** Below this measured quantity nothing is given. */
    val minQtyBase: Long? = null,
    /** The measured quantity counts up to this much. */
    val maxQtyBase: Long? = null,
    val gapRule: GapRule = GapRule.LOWER_TIER,
    /** Every one of these products must be on a qualifying line of the memo ("A and B together reach N"). */
    val mustInclude: Set<ProductRef> = emptySet(),
    /** G-25: the most cash one outlet gets from the offers of this ladder's group in one day; null (the default) = no cap. */
    val capLimitMtk: Long? = null,
)

/**
 * What the calculator needs beyond the memo itself (lane promo-engine-2): the seed of the prize draw (the memo's family UUID as two longs; none = a prize gives nothing) and what the
 * same outlet already got earlier the same business day: the qualifying quantity per offer version id (day-total basis) and the cash per offer group (the daily cap).
 * The phone fills the maps from its own committed memos and WRITES what it used on each row; the server re-check rebuilds this value from those stated numbers.
 */
data class PromoDayContext(
    val seedHi: Long? = null, val seedLo: Long? = null,
    val dayPriorQty: Map<Long, Long> = emptyMap(),
    val capPriorMtk: Map<String, Long> = emptyMap(),
)

/**
 * The prize draw (D-PROMO2-04): SplitMix64 over the seed, the offer version and the tier. Integers only and no platform call, so the phone and the server pick the same entry.
 * Returns the 0-based index of the picked weight.
 */
object PrizeDraw {
    private const val GOLDEN = -7046029254386353131L // 0x9E3779B97F4A7C15
    private const val M1 = -4658895280553007687L     // 0xBF58476D1CE4E5B9
    private const val M2 = -7723592293110705685L     // 0x94D049BB133111EB

    fun mix(x: Long): Long {
        var z = x + GOLDEN
        z = (z xor (z ushr 30)) * M1
        z = (z xor (z ushr 27)) * M2
        return z xor (z ushr 31)
    }

    fun pick(seedHi: Long, seedLo: Long, offerVersionId: Long, tierNo: Int, weights: List<Int>): Int {
        require(weights.isNotEmpty() && weights.all { it >= 1 }) { "weights must be >= 1" }
        val sum = weights.fold(0L) { a, w -> a + w }
        val x = seedHi xor seedLo.rotateLeft(32) xor (offerVersionId * GOLDEN) xor tierNo.toLong()
        val r = (mix(x) ushr 1) % sum
        var run = 0L
        weights.forEachIndexed { i, w -> run += w; if (r < run) return i }
        return weights.lastIndex
    }
}

/**
 * Publish-time rules of a ladder scheme, shared by the server (save and publish), the calculator (a scheme with an issue is never an offer) and the tests; the portal form mirrors
 * them. Unlike [PromoTiers.validate], gaps between tiers and a closed last tier are ALLOWED (G-17). The issue names the tier [TierIssue.index] (-1 = the scheme itself), the member and a stable code.
 */
object PromoSchemes {
    const val MAX_TIERS = 20
    const val MAX_BENEFITS = 3
    const val MIN_PRIZES = 2
    const val MAX_PRIZES = 6
    const val MAX_WEIGHT = 10_000
    const val MAX_QTY_BASE = 100_000_000L
    const val MAX_MTK = 1_000_000_000_000L

    fun validate(s: PromoScheme, qualifying: Set<ProductRef>, maxQtyBase: Long = MAX_QTY_BASE, maxMtk: Long = MAX_MTK): TierIssue? {
        if (s.tiers.isEmpty()) return TierIssue(-1, "tiers", "tiers_empty")
        if (s.tiers.size > MAX_TIERS) return TierIssue(-1, "tiers", "tiers_too_many")
        if (s.minQtyBase != null && s.minQtyBase !in 1..maxQtyBase) return TierIssue(-1, "min_qty_base", "out_of_range")
        if (s.maxQtyBase != null && (s.maxQtyBase !in 1..maxQtyBase || (s.minQtyBase != null && s.maxQtyBase < s.minQtyBase))) return TierIssue(-1, "max_qty_base", "out_of_range")
        var anyCash = false
        s.tiers.forEachIndexed { i, t ->
            if (t.fromQtyBase !in 1..maxQtyBase) return TierIssue(i, "from_qty_base", "out_of_range")
            if (t.toQtyBase != null && t.toQtyBase !in 1..maxQtyBase) return TierIssue(i, "to_qty_base", "out_of_range")
            if (t.toQtyBase != null && t.toQtyBase < t.fromQtyBase) return TierIssue(i, "to_qty_base", "tier_to_before_from")
            if (t.kind == TierKind.RATE) {
                if (t.blockQtyBase == null) return TierIssue(i, "block_qty_base", "block_required")
                if (t.blockQtyBase !in 1..maxQtyBase) return TierIssue(i, "block_qty_base", "out_of_range")
            } else if (t.blockQtyBase != null) return TierIssue(i, "block_qty_base", "block_not_applicable")
            if (t.benefits.isEmpty()) return TierIssue(i, "benefits", "benefit_required")
            if (t.benefits.size > MAX_BENEFITS || t.benefits.count { it.kind == BenefitKind.CASH } > 1 || t.benefits.count { it.kind == BenefitKind.PRIZE } > 1) return TierIssue(i, "benefits", "benefit_too_many")
            for (b in t.benefits) {
                val ok = when (b.kind) {
                    BenefitKind.CASH -> b.amountMtk != null && b.skuId == null && b.giftId == null && b.qty == null && b.prizes.isEmpty()
                    BenefitKind.SKU -> b.skuId != null && b.skuId >= 1 && b.qty != null && b.amountMtk == null && b.giftId == null && b.prizes.isEmpty()
                    BenefitKind.GIFT -> b.giftId != null && b.giftId >= 1 && b.qty != null && b.amountMtk == null && b.skuId == null && b.prizes.isEmpty()
                    BenefitKind.PRIZE -> b.amountMtk == null && b.skuId == null && b.giftId == null && b.qty == null && s.basis != QtyBasis.DAY
                }
                if (!ok) return TierIssue(i, "benefits", "benefit_shape")
                if (b.amountMtk != null && b.amountMtk !in 1..maxMtk) return TierIssue(i, "benefits", "out_of_range")
                if (b.qty != null && b.qty !in 1..Promotions.MAX_FREE_QTY_BASE) return TierIssue(i, "benefits", "out_of_range")
                if (b.kind == BenefitKind.CASH) anyCash = true
                if (b.kind == BenefitKind.PRIZE) {
                    if (b.prizes.size < MIN_PRIZES) return TierIssue(i, "benefits", "prize_too_few")
                    if (b.prizes.size > MAX_PRIZES) return TierIssue(i, "benefits", "prize_too_many")
                    for (p in b.prizes) {
                        if (p.weight !in 1..MAX_WEIGHT) return TierIssue(i, "benefits", "prize_weight")
                        val shapes = listOf(
                            p.amountMtk != null && p.skuId == null && p.giftId == null && p.qty == null,
                            p.skuId != null && p.skuId >= 1 && p.qty != null && p.amountMtk == null && p.giftId == null,
                            p.giftId != null && p.giftId >= 1 && p.qty != null && p.amountMtk == null && p.skuId == null,
                        )
                        if (shapes.count { it } != 1) return TierIssue(i, "benefits", "benefit_shape")
                        if (p.amountMtk != null && p.amountMtk !in 1..maxMtk) return TierIssue(i, "benefits", "out_of_range")
                        if (p.qty != null && p.qty !in 1..Promotions.MAX_FREE_QTY_BASE) return TierIssue(i, "benefits", "out_of_range")
                        if (p.amountMtk != null) anyCash = true
                    }
                }
            }
        }
        s.tiers.zipWithNext().forEachIndexed { k, (a, b) ->
            val i = k + 1
            if (b.fromQtyBase <= a.fromQtyBase) return TierIssue(i, "from_qty_base", "tiers_not_ascending")
            if (a.toQtyBase == null) return TierIssue(k, "to_qty_base", "tier_open_not_last")
            if (b.fromQtyBase <= a.toQtyBase) return TierIssue(i, "from_qty_base", "tier_overlap")
        }
        if (s.mustInclude.any { it !in qualifying }) return TierIssue(-1, "must_include", "must_include_not_qualifying")
        if (s.capLimitMtk != null) {
            if (s.capLimitMtk !in 1..maxMtk) return TierIssue(-1, "cap", "out_of_range")
            if (!anyCash) return TierIssue(-1, "cap", "cap_needs_cash")
        }
        return null
    }
}
