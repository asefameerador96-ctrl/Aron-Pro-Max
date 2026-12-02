package com.aktcl.aron.feature.sale.domain

import com.aktcl.aron.rules.ComboItem
import com.aktcl.aron.rules.DiscountKind
import com.aktcl.aron.rules.MemoMath
import com.aktcl.aron.rules.Money
import com.aktcl.aron.rules.ProductRef
import com.aktcl.aron.rules.PromoLevel
import com.aktcl.aron.rules.PromoOffer
import com.aktcl.aron.rules.PromoType
import com.aktcl.aron.rules.QtyUnit
import com.aktcl.aron.rules.ScopeRef
import kotlinx.datetime.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D-PROMO-COMBO-01 (Combo, money T1): a memo-level offer whose condition is a list of SKUs with quantities that must ALL be bought together. MaxR (100, 8,000 mtk a stick) 20 and Odd (106, 7,935
 * mtk a stick) 20 make one set. A partial set gives nothing; the benefit shows as ONE memo-level row (percent and amount) or as a free line of the reward SKU (free goods) and lowers the net; an edit
 * whose lines stand keeps it; the rules read from the served JSON, and an older phone's reading of a combo offer is a skip.
 */
class SalePromotionsComboTest {
    private val from = LocalDate(2026, 9, 1); private val to = LocalDate(2026, 12, 31)
    private val nodes = setOf(ScopeRef("route", 10231))
    private val items = listOf(ComboItem(100, 20), ComboItem(106, 20))
    private val pct = PromoOffer(31, 310, PromoType.PCT_DISCOUNT, from, to, discountBp = 1000, level = PromoLevel.MEMO, combo = items)
    private val amount = PromoOffer(32, 320, PromoType.AMOUNT_PER_UNIT, from, to, discountMtkPerUnit = 50_000, level = PromoLevel.MEMO, combo = items, perSet = true, maxSets = 2)
    private val free = PromoOffer(33, 330, PromoType.FREE_QTY, from, to, rewardSkuId = 103, rewardQtyBase = 2, level = PromoLevel.MEMO, combo = items)
    private val linePct = PromoOffer(5, 50, PromoType.PCT_DISCOUNT, from, to, discountBp = 1000, qualifying = setOf(ProductRef("sku", 100)))
    private fun ctx(vararg o: PromoOffer, original: OriginalPromo? = null) = PromoContext(o.toList(), nodes, original = original)
    private fun draft(maxr: Long, odd: Long = 0): SaleDraft {
        var d = SaleDraftOps.setQuantity(Fx.draft(), 100, maxr, QtyUnit.STICK)
        if (odd > 0) d = SaleDraftOps.setQuantity(d, 106, odd, QtyUnit.STICK)
        return d
    }

    @Test fun aPartialSetGivesNothing() {
        for ((a, b) in listOf(20L to 0L, 0L to 20L, 19L to 20L, 20L to 19L)) {
            val r = SaleReviewCalculator.review(draft(a, b), Fx.catalog, promo = ctx(pct, amount, free))
            assertTrue("$a/$b ${r.promo}", r.promo.isEmpty()); assertEquals(0L, r.totals.offerDiscountMtk); assertTrue(r.freeLines.isEmpty())
        }
    }

    @Test fun aCompleteSetGivesOneMemoLevelRowAndLowersTheNet() {
        val r = SaleReviewCalculator.review(draft(20, 20), Fx.catalog, promo = ctx(pct)) // 160,000 + 158,700 = 318,700 mtk
        val row = r.promo.single()
        assertTrue(row.memoLevel); assertEquals(0L, row.skuId); assertEquals(40L, row.qtyBase); assertEquals(DiscountKind.OFFER, row.kind)
        assertEquals(Money.divHalfUp(318_700L * 1000, 10_000), row.valueMtk) // 31,870
        assertEquals(318_700L, r.totals.grossMtk); assertEquals(31_870L, r.totals.offerDiscountMtk)
        assertEquals(1, r.totals.discountLineCount)
        assertNull(row.toDiscountLine().skuId)
        assertTrue(r.problems.toString(), r.problems.isEmpty())
        assertEquals(r.totals, MemoMath.totals(r.lines.map { it.memoLine } + r.freeLines.map { it.memoLine }, r.promo.map { it.toDiscountLine() }, emptyList()))
    }

