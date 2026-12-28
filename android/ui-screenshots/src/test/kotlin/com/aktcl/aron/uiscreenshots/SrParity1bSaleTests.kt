package com.aktcl.aron.uiscreenshots

import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import com.aktcl.aron.core.printing.flow.SaveAndPrint
import com.aktcl.aron.core.printing.ui.SaveAndPrintStepDialog
import com.aktcl.aron.feature.sale.domain.SaleDraftOps
import com.aktcl.aron.feature.sale.ui.CreditDialog
import com.aktcl.aron.feature.sale.ui.CreditTags
import com.aktcl.aron.rules.QtyUnit
import com.aktcl.aron.feature.sale.domain.DrpRule
import com.aktcl.aron.feature.sale.domain.SaleDraft
import com.aktcl.aron.feature.sale.domain.SaleReviewCalculator
import com.aktcl.aron.feature.sale.domain.SaleSku
import com.aktcl.aron.feature.sale.domain.SkuStats
import com.aktcl.aron.feature.sale.ui.QuantityPopup
import com.aktcl.aron.feature.sale.ui.ReviewScreen
import com.aktcl.aron.feature.sale.ui.SaleEntryScreen
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.aktcl.aron.core.common.AppLanguage
import com.aktcl.aron.core.ui.AppLocale
import com.aktcl.aron.core.ui.AronTheme
import com.aktcl.aron.core.ui.GlassTier
import com.aktcl.aron.core.system.permission.GateAction as A
import com.aktcl.aron.core.system.permission.GatedFeature as G
import com.aktcl.aron.core.system.permission.RuntimePermission as P
import com.aktcl.aron.feature.outlet.CallQuestion
import com.aktcl.aron.feature.outlet.OpenVisit
import com.aktcl.aron.feature.outlet.VisitCheckContent
import com.aktcl.aron.feature.outlet.VisitGeoInfo
import com.aktcl.aron.feature.outlet.VisitOutlet
import com.aktcl.aron.feature.outlet.VisitUiState
import com.aktcl.aron.rules.GeoAction
import com.aktcl.aron.rules.GeoVerdict
import com.aktcl.aron.rules.GeoVerdictResult
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Lane P-SR1b goldens: the SR Sale page as SrApp draws it (manual 19, 30, 31, 32): the inline start-call question
 * (relaunch path and with the fix), outside range (ফোর্স সেল and রিফ্রেশ), the force reason. Bangla light, 360 x 800 dp.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "bn-w360dp-h800dp")
