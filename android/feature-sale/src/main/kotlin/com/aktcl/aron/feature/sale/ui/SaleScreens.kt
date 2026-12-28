package com.aktcl.aron.feature.sale.ui

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.sp
import com.aktcl.aron.core.ui.LocalAronLook
import com.aktcl.aron.core.ui.aron.AronInfoCard
import com.aktcl.aron.core.ui.aron.AronListRow
import com.aktcl.aron.core.ui.aron.AronPrimaryButton
import com.aktcl.aron.core.ui.aron.AronSwitchRow
import com.aktcl.aron.core.ui.aron.ButtonGlyph
import com.aktcl.aron.core.ui.aron.PackCard
import com.aktcl.aron.core.ui.aron.PackCategory
import com.aktcl.aron.core.ui.aron.RetailerPickerField
import androidx.compose.ui.graphics.Brush
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.widthIn
import com.aktcl.aron.core.ui.AronLook
import com.aktcl.aron.core.ui.aron.PackListHeader
import com.aktcl.aron.core.ui.aron.SummaryRow
import com.aktcl.aron.core.ui.aron.SummaryTable
import com.aktcl.aron.core.ui.aron.SummaryTotal
import com.aktcl.aron.core.ui.aron.TotalsLine
import com.aktcl.aron.core.ui.aron.barBrush
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.aktcl.aron.core.common.AppLanguage
import com.aktcl.aron.core.ui.AronBanner
import com.aktcl.aron.core.ui.AronBarAction
import com.aktcl.aron.core.ui.AronBottomBar
import com.aktcl.aron.core.ui.AronCard
import com.aktcl.aron.core.ui.AronConfirmDialog
import com.aktcl.aron.core.ui.AronEasing
import com.aktcl.aron.core.ui.AronEmptyState
import com.aktcl.aron.core.ui.AronIcons
import com.aktcl.aron.core.ui.AronStepper
import com.aktcl.aron.core.ui.AronTextButton
import com.aktcl.aron.core.ui.AronTokens
import com.aktcl.aron.core.ui.BannerKind
import com.aktcl.aron.core.ui.GlassTier
import com.aktcl.aron.core.ui.LocalAppLanguage
import com.aktcl.aron.core.ui.LocalAronColors
import com.aktcl.aron.core.ui.LocalGlassTier
import com.aktcl.aron.core.ui.LocalReducedMotion
import com.aktcl.aron.core.ui.MoneyText
import com.aktcl.aron.core.ui.RowPosition
import com.aktcl.aron.core.ui.entryUnitLabel
import com.aktcl.aron.core.ui.localizedDigits
import com.aktcl.aron.core.ui.localizedNumber
import com.aktcl.aron.feature.sale.R
import com.aktcl.aron.feature.sale.domain.ReviewLine
import com.aktcl.aron.feature.sale.domain.ReviewProblem
import com.aktcl.aron.feature.sale.domain.SaleReview
import com.aktcl.aron.feature.sale.domain.SaleSku
import com.aktcl.aron.rules.EntrySpec
import com.aktcl.aron.rules.Formats
import com.aktcl.aron.rules.Money
import com.aktcl.aron.rules.QtyUnit
import com.aktcl.aron.rules.UiLocale
import com.aktcl.aron.rules.SignPosition

/** Money in the current language's digits: `1,234.50 ৳` (docs/24 s7.1; the lead's ruling puts the sign after the amount). */
@Composable
fun money(mtk: Long, decimals: Int = 2): String =
    Formats.money(mtk, if (LocalAppLanguage.current == AppLanguage.BN) UiLocale.BN else UiLocale.EN, decimals)

/** Money without its sign, for the dense columns whose header carries `(৳)` (screens-sr s0). */
@Composable
internal fun moneyBare(mtk: Long, decimals: Int = 2): String =
    Formats.digits(Money.formatTaka(mtk, decimals), if (LocalAppLanguage.current == AppLanguage.BN) UiLocale.BN else UiLocale.EN)

@Composable
internal fun unitLabel(unit: String): String = if (com.aktcl.aron.core.ui.LocalSrManualLook.current) "" else when (unit) {
    QtyUnit.PIECE.wire -> stringResource(R.string.sale_unit_piece)
    QtyUnit.DOZEN.wire -> stringResource(R.string.sale_unit_dozen)
    QtyUnit.PACK.wire -> stringResource(R.string.sale_unit_pack)
    else -> stringResource(R.string.sale_unit_stick)
}

@Composable
internal fun categoryLabel(code: String): String = when (code) {
    "cigarette" -> stringResource(R.string.sale_cat_cigarette)
    "bidi" -> stringResource(R.string.sale_cat_bidi)
    "lighter" -> stringResource(R.string.sale_cat_lighter)
    "match" -> stringResource(R.string.sale_cat_match)
    else -> code
}

/** The order of the category groups (screens-sr s7): cigarette, bidi, lighter, match, then anything else. */
internal fun categoryRank(code: String): Int = when (code) { "cigarette" -> 0; "bidi" -> 1; "lighter" -> 2; "match" -> 3; else -> 4 }

@Composable
internal fun skuDisplayName(sku: SaleSku): String = if (LocalAppLanguage.current == AppLanguage.BN) (sku.nameBn ?: sku.name) else sku.name

/** The flat row paint of a long list (android-glass s6.3), with the `accent.container` fill of an expanded SKU row. */
@Composable
internal fun Modifier.flatRow(position: RowPosition, selected: Boolean = false): Modifier {
    val c = LocalAronColors.current
    val solid = LocalGlassTier.current == GlassTier.C || c.sunlight
    val r = AronTokens.Radius.Card
    val shape = when (position) {
        RowPosition.Only -> RoundedCornerShape(r)
        RowPosition.First -> RoundedCornerShape(topStart = r, topEnd = r)
        RowPosition.Last -> RoundedCornerShape(bottomStart = r, bottomEnd = r)
        RowPosition.Middle -> RoundedCornerShape(0.dp)
    }
    val fill = if (selected) c.accentContainer else if (solid) c.surfaceSolid else c.surfaceField
    return background(fill, shape)
}

internal fun positionOf(index: Int, size: Int): RowPosition = when {
    size == 1 -> RowPosition.Only
    index == 0 -> RowPosition.First
    index == size - 1 -> RowPosition.Last
    else -> RowPosition.Middle
}