    @Test fun theBenefitOnlyTakesTheComboUnitsShareOfWhatIsBought() {
        // 30 MaxR + 20 Odd: one set (20 + 20); the 10 extra MaxR are outside it
        val r = SaleReviewCalculator.review(draft(30, 20), Fx.catalog, promo = ctx(pct))
        val base = Money.divHalfUp(30 * 8_000L * 20, 30) + 158_700L // 160,000 + 158,700
        assertEquals(Money.divHalfUp(base * 1000, 10_000), r.promo.single().valueMtk)
    }

    @Test fun perSetAppliesOncePerCompleteSetUpToTheMaximum() {
        val one = SaleReviewCalculator.review(draft(20, 20), Fx.catalog, promo = ctx(amount))
        assertEquals(50_000L, one.promo.single().valueMtk); assertEquals(40L, one.promo.single().qtyBase)
        val two = SaleReviewCalculator.review(draft(45, 41), Fx.catalog, promo = ctx(amount)) // two complete sets
        assertEquals(100_000L, two.promo.single().valueMtk); assertEquals(80L, two.promo.single().qtyBase)
        val capped = SaleReviewCalculator.review(draft(100, 100), Fx.catalog, promo = ctx(amount)) // five sets, at most two
        assertEquals(100_000L, capped.promo.single().valueMtk)
        // without per_set a double quantity is still one set
        val once = SaleReviewCalculator.review(draft(40, 40), Fx.catalog, promo = ctx(amount.copy(perSet = false, maxSets = null)))
        assertEquals(50_000L, once.promo.single().valueMtk)
    }

    @Test fun theComboComesAfterTheLineOfferAndIsTakenOnWhatStillIsPayable() {
        val r = SaleReviewCalculator.review(draft(20, 20), Fx.catalog, promo = ctx(linePct, pct))
        assertEquals(listOf(0, -1), r.promo.map { it.lineIndex })
        assertEquals(16_000L, r.promo[0].valueMtk) // 10 percent of 160,000 on MaxR
        assertEquals(Money.divHalfUp((318_700L - 16_000L) * 1000, 10_000), r.promo[1].valueMtk)
    }

    @Test fun freeGoodsOfAComboAreAFreeLineOfTheRewardSkuOffsetByItsRow() {
        val r = SaleReviewCalculator.review(draft(20, 20), Fx.catalog, promo = ctx(free))
        val f = r.freeLines.single()
        assertEquals(103L, f.sku.skuId); assertEquals(2L, f.qtyBase); assertEquals(2 * 12_500L, f.memoLine.grossMtk)
        val row = r.promo.single()
        assertEquals(DiscountKind.FREE_GOODS, row.kind); assertEquals(103L, row.skuId); assertEquals(0, row.lineIndex); assertFalse(row.memoLevel)
        assertEquals(318_700L + 25_000L, r.totals.grossMtk); assertEquals(25_000L, r.totals.offerDiscountMtk); assertEquals(318_700L, r.totals.netMtk)
        assertTrue(r.problems.toString(), r.problems.isEmpty())
        // a reward SKU the rep does not hold enough of stops the Save, as cross-SKU free goods do
        val short = SaleReviewCalculator.review(draft(20, 20), Fx.catalog + (103L to Fx.catalog.getValue(103).copy(stockBase = 1)), promo = ctx(free))
        assertFalse(short.canCommit)
    }

