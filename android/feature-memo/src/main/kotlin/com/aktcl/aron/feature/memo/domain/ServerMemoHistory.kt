package com.aktcl.aron.feature.memo.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * The `GET /v1/memos` page (`MemoPage`, contract `listMemos`) read into [StoredMemo]s for Sale History of a date older than the phone's window (D-SR-DAYFLOW-17, row 18).
 * Only active memos are kept (a superseded or void memo is not a sale); a memo or line that does not read is dropped whole, never completed with a guess. Money stays integer milli-taka, quantities keep their entry unit.
 */
object ServerMemoHistory {
    private val lenient = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(body: String?): List<StoredMemo> {
        val items = (body?.let { runCatching { lenient.parseToJsonElement(it) }.getOrNull() } as? JsonObject)?.get("items") as? JsonArray ?: return emptyList()
        return items.mapNotNull { runCatching { memo(it as JsonObject) }.getOrNull() }
    }

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.lng(k: String) = (this[k] as? JsonPrimitive)?.longOrNull

    private fun memo(o: JsonObject): StoredMemo? {
        if (o.str("status") != "active") return null
        val t = o["totals"] as? JsonObject ?: return null
        val lines = (o["lines"] as? JsonArray ?: return null).map { l ->
            val x = l as JsonObject
            val qtyBase = x.lng("qty_base") ?: return null
            val gross = x.lng("gross_mtk") ?: return null
            val perQty = x.lng("price_per_qty")?.takeIf { it > 0 } ?: 1L
            MemoItem(
                skuId = x.lng("sku_id") ?: return null, qtyBase = qtyBase, unitPriceMtk = (x.lng("base_price_mtk") ?: return null) / perQty, grossMtk = gross,
                qtyEntered = x.lng("qty_entered") ?: qtyBase, unitEntered = x.str("unit_entered").orEmpty(), lineKind = x.str("line_kind") ?: "sale",
            )
        }
        return StoredMemo(
            memoUuid = o.str("memo_client_uuid") ?: return null, memoNo = o.str("memo_no") ?: return null, outletId = o.lng("outlet_id") ?: return null,
            businessDate = o.str("business_date") ?: return null, committedAtIso = o.str("business_date") ?: return null, supersedesUuid = null,
            lines = lines, discounts = emptyList(), qcLines = emptyList(),
            grossMtk = t.lng("gross_mtk") ?: return null, offerDiscountMtk = t.lng("offer_discount_mtk") ?: return null, drpDiscountMtk = t.lng("drp_discount_mtk") ?: return null,
            qcDeductionMtk = t.lng("qc_deduction_mtk") ?: return null, netMtk = t.lng("net_mtk") ?: return null, paidMtk = t.lng("paid_mtk") ?: return null, dueMtk = t.lng("due_mtk") ?: return null,
            roundAdjMtk = t.lng("round_adj_mtk") ?: 0L,
        )
    }
}
