package com.aktcl.aron.rules

/** Unit a quantity was typed in (docs/24 s7.2); the stored quantity is always in the SKU base unit. */
enum class QtyUnit(val wire: String) { STICK("stick"), PIECE("piece"), DOZEN("dozen"), PACK("pack") }

/** Quantity helpers for docs/24 s7.2. */
object Quantity {
    /** `qty_base = qty_entered x (unit = pack ? packFactor : 1)`; throws on negatives, a pack with factor < 1, or overflow. */
    fun toBase(qtyEntered: Long, unit: QtyUnit, packFactor: Long = 1L): Long {
        require(qtyEntered >= 0) { "qtyEntered must be >= 0" }
        require(packFactor >= 1) { "packFactor must be >= 1" }
        return if (unit == QtyUnit.PACK) checkedMul(qtyEntered, packFactor) else qtyEntered
    }

    /** Read-only pack badge (`= 2 packs + 4`) from the base quantity: (whole packs, remaining base units); never stored. */
    fun packBadge(qtyBase: Long, packFactor: Long): Pair<Long, Long> {
        require(qtyBase >= 0) { "qtyBase must be >= 0" }
        require(packFactor >= 1) { "packFactor must be >= 1" }
        return (qtyBase / packFactor) to (qtyBase % packFactor)
    }
}

/** Discount kinds of `memo_discount` (docs/24 s7.4): offer and free_goods are offer discounts, drp is the slide/DRP deduction. */
enum class DiscountKind(val wire: String) { OFFER("offer"), DRP("drp"), FREE_GOODS("free_goods") }

/** Selling price type of the outlet (docs/24 s7.3); stored on every memo line with the price used (F-SYS-045). */
enum class PriceType(val wire: String) { OUTLET("outlet"), CC("cc"), DISTRIBUTOR("distributor") }

/**
 * One memo line: [qtyBase] in the SKU base unit and the unrounded [grossMtk] of docs/24 s7.3.
 * The price snapshot ([unitPriceMtk] per [pricePerQty] base units, [priceType]) is copied at capture and never re-read
 * from the price table, so a later price change leaves old memos unchanged (F-SYS-045); null on lines with no price (free lines
 * are priced like sale lines, so they carry one too).
 */
data class MemoLine(
    val skuId: Long,
    val qtyBase: Long,
    val grossMtk: Long,
    val unitPriceMtk: Long? = null,
    val pricePerQty: Long = 1L,
    val priceType: PriceType? = null,
) {
    init {
        require(qtyBase >= 0) { "qtyBase must be >= 0" }
        require(grossMtk >= 0) { "grossMtk must be >= 0" }
        require(pricePerQty >= 1) { "pricePerQty must be >= 1" }
        require(unitPriceMtk == null || unitPriceMtk >= 0) { "unitPriceMtk must be >= 0" }
    }

    /** True when the stored gross equals `divHalfUp(qtyBase x unitPriceMtk, pricePerQty)`; lines without a snapshot are not checkable (true). */
    fun priceSnapshotConsistent(): Boolean = unitPriceMtk == null || grossMtk == Money.lineGrossMtk(qtyBase, unitPriceMtk, pricePerQty)

    companion object {
        /** Prices a line and keeps the snapshot: `divHalfUp(qtyBase x unitPriceMtk, pricePerQty)` (docs/24 s7.3). */
        fun priced(skuId: Long, qtyBase: Long, basePriceMtk: Long, pricePerQty: Long = 1L, priceType: PriceType? = null): MemoLine =
            MemoLine(skuId, qtyBase, Money.lineGrossMtk(qtyBase, basePriceMtk, pricePerQty), basePriceMtk, pricePerQty, priceType)
    }
}

/** One discount line `(sku, qty, value, kind)`; [skuId] is null for a memo-level discount; value may be 0 (docs/24 s7.4). */
data class DiscountLine(val skuId: Long?, val qtyBase: Long, val valueMtk: Long, val kind: DiscountKind) {
    init {
        require(qtyBase >= 0) { "qtyBase must be >= 0" }
        require(valueMtk >= 0) { "valueMtk must be >= 0" }
    }
}

/** One QC line; only lines with [appliedToMemo] reduce the memo (docs/24 s7.4). */
data class QcLine(val settlementMtk: Long, val appliedToMemo: Boolean) {
    init { require(settlementMtk >= 0) { "settlementMtk must be >= 0" } }
}

/** Every derived memo number of docs/24 s7.4; all in mtk except the counts. */
data class MemoTotals(
    val grossMtk: Long,
    val offerDiscountMtk: Long,
    val drpDiscountMtk: Long,
    val qcDeductionMtk: Long,
    val rawMtk: Long,
    val netMtk: Long,
    val roundAdjMtk: Long,
    val lineCount: Int,
    val discountLineCount: Int,
    val qcLineCount: Int,
)

/** Payment split of a memo: `paid + due = net`, credit when due > 0. */
data class MemoSettlement(val paidMtk: Long, val dueMtk: Long) {
    val isCredit: Boolean get() = dueMtk > 0
}

