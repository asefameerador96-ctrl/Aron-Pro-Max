package com.aktcl.aron.core.ui.aron

import android.view.View
import android.view.WindowInsets as ViewInsets
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** D-NOTICE-INSET-01: a notice over a page keeps clear of the phone's status bar, and the page does not add that space twice. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class NoticesAbovePageTest {
    @get:Rule val rule = createComposeRule()

    @Test fun theNoticeIsBelowTheStatusBarAndThePageKeepsItsPlace() {
        var show by mutableStateOf(true); var noticeTop = -1f; var noticeBottom = -1f; var titleTop = -1f
        lateinit var view: View
        rule.setContent {
            view = LocalView.current
            NoticesAbovePage(show, {
                Box(Modifier.fillMaxWidth().height(30.dp).onGloballyPositioned { noticeTop = it.positionInRoot().y; noticeBottom = noticeTop + it.size.height })
            }) {
                Column(Modifier.windowInsetsPadding(WindowInsets.statusBars)) { Box(Modifier.fillMaxWidth().height(20.dp).onGloballyPositioned { titleTop = it.positionInRoot().y }) }
            }
        }
        rule.runOnIdle { view.rootView.dispatchApplyWindowInsets(ViewInsets.Builder().setInsets(ViewInsets.Type.statusBars(), android.graphics.Insets.of(0, 60, 0, 0)).build()) }
        rule.runOnIdle {
            assertEquals("the notice starts under the status bar", 60f, noticeTop)
            assertTrue(noticeBottom > noticeTop)
            assertEquals("the page's title follows the notice, with no second gap", noticeBottom, titleTop)
            show = false
        }
        rule.runOnIdle { assertEquals("without a notice the page keeps clear by itself", 60f, titleTop) }
    }
}
