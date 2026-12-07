package com.aktcl.aron.core.ui.aron

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.draw.shadow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aktcl.aron.core.ui.AronLook
import com.aktcl.aron.core.ui.LocalAronLook
import com.aktcl.aron.core.ui.LocalSrManualLook
import com.aktcl.aron.core.ui.SrDim
import com.aktcl.aron.core.ui.SrType
import com.aktcl.aron.core.ui.srBold
import com.aktcl.aron.core.ui.srDp
import com.aktcl.aron.core.ui.srSp
import com.aktcl.aron.core.ui.localizedDigits
import com.aktcl.aron.core.ui.localizedNumber

/**
 * One tile of a tile grid (PARITY-SPEC s2.4, sr/home-1-tiles.webp, sr/outlet-menu.png): a white card (Home, hairline `#EEEEEE`) or a
 * `#F5F5F5` card ([menu] screens), radius 6 dp (measured on both references), the 56 dp gradient [icon] (menu: 78 % of the tile width, at most 96 dp) over the [label] in 14 sp indigo (pass [labelColor] =
 * `LocalAronLook.current.tileLabelOutlet` for the red Outlet-menu labels). [badge] > 0 shows a red count at the top end
 * ([badgeDescription] is its TalkBack text). Locked or deferred tiles are left out of the grid, never greyed (pass [enabled] = false
 * only for a tile that is visible but momentarily unavailable).
 */
@Composable
fun AronTile(
    label: String,
    icon: Painter?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    badge: Int = 0,
    badgeDescription: String? = null,
    /** The AMO Outlet tile keeps its red badge at zero (note 08: a red "০"); other tiles draw a badge only above zero. */
    showZeroBadge: Boolean = false,
    menu: Boolean = false,
    /** SR Settings tiles (Apsis): the light grey #F5F5F5 card with no hairline, at the Home icon size. */
    grey: Boolean = false,
    /** A fixed picture size (the short two-tile menus of Astha, Loyalty and Photo Capture: the picture and the label both stay inside the tile); null keeps the sizes above. */
    iconSize: androidx.compose.ui.unit.Dp? = null,
    labelColor: Color? = null,
    enabled: Boolean = true,
    /** With no [icon]: a round gradient disc with this glyph in white (the Settings language and Log out tiles, manual 63); null keeps the plain gradient square. */
    glyph: androidx.compose.ui.graphics.vector.ImageVector? = null,
    /** SR Settings (Apsis 63): a bold label. */
    boldLabel: Boolean = false,
) {
    val look = LocalAronLook.current
    val shape = RoundedCornerShape(srDp(SrDim.TileRadius, TileRadius))
    Box(
        modifier
            .heightIn(min = if (grey && com.aktcl.aron.core.ui.LocalSrManualLook.current) 92.dp else 88.dp) // Apsis 63: the grey Settings tile is 92 dp
            .alpha(if (enabled) 1f else 0.5f)
            .then(if (menu) Modifier.shadow(2.dp, shape) else Modifier)
            .clip(shape)
            .background(if (menu || grey) look.tileMenu else look.card)
            .then(if (menu || grey) Modifier else Modifier.border(1.dp, look.tileHairline, shape))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
    ) {
        // icon at the top, the label anchored to the bottom (Vision QA: icons and baselines line up across a row)
        Column(
            Modifier.fillMaxSize().padding(start = 4.dp, end = 4.dp, top = 10.dp, bottom = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // menu tiles (sr/outlet-menu.png, three per row) carry a picture of about 78 % of the tile width; Home a fixed 56 dp
            // the SR look (owner 2026-12-07, shot 09): the picture is about 58 % of the tile width, so 48 dp
            val iconModifier = if (iconSize != null) Modifier.size(iconSize) else if (menu) Modifier.fillMaxWidth(MenuIconFraction).sizeIn(maxWidth = MenuIconMax).aspectRatio(1f) else Modifier.size(if (LocalSrManualLook.current) SrDim.TileIcon else AronLook.TileIcon)
            if (icon != null) Image(icon, contentDescription = null, modifier = iconModifier)
            else if (glyph != null) Box(iconModifier.clip(CircleShape).background(look.verticalBrush()), contentAlignment = Alignment.Center) {
                androidx.compose.material3.Icon(glyph, contentDescription = null, tint = Color.White, modifier = Modifier.fillMaxSize(0.55f))
            }
            else Box(iconModifier.clip(RoundedCornerShape(14.dp)).background(look.verticalBrush()))
            Spacer(Modifier.weight(1f).heightIn(min = 8.dp))
            TileLabel(label, labelColor ?: look.tileLabel, boldLabel)
        }
        if (badge > 0 || (showZeroBadge && badge == 0)) {
            val text = if (badge > 99) localizedDigits("99+") else localizedNumber(badge.toLong())
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .sizeIn(minWidth = 20.dp, minHeight = 20.dp)
                    .clip(CircleShape)
                    .background(look.badge)
                    .semantics { if (badgeDescription != null) contentDescription = badgeDescription },
                contentAlignment = Alignment.Center,
            ) { Text(text, style = lookStyle(srSp(SrType.Badge, 11f), bold = true, color = Color.White), modifier = Modifier.padding(horizontal = 4.dp)) }
        }
    }
}

