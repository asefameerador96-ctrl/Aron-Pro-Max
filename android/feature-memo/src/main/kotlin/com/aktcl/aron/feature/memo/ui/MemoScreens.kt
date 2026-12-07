package com.aktcl.aron.feature.memo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.aktcl.aron.core.common.AppLanguage
import com.aktcl.aron.core.ui.AronBanner
import com.aktcl.aron.core.ui.AronLook
import com.aktcl.aron.core.ui.LocalAronLook
import com.aktcl.aron.core.ui.aron.AronInfoCard
import com.aktcl.aron.core.ui.aron.AronSectionHeader
import com.aktcl.aron.core.ui.aron.AronSolidButton
import com.aktcl.aron.core.ui.aron.AronTextButton
import com.aktcl.aron.core.ui.aron.SolidTone
import com.aktcl.aron.core.ui.aron.AronPrimaryButton
import com.aktcl.aron.core.ui.aron.ButtonGlyph
import com.aktcl.aron.core.ui.aron.SummaryRow
import com.aktcl.aron.core.ui.aron.SummaryTable
import com.aktcl.aron.core.ui.aron.SummaryTotal
import com.aktcl.aron.core.ui.aron.TotalsLine
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.Role
import com.aktcl.aron.core.ui.aron.AronPrinterBadge
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import com.aktcl.aron.core.ui.AronBarAction
import com.aktcl.aron.core.ui.AronBottomBar
import com.aktcl.aron.core.ui.AronCard
import com.aktcl.aron.core.ui.AronConfirmDialog
import com.aktcl.aron.core.ui.AronEmptyState
import com.aktcl.aron.core.ui.AronIcons
import com.aktcl.aron.core.ui.AronListRow
import com.aktcl.aron.core.ui.AronYesButton
import com.aktcl.aron.core.ui.AronSectionLabel
import com.aktcl.aron.core.ui.AronTokens
import com.aktcl.aron.core.ui.BannerKind
import com.aktcl.aron.core.ui.LocalAppLanguage
import com.aktcl.aron.core.ui.LocalAronColors
import com.aktcl.aron.core.ui.MoneyText
import com.aktcl.aron.core.ui.RowPosition
import com.aktcl.aron.core.ui.identifierDigits
import com.aktcl.aron.core.ui.localizedDigits
import com.aktcl.aron.core.ui.entryUnitLabel
import com.aktcl.aron.core.ui.localizedNumber
import com.aktcl.aron.feature.memo.R
import com.aktcl.aron.feature.memo.domain.DaySummary
import com.aktcl.aron.feature.memo.domain.SkuSummaryRow
import com.aktcl.aron.feature.memo.domain.CategorySummaryRow
import com.aktcl.aron.feature.memo.domain.MemoDetail
import com.aktcl.aron.feature.memo.domain.MemoMenuRow
import com.aktcl.aron.rules.Formats
import com.aktcl.aron.rules.Money
import com.aktcl.aron.rules.UiLocale

@Composable
internal fun uiLocale(): UiLocale = if (LocalAppLanguage.current == AppLanguage.BN) UiLocale.BN else UiLocale.EN

/** "4,391.00 ৳": the amount with the taka sign (every total keeps its sign, screens-sr s0). */
@Composable
internal fun money(mtk: Long): String = Formats.money(mtk, uiLocale())

/** "4,391.00" without the sign, for the dense columns whose header carries "(৳)" (screens-sr s0). */
@Composable
internal fun amount(mtk: Long): String = Formats.digits(Money.formatTaka(mtk, 2), uiLocale())

/** A deduction: the true minus U+2212 and its word beside it, never colour alone (screens-sr s0). */
@Composable
internal fun minusMoney(mtk: Long): String = MINUS + money(kotlin.math.abs(mtk))

/** The vendor's minus line "- ০.০০": a true minus, no taka sign (manuals 36, 38). */
@Composable internal fun minusMoneyPlain(mtk: Long): String = MINUS + " " + amount(kotlin.math.abs(mtk))

private const val MINUS = "− "

/** The short memo number of a row ("001" of "sr334001-261005-001"): the full number stays on the detail header and the slip. */
internal fun shortMemoNo(memoNo: String): String = memoNo.substringAfterLast('-')

/** Dhaka wall time `HH:mm` of an RFC 3339 instant, digits per locale; the raw text when it does not parse. */
@Composable
internal fun dhakaTime(iso: String): String {
    val locale = uiLocale()
    return runCatching { Formats.time(java.time.Instant.parse(iso).toEpochMilli(), locale) }.getOrDefault(iso)
}

/** The least widths of the dense table columns on a 328 dp content width (screens-sr s9: SKU, quantity, price); a wider number grows its column and the name gives way. */
internal val QtyColumn = 84.dp
internal val PriceColumn = 96.dp

/** From `fontScale.vertical` the dense tables reflow: the name on its own line, the numbers on the next (screens-sr s0: numbers never wrap or clip). */
@Composable
internal fun tablesStacked(): Boolean = LocalDensity.current.fontScale >= AronTokens.Size.VerticalFontScale

/** The white 12 dp card of the parity look (PARITY-SPEC `aron.card`). */
@Composable
internal fun WhiteCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(AronLook.CardRadius)).background(LocalAronLook.current.card), content = content)
}

/**
 * The Memo menu (F-SR-030; PARITY-SPEC memo.md): the info card (dismissible per day: [onDismissBanner] fires and the host
 * remembers the business date, [bannerDismissed] hides it; [printerBadge] is the host's printer state), then today's live memos
 * as white rows (outlet, memo number and time, the total and the due); selecting one shows [MemoDetailView]. A query on local
 * memos: offline, always.
 */
@Composable
fun MemoMenuScreen(
    rows: List<MemoMenuRow>,
    outletName: (Long) -> String,
    onOpen: (MemoMenuRow) -> Unit,
    modifier: Modifier = Modifier,
    bannerDismissed: Boolean = false,
    onDismissBanner: (() -> Unit)? = null,
    printerBadge: (@Composable () -> Unit)? = null,
    /** SRM-B-14: the manual's wording of the info card; null keeps the common one. */
    banner: String? = null,
) {
    val look = LocalAronLook.current
    ScrollColumn(modifier.background(look.page), contentPadding = PaddingValues(AronTokens.Space.Screen), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M)) {
        if (!bannerDismissed) {
            AronInfoCard(banner ?: stringResource(R.string.memo_banner), trailing = printerBadge)
            if (onDismissBanner != null) AronTextButton(stringResource(R.string.memo_banner_dismiss), onDismissBanner, Modifier.align(Alignment.End))
        }
        if (rows.isEmpty()) {
            Text(
                stringResource(R.string.memo_empty), style = MaterialTheme.typography.bodyLarge, color = look.inkMuted, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(vertical = AronTokens.Space.Xl),
            )
        } else {
            AronSectionHeader(stringResource(R.string.memo_section_today))
            WhiteCard {
                rows.forEachIndexed { i, r ->
                    if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(look.tileHairline))
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = AronLook.Touch).clickable(role = Role.Button) { onOpen(r) }.padding(AronTokens.Space.L),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.M),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(outletName(r.outletId), style = MaterialTheme.typography.titleSmall, color = look.purple, maxLines = 2)
                            Text(stringResource(R.string.memo_row_meta, identifierDigits(shortMemoNo(r.memoNo)), dhakaTime(r.committedAtIso)), style = MaterialTheme.typography.bodySmall, color = look.inkMuted)
                        }
                        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(AronTokens.Space.Xs)) {
                            MoneyText(money(r.totalMtk), style = MaterialTheme.typography.titleMedium, color = look.ink, textAlign = TextAlign.End)
                            if (r.dueMtk > 0) Text(stringResource(R.string.memo_due_chip_amount, money(r.dueMtk)), style = MaterialTheme.typography.labelMedium, color = look.red)
                        }
                    }
                }
            }
        }
    }
}

