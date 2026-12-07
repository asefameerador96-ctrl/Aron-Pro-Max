package com.aktcl.aron.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The SR "Apsis" style scale (owner 2026-12-07: font sizes, weights, tones and dimensions must match the vendor SR app). Measured by the style
 * audit at 360 dp width and multiplied by 1.14 (the vendor phones are about 411 dp wide) to get the authored values below. Only Regular and
 * Bold are used in this look (no Medium, no SemiBold). Every value applies ONLY under [LocalSrManualLook]; AMO and TSO keep their own sizes.
 *
 * Read the helpers [srSp], [srDp], [srBold] at a call site: they return the SR value inside the SR app and the caller's own value elsewhere.
 */
object SrType {
    /** Header title (Bangla and Latin), regular. */
    const val HeaderTitle = 24f
    const val HomeName = 17.5f
    const val HomeSub = 11.5f
    const val TileLabel = 13f
    const val SectionTitle = 19.5f
    const val CardSub = 14.5f
    const val KpiValue = 24f
    const val KpiLabel = 12.5f
    const val Body = 14f
    const val Notice = 16.5f
    const val ProductName = 14f
    const val ColumnHeader = 14f
    const val RowFigure = 16.5f
    const val TableHeader = 14.5f
    const val TableCell = 12f
    const val SummaryHeader = 11.5f
    const val SummarySku = 15.5f
    const val SummaryFigure = 12f
    const val SummaryTotal = 15f
    const val TotalsHeader = 12.5f
    const val TotalsRow = 19.5f
    const val TotalsUnit = 10.5f
    const val Button = 16.5f
    const val DialogTitle = 19.5f
    const val DialogBody = 15f
    const val DialogMessage = 16.5f
    const val DialogButton = 15f
    const val Input = 16f
    const val InputLabel = 15f
    const val Dropdown = 14f
    const val CaptionSmall = 10.5f
    const val CaptionAddress = 14f
    const val LetterBar = 13.5f
    const val TileText = 12.5f
    const val Badge = 12.5f
}

/** Dimensions of the SR look (audit dp x 1.14). */
object SrDim {
    val BarHeight: Dp = 58.dp // v941 phone shots: the bar was ~20 px taller than Apsis at 66 dp
    val BarIcon: Dp = 35.dp
    val HomeHeaderContent: Dp = 100.dp
    val HomeAvatar: Dp = 36.dp
    val Gear: Dp = 32.dp
    val Chevron: Dp = 18.dp
    val TileIcon: Dp = 52.dp
    val TileRadius: Dp = 9.dp
    val TileAspect: Float = 1.14f
    val TileGapH: Dp = 9.dp
    val TileGapV: Dp = 14.dp
    val ButtonHeight: Dp = 45.dp // Apsis 36, 42, 43: every button measures 90 px at density 2
    val ButtonRadius: Dp = 6.dp
    val SideMargin: Dp = 20.dp
    val ButtonGap: Dp = 9.dp
    val Step: Dp = 19.dp
    val StepRadius: Dp = 5.dp
    val CardRadius: Dp = 7.dp
    val PackWidth: Dp = 63.dp
    val PackWidthNarrow: Dp = 52.dp
    val PackHeight: Dp = 101.dp
    val PickerHeight: Dp = 44.dp
    val PickerRadius: Dp = 14.dp
    val LetterPanelRadius: Dp = 8.dp
    val LetterChipW: Dp = 24.dp // Apsis 19: 48 px at 720
    val LetterChipH: Dp = 31.dp
    val LetterChipRadius: Dp = 9.dp
    val PillTileHeight: Dp = 39.dp
    val PillTileRadius: Dp = 7.dp
    val TableHeaderHeight: Dp = 36.dp // Apsis 40: 72 px
    val TableRowHeight: Dp = 24.dp // Apsis 40: 48 px
    val DialogWidthFraction: Float = 0.79f
    val DialogRadius: Dp = 23.dp
    val DialogButtonW: Dp = 66.dp
    val DialogButtonH: Dp = 41.dp
    val DialogIcon: Dp = 28.dp
}

/** [sr] sp inside the SR app, [other] elsewhere. */
@Composable
@ReadOnlyComposable
fun srSp(sr: Float, other: Float): TextUnit = (if (LocalSrManualLook.current) sr else other).sp

/** [sr] inside the SR app, [other] elsewhere. */
@Composable
@ReadOnlyComposable
fun srDp(sr: Dp, other: Dp): Dp = if (LocalSrManualLook.current) sr else other

/** Bold in the SR look only where the vendor is bold; elsewhere the caller's own choice. */
@Composable
@ReadOnlyComposable
fun srBold(sr: Boolean, other: Boolean): Boolean = if (LocalSrManualLook.current) sr else other

/** The SR look has Regular and Bold only: Medium and SemiBold collapse to Regular. */
internal fun srWeight(bold: Boolean): FontWeight = if (bold) FontWeight.Bold else FontWeight.Normal
