package com.aktcl.aron.feature.programmes

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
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
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Manual 50: "Select one month or several months". The figures of several chosen months are the exact sums of the server's rows; a month the phone does not hold is named, never counted as zero. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class AsthaMultiMonthTest {
    @get:Rule val compose = createComposeRule()

    private fun row(month: String, brand: String, std: String, ach: String, memoT: Int = 0, memoA: Int = 0, packs: String = "[]", valT: String = "1000000", valA: String = "250000") =
        """{"route_id":7,"outlet_id":null,"brand_id":$brand,"month":"$month","std_target":"$std","std_achieved":"$ach","memo_target":$memoT,"memo_achieved":$memoA,"value_target_mtk":"$valT","value_achieved_mtk":"$valA","by_pack":$packs}"""

    private val programmes = """{"astha_as_of":"2026-11-17T10:00:00Z","astha_truncated":false,"astha_targets":[
      ${row("2026-10", "11", "1000", "250", packs = """[{"pack_factor":20,"std_achieved":"200"},{"pack_factor":10,"std_achieved":"50"}]""")},
      ${row("2026-11", "11", "2240", "390", packs = """[{"pack_factor":20,"std_achieved":"300"}]""")},
      ${row("2026-10", "12", "500", "100")},
      ${row("2026-10", "null", "0", "0", memoT = 100, memoA = 60)},
      ${row("2026-11", "null", "0", "0", memoT = 884, memoA = 787)}]}"""
    private val products = """{"nodes":[{"id":11,"level":"brand","name":"Marise","name_bn":"মারিস","sort":1},{"id":12,"level":"brand","name":"Avon","name_bn":null,"sort":2}],"skus":[]}"""
    private val data get() = AsthaModel.parse(programmes, products)!!

    // ---- model ----

    @Test fun severalMonthsAreAddedExactlyPerBrandAndPackSize() {
        val sum = data.brandRowsFor(listOf("2026-11", "2026-10")).first { it.brandId == 11L }
        assertEquals(3_240_000L, sum.stdTargetMilli); assertEquals(640_000L, sum.stdAchievedMilli)
        assertEquals(2_000_000L, sum.valueTargetMtk); assertEquals(500_000L, sum.valueAchievedMtk)
        assertEquals(listOf(AsthaPack(10, 50_000L), AsthaPack(20, 500_000L)), sum.byPack) // 200 + 300 of the 20s, 50 of the 10s: sizes never mixed
        assertEquals("2026-10", sum.month)
        assertEquals(500_000L, data.brandRowsFor(listOf("2026-10", "2026-11")).first { it.brandId == 12L }.stdTargetMilli) // a brand in one month only keeps its figure
    }

    @Test fun oneMonthIsTheUnchangedRowAndNoMonthIsNothing() {
        assertEquals(data.brandRows("2026-11"), data.brandRowsFor(listOf("2026-11")))
        assertEquals(data.allBrandRow("2026-11"), data.allBrandRowFor(listOf("2026-11")))
        assertEquals(emptyList<AsthaRow>(), data.brandRowsFor(emptyList())); assertNull(data.allBrandRowFor(emptyList()))
        assertEquals(data.brandRowsFor(listOf("2026-10", "2026-11")), data.brandRowsFor(listOf("2026-11", "2026-10", "2026-11"))) // order and repeats do not matter
    }

    @Test fun theMemoRowOfSeveralMonthsAddsTheCounts() {
        val all = data.allBrandRowFor(listOf("2026-10", "2026-11"))!!
        assertEquals(984L, all.memoTarget); assertEquals(847L, all.memoAchieved)
        assertNull(data.allBrandRowFor(listOf("2026-12")))
    }

    // ---- screen ----

    private fun show(language: AppLanguage = AppLanguage.EN, initial: AsthaSelection = AsthaSelection(2026, 4, "2026-11"), data: AsthaData? = this.data) {
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), language)
        val loc = if (language == AppLanguage.BN) UiLocale.BN else UiLocale.EN
        compose.setContent { CompositionLocalProvider(LocalContext provides ctx) { AronTheme(language) { AsthaTargetScreen(data, loc, 2026, initial = initial) } } }
        compose.waitForIdle()
    }

    private fun tap(month: String) { compose.onNodeWithTag(AsthaTags.month(month)).performClick(); compose.waitForIdle() }

    @Test fun tappingASecondMonthAddsItAndTappingItAgainTakesItOut() {
        show()
        compose.onNodeWithText("2,240").assertExists() // November alone, as before
        assertEquals(0, compose.onAllNodesWithTag(AsthaTags.MONTHS_TOTAL).fetchSemanticsNodes().size)
        tap("2026-10")
        compose.onNodeWithText("3,240").assertExists(); compose.onNodeWithText("19.75%").assertExists() // 640 / 3240 = 19.753, half up
        compose.onNodeWithTag(AsthaTags.MONTHS_TOTAL).assertExists()
        compose.onNodeWithText("Total of the 2 chosen months.").assertExists()
        tap("2026-11")
        compose.onNodeWithText("1,000").assertExists() // October alone
        assertEquals(0, compose.onAllNodesWithTag(AsthaTags.MONTHS_TOTAL).fetchSemanticsNodes().size)
    }

    @Test fun theMemoTabAddsTheMonthsToo() {
        show(initial = AsthaSelection(2026, 4, null, true, listOf("2026-10", "2026-11")))
        compose.onNodeWithTag(AsthaTags.row(null)).assertExists()
        compose.onNodeWithText("984").assertExists(); compose.onNodeWithText("847").assertExists(); compose.onNodeWithText("137").assertExists() // 984 - 847
        compose.onNodeWithText("86.08%").assertExists() // 847 / 984 = 86.08
    }

    @Test fun aChosenMonthThePhoneDoesNotHoldIsNamedAndNeverCountedAsZero() {
        show(initial = AsthaSelection(2026, 4, null, false, listOf("2026-11", "2026-12")))
        compose.onNodeWithText("2,240").assertExists() // the figures cover November only
        compose.onNodeWithTag(AsthaTags.MONTHS_PARTIAL).assertExists()
        compose.onNodeWithText("Some chosen months are not on this phone yet; the figures cover the other months.").assertExists()
    }

    @Test fun onlyMonthsThePhoneDoesNotHoldSayNotDownloaded() {
        show(initial = AsthaSelection(2026, 4, null, false, listOf("2026-12")))
        compose.onNodeWithText("This month is not on this phone yet. Connect to the internet once to download it.").assertExists()
        assertEquals(0, compose.onAllNodesWithTag(AsthaTags.MONTHS_PARTIAL).fetchSemanticsNodes().size)
    }

    @Test fun banglaShowsTheTotalLineAndBanglaDigits() {
        show(AppLanguage.BN, AsthaSelection(2026, 4, null, false, listOf("2026-10", "2026-11")))
        compose.onNodeWithText("বাছাই করা ২ মাসের মোট।").assertExists()
        compose.onNodeWithText("৩,২৪০").assertExists(); compose.onNodeWithText("১৯.৭৫%").assertExists()
        assertEquals(0, compose.onAllNodesWithText("3,240").fetchSemanticsNodes().size)
    }

    @Test fun changingTheQuarterClearsTheChosenMonths() {
        show(initial = AsthaSelection(2026, 4, null, false, listOf("2026-10", "2026-11")))
        compose.onNodeWithTag(AsthaTags.QUARTER).performClick(); compose.waitForIdle()
        compose.onNodeWithText("Q-1 (Jan-Mar)").performClick(); compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithTag(AsthaTags.MONTHS_TOTAL).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithTag(AsthaTags.TABLE).fetchSemanticsNodes().size)
    }
}
