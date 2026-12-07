package com.aktcl.aron.core.ui.aron

import androidx.compose.foundation.background
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aktcl.aron.core.ui.AronLook
import com.aktcl.aron.core.ui.LocalSrManualLook
import com.aktcl.aron.core.ui.SrDim
import com.aktcl.aron.core.ui.SrType
import com.aktcl.aron.core.ui.srBold
import com.aktcl.aron.core.ui.srDp
import com.aktcl.aron.core.ui.srSp
import com.aktcl.aron.core.ui.LocalAronLook
import com.aktcl.aron.core.ui.aron.Glyph.caretDown

/**
 * One row of a [TotalsPanel] or a [SummaryTable] subtotal: a [label] and its figures, already localised; [caption] is an optional
 * small unit shown inline after the label in the totals panel (`লাইটার · পিস`; `স্টিক`, `পিস`, `ডজন`).
 */
@Immutable
data class TotalsLine(val label: String, val values: List<String>, val caption: String? = null)

/**
 * The solid purple totals panel docked above the Stock and Sale buttons (PARITY-SPEC s2.7, sr/stock.webp): the [header] row in 12 sp
 * (`ক্যাটাগরি / মোট ইস্যু / স্টক`), then one 22 sp white row per category in [lines]; figures right-aligned. Put it in
 * [AronScaffold]'s `bottomPanel`.
 */
@Composable
fun TotalsPanel(header: TotalsLine, lines: List<TotalsLine>, modifier: Modifier = Modifier) {
    val look = LocalAronLook.current
    // R-PAR-AMO-07 (D-PAR-SR1-08): a look with a panel ramp (AMO) lets the ramp of the host Column show through the totals block, one continuous
    // ramp down to the buttons (a second ramp of its own would restart and leave a seam); every other look keeps the solid panel, so SR, TSO and Sunlight are unchanged
    Column(modifier.fillMaxWidth().then(if (look.panelTop != null) Modifier else Modifier.background(look.panel)).padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
        TotalsRow(header, srSp(SrType.TotalsHeader, 13f), look.onPanelMuted)
        lines.forEach { TotalsRow(it, srSp(SrType.TotalsRow, 22f), look.onPanel) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TotalsRow(line: TotalsLine, size: TextUnit, color: Color) {
    // rows as tight as sr/stock.webp (pitch about 1.6 x the glyph height; the Bangla face's own line box is about 1.8)
    val lineHeight = size * 1.25f
    Row(Modifier.fillMaxWidth().padding(vertical = 1.dp), verticalAlignment = Alignment.CenterVertically) {
        // the unit sits inline after the category (`লাইটার · পিস`, Vision QA), keeping the panel compact
        // label and unit stay separate text nodes (screens and tests find the category by its own text); the unit wraps under it
        // only when large text leaves no room
        FlowRow(Modifier.weight(1.3f)) {
            Text(line.label, style = lookStyle(size, color = color).copy(lineHeight = lineHeight), modifier = Modifier.alignByBaseline())
            if (line.caption != null) {
                val unit = lookStyle(srSp(SrType.TotalsUnit, 12f), color = LocalAronLook.current.onPanelMuted)
                Text(" · ", style = unit, modifier = Modifier.alignByBaseline().clearAndSetSemantics { })
                Text(line.caption, style = unit, modifier = Modifier.alignByBaseline())
            }
        }
        line.values.forEach { Text(it, style = lookStyle(size, color = color, align = TextAlign.End).copy(lineHeight = lineHeight), modifier = Modifier.weight(1f)) }
    }
}

/**
 * The white rounded-rectangle "select a retailer" field with its caret (PARITY-SPEC s2.9, sr/sale-select.png). Shows [value] or the grey
 * [placeholder]; [onClick] opens the caller's list (use this form for long retailer lists with search). [softCorners] caps the corner at 26 dp so a wrapped name is not clipped by a half-height arc; [readOnly] draws the chosen retailer as a plain pill: no caret, no tap, no dropdown role (the call-start and sale screens, where the outlet is already fixed).
 */
@Composable
fun RetailerPickerField(value: String?, placeholder: String, onClick: () -> Unit, modifier: Modifier = Modifier, readOnly: Boolean = false, softCorners: Boolean = false) {
    val look = LocalAronLook.current
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = srDp(SrDim.PickerHeight, 52.dp))
            .clip(RoundedCornerShape(srDp(SrDim.PickerRadius, 12.dp))) // G3 (SR parity): the vendor's dropdown is a white rounded rectangle with a small caret, never a pill; [softCorners] is kept for callers
            .background(look.card)
            .then(if (readOnly) Modifier else Modifier.clickable(role = Role.DropdownList, onClick = onClick))
            .padding(start = 20.dp, end = if (readOnly) 20.dp else 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(value ?: placeholder, style = lookStyle(srSp(SrType.Dropdown, 17f), color = if (value == null) look.hint else look.ink), modifier = Modifier.weight(1f))
        if (!readOnly) GlyphCanvas(Modifier.size(24.dp)) { caretDown(look.caret) }
    }
}

/**
 * [RetailerPickerField] with its own drop-down of [options] (each shown by [optionLabel]); [onSelect] gets the chosen one. For a few
 * dozen retailers; a route of hundreds should use the field with a searchable sheet.
 */
@Composable
fun <T> RetailerPicker(
    selected: T?,
    options: List<T>,
    optionLabel: (T) -> String,
    placeholder: String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    softCorners: Boolean = false,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        RetailerPickerField(selected?.let(optionLabel), placeholder, onClick = { expanded = true }, softCorners = softCorners)
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(optionLabel(option), style = lookStyle(srSp(SrType.Dropdown, 17f))) }, onClick = { expanded = false; onSelect(option) })
            }
        }
    }
}

