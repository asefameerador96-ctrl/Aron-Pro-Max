package com.aktcl.aron.feature.sale.domain

import com.aktcl.aron.rules.DiscountKind
import com.aktcl.aron.rules.DiscountLine
import com.aktcl.aron.rules.MemoLine
import com.aktcl.aron.rules.MemoMath
import com.aktcl.aron.rules.MemoSettlement
import com.aktcl.aron.rules.MemoTotals
import com.aktcl.aron.rules.Money
import com.aktcl.aron.rules.PriceType
import com.aktcl.aron.rules.PromoApplied
import com.aktcl.aron.rules.PromoLine
import com.aktcl.aron.rules.PromoOffer
import com.aktcl.aron.rules.Promotions
import com.aktcl.aron.rules.ScopeRef
import com.aktcl.aron.rules.QcLine
import com.aktcl.aron.rules.Quantity
import com.aktcl.aron.rules.QtyUnit

/**
 * What the review needs to price promotions (D-OWNER-PROMO-01): the live [offers] of the bundle and the outlet's FULL ancestor chain of scope nodes ([outletNodes]: wing, division,
 * territory, zone, route and sub-channel). The phone runs the SAME `Promotions.apply` as the server re-check; with no context (an older bundle, no offers) nothing changes.
 */
data class PromoContext(val offers: List<PromoOffer>, val outletNodes: Set<ScopeRef>, val titles: Map<Long, OfferTitle> = emptyMap())

/** An offer's title as the admin entered it (Bangla may be missing); the review shows it next to the discount. */
data class OfferTitle(val en: String, val bn: String?)

/** Free goods a promotion gives: a `promo_free` memo line priced like a sale line, offset by its `free_goods` discount row, so the net does not move. */
data class FreeLine(val sku: SaleSku, val qtyBase: Long, val memoLine: MemoLine)

/** A priced draft line with its pack badge (whole packs, remainder) and an optional stock warning. */
data class ReviewLine(
    val sku: SaleSku,
    val entry: DraftLine,
    val qtyBase: Long,
    val memoLine: MemoLine,
    val packBadge: Pair<Long, Long>,
    /** True when this SKU's total in the memo (line plus reward packs) exceeds the stock held: a [ReviewProblem.OverStock], Save is off. */
    val exceedsStock: Boolean,
)

/** [qtyEntered] is the sum in the category's entry unit (packets, boxes or dozens: one category has one unit label); [qtyBase] the derived base total. */
data class CategorySubtotal(val categoryCode: String, val qtyBase: Long, val grossMtk: Long, val qtyEntered: Long = 0L, val unitKey: String = "")

/** One Product QC deduction: defect sticks x price at capture (F-SR-027). */
data class QcDeduction(val entry: QcEntry, val unitPriceMtk: Long, val pricePerQty: Int, val settlementMtk: Long)

/** One DRP reward: empty packets give whole reward packs valued as a deduction (F-SR-022). */
data class DrpReward(val skuId: Long, val emptyPackets: Long, val rewardPacks: Long, val rewardQtyBase: Long, val valueMtk: Long)

