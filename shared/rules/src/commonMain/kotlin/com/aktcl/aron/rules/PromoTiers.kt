package com.aktcl.aron.rules

/** One tier as an admin enters it (D-PROMO-SLAB-01), before it is a [PromoSlabStep]: quantities in BASE units, exactly one benefit member set. */
data class TierDraft(val fromQtyBase: Long, val toQtyBase: Long?, val bp: Long? = null, val mtkPerUnit: Long? = null, val rewardQtyBase: Long? = null)

/** The first thing wrong with a tier list: the [index] of the tier, the member it concerns ([field], a contract member name) and a stable [code]. */
data class TierIssue(val index: Int, val field: String, val code: String)

/**
 * Publish-time rules of quantity tiers (D-PROMO-SLAB-01), shared by the server (save and publish) and the tests; the portal form mirrors them for early feedback.
 * A tier list is valid when: it has 1..[MAX_TIERS] tiers in ASCENDING order of `from`; each tier carries exactly the one benefit its offer type uses
 * (`bp` 1..10000 for a percent offer, `mtk_per_unit` >= 1 for a per-unit offer, `reward_qty_base` >= 1 for free goods); every tier but the last states its `to` and the NEXT tier starts
 * at `to + 1` (no overlap and no gap after the first threshold); the last tier is open-ended (no `to`), so every quantity from the first `from` up has exactly one tier.
 * Free goods: the offer's `threshold_qty_base` is the block size, each tier's reward is at most that block (never more free than bought) and the first tier starts at or above it.
 * Percent and per-unit tiers replace the offer's own `threshold_qty_base` (the first tier's `from` is the threshold), so none may be set beside them.
 */
object PromoTiers {
    const val MAX_TIERS = 20

    fun validate(type: PromoType, tiers: List<TierDraft>, thresholdQtyBase: Long?, maxQtyBase: Long, maxMtkPerUnit: Long, crossSku: Boolean = false): TierIssue? {
        if (tiers.isEmpty()) return TierIssue(0, "tiers", "tiers_empty")
        if (tiers.size > MAX_TIERS) return TierIssue(MAX_TIERS, "tiers", "tiers_too_many")
        if (type == PromoType.LADDER) return TierIssue(0, "tiers", "tiers_not_applicable") // a ladder has its own scheme (PromoSchemes)
        if (type != PromoType.FREE_QTY && thresholdQtyBase != null) return TierIssue(0, "threshold_qty_base", "threshold_not_applicable_with_tiers")
        if (type == PromoType.FREE_QTY && thresholdQtyBase == null) return TierIssue(0, "threshold_qty_base", "threshold_required_with_tiers")
        tiers.forEachIndexed { i, t ->
            if (t.fromQtyBase !in 1..maxQtyBase) return TierIssue(i, "from_qty_base", "out_of_range")
            if (t.toQtyBase != null && t.toQtyBase !in 1..maxQtyBase) return TierIssue(i, "to_qty_base", "out_of_range")
            if (t.toQtyBase != null && t.toQtyBase < t.fromQtyBase) return TierIssue(i, "to_qty_base", "tier_to_before_from")
            val field: String; val value: Long?; val others: List<Long?>
            when (type) {
                PromoType.PCT_DISCOUNT -> { field = "discount_bp"; value = t.bp; others = listOf(t.mtkPerUnit, t.rewardQtyBase) }
                PromoType.AMOUNT_PER_UNIT -> { field = "discount_mtk_per_unit"; value = t.mtkPerUnit; others = listOf(t.bp, t.rewardQtyBase) }
                PromoType.FREE_QTY -> { field = "reward_qty_base"; value = t.rewardQtyBase; others = listOf(t.bp, t.mtkPerUnit) }
                PromoType.LADDER -> return TierIssue(0, "tiers", "tiers_not_applicable")
            }
            if (value == null) return TierIssue(i, field, "tier_benefit_required")
            if (others.any { it != null }) return TierIssue(i, field, "tier_benefit_not_applicable")
            when (type) {
                PromoType.PCT_DISCOUNT -> if (value !in 1L..10_000L) return TierIssue(i, field, "out_of_range")
                PromoType.AMOUNT_PER_UNIT -> if (value !in 1L..maxMtkPerUnit) return TierIssue(i, field, "out_of_range")
                PromoType.FREE_QTY -> {
                    if (value !in 1L..maxQtyBase) return TierIssue(i, field, "out_of_range")
                    // never more free than bought: a reward above one block of the threshold is refused (the calculator also caps the free units at the bought quantity)
                    // (cross-SKU free goods are of another pack, so the bound does not apply: D-PROMO-MECH-01)
                    if (!crossSku && value > thresholdQtyBase!!) return TierIssue(i, field, "exceeds_threshold")
                }
                PromoType.LADDER -> Unit
            }
        }
        if (type == PromoType.FREE_QTY && tiers.first().fromQtyBase < thresholdQtyBase!!) return TierIssue(0, "from_qty_base", "tier_below_threshold")
        tiers.zipWithNext().forEachIndexed { k, (a, b) ->
            val i = k + 1
            if (b.fromQtyBase <= a.fromQtyBase) return TierIssue(i, "from_qty_base", "tiers_not_ascending")
            if (a.toQtyBase == null) return TierIssue(k, "to_qty_base", "tier_open_not_last")
            if (b.fromQtyBase <= a.toQtyBase) return TierIssue(i, "from_qty_base", "tier_overlap")
            if (b.fromQtyBase > a.toQtyBase + 1) return TierIssue(i, "from_qty_base", "tier_gap")
        }
        if (tiers.last().toQtyBase != null) return TierIssue(tiers.size - 1, "to_qty_base", "tier_last_not_open")
        return null
    }

    /** The tiers as the calculator's steps. Call only on a list that passed [validate]. */
    fun toSteps(tiers: List<TierDraft>): List<PromoSlabStep> =
        tiers.map { PromoSlabStep(it.fromQtyBase, it.bp?.toInt(), it.mtkPerUnit, it.toQtyBase, it.rewardQtyBase) }
}