internal fun rowPosition(i: Int, n: Int): RowPosition = when {
    n == 1 -> RowPosition.Only
    i == 0 -> RowPosition.First
    i == n - 1 -> RowPosition.Last
    else -> RowPosition.Middle
}

/**
 * Memo detail (F-SR-030/031/032/033; PARITY-SPEC memo.md): the header card, the lines table (dark header, no per-row sign, "(৳)"
 * in the header), the discount and QC sections only when non-zero, the totals with a true minus and the purple grand total, the
 * credit box with the green "Mark paid", the reprint marker, and the buttons: Print (gradient) and the amber Edit.
 * [canMarkPaid] must come from `DueLedger.markPaid(...) != null` (not the stored due), so the button disappears after the
 * collection. [editDisabledReason] disables Edit and says why (outside the geofence, QC done); [printDisabledReason] does the
 * same for Print (the reprint limit); [onHistory] adds the outlet's sale history link. [skuUnit] names the unit word of a SKU
 * (stick, piece, dozen): it sits beside every quantity, the bare number only when the unit is unknown.
 */
@Composable
fun MemoDetailView(
    detail: MemoDetail,
    canMarkPaid: Boolean,
    dueMtk: Long,
    skuName: (Long) -> String,
    onPrint: () -> Unit,
    onEdit: () -> Unit,
    onMarkPaid: () -> Unit,
    modifier: Modifier = Modifier,
    outletName: String? = null,
    printing: Boolean = false,
    printDisabledReason: String? = null,
    editDisabledReason: String? = null,
    paidBanner: Boolean = false,
    onHistory: (() -> Unit)? = null,
    skuUnit: (Long) -> String = { "" },
    /** The category code of a SKU ("cigarette", "bidi", "lighter", "match"); drives the "মোট <category>" subtotal rows (M3). */
    skuCategory: (Long) -> String? = { null },
    /** The AMO's header (screenshots 42, 43): "রুট:" and "খুচরা বিক্রেতাঃ" lines in place of the single outlet title; null keeps the SR's. */
    routeName: String? = null,
    /** The AMO's due box is dashed red with the yellow card icon (43); the SR keeps the pink notice card. */
    dashedDueBox: Boolean = false,
    /** SRM-B-19: the SR's due box lays the red sentence and the green button side by side (shot 38); the AMO's stays stacked. */
    dueSideBySide: Boolean = false,
    /** SRM-B-12: "মোট <category>" rows carry the category's quantity in its field unit (SR; units of different kinds are never added). */
    subtotalQuantities: Boolean = false,
    /** SRM-B-10: the outlet selector at the top and the A-Z letter filter above the lines; null / false keep the AMO's detail as it was. */
    switcher: MemoSwitcher? = null,
    letterFilter: Boolean = false,
    /** SRM-B-14: the info card on the detail too, with the host's printer badge; Print and Edit side by side at the bottom. */
    detailBanner: String? = null,
    printerBadge: (@Composable () -> Unit)? = null,
    buttonsInRow: Boolean = false,
    /** SRM-B-20: the vendor's "marked as paid" modal (green tick, text, ওকে) stays until [onPaidDialogOk]. */
    paidDialog: Boolean = false,
    onPaidDialogOk: () -> Unit = {},
    /** P-SR2 (manuals 36, 38): the vendor's table, letter bar, totals and credit box; false keeps the AMO's and TSO's layout. */
    vendorLayout: Boolean = false,
    /** AMO (screenshot 42): the shop-icon card with the section and retailer replaces the title lines; null keeps the SR and TSO header. */
    headerCard: (@Composable () -> Unit)? = null,
    /** AMO (screenshot 42): the lines table's head is the blue-to-indigo ramp of the look (white words hold 7:1 on both ends); false keeps the flat head. */
    gradientHeader: Boolean = false,
) {
    val look = LocalAronLook.current
    var confirm by remember { mutableStateOf(false) }
    val memo = detail.memo
    var letter by remember(memo.memoUuid) { mutableStateOf<Char?>(null) }
    // Apsis 36: with the vendor layout Print and Edit are docked at the bottom, outside the scrolling content
    val dock = vendorLayout && buttonsInRow
    DockedScroll(
        dock, modifier.background(look.page),
        buttons = {
            Row(Modifier.fillMaxWidth().padding(horizontal = AronTokens.Space.Screen, vertical = AronTokens.Space.M), horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.M)) {
                AronPrimaryButton(stringResource(R.string.memo_print), onPrint, Modifier.weight(1f), enabled = printDisabledReason == null && !printing, glyph = ButtonGlyph.Print)
                VendorEditButton(editDisabledReason == null, onEdit, Modifier.weight(1f))
            }
        },
    ) {
        if (paidBanner) AronInfoCard(stringResource(R.string.memo_paid_done))
        if (detailBanner != null) AronInfoCard(detailBanner, trailing = printerBadge)
        if (switcher != null) { if (vendorLayout) VendorShopSelector(switcher.options, switcher.selectedMemoUuid, switcher.onSelect) else MemoSwitcherBar(switcher) }
        // header: the outlet (or the memo number), the memo number and time, the reprint and supersede markers
        headerCard?.invoke()
        // (the vendor layout heads the memo with the selector alone: the header card appears only for a marker)
        if (!vendorLayout || detail.reprintIsDuplicate || memo.supersedesMemoNo != null) WhiteCard {
            Column(Modifier.fillMaxWidth().padding(AronTokens.Space.L), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.Xs)) {
                if (headerCard != null) Unit
                else if (routeName != null) {
                    Text(stringResource(R.string.memo_route_label) + " " + routeName, style = MaterialTheme.typography.titleSmall, color = look.ink, maxLines = 2)
                    Text(stringResource(R.string.memo_retailer_label) + " " + (outletName ?: memo.memoNo), style = MaterialTheme.typography.titleSmall, color = look.purple, maxLines = 2)
                } else Text(outletName ?: memo.memoNo, style = MaterialTheme.typography.titleSmall, color = look.purple, maxLines = 2)
                Text(stringResource(R.string.memo_row_meta, memo.memoNo, dhakaTime(memo.committedAtIso)), style = MaterialTheme.typography.bodySmall, color = look.inkMuted)
                if (detail.reprintIsDuplicate) MarkerLine(AronIcons.Print, stringResource(R.string.memo_duplicate))
                memo.supersedesMemoNo?.let { MarkerLine(AronIcons.Edit, stringResource(R.string.memo_replaces, identifierDigits(it))) }
            }
        }
        if (vendorLayout) {
            // manual 36/38: the dark letter bar outside the table, the gradient header, a grey category block, the white total row
            // Apsis 36 to 38: every line, the category block in the grey strip, and a "মোট" row that adds the bare counts as the vendor does
            val shown = detail.items
            val subtotals = detail.items.filter { MemoCategories.label(skuCategory(it.skuId)).isNotBlank() }
                .groupBy { skuCategory(it.skuId) }.map { (code, items) ->
                    Triple(stringResource(R.string.memo_total_category, MemoCategories.label(code)), categoryQtyText(items, code, skuUnit), amount(items.sumOf { it.grossMtk }))
                }
            VendorTable(
                shown.map { i -> Triple(skuName(i.skuId), lineQtyText(i.qtyEntered, i.unitEntered, skuCategory(i.skuId), i.qtyBase, skuUnit(i.skuId)), amount(i.grossMtk)) },
                subtotals, "", amount(memo.grossMtk), // Apsis 36: the grey category line closes the table, no extra "মোট" row
            )
            if (detail.discountTable.isNotEmpty()) VendorDiscountTable(
                detail.discountTable.map { d -> Triple(d.skuId?.let(skuName) ?: stringResource(R.string.memo_discount_memo_level), com.aktcl.aron.core.ui.localizedNumber(d.qtyBase), amount(d.valueMtk)) },
                com.aktcl.aron.core.ui.localizedNumber(detail.discountTable.sumOf { it.qtyBase }), amount(detail.discountTable.sumOf { it.valueMtk }),
            )
            VendorTotals(
                minusMoneyPlain(detail.totalQcMtk), amount(detail.grandTotalMtk),
                discountLine = if (detail.totalDiscountMtk != 0L) minusMoneyPlain(detail.totalDiscountMtk) else null,
            )
        } else {
            // the lines table: SKU, quantity in its own unit, price (৳)
            WhiteCard {
                Column(Modifier.fillMaxWidth().padding(AronTokens.Space.M), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
                    val names = detail.items.associate { it.skuId to skuName(it.skuId) }
                    if (letterFilter) LetterBar(names.values.mapNotNull { it.firstOrNull()?.uppercaseChar() }.filter { it.isLetter() }.distinct().sorted(), letter) { letter = it }
                    val shown = detail.items.filter { i -> letter == null || names[i.skuId]?.firstOrNull()?.uppercaseChar() == letter }
                    TableHeader(stringResource(R.string.memo_col_sku), stringResource(R.string.memo_col_qty), stringResource(R.string.memo_col_price), gradient = gradientHeader)
                    shown.forEach { i -> TableRow(skuName(i.skuId), lineQtyText(i.qtyEntered, i.unitEntered, skuCategory(i.skuId), i.qtyBase, skuUnit(i.skuId)), amount(i.grossMtk)) }
                    // M3: a money subtotal per category, in first-seen order (quantities of different units are never added). It is always the
                    // whole category of the memo, never only the lines a letter filter leaves on screen, so a "Total" is never partial.
                    val shownCategories = shown.map { skuCategory(it.skuId) }.toSet()
                    detail.items.filter { MemoCategories.label(skuCategory(it.skuId)).isNotBlank() && skuCategory(it.skuId) in shownCategories }
                        .groupBy { skuCategory(it.skuId) }.forEach { (code, items) ->
                            val name = stringResource(R.string.memo_total_category, MemoCategories.label(code))
                            // the AMO and TSO keep the two-column row; the SR's carries the quantity (SRM-B-12)
                            if (subtotalQuantities) TableRow(name, categoryQtyText(items, code, skuUnit), amount(items.sumOf { it.grossMtk }))
                            else TableRow2(name, amount(items.sumOf { it.grossMtk }))
                        }
                    if (detail.discountTable.isNotEmpty()) {
                        CardDivider()
                        TableHeader(stringResource(R.string.memo_discount_section), stringResource(R.string.memo_col_qty), stringResource(R.string.summary_col_value))
                        detail.discountTable.forEach { d ->
                            TableRow(d.skuId?.let(skuName) ?: stringResource(R.string.memo_discount_memo_level), qtyText(d.qtyBase, d.skuId?.let(skuUnit).orEmpty()), amount(d.valueMtk))
                        }
                    }
                    if (detail.totalQcMtk != 0L) {
                        CardDivider()
                        TableRow(stringResource(R.string.memo_total_qc), "", amount(detail.totalQcMtk))
                    }
                }
            }
            // totals: gross, the discount and QC lines (zero too, as the manual p44 and the print show them) and net, each with its word and a true minus
            WhiteCard {
                Column(Modifier.fillMaxWidth().padding(AronTokens.Space.L), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
                    TotalLine(stringResource(R.string.memo_total), money(memo.grossMtk))
                    DeductionLine(stringResource(R.string.memo_total_discount), minusMoney(detail.totalDiscountMtk))
                    DeductionLine(stringResource(R.string.memo_total_qc), minusMoney(detail.totalQcMtk))
                    CardDivider()
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.memo_grand_total), style = MaterialTheme.typography.titleMedium, color = look.purple, modifier = Modifier.weight(1f))
                        MoneyText(money(detail.grandTotalMtk), style = MaterialTheme.typography.headlineMedium, color = look.purple, textAlign = TextAlign.End)
                    }
                }
            }
        }
        if (dueMtk > 0) { if (vendorLayout) VendorDueBox(canMarkPaid) { confirm = true } else CreditBox(money(dueMtk), canMarkPaid, dashedDueBox, dueSideBySide) { confirm = true } }
        // a disabled action always says why, above the buttons
        listOfNotNull(printDisabledReason, editDisabledReason).forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = look.inkMuted) }
        if (dock) Unit else if (buttonsInRow) {
            // SRM-B-14 (shot 38): Print (gradient) and Edit (amber) side by side
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.M)) {
                AronPrimaryButton(stringResource(R.string.memo_print), onPrint, Modifier.weight(1f), enabled = printDisabledReason == null && !printing, glyph = ButtonGlyph.Print)
                if (vendorLayout) VendorEditButton(editDisabledReason == null, onEdit, Modifier.weight(1f))
                else AronSolidButton(stringResource(R.string.memo_edit), onEdit, Modifier.weight(1f), tone = SolidTone.Amber, enabled = editDisabledReason == null)
            }
        } else {
            AronPrimaryButton(stringResource(R.string.memo_print), onPrint, Modifier.fillMaxWidth(), enabled = printDisabledReason == null && !printing, glyph = ButtonGlyph.Print)
            AronSolidButton(stringResource(R.string.memo_edit), onEdit, Modifier.fillMaxWidth(), tone = SolidTone.Amber, enabled = editDisabledReason == null)
        }
        if (onHistory != null) AronTextButton(stringResource(R.string.history_title), onHistory, Modifier.fillMaxWidth())
    }
    if (paidDialog && vendorLayout) {
        // Apsis 38 right: the green tick, the blue sentence, the square green "ওকে" (G1)
        com.aktcl.aron.core.ui.AronManualDialog(
            com.aktcl.aron.core.ui.ManualDialogKind.Success, stringResource(R.string.memo_paid_done), null, stringResource(R.string.memo_ok),
            onPaidDialogOk, null, onPaidDialogOk,
        )
    } else if (paidDialog) {
        // SRM-B-20 (shot 38 right): the vendor's modal, shown from view-model state until OK, so a saved collection is never silent
        androidx.compose.ui.window.Dialog(onDismissRequest = onPaidDialogOk) {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Color.White).padding(AronTokens.Space.L),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M),
            ) {
                Box(Modifier.size(56.dp).clip(androidx.compose.foundation.shape.CircleShape).background(Color(0xFF43A047)), contentAlignment = Alignment.Center) {
                    Icon(AronIcons.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(36.dp))
                }
                Text(stringResource(R.string.memo_paid_done), style = MaterialTheme.typography.titleMedium, color = Color(0xFF1565C0), textAlign = TextAlign.Center)
                AronSolidButton(stringResource(R.string.memo_ok), onPaidDialogOk, Modifier.fillMaxWidth(), tone = SolidTone.Green)
            }
        }
    }
    if (confirm) {
        AronConfirmDialog(
            stringResource(R.string.memo_mark_paid_title),
            if (vendorLayout) stringResource(R.string.memo_mark_paid_confirm_amount, money(dueMtk)) else stringResource(R.string.memo_mark_paid_confirm),
            stringResource(R.string.memo_yes), stringResource(R.string.memo_no),
            onConfirm = { confirm = false; onMarkPaid() }, onDismiss = { confirm = false },
        )
    }
}

