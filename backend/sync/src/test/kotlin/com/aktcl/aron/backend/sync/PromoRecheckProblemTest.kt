package com.aktcl.aron.backend.sync

import com.aktcl.aron.backend.sync.PromoRecheck.PDisc
import com.aktcl.aron.backend.sync.PromoRecheck.PLine
import com.aktcl.aron.rules.Money
import com.aktcl.aron.rules.ProductRef
import com.aktcl.aron.rules.PromoOffer
import com.aktcl.aron.rules.PromoPrice
import com.aktcl.aron.rules.PromoType
import com.aktcl.aron.rules.ScopeRef
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The comparison core of [PromoRecheck] with no database: what the phone states against what the shared calculation recomputes. */
class PromoRecheckProblemTest {
    private val day = LocalDate(2027, 1, 3)
    private val price = 12_500L
    private val pct = PromoOffer(5, 50, PromoType.PCT_DISCOUNT, LocalDate(2026, 12, 1), LocalDate(2027, 12, 31), discountBp = 1000, qualifying = setOf(ProductRef("sku", 1)))
    private val free = PromoOffer(6, 60, PromoType.FREE_QTY, LocalDate(2026, 12, 1), LocalDate(2027, 12, 31), 20, null, null, 1, 2)
    private val refs = mapOf(1L to setOf(ProductRef("sku", 1), ProductRef("brand", 7)))

    private fun line(q: Long, kind: String = "sale", p: Long = price, gross: Long = q * p, sku: Long = 1) = PLine(sku, q, gross, p, 1, kind)
    private fun disc(kind: String, q: Long, v: Long, ver: Long) = PDisc(kind, 1, q, v, ver)
    private fun run(offers: List<PromoOffer>, ids: List<Long>, lines: List<PLine>, ds: List<PDisc>, nodes: Set<ScopeRef> = emptySet(), date: LocalDate = day) =
        PromoRecheck.problem(offers, ids, lines, ds, date, nodes, refs)

    @Test fun matchingPercentRowPasses() {
        val v = Money.divHalfUp(40 * price * 1000, 10_000)
        assertNull(run(listOf(pct), listOf(50), listOf(line(40)), listOf(disc("offer", 40, v, 50))))
    }

    @Test fun wrongValueWrongQtyWrongVersionFail() {
        val v = Money.divHalfUp(40 * price * 1000, 10_000)
        assertNotNull(run(listOf(pct), listOf(50), listOf(line(40)), listOf(disc("offer", 40, v + 1, 50))))
        assertNotNull(run(listOf(pct), listOf(50), listOf(line(40)), listOf(disc("offer", 39, v, 50))))
        assertNotNull(run(listOf(pct), listOf(51), listOf(line(40)), listOf(disc("offer", 40, v, 50))))
    }

    @Test fun claimingNothingWhereAnOfferAppliesIsAMismatchOfTheClaimNotInvented() {
        assertNotNull(run(listOf(pct), listOf(50), listOf(line(40)), emptyList()))
    }

    @Test fun outsideTheValidityOrScopeTheClaimFails() {
        val v = Money.divHalfUp(40 * price * 1000, 10_000)
        assertNotNull(run(listOf(pct), listOf(50), listOf(line(40)), listOf(disc("offer", 40, v, 50)), date = LocalDate(2028, 1, 1)))
        val scoped = pct.copy(scope = setOf(ScopeRef("route", 9)))
        assertNotNull(run(listOf(scoped), listOf(50), listOf(line(40)), listOf(disc("offer", 40, v, 50)), nodes = setOf(ScopeRef("route", 8))))
        assertNull(run(listOf(scoped), listOf(50), listOf(line(40)), listOf(disc("offer", 40, v, 50)), nodes = setOf(ScopeRef("route", 9))))
    }

    @Test fun freeGoodsNeedTheirFreeLineAtTheBoughtPriceAndValue() {
        val v = 4 * price
        val d = listOf(disc("free_goods", 4, v, 60))
        assertNull(run(listOf(free), listOf(60), listOf(line(45), line(4, "promo_free")), d))
        val missing = run(listOf(free), listOf(60), listOf(line(45)), d)
        assertTrue(missing!!.startsWith("free goods lines"), missing)
        assertNotNull(run(listOf(free), listOf(60), listOf(line(45), line(5, "promo_free")), d), "wrong quantity")
        // S-R2 B4: a free line priced at zero (net would drop by the row's value), or at another price, or of another SKU, is refused
        assertNotNull(run(listOf(free), listOf(60), listOf(line(45), line(4, "promo_free", p = 0)), d), "free line at zero price")
        assertNotNull(run(listOf(free), listOf(60), listOf(line(45), line(4, "promo_free", p = price - 1)), d), "free line at another price")
        assertNotNull(run(listOf(free), listOf(60), listOf(line(45), line(4, "promo_free", gross = 1)), d), "free line gross not the row value")
        assertNotNull(run(listOf(free), listOf(60), listOf(line(45), line(4, "promo_free", sku = 2)), d), "free line of another SKU")
        // an extra free line with no row
        assertNotNull(run(listOf(pct), listOf(), listOf(line(10), line(1, "promo_free")), emptyList()))
    }

