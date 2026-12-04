package com.aktcl.aron.feature.sale.domain

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aktcl.aron.core.common.ClientIds
import com.aktcl.aron.core.database.AronDatabase
import com.aktcl.aron.core.database.repo.CaptureRepository
import com.aktcl.aron.rules.BenefitKind
import com.aktcl.aron.rules.DiscountKind
import com.aktcl.aron.rules.PrizeDraw
import com.aktcl.aron.rules.ProductRef
import com.aktcl.aron.rules.PromoDayContext
import com.aktcl.aron.rules.PromoLevel
import com.aktcl.aron.rules.PromoOffer
import com.aktcl.aron.rules.PromoScheme
import com.aktcl.aron.rules.PromoType
import com.aktcl.aron.rules.QtyBasis
import com.aktcl.aron.rules.QtyUnit
import com.aktcl.aron.rules.SchemeBenefit
import com.aktcl.aron.rules.SchemePrize
import com.aktcl.aron.rules.SchemeTier
import com.aktcl.aron.rules.ScopeRef
import com.aktcl.aron.rules.TierKind
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * Lane promo-engine-2 PART 2: a ladder served in the bundle is read, priced OFFLINE by the shared calculation in the sale review, saved with its ladder members (tier, prize, gift,
 * the measured quantity and the stated priors), and restated unchanged by an edit that keeps its lines. The golden vectors (PromoLadderVectorsTest) carry the arithmetic; this is the path.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class SalePromotionsLadderTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, AronDatabase::class.java).allowMainThreadQueries().build()
    @After fun tearDown() = db.close()

    private val nodes = setOf(ScopeRef("route", 10231))
    private val from = LocalDate(2026, 9, 1); private val to = LocalDate(2026, 12, 31)

    /** A capped fixed-amount ladder with a memo label; its top step also gives a gift. As the server serves it (contract `Offer` with `rule`). */
    private val served = """[{"id":21,"offer_version_id":210,"code":"L1","group_code":"BDA","offer_type":"ladder","level":"memo","title_en":"BDA ladder","title_bn":null,
      "valid_from":"2026-09-01","valid_to":"2026-12-31","stacking":"exclusive","status":"active","qualifying":[{"product_level":"sku","product_id":100}],"scope":[],
      "rule":{"basis":"group","min_qty_base":null,"max_qty_base":null,"gap_rule":"lower_tier","must_include":[],"cap":{"limit_mtk":50000},"memo_label_en":"SS Reward","memo_label_bn":null,
        "tiers":[{"from_qty_base":20,"to_qty_base":39,"kind":"flat","block_qty_base":null,"benefits":[{"kind":"cash","amount_mtk":10000}]},
                 {"from_qty_base":40,"to_qty_base":null,"kind":"flat","block_qty_base":null,"benefits":[{"kind":"cash","amount_mtk":40000},{"kind":"gift","gift_id":3,"qty":1,"name_en":"Mug","name_bn":"মগ"}]}]}}]"""

    private fun ctx(day: PromoDayContext = PromoDayContext(), original: OriginalPromo? = null) =
        PromoContext(PromoBundle.offers(served), nodes, PromoBundle.titles(served), original, dayContext = day, ladders = PromoBundle.ladderTexts(served))

    private fun draft(qty: Long, visit: String = ClientIds.newUuid()) = SaleDraftOps.setQuantity(Fx.draft(visit), 100, qty, QtyUnit.STICK)

    @Test fun theReviewPricesTheLadderOfflineWithItsStepItsGiftAndItsLabel() {
        val r = SaleReviewCalculator.review(draft(40), Fx.catalog, promo = ctx())
        assertTrue(r.problems.toString(), r.problems.isEmpty())
        val cash = r.promo.single { it.kind == DiscountKind.OFFER }
        assertEquals(40_000L, cash.valueMtk); assertEquals(2, cash.tierNo); assertEquals(0, cash.lineIndex); assertEquals(40L, cash.basisQtyBase)
        assertEquals("the cap is on: the row states the earlier cash it was computed with", 0L, cash.priorValueMtk)
        val gift = r.promo.single { it.kind == DiscountKind.FREE_GOODS }
        assertEquals(3L, gift.giftId); assertEquals(1L, gift.qtyBase); assertEquals(0L, gift.valueMtk); assertEquals(2, gift.tierNo)
        assertTrue("a gift has no memo line", r.freeLines.isEmpty())
        assertEquals(40_000L, r.totals.offerDiscountMtk); assertEquals(320_000L - 40_000L, r.totals.netMtk); assertEquals(1, r.totals.lineCount)
        assertEquals(LadderText("SS Reward", null, mapOf(3L to OfferTitle("Mug", "মগ"))), r.ladderTexts[210L])
        // the lower step: no gift
        val low = SaleReviewCalculator.review(draft(39), Fx.catalog, promo = ctx())
        assertEquals(listOf(10_000L), low.promo.map { it.valueMtk }); assertEquals(1, low.promo.single().tierNo)
        // below the first step nothing is given
        assertTrue(SaleReviewCalculator.review(draft(19), Fx.catalog, promo = ctx()).promo.isEmpty())
        // a gift never counts against the stock of a SKU
        assertTrue(SaleReviewCalculator.freeUnitsBySku(Fx.maxr, 40, Fx.DATE, ctx(), Fx.catalog).isEmpty())
    }

    @Test fun theDailyCapTakesOffWhatTheOutletAlreadyGotTodayAndTheRowStatesIt() {
        val r = SaleReviewCalculator.review(draft(40), Fx.catalog, promo = ctx(PromoDayContext(capPriorMtk = mapOf("BDA" to 30_000L))))
        val cash = r.promo.single { it.kind == DiscountKind.OFFER }
        assertEquals(20_000L, cash.valueMtk); assertEquals(30_000L, cash.priorValueMtk)
        // used up: no cash; the gift of the step is still given
        val none = SaleReviewCalculator.review(draft(40), Fx.catalog, promo = ctx(PromoDayContext(capPriorMtk = mapOf("BDA" to 50_000L))))
        assertEquals(listOf(DiscountKind.FREE_GOODS), none.promo.map { it.kind }); assertEquals(0L, none.totals.offerDiscountMtk)
    }

    private val prizes = listOf(SchemePrize(75, 5_000), SchemePrize(21, 10_000), SchemePrize(4, 15_000))
    private val magic = PromoOffer(
        23, 230, PromoType.LADDER, from, to, qualifying = setOf(ProductRef("sku", 100)), level = PromoLevel.MEMO, groupCode = "MB",
        scheme = PromoScheme(QtyBasis.GROUP, listOf(SchemeTier(20, null, TierKind.FLAT, null, listOf(SchemeBenefit(BenefitKind.PRIZE, prizes = prizes))))),
    )

    @Test fun thePrizeIsDrawnOnThePhoneFromTheVisitOfTheDraftSoAnEditDrawsTheSamePrize() {
        val seen = HashSet<Int>()
        repeat(40) {
            val visit = ClientIds.newUuid(); val id = UUID.fromString(visit)
            val want = PrizeDraw.pick(id.mostSignificantBits, id.leastSignificantBits, 230, 1, prizes.map { it.weight })
            val row = SaleReviewCalculator.review(draft(20, visit), Fx.catalog, promo = PromoContext(listOf(magic), nodes)).promo.single()
            assertEquals(want + 1, row.prizeNo); assertEquals(prizes[want].amountMtk, row.valueMtk); assertEquals(1, row.tierNo)
            // another quantity, another memo UUID of the same visit: the same prize
            assertEquals(want + 1, SaleReviewCalculator.review(draft(25, visit), Fx.catalog, promo = PromoContext(listOf(magic), nodes)).promo.single().prizeNo)
            seen += want
        }
        assertTrue("forty visits do not all draw one prize", seen.size >= 2)
    }

    @Test fun theSaveStatesTheLadderMembersAndAKeptEditStatesThemAgain() = runTest {
        val repo = CaptureRepository(db) { "2026-10-05T04:36:00.000Z" }
        val committer = SaleCommitter(repo, FakeNumbers(), { _, r -> Fx.meta().copy(routeId = r) }, { "2026-10-05T04:35:00.000Z" }, findMemo = { db.captureDao().memo(it) })
        val u = ClientIds.newUuid(); val (v, f) = Fx.visit(u)
        repo.recordVisitOpen(v, f); Fx.seedStock(repo)
        val first = committer.commit(draft(40, u), Fx.catalog, promo = ctx(PromoDayContext(capPriorMtk = mapOf("BDA" to 30_000L))))
        val memo = db.captureDao().memo(first.memoUuid)!!
        assertEquals(1, memo.lineCount); assertEquals(2, memo.discountLineCount); assertEquals(20_000L, memo.offerDiscountMtk); assertEquals("[210]", memo.offerVersionIdsJson)
        val rows = db.captureDao().discountsOf(first.memoUuid).sortedBy { it.kind }
        val gift = rows[0]; val cash = rows[1]
        assertEquals("free_goods", gift.kind); assertNull(gift.skuId); assertEquals(3L, gift.giftId); assertEquals(1L, gift.qtyBase); assertEquals(0L, gift.valueMtk)
        assertEquals(2, gift.tierNo); assertEquals(40L, gift.basisQtyBase); assertEquals(30_000L, gift.priorValueMtk); assertEquals(1, gift.lineNo)
        assertEquals("offer", cash.kind); assertEquals(100L, cash.skuId); assertEquals(20_000L, cash.valueMtk); assertEquals(2, cash.tierNo); assertNull(cash.prizeNo)
        assertEquals(40L, cash.basisQtyBase); assertEquals(30_000L, cash.priorValueMtk); assertNull(cash.priorQtyBase); assertEquals(210L, cash.offerVersionId)
        assertEquals("only the sale line is a memo line", listOf("sale"), db.captureDao().linesOf(first.memoUuid).map { it.lineKind })

        // the edit keeps its lines: the rows stand as they were stated, though the cap would give another amount today and the ladder is gone from the bundle
        val orig = PromoOriginals.read(db.captureDao(), first.memoUuid)!!
        assertEquals(2, orig.rows.size)
        val edit = draft(40, u).copy(edit = EditContext(first.memoUuid, "wrong_quantity"))
        val fix = com.aktcl.aron.core.database.entity.GeoFixEntity(
            ClientIds.newUuid(), edit.memoUuid, "memo_edit", "ok", 23.79, 90.40, 10.0, provider = "fused",
            isMock = false, reused = false, deviceOwner = true, devOptionsEnabled = false, adbEnabled = false, autoTimeEnabled = true, mockAppPresent = false,
        )
        val out = committer.commit(edit, Fx.catalog, fix, promo = PromoContext(emptyList(), nodes, original = orig))
        suspend fun stated(uuid: String) = db.captureDao().discountsOf(uuid)
            .map { listOf(it.kind, it.skuId, it.qtyBase, it.valueMtk, it.offerId, it.offerVersionId, it.basisQtyBase, it.lineNo, it.tierNo, it.prizeNo, it.giftId, it.priorQtyBase, it.priorValueMtk).joinToString("|") }.sorted()
        assertEquals(stated(first.memoUuid), stated(out.memoUuid))
        assertEquals(20_000L, db.captureDao().memo(out.memoUuid)!!.offerDiscountMtk)
    }

    @Test fun theEarlierMemosOfTheDayGiveThePriorsAndASupersededOrEditedMemoDoesNotCount() {
        val dayOffer = PromoOffer(
            24, 240, PromoType.LADDER, from, to, qualifying = setOf(ProductRef("brand", 7)), level = PromoLevel.MEMO, groupCode = "DAY",
            scheme = PromoScheme(QtyBasis.DAY, listOf(SchemeTier(100, null, TierKind.RATE, 100, listOf(SchemeBenefit(BenefitKind.CASH, amountMtk = 10_000))))),
        )
        val capped = PromoBundle.offers(served).single()
        val refs = mapOf(100L to setOf(ProductRef("sku", 100), ProductRef("brand", 7)), 103L to setOf(ProductRef("sku", 103), ProductRef("brand", 8)))
        val memos = listOf(
            DayMemo("a", null, listOf(100L to 60L), listOf(21L to 10_000L)),                       // replaced by b
            DayMemo("b", "a", listOf(100L to 70L, 103L to 5L), listOf(21L to 10_000L, 99L to 500L)), // 99: an offer of another group
            DayMemo("c", null, listOf(100L to 30L), listOf(21L to 10_000L, null to 700L)),          // a memo-level row names no offer of the group
        )
        assertTrue(PromoDay.needed(listOf(dayOffer))); assertTrue(PromoDay.needed(listOf(capped))); assertTrue(!PromoDay.needed(listOf(magic)))
        val groups = mapOf(21L to "BDA", 99L to "OTHER")
        val all = PromoDay.context(listOf(dayOffer, capped, magic), groups, refs, memos, null)
        assertEquals(mapOf(240L to 100L), all.dayPriorQty); assertEquals(mapOf("BDA" to 20_000L), all.capPriorMtk)
        assertNull(all.seedHi)
        // editing c: it does not count against itself
        val editing = PromoDay.context(listOf(dayOffer, capped), groups, refs, memos, "c")
        assertEquals(mapOf(240L to 70L), editing.dayPriorQty); assertEquals(mapOf("BDA" to 10_000L), editing.capPriorMtk)
        // the day-total ladder pays the difference: 70 earlier + 40 now reach the first 100
        val r = SaleReviewCalculator.review(draft(40), Fx.catalog.mapValues { (_, s) -> s.copy(productRefs = refs[s.skuId] ?: s.productRefs) }, promo = PromoContext(listOf(dayOffer), nodes, dayContext = editing))
        assertEquals(10_000L, r.promo.single().valueMtk); assertEquals(70L, r.promo.single().priorQtyBase)
        assertTrue(SaleReviewCalculator.review(draft(20), Fx.catalog.mapValues { (_, s) -> s.copy(productRefs = refs[s.skuId] ?: s.productRefs) }, promo = PromoContext(listOf(dayOffer), nodes, dayContext = editing)).promo.isEmpty())
    }

    @Test fun theBundleReaderReadsALadderStrictlyAndSkipsWhatItDoesNotKnow() {
        val o = PromoBundle.offers(served).single()
        assertEquals(PromoType.LADDER, o.type); assertEquals(210L, o.offerVersionId); assertEquals("BDA", o.groupCode); assertTrue(!o.additive)
        assertEquals(50_000L, o.scheme!!.capLimitMtk); assertEquals(2, o.scheme!!.tiers.size); assertEquals(QtyBasis.GROUP, o.scheme!!.basis)
        assertEquals(mapOf(21L to "BDA"), PromoBundle.groups(served))
        assertEquals(OfferTitle("BDA ladder", null), PromoBundle.titles(served)[210L])
        fun skipped(what: String, from: String, with: String) { assertTrue(what, served.contains(from)); assertTrue(what, PromoBundle.offers(served.replace(from, with)).isEmpty()) }
        skipped("a benefit kind this build does not know", """{"kind":"cash","amount_mtk":10000}""", """{"kind":"points","amount_mtk":10000}""")
        skipped("a member this build does not know", """"gap_rule":"lower_tier",""", """"gap_rule":"lower_tier","per_outlet_limit":2,""")
        skipped("a number sent as text", """"amount_mtk":40000""", """"amount_mtk":"40000"""")
        skipped("a ladder is never stackable", """"stacking":"exclusive"""", """"stacking":"stackable"""")
        skipped("a ladder with no rule", """"rule":{""", """"rules":{""")
        skipped("a scheme the shared rules refuse (a rate tier with no block)", """"kind":"flat","block_qty_base":null,"benefits":[{"kind":"cash","amount_mtk":10000}]""", """"kind":"rate","block_qty_base":null,"benefits":[{"kind":"cash","amount_mtk":10000}]""")
        // "always adds" on an older offer type is read; a build before this release read it as exclusive
        val additive = """[{"id":5,"group_code":"G","offer_type":"amount_per_unit","level":"line","discount_mtk_per_unit":100,"valid_from":"2026-09-01","valid_to":"2026-12-31","stacking":"additive","offer_version_id":50}]"""
        assertTrue(PromoBundle.offers(additive).single().additive)
        assertTrue(!PromoBundle.offers(additive.replace("additive", "exclusive")).single().additive)
    }
}
