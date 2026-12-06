package com.aktcl.aron.feature.home

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aktcl.aron.core.common.AppLanguage
import com.aktcl.aron.core.ui.AppLocale
import com.aktcl.aron.core.ui.AronTheme
import com.aktcl.aron.core.ui.SyncChipState
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** F-SR-008, 009, 063, 064 on the screen, on the 360 x 800 design frame of screens-sr (under 700 dp the compact variant hides the device line). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], qualifiers = "w360dp-h800dp")
class HomeScreenTest {
    @get:Rule val compose = createComposeRule()

    private val header = HomeModel.header("SR", "Testing Banani", "sr334001", "Apsis RouteDaily", "daily", "2026-10-05")

    private fun show(
        language: AppLanguage, tasks: Int = 0, freshness: BundleFreshness = BundleFreshness.Fresh, health: DeviceHealth? = null, onTile: (HomeTile) -> Unit = {},
        hero: HomeHero? = null, kpis: HomeKpis? = null, money: HomeMoneyLines? = null, dock: HomeDock? = null, sync: SyncChipState? = null, offline: Boolean = false,
        enabled: Set<String> = emptySet(),
    ) {
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), language)
        compose.setContent {
            CompositionLocalProvider(LocalContext provides ctx) {
                AronTheme(language) {
                    HomeContent(header, HomeTiles.resolve(enabled, tasks), freshness, offline, health, onTile, hero = hero, kpis = kpis, money = money, dock = dock, sync = sync, onSettings = {})
                }
            }
        }
        compose.waitForIdle()
    }

    private val hero = HomeHero("4,391.00 ৳", 6, 60, "08:52", HomeDayState.IN_FIELD)
    private val kpis = HomeKpis("10%", 54, 0, listOf(HomeStockLine("Lighter", 400, 25, "pieces"), HomeStockLine("Match", 0, 0, "dozen")), 400, 25)
    private val money = HomeMoneyLines(listOf(HomeMoneyLine("Lighter", "4,687.50 ৳")), "4,828.50 ৳", null, "−437.50 ৳", "4,391.00 ৳")

    @Test fun noDockButtonIsDrawnTheTilesAreTheEntry() {
        // the reference Home has no bottom button: the Sale tile is the entry, whatever the day state says
        var got: HomeTile? = null
        show(AppLanguage.EN, onTile = { got = it }, dock = HomeDock.START_SELLING)
        compose.onNodeWithTag(HomeScreenTags.DOCK).assertDoesNotExist()
        compose.onNodeWithTag(HomeScreenTags.tile(HomeTile.SALE)).performClick()
        assertEquals(HomeTile.SALE, got)
    }

    @Test fun heroKpiAndMoneyPanelsShowTheirFigures() {
        show(AppLanguage.EN, hero = hero, kpis = kpis, money = money, dock = HomeDock.START_SELLING, sync = SyncChipState.Waiting(3))
        compose.onNodeWithTag(HomeScreenTags.HERO).assertExists()
        // the Target & Achievement card of the manual: title, STD label, "—" until the targets lane provides the figures (SRM-A-14)
        compose.onNodeWithText("Target & Achievement (SKU List)").assertExists(); compose.onNodeWithText("STD").assertExists(); compose.onNodeWithText("—").assertExists()
        // the six KPI tiles of the reference: visited/planned, strike rate, issue, current stock, non-visit, no sale
        compose.onNodeWithTag(HomeScreenTags.KPI).assertExists()
        compose.onNodeWithText("6/60").assertExists() // the outlets-visited day tile; the card no longer carries it
        listOf("Strike rate", "Issue", "Current stock", "Non-visit", "No sale").forEach { compose.onNodeWithText(it).assertExists() }
        compose.onNodeWithText("10%").assertExists(); compose.onNodeWithText("54").assertExists()
        // issue and current stock are ONE total each, as the vendor shows them (owner 2026-12-06)
        compose.onNodeWithText("400").assertExists(); compose.onNodeWithText("25").assertExists()
        compose.onNodeWithText("400 pieces").assertDoesNotExist()
        // the sales panel and the second panel
        compose.onNodeWithTag(HomeScreenTags.MONEY).assertExists()
        compose.onNodeWithText("Total").assertExists(); compose.onNodeWithText("Discount").assertExists(); compose.onNodeWithText("QC").assertExists()
        compose.onNodeWithText("Total discount").assertExists(); compose.onNodeWithText("DRP discount").assertExists(); compose.onNodeWithText("Total QC").assertExists()
        // the sync chip and the device line are not on Home any more (Settings carries them)
        compose.onNodeWithTag(HomeScreenTags.CHIP).assertDoesNotExist()
    }

    @Test fun stdCardShowsTheAchievementPastOneHundredPercentAndNeverAWrongNumber() {
        assertEquals(1235, HomeStd(12_350, 1_000).percent)
        assertEquals(100, HomeStd(12_350, 1_000).barPercent)
        assertEquals(50, HomeStd(1, 2).percent) // half rounds up
        assertEquals(null, HomeStd(5, null).percent); assertEquals(null, HomeStd(null, 5).percent); assertEquals(null, HomeStd(5, 0).percent)
        compose.setContent { AronTheme(AppLanguage.EN) { HomeContent(header, HomeTiles.resolve(emptySet(), 0), BundleFreshness.Fresh, false, null, {}, hero = hero, std = HomeStd(12_350, 1_000)) } }
        compose.onNodeWithText("1,235%").assertExists()
        compose.onNodeWithText("—").assertDoesNotExist()
    }

    @Test fun fifteenTilesAreOnTheGridAndTheProgrammeTilesAreTappable() {
        var got: HomeTile? = null
        show(AppLanguage.EN, onTile = { got = it }, enabled = setOf("astha", "loyalty_point", "match_program"))
        listOf("Sales", "Task Delegation", "Astha", "Loyalty Point", "Photo Capture", "Match Program").forEach { compose.onNodeWithText(it).assertExists() }
        listOf(HomeTile.ASTHA, HomeTile.LOYALTY_POINT, HomeTile.MATCH_PROGRAM, HomeTile.PHOTO_CAPTURE).forEach {
            compose.onNodeWithTag(HomeScreenTags.tile(it)).performScrollTo().performClick()
            assertEquals(it, got)
        }
    }

    @Test fun programmeTilesAreAbsentWhileTheirFlagsAreOff() {
        show(AppLanguage.EN)
        listOf(HomeTile.ASTHA, HomeTile.LOYALTY_POINT, HomeTile.MATCH_PROGRAM).forEach { compose.onNodeWithTag(HomeScreenTags.tile(it)).assertDoesNotExist() }
        compose.onNodeWithTag(HomeScreenTags.tile(HomeTile.PHOTO_CAPTURE)).assertExists()
    }

    @Test fun aDiscountCanNeverRenderUnderTheQcLabel() {
        // each row of the panel is bound to its own field: a 437.50 discount with no QC reads discount 437.50 and QC 0.00
        val m = HomeMoneyLines(
            emptyList(), "4,828.50 ৳", null, null, "4,391.00 ৳", packetsSold = 0,
            grossBare = "4,828.50", offerDiscountBare = "437.50", qcBare = "0.00", netBare = "4,391.00", totalDiscountBare = "437.50", drpDiscountBare = "0.00", totalQcBare = "0.00",
        )
        show(AppLanguage.EN, hero = hero, kpis = kpis, money = m)
        compose.onNodeWithTag(HomeScreenTags.DISCOUNT).assertTextEquals("- 437.50")
        compose.onNodeWithTag(HomeScreenTags.QC).assertTextEquals("- 0.00")
    }

    @Test fun kpiFiguresNeverClip() {
        // the issue total is the widest KPI figure: one plain number in its own box, on one line (vendor shot 09: 12,148 and 10,621)
        show(AppLanguage.EN, hero = hero, kpis = HomeKpis("10%", 54, 0, emptyList(), 12_148, 10_621))
        listOf("12,148", "10,621").forEach { qty ->
            val results = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(qty).assertExists().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
            assertFalse("$qty overflows its tile", results.single().didOverflowWidth)
            assertEquals(1, results.single().lineCount)
        }
    }

    @Test fun issueAndStockAreOneTotalEachAndNeverPerCategory() {
        // owner 2026-12-06 (vendor wins): six boxes, ONE issue figure and ONE current-stock figure, no category lists, no unit words
        val lines = listOf("Cigarette", "Bidi", "Lighter", "Match").map { HomeStockLine(it, 8, 8, "packets", 3, 3, "sticks") }
        show(AppLanguage.EN, hero = hero, kpis = HomeKpis("10%", 54, 3, lines, 12_148, 10_621))
        compose.onNodeWithText("Issue").assertExists(); compose.onNodeWithText("Current stock").assertExists()
        compose.onNodeWithText("12,148").assertExists(); compose.onNodeWithText("10,621").assertExists()
        listOf("Cigarette", "Bidi", "Lighter", "Match", "8 packets", "+ 3 sticks").forEach { compose.onNodeWithText(it).assertDoesNotExist() }
        listOf("6/60", "10%", "54", "3").forEach { compose.onNodeWithText(it).assertExists() }
    }

    @Test fun theVisitedAndStrikeFiguresStayAtTheTopOfTheirBox() {
        show(AppLanguage.EN, hero = hero, kpis = HomeKpis("10%", 54, 0, emptyList(), 12_148, 10_621))
        val kpiTop = compose.onNodeWithTag(HomeScreenTags.KPI).fetchSemanticsNode().boundsInRoot.top
        val strike = compose.onNodeWithText("10%").fetchSemanticsNode().boundsInRoot
        assertTrue("the strike figure sank ${strike.bottom - kpiTop} px below the strip top", strike.bottom - kpiTop <= 75 * compose.density.density)
    }

    @Test fun completeDayShowsTheSuccessChipAndNoDock() {
        show(AppLanguage.BN, hero = hero.copy(dayState = HomeDayState.COMPLETE), dock = null)
        compose.onNodeWithTag(HomeScreenTags.DAY_DONE).assertExists()
        compose.onNodeWithTag(HomeScreenTags.DOCK).assertDoesNotExist()
    }

    @Test fun tilesRenderInTwoGroupsWithTheTaskBadge() {
        show(AppLanguage.EN, tasks = 2, dock = HomeDock.START_SELLING)
        compose.onNodeWithText("Today's work").assertDoesNotExist() // the reference has one grid, no group labels
        compose.onNodeWithTag(HomeScreenTags.tile(HomeTile.TASKS)).assertExists()
        compose.onNodeWithContentDescription("2 open items", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag(HomeScreenTags.SETTINGS).assertExists()
        HomeTile.entries.filter { it.alwaysShown }.forEach { compose.onNodeWithTag(HomeScreenTags.tile(it)).assertExists() }
    }

    @Test fun offlineShowsTheOfflineBanner() {
        show(AppLanguage.EN, offline = true)
        compose.onNodeWithText("You are offline. Your work is saved on this phone.").assertExists()
    }

    @Test fun headerAndTilesInBangla() {
        show(AppLanguage.BN)
        compose.onNodeWithText("SR - Testing Banani (sr334001)").assertExists()
        // the two caption lines of screens-sr s2: the route name over "<ISO date> · <route kind>"
        compose.onNodeWithText("Apsis RouteDaily, 2026-10-05").assertExists() // the reference subtitle: route, comma, Latin date (sr/home.md)
        compose.onNodeWithText("অ্যাটেনডেন্স").assertExists(); compose.onNodeWithText("টাস্ক ডেলিগেশন").assertExists()
        compose.onNodeWithText("Photo Capture").assertExists() // the one English tile label of the reference
    }

    @Test fun tileClickReportsTheTile() {
        var got: HomeTile? = null
        show(AppLanguage.EN, onTile = { got = it })
        compose.onNodeWithTag(HomeScreenTags.tile(HomeTile.ATTENDANCE)).performClick()
        assertEquals(HomeTile.ATTENDANCE, got)
    }

    @Test fun expiredBundleDisablesSellingTilesButNotAttendance() {
        show(AppLanguage.EN, freshness = BundleFreshness.Expired(3))
        compose.onNodeWithTag(HomeScreenTags.tile(HomeTile.SALE)).assertIsNotEnabled()
        compose.onNodeWithTag(HomeScreenTags.tile(HomeTile.ATTENDANCE)).assertIsEnabled()
        compose.onNodeWithTag(HomeScreenTags.BANNER).assertExists()
    }

    // D-OWNER-PREREQ-01 rule 1: the operational tiles carry a lock while the day has no open check-in, and still open (they lead to check-in)
    @Test fun lockedTilesShowALockAndStillOpenSoTheyLeadToCheckIn() {
        var got: HomeTile? = null
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), AppLanguage.EN)
        compose.setContent {
            CompositionLocalProvider(LocalContext provides ctx) {
                AronTheme(AppLanguage.EN) {
                    HomeContent(header, HomeTiles.resolve(emptySet(), 0, locked = HomeTiles.OPERATIONAL), BundleFreshness.Fresh, false, null, { got = it }, onSettings = {})
                }
            }
        }
        compose.waitForIdle()
        compose.onAllNodesWithTag(HomeScreenTags.LOCK).assertCountEquals(HomeTiles.OPERATIONAL.size)
        compose.onNodeWithTag(HomeScreenTags.tile(HomeTile.STOCK)).assertIsEnabled().performClick()
        assertEquals(HomeTile.STOCK, got)
        // reading tiles and Sales Submit are never locked
        assertEquals(emptySet<HomeTile>(), HomeTiles.OPERATIONAL.intersect(setOf(HomeTile.MEMO, HomeTile.SUMMARY, HomeTile.SALES_SUBMIT, HomeTile.SALES_JOURNEY, HomeTile.KPI, HomeTile.TUTORIAL, HomeTile.ATTENDANCE)))
    }

    @Test fun anOpenDayShowsNoLock() {
        show(AppLanguage.EN)
        compose.onAllNodesWithTag(HomeScreenTags.LOCK).assertCountEquals(0)
    }

    @Test fun staleBundleStillSellsWithABanner() {
        show(AppLanguage.EN, freshness = BundleFreshness.Stale(1))
        compose.onNodeWithTag(HomeScreenTags.tile(HomeTile.SALE)).assertIsEnabled(); compose.onNodeWithTag(HomeScreenTags.BANNER).assertExists()
    }

}