/** The credit box: the pink notice card with the red edge, the due, and the green "Mark paid" inside it. */
@Composable
private fun CreditBox(dueText: String, canMarkPaid: Boolean, dashed: Boolean, sideBySide: Boolean, onMarkPaid: () -> Unit) {
    val look = LocalAronLook.current
    if (dashed) {
        // screenshot 43: a dashed red rounded outline, the yellow card icon, the red sentence, the green "পরিশোধিত করুন"
        val red = look.red
        Column(
            Modifier.fillMaxWidth().drawBehind {
                drawRoundRect(red, cornerRadius = androidx.compose.ui.geometry.CornerRadius(12.dp.toPx()), style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx(), pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(14f, 10f))))
            }.padding(AronTokens.Space.L),
            verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
                Icon(AronIcons.Warning, contentDescription = null, tint = Color(0xFFFFB300), modifier = Modifier.size(AronTokens.Size.IconSmall))
                Text(stringResource(R.string.memo_credit_title), style = MaterialTheme.typography.titleSmall, color = red, modifier = Modifier.weight(1f))
                // SRM-B-19 (shot 38): the sentence on the left, the green button on the right
                if (canMarkPaid && sideBySide) AronSolidButton(stringResource(R.string.memo_mark_paid), onMarkPaid, tone = SolidTone.Green)
            }
            Text(stringResource(R.string.memo_due, dueText), style = MaterialTheme.typography.bodyLarge, color = look.ink)
            if (canMarkPaid && !sideBySide) AronSolidButton(stringResource(R.string.memo_mark_paid), onMarkPaid, Modifier.fillMaxWidth(), tone = SolidTone.Green)
        }
        return
    }
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).clip(RoundedCornerShape(AronLook.CardRadius)).background(Color(0xFFE6C8CA))) {
        Box(Modifier.width(5.dp).fillMaxHeight().background(look.red))
        Column(Modifier.weight(1f).padding(AronTokens.Space.L), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M)) {
            Text(stringResource(R.string.memo_credit_title), style = MaterialTheme.typography.titleSmall, color = look.ink)
            Text(stringResource(R.string.memo_due, dueText), style = MaterialTheme.typography.bodyLarge, color = look.ink)
            if (canMarkPaid) AronSolidButton(stringResource(R.string.memo_mark_paid), onMarkPaid, Modifier.fillMaxWidth(), tone = SolidTone.Green) // the manual's green "পরিশোধিত করুন" (M6)
        }
    }
}

