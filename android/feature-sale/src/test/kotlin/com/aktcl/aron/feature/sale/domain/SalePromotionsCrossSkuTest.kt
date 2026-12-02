package com.aktcl.aron.feature.sale.domain

import com.aktcl.aron.rules.DiscountKind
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
 * D-PROMO-MECH-01 (cross-SKU free goods, money T1): buy MaxR (100), get Aster (103) free. The free line is the REWARD SKU priced at ITS list price and offset by its
 * `free_goods` row (the net is the bought goods only); it leaves the bag of the reward SKU, not of the bought one; a reward SKU the rep does not hold enough of
 * stops the Save (as same-SKU free goods do); the category subtotal of a reward in a category of its own still adds up.
 */
class SalePromotionsCrossSkuTest {
    private val from = LocalDate(2026, 9, 1); private val to = LocalDate(2026, 12, 31)
    private val nodes = setOf(ScopeRef("route", 10231))
    // buy 20 sticks of 100, get 2 pieces of 103 free, repeating
    private val cross = PromoOffer(7, 70, PromoType.FREE_QTY, from, to, 20, null, null, 103, 2, qualifying = setOf(ProductRef("sku", 100)), crossSku = true)
    private fun ctx(vararg o: PromoOffer) = PromoContext(o.toList(), nodes)
    private fun draft(qty: Long) = SaleDraftOps.setQuantity(Fx.draft(), 100, qty, QtyUnit.STICK)

    @Test fun theFreeLineIsTheRewardSkuAtItsOwnPriceAndTheNetIsTheBoughtGoodsOnly() {
        val r = SaleReviewCalculator.review(draft(45), Fx.catalog, promo = ctx(cross)) // 45 bought = two repeats = 4 Aster free
        val f = r.freeLines.single()
        assertEquals(103L, f.sku.skuId); assertEquals(4L, f.qtyBase)
        assertEquals(4 * 12_500L, f.memoLine.grossMtk)
        val row = r.promo.single()
        assertEquals(DiscountKind.FREE_GOODS, row.kind); assertEquals(103L, row.skuId); assertEquals(0, row.lineIndex); assertEquals(4 * 12_500L, row.valueMtk)
        assertEquals(45 * 8_000L + 4 * 12_500L, r.totals.grossMtk)
        assertEquals(4 * 12_500L, r.totals.offerDiscountMtk)
        assertEquals(45 * 8_000L, r.totals.netMtk)
        assertEquals(2, r.totals.lineCount)
        assertTrue(r.problems.toString(), r.problems.isEmpty())
        // the totals are the shared MemoMath over the same rows
        assertEquals(r.totals, MemoMath.totals(r.lines.map { it.memoLine } + r.freeLines.map { it.memoLine }, r.promo.map { it.toDiscountLine() }, emptyList()))
    }

    @Test fun theRewardLeavesTheStockOfTheRewardSkuNotOfTheBoughtOne() {
        // 25 Aster held: 240 bought = 12 repeats x 2 = 24 Aster free fits; 260 = 26 free does not (the bought MaxR, 400 held, is fine)
        val fits = SaleReviewCalculator.review(draft(240), Fx.catalog, promo = ctx(cross))
        assertTrue(fits.problems.toString(), fits.problems.isEmpty())
        val over = SaleReviewCalculator.review(draft(260), Fx.catalog, promo = ctx(cross))
        val problem = over.problems.filterIsInstance<ReviewProblem.OverStock>().single()
        assertEquals(103L, problem.skuId); assertEquals(26L, problem.requestedBase); assertEquals(25L, problem.heldBase)
        assertFalse(over.canCommit)
        assertFalse("the bought line is not the one over stock", over.lines.single().exceedsStock)
    }

    @Test fun theStockGateOfTheEntryCountsTheRewardOfAnotherSku() {
        val maxr = Fx.catalog.getValue(100)
        assertEquals(mapOf(103L to 4L), SaleReviewCalculator.freeUnitsBySku(maxr, 45, Fx.DATE, ctx(cross), Fx.catalog))
        // the bought SKU's own free units (what the entry gate of that SKU adds to the line) are none: the reward is another SKU's
        assertEquals(0L, SaleReviewCalculator.freeUnitsFor(maxr, 45, Fx.DATE, ctx(cross), Fx.catalog))
        // without the catalog there is no reward price: nothing is given
        assertTrue(SaleReviewCalculator.freeUnitsBySku(maxr, 45, Fx.DATE, ctx(cross)).isEmpty())
    }

    @Test fun aRewardSkuTheCatalogDoesNotHoldGivesNothing() {
        val offer = cross.copy(rewardSkuId = 999)
        val r = SaleReviewCalculator.review(draft(45), Fx.catalog, promo = ctx(offer))
        assertTrue(r.promo.isEmpty()); assertTrue(r.freeLines.isEmpty()); assertEquals(0L, r.totals.offerDiscountMtk)
    }

    @Test fun aRewardInACategoryOfItsOwnHasItsSubtotalSoTheRowsAddUp() {
        val r = SaleReviewCalculator.review(draft(45), Fx.catalog, promo = ctx(cross))
        val lighter = r.categories.single { it.categoryCode == "lighter" }
        assertEquals(4L, lighter.qtyBase); assertEquals(4 * 12_500L, lighter.grossMtk)
        assertEquals(r.totals.grossMtk, r.categories.sumOf { it.grossMtk })
    }

    @Test fun anOfferNotFlaggedCrossIsTheSameSkuOfferAndIgnoresAnotherSkuReward() {
        val r = SaleReviewCalculator.review(draft(45), Fx.catalog, promo = ctx(cross.copy(crossSku = false)))
        assertTrue(r.promo.isEmpty()); assertEquals(0L, r.totals.offerDiscountMtk)
    }

    /** An edit whose bought lines stand keeps the original cross-SKU rows (the reward row names the REWARD SKU; its bought line comes from the stored line number). */
    @Test fun anEditWhoseLinesStandKeepsItsCrossSkuRowAgainstTheBoughtLine() {
        val original = OriginalPromo(
            listOf(OriginalLine(100, 45, 8_000, 1)), listOf(OriginalRow(103, "free_goods", 4, 50_000, 7, 70)), listOf(1),
        )
        val r = SaleReviewCalculator.review(draft(45), Fx.catalog, promo = PromoContext(emptyList(), nodes, original = original)) // the offer is not live any more
        val row = r.promo.single()
        assertEquals(0, row.lineIndex); assertEquals(103L, row.skuId); assertEquals(45L, row.basisQtyBase); assertEquals(70L, row.offerVersionId)
        assertEquals(103L, r.freeLines.single().sku.skuId); assertEquals(12_500L, row.unitPriceMtk)
        assertEquals(45 * 8_000L, r.totals.netMtk)
        assertFalse(r.discountChanged)
    }
}
