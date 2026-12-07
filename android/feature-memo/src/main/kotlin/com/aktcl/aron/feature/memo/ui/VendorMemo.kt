package com.aktcl.aron.feature.memo.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.aktcl.aron.core.ui.AronIcons
import com.aktcl.aron.core.ui.AronLook
import com.aktcl.aron.core.ui.AronTokens
import com.aktcl.aron.core.ui.LocalAronLook
import com.aktcl.aron.core.ui.ManualAmberBrush
import com.aktcl.aron.core.ui.ManualGradientButton
import com.aktcl.aron.core.ui.MoneyText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.aktcl.aron.feature.memo.R

/**
 * Lane P-SR2: the vendor's memo screen pieces (owner's manual 36 and 38), used by the SR through `vendorLayout`; the AMO and TSO keep
 * their own layout. The bar gradient, the dark letter bar and the light-grey subtotal block come from the look tokens, so Sunlight
 * turns them solid and keeps the key figures at the kit's contrast.
 */
@Composable
internal fun vendorBarBrush(): Brush {
    val look = LocalAronLook.current
    return Brush.horizontalGradient(listOf(look.barStart, look.barMid, look.barEnd))
}

/** The dark rounded letter bar: "All" in a gradient chip and the letters of the memo's SKUs, wrapping onto a second row. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VendorLetterBar(letters: List<Char>, selected: Char?, onPick: (Char?) -> Unit) {
    if (letters.size < 2) return
    val look = LocalAronLook.current
    FlowRow(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(AronLook.CardRadius)).background(look.panelDark).padding(horizontal = AronTokens.Space.S, vertical = AronTokens.Space.Xs),
        horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.Xs), verticalArrangement = Arrangement.Center,
    ) {
        @Composable
        fun chip(text: String, on: Boolean, pick: () -> Unit) {
            Box(
                Modifier.heightIn(min = AronLook.Touch).widthIn(min = AronLook.Touch).clip(RoundedCornerShape(8.dp))
                    .then(if (on) Modifier.background(vendorBarBrush()) else Modifier)
                    .clickable(role = Role.Button, onClick = pick).padding(horizontal = AronTokens.Space.M),
                contentAlignment = Alignment.Center,
            ) { Text(text, style = MaterialTheme.typography.labelLarge, color = if (on) look.onBar else Color.White) }
        }
        chip(stringResource(R.string.memo_letter_all), selected == null) { onPick(null) }
        letters.forEach { c -> chip(c.toString(), selected == c) { onPick(c) } }
    }
}

/** The lines table: gradient header (SKU, quantity, price), rows, a light-grey category block and the bold white total row. */
@Composable
internal fun VendorTable(
    lines: List<Triple<String, String, String>>,
    subtotals: List<Triple<String, String, String>>,
    totalName: String, totalValue: String, totalQty: String = "",
) {
    val look = LocalAronLook.current
    val stacked = tablesStacked()
    // Apsis 36: the head is a vertical red-to-purple ramp with square top corners, the rows end in the grey category strip (no extra total row)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(bottomStart = AronLook.CardRadius, bottomEnd = AronLook.CardRadius)).background(look.card)) {
        Row(
            Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(look.barStart, look.barEnd))).heightIn(min = 36.dp).padding(horizontal = AronTokens.Space.M, vertical = AronTokens.Space.S),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S),
        ) {
            Text(stringResource(R.string.memo_col_sku), style = MaterialTheme.typography.labelLarge, color = look.onBar, modifier = Modifier.weight(1f))
            Text(stringResource(R.string.memo_col_qty), style = MaterialTheme.typography.labelLarge, color = look.onBar, textAlign = TextAlign.End, modifier = if (stacked) Modifier else Modifier.widthIn(min = 72.dp))
            Text(stringResource(R.string.memo_col_price_plain), style = MaterialTheme.typography.labelLarge, color = look.onBar, textAlign = TextAlign.End, modifier = if (stacked) Modifier else Modifier.widthIn(min = 72.dp))
        }
        Column(Modifier.padding(vertical = AronTokens.Space.S), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
            lines.forEach { (n, q, v) -> TableRow(n, q, v) }
        }
        if (subtotals.isNotEmpty()) Column(Modifier.fillMaxWidth().background(look.rowAlt).padding(vertical = AronTokens.Space.S), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.Xs)) {
            subtotals.forEach { (n, q, v) -> SubtotalRow(n, q, v) }
        }
        if (totalName.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(horizontal = AronTokens.Space.M, vertical = AronTokens.Space.M), verticalAlignment = Alignment.CenterVertically) {
            Text(totalName, style = MaterialTheme.typography.titleSmall, color = look.ink, modifier = Modifier.weight(1f))
            if (totalQty.isNotEmpty()) MoneyText(totalQty, Modifier.widthIn(min = 72.dp), style = MaterialTheme.typography.titleSmall, color = look.ink, textAlign = TextAlign.End)
            MoneyText(totalValue, Modifier.widthIn(min = 72.dp), style = MaterialTheme.typography.titleSmall, color = look.ink, textAlign = TextAlign.End)
        }
    }
}

