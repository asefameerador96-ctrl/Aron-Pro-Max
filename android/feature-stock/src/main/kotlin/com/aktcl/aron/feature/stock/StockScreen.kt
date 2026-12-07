package com.aktcl.aron.feature.stock

import com.aktcl.aron.core.ui.aron.panelBackground
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aktcl.aron.core.ui.AronBanner
import com.aktcl.aron.core.ui.AronEmptyState
import com.aktcl.aron.core.ui.AronIcons
import com.aktcl.aron.core.ui.AronTokens
import com.aktcl.aron.core.ui.BannerKind
import com.aktcl.aron.core.ui.LocalAronLook
import com.aktcl.aron.core.ui.aron.AronPrimaryButton
import com.aktcl.aron.core.ui.aron.AronSecondaryButton
import com.aktcl.aron.core.ui.aron.ButtonGlyph
import com.aktcl.aron.core.ui.aron.PackCard
import com.aktcl.aron.core.ui.aron.PackCategory
import com.aktcl.aron.core.ui.aron.PackListHeader
import com.aktcl.aron.core.ui.aron.TotalsLine
import com.aktcl.aron.core.ui.aron.TotalsPanel
import com.aktcl.aron.core.ui.entryUnitLabel
import com.aktcl.aron.core.ui.localizedNumber
import com.aktcl.aron.rules.QtyUnit

object StockTags {
    const val SAVE = "stk_save"
    const val MESSAGE = "stk_message"
    const val TOTALS = "stk_totals"
    /** The scrolling list of SKU rows; the totals panel is its last item. */
    const val LIST = "stk_list"
    const val PRINT = "stk_print"
    fun row(skuId: Long) = "stk_row_$skuId"
}

/** What the last Save (or print) said, shown as a banner above the list. */
enum class StockMessage { SAVED, REFUSED_SAME_VALUES, NOTHING_ENTERED, SAVE_FAILED, PRINT_FAILED, ALREADY_SAVED, NOT_CHECKED_IN, CHECKED_OUT }

/** Why the Print secondary is disabled (screens-sr s4): the reason is shown as a caption in the bar. */
enum class StockPrintBlock { SAVE_FIRST, PRINTER_OFF }

@Composable
private fun categoryLabel(code: String): String = when (code) {
    "cigarette" -> stringResource(R.string.stk_cat_cigarette)
    "bidi" -> stringResource(R.string.stk_cat_bidi)
    "lighter" -> stringResource(R.string.stk_cat_lighter)
    "match" -> stringResource(R.string.stk_cat_match)
    else -> code
}

/** The unit word a category is counted in when no row of it is on screen (docs/34 s4.2). */
private fun fieldUnitKey(code: String): String = when (code) { "lighter" -> "box"; "match" -> "dozen"; else -> "packet" }

/** The order the groups appear in (screens-sr s4): cigarette, bidi, lighter, match, then anything else by code. */
private fun categoryRank(code: String): Int = when (code) { "cigarette" -> 0; "bidi" -> 1; "lighter" -> 2; "match" -> 3; else -> 4 }

/**
 * The Stock screen content (F-SR-014, sr/stock.webp): the column head (SKU, Issue, Stock), one kit [PackCard] per SKU (packshot with
 * the packs badge, SKU code, red minus, underlined Issue field, purple plus, the stock figure), the purple totals panel by category
 * (the unit as a caption under each category) and the Save and Print buttons. The host frame supplies the top bar and the printer badge.
 * Save never waits for the printer or the network (Q-UI-03); Print is grey until a printer is connected and the slip is saved.
 */
