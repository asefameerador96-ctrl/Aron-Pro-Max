package com.aktcl.aron.uiscreenshots

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import com.aktcl.aron.core.common.AppLanguage
import com.aktcl.aron.core.common.ParallelRunMode
import com.aktcl.aron.core.ui.AppLocale
import com.aktcl.aron.core.ui.AronTheme
import com.aktcl.aron.core.ui.BannerKind
import com.aktcl.aron.core.ui.GlassTier
import com.aktcl.aron.core.ui.SyncChipState
import com.aktcl.aron.feature.amo.AmoHomeContent
import com.aktcl.aron.feature.amo.AmoHomeHeader
import com.aktcl.aron.feature.amo.AmoMenu
import com.aktcl.aron.feature.amo.AmoReach
import com.aktcl.aron.feature.home.BundleFreshness
import com.aktcl.aron.feature.home.BundleStatus
import com.aktcl.aron.feature.home.HomeContent
import com.aktcl.aron.feature.home.HomeDayState
import com.aktcl.aron.feature.home.HomeDock
import com.aktcl.aron.feature.home.HomeHero
import com.aktcl.aron.feature.home.HomeModel
import com.aktcl.aron.feature.home.HomeTiles
import com.aktcl.aron.feature.home.HomeUser
import com.aktcl.aron.feature.home.RoleBanner
import com.aktcl.aron.feature.home.parallelRunNoticeText
import com.aktcl.aron.rules.Formats
import com.aktcl.aron.rules.UiLocale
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
 * Goldens of the parallel-run briefing card (D-152, G-field-12) on the SR Home and the AMO Home: `capture_only` and `print_test_watermark`
 * in Bangla, and the test print in English. The `off` state needs no golden of its own: the card is absent, so the existing Home goldens
 * (ScreenshotTests, AmoShellScreenshotTests), which are verified on every run, are the proof that the screens are what they were.
 * Record on Linux only, this class only: `./gradlew :android:ui-screenshots:testDebugUnitTest -Proborazzi.record=true --tests '*ParallelRunScreenshotTests*'`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class ParallelRunScreenshotTests {
    @get:Rule val rule = createComposeRule()

    private val recordTo: String? = System.getProperty("aron.screenshots.recordTo")
    private val goldens: String = System.getProperty("aron.screenshots.goldens") ?: "src/test/screenshots"
    private val options = RoborazziOptions(compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.002f))

    private fun shot(name: String, language: AppLanguage, amoLook: Boolean = false, content: @Composable () -> Unit) {
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), language)
        rule.setContent {
            CompositionLocalProvider(LocalContext provides ctx) {
                AronTheme(language, dark = false, sunlight = false, tier = GlassTier.B, reducedMotion = true, amo = amoLook) { content() }
            }
        }
        rule.waitForIdle()
        if (recordTo == null && System.getProperty("roborazzi.test.record") != "true") assertTrue("missing golden $goldens/$name.png", java.io.File("$goldens/$name.png").exists())
        rule.onRoot().captureRoboImage("${recordTo ?: goldens}/$name.png", roborazziOptions = options)
    }

    @Composable
    private fun SrHome(mode: ParallelRunMode, language: AppLanguage) {
        val header = HomeModel.header("SR", "Testing Banani", "sr334001", "Apsis RouteDaily", "daily", "2026-10-05")
        HomeContent(
            header, HomeTiles.resolve(emptySet(), 0), BundleFreshness.Fresh, false, null, onTile = {}, onSettings = {},
            hero = HomeHero(Formats.money(0, if (language == AppLanguage.BN) UiLocale.BN else UiLocale.EN), 0, 0, null, HomeDayState.NOT_CHECKED_IN),
            sync = SyncChipState.Offline, onSync = {}, onSunlight = {}, dock = HomeDock.CHECK_IN, routeKindLabel = "Daily",
            parallelNotice = parallelRunNoticeText(mode),
        )
    }

    private val amo = HomeUser("AMO-Dariapur", "amo5864", "AMO", offline = false, reauthRequired = false, updateRequired = false)
    private val reach = AmoReach(subordinateSrs = 4, pendingVerifications = 8, zoneName = "Dariapur")

    @Composable
    private fun AmoHome(mode: ParallelRunMode) = AmoHomeContent(
        AmoHomeHeader.of(amo, "2026-10-26", reach.zoneName, androidx.compose.ui.res.stringResource(com.aktcl.aron.feature.amo.R.string.amo_shell_header_zone), androidx.compose.ui.res.stringResource(com.aktcl.aron.feature.amo.R.string.amo_shell_header_plain)),
        amo, BundleStatus.Ready("b-17", "2026-10-26"), AmoMenu.tiles(reach, AmoMenu.badges(reach)), onTile = {}, onSettings = {},
        banners = parallelRunNoticeText(mode)?.let { listOf(RoleBanner(it, BannerKind.Warning)) }.orEmpty(),
    )

    @Test @Config(qualifiers = "bn-w360dp-h800dp") fun parallel_sr_home_capture_only_bn() = shot("parallel_sr_home_capture_only_bn", AppLanguage.BN) { SrHome(ParallelRunMode.CAPTURE_ONLY, AppLanguage.BN) }
    @Test @Config(qualifiers = "bn-w360dp-h800dp") fun parallel_sr_home_test_print_bn() = shot("parallel_sr_home_test_print_bn", AppLanguage.BN) { SrHome(ParallelRunMode.PRINT_TEST_WATERMARK, AppLanguage.BN) }
    @Test fun parallel_sr_home_test_print_en() = shot("parallel_sr_home_test_print_en", AppLanguage.EN) { SrHome(ParallelRunMode.PRINT_TEST_WATERMARK, AppLanguage.EN) }
    @Test @Config(qualifiers = "bn-w360dp-h800dp") fun parallel_amo_home_capture_only_bn() = shot("parallel_amo_home_capture_only_bn", AppLanguage.BN, amoLook = true) { AmoHome(ParallelRunMode.CAPTURE_ONLY) }
    @Test @Config(qualifiers = "bn-w360dp-h800dp") fun parallel_amo_home_test_print_bn() = shot("parallel_amo_home_test_print_bn", AppLanguage.BN, amoLook = true) { AmoHome(ParallelRunMode.PRINT_TEST_WATERMARK) }
    @Test fun parallel_amo_home_test_print_en() = shot("parallel_amo_home_test_print_en", AppLanguage.EN, amoLook = true) { AmoHome(ParallelRunMode.PRINT_TEST_WATERMARK) }
}
