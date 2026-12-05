package com.aktcl.aron.core.printing.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.aktcl.aron.core.common.AppLanguage
import com.aktcl.aron.core.printing.bt.PrinterManager
import com.aktcl.aron.core.ui.AronTheme
import io.mockk.every
import io.mockk.mockk
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * UAT 2026-12-06: on a 720x1600 phone the Tests section of Settings > Printer diagnostics could not be reached. The screen is
 * one scrolling column; this holds it to that on the phone's size and on a much shorter window (a split screen, a keyboard).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class PrinterDiagnosticsScrollTest {
    @get:Rule val rule = createComposeRule()

    private fun manager(): PrinterManager = mockk(relaxed = true) { every { savedPrinter } returns null }

    @Test
    fun theTestsSectionScrollsIntoViewOnAPhoneScreen() {
        rule.setContent { AronTheme(AppLanguage.EN) { PrinterDiagnosticsScreen(manager(), "test") } }
        rule.onNodeWithText("Tests").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theTestsSectionScrollsIntoViewInAShortWindow() {
        rule.setContent { AronTheme(AppLanguage.EN) { Box(Modifier.height(260.dp)) { PrinterDiagnosticsScreen(manager(), "test") } } }
        rule.onNodeWithText("Tests").performScrollTo().assertIsDisplayed()
    }
}
