package com.aktcl.aron.feature.sale.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aktcl.aron.core.ui.AronIcons
import com.aktcl.aron.core.ui.AronLook
import com.aktcl.aron.core.ui.AronTokens
import com.aktcl.aron.core.ui.LocalAronLook
import com.aktcl.aron.core.ui.AronBanner
import com.aktcl.aron.core.ui.aron.AronInfoCard
import com.aktcl.aron.core.ui.aron.AronListRow
import com.aktcl.aron.core.ui.BannerKind
import com.aktcl.aron.core.ui.aron.ButtonGlyph
import com.aktcl.aron.core.ui.entryUnitLabel
import com.aktcl.aron.core.ui.localizedNumber
import com.aktcl.aron.feature.sale.R
import com.aktcl.aron.feature.sale.domain.SaleReview

/**
 * The AMO review (owner screenshot amo/24 right; a variant, the SR review is untouched): the outlet name large, the route and cluster under it,
 * one charcoal-headed table (SKU, quantity, value; the category subtotals and the grand total in light grey rows), the credit card, the orange
 * Product QC and green Print buttons side by side, then the print-later card. Same data, same rules and the same commit as [ReviewScreen]:
 * Print stays the only commit, disabled when the review cannot commit; units are never added across kinds (the grand total's quantity is one line per unit kind).
 */
@Composable
internal fun AmoReviewScreen(
    review: SaleReview, onSave: () -> Unit, modifier: Modifier, outletLine: String?, onCreditToggle: ((Boolean) -> Unit)?, onQc: (() -> Unit)?,
    onSlide: (() -> Unit)?, quantityLine: String?,
) {
    val look = LocalAronLook.current
    val t = review.totals
    val solid = look.sunlight
    Column(modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = AronTokens.Space.S),
            verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M),
        ) {
            outletLine?.lines()?.filter { it.isNotBlank() }?.forEachIndexed { i, l ->
                Text(l, color = look.ink, fontSize = if (i == 0) 22.sp else 14.sp, fontWeight = if (i == 0) FontWeight.Bold else FontWeight.Normal, lineHeight = if (i == 0) 28.sp else 18.sp)
            }
            if (review.discountChanged) Text(stringResource(R.string.review_discount_changed), color = look.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            if (review.offersNotApplied) Text(stringResource(R.string.review_offers_not_applied), color = look.ink, fontSize = 14.sp)
            val byCategory = review.lines.groupBy { it.sku.categoryCode to it.sku.entryLabelKey }.toList().sortedWith(compareBy({ categoryRank(it.first.first) }, { it.first.second }))
            val w = listOf(1.1f, 1f, 1f)
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp, bottomStart = 4.dp, bottomEnd = 4.dp)).testTag(AmoReviewTags.TABLE)) {
                // the charcoal header (screenshot: white bold labels, SKU left, quantity centre, value right)
                Row(
                    Modifier.fillMaxWidth().background(if (solid) Brush.horizontalGradient(listOf(look.ink, look.ink)) else Brush.horizontalGradient(listOf(look.tableHeaderStart, look.tableHeaderMid, look.tableHeaderEnd))).padding(horizontal = 12.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    listOf(R.string.review_col_sku, R.string.review_col_qty, R.string.review_col_value_plain).forEachIndexed { i, id ->
                        Text(stringResource(id), color = if (solid) look.card else Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, textAlign = cellAlign(i), modifier = Modifier.weight(w[i]))
                    }
                }
                byCategory.forEach { (_, ls) ->
                    ls.forEach { l ->
                        AmoReviewRow(listOf(l.sku.code, localizedNumber(l.entry.qtyEntered) + " " + entryUnitLabel(l.sku.entryLabelKey), moneyBare(l.memoLine.grossMtk)), w, look.card, look.ink, bold = false, size = 16)
                    }
                }
                review.freeLines.forEach { f -> // free goods of an offer: a priced line offset by the offer row, as in the SR review
                    val whole = f.qtyBase % f.sku.entry.factor == 0L
                    val qty = if (whole) localizedNumber(f.sku.entry.fromBase(f.qtyBase)) + " " + entryUnitLabel(f.sku.entryLabelKey)
                    else localizedNumber(f.qtyBase) + " " + entryUnitLabel(com.aktcl.aron.rules.EntryUnits.baseLabelKey(f.sku.categoryCode))
                    AmoReviewRow(listOf(f.sku.code + " " + stringResource(R.string.review_free_suffix), qty, moneyBare(f.memoLine.grossMtk)), w, look.card, look.ink, bold = false, size = 16)
                }
                byCategory.forEach { (key, ls) ->
                    review.categories.firstOrNull { it.categoryCode == key.first && it.unitKey == key.second }?.let { sub ->
                        AmoReviewRow(listOf(stringResource(R.string.review_subtotal, categoryLabel(key.first)), subtotalQty(sub, ls.first().sku), moneyBare(sub.grossMtk)), w, look.rowAlt, look.ink, bold = false, size = 14)
                    }
                }
                // every non-zero deduction and the credit split keep their own rows (a value is never hidden); the discount programmes are deferred, so these are normally absent
                if (review.promo.isEmpty() && t.offerDiscountMtk != 0L) AmoReviewRow(listOf(stringResource(R.string.review_offer_discount), "", "− " + moneyBare(t.offerDiscountMtk)), w, look.rowAlt, look.ink, bold = false, size = 14)
                review.promo.forEach { p -> AmoReviewRow(listOf(stringResource(R.string.review_offer_discount), "", "− " + moneyBare(p.valueMtk)), w, look.rowAlt, look.ink, bold = false, size = 14) }
                if (t.drpDiscountMtk != 0L) AmoReviewRow(listOf(stringResource(R.string.review_drp_discount), "", "− " + moneyBare(t.drpDiscountMtk)), w, look.rowAlt, look.ink, bold = false, size = 14)
                if (t.qcDeductionMtk != 0L) AmoReviewRow(listOf(stringResource(R.string.review_qc), "", "− " + moneyBare(t.qcDeductionMtk)), w, look.rowAlt, look.ink, bold = false, size = 14)
                if (review.settlement.isCredit) {
                    AmoReviewRow(listOf(stringResource(R.string.review_paid), "", moneyBare(review.settlement.paidMtk)), w, look.rowAlt, look.ink, bold = false, size = 14)
                    AmoReviewRow(listOf(stringResource(R.string.review_due), "", moneyBare(review.settlement.dueMtk)), w, look.rowAlt, look.ink, bold = false, size = 14)
                }
                // the grand total: bold on a light grey row; its quantity is one line per unit kind (a packet and a dozen are never added)
                AmoReviewRow(listOf(stringResource(R.string.review_net), quantityLine.orEmpty(), moneyBare(t.netMtk)), w, look.rowAlt, look.ink, bold = true, size = 17, tag = AmoReviewTags.GRAND_TOTAL)
            }
            if (onCreditToggle != null && review.lines.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 64.dp).toggleable(value = review.settlement.isCredit, role = Role.Checkbox, onValueChange = onCreditToggle)
                        .clip(RoundedCornerShape(AronLook.CardRadius)).background(look.card).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Checkbox(checked = review.settlement.isCredit, onCheckedChange = null, colors = CheckboxDefaults.colors(checkedColor = look.purple, uncheckedColor = look.ink, checkmarkColor = Color.White))
                    Text(
                        if (review.settlement.isCredit) stringResource(R.string.review_credit_due, money(review.settlement.dueMtk)) else stringResource(R.string.review_credit_switch),
                        color = look.ink, fontSize = 16.sp, modifier = Modifier.weight(1f),
                    )
                }
            }
            if (onSlide != null) AronListRow(stringResource(R.string.slide_title), onClick = onSlide, trailing = "›")
            if (t.netMtk < 0) AronBanner(stringResource(R.string.review_credit_note), kind = BannerKind.Warning)
            review.problems.forEach { p -> AronBanner(problemText(p), kind = BannerKind.Error) }
            if (!review.canCommit) Text(stringResource(R.string.review_problem_other), color = look.red, fontSize = 13.sp)
            // Product QC (orange) and Print (green) side by side
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (onQc != null) AmoQcButton(stringResource(R.string.qc_title), onQc, Modifier.weight(1f))
                AmoGreenButton(stringResource(R.string.review_save), onSave, Modifier.weight(1f).testTag(AmoReviewTags.PRINT), enabled = review.canCommit, glyph = ButtonGlyph.Print)
            }
            AronInfoCard(stringResource(R.string.review_print_later), Modifier.padding(top = 8.dp).testTag(SaleTags.PRINT_LATER))
            Spacer(Modifier.windowInsetsPadding(WindowInsets.navigationBars))
        }
    }
}

