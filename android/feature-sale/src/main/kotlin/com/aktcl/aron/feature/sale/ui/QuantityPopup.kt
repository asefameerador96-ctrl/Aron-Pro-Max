package com.aktcl.aron.feature.sale.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.aktcl.aron.core.ui.AronIcons
import com.aktcl.aron.core.ui.AronLook
import com.aktcl.aron.core.ui.LocalAronLook
import com.aktcl.aron.core.ui.aron.AronMinus
import com.aktcl.aron.core.ui.aron.AronPlus
import com.aktcl.aron.core.ui.aron.PackBadge
import com.aktcl.aron.core.ui.aron.PackshotImage
import com.aktcl.aron.core.ui.entryUnitLabel
import com.aktcl.aron.core.ui.localizedNumber
import com.aktcl.aron.feature.sale.R
import com.aktcl.aron.feature.sale.domain.QuickSteps
import com.aktcl.aron.feature.sale.domain.SaleSku
import com.aktcl.aron.feature.sale.domain.SkuStats

/** The manual's lavender box and amber stats panel (22); the stats ink on both ends of the amber is 7:1 or better (QuantityPopupContrastTest). */
internal val PopupTint = AronLook.LavenderPanel
internal val StatsTop = androidx.compose.ui.graphics.Color(0xFFFFC107)
internal val StatsBottom = androidx.compose.ui.graphics.Color(0xFFFFA000)
internal val StatsInk = androidx.compose.ui.graphics.Color(0xFF2B1700)

/**
 * The SR (Apsis) quantity dialog palette, shot 22: the lavender sheet #ECE6F0, the purple-to-red vertical panel, the orange ADS panel with white figures.
 * White on this orange is only about 1.7:1 at the top and 2.9:1 at the bottom, below the 7:1 the legacy panel above holds; the owner asked for the vendor's
 * tones, so they stay inside this SR-look-only palette (the legacy values and their test are untouched; Sunlight keeps the accessible panel).
 */
internal val SrSheet = androidx.compose.ui.graphics.Color(0xFFECE6F0)
internal val SrPanelTop = androidx.compose.ui.graphics.Color(0xFF4D1D95)
internal val SrPanelMid = androidx.compose.ui.graphics.Color(0xFF913270)
internal val SrPanelBottom = androidx.compose.ui.graphics.Color(0xFFD0484C)
internal val SrStatsTop = androidx.compose.ui.graphics.Color(0xFFFDB901)
internal val SrStatsBottom = androidx.compose.ui.graphics.Color(0xFFEE7F05)

object QtyPopupTags {
    const val POPUP = "qty_popup"
    const val FIELD = "qty_popup_field"
    const val SAVE = "qty_popup_save"
    const val CLOSE = "qty_popup_close"
    const val PREV = "qty_popup_prev"
    const val ADS = "qty_popup_ads"
    const val SDLW = "qty_popup_sdlw"
    fun plus(n: Long) = "qty_popup_plus_$n"
    fun minus(n: Long) = "qty_popup_minus_$n"
}

/**
 * The quantity popup (SR manual s8 / 22, D-SR-MAN-S4-05): the SKU's picture with its packs badge, a -/+ stepper around the typed quantity,
 * the quick buttons (n on the left, -n on the right, in the entry unit: packets, boxes or dozens, rule 5), the আগের দিন / ADS / SDLW
 * panel, and সংরক্ষণ. The quantity is edited locally and reaches the sale only on সংরক্ষণ, so the red close drops a half-typed number.
 * Quick buttons clamp to 0 and [MaxLineQty]; the figures are whole units, integer math only. Stats unknown or kept in another unit read "N/A".
 */
