package com.aktcl.aron.core.ui.aron

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.aktcl.aron.core.ui.LocalAronLook

/**
 * D-NOTICE-INSET-01: notices drawn ABOVE a full page (Attendance). The app draws edge to edge and only the page's own title bar keeps clear of the
 * phone's status bar, so a notice put over the page lay under the clock. With [show] the notices keep clear of it on the title bar's colour, and the page
 * below no longer adds the same space a second time. Without notices the page is exactly as before.
 */
@Composable
fun NoticesAbovePage(show: Boolean, notices: @Composable ColumnScope.() -> Unit, page: @Composable () -> Unit) {
    val look = LocalAronLook.current
    Column(Modifier.fillMaxSize()) {
        if (show) Column(Modifier.fillMaxWidth().background(look.barBrush()).windowInsetsPadding(WindowInsets.statusBars), content = notices)
        Box(Modifier.weight(1f).then(if (show) Modifier.consumeWindowInsets(WindowInsets.statusBars) else Modifier)) { page() }
    }
}