@Composable
fun StockContent(
    rows: List<StockRow>,
    totals: List<CategoryTotal>,
    message: StockMessage?,
    slipNotPrinted: Boolean,
    onIssue: (skuId: Long, qty: Int) -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
    softCeiling: Long = StockLoad.DEFAULT_SOFT_CEILING,
    onPrint: (() -> Unit)? = null,
    printEnabled: Boolean = true,
    /** Why Print is disabled; null derives it from [printEnabled] (false reads as the printer being off). */
    printBlock: StockPrintBlock? = null,
    /** "synced at" caption of the empty state, when the host knows it. */
    syncedAt: String? = null,
    /**
     * The SR look of the old app (D-PAR-SR1-02, corrected by D-PAR-SR1-05): every packshot carries one badge, the packs ISSUED on that row
     * (sr/stock.webp: Avon 1,000 sticks issued shows 50 while the stock column shows 720). The column heads follow the figure: "স্টক" only
     * when the figure is the on-hand stock. Fail-closed: a host that does not pass true (AMO) keeps its recorded badge rule.
     */
    srParity: Boolean = false,
) {
    val look = LocalAronLook.current
    val hasChange = rows.any { it.entered > 0 }
    // sticks entry: an issue is whole packs only (a multiple of the pack's sticks); Save waits until every row is
    val notWholePacks = srParity && rows.any { it.entered % packStep(it) != 0L }
    // a count that is not whole packs is refused at Save with a manual-style dialog; the typed value stays for correction
    val wholeDialogState = androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    if (wholeDialogState.value) {
        val bad = rows.firstOrNull { it.entered % packStep(it) != 0L }
        com.aktcl.aron.core.ui.AronManualDialog(
            com.aktcl.aron.core.ui.ManualDialogKind.Warning, null,
            stringResource(R.string.stk_whole_packs, (bad?.let { packStep(it) } ?: 1L).toString()),
            stringResource(R.string.stk_ok), { wholeDialogState.value = false },
        )
    }
    // the key figure is the stock in the bag only when the host supplies it; otherwise it is the total load, and says so
    val hasStock = rows.any { it.stockBase != null }
    val block = printBlock ?: if (printEnabled) null else StockPrintBlock.PRINTER_OFF
    val ordered = rows.sortedBy { categoryRank(it.sku.categoryCode) }
    Column(modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxWidth()) {
            // the printer badge hangs half below the bar (sr/stock.webp): keep its band clear of the banners
            Spacer(Modifier.height(24.dp))
            Column(Modifier.padding(horizontal = AronTokens.Space.Screen, vertical = AronTokens.Space.S), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
                when (message) {
                    // the saved state is the Save button ("Saved") and the Print button turning active: no banner pushes the list down
                    StockMessage.SAVED -> Unit
                    StockMessage.ALREADY_SAVED -> AronBanner(stringResource(R.string.stk_already_saved), Modifier.testTag(StockTags.MESSAGE), BannerKind.Info)
                    StockMessage.REFUSED_SAME_VALUES -> AronBanner(stringResource(R.string.stk_refused), Modifier.testTag(StockTags.MESSAGE), BannerKind.Warning)
                    StockMessage.NOTHING_ENTERED -> AronBanner(stringResource(R.string.stk_nothing), Modifier.testTag(StockTags.MESSAGE), BannerKind.Warning)
                    StockMessage.NOT_CHECKED_IN -> AronBanner(stringResource(R.string.stk_not_checked_in), Modifier.testTag(StockTags.MESSAGE), BannerKind.Warning)
                    StockMessage.CHECKED_OUT -> AronBanner(stringResource(R.string.stk_checked_out), Modifier.testTag(StockTags.MESSAGE), BannerKind.Warning)
                    StockMessage.SAVE_FAILED -> AronBanner(stringResource(R.string.stk_save_failed), Modifier.testTag(StockTags.MESSAGE), BannerKind.Error)
                    StockMessage.PRINT_FAILED -> AronBanner(
                        stringResource(R.string.stk_print_failed), Modifier.testTag(StockTags.MESSAGE), BannerKind.Warning,
                        actionLabel = if (onPrint != null) stringResource(R.string.stk_retry) else null, onAction = onPrint,
                    )
                    null -> Unit
                }
                if (slipNotPrinted && message != StockMessage.SAVED) AronBanner(stringResource(R.string.stk_slip_not_printed), kind = BannerKind.Warning)
            }
            if (rows.isEmpty()) {
                // scrolls: at a large font the docked totals panel leaves little room and the words must stay reachable
                Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                    AronEmptyState(stringResource(R.string.stk_empty), icon = AronIcons.Stock, syncedAt = syncedAt)
                }
            } else {
                PackListHeader(
                    sku = stringResource(R.string.stk_col_sku), quantity = stringResource(R.string.stk_col_issue),
                    stock = stringResource(if (hasStock) R.string.stk_col_stock else R.string.stk_col_loaded_short), stockCentered = true,
                )
                LazyColumn(
                    Modifier.weight(1f).testTag(StockTags.LIST),
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(ordered, key = { it.sku.skuId }, contentType = { "sku" }) { r -> StockSkuRow(r, softCeiling, onIssue, srParity) }
                }
            }
        }
        // the purple panel and the buttons, docked at the bottom (sr/stock.webp)
        val reason = listOfNotNull(
            if (!hasChange && !srParity) stringResource(R.string.stk_reason_no_change) else null, // Apsis shows no such line
            when {
                onPrint == null -> null
                block == StockPrintBlock.SAVE_FIRST -> stringResource(R.string.stk_reason_save_first)
                block == StockPrintBlock.PRINTER_OFF -> stringResource(R.string.stk_reason_connect_printer)
                else -> null
            },
        ).takeIf { it.isNotEmpty() }?.joinToString(stringResource(R.string.stk_reason_join))
        Column(Modifier.fillMaxWidth().panelBackground(look).windowInsetsPadding(WindowInsets.navigationBars)) {
            StockTotals(rows, totals, hasStock, srParity)
            if (reason != null) Text(reason, color = look.onPanelMuted, fontSize = 12.sp, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp))
            Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                AronPrimaryButton(
                    stringResource(if (!srParity && message == StockMessage.SAVED && !hasChange) R.string.stk_saved_short else R.string.stk_save), { if (notWholePacks) wholeDialogState.value = true else onSave() }, Modifier.weight(1f).testTag(StockTags.SAVE), enabled = hasChange, glyph = ButtonGlyph.Save,
                )
                AronSecondaryButton(
                    stringResource(R.string.stk_print_short), { onPrint?.invoke() }, Modifier.weight(1f).testTag(StockTags.PRINT),
                    enabled = onPrint != null && block == null, glyph = ButtonGlyph.Print,
                )
            }
        }
    }
}