object AmoReviewTags { const val TABLE = "amo_review_table"; const val GRAND_TOTAL = "amo_review_grand_total"; const val PRINT = "amo_review_print" }

private fun cellAlign(i: Int) = when (i) { 0 -> TextAlign.Start; 1 -> TextAlign.Center; else -> TextAlign.End }

@Composable
private fun AmoReviewRow(cells: List<String>, w: List<Float>, bg: Color, ink: Color, bold: Boolean, size: Int, tag: String? = null) {
    Row(
        Modifier.fillMaxWidth().background(bg).padding(horizontal = 12.dp, vertical = if (size >= 16) 11.dp else 9.dp).let { if (tag != null) it.testTag(tag) else it },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        cells.forEachIndexed { i, c -> Text(c, color = ink, fontSize = size.sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, textAlign = cellAlign(i), modifier = Modifier.weight(w[i]).padding(horizontal = 1.dp)) }
    }
}

/** The AMO Product QC button (owner screenshot amo/24): an orange gradient with a cart glyph; the label is dark because white on this orange is under 4.5:1. */
@Composable
internal fun AmoQcButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val look = LocalAronLook.current
    val shape = RoundedCornerShape(AronLook.ButtonRadius)
    val ink = Color(0xFF1B1B1B)
    Box(
        modifier.heightIn(min = AronLook.ButtonHeight).clip(shape)
            .background(if (look.sunlight) Brush.horizontalGradient(listOf(Color(0xFFFFC107), Color(0xFFFFC107))) else Brush.horizontalGradient(listOf(Color(0xFFFFA000), Color(0xFFF57C00))))
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            Icon(AronIcons.Sale, contentDescription = null, tint = ink, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(8.dp))
            Text(text, color = ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }
    }
}
