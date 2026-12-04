package com.aktcl.aron.feature.sale.domain

import com.aktcl.aron.core.database.dao.CaptureDao

/** Reads the memo an edit will replace from Room: its sale lines (with their unit prices) and its offer and free-goods rows, which a kept edit carries over (D-OWNER-PROMO-01, M1). */
object PromoOriginals {
    /** Null when the memo is not on this phone. A memo with no offer rows gives an empty row list (an edit of it stays without an offer while its lines stand). */
    suspend fun read(dao: CaptureDao, memoUuid: String): OriginalPromo? {
        if (dao.memo(memoUuid) == null) return null
        val lines = dao.linesOf(memoUuid).filter { it.lineKind == "sale" }.map { OriginalLine(it.skuId, it.qtyBase, it.basePriceMtk, it.pricePerQty.toLong()) }
        val kept = dao.discountsOf(memoUuid).filter { it.kind == "offer" || it.kind == "free_goods" }.mapNotNull { x ->
            // a memo-level row (Entire Memo) has no SKU: it is carried as SKU 0
            // (so is a gift row of a ladder, lane promo-engine-2: free_goods with a gift id and no SKU)
            val sku = x.skuId ?: if ((x.kind == "offer" && x.lineNo == null) || x.giftId != null) 0L else return@mapNotNull null
            val version = x.offerVersionId ?: return@mapNotNull null
            OriginalRow(sku, x.kind, x.qtyBase ?: 0L, x.valueMtk, x.offerId ?: 0L, version, x.tierNo, x.prizeNo, x.giftId, x.priorQtyBase, x.priorValueMtk, x.basisQtyBase) to x.lineNo
        }
        return OriginalPromo(lines, kept.map { it.first }, kept.map { it.second })
    }
}