@Composable
fun QuantityPopup(sku: SaleSku, qty: Long, stats: SkuStats?, onSave: (Long) -> Unit, onClose: () -> Unit) {
    val look = LocalAronLook.current
    val c = com.aktcl.aron.core.ui.LocalAronColors.current
    val sr = com.aktcl.aron.core.ui.LocalSrManualLook.current && !c.sunlight
    var value by rememberSaveable { mutableLongStateOf(qty) }
    val unit = entryUnitLabel(sku.entryLabelKey)
    val name = skuDisplayName(sku)
    val step = sku.wholePackStep.toLong().coerceAtLeast(1L)
    var refused by rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    val usable = stats?.takeIf { it.unit == sku.entry.unit.wire }
    // an explicit 16 dp inset (not the platform width) so the box sits as the manual's does on every phone and in the goldens
    Dialog(onDismissRequest = onClose, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        // v941 phone against Apsis 22: the vendor box is 285 dp wide (570 px of 720), its rows tighter, and the cross sits over the top right corner, not in a row of its own
        Box(if (sr) Modifier.width(285.dp) else Modifier) {
        Column(
            (if (sr) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().padding(horizontal = 16.dp)).testTag(QtyPopupTags.POPUP).clip(RoundedCornerShape(if (sr) 20.dp else 24.dp)).background(if (c.sunlight) c.surfaceSolid else if (sr) SrSheet else PopupTint)
                .heightIn(max = 720.dp).verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(if (sr) PaddingValues(start = 11.dp, end = 11.dp, top = 24.dp, bottom = 12.dp) else PaddingValues(12.dp)),
            verticalArrangement = Arrangement.spacedBy(if (sr) 9.dp else 10.dp),
        ) {
            if (!sr) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Box(
                    Modifier.size(AronLook.Touch).clickable(role = Role.Button, onClick = onClose).testTag(QtyPopupTags.CLOSE),
                    contentAlignment = Alignment.Center,
                ) {
                    // the red circled cross of the manual
                    Icon(
                        AronIcons.Close, contentDescription = stringResource(R.string.qty_popup_close), tint = look.red,
                        modifier = Modifier.size(30.dp).border(2.dp, look.red, CircleShape).padding(4.dp),
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (sr) 5.dp else 8.dp)) {
                Box {
                    PackshotImage(sku.skuId.toString(), if (sr) Modifier.size(51.dp, 78.dp) else Modifier.size(64.dp, 56.dp), null, packCategoryOf(sku.categoryCode))
                    if (sku.packFactor > 1 && sku.entry.unit != com.aktcl.aron.rules.QtyUnit.PACK) PackBadge(localizedNumber(sku.packFactor.toLong()), Modifier.align(Alignment.BottomEnd))
                }
                Text(sku.code, color = look.purple, fontSize = (if (sr) 12f else 18f).sp, fontWeight = if (sr) FontWeight.Normal else FontWeight.Medium, maxLines = if (sr) 2 else Int.MAX_VALUE, softWrap = true, lineHeight = (if (sr) 14f else 22f).sp, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f)) // Apsis 22: one line, 13 sp
                AronMinus({ value = (value - step).coerceAtLeast(0) }, stringResource(R.string.sale_less) + ", " + name, enabled = value > 0)
                BasicTextField(
                    value = if (value == 0L) "" else value.toString(), // Latin digits in a typed field (G2)
                    onValueChange = { typed -> value = typed.filter(Char::isDigit).take(6).fold(0L) { a, ch -> a * 10 + Character.digit(ch, 10) }.coerceAtMost(MaxLineQty) },
                    singleLine = true, textStyle = androidx.compose.ui.text.TextStyle(fontSize = (if (sr) 22f else 22f).sp, fontWeight = if (sr) FontWeight.Normal else FontWeight.Bold, color = look.ink, textAlign = TextAlign.Center),
                    cursorBrush = SolidColor(look.purple), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.width(if (sr) 56.dp else 72.dp).heightIn(min = AronLook.Touch).testTag(QtyPopupTags.FIELD)
                        .semantics { contentDescription = name + ", " + unit },
                    decorationBox = { inner ->
                        // the underlined field of the manual
                        Box(
                            Modifier.fillMaxWidth().heightIn(min = AronLook.Touch)
                                .drawBehind { drawLine(look.ink.copy(alpha = 0.55f), androidx.compose.ui.geometry.Offset(0f, size.height - 4.dp.toPx()), androidx.compose.ui.geometry.Offset(size.width, size.height - 4.dp.toPx()), 1.5.dp.toPx()) },
                            contentAlignment = Alignment.Center,
                        ) { inner() }
                    },
                )
                AronPlus({ value = (value + step).coerceAtMost(MaxLineQty) }, stringResource(R.string.sale_more) + ", " + name, enabled = value < MaxLineQty)
            }
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(if (sr) 11.dp else 12.dp)).background(if (sr) Brush.verticalGradient(listOf(SrPanelTop, SrPanelMid, SrPanelBottom)) else Brush.verticalGradient(listOf(look.purple, look.red))).padding(if (sr) 10.dp else 10.dp),
                verticalArrangement = Arrangement.spacedBy(if (sr) 12.5.dp else 8.dp),
            ) {
                QuickSteps.forCategory(sku.categoryCode).forEach { n ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(if (sr) 11.dp else 10.dp)) {
                        QuickButton(if (sr) com.aktcl.aron.core.ui.localizedDigits(n.toString()) else localizedNumber(n), Modifier.weight(1f).testTag(QtyPopupTags.plus(n)), sr) { value = (value + n).coerceAtMost(MaxLineQty) }
                        QuickButton("-" + (if (sr) com.aktcl.aron.core.ui.localizedDigits(n.toString()) else localizedNumber(n)), Modifier.weight(1f).testTag(QtyPopupTags.minus(n)), sr) { value = (value - n).coerceAtLeast(0) }
                    }
                }
            }
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(if (sr) 14.dp else 12.dp)).background(if (c.sunlight) SolidColor(c.warningContainer) else if (sr) Brush.verticalGradient(listOf(SrStatsTop, SrStatsBottom)) else Brush.verticalGradient(listOf(StatsTop, StatsBottom))).padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val statInk = if (c.sunlight) c.warningOnContainer else if (sr) androidx.compose.ui.graphics.Color.White else StatsInk
                StatLine(statInk, stringResource(R.string.qty_stat_prev), usable?.previousDay?.let { localizedNumber(it) }, QtyPopupTags.PREV)
                StatLine(statInk, stringResource(R.string.qty_stat_ads), usable?.adsHundredths?.let { hundredths(it) }, QtyPopupTags.ADS)
                StatLine(statInk, stringResource(R.string.qty_stat_sdlw), usable?.sdlw?.let { localizedNumber(it) }, QtyPopupTags.SDLW)
            }
            if (refused) Text(stringResource(R.string.review_problem_not_whole_packs, step.toString()), color = look.red, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            // the kit's primary button pairs its own ink with its fill in every look (Sunlight included)
            com.aktcl.aron.core.ui.aron.AronPrimaryButton(
                stringResource(R.string.qty_popup_save), { if (value % step != 0L) refused = true else onSave(value) }, Modifier.align(Alignment.CenterHorizontally).widthIn(min = if (sr) 144.dp else 200.dp).testTag(QtyPopupTags.SAVE),
                glyph = com.aktcl.aron.core.ui.aron.ButtonGlyph.Save,
            )
        }
        if (sr) Box(
            Modifier.align(Alignment.TopEnd).padding(top = 3.dp, end = 3.dp).size(40.dp).clickable(role = Role.Button, onClick = onClose).testTag(QtyPopupTags.CLOSE),
            contentAlignment = Alignment.Center,
        ) {
            Icon(AronIcons.Close, contentDescription = stringResource(R.string.qty_popup_close), tint = look.red, modifier = Modifier.size(16.dp).border(1.dp, look.red, CircleShape).padding(3.dp))
        }
        }
    }
}

