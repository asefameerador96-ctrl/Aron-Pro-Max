package com.aktcl.aron.feature.programmes

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aktcl.aron.core.common.AppLanguage
import com.aktcl.aron.core.ui.AppLocale
import com.aktcl.aron.core.ui.AronTheme
import com.aktcl.aron.rules.UiLocale
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class CampaignPhotoScreenTest {
    @get:Rule val compose = createComposeRule()
    private val shops = listOf(ShopInfo(10, "Milon (1)", "1", "M", null, null, chip = "M"))
    private val gifts = listOf(LoyaltyGift(4, 3, "Chair", null, 200, emptyList(), null, true), LoyaltyGift(5, 6, "Rack", null, 100, emptyList(), null, true))
    private val programmes = listOf(LoyaltyProgramme(3, "campaign", "Diamond League", null, "March", null), LoyaltyProgramme(6, "campaign", "Superstar", null, null, null))
    private val group = CampaignGroup("r1", 10, 4, 3, setOf(1))
    private val saved = mutableListOf<CampaignGroup>()

    private fun show(ready: Boolean, groups: List<CampaignGroup> = listOf(group), shopList: List<ShopInfo> = shops, selected: Long? = 10) {
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), AppLanguage.EN)
        compose.setContent {
            CompositionLocalProvider(LocalContext provides ctx) {
                AronTheme(AppLanguage.EN) {
                    CampaignPhotoScreen(shopList, groups, gifts, UiLocale.EN, selected, {}, slot = { _, _ -> }, canSubmit = { ready }, onSubmit = { g -> saved += g; SaveOutcome.SAVED }, programmes = programmes)
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun submitIsEnabledOnlyWhenEveryOpenSlotHasACompleteCapture() {
        show(ready = false); compose.onNodeWithTag(CampaignTags.SUBMIT).assertIsNotEnabled()
    }

    @Test fun aReadyGiftSubmitsOnce() {
        show(ready = true)
        compose.onNodeWithTag(CampaignTags.SUBMIT).assertIsEnabled().performClick(); compose.waitForIdle()
        assertEquals(listOf(group), saved)
    }

    /** Vendor manual 58: ONE Submit for all the cards shown; it saves each card that is ready and skips the ones still waiting for a photo. */
    @Test fun oneBottomSubmitSavesEveryReadyCardShown() {
        val rack = CampaignGroup("r2", 10, 4, 3, setOf(1)) // same campaign (gift 4), second redemption
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), AppLanguage.EN)
        compose.setContent {
            CompositionLocalProvider(LocalContext provides ctx) {
                AronTheme(AppLanguage.EN) {
                    CampaignPhotoScreen(shops, listOf(group, rack), gifts, UiLocale.EN, 10, {}, slot = { _, _ -> }, canSubmit = { it.redemptionUuid == "r1" }, onSubmit = { g -> saved += g; SaveOutcome.SAVED }, programmes = programmes)
                }
            }
        }
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodesWithTag(CampaignTags.SUBMIT).fetchSemanticsNodes().size)
        compose.onNodeWithTag(CampaignTags.SUBMIT).assertIsEnabled().performClick(); compose.waitForIdle()
        assertEquals(listOf(group), saved)
    }

    @Test fun bottomSubmitStaysDisabledWhileNoCardIsReady() {
        show(ready = false)
        assertEquals(1, compose.onAllNodesWithTag(CampaignTags.SUBMIT).fetchSemanticsNodes().size)
        compose.onNodeWithTag(CampaignTags.SUBMIT).assertIsNotEnabled()
    }

    @Test fun withNothingPendingTheEmptyStateShows() { show(ready = true, groups = emptyList()); compose.onNodeWithTag(CampaignTags.EMPTY).assertExists() }

    private val two = listOf(group, CampaignGroup("r2", 10, 5, 1, emptySet()))

    @Test fun campaignDropdownDefaultsToFirstCampaignAndFiltersTheGiftCards() {
        show(ready = true, groups = two)
        compose.onNodeWithText("Diamond League (March)").assertExists()
        compose.onNodeWithTag(CampaignTags.group("r1", 4)).assertExists()
        assertEquals(0, compose.onAllNodesWithTag(CampaignTags.group("r2", 5)).fetchSemanticsNodes().size)
        compose.onNodeWithTag(CampaignTags.CAMPAIGN).performClick(); compose.waitForIdle()
        compose.onNodeWithText("Superstar").performClick(); compose.waitForIdle()
        compose.onNodeWithTag(CampaignTags.group("r2", 5)).assertExists()
        assertEquals(0, compose.onAllNodesWithTag(CampaignTags.group("r1", 4)).fetchSemanticsNodes().size)
    }

    @Test fun theLetterBarNarrowsTheOutletList() {
        val two = listOf(ShopInfo(10, "Milon (1)", "1", "M", null, null, chip = "M"), ShopInfo(11, "Bipu (2)", "2", "B", null, null, chip = "B"))
        show(ready = true, groups = listOf(group, CampaignGroup("r3", 11, 4, 1, emptySet())), shopList = two, selected = null)
        compose.onNodeWithTag(CampaignTags.PICKER).performClick(); compose.waitForIdle()
        compose.onNodeWithText("Milon (1)").assertExists(); compose.onNodeWithText("Bipu (2)").assertExists()
        compose.onNodeWithText("Milon (1)").performClick(); compose.waitForIdle()
        compose.onNodeWithText("B").performClick(); compose.waitForIdle()
        compose.onNodeWithTag(CampaignTags.PICKER).performClick(); compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithText("Milon (1)").fetchSemanticsNodes().size)
        compose.onNodeWithText("Bipu (2)").assertExists()
    }
}