@Composable
private fun MarkerLine(icon: ImageVector, text: String) {
    val look = LocalAronLook.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
        Icon(icon, contentDescription = null, tint = look.inkMuted, modifier = Modifier.size(AronTokens.Size.IconSmall))
        Text(text, style = MaterialTheme.typography.bodySmall, color = look.inkMuted)
    }
}

/** A 44 dp round well in `aron.purple` with a white 24 dp glyph. */
@Composable
internal fun IconWell(icon: ImageVector) {
    val look = LocalAronLook.current
    Box(Modifier.size(AronTokens.Size.Well).clip(CircleShape).background(look.purple), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(AronTokens.Size.Icon))
    }
}

/** A word with an icon in plain ink (status never by colour alone); [container] is kept for the callers that still pass one. */
@Composable
internal fun Pill(container: Color?, ink: Color, icon: ImageVector, label: String) {
    Row(
        Modifier
            .heightIn(min = AronTokens.Size.Chip)
            .drawBehind { container?.let { drawRoundRect(it, cornerRadius = CornerRadius(AronTokens.Radius.Chip.toPx())) } }
            .padding(horizontal = if (container != null) 10.dp else 0.dp, vertical = AronTokens.Space.Xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(AronTokens.Space.L))
        Spacer(Modifier.width(AronTokens.Space.S))
        Text(label, style = MaterialTheme.typography.labelMedium, color = ink, maxLines = 1)
    }
}

/** A hairline divider inside a card. */
@Composable
internal fun CardDivider() {
    val c = LocalAronLook.current.tileHairline
    Spacer(Modifier.fillMaxWidth().height(1.dp).drawBehind { drawRect(c) })
}

/**
 * The dense table header: the dark `#4D4D4D` strip with white 12 sp heads (PARITY-SPEC s1), numbers right-aligned under their heads. Below
 * `fontScale.vertical` the number columns have their least widths (a wider number grows its column, the name gives way);
 * from it the heads sit at the end of one line and every row stacks its numbers under the name ([tablesStacked]).
 */
