package com.aktcl.aron.sr

import com.aktcl.aron.core.database.AronDatabase
import com.aktcl.aron.core.database.entity.OutletEntity
import com.aktcl.aron.core.database.repo.ReferenceRepository
import com.aktcl.aron.feature.dayclose.BusinessTotals
import com.aktcl.aron.feature.dayclose.CategoryQty
import com.aktcl.aron.feature.dayclose.OTHER_CATEGORY
import com.aktcl.aron.feature.memo.domain.DaySummaryCalculator
import com.aktcl.aron.feature.memo.domain.HomeMoney
import com.aktcl.aron.feature.memo.domain.HomeMoneyBuilder
import com.aktcl.aron.feature.memo.domain.Journey
import com.aktcl.aron.feature.memo.domain.JourneyBuilder
import com.aktcl.aron.feature.memo.domain.JourneyVisit
import com.aktcl.aron.feature.memo.domain.KpiStrip
import com.aktcl.aron.feature.memo.domain.KpiStripBuilder
import com.aktcl.aron.feature.memo.domain.PlannedOutlet
import com.aktcl.aron.feature.memo.domain.SummaryDiscount
import com.aktcl.aron.feature.memo.domain.SummaryLine
import com.aktcl.aron.feature.memo.domain.SummaryMemo
import com.aktcl.aron.feature.memo.domain.SummarySku
import com.aktcl.aron.feature.memo.ui.RoomMemoStore
import com.aktcl.aron.feature.sale.domain.OriginalPromo
import com.aktcl.aron.feature.sale.domain.PromoOriginals
import com.aktcl.aron.feature.sale.domain.PromoBundle
import com.aktcl.aron.feature.sale.domain.PromoContext
import com.aktcl.aron.feature.sale.domain.SaleSku
import com.aktcl.aron.rules.JourneyCallInput
import com.aktcl.aron.rules.EntrySpec
import com.aktcl.aron.rules.EntryUnits
import com.aktcl.aron.feature.stock.StockTracker

/**
 * The Room reads behind the sale-side screens (docs/status/android-sr-b.md "Production adapters"): the sale catalog from
 * bundle prices and the stock tracker, the day summary, the journey and the KPI strip. Only a database; no network, no clock.
 */
/** Gift id to its printed name over every served ladder of the `offers` section; a gift two offers name alike keeps the first name read. */
internal fun giftNamesOf(offersJson: String?): Map<Long, String> {
    val out = LinkedHashMap<Long, String>()
    PromoBundle.ladderTexts(offersJson).values.forEach { l -> l.gifts.forEach { (id, t) -> out.getOrPut(id) { t.bn?.takeIf { it.isNotBlank() } ?: t.en } } }
    return out
}

class RoomSaleReads(private val db: AronDatabase, private val reference: ReferenceRepository) {
    private val dao get() = db.captureDao()
    private val store = RoomMemoStore(db)

    /** SKUs with a positive price of [priceType] on [date]; stock held = issued + adjusted - QC returned - sold - reward packs on live memos; zero when the SKU has no stock row. */
    suspend fun catalog(date: String, priceType: String): List<SaleSku> {
        val stock = StockTracker.of(db, date)
        val skuList = reference.skus()
        val refs = PromoBundle.skuRefs(reference.section("products"), skuList.associate { it.skuId to it.variantId }) // D-OWNER-PROMO-01: offers that qualify on a brand or category
        val offered = com.aktcl.aron.feature.sale.domain.SalesPlanFilter.offered(reference.salesPlanSkuIds(), store.memos(date).flatMap { m -> m.lines.map { it.skuId } }.toSet())
        return skuList.mapNotNull { s ->
            if (offered != null && s.skuId !in offered) return@mapNotNull null // not enabled for the zone by its sales plan (D-OWNER-FOLLOW-APSIS-01)
            val p = db.referenceDao().priceOn(s.skuId, priceType, date) ?: return@mapNotNull null
            SaleSku(
                skuId = s.skuId, code = s.code, categoryCode = s.categoryCode, name = s.shortName, nameBn = s.nameBn, baseUnit = s.baseUnit,
                packFactor = s.basePerPack, unitPriceMtk = p.amountMtk, pricePerQty = p.perBaseQty, priceValidFrom = p.validFrom, entryUnitDefault = s.entryUnitDefault,
                stockBase = stock[s.skuId]?.current ?: 0L, // no stock entry today = zero (D-OWNER-PREREQ-01 rule 2)
                productRefs = refs[s.skuId] ?: setOf(com.aktcl.aron.rules.ProductRef("sku", s.skuId)),
            )
        }.filter { it.isOfferable } // D-SALE-ZERO-PRICE-01: a zero price is never offered on Sale (Stock still shows the SKU)
    }