@Composable
private fun SubtotalRow(name: String, qty: String, value: String) {
    val look = LocalAronLook.current
    Row(Modifier.fillMaxWidth().padding(horizontal = AronTokens.Space.M), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
        Text(name, style = MaterialTheme.typography.bodyMedium, color = look.ink, modifier = Modifier.weight(1f))
        MoneyText(qty, Modifier.widthIn(min = 72.dp), style = MaterialTheme.typography.bodyMedium, color = look.ink, textAlign = TextAlign.End)
        MoneyText(value, Modifier.widthIn(min = 72.dp), style = MaterialTheme.typography.bodyMedium, color = look.ink, textAlign = TextAlign.End)
    }
}

/** "মোট QC" and "সর্বমোট": two plain purple lines under the table, no card (manual 36, 38). */
@Composable
internal fun VendorTotals(qcLine: String, grandTotal: String, discountLine: String? = null) {
    Column(Modifier.fillMaxWidth().padding(horizontal = AronTokens.Space.M, vertical = AronTokens.Space.M), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.L)) {
        if (discountLine != null) VendorTotalLine(stringResource(R.string.memo_total_discount), discountLine)
        VendorTotalLine(stringResource(R.string.memo_total_qc), qcLine)
        VendorTotalLine(stringResource(R.string.memo_grand_total), grandTotal)
    }
}

@Composable
private fun VendorTotalLine(label: String, value: String) {
    val look = LocalAronLook.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        // Apsis 36: the three lines are the larger purple text
        Text(label, style = MaterialTheme.typography.titleMedium, color = look.purple, modifier = Modifier.weight(1f))
        MoneyText(value, style = MaterialTheme.typography.titleMedium, color = look.purple, textAlign = TextAlign.End)
    }
}

/** The credit box (manual 38): dashed red edge, the card icon over the red sentence, a thin red divider, the small dark-green pill "পরিশোধিত করুন". */
@Composable
internal fun VendorDueBox(canMarkPaid: Boolean, onMarkPaid: () -> Unit) {
    val look = LocalAronLook.current
    val red = look.red
    Row(
        Modifier.fillMaxWidth().height(IntrinsicSize.Min).drawBehind {
            drawRoundRect(red, cornerRadius = CornerRadius(12.dp.toPx()), style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f))))
        }.padding(AronTokens.Space.L),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.M),
    ) {
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(AronTokens.Space.Xs)) {
            Icon(AronIcons.Wallet, contentDescription = null, tint = Color(0xFFFFB300), modifier = Modifier.size(AronTokens.Size.Icon))
            // Apsis 38: the sentence alone; the amount lives in the shop field above, so the box repeats no figure
            Text(stringResource(R.string.memo_credit_title), style = MaterialTheme.typography.bodyMedium, color = red, textAlign = TextAlign.Center)
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(red))
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            if (canMarkPaid) Box(
                Modifier.clip(RoundedCornerShape(50)).background(Color(0xFF00793F)).clickable(role = Role.Button, onClick = onMarkPaid)
                    .heightIn(min = 40.dp).padding(horizontal = AronTokens.Space.L, vertical = AronTokens.Space.S),
                contentAlignment = Alignment.Center,
            ) { Text(stringResource(R.string.memo_mark_paid), style = MaterialTheme.typography.bodyMedium, color = Color.White, textAlign = TextAlign.Center) }
        }
    }
}