    @Test fun anEditWhoseLinesStandKeepsTheComboRowsAsTheyWere() {
        val lines = listOf(OriginalLine(100, 20, 8_000, 1), OriginalLine(106, 20, 7_935, 1))
        val memoRow = OriginalPromo(lines, listOf(OriginalRow(0, "offer", 40, 31_870, 31, 310)))
        val a = SaleReviewCalculator.review(draft(20, 20), Fx.catalog, promo = PromoContext(emptyList(), nodes, original = memoRow)) // the offer is not live any more
        assertTrue(a.promo.single().memoLevel); assertEquals(31_870L, a.totals.offerDiscountMtk); assertFalse(a.discountChanged)
        // the free-goods row of a combo sits on the first combo line, which also carries a line-offer row: it keeps its place
        val both = OriginalPromo(lines, listOf(OriginalRow(100, "offer", 20, 16_000, 5, 50), OriginalRow(103, "free_goods", 2, 25_000, 33, 330)), listOf(1, 1))
        val b = SaleReviewCalculator.review(draft(20, 20), Fx.catalog, promo = PromoContext(emptyList(), nodes, original = both))
        assertEquals(2, b.promo.size); assertEquals(103L, b.freeLines.single().sku.skuId); assertEquals(41_000L, b.totals.offerDiscountMtk); assertFalse(b.discountChanged)
        // an edit that breaks the set is priced again: no combo
        val c = SaleReviewCalculator.review(draft(20, 19), Fx.catalog, promo = ctx(pct, original = memoRow))
        assertTrue(c.promo.isEmpty()); assertTrue(c.discountChanged)
    }

    @Test fun theServedJsonIsReadByThePhoneWithItsComboMembers() {
        val json = """[{"id":31,"offer_version_id":310,"offer_type":"pct_discount","level":"memo","valid_from":"2026-09-01","valid_to":"2026-12-31","threshold_qty_base":null,"discount_bp":1000,
            "discount_mtk_per_unit":null,"reward_sku_id":null,"reward_qty_base":null,"qualifying":[],"scope":[],"tiers":[],"cross_sku":false,"min_memo_value_mtk":null,"stacking":"exclusive",
            "combo":[{"sku_id":100,"qty_base":20},{"sku_id":106,"qty_base":20}],"per_set":true,"max_sets":3,"title_en":"Combo"}]"""
        val o = PromoBundle.offers(json).single()
        assertEquals(items, o.combo); assertTrue(o.perSet); assertEquals(3, o.maxSets); assertEquals(PromoLevel.MEMO, o.level)
        // a combo of one item, a repeated SKU, or a threshold beside it is refused by the shared rules: the offer is skipped, never priced on a guess
        assertTrue(PromoBundle.offers(json.replace("""{"sku_id":106,"qty_base":20}""", "")).isEmpty())
        assertTrue(PromoBundle.offers(json.replace("106", "100")).isEmpty())
        assertTrue(PromoBundle.offers(json.replace(""""threshold_qty_base":null""", """"threshold_qty_base":10""")).isEmpty())
    }

    /**
     * An OLDER phone knows no `combo`: it reads the offer as a memo-level offer with no threshold (a combo has none), which the shared rules refuse, so it skips the offer, its memo claims nothing
     * and the server accepts it untouched and counts it `promo_not_applied`. Here that reading: the same offer without its combo members.
     */
    @Test fun anOlderPhonesReadingOfAComboIsAMemoOfferWithNoThresholdWhichIsSkipped() {
        val json = """[{"id":31,"offer_version_id":310,"offer_type":"pct_discount","level":"memo","valid_from":"2026-09-01","valid_to":"2026-12-31","threshold_qty_base":null,"discount_bp":1000,
            "qualifying":[],"scope":[],"tiers":[],"title_en":"Combo"}]"""
        assertTrue(PromoBundle.offers(json).isEmpty())
        val free = """[{"id":33,"offer_version_id":330,"offer_type":"free_qty","level":"memo","valid_from":"2026-09-01","valid_to":"2026-12-31","threshold_qty_base":null,"reward_sku_id":103,"reward_qty_base":2,
            "qualifying":[],"scope":[],"tiers":[],"title_en":"Combo"}]"""
        assertTrue(PromoBundle.offers(free).isEmpty())
    }
}
