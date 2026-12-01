package com.aktcl.aron.backend.sync

import com.aktcl.aron.backend.sync.PromoRecheck.PDisc
import com.aktcl.aron.backend.sync.PromoRecheck.PLine
import com.aktcl.aron.rules.Money
import com.aktcl.aron.rules.ProductRef
import com.aktcl.aron.rules.PromoOffer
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
}