/** The pencil "এডিট" button, yellow to orange as Apsis 36 to 38: the glyph sits beside the word. */
@Composable
internal fun VendorEditButton(enabled: Boolean, onEdit: () -> Unit, modifier: Modifier = Modifier) {
    ManualGradientButton(
        stringResource(R.string.memo_edit), ManualAmberBrush, onEdit, modifier.heightIn(min = AronLook.ButtonHeight), enabled = enabled,
        leading = { Icon(AronIcons.Edit, contentDescription = null, tint = Color.White, modifier = Modifier.size(AronTokens.Size.IconSmall)) },
    )
}

/** The discount table of Apsis 36: a dark "ডিসকাউন্ট" tab over a dark-headed table (SKU, quantity, value), rows and a bold "মোট" row. */
@Composable
internal fun VendorDiscountTable(rows: List<Triple<String, String, String>>, totalQty: String, totalValue: String) {
    val look = LocalAronLook.current
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.clip(RoundedCornerShape(topStart = AronLook.CardRadius, topEnd = AronLook.CardRadius)).background(look.panelDark).padding(horizontal = AronTokens.Space.L, vertical = AronTokens.Space.S)) {
            Text(stringResource(R.string.memo_discount_section), style = MaterialTheme.typography.titleSmall, color = Color.White)
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(topEnd = AronLook.CardRadius, bottomStart = AronLook.CardRadius, bottomEnd = AronLook.CardRadius)).background(look.card)) {
            Row(Modifier.fillMaxWidth().background(look.panelDark).padding(horizontal = AronTokens.Space.M, vertical = AronTokens.Space.M), horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
                Text(stringResource(R.string.memo_col_sku), style = MaterialTheme.typography.labelLarge, color = Color.White, modifier = Modifier.weight(1f))
                Text(stringResource(R.string.memo_col_qty), style = MaterialTheme.typography.labelLarge, color = Color.White, textAlign = TextAlign.End, modifier = Modifier.widthIn(min = 72.dp))
                Text(stringResource(R.string.summary_col_value), style = MaterialTheme.typography.labelLarge, color = Color.White, textAlign = TextAlign.End, modifier = Modifier.widthIn(min = 72.dp))
            }
            Column(Modifier.padding(vertical = AronTokens.Space.S), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
                rows.forEach { (n, q, v) -> SubtotalRow(n, q, v) }
            }
            Row(Modifier.fillMaxWidth().background(look.rowAlt).padding(horizontal = AronTokens.Space.M, vertical = AronTokens.Space.M), horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
                Text(stringResource(R.string.memo_total), style = MaterialTheme.typography.titleSmall, color = look.ink, modifier = Modifier.weight(1f))
                MoneyText(totalQty, Modifier.widthIn(min = 72.dp), style = MaterialTheme.typography.titleSmall, color = look.ink, textAlign = TextAlign.End)
                MoneyText(totalValue, Modifier.widthIn(min = 72.dp), style = MaterialTheme.typography.titleSmall, color = look.ink, textAlign = TextAlign.End)
            }
        }
    }
}