class SrParity1bSaleTests {
    @get:Rule val rule = createComposeRule()
    private val goldens: String = System.getProperty("aron.screenshots.goldens") ?: "src/test/screenshots"
    /** The CI bootstrap record folder (uploaded with the test reports), like the other screenshot classes. */
    private val recordTo: String? = System.getProperty("aron.screenshots.recordTo")
    private val options = RoborazziOptions(compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.002f))

    private val outlet = VisitOutlet(1, 1, "Ruku Store", "2681268", 23.7925, 90.4078, "master", 100, 50)
    private val label = "Ruku Store (2681268-01778553683-Agora Goli, Gulshan-2)"
    private val open = VisitUiState.Open(OpenVisit("v1", 1, 1, "in_range", "sale_allowed", true, false, null, "2026-10-05T04:31:07Z"))
    private val q = CallQuestion(label, {}, {}, {})

    private fun shot(name: String, fontScale: Float = 1.0f, sunlight: Boolean = false, sr: Boolean = true, clicks: List<String> = emptyList(), customActions: List<String> = emptyList(), expectText: String? = null, typeInto: Pair<String, String>? = null, frozenClock: Boolean = false, icon: Int? = com.aktcl.aron.core.ui.R.drawable.aron_art_sale, title: Int = com.aktcl.aron.feature.home.R.string.hm_tile_sale, titleText: String? = null, content: @Composable () -> Unit) {
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), AppLanguage.BN)
        // a dialog focuses its text field, whose cursor blinks for ever: the clock is stepped by hand for those frames
        if (frozenClock) rule.mainClock.autoAdvance = false
        rule.setContent {
            CompositionLocalProvider(LocalContext provides ctx, LocalDensity provides Density(LocalDensity.current.density, fontScale = fontScale), com.aktcl.aron.core.ui.LocalSrManualLook provides sr) {
                AronTheme(AppLanguage.BN, dark = false, sunlight = sunlight, tier = GlassTier.B, reducedMotion = true) {
                    ParityFrame(titleText ?: stringResource(title), icon, printerConnected = false) { content() }
                }
            }
        }
        if (frozenClock) rule.mainClock.advanceTimeBy(300) else rule.waitForIdle()
        typeInto?.let { (tag, text) -> rule.onNodeWithTag(tag).performTextInput(text); if (frozenClock) rule.mainClock.advanceTimeBy(300) else rule.waitForIdle() }
        clicks.forEach { if (it.startsWith("#") && it.contains("@")) rule.onAllNodesWithTag(it.drop(1).substringBefore("@"))[it.substringAfter("@").toInt()].performClick() else if (it.startsWith("#")) rule.onNodeWithTag(it.drop(1)).performClick() else rule.onNodeWithText(it).performClick(); rule.waitForIdle() }
        // a custom accessibility action by node tag (the swipe's twin: a card with no visible button), then the page is settled
        customActions.forEach { tag ->
            val actions = rule.onNodeWithTag(tag).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.CustomActions]
            rule.runOnIdle { actions.first().action() }
            rule.waitForIdle()
        }
        // an interaction that silently became a no-op would capture the page it started from: the expected result must be on screen first (lead review B3)
        expectText?.let { rule.onNodeWithText(it).assertExists() }
        if (recordTo == null && System.getProperty("roborazzi.test.record") != "true") assertTrue("missing golden $goldens/$name.png", java.io.File("$goldens/$name.png").exists())
        rule.onRoot().captureRoboImage("${recordTo ?: goldens}/$name.png", roborazziOptions = options)
    }

    private val geoIn = VisitGeoInfo("Ruku Store", 23.7925, 90.4078, 100, 23.79255, 90.40785, 12.0, GeoVerdict.IN_RANGE)

    @Test fun callQuestionRelaunch() = shot("srp1b_call_question_relaunch") {
        VisitCheckContent(open, onRefresh = {}, onForceSale = {}, onRetry = {}, onMap = null, onStartCall = {}, onNoSale = {}, onBack = {}, callQuestion = q)
    }

    @Test fun outOfRange() = shot("srp1b_out_of_range") {
        VisitCheckContent(
            VisitUiState.NeedsDecision(outlet, GeoVerdictResult(GeoVerdict.OUT_OF_RANGE, GeoAction.REFRESH_OFFERED, 180.0), 1, true, 3, true, false, phoneLat = 23.7912, phoneLng = 90.4009),
            onRefresh = {}, onForceSale = {}, onRetry = {}, onMap = {}, geoPanel = true,
        )
    }

    @Test fun outOfRangeSunlight() = shot("srp1b_out_of_range_sunlight", sunlight = true) {
        VisitCheckContent(
            VisitUiState.NeedsDecision(outlet, GeoVerdictResult(GeoVerdict.OUT_OF_RANGE, GeoAction.REFRESH_OFFERED, 180.0), 1, true, 3, true, false, phoneLat = 23.7912, phoneLng = 90.4009),
            onRefresh = {}, onForceSale = {}, onRetry = {}, onMap = {}, geoPanel = true,
        )
    }

    @Test fun forceReason() = shot("srp1b_force_reason") {
        com.aktcl.aron.feature.outlet.ForceSaleContent(null, com.aktcl.aron.feature.outlet.GeoPhotoState(), emptySet(), false, {}, {}, {}, manual = true)
    }

    @Test fun forceReasonChosenMissingPhoto() = shot("srp1b_force_reason_missing_photo") {
        com.aktcl.aron.feature.outlet.ForceSaleContent(
            com.aktcl.aron.feature.outlet.ForceReason.INTERNET_PROBLEM, com.aktcl.aron.feature.outlet.GeoPhotoState(),
            setOf(com.aktcl.aron.feature.outlet.ForceSaleMissing.PHOTO), false, {}, {}, {}, manual = true,
        )
    }

    @Test fun callQuestionFont20() = shot("srp1b_call_question_font20", fontScale = 2.0f) {
        VisitCheckContent(open, onRefresh = {}, onForceSale = {}, onRetry = {}, onMap = null, onStartCall = {}, onNoSale = {}, onBack = {}, callQuestion = q)
    }

    // ---- zero sale (manual 32): the question, the four reasons, the Review with a zero total ----
    private val maxr = SaleSku(100, "MAXR10", "cigarette", "MaxR 10S", "ম্যাক্সআর ১০এস", "stick", 10, 8_000, 1, "2026-09-01", stockBase = 400, drp = DrpRule(10))
    private val aster = SaleSku(103, "ASTER", "lighter", "Aster", null, "piece", 25, 12_500, 1, "2026-09-01", stockBase = 25)
    private val skus = listOf(maxr, aster)
    private val emptyDraft = SaleDraft("v1", 50001, 10231, "2026-10-05", memoUuid = "m1")
    private val emptyReview = SaleReviewCalculator.review(emptyDraft, skus.associateBy { it.skuId })
    private val zeroReview = SaleReviewCalculator.review(com.aktcl.aron.feature.sale.domain.SaleDraftOps.confirmZeroSale(emptyDraft, "outlet_closed_during_visit"), skus.associateBy { it.skuId })
    private val retailer = "Ruku Store (2681268-01778553683-Agora Goli, Gulshan-2)"
    private val saleTitle = com.aktcl.aron.feature.sale.R.string.sale_title

    @Composable private fun EmptyEntry() = SaleEntryScreen(
        skus, emptyReview, { 0 }, { _, _ -> }, {}, {}, retailerLabel = retailer, onZeroSaleReason = null, quantityPopup = true, // the SR no longer asks a reason (optional on the wire)
    )

    /** The list itself, nothing over it: every SKU row carries its minus, the quantity and its plus (D-PORTAL-PARITY-23). */
    @Composable private fun EnteredList() = SaleEntryScreen(
        skus, emptyReview, { if (it == 100L) 20 else 0 }, { _, _ -> }, {}, {}, retailerLabel = retailer, onZeroSaleReason = null, quantityPopup = true, srListHeader = {},
    )
    @Test fun saleList() = shot("srp1b_sale_list", title = saleTitle) { EnteredList() }
    @Test fun saleListFont20() = shot("srp1b_sale_list_font20", fontScale = 2.0f, title = saleTitle) { EnteredList() }

    @Test fun zeroSaleQuestion() = shot("srp1b_zero_question", clicks = listOf("এগিয়ে যান"), title = saleTitle) { EmptyEntry() }
    @Test fun zeroSaleReview() = shot("srp1b_zero_review", title = com.aktcl.aron.feature.sale.R.string.review_title) {
        ReviewScreen(zeroReview, {}, outletLine = "Ruku Store (2681268)\nরুট: Apsis RouteDaily\nক্লাস্টার: Apsis Cluster", onCreditToggle = {}, onQc = {})
    }

    // ---- the quantity pop-up (manual 22): the SKU, the stepper, the quick buttons, আগের দিন / ADS / SDLW, সংরক্ষণ ----
    private val statsFull = SkuStats("pack", previousDay = 20, adsHundredths = 333, sdlw = 20)
    private val statsNoAds = SkuStats("pack", previousDay = 20, adsHundredths = null, sdlw = 20)

    @Composable private fun Popup(sku: SaleSku, qty: Long, stats: SkuStats?) {
        EmptyEntry()
        QuantityPopup(sku, qty, stats, onSave = {}, onClose = {})
    }

    @Test fun qtyPopupCigarette() = shot("srp1b_qty_cigarette", title = saleTitle) { Popup(maxr, 20, statsFull) }
    @Test fun qtyPopupCigaretteAsProduced() = shot("srp1b_qty_cigarette_ads_na", title = saleTitle) { Popup(maxr, 20, statsNoAds) }
    @Test fun qtyPopupLighterNoStats() = shot("srp1b_qty_lighter_na", title = saleTitle) { Popup(aster, 25, null) }
    @Test fun qtyPopupSunlight() = shot("srp1b_qty_cigarette_sunlight", sunlight = true, title = saleTitle) { Popup(maxr, 20, statsFull) }
    @Test fun qtyPopupFont20() = shot("srp1b_qty_cigarette_font20", fontScale = 2.0f, title = saleTitle) { Popup(maxr, 20, statsFull) }

    // ---- Review, the partial payment box and the confirm / print / success boxes (manual 24, 27, 28, 29) ----
    private val soldDraft = SaleDraftOps.setQuantity(SaleDraftOps.setQuantity(emptyDraft, 103, 1, QtyUnit.PACK), 100, 4, QtyUnit.PACK)
    private val soldReview = SaleReviewCalculator.review(soldDraft, skus.associateBy { it.skuId })
    private val bakiReview = SaleReviewCalculator.review(SaleDraftOps.setPaid(soldDraft, 10_000), skus.associateBy { it.skuId })
    private val reviewTitle = com.aktcl.aron.feature.sale.R.string.review_title
    private val header = "Ruku Store (2681268)\nরুট: Apsis RouteDaily\nক্লাস্টার: Apsis Cluster"

    @Composable private fun SoldReview(r: com.aktcl.aron.feature.sale.domain.SaleReview = soldReview) =
        ReviewScreen(r, {}, outletLine = header, onCreditToggle = {}, onQc = {})

    @Test fun reviewWithLines() = shot("srp1b_review_lines", title = reviewTitle) { SoldReview() }
    @Test fun reviewBakiTicked() = shot("srp1b_review_baki", title = reviewTitle) { SoldReview(bakiReview) }
    @Test fun reviewFont20() = shot("srp1b_review_lines_font20", fontScale = 2.0f, title = reviewTitle) { SoldReview() }

    @Composable private fun WithCredit(typed: String = "") { SoldReview(); CreditDialog(soldReview, {}, {}, initialText = typed, focusable = false) }
    @Test fun creditDialogEmpty() = shot("srp1b_credit_dialog", title = reviewTitle) { WithCredit() }
    @Test fun creditDialogDue() = shot("srp1b_credit_dialog_due", title = reviewTitle) { WithCredit("100") }
    @Test fun creditDialogTooMuch() = shot("srp1b_credit_dialog_error", title = reviewTitle) { WithCredit("9999") }
    @Test fun creditDialogSunlight() = shot("srp1b_credit_dialog_sunlight", sunlight = true, title = reviewTitle) { WithCredit("100") }

    @Composable private fun Step(st: SaveAndPrint.Step) { SoldReview(); SaveAndPrintStepDialog(st, true, null, {}, {}, {}, {}, {}, {}, {}) }
    @Test fun askSave() = shot("srp1b_dialog_ask_save", title = reviewTitle) { Step(SaveAndPrint.Step.AskSave) }
    @Test fun askPrint() = shot("srp1b_dialog_ask_print", title = reviewTitle) { Step(SaveAndPrint.Step.AskPrint) }
    @Test fun saved() = shot("srp1b_dialog_saved", title = reviewTitle) { Step(SaveAndPrint.Step.Done(true)) }
    @Test fun askReadable() = shot("srp1b_dialog_ask_readable", title = reviewTitle) { Step(SaveAndPrint.Step.AskReadable) }
    @Test fun limit() = shot("srp1b_dialog_limit", title = reviewTitle) { Step(SaveAndPrint.Step.LimitReached) }

    // ---- the permission screens (manual 03, 05: the system asks; the app's own screen follows a denial) ----
    private fun gate(f: com.aktcl.aron.core.system.permission.GatedFeature, p: com.aktcl.aron.core.system.permission.RuntimePermission, a: com.aktcl.aron.core.system.permission.GateAction) =
        com.aktcl.aron.core.system.permission.GateDecision.Blocked(f, p, a)
    @Composable private fun Gate(d: com.aktcl.aron.core.system.permission.GateDecision.Blocked, coarse: Boolean = false) =
        CompositionLocalProvider(com.aktcl.aron.core.system.permission.LocalManualPermissionLook provides true) {
            com.aktcl.aron.core.system.permission.PermissionBlockedContent(d, {}, {}, coarseOnly = coarse)
        }

    @Test fun permLocationAsk() = shot("srp1b_perm_location_ask") { Gate(gate(G.SALE, P.LOCATION, A.ASK_AGAIN)) }
    @Test fun permLocationSettings() = shot("srp1b_perm_location_settings") { Gate(gate(G.ATTENDANCE, P.LOCATION, A.OPEN_APP_SETTINGS)) }
    @Test fun permLocationOff() = shot("srp1b_perm_location_off") { Gate(gate(G.SALE, P.LOCATION, A.OPEN_LOCATION_SETTINGS)) }
    @Test fun permCameraSettings() = shot("srp1b_perm_camera_settings") { Gate(gate(G.PHOTO, P.CAMERA, A.OPEN_APP_SETTINGS)) }
    @Test fun permBluetoothAsk() = shot("srp1b_perm_bluetooth_ask") { Gate(gate(G.PRINT, P.BLUETOOTH, A.ASK_AGAIN)) }
    @Test fun permLocationSettingsFont20() = shot("srp1b_perm_location_settings_font20", fontScale = 2.0f) { Gate(gate(G.ATTENDANCE, P.LOCATION, A.OPEN_APP_SETTINGS)) }

    // ---- Tasks (manual 47) as SrApp draws them (manual = true) and the printer-connected bar (manual 17) ----
    private val taskLabels = mapOf("poor_brand_visibility" to com.aktcl.aron.feature.tasks.TaskTypeLabel("Poor Brand Visibility", "Poor Brand Visibility"))
    private val taskList = com.aktcl.aron.feature.tasks.TaskListState(
        listOf(
            com.aktcl.aron.feature.tasks.TaskItem("t1", "poor_brand_visibility", "Ruku Store", "রুকু স্টোরে দ্রুত প্রোডাক্ট দেও", 5, "Ruku Store", "2026-11-11", "ongoing", null),
            com.aktcl.aron.feature.tasks.TaskItem("t2", "oos", "Babu Store", "Babu Store দোকানে Avon এ OOS আছে", 6, "Babu Store", "2025-11-30", "ongoing", null),
            com.aktcl.aron.feature.tasks.TaskItem("t3", "oos", "Banani Store", "POSM check", 7, "Banani Store", "2026-10-02", "completed", "2026-10-02T05:00:00.000Z"),
        ),
        2, "2026-11-18T04:42:00.000Z",
    )
    private fun stockSku(id: Long, cat: String, name: String, unit: String, perPack: Int) =
        com.aktcl.aron.core.database.entity.SkuEntity(id, name.replace(' ', '-'), id, cat, name, name, null, unit, perPack, if (perPack > 1) "pack" else "base", null, "1.000", id.toInt(), "active", 1)
    private val tasksTitle = com.aktcl.aron.feature.home.R.string.hm_tile_tasks
    @Composable private fun Tasks(st: com.aktcl.aron.feature.tasks.TaskListState = taskList) =
        com.aktcl.aron.feature.tasks.TaskContent(st, {}, onMyRequests = {}, typeLabels = taskLabels, nowMs = java.time.Instant.parse("2026-11-18T05:00:00Z").toEpochMilli(), manual = true)

    @Test fun tasksManual() = shot("srp1b_tasks", titleText = "টাস্ক", icon = null) { Tasks() }
    @Test fun tasksManualSunlight() = shot("srp1b_tasks_sunlight", sunlight = true, titleText = "টাস্ক", icon = null) { Tasks() }
    @Test fun tasksManualFont20() = shot("srp1b_tasks_font20", fontScale = 2.0f, titleText = "টাস্ক", icon = null) { Tasks() }
    @Test fun tasksManualEmpty() = shot("srp1b_tasks_empty", titleText = "টাস্ক", icon = null) { Tasks(com.aktcl.aron.feature.tasks.TaskListState(showEmptyState = true, syncedAt = "2026-11-18T04:42:00.000Z")) }
    @Test fun tasksManualAsk() = shot("srp1b_tasks_resolve_ask", titleText = "টাস্ক", icon = null, customActions = listOf(com.aktcl.aron.feature.tasks.TaskTags.resolve("t1")), expectText = "টাস্কটি সমাধান করবেন?") { Tasks() }

    @Test fun printerConnectedBar() = shot("srp1b_stock_printer_connected", title = com.aktcl.aron.feature.home.R.string.hm_tile_stock, icon = com.aktcl.aron.core.ui.R.drawable.aron_art_stock) {
        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize()) {
        com.aktcl.aron.feature.stock.StockContent(
            listOf(com.aktcl.aron.feature.stock.StockRow(stockSku(1, "cigarette", "MaxR 10S", "stick", 10), 400, 20, stockBase = 380), com.aktcl.aron.feature.stock.StockRow(stockSku(3, "lighter", "Aster", "piece", 1), 400, 0, stockBase = 25)),
            listOf(com.aktcl.aron.feature.stock.CategoryTotal("cigarette", 600), com.aktcl.aron.feature.stock.CategoryTotal("lighter", 400)),
            null, slipNotPrinted = false, onIssue = { _, _ -> }, onSave = {}, onPrint = {}, srParity = true,
        )
        com.aktcl.aron.core.printing.ui.PrinterConnectedBar(androidx.compose.ui.Modifier.align(androidx.compose.ui.Alignment.Center))
        }
    }

    // ---- fix round: font 2.0 partial payment with the buttons visible, no-location out-of-range page, failed print box ----
    @Test fun creditDialogFont20() = shot("srp1b_credit_dialog_font20", fontScale = 2.0f, title = reviewTitle) { WithCredit("100") }
    @Test fun printFailedBox() = shot("srp1b_dialog_print_failed", title = reviewTitle) { Step(SaveAndPrint.Step.PrintFailed(com.aktcl.aron.core.printing.bt.PrintFailure.UNREACHABLE)) }

    // the AMO control call's out-of-range step (geoPanel = true, no SR look): recorded here and proved equal to the integration branch's drawing (D-PAR-SR1-19)
    @Test fun amoOutOfRangeGeoPanel() = shot("srp1b_amo_out_of_range_geopanel", sr = false) {
        VisitCheckContent(
            VisitUiState.NeedsDecision(outlet, GeoVerdictResult(GeoVerdict.OUT_OF_RANGE, GeoAction.REFRESH_OFFERED, 180.0), 1, true, 3, true, false, phoneLat = 23.7912, phoneLng = 90.4009),
            onRefresh = {}, onForceSale = {}, onRetry = {}, onMap = {}, geoPanel = true, texts = com.aktcl.aron.feature.outlet.VisitCheckTexts(forceLabel = "Manual Override"),
        )
    }

    // ---- QC in two steps (manual 25, 26), recorded with the flags SaleRoute passes for the SR (twoStep = true) ----
    private val qcSkus = listOf(maxr, aster)
    private fun qcDraft(vararg e: com.aktcl.aron.feature.sale.domain.QcEntry): SaleDraft {
        var d = com.aktcl.aron.feature.sale.domain.SaleDraftOps.setQuantity(com.aktcl.aron.feature.sale.domain.SaleDraftOps.setQuantity(emptyDraft, 100, 20, com.aktcl.aron.rules.QtyUnit.STICK), 103, 10, com.aktcl.aron.rules.QtyUnit.PIECE)
        e.forEach { d = com.aktcl.aron.feature.sale.domain.SaleDraftOps.setQc(d, it) }
        return d
    }
    private val qcWith = qcDraft(
        com.aktcl.aron.feature.sale.domain.QcEntry(100, "damaged_crushed", "MFC", 5), com.aktcl.aron.feature.sale.domain.QcEntry(100, "expired_stock", "MKT", 5),
    )
    @Composable private fun QcStep(d: SaleDraft = qcWith, skus: List<SaleSku> = qcSkus, locked: Boolean = false, cap: Long? = 594_500) = com.aktcl.aron.feature.sale.ui.QcScreen(
        skus, SaleReviewCalculator.review(d, (skus + qcSkus).associateBy { it.skuId }),
        { id, code -> d.qc.firstOrNull { it.skuId == id && it.faultTypeCode == code }?.defectQty ?: 0L }, { _, _, _ -> }, locked, {}, onCancel = {}, capMtkOf = { cap }, twoStep = true,
    )
    private val qcTitle = "QC"
    @Test fun qcStepOne() = shot("srp1b_qc_step1", titleText = qcTitle) { QcStep() }
    @Test fun qcStepOneEmptyList() = shot("srp1b_qc_step1_empty", titleText = qcTitle) { QcStep(qcDraft(), emptyList()) }
    @Test fun qcStepOneNoEntries() = shot("srp1b_qc_step1_no_entries", titleText = qcTitle) { QcStep(qcDraft()) }
    @Test fun qcStepOneSunlight() = shot("srp1b_qc_step1_sunlight", sunlight = true, titleText = qcTitle) { QcStep() }
    @Test fun qcStepOneFont20() = shot("srp1b_qc_step1_font20", fontScale = 2.0f, titleText = qcTitle) { QcStep() }
    @Test fun qcStepTwo() = shot("srp1b_qc_step2", titleText = qcTitle, clicks = listOf("#" + com.aktcl.aron.feature.sale.ui.QcTags.CARD + "@0")) { QcStep() }
    @Test fun qcStepTwoSunlight() = shot("srp1b_qc_step2_sunlight", sunlight = true, titleText = qcTitle, clicks = listOf("#" + com.aktcl.aron.feature.sale.ui.QcTags.CARD + "@0")) { QcStep() }
    @Test fun qcStepTwoFont20() = shot("srp1b_qc_step2_font20", fontScale = 2.0f, titleText = qcTitle, clicks = listOf("#" + com.aktcl.aron.feature.sale.ui.QcTags.CARD + "@0")) { QcStep() }
    @Test fun qcStepTwoLocked() = shot("srp1b_qc_step2_locked", titleText = qcTitle, clicks = listOf("#" + com.aktcl.aron.feature.sale.ui.QcTags.CARD + "@0")) { QcStep(locked = true) }

    // ---- BATCH 1 (sr-parity, 2026-12-07): sticks, the force reason with the picker, the review with a discount, QC confirm, slide, offer popup, entry dialog ----
    private fun <T> withSticks(block: () -> T): T {
        val old = com.aktcl.aron.rules.EntryUnits.fieldCountsInBaseUnits
        com.aktcl.aron.rules.EntryUnits.fieldCountsInBaseUnits = true
        try { return block() } finally { com.aktcl.aron.rules.EntryUnits.fieldCountsInBaseUnits = old }
    }
    private val srHeader = com.aktcl.aron.feature.outlet.SrOutletHeader(label, listOf("All", "A", "B", "C", "D", "E", "F", "G"), {}, {}, {})

    @Test fun qtyPopupCigaretteSticks() = withSticks { shot("srp1b_qty_cigarette_sticks", title = saleTitle) { Popup(maxr, 20, statsFull) } }
    @Test fun qtyPopupLighterSticks() = withSticks { shot("srp1b_qty_lighter_pieces", title = saleTitle) { Popup(aster, 25, statsFull) } }
    @Test fun callScreenWithPicker() = shot("srp1b_call_screen_picker") {
        VisitCheckContent(
            VisitUiState.NeedsDecision(outlet, GeoVerdictResult(GeoVerdict.OUT_OF_RANGE, GeoAction.REFRESH_OFFERED, 180.0), 1, true, 3, true, false, phoneLat = 23.7912, phoneLng = 90.4009),
            onRefresh = {}, onForceSale = {}, onRetry = {}, onMap = null, srHeader = srHeader,
        )
    }
    @Test fun forceReasonWithPicker() = shot("srp1b_force_reason_picker") {
        com.aktcl.aron.feature.outlet.ForceSaleContent(null, com.aktcl.aron.feature.outlet.GeoPhotoState(), emptySet(), false, {}, {}, {}, manual = true, srHeader = srHeader)
    }
    private val discountDraft = SaleDraftOps.setSlide(soldDraft, 100, 10)
    private val discountReview = SaleReviewCalculator.review(discountDraft, skus.associateBy { it.skuId })
    @Test fun reviewWithDiscountTable() = shot("srp1b_review_discount", title = reviewTitle) { SoldReview(discountReview) }
    @Test fun qcConfirmDialog() = shot("srp1b_qc_confirm", titleText = qcTitle, icon = null, clicks = listOf("QC জমা দিন")) { QcStep() }
    @Test fun qcEntrySticks() = withSticks { shot("srp1b_qc_entry_sticks", titleText = qcTitle, icon = null, clicks = listOf("#" + com.aktcl.aron.feature.sale.ui.QcTags.CARD + "@0")) { QcStep() } }

    @Composable private fun Slide() = com.aktcl.aron.feature.sale.ui.SlideManualScreen(
        skus, discountReview, { id -> if (id == 100L) 10L else 0L }, { _, _ -> }, {}, listOf("Savar Metro (1618409)", "রুট: Savar BazarDaily", "ক্লাস্টার: Madrasa Road"),
    )
    @Test fun slideWithRibbon() = shot("srp1b_slide_ribbon", titleText = "স্লাইড", icon = null) { Slide() }
    @Test fun slideOfferPopup() = shot("srp1b_slide_offer_popup", titleText = "স্লাইড", icon = null, clicks = listOf("#" + com.aktcl.aron.feature.sale.ui.SlideTags.RIBBON + "@0")) { Slide() }
    @Test fun slideEntryDialog() = shot("srp1b_slide_entry_dialog", titleText = "স্লাইড", icon = null, clicks = listOf("#" + com.aktcl.aron.feature.sale.ui.SlideTags.COUNT + "@0")) { Slide() }
    @Test fun stockInSticks() = withSticks { shot("srp1b_stock_sticks", title = com.aktcl.aron.feature.home.R.string.hm_tile_stock, icon = com.aktcl.aron.core.ui.R.drawable.aron_art_stock) {
        com.aktcl.aron.feature.stock.StockContent(
            listOf(com.aktcl.aron.feature.stock.StockRow(stockSku(1, "cigarette", "MaxR 10S", "stick", 10), 400, 20, stockBase = 380), com.aktcl.aron.feature.stock.StockRow(stockSku(3, "lighter", "Aster", "piece", 1), 400, 0, stockBase = 25)),
            listOf(com.aktcl.aron.feature.stock.CategoryTotal("cigarette", 600), com.aktcl.aron.feature.stock.CategoryTotal("lighter", 400)),
            null, slipNotPrinted = false, onIssue = { _, _ -> }, onSave = {}, onPrint = {}, srParity = true,
        )
    } }
}