@Composable
internal fun TableHeader(name: String, qty: String, value: String, gradient: Boolean = false) {
    val look = LocalAronLook.current
    val stacked = tablesStacked()
    val ramp = if (gradient && look.panelTop != null) androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(look.panelTop!!, look.panelBottom ?: look.panelTop!!)) else null
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).then(if (ramp != null) Modifier.background(ramp) else Modifier.background(look.tableHeader)).padding(horizontal = AronTokens.Space.M, vertical = AronTokens.Space.M),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S),
    ) {
        Text(name, style = MaterialTheme.typography.labelMedium, color = Color.White, modifier = Modifier.weight(1f))
        Text(qty, style = MaterialTheme.typography.labelMedium, color = Color.White, textAlign = TextAlign.End, modifier = if (stacked) Modifier else Modifier.widthIn(min = QtyColumn))
        Text(value, style = MaterialTheme.typography.labelMedium, color = Color.White, textAlign = TextAlign.End, modifier = if (stacked) Modifier else Modifier.widthIn(min = PriceColumn))
    }
}

/** One table line: the name wraps to two lines, the quantity and the amount never wrap or clip (they stack under the name from `fontScale.vertical`). */
@Composable
internal fun TableRow(name: String, qty: String, value: String) {
    val look = LocalAronLook.current
    if (tablesStacked()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = AronTokens.Space.M), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.Xs)) {
            Text(name, style = MaterialTheme.typography.bodyLarge, color = look.purple, maxLines = 2)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.M)) {
                if (qty.isNotEmpty()) MoneyText(qty, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = look.ink) else Spacer(Modifier.weight(1f))
                MoneyText(value, style = MaterialTheme.typography.titleSmall, color = look.ink, textAlign = TextAlign.End)
            }
        }
        return
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = AronTokens.Space.M), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
        Text(name, style = MaterialTheme.typography.bodyLarge, color = look.purple, maxLines = 2, modifier = Modifier.weight(1f))
        MoneyText(qty, Modifier.widthIn(min = QtyColumn), style = MaterialTheme.typography.titleSmall, color = look.ink, textAlign = TextAlign.End)
        MoneyText(value, Modifier.widthIn(min = PriceColumn), style = MaterialTheme.typography.titleSmall, color = look.ink, textAlign = TextAlign.End)
    }
}

/** The two-column table header (name and amount) of the sale history: no empty quantity column. */
@Composable
internal fun TableHeader2(name: String, value: String) {
    val look = LocalAronLook.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(look.tableHeader).padding(horizontal = AronTokens.Space.M, vertical = AronTokens.Space.M),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S),
    ) {
        Text(name, style = MaterialTheme.typography.labelMedium, color = Color.White, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.labelMedium, color = Color.White, textAlign = TextAlign.End, modifier = if (tablesStacked()) Modifier else Modifier.widthIn(min = PriceColumn))
    }
}

/** One two-column line (name and amount): the amount takes the width it needs, the name wraps to two lines. */
@Composable
internal fun TableRow2(name: String, value: String) {
    val look = LocalAronLook.current
    Row(Modifier.testTag(TWO_COLUMN_ROW).fillMaxWidth().padding(horizontal = AronTokens.Space.M), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
        Text(name, style = MaterialTheme.typography.bodyLarge, color = look.purple, maxLines = 2, modifier = Modifier.weight(1f))
        MoneyText(value, if (tablesStacked()) Modifier else Modifier.widthIn(min = PriceColumn), style = MaterialTheme.typography.titleSmall, color = look.purple, textAlign = TextAlign.End)
    }
}

/** A total line: the word and the amount with its sign. */
@Composable
internal fun TotalLine(label: String, value: String) {
    val look = LocalAronLook.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = look.ink, modifier = Modifier.weight(1f))
        MoneyText(value, style = MaterialTheme.typography.titleSmall, color = look.ink, textAlign = TextAlign.End)
    }
}

/** A deduction line: the word and "− 437.50 ৳" (the true minus is part of the text, so it is never colour alone). */
@Composable
internal fun DeductionLine(label: String, value: String) {
    val look = LocalAronLook.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = look.ink, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.titleSmall, color = look.ink, textAlign = TextAlign.End, maxLines = 1, softWrap = false)
    }
}

/** A caption over a value (the group foot pairs of screens-sr s10). */
@Composable
internal fun CaptionValue(caption: String, value: String, modifier: Modifier = Modifier) {
    val look = LocalAronLook.current
    Column(modifier) {
        Text(caption, style = MaterialTheme.typography.bodySmall, color = look.inkMuted, maxLines = 1)
        MoneyText(value, style = MaterialTheme.typography.titleSmall, color = look.ink)
    }
}

/**
 * Day summary (F-SR-036; PARITY-SPEC sr/summary.png): the info card, then the [SummaryTable] (dark header, per SKU a purple name over
 * its memo count, quantity, value, discount, discounted value and return; one subtotal row per category with its unit in the label,
 * so quantities are never summed across units; "discount and others (-)" and the grand total) and the full-width Print button.
 * [unitLabel] names the unit word of a category code (stick, piece, dozen). The discount line stays zero while the discount
 * programmes are deferred (docs/27).
 */
