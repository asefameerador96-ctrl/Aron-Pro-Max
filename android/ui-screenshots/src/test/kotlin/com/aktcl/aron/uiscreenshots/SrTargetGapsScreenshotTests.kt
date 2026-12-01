package com.aktcl.aron.uiscreenshots

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.aktcl.aron.core.common.AppLanguage
import com.aktcl.aron.core.ui.AppLocale
import com.aktcl.aron.core.ui.AronScreen
import com.aktcl.aron.core.ui.AronTheme
import com.aktcl.aron.core.ui.AronTopBar
import com.aktcl.aron.core.ui.GlassTier
import com.aktcl.aron.feature.programmes.AsthaModel
import com.aktcl.aron.feature.programmes.AsthaSelection
import com.aktcl.aron.feature.programmes.AsthaTargetScreen
import com.aktcl.aron.feature.programmes.BrandKpiScreen
import com.aktcl.aron.feature.programmes.BrandName
import com.aktcl.aron.feature.programmes.KpiDashboardScreen
import com.aktcl.aron.feature.programmes.KpiKind
import com.aktcl.aron.feature.programmes.KpiModel
import com.aktcl.aron.feature.programmes.RouteFigures
import com.aktcl.aron.feature.programmes.R as ProgR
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
 * Goldens of the three SR target gaps closed from the owner's SR manual (docs/evidence/manuals/manual-sr-2026-11.md): several months chosen on the route STD and memo target page (screen 50), the absence
 * warning on the KPI Dashboard (screen 60) and the brand detail page of Brand wise KPI (screen 61). Tier B, 360 dp wide. Record on Linux only: `-Paron.screenshots.recordTo=<abs>/src/test/screenshots`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "bn-w360dp-h800dp")
class SrTargetGapsScreenshotTests {
    @get:Rule val rule = createComposeRule()

