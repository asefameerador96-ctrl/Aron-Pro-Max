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
import com.aktcl.aron.rules.PromoDayContext
import com.aktcl.aron.rules.PromoLine
import com.aktcl.aron.rules.PromoOffer
import com.aktcl.aron.rules.PromoPrice
import com.aktcl.aron.rules.Promotions
import com.aktcl.aron.rules.ScopeRef
import com.aktcl.aron.rules.QcLine
import com.aktcl.aron.rules.Quantity
import com.aktcl.aron.rules.QtyUnit

/**
 * What the review needs to price promotions (D-OWNER-PROMO-01): the live [offers] of the bundle and the outlet's FULL ancestor chain of scope nodes ([outletNodes]: wing, division,
 * territory, zone, route and sub-channel). The phone runs the SAME `Promotions.apply` as the server re-check; with no context (an older bundle, no offers) nothing changes.
 */
data class PromoContext(
    val offers: List<PromoOffer>,
    val outletNodes: Set<ScopeRef>,
    val titles: Map<Long, OfferTitle> = emptyMap(),
    /** The memo this sale EDITS (null for a new sale): while the lines stay as they were, its offers stand as they were, even when an offer was paused since (M1). */
    val original: OriginalPromo? = null,
    /** False when the outlet is not on any route of the bundle (its route and sub-channel are unknown here): no offer is priced and the review says so (M2). */
    val outletKnown: Boolean = true,
    /**
     * Lane promo-engine-2 (D-PROMO2-06): what the same outlet already got earlier the same business day on THIS phone (the earlier qualifying quantity per day-total ladder, the cash
     * per offer group for a capped ladder). The review adds the seed of the prize draw itself (the memo's family UUID, which is the visit of the draft).
     */
    val dayContext: PromoDayContext = PromoDayContext(),
    /** The memo label and the gift names of each served ladder, by offer version id ([PromoBundle.ladderTexts]). */
    val ladders: Map<Long, LadderText> = emptyMap(),
)

/** What the screen shows of a ladder beyond the offer title: the label the memo prints instead of "Discount" (may be missing) and the names of its gifts by gift id. */
data class LadderText(val labelEn: String?, val labelBn: String?, val gifts: Map<Long, OfferTitle> = emptyMap())

/** One promotion row of the memo being edited, as stored: kept verbatim while the edit leaves the sale lines alone. */
data class OriginalRow(
    val skuId: Long, val kind: String, val qtyBase: Long, val valueMtk: Long, val offerId: Long, val offerVersionId: Long,
    /** The ladder members of the stored row (lane promo-engine-2), null on a row of an older offer type: a kept edit states them again exactly as they were, so the server recomputes the same row. */
    val tierNo: Int? = null, val prizeNo: Int? = null, val giftId: Long? = null, val priorQtyBase: Long? = null, val priorValueMtk: Long? = null, val basisQtyBase: Long? = null,
)

/** One sale line of the edited memo as stored: its unit price counts too, so a changed price is a changed line (the offers are priced again and the rep is told). */
data class OriginalLine(val skuId: Long, val qtyBase: Long, val unitPriceMtk: Long, val pricePerQty: Long)

/** The edited memo's sale lines and its promotion rows. */
data class OriginalPromo(
    val saleLines: List<OriginalLine>, val rows: List<OriginalRow>,
    /** `line_no` (1-based) of the bought sale line each of [rows] belongs to, in the same order (null when unknown): a cross-SKU free-goods row names the REWARD SKU, so the bought line cannot be found by SKU. */
    val rowLineNos: List<Int?> = emptyList(),
)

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
    /** Cigarettes and bidi counted in sticks sell whole packs only: [qty] is not a multiple of the pack of [pack] sticks. */
    data class NotWholePacks(val skuId: Long, val qty: Long, val pack: Int) : ReviewProblem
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
    /** An edit changed the sale lines, so the offers were priced again and the discount is not the one the memo had: the screen tells the rep (M1). */
    val discountChanged: Boolean = false,
    /** Offers are live but the outlet is not on a route of this bundle, so none was priced: the screen tells the rep (M2). */
    val offersNotApplied: Boolean = false,
    /** The quantity tier each row of [promo] was measured in (same order; null for an offer with no tiers), so the screen names the applied tier (D-PROMO-SLAB-01). */
    val promoTiers: List<com.aktcl.aron.rules.PromoSlabStep?> = emptyList(),
    /** The memo label and gift names of the served ladders by offer version id, for the rows of [promo] that a ladder gave (those with a tier number). */
    val ladderTexts: Map<Long, LadderText> = emptyMap(),
) {
    /** Saving is allowed only with no problems. */
    val canCommit: Boolean get() = problems.isEmpty()
}

