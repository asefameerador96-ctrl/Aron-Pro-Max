package com.aktcl.aron.rules

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Combo offers (D-PROMO-COMBO-01): the shape the calculator accepts, and the pricing rules a reader of the code expects. The file-driven vectors run in the device and server tests. */
class PromoComboTest {
    private val d = LocalDate(2026, 12, 7)
    private val from = LocalDate(2026, 12, 1)
    private val to = LocalDate(2026, 12, 31)
    private val a = ComboItem(1, 20)
    private val b = ComboItem(2, 10)

    private fun line(sku: Long, qty: Long, price: Long = 1_000, free: Boolean = false) = PromoLine(sku, qty, Money.lineGrossMtk(qty, price, 1), price, 1, free = free)
    private fun pct(bp: Int, vararg items: ComboItem, perSet: Boolean = false, maxSets: Int? = null) =
        PromoOffer(1, 10, PromoType.PCT_DISCOUNT, from, to, discountBp = bp, level = PromoLevel.MEMO, combo = items.toList(), perSet = perSet, maxSets = maxSets)
    private fun price(o: PromoOffer, vararg l: PromoLine, prices: Map<Long, PromoPrice> = emptyMap()) = Promotions.apply(l.toList(), listOf(o), d, emptySet(), prices).applied

    @Test fun aComboNeedsEveryItemInFull() {
        val o = pct(1000, a, b)
        assertTrue(price(o, line(1, 20)).isEmpty())
        assertTrue(price(o, line(1, 20), line(2, 9)).isEmpty())
        assertTrue(price(o, line(1, 19), line(2, 10)).isEmpty())
        assertTrue(price(o, line(1, 20), line(2, 10, free = true)).isEmpty()) // a free line never counts
        val row = price(o, line(1, 20), line(2, 10)).single()
        assertEquals(-1, row.lineIndex); assertEquals(0L, row.skuId); assertEquals(30L, row.qtyBase); assertEquals(3_000L, row.valueMtk)
    }

    @Test fun onceByDefaultAndPerSetBoundedByMaxSets() {
        assertEquals(3_000L, price(pct(1000, a, b), line(1, 100), line(2, 100)).single().valueMtk) // once: only one set's units count
        val once = price(pct(1000, a, b), line(1, 40), line(2, 20)).single()
        assertEquals(30L, once.qtyBase); assertEquals(3_000L, once.valueMtk)
        val perSet = pct(1000, a, b, perSet = true, maxSets = 3)
        assertEquals(60L, price(perSet, line(1, 40), line(2, 25)).single().qtyBase)        // floor(40/20)=2, floor(25/10)=2
        assertEquals(60L, price(perSet, line(1, 40), line(2, 20)).single().qtyBase)
        assertEquals(30L, price(perSet, line(1, 20), line(2, 25)).single().qtyBase)        // the scarcest item decides
        assertEquals(90L, price(perSet, line(1, 1000), line(2, 1000)).single().qtyBase)    // capped at 3 sets
    }

    @Test fun anAmountIsPerSetAndCappedAtTheComboValue() {
        val amt = PromoOffer(2, 20, PromoType.AMOUNT_PER_UNIT, from, to, discountMtkPerUnit = 4_000, level = PromoLevel.MEMO, combo = listOf(a, b), perSet = true, maxSets = 5)
        assertEquals(8_000L, price(amt, line(1, 40), line(2, 20)).single().valueMtk)
        val huge = amt.copy(discountMtkPerUnit = 10_000_000_000L)
        assertEquals(30_000L, price(huge, line(1, 20), line(2, 10)).single().valueMtk)
    }

    @Test fun freeGoodsAreTheRewardSkuAtItsListPriceAndNeedAPrice() {
        val free = PromoOffer(3, 30, PromoType.FREE_QTY, from, to, rewardSkuId = 9, rewardQtyBase = 3, level = PromoLevel.MEMO, combo = listOf(a, b))
        assertTrue(price(free, line(1, 20), line(2, 10)).isEmpty()) // no price for the reward SKU
        val row = price(free, line(2, 10), line(1, 20), prices = mapOf(9L to PromoPrice(500, 1))).single()
        assertEquals(DiscountKind.FREE_GOODS, row.kind); assertEquals(9L, row.skuId); assertEquals(3L, row.qtyBase); assertEquals(1_500L, row.valueMtk)
        assertEquals(0, row.lineIndex) // the first line of the combo
        assertEquals(500L, row.unitPriceMtk)
        val zero = price(free, line(1, 20), line(2, 10), prices = mapOf(9L to PromoPrice(0, 1))).single()
        assertEquals(3L, zero.qtyBase); assertEquals(0L, zero.valueMtk)
    }

    @Test fun theShapeIsCheckedWhenTheOfferIsBuilt() {
        assertFailsWith<IllegalArgumentException> { pct(1000, a) }                                                      // one item
        assertFailsWith<IllegalArgumentException> { pct(1000, a, ComboItem(1, 5)) }                                     // one SKU twice
        assertFailsWith<IllegalArgumentException> { pct(1000, *Array(11) { ComboItem(it + 1L, 1) }) }                   // eleven items
        assertFailsWith<IllegalArgumentException> { pct(1000, a, b, perSet = true) }                                    // per set needs a maximum
        assertFailsWith<IllegalArgumentException> { pct(1000, a, b, maxSets = 2) }                                      // a maximum needs per set
        assertFailsWith<IllegalArgumentException> { pct(1000, a, b, perSet = true, maxSets = 1001) }
        assertFailsWith<IllegalArgumentException> { pct(1000, a, b).copy(thresholdQtyBase = 10) }                       // no threshold of any kind
        assertFailsWith<IllegalArgumentException> { pct(1000, a, b).copy(memoMinValueMtk = 10) }
        assertFailsWith<IllegalArgumentException> { pct(1000, a, b).copy(level = PromoLevel.LINE) }                     // memo level only
        assertFailsWith<IllegalArgumentException> { pct(1000, a, b).copy(qualifying = setOf(ProductRef("sku", 1))) }
        assertFailsWith<IllegalArgumentException> { ComboItem(1, 0) }
        assertFailsWith<IllegalArgumentException> { PromoOffer(1, 10, PromoType.PCT_DISCOUNT, from, to, discountBp = 100, perSet = true, maxSets = 2) } // per set without a combo
        // free goods at memo level only as a combo
        assertFailsWith<IllegalArgumentException> { PromoOffer(1, 10, PromoType.FREE_QTY, from, to, rewardSkuId = 9, rewardQtyBase = 1, level = PromoLevel.MEMO, thresholdQtyBase = 5) }
    }

    @Test fun aComboAndAnEntireMemoOfferShareTheOneMemoSlot() {
        val entire = PromoOffer(4, 40, PromoType.PCT_DISCOUNT, from, to, discountBp = 5000, thresholdQtyBase = 10, level = PromoLevel.MEMO)
        val rows = Promotions.apply(listOf(line(1, 20), line(2, 10)), listOf(pct(1000, a, b), entire), d, emptySet()).applied
        assertEquals(1, rows.size); assertEquals(4L, rows.single().offerId) // 50 percent beats 10 percent
        assertNull(Promotions.apply(listOf(line(1, 19), line(2, 10)), listOf(pct(1000, a, b)), d, emptySet()).applied.singleOrNull())
    }
}