    /**
     * D-OWNER-PROMO-01: the live offers of the stored bundle and the outlet's scope chain, read once when a sale opens; null when the bundle carries no readable offer (an older server, or none
     * live), so the sale prices exactly as before. Local rows only.
     */
    suspend fun promo(outletId: Long, date: String): PromoContext? {
        val json = reference.section("offers")
        val offers = PromoBundle.offers(json).filter { date >= it.validFrom.toString() && date <= it.validTo.toString() }
        if (offers.isEmpty()) return null
        val titles = PromoBundle.titles(json)
        val ladders = PromoBundle.ladderTexts(json) // lane promo-engine-2: the memo label and the gift names of the served ladders
        // an outlet that is on no route of this bundle (found by search) cannot be priced offline: no offer is applied and the review says so (the server accepts and counts it, `promo_not_applied`)
        val outlet = db.referenceDao().outlet(outletId) ?: return PromoContext(offers, emptySet(), titles, outletKnown = false, ladders = ladders)
        // the server resolved each offer's geography into the routes of this bundle, so the outlet's route and sub-channel are all the scope the phone needs (any zone)
        // plus the audience versions the outlet is a frozen member of (the bundle's optional `audiences` section, contract 1.57.0): absent on an older server, so no audience offer applies
        val audienceIds = PromoBundle.audienceIds(reference.section("audiences"), outletId)
        return PromoContext(offers, PromoBundle.outletNodes(outlet.routeId, outlet.subChannelId, audienceIds), titles, ladders = ladders)
    }

    /**
     * Lane promo-engine-2 (D-PROMO2-06): what [outletId] already got earlier on [date] from the memos this phone holds, for the day-total and capped ladders among [offers];
     * [editing] is the memo an edit will replace. Nothing is read when no offer needs it. Local rows only.
     */
    suspend fun promoDay(outletId: Long, date: String, offers: List<com.aktcl.aron.rules.PromoOffer>, editing: String?): com.aktcl.aron.rules.PromoDayContext {
        if (!com.aktcl.aron.feature.sale.domain.PromoDay.needed(offers)) return com.aktcl.aron.rules.PromoDayContext()
        val memos = dao.memosOn(date).filter { it.outletId == outletId }.map { m ->
            com.aktcl.aron.feature.sale.domain.DayMemo(
                m.clientUuid, m.supersedesClientUuid, dao.linesOf(m.clientUuid).filter { it.lineKind == "sale" }.map { it.skuId to it.qtyBase },
                dao.discountsOf(m.clientUuid).filter { it.kind == "offer" }.map { it.offerId to it.valueMtk },
            )
        }
        val refs = PromoBundle.skuRefs(reference.section("products"), reference.skus().associate { it.skuId to it.variantId })
        return com.aktcl.aron.feature.sale.domain.PromoDay.context(offers, PromoBundle.groups(reference.section("offers")), refs, memos, editing)
    }

    /** The memo an edit will replace, as stored ([PromoOriginals]); null when it is not on this phone. */
    suspend fun promoOriginal(memoUuid: String): OriginalPromo? = PromoOriginals.read(dao, memoUuid)

    /** Today's summary from stored memo rows and the stock tracker (never from the screen). */
    suspend fun summary(date: String): SummaryBundle {
        val allSkus = reference.skus()
        val cats = allSkus.associate { it.skuId to SummarySku(it.skuId, it.categoryCode) }
        val specs = allSkus.associate { it.skuId to EntryUnits.resolve(it.baseUnit, it.basePerPack, it.entryUnitDefault) }
        val entryOf: (Long) -> EntrySpec? = { specs[it] }
        val memos = store.memos(date)
        val issued = StockTracker.of(db, date).mapValues { (_, b) -> b.issued + b.adjusted - b.qcReturned }
        val sm = memos.map { m ->
            SummaryMemo(m.memoUuid, m.supersedesUuid, m.lines.map { SummaryLine(it.skuId, it.qtyBase, it.grossMtk, it.lineKind) }, m.discounts.map { SummaryDiscount(it.skuId, it.valueMtk, it.kind) }, m.qcDeductionMtk, m.netMtk)
        }
        val superseded = memos.mapNotNull { it.supersedesUuid }.toSet()
        val live = memos.filter { it.memoUuid !in superseded }
        return SummaryBundle(DaySummaryCalculator.compute(sm, cats, issued, entryOf = entryOf), live.sumOf { it.qcDeductionMtk }, live.sumOf { it.dueMtk.coerceAtLeast(0) }) // a QC credit (negative due) is not money the outlet owes: it must not cancel real dues
    }