/** The numbers a memo header states, as sent by the phone; [MemoMath.verify] checks them against the children. */
data class StatedMemo(
    val grossMtk: Long,
    val offerDiscountMtk: Long,
    val drpDiscountMtk: Long,
    val qcDeductionMtk: Long,
    val netMtk: Long,
    val roundAdjMtk: Long,
    val paidMtk: Long,
    val dueMtk: Long,
    val lineCount: Int,
    val discountLineCount: Int,
    val qcLineCount: Int,
)

/** One failed equation: the header [field], what it [stated] and what the children [computed]. */
data class MemoMismatch(val field: String, val stated: Long, val computed: Long)

/** Memo arithmetic of docs/24 s7.4: exact integer sums over unrounded line values, rounded once to the paisa. */
object MemoMath {
    /** Computes all totals; sums are exact, `net = roundToPaisaHalfUp(gross - offer - drp - qc)`, `roundAdj = net - raw`. */
    fun totals(lines: List<MemoLine>, discounts: List<DiscountLine>, qcLines: List<QcLine>): MemoTotals {
        val gross = lines.fold(0L) { acc, l -> checkedAdd(acc, l.grossMtk) }
        val offer = discounts.filter { it.kind != DiscountKind.DRP }.fold(0L) { acc, d -> checkedAdd(acc, d.valueMtk) }
        val drp = discounts.filter { it.kind == DiscountKind.DRP }.fold(0L) { acc, d -> checkedAdd(acc, d.valueMtk) }
        val qc = qcLines.filter { it.appliedToMemo }.fold(0L) { acc, q -> checkedAdd(acc, q.settlementMtk) }
        val raw = checkedAdd(checkedAdd(gross, -offer), checkedAdd(-drp, -qc))
        val net = Money.roundToPaisaHalfUp(raw)
        return MemoTotals(gross, offer, drp, qc, raw, net, net - raw, lines.size, discounts.size, qcLines.size)
    }

    /** Splits [net] into paid and due: `due = net - paid` (credit when positive); [paidMtk] must be >= 0. */
    fun settle(netMtk: Long, paidMtk: Long): MemoSettlement {
        require(paidMtk >= 0) { "paidMtk must be >= 0" }
        return MemoSettlement(paidMtk, netMtk - paidMtk)
    }

    /**
     * Recomputes every equation of s7.4 against [stated] and returns the failures (empty = consistent).
     * [allowNegativeNet] mirrors `cfg.memo.allow_negative_net`; a negative net is only valid for a zero-gross sale (QC credit).
     */
    fun verify(
        stated: StatedMemo,
        lines: List<MemoLine>,
        discounts: List<DiscountLine>,
        qcLines: List<QcLine>,
        allowNegativeNet: Boolean = true,
    ): List<MemoMismatch> {
        val c = totals(lines, discounts, qcLines)
        val out = ArrayList<MemoMismatch>()
        fun check(field: String, s: Long, computed: Long) { if (s != computed) out += MemoMismatch(field, s, computed) }
        lines.forEachIndexed { i, l -> if (!l.priceSnapshotConsistent()) out += MemoMismatch("line_price_snapshot[$i]", l.grossMtk, Money.lineGrossMtk(l.qtyBase, l.unitPriceMtk!!, l.pricePerQty)) }
        check("gross_mtk", stated.grossMtk, c.grossMtk)
        check("offer_discount_mtk", stated.offerDiscountMtk, c.offerDiscountMtk)
        check("drp_discount_mtk", stated.drpDiscountMtk, c.drpDiscountMtk)
        check("qc_deduction_mtk", stated.qcDeductionMtk, c.qcDeductionMtk)
        check("net_mtk", stated.netMtk, c.netMtk)
        check("round_adj_mtk", stated.roundAdjMtk, c.roundAdjMtk)
        check("paid_plus_due_mtk", checkedAdd(stated.paidMtk, stated.dueMtk), stated.netMtk)
        check("line_count", stated.lineCount.toLong(), c.lineCount.toLong())
        check("discount_line_count", stated.discountLineCount.toLong(), c.discountLineCount.toLong())
        check("qc_line_count", stated.qcLineCount.toLong(), c.qcLineCount.toLong())
        if (c.netMtk < 0 && (!allowNegativeNet || c.grossMtk != 0L)) out += MemoMismatch("net_negative", c.netMtk, 0)
        return out
    }
}

/**
 * How one SKU is counted in the field (docs/34 s4.2, D-UNITS-02): the [unit] typed and shown, and [factor] base units per
 * entered unit. `qty_base = qtyEntered x factor`. Nothing here knows 20, 10 or 25: both come from the SKU master through the bundle.
 */
data class EntrySpec(val unit: QtyUnit, val factor: Int) {
    init { require(factor >= 1) { "factor must be >= 1" } }

    /** Base units for [qtyEntered] entered units (the same maths as [Quantity.toBase]). */
    fun toBase(qtyEntered: Long): Long = Quantity.toBase(qtyEntered, unit, factor.toLong())

    /** Whole entered units in [qtyBase] (stock figures); a remainder only appears for stock that predates the rule. */
    fun fromBase(qtyBase: Long): Long = qtyBase / factor // truncates toward zero; an oversold (negative) stock figure stays negative, never throws
    fun remainderBase(qtyBase: Long): Long = qtyBase % factor
}