@Composable
private fun QuickButton(label: String, modifier: Modifier, sr: Boolean, onClick: () -> Unit) {
    // Apsis shot 22: white cells 116 x 28 dp (x 1.14), radius 6, black regular figures at 15 sp
    Box(
        modifier.heightIn(min = if (sr) 28.dp else AronLook.Touch).clip(RoundedCornerShape(if (sr) 6.dp else 8.dp)).background(LocalAronLook.current.card).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(label, color = if (sr) androidx.compose.ui.graphics.Color(0xFF222222) else LocalAronLook.current.purple, fontSize = (if (sr) 15f else 18f).sp, fontWeight = if (sr) FontWeight.Normal else FontWeight.Bold) }
}

@Composable
private fun StatLine(ink: androidx.compose.ui.graphics.Color, label: String, value: String?, tag: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = ink, fontSize = (if (com.aktcl.aron.core.ui.LocalSrManualLook.current) 15f else 16f).sp, fontWeight = if (com.aktcl.aron.core.ui.LocalSrManualLook.current) FontWeight.Normal else FontWeight.Medium)
        Text(value ?: stringResource(R.string.qty_stat_na), color = ink, fontSize = (if (com.aktcl.aron.core.ui.LocalSrManualLook.current) 15f else 16f).sp, fontWeight = if (com.aktcl.aron.core.ui.LocalSrManualLook.current) FontWeight.Normal else FontWeight.Bold, modifier = Modifier.testTag(tag))
    }
}

/** `3.33` for 333, in the language's digits: integer division and remainder only. */
@Composable
internal fun hundredths(h: Long): String = localizedNumber(h / 100) + "." + (h % 100).toString().padStart(2, '0').let { com.aktcl.aron.core.ui.localizedDigits(it) }
