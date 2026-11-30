package com.aktcl.aron.rules

import kotlinx.datetime.LocalDate
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PromotionsTest {
    private val d = LocalDate(2026, 12, 7)
    private val from = LocalDate(2026, 12, 1)
    private val to = LocalDate(2026, 12, 31)

    private fun line(sku: Long = 1, qty: Long = 10, price: Long = 12_500, per: Long = 1, refs: Set<ProductRef> = setOf(ProductRef("sku", sku), ProductRef("brand", 7))) =
        PromoLine(sku, qty, Money.lineGrossMtk(qty, price, per), price, per, refs)

    private fun pct(id: Long, bp: Int, vid: Long = id * 10, q: Set<ProductRef> = emptySet(), s: Set<ScopeRef> = emptySet(), th: Long? = null, slabs: List<PromoSlabStep> = emptyList()) =
        PromoOffer(id, vid, PromoType.PCT_DISCOUNT, from, to, th, if (slabs.isEmpty()) bp else null, null, null, null, q, s, slabs)

    private fun amt(id: Long, per: Long, q: Set<ProductRef> = emptySet()) =
        PromoOffer(id, id * 10, PromoType.AMOUNT_PER_UNIT, from, to, null, null, per, null, null, q)

    private fun free(id: Long, x: Long, y: Long, sku: Long? = null) =
        PromoOffer(id, id * 10, PromoType.FREE_QTY, from, to, x, null, null, sku, y)

    @Test fun noOffersIsZero() {
        val r = Promotions.apply(listOf(line()), emptyList(), d, emptySet())
        assertEquals(0L, r.offerDiscountMtk); assertTrue(r.offerVersionIds.isEmpty()); assertTrue(r.applied.isEmpty())
    }

    @Test fun percentGoldenAndHalfUp() {
        // 10 x 12,500 = 125,000 mtk; 5 percent = 6,250
        assertEquals(6_250L, Promotions.apply(listOf(line()), listOf(pct(1, 500)), d, emptySet()).offerDiscountMtk)
        // gross 1,001 x 5 bp / 10,000 = 0.5005 -> 1 ; gross 999 -> 0.4995 -> 0 (no row)
        val a = PromoLine(1, 1, 1_001, 1_001)
        assertEquals(1L, Promotions.apply(listOf(a), listOf(pct(1, 5)), d, emptySet()).offerDiscountMtk)
        val b = PromoLine(1, 1, 999, 999)
        assertTrue(Promotions.apply(listOf(b), listOf(pct(1, 5)), d, emptySet()).applied.isEmpty())
        // exactly half: gross 1,000, 5 bp = 0.5 -> 1 (half up)
        assertEquals(1L, Promotions.apply(listOf(PromoLine(1, 1, 1_000, 1_000)), listOf(pct(1, 5)), d, emptySet()).offerDiscountMtk)
    }

    @Test fun amountPerUnitCappedAtGross() {
        assertEquals(10 * 300L, Promotions.apply(listOf(line()), listOf(amt(1, 300)), d, emptySet()).offerDiscountMtk)
        assertEquals(125_000L, Promotions.apply(listOf(line()), listOf(amt(1, 99_999)), d, emptySet()).offerDiscountMtk)
    }

    @Test fun freeGoodsSameSkuRepeats() {
        // buy 6 get 1: 14 bought -> 2 free, valued at list price
        val r = Promotions.apply(listOf(line(qty = 14)), listOf(free(1, 6, 1)), d, emptySet())
        val p = r.applied.single()
        assertEquals(DiscountKind.FREE_GOODS, p.kind); assertEquals(2L, p.qtyBase); assertEquals(25_000L, p.valueMtk)
        assertEquals(14L, p.basisQtyBase)
        assertTrue(Promotions.apply(listOf(line(qty = 5)), listOf(free(1, 6, 1)), d, emptySet()).applied.isEmpty())
        // cross-SKU reward is ignored in v1
        assertTrue(Promotions.apply(listOf(line(qty = 14)), listOf(free(1, 6, 1, sku = 99)), d, emptySet()).applied.isEmpty())
    }

    @Test fun slabWholeQuantityRate() {
        val s = listOf(PromoSlabStep(10, bp = 100), PromoSlabStep(50, bp = 300), PromoSlabStep(100, bp = 500))
        val o = pct(1, 0, slabs = s)
        fun v(q: Long) = Promotions.apply(listOf(line(qty = q)), listOf(o), d, emptySet()).offerDiscountMtk
        assertEquals(0L, v(9))
        assertEquals(1_250L, v(10)) // 10 x 12,500 x 1%
        assertEquals(Money.divHalfUp(49 * 12_500L * 100, 10_000), v(49))
        assertEquals(Money.divHalfUp(50 * 12_500L * 300, 10_000), v(50))
        assertEquals(Money.divHalfUp(100 * 12_500L * 500, 10_000), v(100))
        assertEquals(Money.divHalfUp(99 * 12_500L * 300, 10_000), v(99)) // 99 still in the 50 step
    }

    @Test fun thresholdOnPercent() {
        val o = pct(1, 500, th = 5)
        assertTrue(Promotions.apply(listOf(line(qty = 4)), listOf(o), d, emptySet()).applied.isEmpty())
        assertEquals(1, Promotions.apply(listOf(line(qty = 5)), listOf(o), d, emptySet()).applied.size)
    }

    @Test fun validityInclusiveAndScope() {
        val o = pct(1, 500, s = setOf(ScopeRef("route", 5)))
        assertEquals(1, Promotions.apply(listOf(line()), listOf(o), from, setOf(ScopeRef("route", 5))).applied.size)
        assertEquals(1, Promotions.apply(listOf(line()), listOf(o), to, setOf(ScopeRef("route", 5), ScopeRef("zone", 1))).applied.size)
        assertTrue(Promotions.apply(listOf(line()), listOf(o), LocalDate(2026, 11, 30), setOf(ScopeRef("route", 5))).applied.isEmpty())
        assertTrue(Promotions.apply(listOf(line()), listOf(o), LocalDate(2027, 1, 1), setOf(ScopeRef("route", 5))).applied.isEmpty())
        assertTrue(Promotions.apply(listOf(line()), listOf(o), d, setOf(ScopeRef("route", 6))).applied.isEmpty())
        assertTrue(Promotions.apply(listOf(line()), listOf(o), d, emptySet()).applied.isEmpty())
    }

    @Test fun qualifyingProducts() {
        val brand = pct(1, 500, q = setOf(ProductRef("brand", 7)))
        val other = pct(2, 500, q = setOf(ProductRef("brand", 8)))
        assertEquals(1, Promotions.apply(listOf(line()), listOf(brand, other), d, emptySet()).applied.size)
        assertEquals(1L, Promotions.apply(listOf(line()), listOf(brand, other), d, emptySet()).applied.single().offerId)
    }

    @Test fun exclusiveBestWinsTieLowestId() {
        val big = pct(5, 1_000); val small = pct(3, 100)
        assertEquals(5L, Promotions.apply(listOf(line()), listOf(small, big), d, emptySet()).applied.single().offerId)
        val tieA = pct(9, 500); val tieB = pct(4, 500)
        assertEquals(4L, Promotions.apply(listOf(line()), listOf(tieA, tieB), d, emptySet()).applied.single().offerId)
    }

    @Test fun totalsFeedMemoMathUnchanged() {
        val l = line(); val r = Promotions.apply(listOf(l), listOf(pct(1, 333)), d, emptySet())
        val t = MemoMath.totals(listOf(MemoLine(1, l.qtyBase, l.grossMtk, l.unitPriceMtk)), r.discountLines(), emptyList())
        assertEquals(r.offerDiscountMtk, t.offerDiscountMtk)
        assertEquals(Money.roundToPaisaHalfUp(l.grossMtk - r.offerDiscountMtk), t.netMtk)
        assertEquals(listOf(10L), r.offerVersionIds)
    }

    @Test fun freeGoodsLeaveNetUnchangedWithTheirFreeLine() {
        val sale = line(qty = 12); val r = Promotions.apply(listOf(sale), listOf(free(1, 6, 1)), d, emptySet())
        val freeQty = r.applied.single().qtyBase
        val freeLine = MemoLine.priced(1, freeQty, 12_500)
        val t = MemoMath.totals(listOf(MemoLine(1, 12, sale.grossMtk), freeLine), r.discountLines(), emptyList())
        assertEquals(sale.grossMtk, t.netMtk)
    }

    @Test fun badOffersRejected() {
        assertFailsWith<IllegalArgumentException> { PromoOffer(1, 1, PromoType.PCT_DISCOUNT, to, from, discountBp = 5) }
        assertFailsWith<IllegalArgumentException> { PromoOffer(1, 1, PromoType.PCT_DISCOUNT, from, to) }
        assertFailsWith<IllegalArgumentException> { PromoOffer(1, 1, PromoType.FREE_QTY, from, to, thresholdQtyBase = 6) }
        assertFailsWith<IllegalArgumentException> { pct(1, 0, slabs = listOf(PromoSlabStep(10, bp = 1), PromoSlabStep(10, bp = 2))) }
        assertFailsWith<IllegalArgumentException> { PromoSlabStep(1, bp = 1, mtkPerUnit = 1) }
    }

    // ---- properties: random worlds, 2,000 seeds ----

    private fun world(r: Random): Triple<List<PromoLine>, List<PromoOffer>, Set<ScopeRef>> {
        val lines = List(r.nextInt(1, 6)) {
            val sku = r.nextLong(1, 5); val price = r.nextLong(0, 50_000); val per = if (r.nextInt(4) == 0) 20L else 1L; val q = r.nextLong(0, 120)
            PromoLine(sku, q, Money.lineGrossMtk(q, price, per), price, per, setOf(ProductRef("sku", sku), ProductRef("brand", sku % 2 + 7)))
        }
        val nodes = setOf(ScopeRef("route", r.nextLong(1, 3)), ScopeRef("channel", 1))
        val offers = List(r.nextInt(0, 7)) { k ->
            val id = k + 1L
            val f = LocalDate(2026, 12, r.nextInt(1, 10)); val t = LocalDate(2026, 12, r.nextInt(10, 20))
            val q = if (r.nextBoolean()) emptySet() else setOf(ProductRef(if (r.nextBoolean()) "sku" else "brand", r.nextLong(1, 9)))
            val sc = if (r.nextBoolean()) emptySet() else setOf(ScopeRef("route", r.nextLong(1, 4)))
            when (r.nextInt(4)) {
                0 -> PromoOffer(id, id * 10, PromoType.PCT_DISCOUNT, f, t, null, r.nextInt(1, 10_001), qualifying = q, scope = sc)
                1 -> PromoOffer(id, id * 10, PromoType.AMOUNT_PER_UNIT, f, t, null, null, r.nextLong(1, 5_000), qualifying = q, scope = sc)
                2 -> PromoOffer(id, id * 10, PromoType.FREE_QTY, f, t, r.nextLong(1, 12), null, null, null, r.nextLong(1, 4), q, sc)
                else -> PromoOffer(id, id * 10, PromoType.PCT_DISCOUNT, f, t, null, null, null, null, null, q, sc,
                    listOf(PromoSlabStep(r.nextLong(1, 20), bp = r.nextInt(1, 500)), PromoSlabStep(r.nextLong(20, 60), bp = r.nextInt(500, 1500))))
            }
        }
        return Triple(lines, offers, nodes)
    }

    @Test fun propertiesHoldOverRandomWorlds() {
        repeat(2_000) { seed ->
            val r = Random(seed)
            val (lines, offers, nodes) = world(r)
            val day = LocalDate(2026, 12, r.nextInt(1, 21))
            val res = Promotions.apply(lines, offers, day, nodes)
            // deterministic, order independent in offers
            assertEquals(res, Promotions.apply(lines, offers.shuffled(Random(seed + 1)), day, nodes), "offer order seed $seed")
            assertEquals(res, Promotions.apply(lines, offers, day, nodes), "repeat seed $seed")
            // at most one row per line, sorted, sum invariant, bounded by gross for money rows
            assertEquals(res.applied.map { it.lineIndex }.distinct(), res.applied.map { it.lineIndex }, "one per line seed $seed")
            assertEquals(res.applied.map { it.lineIndex }.sorted(), res.applied.map { it.lineIndex })
            assertEquals(res.applied.sumOf { it.valueMtk }, res.offerDiscountMtk)
            res.applied.forEach { p ->
                assertTrue(p.valueMtk >= 1)
                if (p.kind == DiscountKind.OFFER) assertTrue(p.valueMtk <= lines[p.lineIndex].grossMtk, "cap seed $seed")
                val o = offers.single { it.offerVersionId == p.offerVersionId }
                assertTrue(Promotions.eligible(o, day, nodes), "eligible seed $seed")
                // optimal: no single eligible offer alone beats the chosen one on that line
                val alone = offers.mapNotNull { x -> Promotions.apply(listOf(lines[p.lineIndex]), listOf(x), day, nodes).applied.singleOrNull() }
                assertTrue(alone.all { it.valueMtk <= p.valueMtk }, "best seed $seed")
            }
            // lines shuffled: each line keeps its own result
            val perm = lines.indices.shuffled(Random(seed + 2))
            val sh = Promotions.apply(perm.map { lines[it] }, offers, day, nodes)
            val a = res.applied.associate { it.lineIndex to it.copy(lineIndex = 0) }
            val b = sh.applied.associate { perm[it.lineIndex] to it.copy(lineIndex = 0) }
            assertEquals(a, b, "line order seed $seed")
            // memo totals stay consistent with MemoMath
            val t = MemoMath.totals(lines.map { MemoLine(it.skuId, it.qtyBase, it.grossMtk, it.unitPriceMtk, it.pricePerQty) }, res.discountLines(), emptyList())
            assertEquals(res.offerDiscountMtk, t.offerDiscountMtk)
            // outside every validity window nothing applies
            assertTrue(Promotions.apply(lines, offers, LocalDate(2027, 6, 1), nodes).applied.isEmpty())
        }
    }
}