@Composable
fun SummaryScreen(
    summary: DaySummary,
    skuName: (Long) -> String,
    onPrint: () -> Unit,
    modifier: Modifier = Modifier,
    categoryLabel: (String) -> String = { it },
    unitLabel: (String) -> String = { "" },
    /** The unit word of a SKU's counted figures when the summary does not carry one itself (older callers). */
    skuUnit: (Long) -> String = { "" },
    printing: Boolean = false,
    /** The printer state of the info card (the host passes `AronPrinterBadge`); null shows none. */
    printerBadge: (@Composable () -> Unit)? = null,
    /** The empty-day line when a host words it differently (the AMO shows the vendor's "nothing found"); null keeps the SR's. */
    emptyText: String? = null,
    /** The AMO prints an empty day too (screenshot 45 shows Print enabled; zero rows, zero totals); the SR keeps it off. */
    printWhenEmpty: Boolean = false,
    /** The AMO's closing block (screenshot 45, manual p46): the green "Total sales" tab over a charcoal-headed Value table with Total, Discount (-) and Grand total, above Print. */
    salesBlock: Boolean = false,
) {
    val look = LocalAronLook.current
    val empty = summary.skus.isEmpty()
    // Apsis 39 (SR look): plain counts, no unit words, no info card
    val manual = com.aktcl.aron.core.ui.LocalSrManualLook.current
    // the SKU name with the word its figures are counted in: "MaxR-10S (প্যাকেট)"; every quantity of the row carries it (docs/34 s4.2)
    @Composable fun skuTitle(r: SkuSummaryRow): String {
        if (manual) return skuName(r.skuId)
        val word = if (r.unitKey.isNotEmpty()) entryUnitLabel(r.unitKey) else skuUnit(r.skuId)
        return if (word.isEmpty()) skuName(r.skuId) else skuName(r.skuId) + " (" + word + ")"
    }
    @Composable fun categoryUnit(c: CategorySummaryRow): String = if (c.unitKey.isNotEmpty()) entryUnitLabel(c.unitKey) else unitLabel(c.categoryCode)
    val printButton: @Composable () -> Unit = {
        AronPrimaryButton(
            stringResource(R.string.summary_print), onPrint, Modifier.fillMaxWidth(),
            enabled = (printWhenEmpty || !empty) && !printing, glyph = ButtonGlyph.Print, reverse = true,
        )
    }
    if (empty || tablesStacked()) {
        // an empty day, or large text: the page scrolls as one and each SKU stacks its figures as caption-over-value pairs
        ScrollColumn(modifier.background(look.page), contentPadding = PaddingValues(AronTokens.Space.Screen), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M)) {
            if (!manual) AronInfoCard(stringResource(R.string.summary_banner), trailing = printerBadge)
            if (empty) {
                Text(
                    emptyText ?: stringResource(R.string.summary_empty), style = MaterialTheme.typography.bodyLarge, color = look.inkMuted, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = AronTokens.Space.Xl),
                )
            } else {
                WhiteCard {
                    Column(Modifier.fillMaxWidth().padding(AronTokens.Space.L), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M)) {
                        summary.skus.forEach { r ->
                            Text(skuTitle(r), style = MaterialTheme.typography.titleMedium, color = look.purple)
                            SummaryPairs(
                                stringResource(R.string.summary_col_memos) to localizedNumber(r.memoCount.toLong()), stringResource(R.string.summary_col_qty) to sumFig(manual, r.qtyEntered, r.qtyRemBase, r.qtyBase),
                                stringResource(R.string.summary_col_value) to takaAmount(r.valueMtk), stringResource(R.string.summary_col_discount) to amount(r.discountMtk),
                                stringResource(R.string.summary_col_after) to takaAmount(r.discountedValueMtk), stringResource(R.string.summary_col_return) to sumFig(manual, r.returnEntered, r.returnRemBase, r.returnQtyBase),
                            )
                            CardDivider()
                        }
                        summary.categories.forEach { cat ->
                            val unit = categoryUnit(cat)
                            val name = categoryLabel(cat.categoryCode)
                            Text(if (unit.isEmpty()) name else stringResource(R.string.summary_group_head, name, unit), style = MaterialTheme.typography.titleSmall, color = look.purple)
                            // the whole quantity on its own full-width line: "3 packets + 5 sticks (65 sticks)" never gets cut
                            Text(stringResource(R.string.summary_col_qty) + ": " + catQtyText(cat, unit), style = MaterialTheme.typography.bodyMedium, color = look.ink)
                            SummaryPairs(
                                stringResource(R.string.summary_col_value) to takaAmount(cat.valueMtk),
                                stringResource(R.string.summary_col_discount) to amount(cat.discountMtk), stringResource(R.string.summary_col_after) to takaAmount(cat.discountedValueMtk),
                                stringResource(R.string.summary_col_return) to sumFig(com.aktcl.aron.core.ui.LocalSrManualLook.current, cat.returnEntered, cat.returnRemBase, cat.returnQtyBase),
                            )
                        }
                        CardDivider()
                        Text(stringResource(R.string.summary_discount_and_others), style = MaterialTheme.typography.titleMedium, color = look.purple)
                        MoneyText(discountLine(summary.discountAndOthersMtk), style = MaterialTheme.typography.titleMedium, color = look.purple)
                        Text(stringResource(R.string.summary_grand_total), style = MaterialTheme.typography.titleMedium, color = look.purple)
                        MoneyText(amount(summary.grandTotalMtk), style = MaterialTheme.typography.headlineMedium, color = look.purple)
                    }
                }
            }
            if (salesBlock) SummarySalesBlock(summary)
            printButton()
            if (empty && !printWhenEmpty) Text(stringResource(R.string.summary_print_reason), style = MaterialTheme.typography.bodySmall, color = look.inkMuted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        }
        return
    }
    // sr/summary.png: the info card, the dark-headed SKU list (it scrolls), the category and total block docked below it on its own
    // #F0F0F0 panel, then Print. Under an unbounded host (a screen that still scrolls) the list takes its full height.
    BoxWithConstraints(modifier.background(look.page)) {
        val bounded = constraints.hasBoundedHeight
        Column(Modifier.then(if (bounded) Modifier.fillMaxSize() else Modifier).padding(if (manual) 8.dp else AronTokens.Space.Screen) /* Apsis 39: the table runs nearly edge to edge */, verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M)) {
            if (!manual) AronInfoCard(stringResource(R.string.summary_banner), trailing = printerBadge)
            Column(Modifier.then(if (bounded) Modifier.weight(1f, fill = manual) else Modifier).clip(RoundedCornerShape(AronLook.CardRadius))) { // Apsis 39: Print docked at the bottom
                Column(Modifier.then(if (bounded) Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()) else Modifier)) {
                    SummaryTable(
                        headers = listOf(
                            stringResource(R.string.summary_col_memos), stringResource(R.string.summary_col_qty), stringResource(R.string.summary_col_value),
                            stringResource(R.string.summary_col_discount), stringResource(R.string.summary_col_after).let { if (salesBlock) it.replace(' ', '\n') else it }, stringResource(R.string.summary_col_return), // the AMO's two-word head takes two lines so it cannot run into its neighbour at 360 dp
                        ),
                        rows = summary.skus.map { r ->
                            SummaryRow(
                                skuTitle(r),
                                listOf(
                                    localizedNumber(r.memoCount.toLong()), sumFig(manual, r.qtyEntered, r.qtyRemBase, r.qtyBase), takaAmount(r.valueMtk),
                                    amount(r.discountMtk), takaAmount(r.discountedValueMtk), sumFig(manual, r.returnEntered, r.returnRemBase, r.returnQtyBase),
                                ),
                            )
                        },
                        weights = if (salesBlock) SummaryColumns.amoShares else SummaryColumns.shares,
                    )
                }
                SummaryDock(summary, categoryLabel, salesBlock) { categoryUnit(it) }
            }
            if (salesBlock) SummarySalesBlock(summary)
            printButton()
        }
    }
}

/**
 * The AMO's "Total sales" block (screenshot 45): a green tab, a charcoal head with the one Value column, then Total, Discount "(-) n" and the grey Grand total row.
 * Figures sit on solid surfaces: the green tab and the red discount hold 7:1 (SummarySalesBlockContrastTest); the programme discount is zero while docs/27 defers it.
 */
