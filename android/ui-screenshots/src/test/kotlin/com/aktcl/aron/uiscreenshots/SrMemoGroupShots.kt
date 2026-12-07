package com.aktcl.aron.uiscreenshots

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.aktcl.aron.core.common.AppLanguage
import com.aktcl.aron.core.ui.AppLocale
import com.aktcl.aron.core.ui.AronTheme
import com.aktcl.aron.core.ui.GlassTier
import com.aktcl.aron.feature.memo.domain.MemoItem
import com.aktcl.aron.feature.memo.domain.MemoMenu
import com.aktcl.aron.feature.memo.domain.StoredMemo
import com.aktcl.aron.feature.memo.ui.MemoDetailView
import com.aktcl.aron.feature.memo.ui.MemoSwitchOption
import com.aktcl.aron.feature.memo.ui.MemoSwitcher
import com.aktcl.aron.feature.memo.ui.VendorMemoSelectScreen
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import com.aktcl.aron.feature.home.R as HomeR

/**
 * SR parity (Apsis 36 to 47): the memo, summary, sales-submit, outlet-menu, tutorial and tasks screens and dialogs in the SR look
 * (`LocalSrManualLook`). Record on Linux only: `-Paron.screenshots.recordTo=src/test/screenshots`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "bn-w360dp-h800dp")
class SrMemoGroupShots {
    @get:Rule val rule = createComposeRule()

    private val recordTo: String? = System.getProperty("aron.screenshots.recordTo")
    private val goldens: String = System.getProperty("aron.screenshots.goldens") ?: "src/test/screenshots"
    private val options = RoborazziOptions(compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.002f))

    /** Renders [content] in the SR look, runs [act] (taps that open a popup or dialog) and captures the root. */
    private fun shot(name: String, language: AppLanguage = AppLanguage.BN, act: ComposeContentTestRule.() -> Unit = {}, content: @Composable () -> Unit) {
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), language)
        rule.setContent {
            CompositionLocalProvider(
                LocalContext provides ctx, LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.0f),
                com.aktcl.aron.core.ui.LocalSrManualLook provides true,
            ) { AronTheme(language, dark = false, sunlight = false, tier = GlassTier.B, reducedMotion = true) { content() } }
        }
        rule.waitForIdle()
        rule.act()
        rule.waitForIdle()
        if (recordTo == null && System.getProperty("roborazzi.test.record") != "true") {
            assertTrue("missing golden $goldens/$name.png", java.io.File("$goldens/$name.png").exists())
        }
        rule.onRoot().captureRoboImage("${recordTo ?: goldens}/$name.png", roborazziOptions = options)
    }

    // ---- Memo (36, 37, 38) ----
    private val names = mapOf(1L to "MaxR-10S", 2L to "MaxR-20S", 3L to "AB-25s", 4L to "Aster", 5L to "SL")
    private val cats = mapOf(1L to "cigarette", 2L to "cigarette", 3L to "bidi", 4L to "lighter", 5L to "match")
    private val memo = StoredMemo(
        "m1", "sr334001-261105-001", 1, "2026-11-05", "2026-11-05T04:00:00.000Z", null,
        listOf(
            MemoItem(1, 10, 8_000, 80_000, 10, "stick"), MemoItem(2, 20, 8_000, 160_000, 20, "stick"), MemoItem(3, 25, 800, 20_000, 25, "stick"),
            MemoItem(4, 1, 12_500, 12_500, 1, "piece"), MemoItem(5, 12, 1_583, 19_000, 12, "piece"),
        ), emptyList(), emptyList(), 291_500, 0, 0, 0, 291_500, 0, 291_500,
    )
    private val shops = listOf(
        MemoSwitchOption("m1", "Tasmin (1618415)", 291_500, 291_500), MemoSwitchOption("m2", "Milon Store (2663519)", 0, 65_000),
        MemoSwitchOption("m3", "Rubel Store (3700911)", 0, 65_000), MemoSwitchOption("m4", "Kuddus Store (3700734)", 0, 85_000),
    )

    @Composable
    private fun MemoFrame(content: @Composable () -> Unit) = ParityFrame(stringResource(HomeR.string.hm_tile_memo), com.aktcl.aron.core.ui.R.drawable.aron_art_sale, printerConnected = true, content = content)

    @Test fun memo_select_bn() = shot("sr3_memo_select_bn") { MemoFrame { VendorMemoSelectScreen(shops, {}) } }

    @Test fun memo_shop_popup_bn() = shot("sr3_memo_shop_popup_bn", act = { onNodeWithText("রিটেইলার নির্বাচন করুন").performClick() }) {
        MemoFrame { VendorMemoSelectScreen(shops, {}) }
    }

    @Config(qualifiers = "bn-w360dp-h1400dp")
    @Test fun memo_detail_bn() = shot("sr3_memo_detail_bn") { MemoFrame { detail(true) } }

    @Config(qualifiers = "bn-w360dp-h1400dp")
    @Test fun memo_paid_dialog_bn() = shot("sr3_memo_paid_bn") { MemoFrame { detail(true, paidDialog = true) } }

    @Test fun memo_edit_reason_bn() = shot("sr3_edit_reason_bn") { MemoFrame { com.aktcl.aron.feature.sale.ui.EditReasonDialog({}, {}) } }

    @Composable
    private fun detail(canMarkPaid: Boolean, paidDialog: Boolean = false) = MemoDetailView(
        MemoMenu.detail(memo), canMarkPaid, 291_500, { names[it] ?: "" }, {}, {}, {}, skuCategory = { cats[it] }, skuUnit = { "" },
        outletName = "Tasmin (1618415)", dashedDueBox = true, dueSideBySide = true, subtotalQuantities = true, letterFilter = true,
        switcher = MemoSwitcher(shops, "m1") {}, buttonsInRow = true, paidDialog = paidDialog, onPaidDialogOk = {}, vendorLayout = true,
    )

    // ---- Summary (39): plain counts, category total rows, no banner ----
    private val summary = com.aktcl.aron.feature.memo.domain.DaySummaryCalculator.compute(
        listOf(
            com.aktcl.aron.feature.memo.domain.SummaryMemo("a", null, listOf(
                com.aktcl.aron.feature.memo.domain.SummaryLine(1, 10, 80_000), com.aktcl.aron.feature.memo.domain.SummaryLine(2, 20, 160_000), com.aktcl.aron.feature.memo.domain.SummaryLine(3, 25, 20_000),
                com.aktcl.aron.feature.memo.domain.SummaryLine(4, 1, 12_500), com.aktcl.aron.feature.memo.domain.SummaryLine(5, 12, 19_000),
            ), emptyList(), 0, 291_500),
        ),
        cats.mapValues { (id, c) -> com.aktcl.aron.feature.memo.domain.SummarySku(id, c) },
        mapOf(1L to 100L, 2L to 100L, 3L to 100L, 4L to 10L, 5L to 50L),
    )
    private val catNames = mapOf("cigarette" to "সিগারেট", "bidi" to "বিড়ি", "lighter" to "লাইটার", "match" to "ম্যাচ")

    @Config(qualifiers = "bn-w360dp-h1000dp")
    @Test fun summary_bn() = shot("sr3_summary_bn") {
        ParityFrame(stringResource(com.aktcl.aron.feature.memo.R.string.summary_title), com.aktcl.aron.core.ui.R.drawable.aron_art_sale, printerConnected = true) {
            com.aktcl.aron.feature.memo.ui.SummaryScreen(
                com.aktcl.aron.feature.memo.domain.DaySummaryCalculator.inCategoryOrder(summary), { names[it] ?: "" }, {}, categoryLabel = { catNames[it] ?: it },
            )
        }
    }

    // ---- Sales submit (40, 41): bare numbers, the due question, the success box ----
    private fun qty(c: String, base: Long) = com.aktcl.aron.feature.dayclose.CategoryQty(c, base, base, "stick")
    private val figures = com.aktcl.aron.feature.dayclose.BusinessTotals(39, listOf(qty("cigarette", 1_500), qty("lighter", 27)), listOf(qty("cigarette", 12_148)), emptyList(), 1_234_500)
    private val recLabels = mapOf("visit" to "আউটলেট", "memo" to "বিক্রয়", "stock_movement" to "স্টক", "qc_line" to "কিউসি", "memo_discount" to "প্রমোশন")

    @Composable
    private fun Submit(dues: Int, progress: com.aktcl.aron.feature.dayclose.SubmitProgress = com.aktcl.aron.feature.dayclose.SubmitProgress.Idle) {
        val counts = listOf(com.aktcl.aron.feature.dayclose.CountRow("memo", 6, 6))
        val gate = com.aktcl.aron.feature.dayclose.SalesSubmitRules.gate(com.aktcl.aron.feature.dayclose.OutboxStates(0, 0, 0, 0, 0), counts, com.aktcl.aron.feature.dayclose.DuesAtSubmit(dues, if (dues > 0) 84_000 else 0), false)
        ParityFrame(stringResource(com.aktcl.aron.feature.dayclose.R.string.submit_title), com.aktcl.aron.core.ui.R.drawable.aron_art_sale) {
            com.aktcl.aron.feature.dayclose.SalesSubmitScreen(
                true, counts, gate, progress, { recLabels[it] ?: it }, {}, {},
                business = figures, serverBusiness = figures, categoryLabel = { catNames[it] ?: it }, vendorDialogs = true, srDuesInDialog = true, checkoutHint = true,
            )
        }
    }

    @Test fun submit_bn() = shot("sr3_submit_bn") { Submit(0) }

    @Test fun submit_due_question_bn() = shot("sr3_submit_due_question_bn", act = { onNodeWithText("বিক্রয় জমা").performScrollTo().performClick() }) { Submit(1) }

    @Test fun submit_success_bn() = shot("sr3_submit_success_bn") { Submit(0, com.aktcl.aron.feature.dayclose.SubmitProgress.Settled) }
}