    @Test fun twoClaimedOffersTheBestWinsPerLine() {
        val pctVal = Money.divHalfUp(45 * price * 1000, 10_000)
        // 45 sticks: percent = 56,250 mtk, free 4 sticks = 50,000 mtk: the percent wins, so a claimed free-goods row is wrong
        assertNull(run(listOf(pct, free), listOf(50), listOf(line(45)), listOf(disc("offer", 45, pctVal, 50))))
        assertNotNull(run(listOf(pct, free), listOf(60), listOf(line(45), line(4, "promo_free")), listOf(disc("free_goods", 4, 4 * price, 60))))
    }

    // ---- cross-SKU free goods (D-PROMO-MECH-01): buy 20 of sku 1, get 2 of sku 2 free; sku 2 is listed at 30,000 mtk per base unit
    private val cross = PromoOffer(7, 70, PromoType.FREE_QTY, LocalDate(2026, 12, 1), LocalDate(2027, 12, 31), 20, null, null, 2, 2, qualifying = setOf(ProductRef("sku", 1)), crossSku = true)
    private val rewardPrice = 30_000L
    private val prices = mapOf(2L to PromoPrice(rewardPrice, 1))
    private fun crossRun(offers: List<PromoOffer>, ids: List<Long>, lines: List<PLine>, ds: List<PDisc>, p: Map<Long, PromoPrice> = prices) =
        PromoRecheck.problem(offers, ids, lines, ds, day, emptySet(), refs, p)
    private fun crossDisc(qty: Long = 4, value: Long = 4 * rewardPrice, sku: Long = 2) = listOf(PDisc("free_goods", sku, qty, value, 70))

    @Test fun crossSkuFreeGoodsNeedTheirFreeLineOfTheRewardSkuAtTheRewardPrice() {
        val ok = listOf(line(45), line(4, "promo_free", p = rewardPrice, sku = 2))
        assertNull(crossRun(listOf(cross), listOf(70), ok, crossDisc()))
        // the free line of the BOUGHT sku, at the bought price, or at a price the list does not hold, or of the wrong quantity, is refused
        assertNotNull(crossRun(listOf(cross), listOf(70), listOf(line(45), line(4, "promo_free")), crossDisc()), "free line of the bought SKU")
        assertNotNull(crossRun(listOf(cross), listOf(70), listOf(line(45), line(4, "promo_free", p = rewardPrice + 1, sku = 2)), crossDisc()), "reward at another price")
        assertNotNull(crossRun(listOf(cross), listOf(70), listOf(line(45), line(4, "promo_free", p = rewardPrice, sku = 2)), crossDisc(value = 4 * rewardPrice + 1)), "wrong value")
        assertNotNull(crossRun(listOf(cross), listOf(70), listOf(line(45)), crossDisc()), "row with no free line")
        assertNotNull(crossRun(listOf(cross), listOf(70), listOf(line(45), line(5, "promo_free", p = rewardPrice, sku = 2)), crossDisc()), "wrong free quantity")
    }

    @Test fun aCrossSkuClaimIsRefusedWhenTheRewardHasNoListPriceOrTheOfferIsNotFlagged() {
        val ok = listOf(line(45), line(4, "promo_free", p = rewardPrice, sku = 2))
        // no price for the reward SKU on the price list day: the server recomputes no row, so the claim does not hold
        assertNotNull(crossRun(listOf(cross), listOf(70), ok, crossDisc(), p = emptyMap()))
        // the same claim against an offer that is not flagged cross-SKU
        assertNotNull(crossRun(listOf(cross.copy(crossSku = false)), listOf(70), ok, crossDisc()))
    }

    @Test fun aMemoThatClaimsNoCrossSkuOfferIsNotInventedOne() {
        // an older app: nothing claimed, nothing recomputed against it (the under-discount counter judges it elsewhere)
        assertNull(crossRun(listOf(), listOf(), listOf(line(45)), emptyList()))
    }

    // ---- stacking (D-PROMO-MECH-01): a stackable percent (10 percent) and a stackable per-unit offer (100 mtk a stick) on one line, percent first
    private val stPct = pct.copy(offerId = 8, offerVersionId = 80, stackable = true)
    private val stAmt = PromoOffer(9, 90, PromoType.AMOUNT_PER_UNIT, LocalDate(2026, 12, 1), LocalDate(2027, 12, 31), discountMtkPerUnit = 100, qualifying = setOf(ProductRef("sku", 1)), stackable = true)