/** F-SR-005, F-SR-007: Settings language and Logout with confirmation. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], qualifiers = "w360dp-h800dp")
class SettingsScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun switchRowsAnnounceTheirState() {
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), AppLanguage.EN)
        val on = androidx.compose.runtime.mutableStateOf(true)
        compose.setContent {
            CompositionLocalProvider(LocalContext provides ctx) { AronTheme(AppLanguage.EN) { SettingsContent("1", {}, {}, sunlight = on.value, onSunlight = { on.value = it }) } }
        }
        compose.onNodeWithTag(SettingsTags.SUNLIGHT).assertIsOn().performClick()
        compose.onNodeWithTag(SettingsTags.SUNLIGHT).assertIsOff()
    }

    @Test fun logoutAsksForConfirmationThenLogsOut() {
        var out = 0
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), AppLanguage.EN)
        compose.setContent { CompositionLocalProvider(LocalContext provides ctx) { AronTheme(AppLanguage.EN) { SettingsContent("0.1.0 (12)", {}, { out++ }) } } }
        compose.onNodeWithTag(SettingsTags.LOGOUT).performClick()
        assertEquals(0, out)
        compose.onNodeWithText("Your saved work stays on this phone and will still upload.").assertExists()
        compose.onAllNodesWithText("Log out").onLast().performClick()
        assertEquals(1, out)
    }

    @Test fun vendorLayoutDrawsOnlyTheTilesAndTheBareLogoutQuestion() {
        var out = 0
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), AppLanguage.EN)
        compose.setContent {
            CompositionLocalProvider(LocalContext provides ctx) {
                AronTheme(AppLanguage.EN) {
                    SettingsContent("0.1.0 (12)", {}, { out++ }, onUpdate = {}, photosWifiOnly = true, onPrinter = {}, sunlight = false, onSupport = {}, vendorLayout = true)
                }
            }
        }
        // owner 2026-12-06: nothing under the tiles (no version, switches, printer row, status) and no extra log-out sentence
        listOf(SettingsTags.VERSION, SettingsTags.UPDATE, SettingsTags.PHOTOS_WIFI, SettingsTags.PRINTER, SettingsTags.SUNLIGHT).forEach { compose.onNodeWithTag(it).assertDoesNotExist() }
        compose.onNodeWithTag(SettingsTags.LANGUAGE).assertExists(); compose.onNodeWithTag(SettingsTags.SUPPORT).assertExists()
        compose.onNodeWithTag(SettingsTags.LOGOUT).performClick()
        compose.onNodeWithText("Your saved work stays on this phone and will still upload.").assertDoesNotExist()
        assertEquals(0, out)
        compose.onAllNodesWithText("Log out").onLast().performClick()
        assertEquals(1, out)
    }

    @Test fun vendorLayoutConfigurationBoxClosesTheAppOnOk() {
        var closed = 0
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), AppLanguage.EN)
        compose.setContent { CompositionLocalProvider(LocalContext provides ctx) { AronTheme(AppLanguage.EN) { SettingsContent("1", {}, {}, onUpdateConfig = { ConfigUpdate.UPDATED }, vendorLayout = true, onConfigClose = { closed++ }) } } }
        compose.onNodeWithTag(SettingsTags.UPDATE_CONFIG).performClick()
        compose.onNodeWithText("After clicking on OK, your app will be closed. Please reopen your app and continue your daily operation.").assertExists()
        compose.onNodeWithText("OK").performClick()
        assertEquals(1, closed)
    }

    @Test fun banglaShowsTheVersionWithBengaliDigits() {
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), AppLanguage.BN)
        compose.setContent { CompositionLocalProvider(LocalContext provides ctx) { AronTheme(AppLanguage.BN) { SettingsContent("0.1.0 (12)", {}, {}) } } }
        compose.onNodeWithText("সংস্করণ ০.১.০ (১২)").assertExists()
    }

    @Test fun optionalRowsAppearOnlyWhenTheirParameterIsSet() {
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), AppLanguage.EN)
        var update = 0; var support = 0; var wifi: Boolean? = null
        val withRows = androidx.compose.runtime.mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalContext provides ctx) {
                AronTheme(AppLanguage.EN) {
                    if (withRows.value) SettingsContent("1", {}, {}, onUpdate = { update++ }, updateAvailable = true, photosWifiOnly = true, onPhotosWifiOnly = { wifi = it }, onSupport = { support++ })
                    else SettingsContent("1", {}, {})
                }
            }
        }
        compose.onNodeWithTag(SettingsTags.UPDATE).assertDoesNotExist()
        compose.onNodeWithTag(SettingsTags.PHOTOS_WIFI).assertDoesNotExist()
        compose.onNodeWithTag(SettingsTags.SUPPORT).assertDoesNotExist()
        compose.runOnIdle { withRows.value = true }
        compose.onNodeWithText("App update (new version ready)").performScrollTo().performClick()
        compose.onNodeWithTag(SettingsTags.SUPPORT).performScrollTo().performClick()
        compose.onNodeWithTag(SettingsTags.PHOTOS_WIFI).assertExists()
        assertEquals(1, update); assertEquals(1, support)
    }

    @Test fun updateConfigurationTilePullsAndConfirmsInPlace() {
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), AppLanguage.EN)
        var pulls = 0
        compose.setContent { CompositionLocalProvider(LocalContext provides ctx) { AronTheme(AppLanguage.EN) { SettingsContent("1", {}, {}, onUpdateConfig = { pulls++; ConfigUpdate.UPDATED }) } } }
        compose.onNodeWithTag(SettingsTags.UPDATE_CONFIG).performClick()
        compose.onNodeWithText("Configuration updated Successfully!").assertExists()
        assertEquals(1, pulls)
        compose.onNodeWithText("OK").performClick()
        compose.onNodeWithText("Configuration updated Successfully!").assertDoesNotExist()
    }

    @Test fun updateConfigurationTellsTheRepWhenItCouldNotPull() {
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), AppLanguage.EN)
        compose.setContent { CompositionLocalProvider(LocalContext provides ctx) { AronTheme(AppLanguage.EN) { SettingsContent("1", {}, {}, onUpdateConfig = { ConfigUpdate.FAILED }) } } }
        compose.onNodeWithTag(SettingsTags.UPDATE_CONFIG).performClick()
        compose.onNodeWithText("Configuration not updated").assertExists()
    }

    @Test fun updateConfigurationSaysWhenThePhoneAlreadyHasTheLatest() {
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), AppLanguage.EN)
        compose.setContent { CompositionLocalProvider(LocalContext provides ctx) { AronTheme(AppLanguage.EN) { SettingsContent("1", {}, {}, onUpdateConfig = { ConfigUpdate.ALREADY_CURRENT }) } } }
        compose.onNodeWithTag(SettingsTags.UPDATE_CONFIG).performClick()
        compose.onNodeWithText("This phone already has the latest configuration.").assertExists()
        compose.onNodeWithText("The new configuration is on. The app does not need to close; continue your work.").assertDoesNotExist()
    }

    @Test fun updateConfigurationTileShowsBusyWhileADownloadRuns() {
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), AppLanguage.EN)
        var starts = 0
        compose.setContent { CompositionLocalProvider(LocalContext provides ctx) { AronTheme(AppLanguage.EN) { SettingsContent("1", {}, {}, onUpdateConfig = { starts++; ConfigUpdate.UPDATED }, configDownloading = true) } } }
        compose.onNodeWithText("Updating…").assertExists()
        compose.onNodeWithTag(SettingsTags.UPDATE_CONFIG).performClick()
        assertEquals(0, starts) // busy: a second tap starts nothing
    }

    @Test fun updateConfigurationTileIsHiddenWithoutACallback() {
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), AppLanguage.EN)
        compose.setContent { CompositionLocalProvider(LocalContext provides ctx) { AronTheme(AppLanguage.EN) { SettingsContent("1", {}, {}) } } }
        compose.onNodeWithTag(SettingsTags.UPDATE_CONFIG).assertDoesNotExist()
    }

    @Test fun logoutWithUnsubmittedSalesWarnsFirstAndOffersSalesSubmit() {
        var out = 0; var submit = 0
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), AppLanguage.EN)
        compose.setContent { CompositionLocalProvider(LocalContext provides ctx) { AronTheme(AppLanguage.EN) { SettingsContent("1", {}, { out++ }, submitPending = { true }, onSalesSubmit = { submit++ }) } } }
        compose.onNodeWithTag(SettingsTags.LOGOUT).performClick()
        compose.onNodeWithText("Today's sales are not submitted").assertExists()
        compose.onNodeWithText("Sales Submit").performClick()
        assertEquals(1, submit); assertEquals(0, out)
    }

    @Test fun backOnTheLogoutWarningStaysInSettings() {
        var out = 0
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), AppLanguage.EN)
        compose.setContent { CompositionLocalProvider(LocalContext provides ctx) { AronTheme(AppLanguage.EN) { SettingsContent("1", {}, { out++ }, submitPending = { true }, onSalesSubmit = {}) } } }
        compose.onNodeWithTag(SettingsTags.LOGOUT).performClick()
        compose.onNodeWithText("Today's sales are not submitted").assertExists()
        // back on the shown dialog window (the Compose Dialog is a ComponentDialog)
        compose.runOnUiThread { (org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithText("Today's sales are not submitted").assertDoesNotExist()
        compose.onNodeWithText("Your saved work stays on this phone and will still upload.").assertDoesNotExist()
        compose.onNodeWithTag(SettingsTags.LOGOUT).assertExists()
        assertEquals(0, out)
    }

    @Test fun aFailedPendingReadFallsBackToTheNormalLogoutConfirm() {
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), AppLanguage.EN)
        compose.setContent { CompositionLocalProvider(LocalContext provides ctx) { AronTheme(AppLanguage.EN) { SettingsContent("1", {}, {}, submitPending = { error("room closed") }, onSalesSubmit = {}) } } }
        compose.onNodeWithTag(SettingsTags.LOGOUT).performClick()
        compose.onNodeWithText("Your saved work stays on this phone and will still upload.").assertExists()
    }

    @Test fun languageDropDownShowsTheCurrentLanguageAndSwitches() {
        var picked: AppLanguage? = null
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), AppLanguage.EN)
        compose.setContent { CompositionLocalProvider(LocalContext provides ctx) { AronTheme(AppLanguage.EN) { SettingsContent("1", { picked = it }, {}) } } }
        compose.onNodeWithTag(SettingsTags.LANGUAGE).performClick()
        compose.onNodeWithText("বাংলা").performClick()
        assertEquals(AppLanguage.BN, picked)
    }

    @Test fun logoutAnywayGoesOnToTheNormalConfirm() {
        var out = 0
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), AppLanguage.EN)
        compose.setContent { CompositionLocalProvider(LocalContext provides ctx) { AronTheme(AppLanguage.EN) { SettingsContent("1", {}, { out++ }, submitPending = { true }, onSalesSubmit = {}) } } }
        compose.onNodeWithTag(SettingsTags.LOGOUT).performClick()
        compose.onNodeWithText("Log out anyway").performClick()
        assertEquals(0, out)
        compose.onNodeWithText("Your saved work stays on this phone and will still upload.").assertExists()
        compose.onAllNodesWithText("Log out").onLast().performClick()
        assertEquals(1, out)
    }

    @Test fun logoutWithNothingPendingSkipsTheWarning() {
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), AppLanguage.EN)
        compose.setContent { CompositionLocalProvider(LocalContext provides ctx) { AronTheme(AppLanguage.EN) { SettingsContent("1", {}, {}, submitPending = { false }, onSalesSubmit = {}) } } }
        compose.onNodeWithTag(SettingsTags.LOGOUT).performClick()
        compose.onNodeWithText("Today's sales are not submitted").assertDoesNotExist()
        compose.onNodeWithText("Your saved work stays on this phone and will still upload.").assertExists()
    }

    @Test fun settingsCarriesTheDeviceLineThatLeftHome() {
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), AppLanguage.EN)
        compose.setContent { CompositionLocalProvider(LocalContext provides ctx) { AronTheme(AppLanguage.EN) { SettingsContent("1", {}, {}, health = DeviceHealthModel.of(35, 450, 3, 30)) } } }
        // caption text with the warning word; the icon speaks the full sentence
        compose.onNodeWithText("Warning  ·  Battery 35%  ·  Free 450 MB  ·  3 waiting to upload  ·  Last sync 30 min ago").performScrollTo().assertExists()
        compose.onNodeWithContentDescription("Check this phone: low battery, low storage or no recent sync.").assertExists()
    }

    @Test fun storageUnder200MbIsTheOneDangerCase() {
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), AppLanguage.EN)
        compose.setContent { CompositionLocalProvider(LocalContext provides ctx) { AronTheme(AppLanguage.EN) { SettingsContent("1", {}, {}, health = DeviceHealthModel.of(80, 150, 0, 5)) } } }
        compose.onNodeWithText("Low storage on this phone. Free some space so your work can be saved.").performScrollTo().assertExists()
    }
}
