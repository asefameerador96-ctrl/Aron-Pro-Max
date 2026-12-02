package com.aktcl.aron.feature.sale.domain

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aktcl.aron.core.database.AronDatabase
import com.aktcl.aron.core.database.repo.CaptureRepository
import com.aktcl.aron.rules.DiscountKind
import com.aktcl.aron.rules.MemoMath
import com.aktcl.aron.rules.Money
import com.aktcl.aron.rules.ProductRef
import com.aktcl.aron.rules.PromoLevel
import com.aktcl.aron.rules.PromoOffer
import com.aktcl.aron.rules.PromoType
import com.aktcl.aron.rules.QtyUnit
import com.aktcl.aron.rules.ScopeRef
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * D-PROMO-MECH-01 (Entire Memo, money T1): a memo-level offer is a percent or an amount off the memo once the qualifying memo quantity and/or value is met. It is priced after the
 * line offers on what the qualifying lines still cost, shows as ONE offer row with no SKU and no line, lowers the net, and is carried as it was by an edit whose lines stand.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class SalePromotionsMemoTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: AronDatabase
    private lateinit var repo: CaptureRepository
    private lateinit var committer: SaleCommitter
    private lateinit var visitUuid: String

    private val from = LocalDate(2026, 9, 1); private val to = LocalDate(2026, 12, 31)
    private val nodes = setOf(ScopeRef("route", 10231))
    // MaxR 100 at 8,000 and Odd 106 at 7,935 mtk a stick. 5 percent off the memo from 400,000 mtk of qualifying value.
    private val memoPct = PromoOffer(11, 110, PromoType.PCT_DISCOUNT, from, to, discountBp = 500, level = PromoLevel.MEMO, memoMinValueMtk = 400_000)
    private val memoAmount = PromoOffer(12, 120, PromoType.AMOUNT_PER_UNIT, from, to, thresholdQtyBase = 60, discountMtkPerUnit = 30_000, level = PromoLevel.MEMO)
    private val linePct = PromoOffer(5, 50, PromoType.PCT_DISCOUNT, from, to, discountBp = 1000, qualifying = setOf(ProductRef("sku", 100)))
    private fun ctx(vararg o: PromoOffer, original: OriginalPromo? = null) = PromoContext(o.toList(), nodes, original = original)

    @Before fun setUp() = runTest {
        db = Room.inMemoryDatabaseBuilder(context, AronDatabase::class.java).allowMainThreadQueries().build()
        repo = CaptureRepository(db) { "2026-10-05T04:36:00.000Z" }
        committer = SaleCommitter(repo, FakeNumbers(), { _, route -> Fx.meta().copy(routeId = route) }, { "2026-10-05T04:35:00.000Z" }, findMemo = { db.captureDao().memo(it) })
        visitUuid = com.aktcl.aron.core.common.ClientIds.newUuid()
        val (v, f) = Fx.visit(visitUuid)
        repo.recordVisitOpen(v, f)
        Fx.seedStock(repo)
    }
    @After fun tearDown() = db.close()

    private fun draft(maxr: Long, odd: Long = 0): SaleDraft {
        var d = SaleDraftOps.setQuantity(Fx.draft(visitUuid), 100, maxr, QtyUnit.STICK)
        if (odd > 0) d = SaleDraftOps.setQuantity(d, 106, odd, QtyUnit.STICK)
        return d
    }

    @Test fun aMemoOfferOnTheWholeMemoOnceTheValueIsMet() {
        val below = SaleReviewCalculator.review(draft(49), Fx.catalog, promo = ctx(memoPct)) // 392,000 < 400,000
        assertTrue(below.promo.isEmpty()); assertEquals(0L, below.totals.offerDiscountMtk)
        val r = SaleReviewCalculator.review(draft(40, 20), Fx.catalog, promo = ctx(memoPct)) // 320,000 + 158,700 = 478,700 mtk
        val row = r.promo.single()
        assertTrue(row.memoLevel); assertEquals(0L, row.skuId); assertEquals(60L, row.qtyBase); assertEquals(DiscountKind.OFFER, row.kind)
        assertEquals(Money.divHalfUp(478_700L * 500, 10_000), row.valueMtk) // 23,935
        assertEquals(478_700L, r.totals.grossMtk); assertEquals(23_935L, r.totals.offerDiscountMtk)
        assertEquals(1, r.totals.discountLineCount)
        assertEquals(listOf<com.aktcl.aron.rules.PromoSlabStep?>(null), r.promoTiers)
        assertTrue(r.problems.toString(), r.problems.isEmpty())
        assertEquals(r.totals, MemoMath.totals(r.lines.map { it.memoLine } + r.freeLines.map { it.memoLine }, r.promo.map { it.toDiscountLine() }, emptyList()))
        assertNull(r.promo.single().toDiscountLine().skuId)
    }

    @Test fun theMemoOfferComesAfterTheLineOfferAndIsTakenOnWhatStillIsPayable() {
        val r = SaleReviewCalculator.review(draft(40, 20), Fx.catalog, promo = ctx(linePct, memoPct))
        assertEquals(listOf(0, -1), r.promo.map { it.lineIndex })
        assertEquals(32_000L, r.promo[0].valueMtk)                       // 10 percent of 320,000 on MaxR
        assertEquals(Money.divHalfUp((478_700L - 32_000L) * 500, 10_000), r.promo[1].valueMtk) // 5 percent of the payable 446,700
        assertEquals(32_000L + 22_335L, r.totals.offerDiscountMtk)
        assertEquals(2, r.totals.discountLineCount)
    }

    @Test fun anAmountOffTheMemoOnAQuantityThresholdIsCappedAtThePayable() {
        assertTrue(SaleReviewCalculator.review(draft(59), Fx.catalog, promo = ctx(memoAmount)).promo.isEmpty())
        val r = SaleReviewCalculator.review(draft(60), Fx.catalog, promo = ctx(memoAmount))
        assertEquals(30_000L, r.promo.single().valueMtk); assertEquals(60 * 8_000L - 30_000L, r.totals.netMtk)
        val huge = SaleReviewCalculator.review(draft(60), Fx.catalog, promo = ctx(memoAmount.copy(discountMtkPerUnit = 10_000_000_000L)))
        assertEquals(60 * 8_000L, huge.promo.single().valueMtk); assertEquals(0L, huge.totals.netMtk)
    }

    @Test fun commitWritesOneMemoDiscountRowWithNoSkuAndNoLine() = runTest {
        val out = committer.commit(draft(40, 20), Fx.catalog, promo = ctx(memoPct))
        val memo = db.captureDao().memo(out.memoUuid)!!
        val d = db.captureDao().discountsOf(memo.clientUuid).single()
        assertNull(d.skuId); assertNull(d.lineNo); assertEquals("offer", d.kind); assertEquals(23_935L, d.valueMtk); assertEquals(110L, d.offerVersionId)
        assertEquals("[110]", memo.offerVersionIdsJson)
        assertEquals(1, memo.discountLineCount); assertEquals(23_935L, memo.offerDiscountMtk)
        assertEquals(Money.roundToPaisaHalfUp(memo.grossMtk - memo.offerDiscountMtk), memo.netMtk) // the net is rounded to the paisa
        // an edit whose lines stand keeps the memo-level row as it was, though the offer is not live any more
        val orig = PromoOriginals.read(db.captureDao(), memo.clientUuid)!!
        assertEquals(listOf(OriginalRow(0, "offer", 60, 23_935, 11, 110)), orig.rows)
        val kept = SaleReviewCalculator.review(draft(40, 20), Fx.catalog, promo = PromoContext(emptyList(), nodes, original = orig))
        assertEquals(23_935L, kept.totals.offerDiscountMtk); assertTrue(kept.promo.single().memoLevel); assertFalse(kept.discountChanged)
    }

    @Test fun aMemoOfferNeedsAQualifyingSaleLine() {
        val onlyOdd = memoPct.copy(qualifying = setOf(ProductRef("sku", 106)), memoMinValueMtk = 100_000)
        val r = SaleReviewCalculator.review(draft(40, 20), Fx.catalog, promo = ctx(onlyOdd))
        assertEquals(20L, r.promo.single().qtyBase) // only the Odd line counts: 158,700 mtk
        assertEquals(Money.divHalfUp(158_700L * 500, 10_000), r.promo.single().valueMtk)
        assertTrue(SaleReviewCalculator.review(draft(40), Fx.catalog, promo = ctx(onlyOdd)).promo.isEmpty())
    }
}
