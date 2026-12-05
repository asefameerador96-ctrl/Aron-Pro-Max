package com.aktcl.aron.feature.memo.domain

import com.aktcl.aron.core.printing.doc.DaySummaryLine
import com.aktcl.aron.core.printing.doc.DaySummaryPrint
import com.aktcl.aron.core.printing.doc.MemoPrint
import com.aktcl.aron.core.printing.doc.MemoPrintDiscount
import com.aktcl.aron.core.printing.doc.MemoPrintLine
import com.aktcl.aron.rules.EntryUnits
import com.aktcl.aron.rules.QtyUnit
import java.time.Instant

/** Names the print needs, resolved from the bundle (SKU short names, outlet `name (code)`, SR and route names). */
data class PrintNames(val sku: (Long) -> String, val outlet: (Long) -> String, val sr: String, val route: String, val category: (Long) -> String = { "" },
    /** Category code of a SKU (`cigarette`, `bidi`, `lighter`, `match`): with the stored unit it picks the paper's unit word. */
    val categoryCode: (Long) -> String = { "" },
    /**
     * The name of a promotion gift by its id (docs/requests/android-printing-promo-label.md, item 2): the stored row has the id only and the
     * name travels in the bundle's `offers` section. Blank when the bundle no longer serves the offer: the row then prints its pieces without a name, as before.
     */
    val gift: (Long) -> String = { "" },
)

/**
 * Maps stored rows to the print models for android-print (docs/requests/android-print-integration.md s2): every amount is
 * the stored mtk column, nothing is recomputed. The template kind follows what the memo contains.
 */
object PrintMapping {
    fun kindOf(m: StoredMemo): String = when {
        m.supersedesUuid != null -> "edited_memo"
        m.lines.isEmpty() -> "zero_memo"
        m.dueMtk > 0 -> "credit_memo"
        m.drpDiscountMtk > 0 -> "drp_memo"
        m.offerDiscountMtk > 0 -> "offer_memo"
        else -> "cash_memo"
    }

    /** Label key of a stored `unit_entered` on a line of [categoryCode]; blank for a line with no stored unit (prints the bare base quantity). */
    fun unitKeyOf(categoryCode: String, unitEntered: String): String =
        QtyUnit.entries.firstOrNull { it.wire == unitEntered }?.let { EntryUnits.labelKey(categoryCode, it) }.orEmpty()

    fun memo(m: StoredMemo, names: PrintNames, reprintNo: Int = 0): MemoPrint = MemoPrint(
        kind = kindOf(m), memoNo = m.memoNo, committedAtEpochMs = Instant.parse(m.committedAtIso).toEpochMilli(),
        outlet = names.outlet(m.outletId), sr = names.sr, route = names.route,
        lines = m.lines.map { MemoPrintLine(names.sku(it.skuId), it.qtyBase, it.grossMtk, names.category(it.skuId), it.qtyEntered, unitKeyOf(names.categoryCode(it.skuId), it.unitEntered), EntryUnits.baseLabelKey(names.categoryCode(it.skuId)).takeIf { _ -> names.categoryCode(it.skuId).isNotBlank() }.orEmpty(), free = it.lineKind == "promo_free") },
        // a gift row (no SKU, a gift id, value 0) prints the gift's name and its pieces; every other row is unchanged
        discounts = m.discounts.map { d -> if (d.skuId == null && d.giftId != null) MemoPrintDiscount(names.gift(d.giftId), d.qtyBase, d.valueMtk, unit = "piece") else MemoPrintDiscount(d.skuId?.let(names.sku).orEmpty(), d.qtyBase, d.valueMtk) },
        grossMtk = m.grossMtk, offerDiscountMtk = m.offerDiscountMtk, drpDiscountMtk = m.drpDiscountMtk, qcDeductionMtk = m.qcDeductionMtk,
        roundAdjMtk = m.roundAdjMtk, netMtk = m.netMtk, paidMtk = m.paidMtk, dueMtk = m.dueMtk, isCredit = m.dueMtk > 0,
        reprintNo = reprintNo, supersedesMemoNo = m.supersedesMemoNo,
    )

    fun daySummary(s: DaySummary, qcMtk: Long, dueMtk: Long, nowEpochMs: Long, names: PrintNames): DaySummaryPrint = DaySummaryPrint(
        printedAtEpochMs = nowEpochMs, sr = names.sr, route = names.route,
        lines = s.skus.map { DaySummaryLine(names.sku(it.skuId), it.memoCount, it.qtyBase, it.valueMtk, it.qtyEntered, it.unitKey, it.qtyRemBase, EntryUnits.baseLabelKey(names.categoryCode(it.skuId)).takeIf { _ -> names.categoryCode(it.skuId).isNotBlank() }.orEmpty()) },
        grossMtk = s.grossMtk, discountMtk = s.discountAndOthersMtk - qcMtk, qcMtk = qcMtk, netMtk = s.grandTotalMtk, dueMtk = dueMtk, memoCount = s.memoCount,
    )
}