/**
 * The A-Z retailer filter (PARITY-SPEC s2.9, sr/sale-select.png): a dark `#505050` 12 dp panel, white 20 sp [letters] (pass the
 * localised "All" first), rows centred and wrapped, the [selected] one on a vertical gradient rounded square. Each letter is a 48 dp
 * target; [letterDescription] gives its TalkBack text (default: the letter itself).
 */
@Composable
fun LetterFilterBar(
    letters: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    letterDescription: ((String) -> String)? = null,
) {
    val look = LocalAronLook.current
    CenteredWrap(modifier.fillMaxWidth().clip(RoundedCornerShape(srDp(SrDim.LetterPanelRadius, AronLook.CardRadius))).background(look.panelDark).padding(horizontal = srDp(4.dp, 8.dp), vertical = srDp(0.dp, 8.dp))) { // Apsis 19: two rows of 11, 73 px each
        letters.forEach { letter ->
            val on = letter == selected
            Box(
                Modifier
                    .padding(srDp(2.5.dp, 2.dp))
                    .sizeIn(minWidth = srDp(SrDim.LetterChipW, AronLook.Touch), minHeight = srDp(SrDim.LetterChipH, AronLook.Touch))
                    .clip(RoundedCornerShape(srDp(SrDim.LetterChipRadius, 12.dp)))
                    .then(if (on) Modifier.background(look.verticalBrush()) else Modifier)
                    .clickable(role = Role.Tab, onClick = { onSelect(letter) })
                    .semantics {
                        this.selected = on
                        if (letterDescription != null) contentDescription = letterDescription(letter)
                    }
                    .padding(horizontal = srDp(5.dp, 10.dp), vertical = srDp(2.dp, 4.dp)),
                contentAlignment = Alignment.Center,
            ) { Text(letter, style = lookStyle(srSp(SrType.LetterBar, 20f), color = Color.White, align = TextAlign.Center)) }
        }
    }
}

/** Lays children out left to right, wrapping, each row centred (the letter rows of sr/sale-select.png). */
@Composable
private fun CenteredWrap(modifier: Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val placeables = measurables.map { it.measure(loose) }
        val maxWidth = if (constraints.hasBoundedWidth) constraints.maxWidth else placeables.sumOf { it.width }
        val rows = mutableListOf<List<Placeable>>()
        var current = mutableListOf<Placeable>()
        var width = 0
        placeables.forEach { p ->
            if (current.isNotEmpty() && width + p.width > maxWidth) {
                rows += current
                current = mutableListOf()
                width = 0
            }
            current += p
            width += p.width
        }
        if (current.isNotEmpty()) rows += current
        val height = rows.sumOf { row -> row.maxOf { it.height } }
        layout(maxWidth, height.coerceIn(constraints.minHeight, constraints.maxHeight)) {
            var y = 0
            rows.forEach { row ->
                var x = (maxWidth - row.sumOf { it.width }) / 2
                row.forEach { p -> p.placeRelative(x, y); x += p.width }
                y += row.maxOf { it.height }
            }
        }
    }
}