sealed interface ReviewProblem {
    data class UnknownSku(val skuId: Long) : ReviewProblem
    data object NothingToSell : ReviewProblem
    data object PaidNegative : ReviewProblem
    /** Credit needs 0 <= paid < net, in whole paisa (two decimals). */
    data class PaidOutOfRange(val paidMtk: Long, val netMtk: Long) : ReviewProblem
    data class PaidNotPaisa(val paidMtk: Long) : ReviewProblem
    data class NoDrpOffer(val skuId: Long) : ReviewProblem
    /** The server rejects a memo with gross above zero and a negative net (`net_negative`): QC may not take the sale below zero. */
    data class NetNegative(val netMtk: Long) : ReviewProblem
    /** The database stores at most [QcEntryModel.MAX_ROWS] QC lines per memo (`qc_line_count BETWEEN 0 AND 60`). */
    data class TooManyQcRows(val count: Int, val max: Int) : ReviewProblem
    data class QcAboveCap(val skuId: Long, val settlementMtk: Long, val capMtk: Long) : ReviewProblem
    /** `cfg.sale.max_lines_per_memo`: the server rejects a longer memo with `lines_exceed_max`, not retryable (docs/24 s4.5). */
    data class TooManyLines(val count: Int, val max: Int) : ReviewProblem
    /** A unit that is not the SKU's entry unit (docs/34 s4.2; loose base units only with `cfg.sale.allow_loose_base_units`), or not a known unit at all. */
    data class UnitNotAllowed(val skuId: Long, val unit: String) : ReviewProblem
    /** `memo_line.qty_base` is at most 10,000,000: the server would refuse the memo for good after it was saved offline. */
    data class QtyTooLarge(val skuId: Long, val qtyBase: Long) : ReviewProblem
    /**
     * D-OWNER-PREREQ-01 rule 2: the memo takes more of a SKU than the rep holds. [requestedBase] is the line plus its reward packs,
     * [heldBase] the stock held (an edit's own memo given back); the entry-unit figures and [unitKey] are for the words on screen.
     */
    data class OverStock(
        val skuId: Long, val skuName: String, val requestedBase: Long, val heldBase: Long,
        val requestedEntry: Long, val heldEntry: Long, val unitKey: String,
        /** The Bangla name where the master has one: a Bangla screen words the SKU in Bangla. */
        val skuNameBn: String? = null,
    ) : ReviewProblem
    /** The memo this edit would replace was already replaced by another edit: the rep opens the latest version. Raised by the save, never by the review. */
    data object EditTargetSuperseded : ReviewProblem

    /**
     * D-LEAD-PREREQ-04 ruling 4 (step 3 S4): the check-in gate refused the save (no check-in on the memo's date, or the date is checked out); the rep is told what happened
     * and what to do, never the generic "save failed". Raised by the save, never by the review.
     */
    data class AttendanceRefused(val why: com.aktcl.aron.core.database.repo.AttendanceRefusal) : ReviewProblem

    /** The call this NEW sale belongs to was already closed (by the phone at its limit, or by the rep) before the Save: nothing was saved. Raised by the save, never by the review. */
    data object CallClosed : ReviewProblem

    /** The phone's clock was set back after the memo was opened, so an edit cannot carry its own date: nothing was saved (never the generic text). */
    data object ClockMovedBack : ReviewProblem
}

data class SaleReview(
    val lines: List<ReviewLine>,
    val categories: List<CategorySubtotal>,
    val drp: List<DrpReward>,
    val qc: List<QcDeduction>,
    val totals: MemoTotals,
    val settlement: MemoSettlement,
    val problems: List<ReviewProblem>,
    /** The promotion rows applied (`offer` and `free_goods`), one per line at most; empty without a [PromoContext]. */
    val promo: List<PromoApplied> = emptyList(),
    /** The free-goods lines of [promo], in line order. */
    val freeLines: List<FreeLine> = emptyList(),
    /** Titles of the applied offers by offer version id, for the screen. */
    val offerTitles: Map<Long, OfferTitle> = emptyMap(),
) {
    /** Saving is allowed only with no problems. */
    val canCommit: Boolean get() = problems.isEmpty()
}

/**
 * Review (নিরীক্ষণ) maths: lines, category subtotals, DRP reward deductions and QC deductions, and
 * `net = gross - offer discount - DRP - QC` through `shared:rules` only (docs/24 s7.4). The offer line is the sum of the promotions of the shared calculation (D-OWNER-PROMO-01); zero without a [PromoContext].
 */
object SaleReviewCalculator {
    /** Maximum QC deduction per SKU in milli-taka; assumed cap (MQ-03/MQ-04 unknown): no cap when absent. */
    const val DEFAULT_MAX_LINES: Int = 60
    const val MAX_QTY_BASE: Long = 10_000_000L