    @Test fun twoStackedOffersNeedBothRowsPercentFirstThenTheAmountOnWhatIsLeft() {
        val p = Money.divHalfUp(40 * price * 1000, 10_000)         // 10 percent of the gross
        val a = minOf(40 * 100L, 40 * price - p)                    // 4,000 off what is left
        val both = listOf(disc("offer", 40, p, 80), disc("offer", 40, a, 90))
        assertNull(run(listOf(stPct, stAmt), listOf(80, 90), listOf(line(40)), both))
        // one row only, the amount taken on the gross instead of what is left, or the wrong order of claims: refused
        assertNotNull(run(listOf(stPct, stAmt), listOf(80), listOf(line(40)), listOf(disc("offer", 40, p, 80))), "the second offer is missing")
        assertNotNull(run(listOf(stPct, stAmt), listOf(80, 90), listOf(line(40)), listOf(disc("offer", 40, p, 80), disc("offer", 40, a + 1, 90))), "a different amount")
        // an exclusive pair is the old rule: the best single offer
        assertNull(run(listOf(stPct.copy(stackable = false), stAmt), listOf(80), listOf(line(40)), listOf(disc("offer", 40, p, 80))))
        assertNotNull(run(listOf(stPct.copy(stackable = false), stAmt), listOf(80, 90), listOf(line(40)), both))
    }

    // ---- free goods beside cash (D-MONEY-01, 1.51.0): a stackable free-goods offer gives its free units IN ADDITION to the stackable cash row
    private val stFree = free.copy(offerId = 10, offerVersionId = 100, stackable = true)

    @Test fun stackableFreeGoodsBesideACashRowNeedBothRowsAndTheFreeLine() {
        val p = Money.divHalfUp(45 * price * 1000, 10_000)
        val fv = 4 * price // 45 bought = 2 blocks of 20, 2 free each
        val rows = listOf(disc("offer", 45, p, 80), disc("free_goods", 4, fv, 100))
        val ls = listOf(line(45), line(4, "promo_free"))
        assertNull(run(listOf(stPct, stFree), listOf(80, 100), ls, rows))
        assertNotNull(run(listOf(stPct, stFree), listOf(80, 100), listOf(line(45)), listOf(disc("offer", 45, p, 80))), "the free-goods row is missing")
        assertNotNull(run(listOf(stPct, stFree), listOf(80, 100), listOf(line(45)), listOf(rows[1])), "the cash row is missing")
        // the free line must be there: a free-goods row without its line is a mismatch
        assertNotNull(run(listOf(stPct, stFree), listOf(80, 100), listOf(line(45)), rows))
        // a non-stackable free-goods offer keeps largest-wins: the 10 percent (56,250) is worth more than 4 free sticks (50,000), one row
        assertNull(run(listOf(stPct, stFree.copy(stackable = false)), listOf(80), listOf(line(45)), listOf(disc("offer", 45, p, 80))))
        assertNotNull(run(listOf(stPct, stFree.copy(stackable = false)), listOf(80, 100), ls, rows))
    }

    @Test fun anOlderAppsSingleClaimIsNeverAMismatchBecauseOnlyTheClaimedVersionsAreJudged() {
        // an app before 1.51.0 claims the best single offer: only that version is named, so the check recomputes that offer alone and finds no gap (it under-discounts, never over-discounts)
        val p = Money.divHalfUp(45 * price * 1000, 10_000)
        assertNull(run(listOf(stPct), listOf(80), listOf(line(45)), listOf(disc("offer", 45, p, 80))))
    }

    @Test fun anOlderPhonesClaimUnderTheOldRuleOnTwoLinesIsStillAccepted() {
        // D-MONEY-08: 5 percent (stackable) and 2 free per 20 (stackable), both on sku 1. Line A, 19 sticks: no free block, the percent wins. Line B, 40 sticks: 4 free (50,000) beat 5 percent (25,000).
        // A phone before 1.51.0 uses the best single offer per line: rows [A:percent, B:free goods]. The new rule would add the percent to line B, so the claim must be judged under the old rule too.
        val p5 = stPct.copy(discountBp = 500)
        val a = Money.divHalfUp(19 * price * 500, 10_000)
        val old = listOf(disc("offer", 19, a, 80), disc("free_goods", 4, 4 * price, 100))
        val ls = listOf(line(19), line(40), line(4, "promo_free"))
        assertNull(run(listOf(p5, stFree), listOf(80, 100), ls, old))
        // the new rule's own rows (percent and free goods on line B) hold as well
        val b = Money.divHalfUp(40 * price * 500, 10_000)
        assertNull(run(listOf(p5, stFree), listOf(80, 100), ls, listOf(disc("offer", 19, a, 80), disc("offer", 40, b, 80), disc("free_goods", 4, 4 * price, 100))))
        // a value that fits neither rule is still a mismatch
        assertNotNull(run(listOf(p5, stFree), listOf(80, 100), ls, listOf(disc("offer", 19, a + 1, 80), disc("free_goods", 4, 4 * price, 100))))
    }