/** One SKU of a [SummaryTable]: its [title] (purple 20 sp) over the figures of [values], one per column. */
@Immutable
data class SummaryRow(val title: String, val values: List<String>)

/** A line of the totals block under a [SummaryTable] (`সর্বমোট`, `ডিসকাউন্ট এবং অন্যান্য (-)`): purple bold 20 sp, value at the end. */
@Immutable
data class SummaryTotal(val label: String, val value: String)

private fun cellAlign(index: Int, count: Int): TextAlign = when (index) {
    0 -> TextAlign.Start
    count - 1 -> TextAlign.End
    else -> TextAlign.Center
}

/**
 * A cell text that never breaks inside a word: it shrinks from the style's size (down to [minSize]) until its longest word fits the
 * cell, then wraps only between words (sr/summary.png keeps "৪,৬৮৭.৫০৳" and "ডিসকাউন্ট" whole on 360 dp).
 */
@Composable
internal fun FitText(text: String, style: TextStyle, minSize: TextUnit, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE, oneLineDown: TextUnit? = null) {
    BoxWithConstraints(modifier) {
        val measurer = rememberTextMeasurer()
        val maxPx = constraints.maxWidth
        val size = remember(text, style, maxPx, minSize, oneLineDown) {
            val fits = { t: String, sp: Float -> measurer.measure(t, style.copy(fontSize = sp.sp), softWrap = false, maxLines = 1).size.width <= maxPx }
            // [oneLineDown]: keep the whole text on one line while that needs no smaller size than this (a SKU code), else wrap
            var oneLine = style.fontSize.value
            val floor = oneLineDown?.value
            if (floor != null) {
                while (oneLine > floor && !fits(text, oneLine)) oneLine -= 0.5f
                if (fits(text, oneLine)) return@remember oneLine
            }
            val words = text.split(' ').filter { it.isNotEmpty() }
            var sp = floor ?: style.fontSize.value
            while (sp > minSize.value && words.any { !fits(it, sp) }) sp -= 0.5f
            sp
        }
        Text(text, style = style.copy(fontSize = size.sp), maxLines = maxLines, modifier = Modifier.fillMaxWidth())
    }
}

/** Column weights of the six-column day summary at 360 dp (memo, quantity, value, discount, net value, return). */
private val SummaryWeights6 = listOf(0.7f, 0.9f, 1.4f, 1.2f, 1.4f, 0.8f)

/**
 * The day summary table (PARITY-SPEC s2.10, sr/summary.png): a dark grey ramp header row of [headers] (white medium 11 sp on one line,
 * shrinking to 8 sp; square top-left, rounded top-right), one block per [rows] item (the SKU name in purple 20 sp over its figures, 14 sp) on alternating white and
 * `#F0F0F0`, then the category [subtotals] in purple (the label takes the first column, its values the rest), then the [totals] block.
 * [weights] set the column widths (default: the six-column summary weights, else equal); no cell breaks inside a word or a number, it
 * shrinks instead. Not lazy (one day's SKUs); put it in a scrolling column with `AronPrimaryButton(reverse = true, glyph = Print)` under it.
 */