/** The kit's pack category of a category code (the colour of the neutral silhouette when no packshot is cached). */
internal fun packCategoryOf(code: String): PackCategory = when (code) {
    "bidi" -> PackCategory.Bidi
    "lighter" -> PackCategory.Lighter
    "match" -> PackCategory.Match
    else -> PackCategory.Cigarette
}

/** Typed digits (Latin or Bangla) to an Issue quantity; empty reads as zero. */
internal fun parseQty(text: String): Int =
    text.filter(Char::isDigit).fold(0L) { acc, ch -> (acc * 10 + Character.digit(ch, 10)).coerceAtMost(StockLoad.MAX_ENTRY) }.toInt()

/** The step of an issue quantity: one pack's sticks for cigarettes and bidi counted in sticks, else one. */
private fun packStep(r: StockRow): Long = com.aktcl.aron.rules.EntryUnits.wholePackStep(r.sku.categoryCode, r.sku.basePerPack.coerceAtLeast(1), r.entry).toLong().coerceAtLeast(1L)

/** The one meaning of the SR badge: whole packs issued on the row (entered in packets or boxes: the quantity; entered loose: quantity / pack size). */
private fun issuedPacks(r: StockRow): Long = if (r.entry.unit == QtyUnit.PACK || r.sku.basePerPack <= 1) r.entered else r.entered / r.sku.basePerPack

/**
 * One SKU row (sr/stock.webp): the kit [PackCard]. The packs badge is the packs equivalent of the key figure when the SKU is
 * packed (Q-UI-11). Each control carries its own TalkBack label with the SKU name (minus, the Issue field, plus).
 */