@Composable
private fun SummarySalesBlock(summary: DaySummary) {
    val look = LocalAronLook.current
    val green = look.primaryStart ?: look.purple
    val red = look.stopFill ?: look.red
    val pad = PaddingValues(horizontal = AronTokens.Space.L, vertical = AronTokens.Space.M)
    Column(Modifier.fillMaxWidth().testTag("summary_sales_block")) {
        Box(Modifier.clip(RoundedCornerShape(topStart = AronLook.CardRadius, topEnd = AronLook.CardRadius)).background(green).padding(horizontal = AronTokens.Space.L, vertical = AronTokens.Space.S)) {
            Text(stringResource(R.string.summary_block_title), style = MaterialTheme.typography.titleSmall, color = Color.White)
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(topEnd = AronLook.CardRadius, bottomStart = AronLook.CardRadius, bottomEnd = AronLook.CardRadius))) {
            Text(
                stringResource(R.string.summary_col_value), style = MaterialTheme.typography.labelLarge, color = Color.White, textAlign = TextAlign.End,
                modifier = Modifier.fillMaxWidth().background(look.tableHeader).padding(pad),
            )
            Row(Modifier.fillMaxWidth().background(look.card).padding(pad)) {
                Text(stringResource(R.string.summary_block_total), color = look.ink, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Text(amount(summary.grossMtk), color = look.ink, style = MaterialTheme.typography.bodyMedium)
            }
            // D-PAR-AMO-16: the row holds offer + DRP + QC deductions (`discountAndOthersMtk`), so it carries the SR dock's own words "discount and others (-)"; gross minus this row is the grand total exactly
            Row(Modifier.fillMaxWidth().background(look.card).padding(pad)) {
                Text(stringResource(R.string.summary_discount_and_others), color = red, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Text(stringResource(R.string.summary_block_minus, amount(kotlin.math.abs(summary.discountAndOthersMtk))), color = red, style = MaterialTheme.typography.bodyMedium)
            }
            Row(Modifier.fillMaxWidth().background(look.rowAlt).padding(pad)) {
                Text(stringResource(R.string.summary_block_grand), color = look.ink, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Text(amount(summary.grandTotalMtk), color = look.ink, style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}

/** The docked block of sr/summary.png on its own `#F0F0F0` panel: a purple row per category (quantity with its unit as a small suffix), "discount and others (-)" and the grand total. */
@Composable
private fun SummaryDock(summary: DaySummary, categoryLabel: (String) -> String, amoColumns: Boolean, unitOf: @Composable (CategorySummaryRow) -> String) {
    val weights = if (amoColumns) SummaryColumns.amoShares else SummaryColumns.shares
    val look = LocalAronLook.current
    val figure = TextStyle(fontSize = 13.sp, color = look.purple, textAlign = TextAlign.End)
    Column(Modifier.fillMaxWidth().background(look.rowAlt).padding(horizontal = 12.dp, vertical = 8.dp)) {
        summary.categories.forEach { cat ->
            val unit = unitOf(cat)
            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                // line 1: the category and its whole quantity, free to wrap: "3 packets + 5 sticks (65 sticks)" is never cut
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    Text(categoryLabel(cat.categoryCode), style = TextStyle(fontSize = 13.sp, color = look.purple), modifier = Modifier.weight(1f))
                    Text(
                        buildAnnotatedString {
                            val srLook = com.aktcl.aron.core.ui.LocalSrManualLook.current
                            append(localizedNumber(if (srLook) cat.qtyBase else cat.qtyEntered))
                            if (srLook) Unit else if (unit.isNotEmpty()) withStyle(SpanStyle(fontSize = 12.sp)) {
                                append(" "); append(unit)
                                if (cat.qtyRemBase != 0L) { append(" "); append(com.aktcl.aron.core.ui.remWithUnit(cat.qtyRemBase, entryUnitLabel(com.aktcl.aron.rules.EntryUnits.baseLabelKey(cat.categoryCode)))) }
                                baseBracket(cat)?.let { append(" "); append(it) }
                            } else if (cat.qtyRemBase != 0L) append(com.aktcl.aron.core.ui.remSuffix(cat.qtyRemBase))
                        },
                        style = figure, modifier = Modifier.weight(2f),
                    )
                }
                // line 2: the money and return figures in the table's columns
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    Spacer(Modifier.weight(weights[0] + weights[1]))
                    Text(takaAmount(cat.valueMtk), style = figure, softWrap = false, modifier = Modifier.weight(weights[2]))
                    Text(amount(cat.discountMtk), style = figure, softWrap = false, modifier = Modifier.weight(weights[3]))
                    Text(takaAmount(cat.discountedValueMtk), style = figure, softWrap = false, modifier = Modifier.weight(weights[4]))
                    Text(sumFig(com.aktcl.aron.core.ui.LocalSrManualLook.current, cat.returnEntered, cat.returnRemBase, cat.returnQtyBase), style = figure, modifier = Modifier.weight(weights[5]))
                }
            }
        }
        val big = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = look.purple)
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.summary_discount_and_others), style = big, maxLines = 1, softWrap = false, modifier = Modifier.weight(1f))
            Text(discountLine(summary.discountAndOthersMtk), style = big.copy(textAlign = TextAlign.End), maxLines = 1, softWrap = false, modifier = Modifier.padding(start = 8.dp))
        }
        Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.summary_grand_total), style = big.copy(fontSize = 22.sp), maxLines = 1, modifier = Modifier.weight(1f))
            Text(amount(summary.grandTotalMtk), style = big.copy(fontSize = 22.sp, textAlign = TextAlign.End), maxLines = 1, softWrap = false)
        }
    }
}

/** "4,687.50৳": the taka sign glued to the figure, as the value cells of sr/summary.png. */
@Composable
private fun takaAmount(mtk: Long): String = amount(mtk) + TAKA

/** "-437.50": the deduction line of sr/summary.png, an ASCII hyphen and no sign or space. */
@Composable
private fun discountLine(mtk: Long): String = "-" + amount(kotlin.math.abs(mtk))

private const val TAKA = "\u09F3"