    /**
     * SRM-B-25 (shot 40): the Sales Submit table's business figures from this phone's own rows: distinct outlets visited, the sold quantity
     * of the live memos, the stock issued (issue + adjustment), the QC lines' quantity and the live memos' discount value (offer + DRP;
     * zero while the programmes are deferred). Quantities per category in the field unit of rule 5 and in base units. Local rows only.
     */
    suspend fun businessTotals(date: String): BusinessTotals {
        val skus = reference.skus().associateBy { it.skuId }
        fun rows(perSku: Map<Long, Long>): List<CategoryQty> = categoryRows(skus, perSku)
        val stock = StockTracker.of(db, date)
        val memos = store.memos(date)
        val superseded = memos.mapNotNull { it.supersedesUuid }.toSet()
        val live = memos.filter { it.memoUuid !in superseded }
        val qc = dao.qcLinesOn(date).groupBy { it.skuId }.mapValues { (_, v) -> v.sumOf { it.qtyBase } }
        // the contract's rule for the Sales Submit table (SubmitBusinessTotals, 1.14.0): the sold quantity is the `sale` lines only, so free goods (`promo_free`, D-OWNER-PROMO-01) are not in it, as on the server
        val liveIds = live.map { it.memoUuid }.toSet()
        val soldOnSaleLines = dao.linesOn(date).filter { it.memoClientUuid in liveIds && it.lineKind == "sale" }.groupBy { it.skuId }.mapValues { (_, v) -> v.sumOf { it.qtyBase } }
        return BusinessTotals(
            // the server's rule (SubmitBusinessTotals): a call opened and abandoned, or declined, is not a visit made
            outletsVisited = dao.visitClosesOn(date).filter { it.outcomeCode == "abandoned" || it.callDeclined }.map { it.visitClientUuid }.toSet().let { notMade -> dao.visitsOn(date).filter { it.clientUuid !in notMade }.map { it.outletId }.toSet().size },
            sold = rows(soldOnSaleLines.filterValues { it != 0L }),
            stockIssued = rows(stock.mapValues { (_, b) -> b.issued + b.adjusted }.filterValues { it != 0L }),
            qc = rows(qc.filterValues { it != 0L }),
            promotionMtk = live.sumOf { m -> m.discounts.sumOf { it.valueMtk } },
        )
    }

    /** The names of the gifts of the served ladders by gift id, for the printed memo (Bangla first, as the paper is Bangla). Local rows only. */
    suspend fun giftNames(): Map<Long, String> = giftNamesOf(reference.section("offers"))

    /** M-13: the rows of one figure of the Sales Submit table from base units per SKU: the builder of the device column, also used for the server's (`business_totals`). */
    suspend fun categoryRows(perSku: Map<Long, Long>): List<CategoryQty> = categoryRows(reference.skus().associateBy { it.skuId }, perSku)

    private fun categoryRows(skus: Map<Long, com.aktcl.aron.core.database.entity.SkuEntity>, perSku: Map<Long, Long>): List<CategoryQty> {
        // one row per category and unit word; the base total of a category is the sum of its rows (different units are never added)
        val out = LinkedHashMap<Pair<String, String>, LongArray>()
        val other = ArrayList<CategoryQty>()
        for ((id, q) in perSku.toSortedMap()) {
            val k = skus[id]
            if (k == null) { // no master row: its own "other" row in base units (units unknown, so never added to another SKU), never dropped
                other += CategoryQty(OTHER_CATEGORY, q, q, "", 0L, id)
                continue
            }
            val spec = EntryUnits.resolve(k.baseUnit, k.basePerPack, k.entryUnitDefault)
            val acc = out.getOrPut(k.categoryCode to EntryUnits.labelKey(k.categoryCode, spec.unit)) { LongArray(3) }
            acc[0] += q; acc[1] += spec.fromBase(q); acc[2] += spec.remainderBase(q)
        }
        return out.map { (key, v) -> CategoryQty(key.first, v[0], v[1], key.second, v[2]) } + other
    }

    /** Route progress of the planned [outlets] from stored visits and closes (F-SR-067). */
    suspend fun journey(date: String, outlets: List<OutletEntity>): Journey {
        val outletOfVisit = dao.visitsOn(date).associate { it.clientUuid to it.outletId }
        val visits = dao.visitClosesOn(date).mapNotNull { c -> outletOfVisit[c.visitClientUuid]?.let { JourneyVisit(it, c.outcomeCode) } }
        val planned = outlets.mapIndexed { i, o -> PlannedOutlet(o.outletId, o.name, o.visitSequence ?: (i + 1)) }
        return JourneyBuilder.build(planned, visits)
    }