    private val recordTo: String? = System.getProperty("aron.screenshots.recordTo")
    private val goldens: String = System.getProperty("aron.screenshots.goldens") ?: "src/test/screenshots"
    private val options = RoborazziOptions(compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.002f))

    private fun shot(name: String, language: AppLanguage = AppLanguage.BN, sunlight: Boolean = false, fontScale: Float = 1.0f, content: @Composable () -> Unit) {
        val ctx = AppLocale.wrap(ApplicationProvider.getApplicationContext<Context>(), language)
        rule.setContent {
            CompositionLocalProvider(LocalContext provides ctx, LocalDensity provides Density(LocalDensity.current.density, fontScale = fontScale)) {
                AronTheme(language, dark = false, sunlight = sunlight, tier = GlassTier.B, reducedMotion = true) { content() }
            }
        }
        rule.waitForIdle()
        if (recordTo == null && System.getProperty("roborazzi.test.record") != "true") {
            assertTrue("missing golden $goldens/$name.png", java.io.File("$goldens/$name.png").exists())
        }
        rule.onRoot().captureRoboImage("${recordTo ?: goldens}/$name.png", roborazziOptions = options)
    }

    @Composable private fun Frame(title: Int, content: @Composable () -> Unit) = AronScreen(topBar = { AronTopBar(title = stringResource(title), onBack = {}) }) { content() }

    // ---- screen 50: several months ----

    private fun row(month: String, brand: String, std: String, ach: String, memoT: Int = 0, memoA: Int = 0, packs: String = "[]", valT: String, valA: String) =
        """{"route_id":7,"outlet_id":null,"brand_id":$brand,"month":"$month","std_target":"$std","std_achieved":"$ach","memo_target":$memoT,"memo_achieved":$memoA,"value_target_mtk":"$valT","value_achieved_mtk":"$valA","by_pack":$packs}"""
    private val programmes = """{"astha_as_of":"2026-11-17T10:00:00Z","astha_truncated":false,"astha_targets":[
      ${row("2026-10", "11", "21600", "3200", packs = """[{"pack_factor":20,"std_achieved":"3200"}]""", valT = "86400000", valA = "12800000")},
      ${row("2026-11", "11", "21600", "4680", packs = """[{"pack_factor":20,"std_achieved":"3600"},{"pack_factor":10,"std_achieved":"1080"}]""", valT = "86400000", valA = "18720000")},
      ${row("2026-11", "12", "10800", "0", valT = "43200000", valA = "0")},
      ${row("2026-10", "null", "0", "0", memoT = 900, memoA = 640, valT = "0", valA = "0")},
      ${row("2026-11", "null", "0", "0", memoT = 884, memoA = 787, valT = "0", valA = "0")}]}"""
    private val products = """{"nodes":[{"id":11,"level":"brand","name":"Marise","name_bn":"মারিস","sort":1},{"id":12,"level":"brand","name":"Avon","name_bn":"অ্যাভন","sort":2}],"skus":[]}"""
    private val astha get() = AsthaModel.parse(programmes, products)
    private fun months(vararg m: String) = AsthaSelection(2026, 4, null, false, m.toList())

    @Test fun astha_target_bn_multi_month() = shot("astha_target_bn_multi_month") { Frame(ProgR.string.pg_astha_title) { AsthaTargetScreen(astha, UiLocale.BN, 2026, initial = months("2026-10", "2026-11")) } }
    @Test fun astha_target_en_multi_month() = shot("astha_target_en_multi_month", AppLanguage.EN) { Frame(ProgR.string.pg_astha_title) { AsthaTargetScreen(astha, UiLocale.EN, 2026, initial = months("2026-10", "2026-11")) } }
    @Test fun astha_target_bn_multi_month_memo() = shot("astha_target_bn_multi_month_memo") { Frame(ProgR.string.pg_astha_title) { AsthaTargetScreen(astha, UiLocale.BN, 2026, initial = months("2026-10", "2026-11").copy(memoTab = true)) } }
    @Test fun astha_target_bn_multi_month_partial() = shot("astha_target_bn_multi_month_partial") { Frame(ProgR.string.pg_astha_title) { AsthaTargetScreen(astha, UiLocale.BN, 2026, initial = months("2026-11", "2026-12")) } }
    @Test fun astha_target_bn_multi_month_font20() = shot("astha_target_bn_multi_month_font20", fontScale = 2.0f) { Frame(ProgR.string.pg_astha_title) { AsthaTargetScreen(astha, UiLocale.BN, 2026, initial = months("2026-10", "2026-11")) } }

    // ---- screens 60 and 61: the absence warning and the brand detail ----

    private fun brand(id: Int, vt: Long, va: Long, mt: Long, ma: Long, today: String = "null") =
        """{"brand_id":$id,"volume_target":$vt,"volume_achieved":$va,"volume_bp":${if (vt > 0) va * 10000 / vt else "null"},"memo_target":$mt,"memo_achieved":$ma,"memo_bp":${if (mt > 0) ma * 10000 / mt else "null"},"kpi_alloc_mtk":100000,"kpi_today_mtk":$today,"by_pack":[{"pack_factor":20,"target":$vt,"achieved":$va}]}"""
    private fun kpi(absence: String) =
        KpiModel.build(listOf(RouteFigures.parse(
            """{"route_id":7,"kpi":{"month":"2026-11","through_date":"2026-11-17","as_of":"2026-11-18T01:00:00Z","allocated_mtk":5700000,"achieved_mtk":null,"achievement_bp":null$absence,
              "volume":{"target":54000,"achieved":9000,"bp":1667},"memo":{"target":1002,"achieved":320,"bp":3193},"brands":[${brand(1, 21600, 4735, 119, 90, "536000")},${brand(2, 32400, 4265, 883, 230)}],"brands_truncated":false,"categories":[],
              "cpr":{"target_bp":5000,"alloc_mtk":600000,"achieved_bp":null}},
              "calendar":{"month":"2026-11","working_days":30,"elapsed_working_days_before_today":10,"remaining_working_days_after_today":20,"today_is_working":true,"last_month_working_days":26,"through_date":"2026-11-17","as_of":"x"}}""")!!),
            mapOf(1L to BrandName("ARIS", "অ্যারিস"), 2L to BrandName("Avon", "অ্যাভন")), mapOf(1L to "cigarette", 2L to "cigarette"))

    @Test @Config(qualifiers = "bn-w360dp-h1900dp") fun kpi_dashboard_bn_absence_over() = shot("kpi_dashboard_bn_absence_over") { Frame(ProgR.string.pg_kpi_title) { KpiDashboardScreen(kpi(""","absent_days":3,"absent_limit_days":2"""), UiLocale.BN) } }
    @Test @Config(qualifiers = "bn-w360dp-h1900dp") fun kpi_dashboard_en_absence_ok() = shot("kpi_dashboard_en_absence_ok", AppLanguage.EN) { Frame(ProgR.string.pg_kpi_title) { KpiDashboardScreen(kpi(""","absent_days":1,"absent_limit_days":2"""), UiLocale.EN) } }
    @Test @Config(qualifiers = "bn-w360dp-h1000dp") fun kpi_brand_detail_bn() = shot("kpi_brand_detail_bn") { Frame(ProgR.string.pg_kpi_brands_title) { BrandKpiScreen(kpi(""), KpiKind.VOLUME, UiLocale.BN, initialBrandId = 1) } }
    @Test @Config(qualifiers = "bn-w360dp-h1000dp") fun kpi_brand_detail_en_memo() = shot("kpi_brand_detail_en_memo", AppLanguage.EN) { Frame(ProgR.string.pg_kpi_brands_title) { BrandKpiScreen(kpi(""), KpiKind.MEMO, UiLocale.EN, initialBrandId = 2) } }
    @Test @Config(qualifiers = "bn-w360dp-h1000dp") fun kpi_brand_detail_bn_sunlight() = shot("kpi_brand_detail_bn_sunlight", sunlight = true) { Frame(ProgR.string.pg_kpi_brands_title) { BrandKpiScreen(kpi(""), KpiKind.VOLUME, UiLocale.BN, initialBrandId = 1) } }
    @Test @Config(qualifiers = "bn-w360dp-h2400dp") fun kpi_brand_detail_bn_font20() = shot("kpi_brand_detail_bn_font20", fontScale = 2.0f) { Frame(ProgR.string.pg_kpi_brands_title) { BrandKpiScreen(kpi(""), KpiKind.VOLUME, UiLocale.BN, initialBrandId = 1) } }
}