/** The 48 dp thumbnail slot: no pack image is bundled yet, so an `accent.container` disc carries the SKU's initial (decorative). */
@Composable
internal fun SkuThumb(name: String) {
    val c = LocalAronColors.current
    val fill = c.accentContainer
    Box(
        Modifier.size(AronTokens.Touch.Min).drawBehind { drawRoundRect(fill, cornerRadius = CornerRadius(AronTokens.Radius.Chip.toPx())) }.clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) {
        Text(name.trim().take(1).uppercase(), style = MaterialTheme.typography.titleMedium, color = c.accentOnContainer)
    }
}

/** A dock chip (android-glass s6.17): 40 dp visual in a 48 dp hit area, opaque `surface.solid.raised`, selected = `accent.container` with the ring and a check. */
@Composable
internal fun DockChip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, icon: androidx.compose.ui.graphics.vector.ImageVector? = null) {
    val c = LocalAronColors.current
    val fill = if (selected) c.accentContainer else c.surfaceSolidRaised
    val edge = if (selected) c.accent else c.borderDivider
    val ink = if (selected) c.accentOnContainer else c.textPrimary
    val stroke = if (c.sunlight) AronTokens.Stroke.SunlightHairline else if (selected) AronTokens.Stroke.Strong else AronTokens.Stroke.Hairline
    Box(
        modifier
            .heightIn(min = AronTokens.Touch.Min)
            .clip(RoundedCornerShape(AronTokens.Radius.Chip + AronTokens.Space.Xs))
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(vertical = AronTokens.Space.Xs),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .heightIn(min = 40.dp)
                .drawWithCache {
                    // the ring and the stroke style are built once per size, not on every draw of a scrolling dock
                    val r = CornerRadius(AronTokens.Radius.Chip.toPx()); val w = stroke.toPx(); val edgeStyle = Stroke(w)
                    val inner = CornerRadius(r.x - w / 2); val edgeSize = Size(size.width - w, size.height - w); val edgeAt = Offset(w / 2, w / 2)
                    onDrawBehind {
                        drawRoundRect(fill, cornerRadius = r)
                        drawRoundRect(edge, edgeAt, edgeSize, inner, style = edgeStyle)
                    }
                }
                .padding(horizontal = AronTokens.Space.M),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.Xs),
        ) {
            if (selected) Icon(AronIcons.Check, contentDescription = null, tint = ink, modifier = Modifier.size(AronTokens.Space.L))
            else if (icon != null) Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(AronTokens.Size.IconSmall))
            Text(label, style = MaterialTheme.typography.labelMedium, color = ink, maxLines = 1)
        }
    }
}

/** Test tags of the sale screens. */
object SaleTags { const val COLLECT_DRP = "sale_collect_drp"; const val QC_ONLY = "sale_qc_only"; const val STOCK_FIRST = "sale_stock_first"; const val PRINT_LATER = "sale_print_later"; const val NOTICE = "sale_notice" }

/**
 * Sale, step 2: the product list (F-SR-023, sr/stock.webp layout with the sale quantity). One kit [PackCard] per SKU: packshot with the
 * packs badge, the SKU name, the red minus, the underlined sale quantity (tap to type), the purple plus and the stock figure; under it
 * the "price / unit · in stock" caption (the unit and price stay visible on every row), and, once a quantity is entered, the packs
 * equivalent with the line total and the stock stop (the quantity cannot go above what is held, D-OWNER-PREREQ-01 rule 2). Quantities are in the SKU's own unit.
 * A filter row (search, All, one pill per category) leads the list. The purple bottom panel carries the running total and the
 * gradient Proceed button. Stateless: the caller owns the quantities ([SaleFlow]) and passes the current review.
 */