/**
 * Apsis 36: the shop dropdown (a white rounded field with a caret), the letter bar of the shops' first letters and, on a tap on either, a
 * popup list of the shops with a status dot and the amount. Choosing a shop calls [onSelect] and the memo detail shows at once.
 */
@Composable
internal fun VendorShopSelector(options: List<MemoSwitchOption>, selectedMemoUuid: String?, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var letter by remember { mutableStateOf<Char?>(null) }
    val cur = options.firstOrNull { it.memoUuid == selectedMemoUuid }
    val current = cur?.let { c -> c.label + (if (c.totalMtk > 0) stringResource(R.string.memo_selector_total, money(c.totalMtk)) else "") }
    Column(verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M)) {
        // Apsis 36: the same compact outlet bar as the Sale page (dots, small green one-line text, ": amount", arrow), then the letter bar
        if (cur != null) com.aktcl.aron.core.ui.aron.SrOutletBarField(cur.label, if (cur.totalMtk > 0) stringResource(R.string.memo_selector_total, money(cur.totalMtk)) else null, programme = false, due = cur.dueMtk > 0, onClick = { open = true })
        else com.aktcl.aron.core.ui.aron.RetailerPickerField(current, stringResource(R.string.memo_pick_retailer), onClick = { open = true })
        val allLabel = stringResource(R.string.memo_letter_all)
        val letters = options.mapNotNull { it.label.firstOrNull()?.uppercaseChar() }.filter { it.isLetter() }.distinct().sorted()
        if (letters.size > 1) com.aktcl.aron.core.ui.aron.LetterFilterBar(listOf(allLabel) + letters.map { it.toString() }, letter?.toString() ?: allLabel, { l -> letter = if (l == allLabel) null else l.first(); open = true })
    }
    if (open) {
        val look = LocalAronLook.current
        val shown = options.filter { o -> letter == null || o.label.firstOrNull()?.uppercaseChar() == letter }
        androidx.compose.ui.window.Dialog(onDismissRequest = { open = false }, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxWidth().fillMaxHeight(0.92f).background(Color(0xFFFCF5FF))) {
                androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize()) {
                    items(shown.size) { i ->
                        val o = shown[i]
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 64.dp).background(if (o.memoUuid == selectedMemoUuid) Color(0xFFE6E0E9) else Color.Transparent)
                                .clickable(role = Role.Button) { open = false; if (o.memoUuid != selectedMemoUuid) onSelect(o.memoUuid) }
                                .padding(horizontal = AronTokens.Space.L, vertical = AronTokens.Space.S),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S),
                        ) {
                            // Apsis 36 list: a blue dot for a shop with a due, a yellow one otherwise; the shop in green, ": amount" at the end
                            Box(Modifier.size(18.dp).clip(androidx.compose.foundation.shape.CircleShape).background(if (o.dueMtk > 0) Color(0xFF1E73BE) else Color(0xFFFFB300)))
                            Text(o.label, style = MaterialTheme.typography.bodyMedium, color = Color(0xFF0F7B45), modifier = Modifier.weight(1f))
                            if (o.totalMtk > 0) Text(stringResource(R.string.memo_selector_total, money(o.totalMtk)), style = MaterialTheme.typography.labelMedium, color = Color(0xFF3F3A8C))
                        }
                    }
                }
            }
        }
    }
}

/** The Memo menu of the SR (Apsis 36 left): no card and no list, only the shop dropdown and the letter bar; choosing a shop opens its memo. */
@Composable
fun VendorMemoSelectScreen(options: List<MemoSwitchOption>, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    val look = LocalAronLook.current
    Column(modifier.fillMaxWidth().background(look.page).padding(AronTokens.Space.Screen), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M)) {
        if (options.isEmpty()) Text(
            stringResource(R.string.memo_empty), style = MaterialTheme.typography.bodyLarge, color = look.inkMuted, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(vertical = AronTokens.Space.Xl),
        ) else VendorShopSelector(options, null, onSelect)
    }
}
