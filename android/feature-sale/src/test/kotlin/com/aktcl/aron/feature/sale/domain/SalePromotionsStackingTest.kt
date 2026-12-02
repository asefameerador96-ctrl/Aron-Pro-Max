package com.aktcl.aron.feature.sale.domain

import com.aktcl.aron.rules.MemoMath
import com.aktcl.aron.rules.ProductRef
import com.aktcl.aron.rules.PromoOffer
import com.aktcl.aron.rules.PromoType
import com.aktcl.aron.rules.QtyUnit
import com.aktcl.aron.rules.ScopeRef
import kotlinx.datetime.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D-PROMO-MECH-01 (stacking, money T1): two offers flagged stackable apply together on ONE line, the percent first, then the per-unit amount on what is left. The phone shows one offer row
 * for each, the discount lines add up to the offer total, and an edit whose lines stand keeps both rows on the one line.
 */
class SalePromotionsStackingTest {
    private val from = LocalDate(2026, 9, 1); private val to = LocalDate(2026, 12, 31)
    private val nodes = setOf(ScopeRef("route", 10231))
    private val q = setOf(ProductRef("sku", 100))
    private val pct = PromoOffer(5, 50, PromoType.PCT_DISCOUNT, from, to, discountBp = 1000, qualifying = q, stackable = true)
    private val amt = PromoOffer(6, 60, PromoType.AMOUNT_PER_UNIT, from, to, discountMtkPerUnit = 100, qualifying = q, stackable = true)
    private fun ctx(vararg o: PromoOffer, original: OriginalPromo? = null) = PromoContext(o.toList(), nodes, original = original)
    private fun draft(qty: Long) = SaleDraftOps.setQuantity(Fx.draft(), 100, qty, QtyUnit.STICK)

    @Test fun aStackablePercentAndAStackablePerUnitOfferApplyTogetherPercentFirst() {
        val r = SaleReviewCalculator.review(draft(40), Fx.catalog, promo = ctx(amt, pct)) // 40 x 8,000 = 320,000
        assertEquals(listOf(50L, 60L), r.promo.map { it.offerVersionId })
        assertEquals(listOf(0, 0), r.promo.map { it.lineIndex })
        assertEquals(32_000L, r.promo[0].valueMtk)                // 10 percent of the gross
        assertEquals(4_000L, r.promo[1].valueMtk)                 // 40 x 100 mtk off what is left
        assertEquals(36_000L, r.totals.offerDiscountMtk); assertEquals(2, r.totals.discountLineCount)
        assertEquals(2, r.promoTiers.size)
        assertEquals(r.totals, MemoMath.totals(r.lines.map { it.memoLine }, r.promo.map { it.toDiscountLine() }, emptyList()))
        assertTrue(r.problems.toString(), r.problems.isEmpty())
    }

    @Test fun anExclusiveOfferNeverStacksAndTheOldRuleStands() {
        val r = SaleReviewCalculator.review(draft(40), Fx.catalog, promo = ctx(pct.copy(stackable = false), amt))
        assertEquals(1, r.promo.size); assertEquals(32_000L, r.promo.single().valueMtk) // the best single offer, as before
    }

    @Test fun anEditWhoseLinesStandKeepsBothStackedRowsOnTheOneLine() {
        val original = OriginalPromo(
            listOf(OriginalLine(100, 40, 8_000, 1)),
            listOf(OriginalRow(100, "offer", 40, 32_000, 5, 50), OriginalRow(100, "offer", 40, 4_000, 6, 60)), listOf(1, 1),
        )
        val r = SaleReviewCalculator.review(draft(40), Fx.catalog, promo = PromoContext(emptyList(), nodes, original = original)) // neither offer is live any more
        assertEquals(listOf(50L, 60L), r.promo.map { it.offerVersionId }); assertEquals(listOf(0, 0), r.promo.map { it.lineIndex })
        assertEquals(36_000L, r.totals.offerDiscountMtk); assertFalse(r.discountChanged)
    }
}