@Composable
fun SaleEntryScreen(
    skus: List<SaleSku>,
    review: SaleReview?,
    qtyOf: (Long) -> Long,
    onQuantity: (skuId: Long, qty: Long) -> Unit,
    onReview: () -> Unit,
    onZeroSaleConfirmed: () -> Unit,
    modifier: Modifier = Modifier,
    /** SKUs sold to this outlet in the last 7 local days: listed first as a jump aid, no pre-filled quantity. */
    recentSkuIds: Set<Long> = emptySet(),
    onPreviousSales: (() -> Unit)? = null,
    /** Product QC with no sale lines (D-18): offered only while the memo has no line; null hides it (AMO, tests). */
    onQcOnly: (() -> Unit)? = null,
    /** The retailer of this visit as `name (code-phone-cluster)`: the pill at the top of the list (sr/sale-select.png, the manual's SR-S-32). */
    retailerLabel: String? = null,
    /** Text of the previous-sales button when the host wants its own (the AMO's "বিক্রয় ইতিহাস"); null keeps the SR wording. */
    historyLabel: String? = null,
    /**
     * The SR's zero-sale reason picker (screenshot 32, D-SR-MAN-S4-03): non-null makes "yes" on the zero-sale question open the four-reason
     * dialog and report the choice here instead of calling [onZeroSaleConfirmed]; null (AMO, tests) keeps the one-step confirm.
     */
    onZeroSaleReason: ((com.aktcl.aron.feature.sale.domain.ZeroSaleReason) -> Unit)? = null,
    /**
     * The SR's quantity popup (manual s8 / 22, D-SR-MAN-S4-05): true makes a tap on a SKU's picture or code open [QuantityPopup] with the quick
     * buttons and the আগের দিন / ADS / SDLW figures from [skuStats]; the inline stepper stays for fast edits. False (AMO, tests) is unchanged.
     */
    quantityPopup: Boolean = false,
    skuStats: Map<Long, com.aktcl.aron.feature.sale.domain.SkuStats> = emptyMap(),
    /** The way to the Stock screen from the one "add today's stock first" banner; null (tests) shows the banner without the button. */
    onOpenStock: (() -> Unit)? = null,
    /** The AMO host's header card (owner screenshots 23 and 24: shop icon, "রুট:" and "খুচরা বিক্রেতাঃ" lines); non-null replaces the retailer pill. SR passes null. */
    headerCard: (@Composable () -> Unit)? = null,
    /** The AMO host (D-PAR-AMO-07): the old SKU card with the rate / discount / stock column and the round badge. SR passes false and keeps the PackCard. */
    amoSkuCard: Boolean = false,
    /** The amber "Collect DRP Discount" button of the vendor's cart bar (manual 20, 33): opens the slide step; null hides it (AMO, tests, no SKU with an offer). */
    onCollectDrp: (() -> Unit)? = null,
    /** The SR list header (Apsis 20, 22): the outlet bar, the letter bar and the pills scroll with the list; non-null replaces the retailer pill. */
    srListHeader: (@Composable () -> Unit)? = null,
) {
    val look = LocalAronLook.current
    var askZero by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var askReason by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var popupSkuId by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<Long?>(null) }
    val lines = review?.lines.orEmpty().associateBy { it.sku.skuId }
    // a recent SKU is listed first, once: it leaves its category order (one row, one control set, per SKU); the list has no filter row
    val ordered = skus.sortedWith(compareBy({ it.skuId !in recentSkuIds }, { categoryRank(it.categoryCode) }))
    val hasLines = review?.lines?.isNotEmpty() == true
    // the free reward packs of the draft come out of the same stock as the line: the row's stop and its words use the net figure, as SaleFlow.setQuantity does
    val rewardBySku = review?.drp.orEmpty().groupBy { it.skuId }.mapValues { (_, r) -> r.sumOf { it.rewardQtyBase } }
    Column(modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxWidth()) {
            // the AMO reference (owner screenshot amo/24 left): the header card sits on a grey band under the bar
            if (headerCard != null) { if (amoSkuCard && !look.sunlight) Box(Modifier.fillMaxWidth().background(Color(0xFFDCDCDF)).padding(bottom = AronTokens.Space.S)) { headerCard() } else headerCard() }
            else if (retailerLabel != null && srListHeader == null) RetailerPickerField(value = retailerLabel, placeholder = "", onClick = {}, modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = AronTokens.Space.S), softCorners = quantityPopup)
            if (onPreviousSales != null) GreenButton(historyLabel ?: stringResource(R.string.sale_history), onPreviousSales, Modifier.padding(horizontal = 12.dp, vertical = AronTokens.Space.S), outlined = amoSkuCard)
            // field finding 2026-12-06: the link used to vanish at the first quantity and every row jumped up ~96 px under the rep's thumb, so
            // the next tap hit the wrong row; the room stays (an empty spacer of the link's height), only the link goes
            if (onQcOnly != null && skus.isNotEmpty() && !quantityPopup) { // the SR (popup mode) has no QC link here: Apsis 21 shows none
                if (!hasLines) LinkText(stringResource(R.string.sale_qc_only), onQcOnly, Modifier.testTag(SaleTags.QC_ONLY))
                else Spacer(Modifier.height(48.dp))
            }
            when {
                skus.isEmpty() || review == null -> AronEmptyState(stringResource(R.string.sale_empty), icon = AronIcons.Sale)
                else -> {
                    // no stock at all today: ONE banner with the way to the Stock screen; the rows stay quiet (a "No stock of X" line on every row is noise)
                    // Pass 6: Apsis has no such banner on the sale list (the quantity pop-up refuses a quantity above the stock where it is typed), so the SR look shows none
                    if (srListHeader == null && skus.all { it.stockBase <= 0L }) {
                        AronBanner(
                            stringResource(R.string.sale_stock_first), Modifier.padding(horizontal = 12.dp, vertical = AronTokens.Space.S).testTag(SaleTags.STOCK_FIRST), kind = BannerKind.Warning,
                            actionLabel = onOpenStock?.let { stringResource(R.string.sale_stock_first_action) }, onAction = onOpenStock,
                        )
                    }
                    // the AMO reference (owner screenshot amo/24) has no SKU / Sale / Stock column heading above the cards; the SR keeps it
                    if (!amoSkuCard && srListHeader == null) PackListHeader(
                        sku = stringResource(R.string.sale_col_sku), quantity = stringResource(R.string.sale_col_sale), stock = stringResource(R.string.sale_col_stock),
                    )
                    LazyColumn(
                        Modifier.weight(1f),
                        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (srListHeader != null) {
                            item(key = "sr_list_header", contentType = "srhdr") { srListHeader() }
                            item(key = "sr_list_cols", contentType = "srcols") { PackListHeader(sku = stringResource(R.string.sale_col_sku), quantity = stringResource(R.string.sale_col_sale), stock = stringResource(R.string.sale_col_stock)) }
                        }
                        items(ordered, key = { it.skuId }, contentType = { "sku" }) { sku -> SaleSkuRow(sku, qtyOf(sku.skuId), lines[sku.skuId], onQuantity, rewardBase = rewardBySku[sku.skuId] ?: 0L, onOpen = if (quantityPopup) ({ popupSkuId = sku.skuId }) else null, amoCard = amoSkuCard) }
                    }
                }
            }
        }
        // the single purple footer row of the manual (SR-S-32): the cart, the running total and the Proceed button beside it
        // AMO (owner screenshot amo/24 left): the bar is a blue-to-purple ramp (the look's panel ramp) and Proceed is a green gradient button
        val amoRamp = amoSkuCard && look.panelTop != null && look.panelBottom != null
        // The vendor's amber button (manual 20) has a row of its own on the purple panel: beside the total and Proceed it squeezed both on a 360 dp phone.
        if (onCollectDrp != null) androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().background(look.panel).padding(start = 12.dp, end = 12.dp, top = 10.dp)) {
            com.aktcl.aron.core.ui.aron.AronSolidButton(
                stringResource(R.string.sale_collect_drp), onCollectDrp, Modifier.fillMaxWidth().testTag(SaleTags.COLLECT_DRP), tone = com.aktcl.aron.core.ui.aron.SolidTone.Amber,
            )
        }
        Row(
            Modifier.fillMaxWidth().background(if (amoRamp) Brush.verticalGradient(listOf(look.panelTop!!, look.panelBottom!!)) else SolidColor(look.panel)).windowInsetsPadding(WindowInsets.navigationBars).padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(if (com.aktcl.aron.core.ui.LocalSrManualLook.current) AronIcons.CartOutline else AronIcons.Sale, contentDescription = null, tint = look.onPanel, modifier = Modifier.size(28.dp))
            MoneyText(moneyBare(review?.totals?.grossMtk ?: 0), style = MaterialTheme.typography.headlineMedium, color = look.onPanel, modifier = Modifier.weight(1f))
            if (amoRamp) AmoGreenButton(stringResource(R.string.sale_review), { if (hasLines) onReview() else askZero = true }, Modifier.widthIn(min = 140.dp), glyph = ButtonGlyph.Arrow)
            else AronPrimaryButton(
                stringResource(R.string.sale_review), onClick = { if (hasLines) onReview() else askZero = true },
                modifier = Modifier.widthIn(min = 140.dp), glyph = ButtonGlyph.Arrow,
            )
        }
    }
    if (askZero) {
        AronConfirmDialog(
            stringResource(R.string.sale_zero_confirm_title), stringResource(R.string.sale_zero_confirm_message),
            stringResource(R.string.sale_yes), stringResource(R.string.sale_no),
            onConfirm = { askZero = false; if (onZeroSaleReason != null) askReason = true else onZeroSaleConfirmed() }, onDismiss = { askZero = false },
            manual = onZeroSaleReason != null || quantityPopup, // the SR's box of the manual (32); the AMO keeps the plain kit dialog
        )
    }
    popupSkuId?.let { id ->
        skus.firstOrNull { it.skuId == id }?.let { sku ->
            QuantityPopup(sku, qtyOf(id), skuStats[id], onSave = { q -> onQuantity(id, q.coerceIn(0L, MaxLineQty)); popupSkuId = null }, onClose = { popupSkuId = null })
        } ?: run { popupSkuId = null }
    }
    if (askReason && onZeroSaleReason != null) ZeroSaleReasonDialog(onChosen = { askReason = false; onZeroSaleReason(it) }, onCancel = { askReason = false })
}