/** Entry-unit rules of docs/34 s4.2, shared by the SR, AMO and TSO apps so they cannot drift. */
object EntryUnits {
    /**
     * SR parity (owner 2026-12-07, supersedes the packet entry of 2026-10-22): cigarettes and bidi are entered and shown in sticks, lighters in
     * pieces, matches stay in dozens. The SR app switches this on at start-up; nothing is stored differently (quantities are base units either
     * way) and the portal's own unit rules (`entry_unit_default` on the server) are untouched. Sold and issued cigarette quantities must still be
     * whole packs: see [wholePackStep]. Off by default so the AMO and TSO apps and the shared tests keep the packet entry until they are moved.
     */
    @kotlin.concurrent.Volatile
    var fieldCountsInBaseUnits: Boolean = false

    /**
     * The step a quantity of a [categoryCode] SKU moves by when it is counted in base units: cigarettes and bidi sell whole packs (a pack of
     * [basePerPack] sticks), everything else (lighter pieces, match dozens) by one. 1 when the SKU is counted in packs already ([spec] factor above 1).
     */
    fun wholePackStep(categoryCode: String, basePerPack: Int, spec: EntrySpec): Int =
        if (fieldCountsInBaseUnits && spec.factor == 1 && basePerPack > 1 && (categoryCode == "cigarette" || categoryCode == "bidi")) basePerPack else 1

    /**
     * Resolves the unit from the bundle row. `pack` (and a legacy base-unit default of a multi-stick pack, unless
     * [allowLoose] is on) counts in packs of [basePerPack]; `dozen` is the base unit of matches (factor 1); a base unit with
     * `basePerPack` 1 stays that base unit.
     */
    fun resolve(baseUnit: String, basePerPack: Int, entryUnitDefault: String, allowLoose: Boolean = false): EntrySpec {
        require(basePerPack >= 1) { "basePerPack must be >= 1" }
        val base = QtyUnit.entries.first { it.wire == baseUnit && it != QtyUnit.PACK }
        if (fieldCountsInBaseUnits && basePerPack > 1 && base != QtyUnit.DOZEN && (entryUnitDefault == QtyUnit.PACK.wire || entryUnitDefault == baseUnit)) return EntrySpec(base, 1)
        return when (entryUnitDefault) {
            // a "pack" of one stick or piece is not a packet or a box: it counts in the base unit
            QtyUnit.PACK.wire -> if (basePerPack > 1) EntrySpec(QtyUnit.PACK, basePerPack) else EntrySpec(base, 1)
            baseUnit -> if (basePerPack > 1 && !allowLoose && base != QtyUnit.DOZEN) EntrySpec(QtyUnit.PACK, basePerPack) else EntrySpec(base, 1)
            else -> if (allowLoose) EntrySpec(base, 1) else if (basePerPack > 1 && base != QtyUnit.DOZEN) EntrySpec(QtyUnit.PACK, basePerPack) else EntrySpec(base, 1)
        }
    }

    /**
     * Price of one entered unit, `unitPriceMtk x factor / pricePerQty`, or null when that is not a whole number of milli-taka
     * (the line amount then stays the oracle `divHalfUp(qtyBase x price, pricePerQty)`; a screen must not print an inexact packet price).
     */
    fun entryPriceMtk(spec: EntrySpec, unitPriceMtk: Long, pricePerQty: Long = 1L): Long? {
        require(pricePerQty >= 1) { "pricePerQty must be >= 1" }
        val num = checkedMul(unitPriceMtk, spec.factor.toLong())
        return if (num % pricePerQty == 0L) num / pricePerQty else null
    }

    /**
     * The (quantity, unit) to put in an edit draft for a stored line: its entry-unit quantity when [qtyBase] is a whole number of
     * entry units, otherwise the line as it was typed in the base unit (the review then asks the rep to re-enter it; nothing is rounded).
     */
    fun restore(spec: EntrySpec, baseUnit: String, qtyBase: Long): Pair<Long, QtyUnit> =
        if (qtyBase % spec.factor == 0L) spec.fromBase(qtyBase) to spec.unit
        else qtyBase to QtyUnit.entries.first { it.wire == baseUnit && it != QtyUnit.PACK }

    /** Label key of the stored base unit of a category (`stick` for cigarettes and bidi, `piece` for lighters, `dozen` for matches). */
    fun baseLabelKey(categoryCode: String): String = when (categoryCode) { "lighter" -> "piece"; "match" -> "dozen"; else -> "stick" }

    /** Report label key of a unit by category: cigarettes and bidi `packet`, lighters `box`, matches `dozen`; base units `stick`/`piece`. */
    fun labelKey(categoryCode: String, unit: QtyUnit): String = when (unit) {
        QtyUnit.PACK -> when (categoryCode) { "lighter" -> "box"; "match" -> "dozen"; else -> "packet" }
        QtyUnit.DOZEN -> "dozen"
        QtyUnit.PIECE -> "piece"
        QtyUnit.STICK -> "stick"
    }
}
