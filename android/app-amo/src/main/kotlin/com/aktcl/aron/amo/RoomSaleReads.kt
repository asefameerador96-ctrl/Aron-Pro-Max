package com.aktcl.aron.amo

import com.aktcl.aron.core.database.AronDatabase
import com.aktcl.aron.core.database.entity.OutletEntity
import com.aktcl.aron.core.database.repo.ReferenceRepository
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
import com.aktcl.aron.feature.sale.domain.SaleSku
import com.aktcl.aron.rules.EntrySpec
import com.aktcl.aron.rules.EntryUnits
import com.aktcl.aron.feature.stock.StockTracker

/**
 * The Room reads behind the sale-side screens (docs/status/android-sr-b.md "Production adapters"): the sale catalog from
 * bundle prices and the stock tracker, the day summary, the journey and the KPI strip. Only a database; no network, no clock.
 */
class RoomSaleReads(private val db: AronDatabase, private val reference: ReferenceRepository) {
    private val dao get() = db.captureDao()
    private val store = RoomMemoStore(db)

    /** SKUs with a positive price of [priceType] on [date]; stock held = issued + adjusted - QC returned - sold - reward packs on live memos; zero when the SKU has no stock row. */
    suspend fun catalog(date: String, priceType: String): List<SaleSku> {
        val stock = StockTracker.of(db, date)
        val offered = com.aktcl.aron.feature.sale.domain.SalesPlanFilter.offered(reference.salesPlanSkuIds(), store.memos(date).flatMap { m -> m.lines.map { it.skuId } }.toSet())
        return reference.skus().mapNotNull { s ->
            if (offered != null && s.skuId !in offered) return@mapNotNull null // not enabled for the zone by its sales plan (D-OWNER-FOLLOW-APSIS-01)
            val p = db.referenceDao().priceOn(s.skuId, priceType, date) ?: return@mapNotNull null
            SaleSku(
                skuId = s.skuId, code = s.code, categoryCode = s.categoryCode, name = s.shortName, nameBn = s.nameBn, baseUnit = s.baseUnit,
                packFactor = s.basePerPack, unitPriceMtk = p.amountMtk, pricePerQty = p.perBaseQty, priceValidFrom = p.validFrom, entryUnitDefault = s.entryUnitDefault,
                stockBase = stock[s.skuId]?.current ?: 0L, // no stock entry today = zero (D-OWNER-PREREQ-01 rule 2)
            )
        }.filter { it.isOfferable } // D-SALE-ZERO-PRICE-01: a zero price is never offered on Sale (Stock still shows the SKU)
    }

    /** Today's summary from stored memo rows and the stock tracker (never from the screen). */
    suspend fun summary(date: String): SummaryBundle {
        val allSkus = reference.skus()
        val cats = allSkus.associate { it.skuId to SummarySku(it.skuId, it.categoryCode) }
        val specs = allSkus.associate { it.skuId to EntryUnits.resolve(it.baseUnit, it.basePerPack, it.entryUnitDefault) }
        val entryOf: (Long) -> EntrySpec? = { specs[it] }
        val memos = store.memos(date)
        val issued = StockTracker.of(db, date).mapValues { (_, b) -> b.issued + b.adjusted - b.qcReturned }
        val sm = memos.map { m ->
            SummaryMemo(m.memoUuid, m.supersedesUuid, m.lines.map { SummaryLine(it.skuId, it.qtyBase, it.grossMtk) }, m.discounts.map { SummaryDiscount(it.skuId, it.valueMtk, it.kind) }, m.qcDeductionMtk, m.netMtk)
        }
        val superseded = memos.mapNotNull { it.supersedesUuid }.toSet()
        val live = memos.filter { it.memoUuid !in superseded }
        return SummaryBundle(DaySummaryCalculator.compute(sm, cats, issued, entryOf = entryOf), live.sumOf { it.qcDeductionMtk }, live.sumOf { it.dueMtk.coerceAtLeast(0) }) // a QC credit (negative due) is not money the outlet owes: it must not cancel real dues
    }

    /** Route progress of the planned [outlets] from stored visits and closes (F-SR-067). */
    suspend fun journey(date: String, outlets: List<OutletEntity>): Journey {
        val outletOfVisit = dao.visitsOn(date).associate { it.clientUuid to it.outletId }
        val visits = dao.visitClosesOn(date).mapNotNull { c -> outletOfVisit[c.visitClientUuid]?.let { JourneyVisit(it, c.outcomeCode) } }
        val planned = outlets.mapIndexed { i, o -> PlannedOutlet(o.outletId, o.name, o.visitSequence ?: (i + 1)) }
        return JourneyBuilder.build(planned, visits)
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
        return KpiStripBuilder.build(j.planned, j.visited, j.sold, entered(issue), entered(current), cats, rem(issue), rem(current), skuUnit = { id -> spec[id]?.let { EntryUnits.labelKey(cats[id]?.categoryCode.orEmpty(), it.unit) } }) { unitByCat[it].orEmpty() } to HomeMoneyBuilder.build(memos, cats)
    }
}