/**
 * The AMO green gradient button (owner screenshots amo/24: Proceed and Print): a deep green to a lighter green, both held at 4.5:1 or more
 * under the white label (the screenshot's brighter greens would not); Sunlight keeps the look's solid primary.
 */
@Composable
internal fun AmoGreenButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, glyph: ButtonGlyph? = null) {
    val look = LocalAronLook.current
    if (look.sunlight || !enabled) { AronPrimaryButton(text, onClick, modifier, enabled = enabled, glyph = glyph); return }
    val shape = RoundedCornerShape(AronLook.ButtonRadius)
    Box(
        modifier.heightIn(min = AronLook.ButtonHeight).clip(shape).background(Brush.horizontalGradient(listOf(Color(0xFF00642F), Color(0xFF2B7F2E)))).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        when (glyph) {
            ButtonGlyph.Print -> Icon(AronIcons.Print, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp)).also { Spacer(Modifier.width(8.dp)) }
            else -> Unit
        }
        Text(text, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        if (glyph == ButtonGlyph.Arrow) { Spacer(Modifier.width(6.dp)); Text("\u2192", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold) }
    } }
}

/** The full-width green button of the manual (SR-S-32: "পূর্বের সেল ডাটা দেখুন", a history glyph and the label). */
@Composable
private fun GreenButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, outlined: Boolean = false) {
    val look = LocalAronLook.current
    val shape = RoundedCornerShape(AronLook.ButtonRadius)
    // the AMO screen (owner screenshot amo/24): a pale green fill, a green outline and dark text; the SR manual's button stays solid
    val pale = outlined && !look.sunlight
    val ink = if (pale) look.ink else Color.White
    Row(
        modifier.fillMaxWidth().heightIn(min = AronLook.ButtonHeight).clip(shape)
            .background(if (look.sunlight) SolidColor(look.purple) else if (pale) SolidColor(Color(0xFFDDEFE3)) else Brush.horizontalGradient(listOf(Color(0xFF00A650), Color(0xFF5CBB8A))))
            .then(if (pale) Modifier.border(1.dp, Color(0xFF00A650), shape) else Modifier)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        Icon(AronIcons.Clock, contentDescription = null, tint = ink, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, color = ink, fontSize = 17.sp, fontWeight = FontWeight.Medium)
    }
}

/** A purple underlined text link of the list header (previous sales, QC only); 48 dp tall. */
@Composable
private fun LinkText(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val look = LocalAronLook.current
    Box(modifier.heightIn(min = 48.dp).padding(horizontal = 16.dp).clickable(role = Role.Button, onClick = onClick), contentAlignment = Alignment.CenterStart) {
        Text(label, color = look.purple, fontSize = 15.sp, textDecoration = TextDecoration.Underline)
    }
}

/** One tap on the row's plus: up to the next whole [step], and never above what the bag allows ([max]); the same quantity when no whole step is left. */
internal fun stepUp(qty: Long, step: Long, max: Long): Long = (qty - qty % step + step).let { if (it <= max) it else qty }

/** One tap on the row's minus: down to the previous whole [step], never below zero. */
internal fun stepDown(qty: Long, step: Long): Long = (if (qty % step != 0L) qty - qty % step else qty - step).coerceAtLeast(0L)

/**
 * One SKU row: the kit [PackCard] plus its caption. The packs badge is the packs equivalent of the quantity (read-only, Q-UI-11).
 * Each control carries its own TalkBack label with the SKU name (minus, the quantity field, plus).
 */