    // ---- combo (D-PROMO-COMBO-01): sku 1 x 20 (12,500 a stick) and sku 2 x 10 (priced 4,000 a stick) bought together, 10 percent off the combo units
    private val combo = PromoOffer(31, 310, PromoType.PCT_DISCOUNT, LocalDate(2026, 12, 1), LocalDate(2027, 12, 31), discountBp = 1000, level = com.aktcl.aron.rules.PromoLevel.MEMO,
        combo = listOf(com.aktcl.aron.rules.ComboItem(1, 20), com.aktcl.aron.rules.ComboItem(2, 10)))
    private fun comboLines(q1: Long, q2: Long) = listOf(line(q1), line(q2, p = 4_000, sku = 2))
    private val comboValue = Money.divHalfUp((20 * price + 10 * 4_000L) * 1000, 10_000)
    private fun memoDisc(qty: Long, v: Long) = PDisc("offer", null, qty, v, 310)

    @Test fun aClaimedComboRowHoldsAndAWrongOneIsMismatched() {
        assertNull(run(listOf(combo), listOf(310), comboLines(20, 10), listOf(memoDisc(30, comboValue))))
        assertNotNull(run(listOf(combo), listOf(310), comboLines(20, 10), listOf(memoDisc(30, comboValue + 1))), "a different value")
        assertNotNull(run(listOf(combo), listOf(310), comboLines(20, 10), listOf(memoDisc(20, comboValue))), "a different quantity")
        // a combo claimed on a PARTIAL set (a tampered phone): the server recomputes nothing, so the claim does not hold
        assertNotNull(run(listOf(combo), listOf(310), comboLines(20, 9), listOf(memoDisc(30, comboValue))))
        assertNotNull(run(listOf(combo), listOf(310), listOf(line(20)), listOf(memoDisc(30, comboValue))))
    }

    @Test fun aMemoOfAnOlderPhoneThatClaimsNoComboIsNotInventedOneAndTheCounterJudgesIt() {
        // the older phone skipped the combo offer (a memo-level offer with no threshold): nothing claimed, nothing recomputed against it (accepted, counted by promo_not_applied elsewhere)
        assertNull(run(listOf(), listOf(), comboLines(20, 10), emptyList()))
        // a memo that claims the combo's version but states no row is a claim that does not hold
        assertNotNull(run(listOf(combo), listOf(310), comboLines(20, 10), emptyList()))
    }

    @Test fun aComboPricedAsAnEntireMemoOfferIsMismatched() {
        // a phone that read the combo as a percent off the whole memo (here with a third line of another SKU) states a row the combo rule does not recompute
        val extra = listOf(line(20), line(10, p = 4_000, sku = 2), line(5, p = 1_000, sku = 3))
        val wrong = Money.divHalfUp((20 * price + 10 * 4_000L + 5 * 1_000L) * 1000, 10_000)
        assertNotNull(run(listOf(combo), listOf(310), extra, listOf(memoDisc(35, wrong))))
        assertNull(run(listOf(combo), listOf(310), extra, listOf(memoDisc(30, comboValue))))
    }

    @Test fun comboFreeGoodsNeedTheirFreeLineOfTheRewardSkuAtItsListPrice() {
        val freeCombo = PromoOffer(33, 330, PromoType.FREE_QTY, LocalDate(2026, 12, 1), LocalDate(2027, 12, 31), rewardSkuId = 9, rewardQtyBase = 3, level = com.aktcl.aron.rules.PromoLevel.MEMO,
            combo = combo.combo)
        val prices = mapOf(9L to PromoPrice(500, 1))
        val d = listOf(PDisc("free_goods", 9, 3, 1_500, 330))
        val ok = comboLines(20, 10) + PLine(9, 3, 1_500, 500, 1, "promo_free")
        assertNull(PromoRecheck.problem(listOf(freeCombo), listOf(330), ok, d, day, emptySet(), refs, prices))
        // no free line, or one of another price, or no list price for the reward SKU: refused
        assertNotNull(PromoRecheck.problem(listOf(freeCombo), listOf(330), comboLines(20, 10), d, day, emptySet(), refs, prices))
        assertNotNull(PromoRecheck.problem(listOf(freeCombo), listOf(330), comboLines(20, 10) + PLine(9, 3, 1_500, 600, 1, "promo_free"), d, day, emptySet(), refs, prices))
        assertNotNull(PromoRecheck.problem(listOf(freeCombo), listOf(330), ok, d, day, emptySet(), refs, emptyMap()))
    }
}
