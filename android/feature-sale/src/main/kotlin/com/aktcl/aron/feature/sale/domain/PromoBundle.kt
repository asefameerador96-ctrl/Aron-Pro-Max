package com.aktcl.aron.feature.sale.domain

import com.aktcl.aron.rules.ComboItem
import com.aktcl.aron.rules.ProductRef
import com.aktcl.aron.rules.PromoOffer
import com.aktcl.aron.rules.PromoSlabStep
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
        // `line` offers, and `memo` offers (Entire Memo, contract 1.36.0, D-PROMO-MECH-01); a level this phone does not know is skipped
        val level = com.aktcl.aron.rules.PromoLevel.entries.firstOrNull { it.wire == o.str("level") } ?: return null
        // quantity tiers (contract 1.32.0, D-PROMO-SLAB-01) are priced; an offer that carries a rule this phone does not know (`rule`, `slabs`) is SKIPPED, never priced as a flat rate: the server would not recompute it the same way
        if (listOf("rule", "slabs").any { k -> o[k].let { v -> v != null && v !is kotlinx.serialization.json.JsonNull && !(v is JsonArray && v.isEmpty()) && !(v is JsonObject && v.isEmpty()) } }) return null
        val type = PromoType.entries.firstOrNull { it.wire == o.str("offer_type") } ?: return null
        val qualifying = (o["qualifying"] as? JsonArray).orEmpty().mapNotNull { q -> obj(q)?.let { ProductRef(it.str("product_level") ?: return@let null, it.long("product_id") ?: return@let null) } }.toSet()
        val scope = (o["scope"] as? JsonArray).orEmpty().mapNotNull { q -> obj(q)?.let { ScopeRef(it.str("node_type") ?: return@let null, it.long("node_id") ?: return@let null) } }.toSet()
        // a tier list the shared rules refuse (overlap, two benefits) makes the PromoOffer constructor throw: the offer is skipped, never priced on a guess
        val tiers = (o["tiers"] as? JsonArray).orEmpty().map { t ->
            val x = obj(t) ?: return null
            PromoSlabStep(
                fromQtyBase = x.long("from_qty_base") ?: return null, bp = x.long("discount_bp")?.toInt(), mtkPerUnit = x.long("discount_mtk_per_unit"),
                toQtyBase = x.long("to_qty_base"), rewardQtyBase = x.long("reward_qty_base"),
            )
        }
        return PromoOffer(
            offerId = o.long("id") ?: return null, offerVersionId = o.long("offer_version_id") ?: return null, type = type,
            validFrom = LocalDate.parse(o.str("valid_from") ?: return null), validTo = LocalDate.parse(o.str("valid_to") ?: return null),
            thresholdQtyBase = o.long("threshold_qty_base"), discountBp = o.long("discount_bp")?.toInt(), discountMtkPerUnit = o.long("discount_mtk_per_unit"),
            rewardSkuId = o.long("reward_sku_id"), rewardQtyBase = o.long("reward_qty_base"), qualifying = qualifying, scope = scope, slabs = tiers,
            crossSku = o.str("cross_sku") == "true", stackable = o.str("stacking") == "stackable", level = level, memoMinValueMtk = o.long("min_memo_value_mtk"),
            // Combo (contract 1.38.0, D-PROMO-COMBO-01): a list the shared rules refuse (one item, a repeated SKU, a threshold beside it) makes the constructor throw, so the offer is skipped, never priced on a guess
            combo = (o["combo"] as? JsonArray).orEmpty().map { c -> val x = obj(c) ?: return null; ComboItem(x.long("sku_id") ?: return null, x.long("qty_base") ?: return null) },
            perSet = o.str("per_set") == "true", maxSets = o.long("max_sets")?.toInt(),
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

    /** The title of each served offer version (`offer_version_id` to English and Bangla), for the review screen. */
    fun titles(offersJson: String?): Map<Long, OfferTitle> {
        val arr = offersJson?.let { runCatching { lenient.parseToJsonElement(it) }.getOrNull() } as? JsonArray ?: return emptyMap()
        return arr.mapNotNull { e -> obj(e)?.let { o -> o.long("offer_version_id")?.let { id -> o.str("title_en")?.let { id to OfferTitle(it, o.str("title_bn")) } } } }.toMap()
    }

    /**
     * The scope nodes the phone knows for the outlet it sells to: its route and its sub-channel. The server resolves every geography node of an offer (wing, division, territory, zone, route)
     * against the routes of the bundle BEFORE serving it, as `route` nodes, so the route is all the phone needs, in whatever zone it sits (the server re-check uses the outlet's full chain and reaches the same answer).
     *
     * [audienceIds] are the audience versions the outlet is a frozen member of (the `audiences` section, contract 1.57.0, D-AUDIENCE-01): each is one more node, `audience`, so an offer
     * scoped to an audience applies only to its members. With none, an audience offer never applies (the server re-check reads the same frozen list).
     */
    fun outletNodes(routeId: Long, subChannelId: Long?, audienceIds: Set<Long> = emptySet()): Set<ScopeRef> =
        setOfNotNull(ScopeRef("route", routeId), subChannelId?.let { ScopeRef("sub_channel", it) }) + audienceIds.map { ScopeRef("audience", it) }

    /**
     * The audience versions [outletId] is a member of, from the stored `audiences` section: an array of `{audience_version_id, outlet_ids}` (contract 1.57.0, `BundleAudience`).
     * A missing section, `null`, text that is not an array, or a row that cannot be read gives no membership: not eligible, never a guess.
     */
    fun audienceIds(audiencesJson: String?, outletId: Long): Set<Long> {
        val arr = audiencesJson?.let { runCatching { lenient.parseToJsonElement(it) }.getOrNull() } as? JsonArray ?: return emptySet()
        return arr.mapNotNull { e ->
            val o = obj(e) ?: return@mapNotNull null
            val id = o.long("audience_version_id") ?: return@mapNotNull null
            val member = (o["outlet_ids"] as? JsonArray).orEmpty().any { (it as? JsonPrimitive)?.contentOrNull?.toLongOrNull() == outletId }
            if (member) id else null
        }.toSet()
    }
}