@Composable
private fun SaleSkuRow(sku: SaleSku, qty: Long, line: ReviewLine?, onQuantity: (Long, Long) -> Unit, rewardBase: Long = 0L, onOpen: (() -> Unit)? = null, amoCard: Boolean = false) {
    val look = LocalAronLook.current
    val unit = entryUnitLabel(sku.entryLabelKey)
    val name = skuDisplayName(sku)
    val entry = sku.entry
    // hard stop at line entry (D-OWNER-PREREQ-01 rule 2): the quantity cannot go above what is held, in this SKU's entry unit
    val freeBase = (sku.stockBase - rewardBase).coerceAtLeast(0L) // held less the SKU's own reward packs (the same figure SaleFlow.setQuantity stops at)
    val max = minOf(MaxLineQty, entry.fromBase(freeBase))
    // the row's minus and plus move by whole packs where the SR enters sticks or pieces, as the popup's and Stock's do (1 everywhere else)
    val step = sku.wholePackStep.toLong().coerceAtLeast(1L)
    Column {
        // the label is the hyphenated SKU code on one line (sr/stock.webp); nothing is printed between the cards
        if (amoCard) AmoSkuCard(
            skuId = sku.skuId, code = sku.code,
            caption = sku.entryPriceMtk?.let { stringResource(R.string.sale_price_per_unit, moneyBare(it, if (it % 10L == 0L) 2 else 3), unit) },
            quantity = localizedNumber(qty), onQuantityChange = { onQuantity(sku.skuId, parseQty(it).coerceIn(0L, max)) },
            onMinus = { onQuantity(sku.skuId, (qty - 1).coerceAtLeast(0)) }, onPlus = { onQuantity(sku.skuId, (qty + 1).coerceAtMost(max)) },
            rate = sku.entryPriceMtk?.let { moneyBare(it, if (it % 10L == 0L) 2 else 3) },
            discount = stringResource(R.string.sale_amo_percent, localizedNumber(0L)), // programme discounts are deferred (docs/27): zero, never an invented figure
            stock = entryStockText(entry, sku.stockBase), // the figure the stock gate uses
            badge = localizedNumber(line?.packBadge?.first?.toLong() ?: 0L),
            minusLabel = stringResource(R.string.sale_less) + ", " + name, plusLabel = stringResource(R.string.sale_more) + ", " + name,
            quantityLabel = stringResource(R.string.sale_qty_a11y, localizedNumber(qty), unit) + ", " + name,
            category = packCategoryOf(sku.categoryCode), minusEnabled = qty > 0, plusEnabled = qty < max,
            rateLabel = stringResource(R.string.sale_amo_rate), discountLabel = stringResource(R.string.sale_amo_discount), stockLabel = stringResource(R.string.sale_col_stock),
        ) else PackCard(
            skuId = sku.skuId.toString(), skuCode = sku.code,
            quantity = localizedNumber(qty), onQuantityChange = { onQuantity(sku.skuId, parseQty(it).coerceIn(0L, max)) },
            onMinus = { onQuantity(sku.skuId, stepDown(qty, step)) }, onPlus = { onQuantity(sku.skuId, stepUp(qty, step, max)) },
            stock = entryStockText(entry, freeBase),
            caption = if (onOpen != null) null else sku.entryPriceMtk?.let { stringResource(R.string.sale_price_per_unit, moneyBare(it, if (it % 10L == 0L) 2 else 3), unit) },
            minusLabel = stringResource(R.string.sale_less) + ", " + name, plusLabel = stringResource(R.string.sale_more) + ", " + name,
            quantityLabel = stringResource(R.string.sale_qty_a11y, localizedNumber(qty), unit) + ", " + name,
            packBadge = line?.takeIf { entry.unit != QtyUnit.PACK && sku.packFactor > 1 && it.packBadge.first > 0 }?.let { localizedNumber(it.packBadge.first.toLong()) },
            category = packCategoryOf(sku.categoryCode),
            minusEnabled = qty > 0, plusEnabled = stepUp(qty, step, max) > qty, onOpen = onOpen,
        )
        // the stock stop is said in words, not only by a dead plus: how many are held, or that none are (rule 2)
        // a SKU with nothing held says nothing here: the screen's one banner says "add today's stock first"
        if (qty > 0L && stepUp(qty, step, max) <= qty) {
            val held = entryStockText(entry, freeBase)
            Text(
                localizedDigits(stringResource(R.string.sale_stock_warning, held, name, unit)),
                color = if (line?.exceedsStock == true) look.red else look.inkMuted, fontSize = 13.sp,
                modifier = Modifier.padding(start = 16.dp, top = 4.dp, end = 16.dp),
            )
        }
    }
}

/** `5 packets (70 sticks)`: the category subtotal in its entry unit with the base figure in brackets (no brackets when they are the same unit). */
@Composable
internal fun subtotalQty(sub: com.aktcl.aron.feature.sale.domain.CategorySubtotal, sku: SaleSku): String {
    val main = stringResource(R.string.review_qty_unit, localizedNumber(sub.qtyEntered), entryUnitLabel(sku.entryLabelKey))
    val baseKey = com.aktcl.aron.rules.EntryUnits.baseLabelKey(sku.categoryCode)
    return if (sku.entryLabelKey == baseKey) main else main + " (" + localizedNumber(sub.qtyBase) + " " + entryUnitLabel(baseKey) + ")"
}

/** Stock in the entry unit, e.g. `12`; stock that is not a whole number of entry units (older rows) appends `+n` base units. */
@Composable
private fun entryStockText(entry: EntrySpec, stockBase: Long): String {
    val whole = entry.fromBase(stockBase); val rest = entry.remainderBase(stockBase)
    return localizedNumber(whole) + com.aktcl.aron.core.ui.remSuffix(rest)
}

/** Typed digits (Latin or Bangla) to a quantity; empty reads as zero. */
private fun parseQty(text: String): Long =
    text.filter(Char::isDigit).fold(0L) { acc, ch -> (acc * 10 + Character.digit(ch, 10)).coerceAtMost(MaxLineQty) }

/** The kit's pack category of a category code (the colour of the neutral silhouette when no packshot is cached). */
internal fun packCategoryOf(code: String): PackCategory = when (code) {
    "bidi" -> PackCategory.Bidi
    "lighter" -> PackCategory.Lighter
    "match" -> PackCategory.Match
    else -> PackCategory.Cigarette
}

/** The stepper's ceiling per line (unchanged rule). */
internal const val MaxLineQty = 999_999L

/** Scroll movement under this many pixels does not flip the dock (a finger resting on the list). */
private const val ScrollSlackPx = 4

/**
 * Sale, step 3: the review (নিরীক্ষণ, sr/summary.png table layout): the lines in the kit [SummaryTable] (SKU name over its unit,
 * quantity, value; a purple subtotal row per category; the totals block with gross, every non-zero deduction with a true minus,
 * paid and due on credit, and the net), the credit switch, the QC and Slide rows, the "print later" caption and, docked at the
 * bottom, the purple net panel with the gradient Print button (the commit; the printer never disables it). [onSave] is Print: the
 * host's save-and-print flow asks its confirmation and commits on Yes.
 */
