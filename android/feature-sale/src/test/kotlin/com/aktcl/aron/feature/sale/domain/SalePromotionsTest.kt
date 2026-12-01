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
import com.aktcl.aron.rules.PromoLine
import com.aktcl.aron.rules.PromoOffer
import com.aktcl.aron.rules.PromoType
import com.aktcl.aron.rules.Promotions
import com.aktcl.aron.rules.QtyUnit
import com.aktcl.aron.rules.ScopeRef
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * D-OWNER-PROMO-01 (S-PROMO1, money T1): the phone prices promotions with the SAME `Promotions.apply` as the server re-check. A percent offer lowers the net; free goods become a
 * `promo_free` line offset by a `free_goods` row (net unchanged) and count against the stock; no context, or no live offer, leaves every number as before.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class SalePromotionsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: AronDatabase
    private lateinit var repo: CaptureRepository
    private val numbers = FakeNumbers()
    private lateinit var committer: SaleCommitter
    private lateinit var visitUuid: String

    private val from = LocalDate(2026, 9, 1); private val to = LocalDate(2026, 12, 31)
    private val nodes = setOf(ScopeRef("route", 10231), ScopeRef("zone", 4))
    private val pct = PromoOffer(5, 50, PromoType.PCT_DISCOUNT, from, to, discountBp = 1000, qualifying = setOf(ProductRef("sku", 100)))
    private val free = PromoOffer(6, 60, PromoType.FREE_QTY, from, to, 20, null, null, 100, 2, qualifying = setOf(ProductRef("sku", 100)))
    private fun ctx(vararg o: PromoOffer) = PromoContext(o.toList(), nodes)

    @Before fun setUp() = runTest {
        db = Room.inMemoryDatabaseBuilder(context, AronDatabase::class.java).allowMainThreadQueries().build()
        repo = CaptureRepository(db) { "2026-10-05T04:36:00.000Z" }
        committer = SaleCommitter(repo, numbers, { _, route -> Fx.meta().copy(routeId = route) }, { "2026-10-05T04:35:00.000Z" }, findMemo = { db.captureDao().memo(it) })
        visitUuid = com.aktcl.aron.core.common.ClientIds.newUuid()
        val (v, f) = Fx.visit(visitUuid)
        repo.recordVisitOpen(v, f)
        Fx.seedStock(repo)
    }
    @After fun tearDown() = db.close()

    private fun draft(qty: Long) = SaleDraftOps.setQuantity(Fx.draft(visitUuid), 100, qty, QtyUnit.STICK)
    private fun count(table: String): Int = db.query("SELECT COUNT(*) FROM `$table`", null).use { it.moveToFirst(); it.getInt(0) }

    @Test fun noContextOrNoLiveOfferChangesNothing() {
        val base = SaleReviewCalculator.review(draft(40), Fx.catalog)
        assertEquals(0L, base.totals.offerDiscountMtk); assertTrue(base.promo.isEmpty()); assertTrue(base.freeLines.isEmpty())
        val expired = SaleReviewCalculator.review(draft(40), Fx.catalog, promo = ctx(pct.copy(validTo = LocalDate(2026, 10, 4))))
        assertEquals(base.totals, expired.totals)
    }

    @Test fun aPercentOfferLowersTheOfferLineAndTheNet() {
        val r = SaleReviewCalculator.review(draft(40), Fx.catalog, promo = ctx(pct))
        assertEquals(320_000L, r.totals.grossMtk)
        assertEquals(32_000L, r.totals.offerDiscountMtk)
        assertEquals(288_000L, r.totals.netMtk)
        assertEquals(1, r.totals.discountLineCount)
        assertEquals(listOf(50L), r.promo.map { it.offerVersionId })
        assertTrue(r.problems.isEmpty(), r.problems.toString())
    }

    @Test fun freeGoodsAreAFreeLineOffsetByTheirRowSoTheNetIsTheBoughtGoodsOnly() {
        val r = SaleReviewCalculator.review(draft(45), Fx.catalog, promo = ctx(free)) // 45 bought = two repeats of "20 get 2" = 4 free sticks
        val f = r.freeLines.single()
        assertEquals(4L, f.qtyBase)
        assertEquals(45 * 8_000L + 4 * 8_000L, r.totals.grossMtk)
        assertEquals(4 * 8_000L, r.totals.offerDiscountMtk)
        assertEquals(45 * 8_000L, r.totals.netMtk)
        assertEquals(2, r.totals.lineCount)
        assertEquals(DiscountKind.FREE_GOODS, r.promo.single().kind)
    }

    @Test fun freeGoodsCountAgainstTheStock() {
        // 400 held: 380 bought earns 19 repeats x 2 = 38 free; 418 > 400 is over stock, Save is off
        val r = SaleReviewCalculator.review(draft(380), Fx.catalog, promo = ctx(free))
        assertTrue(r.problems.any { it is ReviewProblem.OverStock }, r.problems.toString())
        assertTrue(!r.canCommit)
    }

    @Test fun thePhoneAndTheSharedCalculationAgreeOnEveryQuantity() {
        for (q in 0L..120L) {
            val r = SaleReviewCalculator.review(draft(q).takeIf { q > 0 } ?: SaleDraftOps.confirmZeroSale(Fx.draft(visitUuid)), Fx.catalog, promo = ctx(pct, free))
            val direct = Promotions.apply(
                if (q == 0L) emptyList() else listOf(PromoLine(100, q, Money.lineGrossMtk(q, 8_000, 1), 8_000, 1, Fx.maxr.productRefs)),
                listOf(pct, free), LocalDate(2026, 10, 5), nodes,
            )
            assertEquals(direct.applied, r.promo, "q=$q")
            assertEquals(direct.offerDiscountMtk, r.totals.offerDiscountMtk, "q=$q")
            // the totals are the shared MemoMath over the same rows
            val t = MemoMath.totals(r.lines.map { it.memoLine } + r.freeLines.map { it.memoLine }, r.promo.map { it.toDiscountLine() }, emptyList())
            assertEquals(t.netMtk, r.totals.netMtk, "q=$q")
        }
    }

    @Test fun commitWritesThePromoRowsTheFreeLineAndTheVersionIds() = runTest {
        val out = committer.commit(draft(45), Fx.catalog, promo = ctx(free, pct))
        val memo = db.captureDao().memo(out.memoUuid)!!
        val lines = db.captureDao().linesOf(memo.clientUuid)
        assertEquals(listOf("sale", "promo_free"), lines.map { it.lineKind })
        assertEquals(listOf(45L, 4L), lines.map { it.qtyBase })
        assertEquals(1, count("memo_discount"))
        assertEquals(2, memo.lineCount); assertEquals(1, memo.discountLineCount)
        assertEquals("[60]", memo.offerVersionIdsJson)
        assertEquals(memo.grossMtk - memo.offerDiscountMtk - memo.drpDiscountMtk - memo.qcDeductionMtk, memo.netMtk)
        assertEquals(45 * 8_000L, memo.netMtk)
    }

    @Test fun anOlderWiringCommitsExactlyAsBefore() = runTest {
        val out = committer.commit(draft(40), Fx.catalog)
        val memo = db.captureDao().memo(out.memoUuid)!!
        assertEquals(0L, memo.offerDiscountMtk); assertEquals("[]", memo.offerVersionIdsJson); assertEquals(0, count("memo_discount"))
    }
}