    /** The reward packs (base units) the slide entries earn per SKU; the same rule as the DRP deduction below. */
    fun rewardBaseBySku(draft: SaleDraft, catalog: Map<Long, SaleSku>): Map<Long, Long> =
        draft.slide.mapNotNull { s ->
            val sku = catalog[s.skuId]; val rule = sku?.drp ?: return@mapNotNull null
            val packs = s.emptyPackets / rule.emptyPerReward
            if (packs == 0L) null else s.skuId to packs * sku.packFactor
        }.groupBy({ it.first }, { it.second }).mapValues { it.value.sum() }

    fun review(draft: SaleDraft, catalog: Map<Long, SaleSku>, qcCapMtkBySku: Map<Long, Long> = emptyMap(), maxLines: Int = DEFAULT_MAX_LINES, promo: PromoContext? = null): SaleReview {
        val problems = ArrayList<ReviewProblem>()
        val priceType = PriceType.entries.firstOrNull { it.wire == draft.priceType } ?: PriceType.OUTLET

        val rawLines = draft.lines.mapNotNull { e ->
            val sku = catalog[e.skuId] ?: run { problems += ReviewProblem.UnknownSku(e.skuId); return@mapNotNull null }
            val unit = QtyUnit.entries.firstOrNull { it.wire == e.unit }
            // the unit must be the SKU's entry unit; loose base units only when cfg.sale.allow_loose_base_units is on (docs/34 s4.2)
            if (unit == null || (unit != sku.entry.unit && !(sku.allowLoose && unit.wire == sku.baseUnit))) {
                problems += ReviewProblem.UnitNotAllowed(sku.skuId, e.unit); return@mapNotNull null
            }
            val base = Quantity.toBase(e.qtyEntered, unit, sku.packFactor.toLong())
            if (base > MAX_QTY_BASE) problems += ReviewProblem.QtyTooLarge(sku.skuId, base)
            val line = MemoLine.priced(sku.skuId, base, sku.unitPriceMtk, sku.pricePerQty.toLong(), priceType)
            ReviewLine(sku, e, base, line, Quantity.packBadge(base, sku.packFactor.toLong()), false)
        }

        // promotions (D-OWNER-PROMO-01): the shared calculation over the sale lines; a free-goods row becomes a free line that leaves the bag like a sale
        val promoApplied = promo?.let { ctx ->
            Promotions.apply(
                rawLines.map { PromoLine(it.sku.skuId, it.qtyBase, it.memoLine.grossMtk, it.sku.unitPriceMtk, it.sku.pricePerQty.toLong(), it.sku.productRefs) },
                ctx.offers, kotlinx.datetime.LocalDate.parse(draft.businessDate), ctx.outletNodes,
            ).applied
        }.orEmpty()
        val freeLines = promoApplied.filter { it.kind == DiscountKind.FREE_GOODS }.map { p ->
            val sku = rawLines[p.lineIndex].sku
            FreeLine(sku, p.qtyBase, MemoLine.priced(sku.skuId, p.qtyBase, sku.unitPriceMtk, sku.pricePerQty.toLong(), priceType))
        }

        // the stock gate: a SKU's line plus its DRP reward packs and its free goods may not exceed what is held (a SKU with no stock entry holds zero)
        val rewardBySku = rewardBaseBySku(draft, catalog)
        val requestedBySku = LinkedHashMap<Long, Long>()
        rawLines.forEach { requestedBySku.merge(it.sku.skuId, it.qtyBase, Long::plus) }
        rewardBySku.forEach { (id, q) -> requestedBySku.merge(id, q, Long::plus) }
        freeLines.forEach { requestedBySku.merge(it.sku.skuId, it.qtyBase, Long::plus) }
        val over = requestedBySku.filter { (id, q) -> q > 0 && q > (catalog[id]?.stockBase ?: 0L) }
        over.forEach { (id, q) ->
            val sku = catalog.getValue(id)
            problems += ReviewProblem.OverStock(id, sku.name, q, sku.stockBase, sku.entry.fromBase(q), sku.entry.fromBase(sku.stockBase), sku.entryLabelKey, sku.nameBn)
        }
        val lines = rawLines.map { if (it.sku.skuId in over) it.copy(exceedsStock = true) else it }

        // one subtotal per category and unit: quantities are never added across units
        val categories = lines.groupBy { it.sku.categoryCode to it.sku.entryLabelKey }.map { (key, ls) ->
            CategorySubtotal(key.first, ls.sumOf { it.qtyBase }, ls.sumOf { it.memoLine.grossMtk }, ls.sumOf { it.entry.qtyEntered }, key.second)
        }.sortedWith(compareBy({ it.categoryCode }, { it.unitKey }))

        val drp = draft.slide.mapNotNull { s ->
            val sku = catalog[s.skuId]
            val rule = sku?.drp
            if (sku == null || rule == null) { problems += ReviewProblem.NoDrpOffer(s.skuId); return@mapNotNull null }
            val packs = s.emptyPackets / rule.emptyPerReward
            if (packs == 0L) return@mapNotNull null
            val qty = packs * sku.packFactor
            DrpReward(s.skuId, s.emptyPackets, packs, qty, Money.lineGrossMtk(qty, sku.unitPriceMtk, sku.pricePerQty.toLong()))
        }

        val qc = draft.qc.mapNotNull { q ->
            val sku = catalog[q.skuId] ?: run { problems += ReviewProblem.UnknownSku(q.skuId); return@mapNotNull null }
            QcDeduction(q, sku.unitPriceMtk, sku.pricePerQty, Money.lineGrossMtk(q.defectQty, sku.unitPriceMtk, sku.pricePerQty.toLong()))
        }
        qc.groupBy { it.entry.skuId }.forEach { (sku, ds) ->
            val sum = ds.sumOf { it.settlementMtk }
            qcCapMtkBySku[sku]?.let { cap -> if (sum > cap) problems += ReviewProblem.QcAboveCap(sku, sum, cap) }
        }

        val discounts = promoApplied.map { it.toDiscountLine() } + drp.map { DiscountLine(it.skuId, it.rewardQtyBase, it.valueMtk, DiscountKind.DRP) }
        val totals = MemoMath.totals(lines.map { it.memoLine } + freeLines.map { it.memoLine }, discounts, qc.map { QcLine(it.settlementMtk, true) })

        if (totals.grossMtk != 0L && totals.netMtk < 0) problems += ReviewProblem.NetNegative(totals.netMtk)
        if (draft.qc.size > QcEntryModel.MAX_ROWS) problems += ReviewProblem.TooManyQcRows(draft.qc.size, QcEntryModel.MAX_ROWS)
        if (draft.lines.size + freeLines.size > maxLines) problems += ReviewProblem.TooManyLines(draft.lines.size + freeLines.size, maxLines)
        if (lines.isEmpty() && !draft.zeroSale && problems.none { it is ReviewProblem.UnitNotAllowed || it is ReviewProblem.UnknownSku }) problems += ReviewProblem.NothingToSell
        val paid = draft.paidMtk ?: totals.netMtk
        if (draft.paidMtk != null) {
            if (paid % Money.MTK_PER_PAISA != 0L) problems += ReviewProblem.PaidNotPaisa(paid)
            // Credit means due > 0: partial payment strictly below the net (and at least 0).
            if (paid < 0 || paid >= totals.netMtk) problems += ReviewProblem.PaidOutOfRange(paid, totals.netMtk)
        }
        val settlement = MemoMath.settle(totals.netMtk, paid.coerceAtLeast(0))
        return SaleReview(lines, categories, drp, qc, totals, settlement, problems, promoApplied, freeLines, promo?.titles.orEmpty())
    }
}
