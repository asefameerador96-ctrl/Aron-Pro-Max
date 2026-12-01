package com.aktcl.aron.feature.sale.domain

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aktcl.aron.core.common.ClientIds
import com.aktcl.aron.core.database.AronDatabase
import com.aktcl.aron.core.database.repo.CaptureRepository
import com.aktcl.aron.rules.ProductRef
import com.aktcl.aron.rules.PromoOffer
import com.aktcl.aron.rules.PromoType
import com.aktcl.aron.rules.QtyUnit
import com.aktcl.aron.rules.ScopeRef
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

private class PromoMemStore : DraftStore {
    val map = HashMap<String, SaleDraft>()
    override fun load(visitUuid: String) = map[visitUuid]
    override fun save(draft: SaleDraft) { map[draft.visitUuid] = draft }
    override fun clear(visitUuid: String) { map.remove(visitUuid) }
}

/** S-R2 review round (Android lens): edits keep the original offers while the lines stand, unknown outlets price nothing and say so, the entry stock gate counts free units, free goods sit in their subtotal. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class SalePromotionsEditTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, AronDatabase::class.java).allowMainThreadQueries().build()
    @After fun tearDown() = db.close()

    private val from = LocalDate(2026, 9, 1); private val to = LocalDate(2026, 12, 31)
    private val nodes = setOf(ScopeRef("route", 10231))
    private val pct = PromoOffer(5, 50, PromoType.PCT_DISCOUNT, from, to, discountBp = 1000, qualifying = setOf(ProductRef("sku", 100)))
    private val free = PromoOffer(6, 60, PromoType.FREE_QTY, from, to, 20, null, null, 100, 2, qualifying = setOf(ProductRef("sku", 100)))
    private fun draft(qty: Long) = SaleDraftOps.setQuantity(Fx.draft(), 100, qty, QtyUnit.STICK)
    private val originalRow = OriginalRow(100, "offer", 40, 32_000, 5, 50) // 10 percent of 40 x 8,000, from an offer that is paused now

    @Test fun anEditWithUnchangedLinesKeepsTheOriginalOffersEvenWhenTheOfferWasPausedSince() {
        val ctx = PromoContext(emptyList(), nodes, original = OriginalPromo(listOf(OriginalLine(100, 40, 8_000, 1)), listOf(originalRow)))
        val r = SaleReviewCalculator.review(draft(40), Fx.catalog, promo = ctx)
        assertEquals(32_000L, r.totals.offerDiscountMtk)
        assertEquals(listOf(50L), r.promo.map { it.offerVersionId })
        assertEquals(288_000L, r.totals.netMtk)
        assertFalse(r.discountChanged)
    }

    @Test fun aChangedLineIsPricedAgainAndTheRepIsToldTheDiscountChanged() {
        val paused = PromoContext(emptyList(), nodes, original = OriginalPromo(listOf(OriginalLine(100, 40, 8_000, 1)), listOf(originalRow)))
        val gone = SaleReviewCalculator.review(draft(45), Fx.catalog, promo = paused)
        assertEquals(0L, gone.totals.offerDiscountMtk); assertTrue(gone.discountChanged)
        val live = PromoContext(listOf(pct), nodes, original = OriginalPromo(listOf(OriginalLine(100, 40, 8_000, 1)), listOf(originalRow)))
        val again = SaleReviewCalculator.review(draft(45), Fx.catalog, promo = live)
        assertEquals(36_000L, again.totals.offerDiscountMtk); assertTrue(again.discountChanged)
        // priced again to the very same rows is not a change
        val same = SaleReviewCalculator.review(draft(40), Fx.catalog, promo = PromoContext(listOf(pct), nodes, original = OriginalPromo(listOf(OriginalLine(100, 40, 8_000, 1)), listOf(originalRow))))
        assertFalse(same.discountChanged)
    }

    @Test fun anEditOfAMemoWithNoOffersStaysWithoutOneEvenIfAnOfferIsLiveNow() {
        val ctx = PromoContext(listOf(pct), nodes, original = OriginalPromo(listOf(OriginalLine(100, 40, 8_000, 1)), emptyList()))
        val r = SaleReviewCalculator.review(draft(40), Fx.catalog, promo = ctx)
        assertEquals(0L, r.totals.offerDiscountMtk); assertFalse(r.discountChanged)
    }

    @Test fun anOutletOnNoRouteOfTheBundlePricesNothingAndSaysSo() {
        val r = SaleReviewCalculator.review(draft(40), Fx.catalog, promo = PromoContext(listOf(pct), emptySet(), outletKnown = false))
        assertEquals(0L, r.totals.offerDiscountMtk); assertTrue(r.promo.isEmpty()); assertTrue(r.offersNotApplied)
        assertFalse(SaleReviewCalculator.review(draft(40), Fx.catalog, promo = PromoContext(listOf(pct), nodes)).offersNotApplied)
    }

    @Test fun freeGoodsSitInsideTheirCategorySubtotalSoTheRowsAddUp() {
        val r = SaleReviewCalculator.review(draft(45), Fx.catalog, promo = PromoContext(listOf(free), nodes))
        assertEquals(r.totals.grossMtk, r.categories.sumOf { it.grossMtk })
        assertEquals(49L, r.categories.single().qtyBase)
    }

    @Test fun theEntryStockGateCountsTheFreeUnitsOfTheOffer() = runTest {
        val repo = CaptureRepository(db) { "2026-10-05T04:36:00.000Z" }
        val committer = SaleCommitter(repo, FakeNumbers(), { _, r -> Fx.meta().copy(routeId = r) }, { "2026-10-05T04:35:00.000Z" }, findMemo = { db.captureDao().memo(it) })
        val u = ClientIds.newUuid(); val (v, f) = Fx.visit(u)
        repo.recordVisitOpen(v, f); Fx.seedStock(repo)
        val flow = SaleFlow(PromoMemStore(), { _, _ -> Fx.catalog.values.toList() }, committer, promoSource = PromoSource { _, _ -> PromoContext(listOf(free), nodes) })
        flow.start(SaleVisit(u, 50001, 10231, Fx.DATE, "outlet"))
        // 400 sticks held; "20 get 2": 364 bought + 36 free = 400 fits, 365 + 36 = 401 does not
        assertEquals(364L, flow.setQuantity(100, 400, QtyUnit.STICK))
        val r = flow.state.value.review!!
        assertTrue(r.problems.toString(), r.problems.none { it is ReviewProblem.OverStock })
        assertEquals(36L, r.freeLines.single().qtyBase)
    }

    @Test fun withoutOffersTheEntryGateIsUnchanged() = runTest {
        val repo = CaptureRepository(db) { "2026-10-05T04:36:00.000Z" }
        val committer = SaleCommitter(repo, FakeNumbers(), { _, r -> Fx.meta().copy(routeId = r) }, { "2026-10-05T04:35:00.000Z" }, findMemo = { db.captureDao().memo(it) })
        val u = ClientIds.newUuid(); val (v, f) = Fx.visit(u)
        repo.recordVisitOpen(v, f); Fx.seedStock(repo)
        val flow = SaleFlow(PromoMemStore(), { _, _ -> Fx.catalog.values.toList() }, committer)
        flow.start(SaleVisit(u, 50001, 10231, Fx.DATE, "outlet"))
        assertEquals(400L, flow.setQuantity(100, 400, QtyUnit.STICK))
    }

    @Test fun unknownRuleKeysSkipTheOfferOnThePhone() {
        val slab = """[{"id":5,"offer_type":"pct_discount","level":"line","discount_bp":1000,"valid_from":"2026-12-01","valid_to":"2026-12-31","offer_version_id":50,"rule":{"slabs":[{"from_qty_base":20,"bp":300}]}},
            {"id":6,"offer_type":"pct_discount","level":"line","discount_bp":1000,"valid_from":"2026-12-01","valid_to":"2026-12-31","offer_version_id":60,"slabs":[{"from_qty_base":20,"bp":300}]},
            {"id":7,"offer_type":"pct_discount","level":"line","discount_bp":1000,"valid_from":"2026-12-01","valid_to":"2026-12-31","offer_version_id":70,"rule":null,"slabs":[]}]"""
        assertEquals("only the one with no rule at all is priced", listOf(7L), PromoBundle.offers(slab).map { it.offerId })
    }

    @Test fun aChangedUnitPriceIsAChangedLineSoTheOffersArePricedAgainAndTheRepIsTold() {
        val paused = PromoContext(emptyList(), nodes, original = OriginalPromo(listOf(OriginalLine(100, 40, 7_999, 1)), listOf(originalRow))) // the memo was priced at 7,999, the price is 8,000 now
        val r = SaleReviewCalculator.review(draft(40), Fx.catalog, promo = paused)
        assertEquals(0L, r.totals.offerDiscountMtk); assertTrue(r.discountChanged)
    }

    @Test fun anEditWhoseLinesStandKeepsItsOffersAndSaysNothingEvenIfTheOutletIsUnknownNow() {
        val ctx = PromoContext(emptyList(), emptySet(), outletKnown = false, original = OriginalPromo(listOf(OriginalLine(100, 40, 8_000, 1)), listOf(originalRow)))
        val r = SaleReviewCalculator.review(draft(40), Fx.catalog, promo = ctx)
        assertEquals(32_000L, r.totals.offerDiscountMtk); assertFalse(r.offersNotApplied); assertFalse(r.discountChanged)
        val changed = SaleReviewCalculator.review(draft(41), Fx.catalog, promo = ctx)
        assertTrue(changed.offersNotApplied) // changed lines cannot be priced for an unknown outlet: the rep is told
    }

    /** The original memo is read from Room (lines with prices, the offer and free-goods rows); an edit with unchanged lines carries the free-goods row and the version ids over, though no offer is live any more. */
    @Test fun theOriginalIsReadFromRoomAndAKeptEditCommitsItsFreeGoodsRow() = runTest {
        val repo = CaptureRepository(db) { "2026-10-05T04:36:00.000Z" }
        val committer = SaleCommitter(repo, FakeNumbers(), { _, r -> Fx.meta().copy(routeId = r) }, { "2026-10-05T04:35:00.000Z" }, findMemo = { db.captureDao().memo(it) })
        val u = ClientIds.newUuid(); val (v, f) = Fx.visit(u)
        repo.recordVisitOpen(v, f); Fx.seedStock(repo)
        val first = committer.commit(SaleDraftOps.setQuantity(Fx.draft(u), 100, 45, QtyUnit.STICK), Fx.catalog, promo = PromoContext(listOf(free), nodes))
        val orig = PromoOriginals.read(db.captureDao(), first.memoUuid)!!
        assertEquals(listOf(OriginalLine(100, 45, 8_000, 1)), orig.saleLines)
        assertEquals(listOf(OriginalRow(100, "free_goods", 4, 32_000, 6, 60)), orig.rows)
        // the offer is gone from the bundle now; the edit keeps its lines
        val edit = SaleDraftOps.setQuantity(Fx.draft(u), 100, 45, QtyUnit.STICK).copy(edit = EditContext(first.memoUuid, "wrong_quantity"))
        val fix = com.aktcl.aron.core.database.entity.GeoFixEntity(
            ClientIds.newUuid(), edit.memoUuid, "memo_edit", "ok", 23.79, 90.40, 10.0, provider = "fused",
            isMock = false, reused = false, deviceOwner = true, devOptionsEnabled = false, adbEnabled = false, autoTimeEnabled = true, mockAppPresent = false,
        )
        val out = committer.commit(edit, Fx.catalog, fix, promo = PromoContext(emptyList(), nodes, original = orig))
        val m = db.captureDao().memo(out.memoUuid)!!
        assertEquals(first.memoUuid, m.supersedesClientUuid)
        assertEquals("[60]", m.offerVersionIdsJson)
        assertEquals(listOf("sale", "promo_free"), db.captureDao().linesOf(m.clientUuid).map { it.lineKind })
        assertEquals(listOf("free_goods"), db.captureDao().discountsOf(m.clientUuid).map { it.kind })
        assertEquals(32_000L, m.offerDiscountMtk); assertEquals(45 * 8_000L, m.netMtk)
        assertEquals(2, m.lineCount); assertEquals(1, m.discountLineCount)
    }
}