    /**
     * Today's calls for the Sales Journey (SRM-B-82), from the stored visit, visit_close and memo rows whether synced or not, by the
     * server's own tests (`getTeamJourney`): every `sr_call` visit (abandoned ones too); sold = an ACTIVE memo of kind `sale` (a
     * zero-sale or QC-only memo is not a sale; a superseded memo is not active); edited = an active memo that supersedes another, or a
     * memo that an active edit superseded. The base point is the outlet's own (SRM-B-84 default), else the point the visit stored.
     */
    suspend fun journeyCalls(date: String): List<SalesJourneyOutletCall> {
        val closes = dao.visitClosesOn(date).associateBy { it.visitClientUuid }
        val memos = dao.memosOn(date)
        val superseded = memos.mapNotNull { it.supersedesClientUuid }.toSet()
        val active = memos.filter { it.clientUuid !in superseded }
        val soldVisits = active.filter { it.memoKind == "sale" }.map { it.visitClientUuid }.toSet()
        val editedVisits = (active.filter { it.supersedesClientUuid != null } + memos.filter { it.clientUuid in superseded }).map { it.visitClientUuid }.toSet()
        val refs = db.referenceDao()
        val cache = HashMap<Long, OutletEntity?>()
        return dao.visitsOn(date).filter { it.visitKind == "sr_call" }.mapNotNull { v ->
            val opened = parseMs(v.openedAt) ?: return@mapNotNull null
            val close = closes[v.clientUuid]
            val o = cache.getOrPut(v.outletId) { refs.outlet(v.outletId) }
            SalesJourneyOutletCall(
                JourneyCallInput(
                    v.clientUuid, v.outletId, opened, close?.let { parseMs(it.endedAt) }, o?.lat ?: v.geoOutletLat, o?.lng ?: v.geoOutletLng,
                    v.clientUuid in soldVisits, v.clientUuid in editedVisits,
                ),
                o,
            )
        }
    }

    private fun parseMs(iso: String): Long? = try { java.time.Instant.parse(iso).toEpochMilli() } catch (_: java.time.format.DateTimeParseException) { null }

    /**
     * Cigarette and bidi sticks sold today (the Home sales panel headline "বিক্রয় (স্টিক)" as the vendor shows it, owner 2026-12-06):
     * sold quantities in base units of the same tracker as the sale warning.
     */
    suspend fun packetsSold(date: String): Long {
        val skus = reference.skus().associateBy { it.skuId }
        return StockTracker.of(db, date).values.filter { skus[it.skuId]?.categoryCode in PACKET_CATEGORIES }.sumOf { b ->
            b.sold.coerceAtLeast(0L)
        }
    }

    /** The KPI strip and the two money cards, all from Room (airplane mode safe, F-SR-010/069). */
    suspend fun kpi(date: String, outlets: List<OutletEntity>): Pair<KpiStrip, HomeMoney> {
        val j = journey(date, outlets)
        val skus = reference.skus()
        val cats = skus.associate { it.skuId to SummarySku(it.skuId, it.categoryCode) }
        val memos = store.memos(date)
        val stock = StockTracker.of(db, date)
        val issue = stock.mapValues { (_, b) -> b.issued }.filterValues { it != 0L }
        // the SAME figure per SKU as the sale list's stock (D-AGATE-02): the Home category tile is only their sum, never a different read
        val current = stock.mapValues { (_, b) -> b.current }
        // quantities in the entry unit (packets, boxes, dozens; docs/34 s4.2): the strip's unit is the label key of the category's first SKU
        val spec = skus.associate { it.skuId to EntryUnits.resolve(it.baseUnit, it.basePerPack, it.entryUnitDefault) }
        fun entered(m: Map<Long, Long>) = m.mapValues { (id, base) -> spec[id]?.fromBase(base) ?: base }
        fun rem(m: Map<Long, Long>) = m.mapValues { (id, base) -> spec[id]?.remainderBase(base) ?: 0L }
        val unitByCat = skus.groupBy { it.categoryCode }.mapValues { (c, v) -> EntryUnits.labelKey(c, spec.getValue(v.first().skuId).unit) }
        return KpiStripBuilder.build(j.planned, j.visited, j.sold, entered(issue), entered(current), cats, rem(issue), rem(current), skuUnit = { id -> spec[id]?.let { EntryUnits.labelKey(cats[id]?.categoryCode.orEmpty(), it.unit) } }, issueTotalBase = issue.values.sum(), currentTotalBase = current.values.sum()) { unitByCat[it].orEmpty() } to HomeMoneyBuilder.build(memos, cats)
    }

    private companion object { val PACKET_CATEGORIES = setOf("cigarette", "bidi") }
}

/** A stored call with its outlet row (null when the outlet is no longer in the local bundle). */
data class SalesJourneyOutletCall(val input: JourneyCallInput, val outlet: OutletEntity?)
