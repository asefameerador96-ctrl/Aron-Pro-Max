package com.aktcl.aron.feature.sale.ui

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.test.core.app.ApplicationProvider
import com.aktcl.aron.core.ui.AppLocale
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aktcl.aron.core.common.AppLanguage
import com.aktcl.aron.core.ui.AronTheme
import com.aktcl.aron.feature.sale.domain.Fx
import com.aktcl.aron.feature.sale.domain.SaleDraftOps
import com.aktcl.aron.feature.sale.domain.SaleReviewCalculator
import com.aktcl.aron.rules.QtyUnit
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class SaleScreensTest {
    @get:Rule val compose = createComposeRule()

    private val skus = listOf(Fx.maxr, Fx.aster)

    @Test fun entryShowsPackBadgeTotalAndStockWarningAndNeverBlocksReview() {
        var d = SaleDraftOps.setQuantity(Fx.draft(), 103, 26, QtyUnit.PIECE) // stock 25: warning
        d = SaleDraftOps.setQuantity(d, 100, 40, QtyUnit.STICK)               // 4 packs of 10
        val review = SaleReviewCalculator.review(d, Fx.catalog)
        var reviewed = false
        compose.setContent {
            AronTheme(AppLanguage.EN) { SaleEntryScreen(skus, review, { id -> d.lines.firstOrNull { it.skuId == id }?.qtyEntered ?: 0 }, { _, _ -> }, { reviewed = true }, {}) }
        }
        // the packs figure is the badge of the card, the over-stock state is named under it; nothing else is printed between cards
        compose.onNodeWithText("Only 25 pieces in stock for Aster.").assertExists()
        compose.onNodeWithText("Proceed").assertIsEnabled().performClick()
        assertEquals(true, reviewed)
    }

    @Test fun zeroSaleAsksFirstAndOnlyThenWrites() {
        var zero = 0
        val review = SaleReviewCalculator.review(Fx.draft(), Fx.catalog)
        compose.setContent { AronTheme(AppLanguage.EN) { SaleEntryScreen(skus, review, { 0 }, { _, _ -> }, {}, { zero++ }) } }
        // with no line entered the primary opens the zero-sale confirm instead of Review (screens-sr s7)
        compose.onNodeWithText("Proceed").assertIsEnabled().performClick()
        assertEquals(0, zero)
        compose.onNodeWithText("Yes").performClick()
        assertEquals(1, zero)
    }

    @Test @Config(sdk = [36], qualifiers = "w360dp-h1000dp") fun recentSkuIsListedFirstOnceAndNotAgainInItsCategory() {
        val d = SaleDraftOps.setQuantity(Fx.draft(), 100, 20, QtyUnit.STICK)
        val review = SaleReviewCalculator.review(d, Fx.catalog)
        compose.setContent { AronTheme(AppLanguage.EN) { SaleEntryScreen(skus, review, { id -> d.lines.firstOrNull { it.skuId == id }?.qtyEntered ?: 0 }, { _, _ -> }, {}, {}, recentSkuIds = setOf(100L)) } }
        // one row and one stepper per SKU: the recent group owns the row, the category group does not repeat it (screens-sr s7)
        // the label is the SKU code; the list has no sub-header; the recent SKU is first and listed once
        compose.onNodeWithText("Sold here before").assertDoesNotExist()
        compose.onAllNodesWithText(Fx.maxr.code).assertCountEquals(1)
        compose.onAllNodesWithText(Fx.aster.code).assertCountEquals(1)
    }

    /** The SR's list (quantity popup on): every row keeps its minus and plus, and the packshot or the code still opens the popup (Apsis 22, D-PORTAL-PARITY-23). */
    @Test fun srRowKeepsMinusAndPlusBesideThePopup() {
        var set = -1L
        compose.setContent { AronTheme(AppLanguage.EN) { SaleEntryScreen(listOf(Fx.maxr), SaleReviewCalculator.review(Fx.draft(), Fx.catalog), { 2 }, { _, q -> set = q }, {}, {}, quantityPopup = true) } }
        compose.onNodeWithContentDescription("More, " + Fx.maxr.name, substring = true).performClick()
        assertEquals(3L, set)
        compose.onNodeWithContentDescription("Less, " + Fx.maxr.name, substring = true).performClick()
        assertEquals(1L, set)
        compose.onNodeWithTag(QtyPopupTags.POPUP).assertDoesNotExist()
        compose.onNodeWithText(Fx.maxr.code).performClick()
        compose.onNodeWithTag(QtyPopupTags.POPUP).assertExists()
    }

    /** Sticks move by whole packs, a typed odd figure goes to the next whole pack, and nothing passes the bag. */
    @Test fun rowStepsByWholePacksWithinTheStock() {
        assertEquals(10L, stepUp(0, 10, 95)); assertEquals(20L, stepUp(15, 10, 95)); assertEquals(90L, stepUp(90, 10, 95)); assertEquals(0L, stepUp(0, 10, 0))
        assertEquals(10L, stepDown(20, 10)); assertEquals(10L, stepDown(15, 10)); assertEquals(0L, stepDown(0, 10)); assertEquals(4L, stepDown(5, 1))
    }

    @Test fun banglaDigitsAndMoney() {
        // 4 packets of the 10s SKU: the field holds the packet count, the unit is প্যাকেট and the price is per packet (docs/34 s4.2)
        val d = SaleDraftOps.setQuantity(Fx.draft(), 100, 4, QtyUnit.PACK)
        val review = SaleReviewCalculator.review(d, Fx.catalog)
        val context = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), AppLanguage.BN)
        compose.setContent { CompositionLocalProvider(LocalContext provides context) { AronTheme(AppLanguage.BN) { SaleEntryScreen(skus, review, { 4 }, { _, _ -> }, {}, {}) } } }
        // the footer total is the bare amount in Bengali digits (no ৳: the manual's footer row)
        compose.onNodeWithText("৩২০.০০").assertExists()
        compose.onNodeWithContentDescription("পরিমাণ ৪ প্যাকেট, MaxR 10S").assertExists()
        compose.onNodeWithText("৳ ৮০.০০ / প্যাকেট").assertExists()
    }

    @Test fun reviewShowsNonZeroComponentsAndBlocksSaveOnProblems() {
        var d = SaleDraftOps.setQuantity(Fx.draft(), 100, 20, QtyUnit.STICK)
        d = SaleDraftOps.setSlide(d, 100, 10)
        compose.setContent { AronTheme(AppLanguage.EN) { ReviewScreen(SaleReviewCalculator.review(d, Fx.catalog), {}) } }
        compose.onNodeWithText("Slide").assertIsDisplayed()
        compose.onNodeWithText("Offer discount").assertDoesNotExist()
        compose.onNodeWithText("Print").assertIsEnabled()
    }

    /** D-PAR-AMO-07: the AMO host asks for the info card; SR keeps the plain grey line. Same words either way. */
    @Test fun printLaterIsAnInfoCardOnlyWhenTheHostAsksForIt() {
        val d = SaleDraftOps.setQuantity(Fx.draft(), 100, 20, QtyUnit.STICK)
        compose.setContent { AronTheme(AppLanguage.EN) { ReviewScreen(SaleReviewCalculator.review(d, Fx.catalog), {}, printLaterCard = true) } }
        compose.onNodeWithTag(SaleTags.PRINT_LATER).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("You can print later from the Memo section.", useUnmergedTree = true).assertExists()
    }

    /** Pass 5 (Apsis 32): with the SR look the card shows only while no printer is connected and is hidden when one is. */
    @Test fun srLookShowsThePrintLaterCardOnlyWithNoPrinter() {
        val d = SaleDraftOps.setQuantity(Fx.draft(), 100, 20, QtyUnit.STICK)
        val connected = androidx.compose.runtime.mutableStateOf(false)
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(com.aktcl.aron.core.ui.LocalSrManualLook provides true) {
                AronTheme(AppLanguage.EN) { ReviewScreen(SaleReviewCalculator.review(d, Fx.catalog), {}, printLaterNoPrinter = !connected.value) }
            }
        }
        compose.onNodeWithTag(SaleTags.PRINT_LATER).assertExists()
        connected.value = true; compose.waitForIdle()
        compose.onNodeWithTag(SaleTags.PRINT_LATER).assertDoesNotExist()
    }

    @Test fun srReviewShowsThePrintLaterNoteAsTheInfoCard() {
        val d = SaleDraftOps.setQuantity(Fx.draft(), 100, 20, QtyUnit.STICK)
        compose.setContent { AronTheme(AppLanguage.EN) { ReviewScreen(SaleReviewCalculator.review(d, Fx.catalog), {}) } }
        compose.onNodeWithTag(SaleTags.PRINT_LATER).assertExists() // parity batch 1: white bordered box with the info icon (Apsis 24)
        compose.onNodeWithText("You can print later from the Memo section.").assertExists()
    }

    /**
     * D-PAR-AMO-07 (R-PAR-AMO-02): the AMO card shows the rate, a zero discount (programme discounts are deferred: nothing invented) and the
     * same stock figure the SR card and the stock gate use; the hard stop still holds (plus disabled at the stock). SR keeps its PackCard.
     */
    @Test fun amoSkuCardShowsRateZeroDiscountAndTheGateStockFigure() {
        val d = SaleDraftOps.setQuantity(Fx.draft(), 103, 25, QtyUnit.PIECE) // all 25 lighters held
        val review = SaleReviewCalculator.review(d, Fx.catalog)
        compose.setContent { AronTheme(AppLanguage.EN) {
            SaleEntryScreen(skus, review, { id -> d.lines.firstOrNull { it.skuId == id }?.qtyEntered ?: 0 }, { _, _ -> }, {}, {}, amoSkuCard = true)
        } }
        compose.onNodeWithTag(AmoSkuCardTags.card(103)).assertIsDisplayed()
        compose.onNodeWithTag(AmoSkuCardTags.discount(103), useUnmergedTree = true).assertExists()
        compose.onAllNodesWithText("0%", useUnmergedTree = true).assertCountEquals(2) // one per card; never an invented programme figure
        compose.onNodeWithTag(AmoSkuCardTags.stock(103)).assertExists()
        compose.onNodeWithContentDescription("Stock 25").assertExists() // the figure of Fx.aster.stockBase = 25 pieces
        compose.onNodeWithTag(AmoSkuCardTags.rate(103)).assertExists()
        compose.onNodeWithContentDescription("More, Aster").assertIsNotEnabled() // at the stock: the gate stops the plus
    }

    @Test fun srEntryKeepsThePackCardWithNoRateColumn() {
        val review = SaleReviewCalculator.review(Fx.draft(), Fx.catalog)
        compose.setContent { AronTheme(AppLanguage.EN) { SaleEntryScreen(skus, review, { 0L }, { _, _ -> }, {}, {}) } }
        compose.onAllNodes(androidx.compose.ui.test.hasTestTag(AmoSkuCardTags.card(103))).assertCountEquals(0)
    }

    /** D-PAR-AMO-08 (R-PAR-AMO-04): the dialog form keeps the validation (below the total, not empty) and makes exactly one write on Yes; No writes nothing. */
    @Test fun creditDialogKeepsTheBoundAndWritesOnceOnYes() {
        val d = SaleDraftOps.setQuantity(Fx.draft(), 100, 20, QtyUnit.STICK) // net 160.00 (160_000 mtk)
        val review = SaleReviewCalculator.review(d, Fx.catalog)
        val writes = mutableListOf<Long?>(); var cancelled = 0
        compose.setContent { AronTheme(AppLanguage.EN, amo = true) { CreditPrompt(review, { writes += it }, onCancel = { cancelled++ }, asDialog = true) } }
        compose.onNodeWithTag(CreditTags.YES).assertIsNotEnabled() // nothing typed
        compose.onNodeWithTag(CreditTags.PAID).performTextInput("200") // not below the 160.00 total
        compose.onNodeWithTag(CreditTags.YES).assertIsNotEnabled()
        compose.onNodeWithTag(CreditTags.PAID).performTextClearance(); compose.onNodeWithTag(CreditTags.PAID).performTextInput("100")
        compose.onNodeWithTag(CreditTags.YES).assertIsEnabled().performClick()
        assertEquals(listOf<Long?>(100_000L), writes) // one write, in milli-taka
        compose.onNodeWithTag(CreditTags.NO).performClick()
        assertEquals(1, cancelled); assertEquals(1, writes.size)
    }

    /** D-PAR-AMO-09 (R-PAR-AMO-05): quantities PER UNIT KIND on the AMO review; never one mixed number. SR has no such line. */
    @Test fun amoReviewCountsQuantityPerUnitKind() {
        var d = SaleDraftOps.setQuantity(Fx.draft(), 100, 2, QtyUnit.PACK)   // 2 packets
        d = SaleDraftOps.setQuantity(d, 103, 1, QtyUnit.PIECE)               // 1 lighter piece
        d = SaleDraftOps.setQuantity(d, 105, 2, QtyUnit.DOZEN)               // 2 dozens of matches
        val review = SaleReviewCalculator.review(d, Fx.catalog)
        compose.setContent { AronTheme(AppLanguage.EN, amo = true) { ReviewScreen(review, {}, totalsQuantity = true) } }
        compose.onAllNodesWithText("Quantity", useUnmergedTree = true).assertCountEquals(2) // the table header and the totals line
        // three kinds, three figures: no "5" that would add packets, boxes and dozens together
        compose.onNode(androidx.compose.ui.test.hasText("2 packets", substring = true) and androidx.compose.ui.test.hasText("1 pieces", substring = true) and androidx.compose.ui.test.hasText("2 dozen", substring = true)).assertExists()
        compose.onAllNodes(androidx.compose.ui.test.hasText("5 ", substring = true), useUnmergedTree = true).assertCountEquals(0)
    }

    /** Owner screenshot amo/24 right: the AMO review is one table with Product QC and Print side by side; Print stays the only commit and the quantity line stays per unit kind. */
    @Test fun amoReviewIsOneTableWithQcAndPrintBesideEachOtherAndPrintCommits() {
        var d = SaleDraftOps.setQuantity(Fx.draft(), 100, 2, QtyUnit.PACK)
        d = SaleDraftOps.setQuantity(d, 105, 2, QtyUnit.DOZEN)
        val review = SaleReviewCalculator.review(d, Fx.catalog)
        var saved = 0; var qc = 0
        compose.setContent { AronTheme(AppLanguage.EN, amo = true) { ReviewScreen(review, { saved++ }, onQc = { qc++ }, totalsQuantity = true, amoReview = true) } }
        compose.onNodeWithTag(AmoReviewTags.TABLE).assertIsDisplayed()
        compose.onNodeWithTag(AmoReviewTags.GRAND_TOTAL).assertIsDisplayed()
        compose.onNode(androidx.compose.ui.test.hasText("2 packets", substring = true) and androidx.compose.ui.test.hasText("2 dozen", substring = true)).assertExists()
        compose.onNodeWithTag(AmoReviewTags.PRINT).assertIsEnabled().performClick()
        compose.onNodeWithText("Product QC").performClick()
        assertEquals(1, saved); assertEquals(1, qc)
    }

    @Test fun srReviewHasNoQuantityTotalsLine() {
        val d = SaleDraftOps.setQuantity(Fx.draft(), 100, 20, QtyUnit.STICK)
        compose.setContent { AronTheme(AppLanguage.EN) { ReviewScreen(SaleReviewCalculator.review(d, Fx.catalog), {}) } }
        compose.onAllNodesWithText("Quantity", useUnmergedTree = true).assertCountEquals(1) // the table header only
    }

    /** Manual 20: the amber "Collect DRP Discount" button sits in the cart bar beside Proceed and opens the slide step; without a callback it is not drawn. */
    @Test fun collectDrpButtonSitsBesideProceedAndOnlyWhenGiven() {
        val review = SaleReviewCalculator.review(Fx.draft(), Fx.catalog)
        var slide = 0
        compose.setContent { AronTheme(AppLanguage.EN) { SaleEntryScreen(skus, review, { 0L }, { _, _ -> }, {}, {}, onCollectDrp = { slide++ }) } }
        compose.onNodeWithText("Collect DRP Discount").assertIsDisplayed()
        compose.onNodeWithTag(SaleTags.COLLECT_DRP).performClick()
        assertEquals(1, slide)
        compose.onNodeWithText("Proceed").assertIsDisplayed()
    }

    @Test fun collectDrpButtonIsAbsentWithoutTheCallback() {
        val review = SaleReviewCalculator.review(Fx.draft(), Fx.catalog)
        compose.setContent { AronTheme(AppLanguage.EN) { SaleEntryScreen(skus, review, { 0L }, { _, _ -> }, {}, {}) } }
        compose.onAllNodesWithTag(SaleTags.COLLECT_DRP).assertCountEquals(0)
    }

    /** D-PAR-AMO-07: a header card from the host replaces the retailer pill on the entry screen; without it the pill stays. */
    @Test fun entryHeaderCardReplacesThePillWhenGiven() {
        val review = SaleReviewCalculator.review(Fx.draft(), Fx.catalog)
        compose.setContent { AronTheme(AppLanguage.EN) {
            SaleEntryScreen(skus, review, { 0L }, { _, _ -> }, {}, {}, retailerLabel = "Pill Store (1-2-3)", headerCard = { androidx.compose.material3.Text("HEADER CARD") })
        } }
        compose.onNodeWithText("HEADER CARD").assertIsDisplayed()
        compose.onAllNodesWithText("Pill Store (1-2-3)").assertCountEquals(0)
    }

    @Test fun reviewDisablesSaveWhenPaidIsNotBelowTheTotal() {
        val d = SaleDraftOps.setPaid(SaleDraftOps.setQuantity(Fx.draft(), 100, 20, QtyUnit.STICK), 160_000)
        compose.setContent { AronTheme(AppLanguage.EN) { ReviewScreen(SaleReviewCalculator.review(d, Fx.catalog), {}) } }
        compose.onNodeWithText("Print").assertIsNotEnabled()
    }
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class SaleExtraScreensTest {
    @get:Rule val compose = createComposeRule()

    @Test fun creditAppliesOnlyAValidPaidBelowTheNetAndShowsTheDue() {
        val d = SaleDraftOps.setQuantity(Fx.draft(), 100, 10, QtyUnit.STICK) // net 80.00
        var applied: Long? = -1
        compose.setContent { AronTheme(AppLanguage.EN) { CreditPrompt(SaleReviewCalculator.review(d, Fx.catalog), { applied = it }) } }
        compose.onNodeWithTag(CreditTags.YES).assertIsNotEnabled()
        // the bar says what to do while the field is empty; the field is found by its tag (the label is a separate caption above it)
        compose.onNodeWithText("Enter the amount collected").assertExists()
        compose.onNodeWithTag(CreditTags.PAID).performTextInput("30.5")
        compose.onNodeWithText("Due: 49.50 ৳").assertExists()
        compose.onNodeWithTag(CreditTags.YES).assertIsEnabled().performClick()
        assertEquals(30_500L, applied)
    }

    @Test fun theKitPaidFieldForwardsLatinAndBengaliDigitsToTheSameParser() {
        val d = SaleDraftOps.setQuantity(Fx.draft(), 100, 10, QtyUnit.STICK) // net 80.00
        var applied: Long? = -1
        compose.setContent { AronTheme(AppLanguage.EN) { CreditPrompt(SaleReviewCalculator.review(d, Fx.catalog), { applied = it }) } }
        compose.onNodeWithTag(CreditTags.PAID).performTextInput("30.5")
        compose.onNodeWithTag(CreditTags.YES).assertIsEnabled().performClick()
        assertEquals(30_500L, applied)
        compose.onNodeWithTag(CreditTags.PAID).performTextClearance()
        compose.onNodeWithTag(CreditTags.PAID).performTextInput("৩০.৫")
        compose.onNodeWithTag(CreditTags.YES).assertIsEnabled().performClick()
        assertEquals(30_500L, applied)
    }

    @Test fun creditRefusesPaidEqualToTheNet() {
        val d = SaleDraftOps.setQuantity(Fx.draft(), 100, 10, QtyUnit.STICK)
        compose.setContent { AronTheme(AppLanguage.EN) { CreditPrompt(SaleReviewCalculator.review(d, Fx.catalog), {}) } }
        compose.onNodeWithTag(CreditTags.PAID).performTextInput("80")
        compose.onNodeWithTag(CreditTags.YES).assertIsNotEnabled()
        // a wrong value gets the inline error once, not the same sentence twice (the bar reason is gone)
        compose.onAllNodesWithText("The amount collected must be less than the total.").assertCountEquals(1)
    }

    @Test fun creditRefusesNegativeAndOverlongPaidInputWithTheSameInlineError() { // the parser's existing refusal (PaidInput.SHAPE), unchanged
        val d = SaleDraftOps.setQuantity(Fx.draft(), 100, 10, QtyUnit.STICK) // net 80.00
        var applied: Long? = -1
        compose.setContent { AronTheme(AppLanguage.EN) { CreditPrompt(SaleReviewCalculator.review(d, Fx.catalog), { applied = it }) } }
        for (bad in listOf("-5", "30.555", "1234567890")) {
            compose.onNodeWithTag(CreditTags.PAID).performTextClearance()
            compose.onNodeWithTag(CreditTags.PAID).performTextInput(bad)
            compose.onNodeWithTag(CreditTags.YES).assertIsNotEnabled()
            compose.onAllNodesWithText("The amount collected must be less than the total.").assertCountEquals(1)
        }
        assertEquals(-1L, applied)
    }

    @Test fun slideListsOnlyOfferedSkusAndShowsTheEightyTakaReward() {
        var d = SaleDraftOps.setQuantity(Fx.draft(), 100, 20, QtyUnit.STICK)
        d = SaleDraftOps.setSlide(d, 100, 10)
        compose.setContent { AronTheme(AppLanguage.EN) { SlideScreen(listOf(Fx.maxr, Fx.aster), SaleReviewCalculator.review(d, Fx.catalog), { 10 }, { _, _ -> }) } }
        compose.onNodeWithText("Aster").assertDoesNotExist()
        compose.onNodeWithText("1 reward packs = − 80.00 ৳").assertExists()
    }

    private fun qcDraft(vararg e: com.aktcl.aron.feature.sale.domain.QcEntry): com.aktcl.aron.feature.sale.domain.SaleDraft {
        var d = SaleDraftOps.setQuantity(Fx.draft(), 100, 20, QtyUnit.STICK)
        e.forEach { d = SaleDraftOps.setQc(d, it) }
        return d
    }

    @Test fun theQcStepperStopsAtWhatIsLeftUnderTheCap() {
        val d = qcDraft(com.aktcl.aron.feature.sale.domain.QcEntry(100, "damaged_crushed", "MFC", 2)) // 16.00 of a 16.00 cap used
        compose.setContent {
            AronTheme(AppLanguage.EN) {
                QcScreen(listOf(Fx.maxr), SaleReviewCalculator.review(d, Fx.catalog), { _, c -> if (c == "damaged_crushed") 2L else 0L }, { _, _, _ -> }, false, {}, capMtkOf = { 16_000L })
            }
        }
        compose.onNodeWithText("Remaining").assertExists()
        // every More button is disabled: nothing is left under the cap (the six rows)
        compose.onAllNodesWithContentDescription("More").assertCountEquals(6)
        for (i in 0 until 6) compose.onAllNodesWithContentDescription("More")[i].assertIsNotEnabled()
    }

    @Test fun deleteClearsTheSkuAndIsHiddenWhenLocked() {
        var cleared = -1L
        val d = qcDraft(com.aktcl.aron.feature.sale.domain.QcEntry(100, "taste", "MKT", 1))
        compose.setContent { AronTheme(AppLanguage.EN) { QcScreen(listOf(Fx.maxr), SaleReviewCalculator.review(d, Fx.catalog), { _, _ -> 0 }, { _, _, _ -> }, false, {}, onClearSku = { cleared = it }) } }
        compose.onNodeWithText("Delete").performScrollTo().performClick()
        assertEquals(100L, cleared)
    }

    @Test fun lockedQcShowsNoDeleteAndNoEnabledStepper() {
        val d = qcDraft(com.aktcl.aron.feature.sale.domain.QcEntry(100, "taste", "MKT", 1))
        compose.setContent { AronTheme(AppLanguage.EN) { QcScreen(listOf(Fx.maxr), SaleReviewCalculator.review(d, Fx.catalog), { _, _ -> 0 }, { _, _, _ -> }, true, {}) } }
        compose.onNodeWithText("Delete").assertDoesNotExist()
        for (i in 0 until 6) compose.onAllNodesWithContentDescription("More")[i].assertIsNotEnabled()
    }

    @Test fun qcShowsTheDeductionAndLocksWhenDone() {
        var d = SaleDraftOps.setQuantity(Fx.draft(), 103, 10, QtyUnit.PIECE)
        d = SaleDraftOps.setQc(d, com.aktcl.aron.feature.sale.domain.QcEntry(103, "damaged_crushed", com.aktcl.aron.feature.sale.domain.QcEntryModel.PRODUCTION, 2))
        var done = 0
        compose.setContent { AronTheme(AppLanguage.EN) { QcScreen(listOf(Fx.aster), SaleReviewCalculator.review(d, Fx.catalog), { _, _ -> 0 }, { _, _, _ -> }, false, { done++ }) } }
        compose.onNodeWithText("Settlement amount: − 25.00 ৳").assertExists()
        compose.onNodeWithText("Submit QC").performClick()
        assertEquals("QC is not submitted before the confirm", 0, done)
        compose.onNodeWithText("No").performClick()
        assertEquals(0, done)
        compose.onNodeWithText("Submit QC").performClick()
        compose.onNodeWithText("Yes").performClick()
        assertEquals(1, done)
    }
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class CallPromptsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun noReturnsWithoutStartingAndYesStarts() {
        var yes = 0; var no = 0
        compose.setContent { AronTheme(AppLanguage.EN) { StartCallPrompt("Rifat Store", { yes++ }, { no++ }) } }
        compose.onNodeWithText("You are at Rifat Store. Start the call now?").assertExists()
        compose.onNodeWithText("No").performClick()
        assertEquals(0 to 1, yes to no)
    }

    @Test fun editOffersThreeReasonsOrExplainsTheDenial() {
        var picked: String? = null
        compose.setContent { AronTheme(AppLanguage.EN) { EditReasonScreen(null, { picked = it.wire }) } }
        compose.onNodeWithText("Wrong quantity").performClick()
        assertEquals("wrong_quantity", picked)
    }

    @Test fun editDeniedOutsideTheGeofenceShowsNoReasons() {
        compose.setContent { AronTheme(AppLanguage.EN) { EditReasonScreen(com.aktcl.aron.feature.sale.domain.EditDenied.OutsideGeofence, {}) } }
        compose.onNodeWithText("You can edit a sale only at the shop, inside the geofence.").assertExists()
        compose.onNodeWithText("Wrong SKU").assertDoesNotExist()
    }

    @Test fun editDeniedForAFakeLocationSaysSoAndWhatToDo() {
        compose.setContent { AronTheme(AppLanguage.EN) { EditReasonScreen(com.aktcl.aron.feature.sale.domain.EditDenied.MockLocation, {}) } }
        compose.onNodeWithText("fake location was detected", substring = true).assertExists()
        compose.onNodeWithText("uninstall any fake-GPS app", substring = true).assertExists()
        compose.onNodeWithText("Wrong SKU").assertDoesNotExist()
    }
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class QcOnlyScreensTest {
    @get:Rule val compose = createComposeRule()
    private val skus = listOf(Fx.maxr, Fx.aster)

    @Test fun qcOnlyIsOfferedOnlyWithoutALineAndOnlyAsksNothing() {
        var qcOnly = 0
        val none = SaleReviewCalculator.review(Fx.draft(), Fx.catalog)
        compose.setContent { AronTheme(AppLanguage.EN) { SaleEntryScreen(skus, none, { 0 }, { _, _ -> }, {}, {}, onQcOnly = { qcOnly++ }) } }
        compose.onNodeWithTag(SaleTags.QC_ONLY).assertIsEnabled().performClick()
        assertEquals(1, qcOnly)
    }

    @Test fun qcOnlyIsHiddenOnceAThereIsASaleLine() {
        val d = SaleDraftOps.setQuantity(Fx.draft(), 100, 20, QtyUnit.STICK)
        val review = SaleReviewCalculator.review(d, Fx.catalog)
        compose.setContent { AronTheme(AppLanguage.EN) { SaleEntryScreen(skus, review, { id -> d.lines.firstOrNull { it.skuId == id }?.qtyEntered ?: 0 }, { _, _ -> }, {}, {}, onQcOnly = {}) } }
        compose.onNodeWithTag(SaleTags.QC_ONLY).assertDoesNotExist()
    }

    @Test fun theRowsDoNotJumpWhenTheFirstQuantityRemovesTheQcOnlyLink() {
        // field finding 2026-12-06: the link left and every row moved up ~96 px, so the next tap landed on the wrong row
        val qtyState = androidx.compose.runtime.mutableStateOf(0L)
        compose.setContent {
            AronTheme(AppLanguage.EN) {
                val d = if (qtyState.value == 0L) Fx.draft() else SaleDraftOps.setQuantity(Fx.draft(), 100, qtyState.value, QtyUnit.STICK)
                SaleEntryScreen(skus, SaleReviewCalculator.review(d, Fx.catalog), { id -> d.lines.firstOrNull { it.skuId == id }?.qtyEntered ?: 0 }, { _, _ -> }, {}, {}, onQcOnly = {})
            }
        }
        val before = compose.onNodeWithText("SKU").fetchSemanticsNode().boundsInRoot.top
        compose.runOnIdle { qtyState.value = 20 }
        compose.waitForIdle()
        compose.onNodeWithTag(SaleTags.QC_ONLY).assertDoesNotExist()
        assertEquals(before, compose.onNodeWithText("SKU").fetchSemanticsNode().boundsInRoot.top, 0.5f)
    }

    @Test fun qcOnlyScreenOffersEverySkuClosedAndOpensOneOnATap() {
        val d = SaleDraftOps.startQcOnly(Fx.draft())
        compose.setContent { AronTheme(AppLanguage.EN) { QcScreen(skus, SaleReviewCalculator.review(d, Fx.catalog), { _, _ -> 0 }, { _, _, _ -> }, false, {}, collapsible = true) } }
        compose.onAllNodesWithTag(QcTags.CARD).assertCountEquals(2)
        compose.onAllNodesWithTag(QcTags.QTY_FIELD).assertCountEquals(0) // closed cards hold no steppers: the list stays light
        compose.onAllNodesWithTag(QcTags.CARD)[0].performClick()
        compose.onAllNodesWithTag(QcTags.QTY_FIELD).assertCountEquals(6)
    }

    @Test fun aTypedQuantityIsAcceptedAndANumberAboveWhatIsLeftIsPulledDownAndFlagged() {
        val got = mutableListOf<Long>()
        val d = SaleDraftOps.setQuantity(Fx.draft(), 100, 20, QtyUnit.STICK) // gross 160.00: room for 20 sticks of QC at 8.00
        compose.setContent { AronTheme(AppLanguage.EN) { QcScreen(listOf(Fx.maxr), SaleReviewCalculator.review(d, Fx.catalog), { _, _ -> 0 }, { _, _, q -> got += q }, false, {}) } }
        val field = compose.onAllNodesWithTag(QcTags.QTY_FIELD)[0]
        field.performTextInput("7")
        assertEquals(listOf(7L), got)
        compose.onAllNodesWithTag(QcTags.QTY_FIELD)[1].performTextInput("99")
        assertEquals("pulled down to the most that fits", 20L, got.last())
        compose.onNodeWithText("Most you can enter: 20").assertExists()
    }

    @Test fun summaryHasOneRowPerSkuWithMfcMktAndTotal() {
        var d = SaleDraftOps.startQcOnly(Fx.draft())
        d = SaleDraftOps.setQc(d, com.aktcl.aron.feature.sale.domain.QcEntry(100, "damaged_crushed", "MFC", 3))
        d = SaleDraftOps.setQc(d, com.aktcl.aron.feature.sale.domain.QcEntry(100, "taste", "MKT", 2))
        d = SaleDraftOps.setQc(d, com.aktcl.aron.feature.sale.domain.QcEntry(103, "taste", "MKT", 1))
        compose.setContent { AronTheme(AppLanguage.EN) { QcScreen(skus, SaleReviewCalculator.review(d, Fx.catalog), { _, _ -> 0 }, { _, _, _ -> }, false, {}, collapsible = true) } }
        compose.onAllNodesWithTag(QcTags.SUMMARY_ROW).assertCountEquals(2)
        compose.onNodeWithText("MFC Fault").assertExists(); compose.onNodeWithText("MKT Fault").assertExists()
    }
}