/**
 * Review (নিরীক্ষণ) maths: lines, category subtotals, DRP reward deductions and QC deductions, and
 * `net = gross - offer discount - DRP - QC` through `shared:rules` only (docs/24 s7.4). The offer line is the sum of the promotions of the shared calculation (D-OWNER-PROMO-01); zero without a [PromoContext].
 */
object SaleReviewCalculator {
    /** The free units the live offers would add to [qtyBase] of [sku] on its own (0 without a [PromoContext] or when the outlet is unknown): the stock gate counts them with the line. */
    fun freeUnitsFor(sku: SaleSku, qtyBase: Long, businessDate: String, promo: PromoContext?, catalog: Map<Long, SaleSku> = emptyMap()): Long =
        freeUnitsBySku(sku, qtyBase, businessDate, promo, catalog)[sku.skuId] ?: 0L

    /** The free units the live offers add for [qtyBase] of [sku], PER REWARD SKU (cross-SKU free goods leave the bag of ANOTHER SKU, D-PROMO-MECH-01). */
    fun freeUnitsBySku(sku: SaleSku, qtyBase: Long, businessDate: String, promo: PromoContext?, catalog: Map<Long, SaleSku> = emptyMap()): Map<Long, Long> {
        if (promo == null || !promo.outletKnown || qtyBase < 1) return emptyMap()
        val line = PromoLine(sku.skuId, qtyBase, Money.lineGrossMtk(qtyBase, sku.unitPriceMtk, sku.pricePerQty.toLong()), sku.unitPriceMtk, sku.pricePerQty.toLong(), sku.productRefs)
        return Promotions.apply(listOf(line), promo.offers, kotlinx.datetime.LocalDate.parse(businessDate), promo.outletNodes, rewardPrices(catalog))
            // a gift row (free_goods with a gift id, no SKU) leaves no bag: only free units of a SKU count
            .applied.filter { it.kind == DiscountKind.FREE_GOODS && it.giftId == null }.groupBy({ it.skuId }, { it.qtyBase }).mapValues { it.value.sum() }
    }

    /**
     * The day context of one draft: [PromoContext.dayContext] plus the seed of the prize draw. The seed is the memo's FAMILY UUID, which on the phone is the visit of the draft
     * (`CaptureRepository` files a memo under its visit), so an edit of the memo draws the same prize and the server, which reads the same family UUID, recomputes it.
     */
    fun dayContext(draft: SaleDraft, promo: PromoContext?): PromoDayContext {
        val base = promo?.dayContext ?: PromoDayContext()
        val id = runCatching { java.util.UUID.fromString(draft.visitUuid) }.getOrNull() ?: return base
        return base.copy(seedHi = id.mostSignificantBits, seedLo = id.leastSignificantBits)
    }

