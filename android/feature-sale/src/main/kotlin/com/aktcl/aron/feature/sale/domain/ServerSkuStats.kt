package com.aktcl.aron.feature.sale.domain

import com.aktcl.aron.rules.EntrySpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** One SKU of the server's sales history of an outlet, in BASE units (sticks, pieces, dozens): quantity on the previous sale day, ADS in hundredths of a base unit per day, quantity on the same weekday last week. */
data class ServerSkuFigures(val prevBase: Long, val adsBaseHundredths: Long, val sdlwBase: Long)

/**
 * The bundle's `outlet_sku_stats` (contract 1.16.0), read for ONE outlet (D-SR-DAYFLOW-16, vendor reconcile row 17: the quantity pop-up shows Previous day, ADS and SDLW for the outlet and SKU, also on a phone with no local memos of it).
 * Each SKU item is the positional quadruple `[sku_delta, prev, ads, sdlw]`, ascending by SKU id, the first `sku_delta` the id itself and every later one the difference from the previous item. A malformed entry is dropped
 * on its own, never replaced by a number.
 */
object ServerSkuStats {
    private val lenient = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(sectionJson: String?, outletId: Long): Map<Long, ServerSkuFigures> {
        val arr = sectionJson?.let { runCatching { lenient.parseToJsonElement(it) }.getOrNull() } as? JsonArray ?: return emptyMap()
        val entry = arr.firstOrNull { ((it as? JsonObject)?.get("outlet_id") as? JsonPrimitive)?.longOrNull == outletId } as? JsonObject ?: return emptyMap()
        val out = LinkedHashMap<Long, ServerSkuFigures>()
        var sku = 0L
        for ((i, item) in (entry["items"] as? JsonArray).orEmpty().withIndex()) {
            val q = (item as? JsonArray)?.map { (it as? JsonPrimitive)?.longOrNull } ?: return emptyMap() // a broken positional list loses the delta chain: nothing after it can be trusted
            if (q.size != 4 || q.any { it == null || it < 0 }) return emptyMap()
            sku = if (i == 0) q[0]!! else sku + q[0]!!
            out[sku] = ServerSkuFigures(q[1]!!, q[2]!!, q[3]!!)
        }
        return out
    }

    /** base / factor rounded half up (a whole number of entered units, as the local figures are). */
    private fun units(base: Long, factor: Int): Long = (base + factor / 2) / factor

    /**
     * The local figures with the server's behind them: a figure the phone cannot make from its own memos (no memo in its window, a new phone) is taken from [server], converted from base units
     * to the SKU's entry unit by [entryOf] (rule 5: packets, boxes, dozens). A local figure always wins (a local memo of an earlier day is exact and newer than the bundle). A listed SKU the outlet did not buy on that day is a true 0, not N/A. A SKU whose local figures
     * are in another unit than its current entry unit stays as it is (the pop-up shows N/A for a mismatch, never a mixed figure). [entryOf] null for a SKU: its server figures are not used.
     */
    fun merge(local: Map<Long, SkuStats>, server: Map<Long, ServerSkuFigures>, entryOf: (Long) -> EntrySpec?): Map<Long, SkuStats> {
        if (server.isEmpty()) return local
        val out = LinkedHashMap(local)
        for ((skuId, f) in server) {
            val spec = entryOf(skuId) ?: continue
            val unit = spec.unit.wire
            val l = local[skuId]
            if (l != null && l.unit != unit) continue
            out[skuId] = SkuStats(
                unit = unit,
                previousDay = l?.previousDay ?: units(f.prevBase, spec.factor),
                adsHundredths = l?.adsHundredths ?: units(f.adsBaseHundredths, spec.factor),
                sdlw = l?.sdlw ?: units(f.sdlwBase, spec.factor),
            )
        }
        return out
    }
}