/** Caption-over-value cells two to a row (the stacked Summary at large text); an odd last cell takes a row's half. */
@Composable
private fun SummaryPairs(vararg cells: Pair<String, String>) {
    cells.toList().chunked(2).forEach { row ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.M)) {
            row.forEach { (caption, value) -> CaptionValue(caption, value, Modifier.weight(1f)) }
            if (row.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

/** `12` or `12+5`: whole entry units, then the base units left over (never floored away; the unit word sits in the row title). */
@Composable
internal fun remFigure(whole: Long, remBase: Long): String = localizedNumber(whole) + com.aktcl.aron.core.ui.remSuffix(remBase)

/** `(70 sticks)`: the base figure of a category line in brackets, only when the entry unit is not the base unit; null otherwise. */
@Composable
internal fun baseBracket(cat: CategorySummaryRow): String? {
    val base = com.aktcl.aron.rules.EntryUnits.baseLabelKey(cat.categoryCode)
    return if (cat.unitKey.isEmpty() || cat.unitKey == base) null else "(" + localizedNumber(cat.qtyBase) + " " + entryUnitLabel(base) + ")"
}

/** A category's quantity: `3 packets (70 sticks)`, with `+ 5 sticks` when it is not whole entry units; the base figure alone when its SKUs share no unit. */
@Composable
internal fun catQtyText(cat: CategorySummaryRow, unit: String): String {
    val base = com.aktcl.aron.rules.EntryUnits.baseLabelKey(cat.categoryCode)
    val main = if (cat.qtyRemBase == 0L) qtyText(cat.qtyEntered, unit)
    else stringResource(R.string.summary_qty_rem, localizedNumber(cat.qtyEntered), unit, com.aktcl.aron.core.ui.remWithUnit(cat.qtyRemBase, entryUnitLabel(base)))
    return main + (baseBracket(cat)?.let { " $it" } ?: "")
}

/**
 * A stored line's quantity as the rep counted it, with its unit word ("3 packets", "2 boxes", "5 dozen"; docs/34 s4.2). Lines
 * with no stored unit show the base quantity with the host's base-unit word.
 */
@Composable
internal fun lineQtyText(qtyEntered: Long, unitEntered: String, category: String?, qtyBase: Long, baseUnitWord: String): String =
    // the SR counts in sticks and pieces: a line stored in packs (an older memo) shows its base quantity, never the pack count as a bare number
    if (com.aktcl.aron.core.ui.LocalSrManualLook.current && unitEntered == "pack") localizedNumber(qtyBase)
    else if (unitEntered.isNotEmpty()) qtyText(qtyEntered, entryUnitLabel(category.orEmpty(), unitEntered)) else qtyText(qtyBase, baseUnitWord)

/** "375 piece": a quantity in its own unit, or the bare number when the unit is unknown. */
@Composable
internal fun qtyText(qty: Long, unit: String): String =
    if (unit.isEmpty()) localizedNumber(qty) else stringResource(R.string.summary_qty_unit, localizedNumber(qty), unit)

/** SRM-B-10: one memo of the selector: the outlet label, its memo and the due still open (the red "বাকি" tag). */
data class MemoSwitchOption(val memoUuid: String, val label: String, val dueMtk: Long, val totalMtk: Long = 0)

/** The outlet selector of the memo screen (shot 36 right): [options] are today's live memos; [onSelect] opens another one. */
data class MemoSwitcher(val options: List<MemoSwitchOption>, val selectedMemoUuid: String, val onSelect: (String) -> Unit)

@Composable
private fun MemoSwitcherBar(sw: MemoSwitcher) {
    val look = LocalAronLook.current
    var open by remember { mutableStateOf(false) }
    val cur = sw.options.firstOrNull { it.memoUuid == sw.selectedMemoUuid }
    Box(Modifier.fillMaxWidth()) {
        WhiteCard(Modifier.clickable(role = Role.DropdownList) { open = true }) {
            Row(Modifier.fillMaxWidth().heightIn(min = AronLook.Touch).padding(AronTokens.Space.L), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
                // manual 38: the outlet in ink, ": ২৯১.৫০ ৳" in purple, then the red word বাকি when a due is open
                Text(cur?.label.orEmpty(), style = MaterialTheme.typography.bodyLarge, color = look.ink, maxLines = 2, modifier = Modifier.weight(1f))
                if ((cur?.totalMtk ?: 0) > 0) Text(stringResource(R.string.memo_selector_total, money(cur!!.totalMtk)), style = MaterialTheme.typography.labelLarge, color = look.purple)
                // the amount the rep will settle, never a bare word: Mark paid records the REMAINING due, which can be less than the total
                if ((cur?.dueMtk ?: 0) > 0) Text(stringResource(R.string.memo_due_chip_amount, money(cur!!.dueMtk)), style = MaterialTheme.typography.labelLarge, color = look.red)
                Text(stringResource(R.string.memo_glyph_dropdown), color = look.inkMuted)
            }
        }
        androidx.compose.material3.DropdownMenu(open, { open = false }) {
            sw.options.forEach { o ->
                androidx.compose.material3.DropdownMenuItem(
                    text = {
                        Row(horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
                            Text(o.label, color = look.ink)
                            if (o.dueMtk > 0) Text(stringResource(R.string.memo_due_chip_amount, money(o.dueMtk)), color = look.red)
                        }
                    },
                    onClick = { open = false; if (o.memoUuid != sw.selectedMemoUuid) sw.onSelect(o.memoUuid) },
                )
            }
        }
    }
}

/** SRM-B-10: the "All A B C ..." letter bar above the lines (only the letters the memo has); a tap filters the rows. */
@Composable
private fun LetterBar(letters: List<Char>, selected: Char?, onPick: (Char?) -> Unit) {
    if (letters.size < 2) return
    val look = LocalAronLook.current
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
        @Composable
        fun chip(text: String, on: Boolean, pick: () -> Unit) {
            Box(
                Modifier.heightIn(min = AronLook.Touch).widthIn(min = AronLook.Touch).clip(RoundedCornerShape(AronLook.CardRadius))
                    .background(if (on) look.purple else look.page).clickable(role = Role.Button, onClick = pick).padding(horizontal = AronTokens.Space.M),
                contentAlignment = Alignment.Center,
            ) { Text(text, style = MaterialTheme.typography.labelLarge, color = if (on) Color.White else look.ink) }
        }
        chip(stringResource(R.string.memo_letter_all), selected == null) { onPick(null) }
        letters.forEach { c -> chip(c.toString(), selected == c) { onPick(c) } }
    }
}

/**
 * SRM-B-12: the quantity of a category's lines in the field unit of the lines (rule 5): lines in the same unit are added, lines in
 * different units stay apart ("30 packet + 2 dozen"); quantities of different categories are never added.
 */
@Composable
internal fun categoryQtyText(items: List<com.aktcl.aron.feature.memo.domain.MemoItem>, category: String?, skuUnit: (Long) -> String): String {
    val parts = items.groupBy { if (it.unitEntered.isNotEmpty()) entryUnitLabel(category.orEmpty(), it.unitEntered) else skuUnit(it.skuId) }
        .map { (unit, rows) -> qtyText(rows.sumOf { if (it.unitEntered.isNotEmpty()) it.qtyEntered else it.qtyBase }, unit) }
    return parts.joinToString(" + ")
}

/** Test tag of the two-column table row (name and amount) the AMO and TSO category rows use. */
internal const val TWO_COLUMN_ROW = "memo-two-column-row"

/** A summary figure: the SR look shows the bare base count (sticks, pieces), the others the entry-unit figure with its remainder. */
@Composable
private fun sumFig(manual: Boolean, entered: Long, remBase: Long, base: Long): String = if (manual) localizedNumber(base) else remFigure(entered, remBase)

/** The memo detail's scrolling column; when [dock] the [buttons] row sits under it at the bottom of the screen (Apsis 36) instead of at the end of the content. */
@Composable
private fun DockedScroll(dock: Boolean, modifier: Modifier, buttons: @Composable () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    if (!dock) { ScrollColumn(modifier, contentPadding = PaddingValues(AronTokens.Space.Screen), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M), content = content); return }
    Column(modifier.fillMaxSize()) {
        ScrollColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(AronTokens.Space.Screen), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M), content = content)
        buttons()
    }
}
