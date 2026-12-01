package com.aktcl.aron.feature.programmes

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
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
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Manual 60 (absence warning) and manual 61 ("Tap a brand for detail"): the server's figures as sent, a dash or nothing where the server sent none. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class KpiAbsenceAndDetailTest {
    @get:Rule val compose = androidx.compose.ui.test.junit4.createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val calendar = """"calendar":{"month":"2026-11","working_days":30,"elapsed_working_days_before_today":10,"remaining_working_days_after_today":20,"today_is_working":true,"last_month_working_days":26,"through_date":"2026-11-17","as_of":"x"}"""
    private fun brand(id: Int, vt: Long, va: Long, mt: Long, ma: Long, today: String = "null") =
        """{"brand_id":$id,"volume_target":$vt,"volume_achieved":$va,"volume_bp":${if (vt > 0) va * 10000 / vt else "null"},"memo_target":$mt,"memo_achieved":$ma,"memo_bp":${if (mt > 0) ma * 10000 / mt else "null"},"kpi_alloc_mtk":100000,"kpi_today_mtk":$today,"by_pack":[{"pack_factor":20,"target":$vt,"achieved":$va}]}"""
    private fun route(id: Int, absence: String) = RouteFigures.parse(
        """{"route_id":$id,"kpi":{"month":"2026-11","through_date":"2026-11-17","as_of":"x","allocated_mtk":5700000,"achieved_mtk":null,"achievement_bp":null$absence,
          "volume":{"target":2000,"achieved":600,"bp":3000},"memo":{"target":100,"achieved":30,"bp":3000},"brands":[${brand(1, 1000, 300, 50, 20, "420000")},${brand(2, 1000, 300, 50, 10)}],
          "brands_truncated":false,"categories":[],"cpr":null},$calendar}""",
    )!!
    private val names = mapOf(1L to BrandName("ARIS", "অ্যারিস"), 2L to BrandName("Avon", null))
    private val cigarette = mapOf(1L to "cigarette", 2L to "cigarette")
    private fun build(absence: String = "") = KpiModel.build(listOf(route(7, absence)), names, cigarette)!!

    // ---- the absence count, parsed from the server's route snapshot ----

    @Test fun theServersAbsentDaysAndLimitReachTheScreenModel() {
        val d = build(""","absent_days":3,"absent_limit_days":2""")
        assertEquals(3, d.absentDays); assertEquals(2, d.absentLimitDays)
        assertEquals(Absence(3, 2, true), KpiModel.absence(d))
        assertEquals(Absence(2, 2, false), KpiModel.absence(build(""","absent_days":2,"absent_limit_days":2"""))) // MORE than the limit is over, equal is not
        assertEquals(Absence(0, 2, false), KpiModel.absence(build(""","absent_days":0,"absent_limit_days":2"""))) // a real zero from the server is shown as a zero
    }

    @Test fun noCountOrNoLimitFromTheServerMeansNothingIsShownNeverAnInventedZero() {
        assertNull(KpiModel.absence(build()))
        assertNull(KpiModel.absence(build(""","absent_days":3""")))
        assertNull(KpiModel.absence(build(""","absent_limit_days":2""")))
        assertNull(KpiModel.absence(build(""","absent_days":-1,"absent_limit_days":2"""))) // a negative count is not a figure
        assertNull(KpiModel.absence(build(""","absent_days":"x","absent_limit_days":2""")))
    }

    @Test fun severalRoutesOfOneSrNeedTheCountOnEveryRouteAndTakeTheLargest() {
        val both = KpiModel.build(listOf(route(7, ""","absent_days":1,"absent_limit_days":2"""), route(8, ""","absent_days":3,"absent_limit_days":2""")), names, cigarette)!!
        assertEquals(Absence(3, 2, true), KpiModel.absence(both))
        val oneMissing = KpiModel.build(listOf(route(7, ""","absent_days":1,"absent_limit_days":2"""), route(8, "")), names, cigarette)!!
        assertNull(KpiModel.absence(oneMissing))
        val limitsDiffer = KpiModel.build(listOf(route(7, ""","absent_days":1,"absent_limit_days":2"""), route(8, ""","absent_days":1,"absent_limit_days":3""")), names, cigarette)!!
        assertNull(KpiModel.absence(limitsDiffer))
    }

    // ---- the brand rows now carry the achieved figures ----

    @Test fun aBrandRowCarriesItsAchievedVolumeInTheSameUnitAndItsMemoCount() {
        val b = build().brands.first { it.brandId == 1L }
        assertEquals("50", KpiModel.qtyText(b.volumeTarget!!, UiLocale.EN)); assertEquals("15", KpiModel.qtyText(b.volumeAchieved!!, UiLocale.EN))
        assertEquals(b.volumeTarget!!.unitKey, b.volumeAchieved!!.unitKey)
        assertEquals(20L, b.memoAchieved)
    }

    // ---- screens ----

    private fun show(language: AppLanguage = AppLanguage.EN, content: @Composable (UiLocale) -> Unit) {
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), language)
        val loc = if (language == AppLanguage.BN) UiLocale.BN else UiLocale.EN
        compose.setContent { CompositionLocalProvider(LocalContext provides ctx) { AronTheme(language) { content(loc) } } }
        compose.waitForIdle()
    }

    @Test fun overTheLimitTheDashboardShowsTheWarningAboveTheMonthCard() {
        show { KpiDashboardScreen(build(""","absent_days":3,"absent_limit_days":2"""), it) }
        compose.onNodeWithTag(KpiTags.ABSENT_OVER).assertIsDisplayed()
        compose.onNodeWithText("Warning: you were absent 3 working days this month, more than the 2 days allowed. An SR absent more than 2 days in a month is not considered for that month's KPI bonus.").assertExists()
        assertEquals(0, compose.onAllNodesWithTag(KpiTags.ABSENT_OK).fetchSemanticsNodes().size)
    }

    @Test fun withinTheLimitTheDashboardShowsTheRuleAndTheCount() {
        show(AppLanguage.BN) { KpiDashboardScreen(build(""","absent_days":1,"absent_limit_days":2"""), it) }
        compose.onNodeWithTag(KpiTags.ABSENT_OK).assertIsDisplayed()
        compose.onNodeWithText("এ মাসে অনুপস্থিত কর্মদিবস: ১ (সীমা ২)।", substring = true).assertExists()
        assertEquals(0, compose.onAllNodesWithTag(KpiTags.ABSENT_OVER).fetchSemanticsNodes().size)
    }

    @Test fun withoutTheServersCountTheDashboardShowsNoAbsenceLine() {
        show { KpiDashboardScreen(build(), it) }
        compose.onNodeWithTag(KpiTags.MONTH_CARD).assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithTag(KpiTags.ABSENT_OVER).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithTag(KpiTags.ABSENT_OK).fetchSemanticsNodes().size)
    }

    @Test fun tappingABrandOpensItsDetailAndBackReturnsToTheList() {
        show { BrandKpiScreen(build(), KpiKind.VOLUME, it) }
        compose.onNodeWithTag(KpiTags.brand(1)).performClick(); compose.waitForIdle()
        compose.onNodeWithTag(KpiTags.DETAIL).assertIsDisplayed()
        compose.onNodeWithText("ARIS").assertExists()
        compose.onNodeWithTag(KpiTags.detail("volume_target")).assert(hasAnyDescendant(hasText("50 packet")))
        compose.onNodeWithTag(KpiTags.detail("volume_achieved")).assert(hasAnyDescendant(hasText("15 packet")))
        compose.onNodeWithTag(KpiTags.detail("volume_pct")).assert(hasAnyDescendant(hasText("30.00%")))
        compose.onNodeWithTag(KpiTags.detail("memo_target")).assert(hasAnyDescendant(hasText("50 memo")))
        compose.onNodeWithTag(KpiTags.detail("memo_achieved")).assert(hasAnyDescendant(hasText("20 memo")))
        compose.onNodeWithTag(KpiTags.detail("memo_pct")).assert(hasAnyDescendant(hasText("40.00%")))
        compose.onNodeWithTag(KpiTags.detail("kpi_alloc")).assert(hasAnyDescendant(hasText("৳100")))
        compose.onNodeWithTag(KpiTags.detail("kpi_today")).assert(hasAnyDescendant(hasText("৳420")))
        assertEquals(0, compose.onAllNodesWithTag(KpiTags.detail("not_sent")).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithTag(KpiTags.SUMMARY).fetchSemanticsNodes().size) // the list is replaced by the detail
        compose.onNodeWithTag(KpiTags.DETAIL_BACK).performClick(); compose.waitForIdle()
        compose.onNodeWithTag(KpiTags.SUMMARY).assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithTag(KpiTags.DETAIL).fetchSemanticsNodes().size)
    }

    private fun systemBack() { compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }; compose.waitForIdle() }

    @Test fun systemBackFromABrandDetailReturnsToTheBrandListInsteadOfLeavingTheScreen() {
        var hostBacks = 0
        show { loc ->
            // the host's own handler (leave the screen) is registered first, as the app's navigation does; the detail's handler must win while a detail is open
            androidx.activity.compose.BackHandler { hostBacks++ }
            BrandKpiScreen(build(), KpiKind.VOLUME, loc)
        }
        compose.onNodeWithTag(KpiTags.brand(1)).performClick(); compose.waitForIdle()
        compose.onNodeWithTag(KpiTags.DETAIL).assertIsDisplayed()
        systemBack()
        compose.onNodeWithTag(KpiTags.SUMMARY).assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithTag(KpiTags.DETAIL).fetchSemanticsNodes().size)
        assertEquals("Back from the detail must not reach the host", 0, hostBacks)
        // on the list Back is the host's again
        systemBack()
        assertEquals(1, hostBacks)
    }

    @Test fun systemBackOnADetailOpenedFromTheDashboardSeeAllLinkAlsoReturnsToTheList() {
        show { BrandKpiScreen(build(), KpiKind.MEMO, it, initialBrandId = 2) }
        compose.onNodeWithTag(KpiTags.DETAIL).assertIsDisplayed()
        systemBack()
        compose.onNodeWithTag(KpiTags.SUMMARY).assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithTag(KpiTags.DETAIL).fetchSemanticsNodes().size)
    }

    @Test fun aBrandWhoseKpiTodayTheServerHasNotSentShowsADashAndTheNote() {
        show { BrandKpiScreen(build(), KpiKind.MEMO, it, initialBrandId = 2) }
        compose.onNodeWithTag(KpiTags.DETAIL).assertIsDisplayed()
        compose.onNodeWithTag(KpiTags.detail("kpi_today")).assert(hasAnyDescendant(hasText("—")))
        compose.onNodeWithTag(KpiTags.detail("not_sent")).assertExists()
    }

    @Test fun banglaDetailUsesBanglaLabelsAndDigits() {
        show(AppLanguage.BN) { BrandKpiScreen(build(), KpiKind.VOLUME, it, initialBrandId = 1) }
        compose.onNodeWithText("অ্যারিস").assertExists()
        compose.onNodeWithTag(KpiTags.detail("volume_pct")).assert(hasAnyDescendant(hasText("৩০.০০%")))
        compose.onNodeWithTag(KpiTags.detail("kpi_today")).assert(hasAnyDescendant(hasText("৳৪২০")))
        compose.onNodeWithText("সব ব্র্যান্ড").assertExists()
    }

    @Test fun anUnknownBrandIdOrTheBlmListKeepsTheList() {
        show { BrandKpiScreen(build(), KpiKind.VOLUME, it, initialBrandId = 99) }
        compose.onNodeWithTag(KpiTags.SUMMARY).assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithTag(KpiTags.DETAIL).fetchSemanticsNodes().size)
    }
}
