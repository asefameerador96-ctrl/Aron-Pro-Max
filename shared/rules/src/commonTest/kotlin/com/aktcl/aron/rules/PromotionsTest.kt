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

    // ---- S1-R1: scope groups, free lines, extremes, ill-formed offers, zero price ----

    private val chain = setOf(ScopeRef("wing", 1), ScopeRef("division", 2), ScopeRef("territory", 3), ScopeRef("zone", 4), ScopeRef("route", 5), ScopeRef("channel", 2), ScopeRef("sub_channel", 6))
    private fun n(o: PromoOffer, nodes: Set<ScopeRef> = chain) = Promotions.apply(listOf(line()), listOf(o), d, nodes).applied.size

    @Test fun mixedScopeIsAndAcrossGroupsOrWithin() {
        val zoneAndChannel = pct(1, 500, s = setOf(ScopeRef("zone", 4), ScopeRef("channel", 2)))
        assertEquals(1, n(zoneAndChannel))
        assertEquals(0, n(zoneAndChannel, chain - ScopeRef("channel", 2) + ScopeRef("channel", 9)), "right zone, wrong channel")
        assertEquals(0, n(zoneAndChannel, chain - ScopeRef("zone", 4) + ScopeRef("zone", 8)), "right channel, wrong zone")
        // OR within the geography group: a route or a zone, either one
        val routeOrZone = pct(2, 500, s = setOf(ScopeRef("route", 99), ScopeRef("zone", 4)))
        assertEquals(1, n(routeOrZone))
        // three groups, all present
        val all3 = pct(3, 500, s = setOf(ScopeRef("wing", 1), ScopeRef("channel", 2), ScopeRef("sub_channel", 6)))
        assertEquals(1, n(all3)); assertEquals(0, n(all3, chain - ScopeRef("sub_channel", 6)))
    }

    @Test fun ancestorOnlyScopeNeedsTheFullChain() {
        val wing = pct(1, 500, s = setOf(ScopeRef("wing", 1)))
        assertEquals(1, n(wing))
        assertEquals(0, n(wing, setOf(ScopeRef("zone", 4), ScopeRef("route", 5))), "an outlet that lists no wing does not match a wing-scoped offer")
    }

    @Test fun aFreeLineNeverEarnsAnOffer() {
        val sale = line(qty = 10); val gift = PromoLine(1, 10, 125_000, 12_500, 1, free = true)
        val r = Promotions.apply(listOf(sale, gift), listOf(pct(1, 500)), d, emptySet())
        assertEquals(listOf(0), r.applied.map { it.lineIndex })
    }

    @Test fun extremeNumbersNeverThrow() {
        val big = PromoLine(1, 1_000_000_000L, Long.MAX_VALUE / 2, 9_000_000_000L, 1)
        val perUnit = Promotions.apply(listOf(big), listOf(amt(1, Long.MAX_VALUE)), d, emptySet()).applied.single()
        assertEquals(big.grossMtk, perUnit.valueMtk, "capped at the gross")
        val p = Promotions.apply(listOf(big), listOf(pct(2, 10_000)), d, emptySet()).applied.single()
        assertEquals(big.grossMtk, p.valueMtk)
        // reward larger than anything: free units never exceed the bought quantity, no overflow
        val f = Promotions.apply(listOf(line(qty = 1_000_000)), listOf(free(3, 1, Long.MAX_VALUE / 2)), d, emptySet()).applied.single()
        assertEquals(1_000_000L, f.qtyBase)
        // a line whose own numbers overflow the free value: that offer gives nothing, the sale goes on
        val wild = PromoLine(1, 1_000, 1, Long.MAX_VALUE / 10, 1)
        assertTrue(Promotions.apply(listOf(wild), listOf(free(4, 1, 1)), d, emptySet()).applied.isEmpty())
    }

    @Test fun illFormedAndAmbiguousOffersAreIgnored() {
        val both = PromoOffer(1, 10, PromoType.PCT_DISCOUNT, from, to, discountBp = 500, slabs = listOf(PromoSlabStep(1, bp = 900)))
        assertTrue(!both.wellFormed); assertEquals(0, n(both))
        val foreign = PromoOffer(2, 20, PromoType.PCT_DISCOUNT, from, to, discountBp = 500, discountMtkPerUnit = 5)
        assertTrue(!foreign.wellFormed); assertEquals(0, n(foreign))
        val freeBp = PromoOffer(3, 30, PromoType.FREE_QTY, from, to, 5, discountBp = 100, rewardQtyBase = 1)
        assertEquals(0, n(freeBp))
        // two live versions of one offer id on the date: neither applies (the other offer still does)
        val v1 = PromoOffer(7, 70, PromoType.PCT_DISCOUNT, from, to, discountBp = 500)
        val v2 = PromoOffer(7, 71, PromoType.PCT_DISCOUNT, from, to, discountBp = 900)
        val other = pct(8, 100)
        assertEquals(8L, Promotions.apply(listOf(line()), listOf(v1, v2, other), d, emptySet()).applied.single().offerId)
        // versions that do not overlap in time are fine
        val early = PromoOffer(7, 72, PromoType.PCT_DISCOUNT, from, LocalDate(2026, 12, 6), discountBp = 500)
        val late = PromoOffer(7, 73, PromoType.PCT_DISCOUNT, LocalDate(2026, 12, 7), to, discountBp = 900)
        assertEquals(73L, Promotions.apply(listOf(line()), listOf(early, late), d, emptySet()).applied.single().offerVersionId)
    }

    @Test fun freeGoodsOnAZeroPriceSkuAreStillGivenAtZeroValue() {
        val zero = PromoLine(1, 12, 0, 0, 1)
        val r = Promotions.apply(listOf(zero), listOf(free(1, 6, 1)), d, emptySet()).applied.single()
        assertEquals(DiscountKind.FREE_GOODS, r.kind); assertEquals(2L, r.qtyBase); assertEquals(0L, r.valueMtk)
    }

    @Test fun perUnitSlabAndThresholdWithSlab() {
        val o = PromoOffer(1, 10, PromoType.AMOUNT_PER_UNIT, from, to, slabs = listOf(PromoSlabStep(10, mtkPerUnit = 100), PromoSlabStep(30, mtkPerUnit = 250)))
        fun v(q: Long) = Promotions.apply(listOf(line(qty = q)), listOf(o), d, emptySet()).offerDiscountMtk
        assertEquals(0L, v(9)); assertEquals(1_000L, v(10)); assertEquals(29 * 100L, v(29)); assertEquals(30 * 250L, v(30)); assertEquals(100 * 250L, v(100))
        // a threshold ABOVE the first step wins over it: nothing below the threshold, then the highest step reached
        val th = PromoOffer(2, 20, PromoType.PCT_DISCOUNT, from, to, thresholdQtyBase = 20, slabs = listOf(PromoSlabStep(10, bp = 100), PromoSlabStep(40, bp = 300)))
        fun t(q: Long) = Promotions.apply(listOf(line(qty = q)), listOf(th), d, emptySet()).offerDiscountMtk
        assertEquals(0L, t(19)); assertEquals(Money.divHalfUp(20 * 12_500L * 100, 10_000), t(20)); assertEquals(Money.divHalfUp(40 * 12_500L * 300, 10_000), t(40))
    }

    @Test fun tiesAcrossTypesAndVersions() {
        // 10 sticks at 12,500: percent 4% = 5,000 = 10 x 500 per unit; the lower offer id wins
        val a = pct(9, 400); val b = amt(4, 500)
        assertEquals(4L, Promotions.apply(listOf(line()), listOf(a, b), d, emptySet()).applied.single().offerId)
        // same offer id never has two live versions, so a version tie is between offers of equal id only after the ambiguity rule: both ignored
        val c = PromoOffer(3, 31, PromoType.PCT_DISCOUNT, from, to, discountBp = 400)
        val e = PromoOffer(3, 30, PromoType.PCT_DISCOUNT, from, to, discountBp = 400)
        assertTrue(Promotions.apply(listOf(line()), listOf(c, e), d, emptySet()).applied.isEmpty())
    }

    // ---- an INDEPENDENT oracle (naive per-type formulas, no call to apply) over random worlds ----

    private val geoTypes = setOf("wing", "division", "territory", "zone", "route")
    private fun oracleScope(o: PromoOffer, nodes: Set<ScopeRef>): Boolean {
        val geo = o.scope.filter { it.type in geoTypes }; val ch = o.scope.filter { it.type == "channel" }; val sc = o.scope.filter { it.type == "sub_channel" }
        return (geo.isEmpty() || geo.any { it in nodes }) && (ch.isEmpty() || ch.any { it in nodes }) && (sc.isEmpty() || sc.any { it in nodes })
    }

    /** (qty, value, kind) the offer gives the line, by the plain formulas; null = nothing. */
    private fun oracleValue(o: PromoOffer, l: PromoLine): Triple<Long, Long, DiscountKind>? {
        val q = l.qtyBase
        if (q < 1 || l.free) return null
        if (o.qualifying.isNotEmpty() && o.qualifying.none { it in l.productRefs }) return null
        if (o.type != PromoType.FREE_QTY && o.thresholdQtyBase != null && q < o.thresholdQtyBase) return null
        fun step(): PromoSlabStep? { for (s in o.slabs.reversed()) if (q >= s.fromQtyBase) return s; return null }
        return when (o.type) {
            PromoType.PCT_DISCOUNT -> {
                val bp = (if (o.slabs.isEmpty()) o.discountBp?.toLong() else step()?.bp?.toLong()) ?: return null
                val v = (2 * l.grossMtk * bp + 10_000) / 20_000
                if (v < 1) null else Triple(q, v, DiscountKind.OFFER)
            }
            PromoType.AMOUNT_PER_UNIT -> {
                val per = (if (o.slabs.isEmpty()) o.discountMtkPerUnit else step()?.mtkPerUnit) ?: return null
                val v = minOf(q * per, l.grossMtk)
                if (v < 1) null else Triple(q, v, DiscountKind.OFFER)
            }
            PromoType.FREE_QTY -> {
                val times = q / o.thresholdQtyBase!!
                if (times < 1) return null
                val free = minOf(times * o.rewardQtyBase!!, q)
                Triple(free, (2 * free * l.unitPriceMtk + l.pricePerQty) / (2 * l.pricePerQty), DiscountKind.FREE_GOODS)
            }
            PromoType.LADDER -> null // a ladder is not a line offer: its own vectors are contract/fixtures/promo-ladder-vectors.json (lane promo-engine-2)
        }
    }

    private fun oracle(lines: List<PromoLine>, offers: List<PromoOffer>, day: LocalDate, nodes: Set<ScopeRef>): List<PromoApplied> {
        val live = offers.filter { day >= it.validFrom && day <= it.validTo && oracleScope(it, nodes) }
        return lines.mapIndexedNotNull { i, l ->
            live.mapNotNull { o -> oracleValue(o, l)?.let { (qty, v, k) -> PromoApplied(i, o.offerId, o.offerVersionId, k, l.skuId, qty, v, l.qtyBase) } }
                .sortedWith(compareBy({ -it.valueMtk }, { it.offerId }, { it.offerVersionId })).firstOrNull()
        }
    }

    private fun world(r: Random): Triple<List<PromoLine>, List<PromoOffer>, Set<ScopeRef>> {
        val lines = List(r.nextInt(1, 6)) {
            val sku = r.nextLong(1, 5); val price = r.nextLong(0, 50_000); val per = if (r.nextInt(4) == 0) 20L else 1L; val q = r.nextLong(0, 120)
            PromoLine(sku, q, Money.lineGrossMtk(q, price, per), price, per, setOf(ProductRef("sku", sku), ProductRef("brand", sku % 2 + 7)), free = r.nextInt(8) == 0)
        }
        val nodes = setOf(ScopeRef("route", r.nextLong(1, 3)), ScopeRef("zone", r.nextLong(1, 3)), ScopeRef("channel", r.nextLong(1, 3)), ScopeRef("sub_channel", r.nextLong(1, 3)))
        val offers = List(r.nextInt(0, 8)) { k ->
            val id = k + 1L
            val f = LocalDate(2026, 12, r.nextInt(1, 18)); val t = LocalDate(2026, 12, minOf(28, f.dayOfMonth + r.nextInt(0, 10)))
            val q = if (r.nextBoolean()) emptySet() else setOf(ProductRef(if (r.nextBoolean()) "sku" else "brand", r.nextLong(1, 9)))
            val sc = List(r.nextInt(0, 4)) { ScopeRef(listOf("route", "zone", "channel", "sub_channel", "wing")[r.nextInt(5)], r.nextLong(1, 4)) }.toSet()
            val th = if (r.nextInt(3) == 0) r.nextLong(1, 30) else null
            val slabs = if (r.nextInt(3) == 0) listOf(PromoSlabStep(r.nextLong(1, 20), bp = r.nextInt(1, 500)), PromoSlabStep(r.nextLong(20, 60), bp = r.nextInt(500, 1500))) else emptyList()
            val mslabs = if (r.nextInt(3) == 0) listOf(PromoSlabStep(r.nextLong(1, 20), mtkPerUnit = r.nextLong(1, 300)), PromoSlabStep(r.nextLong(20, 60), mtkPerUnit = r.nextLong(300, 900))) else emptyList()
            when (r.nextInt(3)) {
                0 -> PromoOffer(id, id * 10, PromoType.PCT_DISCOUNT, f, t, th, if (slabs.isEmpty()) r.nextInt(1, 10_001) else null, qualifying = q, scope = sc, slabs = slabs)
                1 -> PromoOffer(id, id * 10, PromoType.AMOUNT_PER_UNIT, f, t, th, null, if (mslabs.isEmpty()) r.nextLong(1, 5_000) else null, qualifying = q, scope = sc, slabs = mslabs)
                else -> PromoOffer(id, id * 10, PromoType.FREE_QTY, f, t, r.nextLong(1, 12), null, null, null, r.nextLong(1, 4), q, sc)
            }
        }
        return Triple(lines, offers, nodes)
    }

    // ---- free goods beside cash (D-MONEY-01, 1.51.0): the vendor's rule, several offers on one product all add up
    @Test fun aStackableFreeGoodsOfferGivesItsUnitsBesideTheStackableCashRows() {
        val l = line(qty = 45)                                        // 562,500 mtk, two blocks of 20
        val stPct = pct(1, 1000).copy(stackable = true)
        val stAmt = amt(2, 100).copy(stackable = true)
        val stFree = free(3, 20, 2, sku = 1).copy(stackable = true)    // 4 free sticks = 50,000 mtk at the bought price
        val r = Promotions.apply(listOf(l), listOf(stFree, stAmt, stPct), d, emptySet())
        // order: percent, per-unit on what is left, free goods
        assertEquals(listOf(DiscountKind.OFFER, DiscountKind.OFFER, DiscountKind.FREE_GOODS), r.applied.map { it.kind })
        assertEquals(listOf(1L, 2L, 3L), r.applied.map { it.offerId })
        assertEquals(listOf(56_250L, 4_500L, 50_000L), r.applied.map { it.valueMtk })
        assertEquals(4L, r.applied[2].qtyBase)
        // one cash offer alone: cash row + free row
        assertEquals(listOf(1L, 3L), Promotions.apply(listOf(l), listOf(stFree, stPct), d, emptySet()).applied.map { it.offerId })
        // no cash offer: the free goods alone, one row as before
        assertEquals(listOf(3L), Promotions.apply(listOf(l), listOf(stFree), d, emptySet()).applied.map { it.offerId })
        // a non-stackable free-goods offer stays exclusive: largest wins (the percent, 56,250 > 50,000)
        assertEquals(listOf(1L), Promotions.apply(listOf(l), listOf(stFree.copy(stackable = false), stPct), d, emptySet()).applied.map { it.offerId })
        // a non-stackable cash offer bigger than the whole bundle wins alone
        assertEquals(listOf(4L), Promotions.apply(listOf(l), listOf(stFree, stPct, pct(4, 5000)), d, emptySet()).applied.map { it.offerId })
        // free goods worth more than the pair do not stop the pair: all three rows
        val big = free(5, 20, 10, sku = 1).copy(stackable = true)
        assertEquals(listOf(1L, 2L, 5L), Promotions.apply(listOf(l), listOf(big, stAmt, stPct), d, emptySet()).applied.map { it.offerId })
        // the memo total is the sum of the rows and the order of the offers does not matter
        assertEquals(110_750L, r.offerDiscountMtk)
        assertEquals(r, Promotions.apply(listOf(l), listOf(stPct, stFree, stAmt), d, emptySet()))
    }

    @Test fun theLegacySwitchGivesTheRuleOfPhonesBefore151() {
        // D-MONEY-08: 5 percent and 2 free per 20, both stackable, on two lines (19 and 40 sticks). Old rule: the best single offer per line. New rule: the free goods ride beside the percent on line 2.
        val p5 = pct(1, 500).copy(stackable = true); val f = free(3, 20, 2, sku = 1).copy(stackable = true)
        val ls = listOf(line(qty = 19), line(qty = 40))
        val old = Promotions.apply(ls, listOf(p5, f), d, emptySet(), freeGoodsBesideCash = false)
        assertEquals(listOf(0 to 1L, 1 to 3L), old.applied.map { it.lineIndex to it.offerId })
        val new = Promotions.apply(ls, listOf(p5, f), d, emptySet())
        assertEquals(listOf(0 to 1L, 1 to 1L, 1 to 3L), new.applied.map { it.lineIndex to it.offerId })
    }

    @Test fun applyAgreesWithTheIndependentOracleAndHoldsItsInvariants() {
        var outside = 0; var inside = 0
        repeat(3_000) { seed ->
            val r = Random(seed)
            val (lines, offers, nodes) = world(r)
            val day = LocalDate(2026, 12, r.nextInt(1, 29))
            val res = Promotions.apply(lines, offers, day, nodes)
            assertEquals(oracle(lines, offers, day, nodes), res.applied, "oracle seed $seed")
            offers.forEach { if (day >= it.validFrom && day <= it.validTo) inside++ else outside++ }
            assertEquals(res, Promotions.apply(lines, offers.shuffled(Random(seed + 1)), day, nodes), "offer order seed $seed")
            assertEquals(res.applied.map { it.lineIndex }.distinct(), res.applied.map { it.lineIndex }, "one per line seed $seed")
            assertEquals(res.applied.sumOf { it.valueMtk }, res.offerDiscountMtk)
            res.applied.forEach { p ->
                if (p.kind == DiscountKind.OFFER) assertTrue(p.valueMtk in 1..lines[p.lineIndex].grossMtk, "cap seed $seed")
                assertTrue(!lines[p.lineIndex].free, "a free line earns nothing seed $seed")
                assertTrue(Promotions.eligible(offers.single { it.offerVersionId == p.offerVersionId }, day, nodes), "eligible seed $seed")
            }
            val perm = lines.indices.shuffled(Random(seed + 2))
            val sh = Promotions.apply(perm.map { lines[it] }, offers, day, nodes)
            assertEquals(res.applied.associate { it.lineIndex to it.copy(lineIndex = 0) }, sh.applied.associate { perm[it.lineIndex] to it.copy(lineIndex = 0) }, "line order seed $seed")
            val t = MemoMath.totals(lines.map { MemoLine(it.skuId, it.qtyBase, it.grossMtk, it.unitPriceMtk, it.pricePerQty) }, res.discountLines(), emptyList())
            assertEquals(res.offerDiscountMtk, t.offerDiscountMtk)
            assertTrue(Promotions.apply(lines, offers, LocalDate(2027, 6, 1), nodes).applied.isEmpty())
        }
        assertTrue(outside > 1_000 && inside > 1_000, "the random windows must really fall both inside ($inside) and outside ($outside) the date")
    }
}