/**
 * The tile label: semibold 14 sp (the reference's strong indigo strokes) on ONE line, shrinking to 11 sp to fit (`টাস্ক ডেলিগেশন`, `তথ্য পরিবর্তন করুন` at 360 dp); only a label that
 * still does not fit (large text) wraps at 11 sp, the tile growing with it. Measured through onTextLayout (no subcomposition: the grid asks for intrinsics).
 */
@Composable
private fun TileLabel(text: String, color: Color, bold: Boolean = false) {
    val manual = LocalSrManualLook.current
    var size by remember(text) { mutableFloatStateOf(if (manual) LabelMaxSr else LabelMax) }
    val wrap = size <= LabelMin
    Text(
        text,
        style = lookStyle(size.sp, color = color, align = TextAlign.Center, semibold = !manual, bold = bold), // shot 09: the vendor label is a light weight
        maxLines = if (wrap) Int.MAX_VALUE else 1,
        softWrap = wrap,
        modifier = Modifier.fillMaxWidth(),
        onTextLayout = { r -> if (!wrap && r.didOverflowWidth) size = (size - 0.5f).coerceAtLeast(LabelMin) },
    )
}

private const val LabelMax = 14f
private const val LabelMin = 11f
private const val LabelMaxSr = SrType.TileLabel

/** Tile corner radius: about 5 units on sr/home-1-tiles.webp and sr/outlet-menu.png (the 12 dp of the cards is too round here). */
private val TileRadius = 6.dp
private const val MenuIconFraction = 0.78f
private val MenuIconMax = 96.dp
private const val TileAspect = 1.15f

/** Grid gap of the Outlet-type menus (sr/outlet-menu.png: 17 units between tiles and at the edges): `AronTileGrid(gap = AronMenuGap)`. */
val AronMenuGap = 16.dp

/**
 * Columns of the tile grid: 4 on a phone (PARITY-SPEC s2.4), 3 when large text leaves less than 330 dp of "1x" width, 2 below 240
 * (font scale 2.0 on a 360 dp phone gives 180, so 2).
 */
fun aronTileColumns(widthDp: Float, fontScale: Float): Int {
    val effective = widthDp / fontScale.coerceAtLeast(1f)
    return when {
        effective >= 330f -> 4
        effective >= 240f -> 3
        else -> 2
    }
}

/**
 * The tile grid (PARITY-SPEC s2.4): [columns] or [aronTileColumns], every tile in a row as tall as the tallest. Not lazy: a Home has
 * at most about 16 tiles. Tiles are at least 1.15 x as tall as wide. [gap] 5 dp (Home, about 1.2 % of the width on the reference): four Bangla labels such as `টিউটোরিয়াল` fit one line at 360 dp; menus pass [AronMenuGap].
 * The [tile] lambda gets the modifier that sizes the cell; pass it to [AronTile].
 */
@Composable
fun <T> AronTileGrid(items: List<T>, modifier: Modifier = Modifier, columns: Int? = null, gap: Dp = 5.dp, rowGap: Dp = gap, tile: @Composable (T, Modifier) -> Unit) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val n = columns ?: aronTileColumns(maxWidth.value, fontScale)
        // tiles about 1.15 x as tall as wide (both references); taller when large text needs it
        val minTile = (maxWidth - gap * (n - 1)) / n * (if (LocalSrManualLook.current) SrDim.TileAspect else TileAspect)
        Column(verticalArrangement = Arrangement.spacedBy(rowGap)) {
            items.chunked(n).forEach { row ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    row.forEach { item -> tile(item, Modifier.weight(1f).fillMaxHeight().heightIn(min = minTile)) }
                    repeat(n - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/** Keeps a decorative node out of TalkBack (used for the silhouettes when the caller gives no description). */
internal fun Modifier.decorative(description: String?): Modifier =
    if (description == null) clearAndSetSemantics { } else semantics { contentDescription = description; role = Role.Image }