@Composable
fun ReviewScreen(
    review: SaleReview,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
    /** The review header, one line per row: `Outlet (code)`, `Route: …`, `Cluster: …` (newline separated), when the host knows it. */
    outletLine: String? = null,
    onCreditToggle: ((Boolean) -> Unit)? = null,
    onQc: (() -> Unit)? = null,
    onSlide: (() -> Unit)? = null,
    /** The AMO host (screenshot 24): the print-later note is the white info card with the dark "i" instead of a plain grey line. SR keeps the line. */
    printLaterCard: Boolean = false,
    /** The AMO host (screenshots 24, 25; D-PAR-AMO-09): a Quantity line above the grand total, counted PER UNIT KIND (packets, dozens, boxes), never one mixed number. */
    totalsQuantity: Boolean = false,
    /** The AMO host (owner screenshot amo/24 right): the old single-table review with the side-by-side QC and Print buttons ([AmoReviewScreen]). SR passes false. */
    amoReview: Boolean = false,
    /** SR (Apsis 32): the info card "you can print later from the Memo section" shows while no printer is connected and is hidden when one is. */
    printLaterNoPrinter: Boolean = false,
) {
    val look = LocalAronLook.current
    val t = review.totals
    if (amoReview) { AmoReviewScreen(review, onSave, modifier, outletLine, onCreditToggle, onQc, onSlide, if (totalsQuantity) perUnitKindQuantity(review) else null); return }
    Column(modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = AronTokens.Space.S),
            verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M),
        ) {
            // the review header of the manual (SR-S-33): the outlet with its code, then the route and the cluster on their own lines
            // Apsis 24: the outlet line in regular weight, route and cluster grey and tight under it
            Column(Modifier.fillMaxWidth()) {
                outletLine?.lines()?.filter { it.isNotBlank() }?.forEachIndexed { i, l ->
                    Text(l, color = if (i == 0) look.ink else Color(0xFF757575), fontSize = if (i == 0) 15.sp else 12.sp, fontWeight = FontWeight.Normal)
                }
            }
            // M1 / M2: the rep is told when an edit changed the discount, or when the offers could not be applied to this outlet
            if (review.discountChanged) Text(stringResource(R.string.review_discount_changed), color = look.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            if (review.offersNotApplied) Text(stringResource(R.string.review_offers_not_applied), color = look.ink, fontSize = 14.sp)
            val byCategory = review.lines.groupBy { it.sku.categoryCode to it.sku.entryLabelKey }.toList().sortedWith(compareBy({ categoryRank(it.first.first) }, { it.first.second }))
            // the net is printed once, at the bottom of the table card (the Summary reference); the Print button sits on the grey page
            val totals = buildList {
                if (totalsQuantity) perUnitKindQuantity(review)?.let { add(SummaryTotal(stringResource(R.string.review_total_qty), it)) }
                add(SummaryTotal(stringResource(R.string.review_gross), moneyGlued(t.grossMtk)))
                // D-OWNER-PROMO-01: one row per applied offer with its own name (Bangla when the admin gave one), else the plain discount row
                if (review.promo.isNotEmpty()) review.promo.forEachIndexed { pi, p ->
                    val title = review.offerTitles[p.offerVersionId]?.let { if (LocalAppLanguage.current == AppLanguage.BN) it.bn?.takeIf { b -> b.isNotBlank() } ?: it.en else it.en }
                    val sku = review.lines.getOrNull(p.lineIndex)?.sku
                    // the applied quantity tier (D-PROMO-SLAB-01), in the unit the rep counts in: "from 2 packets"
                    val tier = review.promoTiers.getOrNull(pi)?.let { t ->
                        sku?.let { s ->
                            val whole = t.fromQtyBase % s.entry.factor == 0L
                            val qty = if (whole) localizedNumber(s.entry.fromBase(t.fromQtyBase)) else localizedNumber(t.fromQtyBase)
                            val unit = entryUnitLabel(if (whole) s.entryLabelKey else com.aktcl.aron.rules.EntryUnits.baseLabelKey(s.categoryCode))
                            stringResource(R.string.review_offer_tier, stringResource(R.string.review_qty_unit, qty, unit))
                        }
                    }
                    if (p.tierNo != null) {
                        // a ladder row (lane promo-engine-2): the memo label where the ladder has one ("SS Reward"), else the offer's name; then the step that paid, the drawn prize, and for a gift its name and pieces
                        val bn = LocalAppLanguage.current == AppLanguage.BN
                        val text = review.ladderTexts[p.offerVersionId]
                        val label = text?.let { x -> if (bn) x.labelBn ?: x.labelEn else x.labelEn ?: x.labelBn }
                        val step = stringResource(R.string.review_offer_step, localizedNumber((p.tierNo ?: 0).toLong()))
                        val prize = p.prizeNo?.let { n -> stringResource(R.string.review_offer_prize, localizedNumber(n.toLong())) }
                        val giftId = p.giftId
                        if (giftId != null) {
                            val gift = text?.gifts?.get(giftId)?.let { g -> if (bn) g.bn?.takeIf { b -> b.isNotBlank() } ?: g.en else g.en } ?: stringResource(R.string.review_offer_gift)
                            add(SummaryTotal(listOfNotNull(label ?: title ?: stringResource(R.string.review_offer_discount), gift, step, prize).joinToString(" · "), stringResource(R.string.review_gift_pieces, localizedNumber(p.qtyBase))))
                        } else add(SummaryTotal(listOfNotNull(label ?: title ?: stringResource(R.string.review_offer_discount), sku?.code, step, prize).joinToString(" · "), negMoney(moneyGlued(p.valueMtk))))
                    } else
                    add(SummaryTotal(listOfNotNull(title ?: stringResource(R.string.review_offer_discount), sku?.code, tier).joinToString(" · "), negMoney(moneyGlued(p.valueMtk))))
                } else if (t.offerDiscountMtk != 0L) add(SummaryTotal(stringResource(R.string.review_offer_discount), negMoney(moneyGlued(t.offerDiscountMtk))))
                if (t.drpDiscountMtk != 0L) add(SummaryTotal(stringResource(R.string.review_drp_discount), negMoney(moneyGlued(t.drpDiscountMtk))))
                if (t.qcDeductionMtk != 0L) add(SummaryTotal(stringResource(R.string.review_qc), negMoney(moneyGlued(t.qcDeductionMtk))))
                add(SummaryTotal(stringResource(R.string.review_net), moneyGlued(t.netMtk)))
                if (review.settlement.isCredit) {
                    add(SummaryTotal(stringResource(R.string.review_paid), moneyGlued(review.settlement.paidMtk)))
                    add(SummaryTotal(stringResource(R.string.review_due), moneyGlued(review.settlement.dueMtk)))
                }
            }
            val grossLbl = stringResource(R.string.review_gross); val netLbl = stringResource(R.string.review_net)
            val paidLbl = stringResource(R.string.review_paid); val dueLbl = stringResource(R.string.review_due); val qtyLbl = stringResource(R.string.review_total_qty)
            SrReviewTable(
                rows = byCategory.flatMap { (_, ls) ->
                    ls.map { l -> SummaryRow(l.sku.code, listOf("", localizedNumber(l.entry.qtyEntered), moneyGlued(l.memoLine.grossMtk))) }
                } + review.freeLines.map { f -> // free goods of an offer: a priced line offset by the offer row of the totals, so the net does not move
                    SummaryRow(
                        f.sku.code + " " + stringResource(R.string.review_free_suffix),
                        // a whole number of packets in the entry unit; anything else in base units, never cut down to a smaller whole number
                        if (f.qtyBase % f.sku.entry.factor == 0L) listOf("", localizedNumber(f.sku.entry.fromBase(f.qtyBase)), moneyGlued(f.memoLine.grossMtk))
                        else listOf("", localizedNumber(f.qtyBase), moneyGlued(f.memoLine.grossMtk)),
                    )
                },
                subtotals = (byCategory.map { (key, ls) -> key to ls.first().sku } +
                    review.freeLines.filter { f -> byCategory.none { it.first == (f.sku.categoryCode to f.sku.entryLabelKey) } }.map { (it.sku.categoryCode to it.sku.entryLabelKey) to it.sku }.distinctBy { it.first })
                    .mapNotNull { (key, sku) ->
                        val code = key.first
                        review.categories.firstOrNull { it.categoryCode == code && it.unitKey == key.second }?.let { sub ->
                            TotalsLine(stringResource(R.string.review_subtotal, categoryLabel(code)), listOf(localizedNumber(sub.qtyEntered), moneyGlued(sub.grossMtk)))
                        }
                    },
                extra = totals.filter { it.label == qtyLbl },
                discounts = totals.filter { it.label != grossLbl && it.label != netLbl && it.label != paidLbl && it.label != dueLbl && it.label != qtyLbl },
                net = totals.first { it.label == netLbl },
                netQty = localizedNumber(review.categories.sumOf { it.qtyEntered }),
                credit = totals.filter { it.label == paidLbl || it.label == dueLbl },
            )
            val showCredit = onCreditToggle != null && review.lines.isNotEmpty()
            // credit: the purple checkbox of the manual, unchecked by default; Product QC: the yellow button
            if (showCredit) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 68.dp).toggleable(value = review.settlement.isCredit, role = Role.Checkbox, onValueChange = onCreditToggle!!)
                        .clip(RoundedCornerShape(AronLook.CardRadius)).background(look.card).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Checkbox(checked = review.settlement.isCredit, onCheckedChange = null, colors = CheckboxDefaults.colors(checkedColor = Color(0xFFE53935), uncheckedColor = look.ink, checkmarkColor = Color.White))
                    Text(
                        // Apsis 27: "Baki ৬১ টাকা" once credit is on (whole taka, English "Baki")
                        if (review.settlement.isCredit) stringResource(R.string.review_baki_card, localizedNumber(review.settlement.dueMtk / 1000L)) else stringResource(R.string.review_credit_switch),
                        color = look.ink, fontSize = 16.sp, modifier = Modifier.weight(1f),
                    )
                }
            }
            if (onQc != null) YellowButton(stringResource(R.string.qc_title), onQc)
            if (onSlide != null) AronListRow(stringResource(R.string.slide_title), onClick = onSlide, trailing = "›")
            // a QC-only sale (D-18): the net is below zero and is stored as a credit; the sign is shown, never hidden
            if (t.netMtk < 0) AronBanner(stringResource(R.string.review_credit_note), kind = BannerKind.Warning)
            review.problems.forEach { p -> AronBanner(problemText(p), kind = BannerKind.Error) }
            // Apsis 24: Print sits directly under the Product QC button, red to purple
            AronPrimaryButton(stringResource(R.string.review_save), onSave, Modifier.fillMaxWidth().height(45.dp), enabled = review.canCommit, glyph = ButtonGlyph.Print)
            if (!com.aktcl.aron.core.ui.LocalSrManualLook.current || printLaterNoPrinter) AronInfoCard(stringResource(R.string.review_print_later), Modifier.testTag(SaleTags.PRINT_LATER)) // Apsis 32: SR shows it only with no printer connected
        }
        if (!review.canCommit) Text(stringResource(R.string.review_problem_other), color = look.red, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp))
    }
}

