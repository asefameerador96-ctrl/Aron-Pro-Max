package com.aktcl.aron.rules

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Quantity tiers (D-PROMO-SLAB-01): the shared calculation and the publish-time validation. The file-driven vectors run in the device and server tests. */
class PromoTiersTest {
    private val d = LocalDate(2026, 12, 7)
    private val from = LocalDate(2026, 12, 1)
    private val to = LocalDate(2026, 12, 31)
    private val maxQty = 100_000_000L
    private val maxMtk = 1_000_000_000_000L

    private fun line(qty: Long, price: Long = 12_500, per: Long = 1) = PromoLine(1, qty, Money.lineGrossMtk(qty, price, per), price, per)
    private fun pct(vararg t: PromoSlabStep) = PromoOffer(1, 10, PromoType.PCT_DISCOUNT, from, to, slabs = t.toList())
    private fun v(o: PromoOffer, q: Long) = Promotions.apply(listOf(line(q)), listOf(o), d, emptySet()).applied.singleOrNull()

    @Test fun exactlyOneTierAppliesAtEachBoundary() {
        val o = pct(PromoSlabStep(10, bp = 100, toQtyBase = 49), PromoSlabStep(50, bp = 300, toQtyBase = 99), PromoSlabStep(100, bp = 500))
        assertNull(v(o, 0)); assertNull(v(o, 9))
        assertEquals(1_250L, v(o, 10)?.valueMtk)                       // 10 x 12,500 x 1%
        assertEquals(Money.divHalfUp(49 * 12_500L * 100, 10_000), v(o, 49)?.valueMtk)
        assertEquals(Money.divHalfUp(50 * 12_500L * 300, 10_000), v(o, 50)?.valueMtk)
        assertEquals(Money.divHalfUp(99 * 12_500L * 300, 10_000), v(o, 99)?.valueMtk)
        assertEquals(Money.divHalfUp(100 * 12_500L * 500, 10_000), v(o, 100)?.valueMtk)
        assertEquals(Money.divHalfUp(9_999_999 * 12_500L * 500, 10_000), v(o, 9_999_999)?.valueMtk) // the open top tier
        assertEquals(10L, Promotions.tierFor(o, 49)?.fromQtyBase)
        assertEquals(50L, Promotions.tierFor(o, 50)?.fromQtyBase)
    }

    @Test fun aClosedLastTierGivesNothingAboveIt() {
        val o = pct(PromoSlabStep(10, bp = 100, toQtyBase = 19))
        assertEquals(Money.divHalfUp(19 * 12_500L * 100, 10_000), v(o, 19)?.valueMtk)
        assertNull(v(o, 20))
    }

    @Test fun freeGoodsTiersPickTheRewardPerBlock() {
        val o = PromoOffer(2, 20, PromoType.FREE_QTY, from, to, thresholdQtyBase = 6, rewardSkuId = 1,
            slabs = listOf(PromoSlabStep(6, rewardQtyBase = 1, toQtyBase = 11), PromoSlabStep(12, rewardQtyBase = 2, toQtyBase = 23), PromoSlabStep(24, rewardQtyBase = 3)))
        fun free(q: Long) = Promotions.apply(listOf(line(q)), listOf(o), d, emptySet()).applied.singleOrNull()?.qtyBase
        assertNull(free(5)); assertEquals(1L, free(6)); assertEquals(1L, free(11)); assertEquals(4L, free(12)); assertEquals(6L, free(23)); assertEquals(12L, free(24))
        assertTrue(o.wellFormed)
        // a flat reward beside tiers is a malformed version: ignored, never priced
        assertTrue(!PromoOffer(2, 20, PromoType.FREE_QTY, from, to, thresholdQtyBase = 6, rewardSkuId = 1, rewardQtyBase = 1, slabs = o.slabs).wellFormed)
    }

    @Test fun badStepsRejected() {
        assertFailsWith<IllegalArgumentException> { PromoSlabStep(5, bp = 1, toQtyBase = 4) }
        assertFailsWith<IllegalArgumentException> { PromoSlabStep(5, bp = 1, rewardQtyBase = 1) }
        assertFailsWith<IllegalArgumentException> { pct(PromoSlabStep(1, bp = 1, toQtyBase = 10), PromoSlabStep(10, bp = 2)) } // overlap
    }

    private fun bp(f: Long, t: Long?, v: Long) = TierDraft(f, t, bp = v)

    @Test fun validationFindsTheFirstProblem() {
        fun check(tiers: List<TierDraft>, type: PromoType = PromoType.PCT_DISCOUNT, th: Long? = null) = PromoTiers.validate(type, tiers, th, maxQty, maxMtk)
        assertNull(check(listOf(bp(10, 49, 100), bp(50, null, 300))))
        assertEquals(TierIssue(1, "from_qty_base", "tier_overlap"), check(listOf(bp(10, 50, 100), bp(50, null, 300))))
        assertEquals(TierIssue(1, "from_qty_base", "tier_gap"), check(listOf(bp(10, 49, 100), bp(51, null, 300))))
        assertEquals(TierIssue(1, "to_qty_base", "tier_last_not_open"), check(listOf(bp(10, 49, 100), bp(50, 99, 300))))
        assertEquals(TierIssue(0, "tiers", "tiers_empty"), check(emptyList()))
        assertNull(check(listOf(TierDraft(6, 11, rewardQtyBase = 1), TierDraft(12, null, rewardQtyBase = 2)), PromoType.FREE_QTY, 6))
    }
}
