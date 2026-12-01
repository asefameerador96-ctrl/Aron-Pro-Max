package com.aktcl.aron.feature.sale.domain

import com.aktcl.aron.rules.ProductRef
import com.aktcl.aron.rules.PromoOffer
import com.aktcl.aron.rules.PromoType
import com.aktcl.aron.rules.ScopeRef
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Reads of the stored bundle sections that promotions need (D-OWNER-PROMO-01, S-PROMO1): the `offers` array, the product tree behind each SKU, and the outlet's scope chain.
 * Pure parsing of text, no database: the Room reads that feed it live in the app. A row that cannot be read as a v1 promotion is skipped, never thrown on: the sale goes on without it
 * (the server re-check only judges promotions the memo claims).
 */
object PromoBundle {
    private val lenient = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun obj(e: kotlinx.serialization.json.JsonElement?) = e as? JsonObject
    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.long(k: String): Long? = str(k)?.toLongOrNull()

    /** The live offers of the stored `offers` section (the server sends only active, line-level offers of a v1 type); empty when there is none. */
    fun offers(offersJson: String?): List<PromoOffer> {
        val arr = offersJson?.let { runCatching { lenient.parseToJsonElement(it) }.getOrNull() } as? JsonArray ?: return emptyList()
        return arr.mapNotNull { e -> runCatching { one(obj(e) ?: return@mapNotNull null) }.getOrNull() }
    }

    private fun one(o: JsonObject): PromoOffer? {
        if (o.str("level") != "line") return null
        val type = PromoType.entries.firstOrNull { it.wire == o.str("offer_type") } ?: return null
        val qualifying = (o["qualifying"] as? JsonArray).orEmpty().mapNotNull { q -> obj(q)?.let { ProductRef(it.str("product_level") ?: return@let null, it.long("product_id") ?: return@let null) } }.toSet()
        val scope = (o["scope"] as? JsonArray).orEmpty().mapNotNull { q -> obj(q)?.let { ScopeRef(it.str("node_type") ?: return@let null, it.long("node_id") ?: return@let null) } }.toSet()
        return PromoOffer(
            offerId = o.long("id") ?: return null, offerVersionId = o.long("offer_version_id") ?: return null, type = type,
            validFrom = LocalDate.parse(o.str("valid_from") ?: return null), validTo = LocalDate.parse(o.str("valid_to") ?: return null),
            thresholdQtyBase = o.long("threshold_qty_base"), discountBp = o.long("discount_bp")?.toInt(), discountMtkPerUnit = o.long("discount_mtk_per_unit"),
            rewardSkuId = o.long("reward_sku_id"), rewardQtyBase = o.long("reward_qty_base"), qualifying = qualifying, scope = scope,
        )
    }

    /** The product refs (sku, variant, brand, category) of each SKU, from the stored `products` section's `nodes` and each SKU's variant id. A SKU whose chain is cut keeps the refs it has. */
    fun skuRefs(productsJson: String?, variantBySku: Map<Long, Long>): Map<Long, Set<ProductRef>> {
        val nodes = (productsJson?.let { runCatching { lenient.parseToJsonElement(it) }.getOrNull() } as? JsonObject)?.get("nodes") as? JsonArray
        val parent = HashMap<Long, Long?>(); val level = HashMap<Long, String>()
        nodes.orEmpty().forEach { e -> obj(e)?.let { n -> n.long("id")?.let { id -> parent[id] = n.long("parent_id"); n.str("level")?.let { level[id] = it } } } }
        return variantBySku.mapValues { (sku, variant) ->
            val refs = linkedSetOf(ProductRef("sku", sku), ProductRef("variant", variant))
            var at: Long? = parent[variant]
            var hops = 0
            while (at != null && hops++ < 6) { // variant > brand > segment > category
                when (level[at]) { "brand" -> refs += ProductRef("brand", at); "category" -> refs += ProductRef("category", at) }
                at = parent[at]
            }
            refs
        }
    }

    /**
     * The outlet's scope chain: its route and sub-channel plus the user's own wing, division, territory and zone (`user.geography`, once per bundle). The server derives the chain from
     * the outlet itself; an SR whose route lies in another zone than the home zone would differ on a zone-scoped offer, and the server re-check then holds the memo for review (never drops it).
     */
    fun outletNodes(userJson: String?, routeId: Long, subChannelId: Long?): Set<ScopeRef> {
        val g = obj((userJson?.let { runCatching { lenient.parseToJsonElement(it) }.getOrNull() } as? JsonObject)?.get("geography"))
        val out = LinkedHashSet<ScopeRef>()
        out += ScopeRef("route", routeId)
        subChannelId?.let { out += ScopeRef("sub_channel", it) }
        g?.let { geo -> for (t in listOf("wing", "division", "territory", "zone")) obj(geo[t])?.long("id")?.let { out += ScopeRef(t, it) } }
        return out
    }
}