/** The yellow "Product QC" button of the manual (SR-S-33): a full-width rounded block, dark label. */
@Composable
private fun YellowButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(AronLook.ButtonRadius)
    // Apsis 24: an amber gradient with white text and the cart
    Row(
        modifier.fillMaxWidth().height(45.dp).clip(shape).background(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Color(0xFFFFC107), Color(0xFFFF9800)))).clickable(role = Role.Button, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        Icon(AronIcons.Sale, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Medium)
    }
}

/** Money with the ৳ glued to the digits and grouping as on the Summary screen ("4,687.50৳"). */
@Composable
internal fun moneyGlued(mtk: Long): String = moneyBare(mtk) // Apsis 24 shows bare figures, no taka sign

/** A deduction with a true minus (never colour alone): "− 80.00 ৳". */
private fun negMoney(moneyText: String): String = "− $moneyText"

@Composable
internal fun problemText(p: ReviewProblem): String = when (p) {
    is ReviewProblem.TooManyLines -> localizedDigits(stringResource(R.string.review_problem_too_many_lines, p.max.toString(), p.count.toString()))
    is ReviewProblem.UnitNotAllowed -> stringResource(R.string.review_problem_unit, p.skuId.toString())
    is ReviewProblem.NotWholePacks -> localizedDigits(stringResource(R.string.review_problem_not_whole_packs, p.pack.toString()))
    is ReviewProblem.QtyTooLarge -> stringResource(R.string.review_problem_qty_large, p.skuId.toString())
    ReviewProblem.EditTargetSuperseded -> stringResource(R.string.review_problem_edit_superseded)
    ReviewProblem.CallClosed -> stringResource(R.string.review_problem_call_closed)
    is ReviewProblem.AttendanceRefused -> stringResource(when (p.why) {
        com.aktcl.aron.core.database.repo.AttendanceRefusal.NOT_CHECKED_IN -> R.string.review_problem_not_checked_in
        com.aktcl.aron.core.database.repo.AttendanceRefusal.CHECKED_OUT -> R.string.review_problem_checked_out
        com.aktcl.aron.core.database.repo.AttendanceRefusal.EARLIER_CALL_OPEN -> R.string.review_problem_earlier_call_open
    })
    ReviewProblem.ClockMovedBack -> stringResource(R.string.review_problem_clock_back)
    is ReviewProblem.OverStock -> localizedDigits(stringResource(R.string.review_problem_over_stock, if (LocalAppLanguage.current == AppLanguage.BN) (p.skuNameBn ?: p.skuName) else p.skuName, p.heldEntry.toString(), entryUnitLabel(p.unitKey), p.requestedEntry.toString()))
    is ReviewProblem.PaidOutOfRange, is ReviewProblem.PaidNotPaisa, ReviewProblem.PaidNegative -> stringResource(R.string.review_problem_paid)
    ReviewProblem.NothingToSell -> stringResource(R.string.review_problem_nothing)
    is ReviewProblem.NetNegative -> stringResource(R.string.review_problem_net_negative)
    is ReviewProblem.QcAboveCap -> stringResource(R.string.review_problem_qc_cap)
    is ReviewProblem.TooManyQcRows -> localizedDigits(stringResource(R.string.review_problem_qc_rows, p.max.toString()))
    else -> stringResource(R.string.review_problem_other)
}