    /** The list price of every SKU of the catalog, for the reward of cross-SKU free goods (the same price list day the server reads: `app.sku_price` on the memo's `price_list_date`). */
    fun rewardPrices(catalog: Map<Long, SaleSku>): Map<Long, PromoPrice> = catalog.mapValues { (_, s) -> PromoPrice(s.unitPriceMtk, s.pricePerQty.toLong()) }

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
            // a draft saved before the stick entry still says "pack": it is converted exactly (qty x pack), never refused
            val legacyPack = unit == QtyUnit.PACK && sku.packFactor > 1 && sku.entry.factor == 1
            if (unit == null || (unit != sku.entry.unit && !legacyPack && !(sku.allowLoose && unit.wire == sku.baseUnit))) {
                problems += ReviewProblem.UnitNotAllowed(sku.skuId, e.unit); return@mapNotNull null
            }
            val step = sku.wholePackStep
            if (step > 1 && unit == sku.entry.unit && e.qtyEntered % step != 0L) problems += ReviewProblem.NotWholePacks(sku.skuId, e.qtyEntered, step)
            val base = Quantity.toBase(e.qtyEntered, unit, sku.packFactor.toLong())
            if (base > MAX_QTY_BASE) problems += ReviewProblem.QtyTooLarge(sku.skuId, base)
            val line = MemoLine.priced(sku.skuId, base, sku.unitPriceMtk, sku.pricePerQty.toLong(), priceType)
            ReviewLine(sku, e, base, line, Quantity.packBadge(base, sku.packFactor.toLong()), false)
        }

        // promotions (D-OWNER-PROMO-01): the shared calculation over the sale lines; a free-goods row becomes a free line that leaves the bag like a sale.
        // An EDIT whose sale lines are unchanged keeps the original memo's offers as they were (an offer paused since must not silently drop the discount); changed lines are priced again.
        val computed = if (promo == null || !promo.outletKnown) emptyList() else
            Promotions.apply(
                rawLines.map { PromoLine(it.sku.skuId, it.qtyBase, it.memoLine.grossMtk, it.sku.unitPriceMtk, it.sku.pricePerQty.toLong(), it.sku.productRefs) },
                promo.offers, kotlinx.datetime.LocalDate.parse(draft.businessDate), promo.outletNodes, rewardPrices(catalog), ctx = dayContext(draft, promo),
            ).applied
        val orig = promo?.original
        val byLine = compareBy<OriginalLine>({ it.skuId }, { it.qtyBase }, { it.unitPriceMtk }, { it.pricePerQty })
        val sameLines = orig != null && rawLines.map { OriginalLine(it.sku.skuId, it.qtyBase, it.sku.unitPriceMtk, it.sku.pricePerQty.toLong()) }.sortedWith(byLine) == orig.saleLines.sortedWith(byLine)
        val promoApplied = if (orig != null && sameLines) {
            val used = HashSet<Int>()
            orig.rows.mapIndexedNotNull { n, r ->
                // a memo-level row (Entire Memo) is kept as it was: it belongs to no line and names no SKU
                if (r.giftId != null) {
                    // a gift row of a ladder names no SKU: it stays on its stored line (the first line of its unit), with the ladder members it was stated with
                    val at = (orig.rowLineNos.getOrNull(n)?.minus(1) ?: 0).takeIf { it in rawLines.indices } ?: return@mapIndexedNotNull null
                    return@mapIndexedNotNull PromoApplied(at, r.offerId, r.offerVersionId, DiscountKind.FREE_GOODS, 0L, r.qtyBase, 0L, r.basisQtyBase ?: rawLines[at].qtyBase,
                        tierNo = r.tierNo, prizeNo = r.prizeNo, giftId = r.giftId, priorQtyBase = r.priorQtyBase, priorValueMtk = r.priorValueMtk)
                }
                if (r.skuId == 0L) return@mapIndexedNotNull PromoApplied(-1, r.offerId, r.offerVersionId, DiscountKind.entries.first { it.wire == r.kind }, 0L, r.qtyBase, r.valueMtk, r.qtyBase)
                // a cross-SKU free-goods row names the REWARD SKU: its bought line is the one at its stored line number, when no bought line is of the row's own SKU
                // (a combo's free-goods row sits on the FIRST combo line, which may already carry a line-offer row: a free-goods row may share its line)
                val byNo = orig.rowLineNos.getOrNull(n)?.minus(1)?.takeIf { it in rawLines.indices && (it !in used || r.kind == "free_goods") && rawLines.none { l -> l.sku.skuId == r.skuId } }
                // (two stacked offers sit on ONE line, so a second row of a SKU may share the line of the first)
                val i = byNo ?: rawLines.indices.firstOrNull { it !in used && rawLines[it].sku.skuId == r.skuId } ?: rawLines.indices.firstOrNull { rawLines[it].sku.skuId == r.skuId } ?: return@mapIndexedNotNull null
                used += i
                val price = if (r.kind == "free_goods") catalog[r.skuId]?.let { PromoPrice(it.unitPriceMtk, it.pricePerQty.toLong()) } else null
                PromoApplied(i, r.offerId, r.offerVersionId, DiscountKind.entries.first { it.wire == r.kind }, r.skuId, r.qtyBase, r.valueMtk, r.basisQtyBase ?: rawLines[i].qtyBase,
                    price?.unitPriceMtk ?: 0L, price?.pricePerQty ?: 1L,
                    tierNo = r.tierNo, prizeNo = r.prizeNo, priorQtyBase = r.priorQtyBase, priorValueMtk = r.priorValueMtk)
            }
        } else computed
        fun key(l: List<PromoApplied>) = l.map { listOf(it.offerVersionId, it.skuId, it.qtyBase, it.valueMtk, it.kind.wire).joinToString("|") }.sorted()
        val discountChanged = orig != null && !sameLines && key(computed) != orig.rows.map { listOf(it.offerVersionId, it.skuId, it.qtyBase, it.valueMtk, it.kind).joinToString("|") }.sorted()
        // an edit whose lines stand keeps its original offers whatever the outlet is now: nothing was left unpriced, so nothing is said
        val offersNotApplied = promo != null && !promo.outletKnown && !(orig != null && sameLines)
        // the free line is of the REWARD SKU (the bought line's own for same-SKU free goods), priced at the list price of the catalog
        // (a gift row of a ladder is free_goods with a gift id and no SKU: it has NO memo line and no value, D-PROMO2-04)
        val freeLines = promoApplied.filter { it.kind == DiscountKind.FREE_GOODS && it.giftId == null }.mapNotNull { p ->
            val sku = catalog[p.skuId] ?: run { problems += ReviewProblem.UnknownSku(p.skuId); return@mapNotNull null }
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
        // (free goods stay inside their category's subtotal, so the rows and the totals block add up; cross-SKU free goods may sit in a category of their own, which then has a row too)
        val categories = (lines.map { it.sku.categoryCode to it.sku.entryLabelKey } + freeLines.map { it.sku.categoryCode to it.sku.entryLabelKey }).distinct().map { key ->
            val ls = lines.filter { it.sku.categoryCode == key.first && it.sku.entryLabelKey == key.second }
            val mine = freeLines.filter { it.sku.categoryCode == key.first && it.sku.entryLabelKey == key.second }
            CategorySubtotal(
                key.first, ls.sumOf { it.qtyBase } + mine.sumOf { it.qtyBase }, ls.sumOf { it.memoLine.grossMtk } + mine.sumOf { it.memoLine.grossMtk },
                ls.sumOf { it.entry.qtyEntered } + mine.sumOf { it.sku.entry.fromBase(it.qtyBase) }, key.second,
            )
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
        // the tier of each applied row: the shared rule on the line's own quantity (an edit that kept its offers shows the tier the unchanged quantity falls in)
        val promoTiers = promoApplied.map { p -> if (p.memoLevel) null else promo?.offers?.firstOrNull { it.offerVersionId == p.offerVersionId }?.let { Promotions.tierFor(it, rawLines[p.lineIndex].qtyBase) } }
        return SaleReview(lines, categories, drp, qc, totals, settlement, problems, promoApplied, freeLines, promo?.titles.orEmpty(), discountChanged, offersNotApplied, promoTiers, promo?.ladders.orEmpty())
    }
}