@Composable
fun SummaryTable(
    headers: List<String>,
    rows: List<SummaryRow>,
    modifier: Modifier = Modifier,
    subtotals: List<TotalsLine> = emptyList(),
    totals: List<SummaryTotal> = emptyList(),
    weights: List<Float>? = null,
) {
    val look = LocalAronLook.current
    val n = headers.size
    val w = weights ?: if (n == SummaryWeights6.size) SummaryWeights6 else List(n) { 1f }
    // sr/summary.png: the table's top-left corner is square, the top-right rounded
    val tableShape = RoundedCornerShape(topStart = 0.dp, topEnd = AronLook.CardRadius, bottomEnd = AronLook.CardRadius, bottomStart = AronLook.CardRadius)
    Column(modifier.fillMaxWidth().clip(tableShape).background(look.card)) {
        // header row about 25 units tall, a left-to-right grey ramp, small one-line labels (about 0.75 of the figures)
        Row(
            Modifier.fillMaxWidth().background(Brush.horizontalGradient(listOf(look.tableHeaderStart, look.tableHeaderMid, look.tableHeaderEnd)))
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            headers.forEachIndexed { i, h ->
                FitText(h, lookStyle(srSp(SrType.SummaryHeader, 11f), medium = true, color = Color.White, align = cellAlign(i, n)), 7.sp, Modifier.weight(w[i]).padding(horizontal = 1.dp), maxLines = 2, oneLineDown = 8.sp)
            }
        }
        rows.forEachIndexed { r, row ->
            Column(Modifier.fillMaxWidth().background(if (r % 2 == 0) look.card else look.rowAlt).padding(horizontal = 10.dp, vertical = 10.dp)) {
                Text(row.title, style = lookStyle(srSp(SrType.SummarySku, 20f), color = look.purple))
                Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    row.values.forEachIndexed { i, v -> FitText(v, lookStyle(srSp(SrType.SummaryFigure, 14f), color = look.ink, align = cellAlign(i, n)), 7.sp, Modifier.weight(w[i]).padding(horizontal = 1.dp)) }
                }
            }
        }
        if (subtotals.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().background(look.rowAlt).padding(horizontal = 10.dp, vertical = 8.dp)) {
                subtotals.forEach { line ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        // never below 11 sp (ui-sr-b: labels shrank to a few sp at 360 dp); a longer label wraps between words instead
                        FitText(line.label, lookStyle(srSp(SrType.SummaryFigure + 2f, 16f), color = look.purple), 11.sp, Modifier.weight(w[0]).padding(horizontal = 1.dp), oneLineDown = 11.sp)
                        line.values.forEachIndexed { i, v ->
                            FitText(v, lookStyle(srSp(SrType.SummaryFigure, 14f), color = look.purple, align = cellAlign(i + 1, n)), 7.sp, Modifier.weight(w.getOrElse(i + 1) { 1f }).padding(horizontal = 1.dp))
                        }
                    }
                }
            }
        }
        if (totals.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().background(look.rowAlt).padding(horizontal = 12.dp, vertical = 8.dp)) {
                totals.forEach { t ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(t.label, style = lookStyle(srSp(SrType.SummaryTotal, 20f), bold = true, color = look.purple), modifier = Modifier.weight(1f))
                        Text(t.value, style = lookStyle(srSp(SrType.SummaryTotal, 20f), bold = true, color = look.purple, align = TextAlign.End), modifier = Modifier.padding(start = 12.dp))
                    }
                }
            }
        }
    }
}

/**
 * A plain data table (sr/sales-submit.png): a solid purple header rounded at the top ([headers], white bold 22 sp), then white rows
 * with a thin rule, 18 sp. The first column is start-aligned, the others centred; [weights] (one per column, default first 2.75, rest
 * 1: the reference's column centres at 70 % and 91 %) set the column widths. Not lazy: for short tables such as the five submit rows.
 */
@Composable
fun AronDataTable(headers: List<String>, rows: List<List<String>>, modifier: Modifier = Modifier, weights: List<Float>? = null) {
    val look = LocalAronLook.current
    val w = weights ?: List(headers.size) { if (it == 0) 2.75f else 1f }
    val align = { i: Int -> if (i == 0) TextAlign.Start else TextAlign.Center }
    Column(modifier.fillMaxWidth()) {
        val topR = srDp(9.dp, AronLook.CardRadius)
        val top = RoundedCornerShape(topStart = topR, topEnd = topR)
        Row(Modifier.fillMaxWidth().clip(top).background(look.panel).heightIn(min = srDp(SrDim.TableHeaderHeight, 0.dp)).padding(horizontal = 12.dp, vertical = srDp(6.dp, 10.dp)), verticalAlignment = Alignment.CenterVertically) {
            headers.forEachIndexed { i, h -> Text(h, style = lookStyle(srSp(SrType.TableHeader, 22f), bold = srBold(false, true), color = look.onPanel, align = align(i)), modifier = Modifier.weight(w[i])) }
        }
        rows.forEach { row ->
            Row(
                Modifier.fillMaxWidth().background(look.card).drawBehind { drawRect(look.rowRule, Offset(0f, size.height - 1.dp.toPx()), Size(size.width, 1.dp.toPx())) }
                    .heightIn(min = srDp(SrDim.TableRowHeight, 0.dp)).padding(horizontal = 12.dp, vertical = srDp(4.dp, 7.dp)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                row.forEachIndexed { i, cell -> Text(cell, style = lookStyle(srSp(SrType.TableCell, 18f), color = look.ink, align = align(i)), modifier = Modifier.weight(w[i])) }
            }
        }
    }
}