/** "10 packets / 1 box / 2 dozens" (one per line): the memo's entered quantity summed per unit kind (each unit its own figure; units are never added together). Null when there is no line. */
@Composable
private fun perUnitKindQuantity(review: SaleReview): String? {
    val byUnit = linkedMapOf<String, Long>()
    review.categories.forEach { c -> if (c.unitKey.isNotEmpty()) byUnit[c.unitKey] = (byUnit[c.unitKey] ?: 0L) + c.qtyEntered }
    if (byUnit.isEmpty()) return null
    return byUnit.entries.map { (unitKey, qty) -> localizedNumber(qty) + " " + entryUnitLabel(unitKey) }.joinToString("\n") // one unit kind per line: four kinds on a 360 dp phone must not squeeze the label
}


/**
 * The review table as Apsis draws it (24, 27): a charcoal head row (SKU, quantity, value), plain white rows, grey "total <category>" rows, a separate
 * discount table when there is one, and one grand-total row. Bare figures: no unit line, no taka sign.
 */
@Composable
private fun SrReviewTable(rows: List<SummaryRow>, subtotals: List<TotalsLine>, discounts: List<SummaryTotal>, net: SummaryTotal, netQty: String, credit: List<SummaryTotal>, extra: List<SummaryTotal> = emptyList()) {
    val look = LocalAronLook.current
    val head = Color(0xFF3B3B3B)
    val shape = RoundedCornerShape(4.dp) // Apsis 24: near-square corners
    @Composable fun headRow(a: String, b: String?, c: String) = Row(Modifier.fillMaxWidth().background(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Color(0xFF4E4E4E), Color(0xFF383838)))).padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(a, color = Color.White, fontSize = 14.sp, lineHeight = 18.sp, modifier = Modifier.weight(1.3f))
        Text(b.orEmpty(), color = Color.White, fontSize = 13.sp, lineHeight = 17.sp, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
        Text(c, color = Color.White, fontSize = 13.sp, lineHeight = 17.sp, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M)) {
        Column(Modifier.fillMaxWidth().clip(shape).background(look.card)) {
            headRow(stringResource(R.string.review_col_sku), stringResource(R.string.review_col_qty), stringResource(R.string.review_col_value_plain))
            rows.forEach { r ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 3.dp)) {
                    Text(r.title, color = look.ink, fontSize = 13.sp, lineHeight = 17.sp, modifier = Modifier.weight(1.3f))
                    Text(r.values.getOrElse(1) { "" }, color = look.ink, fontSize = 13.sp, lineHeight = 17.sp, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
                    Text(r.values.getOrElse(2) { "" }, color = look.ink, fontSize = 13.sp, lineHeight = 17.sp, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
                }
            }
            subtotals.forEach { t ->
                Row(Modifier.fillMaxWidth().background(look.rowAlt).padding(horizontal = 14.dp, vertical = 3.dp)) {
                    Text(t.label, color = look.ink, fontSize = 13.sp, lineHeight = 17.sp, modifier = Modifier.weight(1.3f))
                    Text(t.values.getOrElse(0) { "" }, color = look.ink, fontSize = 13.sp, lineHeight = 17.sp, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
                    Text(t.values.getOrElse(1) { "" }, color = look.ink, fontSize = 13.sp, lineHeight = 17.sp, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
                }
            }
        }
        if (discounts.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().clip(shape).background(look.card)) {
                headRow(stringResource(R.string.review_discount_table), null, stringResource(R.string.review_col_value_plain))
                discounts.forEach { d ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 3.dp)) {
                        Text(d.label, color = look.ink, fontSize = 15.sp, modifier = Modifier.weight(2.3f))
                        Text(d.value, color = look.ink, fontSize = 13.sp, lineHeight = 17.sp, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
        extra.forEach { d -> // the per-unit-kind quantity line some hosts ask for (AMO), above the grand total
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
                Text(d.label, color = look.ink, fontSize = 15.sp, modifier = Modifier.weight(1f))
                Text(d.value, color = look.ink, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold)
            }
        }
        Row(Modifier.fillMaxWidth().clip(shape).background(look.rowAlt).padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(net.label, color = look.ink, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1.3f))
            Text(netQty, color = look.ink, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
            Text(net.value, color = look.ink, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
        }
        credit.forEach { d ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
                Text(d.label, color = look.ink, fontSize = 15.sp, modifier = Modifier.weight(1f))
                Text(d.value, color = look.ink, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