@Composable
private fun StockSkuRow(r: StockRow, softCeiling: Long, onIssue: (Long, Int) -> Unit, srParity: Boolean) {
    val look = LocalAronLook.current
    val unit = entryUnitLabel(r.labelKey)
    val figure = r.figureEntry
    // the badge counted packs while quantities were sticks; with packets entered the quantity IS the packs, so only a loose-entry SKU shows it
    val packs = if (r.entry.unit != QtyUnit.PACK && r.sku.basePerPack > 1) figure / r.sku.basePerPack else null
    val max = StockLoad.MAX_ENTRY.toInt()
    val step = if (srParity) packStep(r).toInt() else 1
    val name = r.sku.shortName
    val entered = r.entered.toInt()
    Column(Modifier.testTag(StockTags.row(r.sku.skuId))) {
        PackCard(
            skuId = r.sku.skuId.toString(), skuCode = r.sku.code,
            quantity = localizedNumber(r.entered), onQuantityChange = { onIssue(r.sku.skuId, parseQty(it).coerceIn(0, max)) },
            onMinus = { onIssue(r.sku.skuId, (entered - step).coerceAtLeast(0)) }, onPlus = { onIssue(r.sku.skuId, (entered + step).coerceAtMost(max)) },
            stock = localizedNumber(figure) + com.aktcl.aron.core.ui.remSuffix(r.figureRemainderBase),
            minusLabel = stringResource(R.string.stk_less) + ", " + name, plusLabel = stringResource(R.string.stk_more) + ", " + name,
            quantityLabel = name + ", " + stringResource(R.string.stk_col_issue) + ", " + unit,
            packBadge = (if (srParity) issuedPacks(r) else packs)?.let { localizedNumber(it) }, // sr/stock.webp: the purple count badge on every packshot (D-PAR-SR1-02); entered in packets, it is the packet count
            caption = if (srParity) null else unit, // Apsis 14: no unit tag under the SKU
            category = packCategoryOf(r.sku.categoryCode),
            minusEnabled = entered > 0, plusEnabled = entered < max,
        )
        if (srParity && r.entered % packStep(r) != 0L) {
            Text(stringResource(R.string.stk_whole_packs, packStep(r).toString()), color = look.red, fontSize = 13.sp, modifier = Modifier.padding(start = 16.dp, top = 4.dp, end = 16.dp))
        }
        if (r.entered > softCeiling) {
            Text(stringResource(R.string.stk_high), color = look.red, fontSize = 13.sp, modifier = Modifier.padding(start = 16.dp, top = 4.dp, end = 16.dp))
        }
    }
}

/**
 * The totals panel (ক্যাটাগরি / মোট ইস্যু / স্টক): all four categories, zeros included, the unit in the label. Issued is today's
 * total in base units; stock is the bag after the issue being entered when the host supplies it, else the total load.
 */
@Composable
private fun StockTotals(rows: List<StockRow>, totals: List<CategoryTotal>, hasStock: Boolean, srParity: Boolean = false) {
    // one line per category and unit (a category with SKUs in different units is never added together); issued and stock keep
    // the base remainder: "6+10". A category with no row shows a zero line in its field unit.
    val cats = listOf("cigarette", "bidi", "lighter", "match")
    val lines = cats.flatMap { code ->
        val of = rows.filter { it.sku.categoryCode == code }
        if (of.isEmpty()) listOf(TotalsLine(categoryLabel(code), listOf(localizedNumber(0), localizedNumber(0)), caption = if (srParity) null else entryUnitLabel(fieldUnitKey(code))))
        else of.groupBy { it.labelKey }.map { (key, rs) ->
            TotalsLine(
                categoryLabel(code),
                listOf(
                    localizedNumber(rs.sumOf { it.loadedEntry + it.entered }) + com.aktcl.aron.core.ui.remSuffix(rs.sumOf { it.loadedRemainderBase }),
                    localizedNumber(rs.sumOf { it.figureEntry }) + com.aktcl.aron.core.ui.remSuffix(rs.sumOf { it.figureRemainderBase }),
                ),
                caption = if (srParity) null else entryUnitLabel(key),
            )
        }
    }
    TotalsPanel(
        header = TotalsLine(
            stringResource(R.string.stk_col_category),
            listOf(stringResource(R.string.stk_col_total_issue), stringResource(if (hasStock) R.string.stk_col_stock else R.string.stk_col_loaded)),
        ),
        lines = lines, modifier = Modifier.testTag(StockTags.TOTALS),
    )
}
