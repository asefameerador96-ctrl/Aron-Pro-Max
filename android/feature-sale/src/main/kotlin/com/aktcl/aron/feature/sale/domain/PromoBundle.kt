package com.aktcl.aron.feature.sale.domain

import com.aktcl.aron.rules.BenefitKind
import com.aktcl.aron.rules.ComboItem
import com.aktcl.aron.rules.GapRule
import com.aktcl.aron.rules.ProductRef
import com.aktcl.aron.rules.PromoLevel
import com.aktcl.aron.rules.PromoOffer
import com.aktcl.aron.rules.PromoScheme
import com.aktcl.aron.rules.PromoSlabStep
import com.aktcl.aron.rules.PromoType
import com.aktcl.aron.rules.QtyBasis
import com.aktcl.aron.rules.SchemeBenefit
import com.aktcl.aron.rules.SchemePrize
import com.aktcl.aron.rules.SchemeTier
import com.aktcl.aron.rules.ScopeRef
import com.aktcl.aron.rules.TierKind
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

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
        val level = PromoLevel.entries.firstOrNull { it.wire == o.str("level") } ?: return null
        // a LADDER (contract 1.59.0, lane promo-engine-2, D-PROMO2-01) is its `rule` and nothing else; a rule this phone cannot read exactly is skipped, never priced on a guess
        if (o.str("offer_type") == PromoType.LADDER.wire) return ladder(o, level)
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
            // stacking `additive` ("always adds", contract 1.59.0): given on top of whatever else applies; a build before this release read it as exclusive (it gave less, never more)
            additive = o.str("stacking") == "additive", groupCode = o.str("group_code").orEmpty(),
            // Combo (contract 1.38.0, D-PROMO-COMBO-01): a list the shared rules refuse (one item, a repeated SKU, a threshold beside it) makes the constructor throw, so the offer is skipped, never priced on a guess
            combo = (o["combo"] as? JsonArray).orEmpty().map { c -> val x = obj(c) ?: return null; ComboItem(x.long("sku_id") ?: return null, x.long("qty_base") ?: return null) },
            perSet = o.str("per_set") == "true", maxSets = o.long("max_sets")?.toInt(),
        )
    }

    private fun ladder(o: JsonObject, level: PromoLevel): PromoOffer? {
        val scheme = scheme(obj(o["rule"]) ?: return null) ?: return null
        val stacking = o.str("stacking")
        if (stacking != "exclusive" && stacking != "additive") return null
        val qualifying = (o["qualifying"] as? JsonArray).orEmpty().mapNotNull { q -> obj(q)?.let { ProductRef(it.str("product_level") ?: return@let null, it.long("product_id") ?: return@let null) } }.toSet()
        val scope = (o["scope"] as? JsonArray).orEmpty().mapNotNull { q -> obj(q)?.let { ScopeRef(it.str("node_type") ?: return@let null, it.long("node_id") ?: return@let null) } }.toSet()
        // the constructor runs `PromoSchemes.validate`, the ONE judge of a scheme: a ladder the shared rules refuse throws and the offer is skipped
        return PromoOffer(
            offerId = o.long("id") ?: return null, offerVersionId = o.long("offer_version_id") ?: return null, type = PromoType.LADDER,
            validFrom = LocalDate.parse(o.str("valid_from") ?: return null), validTo = LocalDate.parse(o.str("valid_to") ?: return null),
            qualifying = qualifying, scope = scope, level = level, scheme = scheme, additive = stacking == "additive", groupCode = o.str("group_code").orEmpty(),
        )
    }

    private val SCHEME_KEYS = setOf("basis", "min_qty_base", "max_qty_base", "gap_rule", "must_include", "cap", "memo_label_en", "memo_label_bn", "tiers")
    private val TIER_KEYS = setOf("from_qty_base", "to_qty_base", "kind", "block_qty_base", "benefits")
    private val BENEFIT_KEYS = setOf("kind", "amount_mtk", "sku_id", "gift_id", "qty", "prizes", "name_en", "name_bn")
    private val PRIZE_KEYS = setOf("weight", "amount_mtk", "sku_id", "gift_id", "qty", "name_en", "name_bn")
    private val REF_LEVELS = setOf("category", "brand", "variant", "sku")

    private class Unreadable : RuntimeException()
    private fun nul(e: JsonElement?) = e == null || e is JsonNull
    /** A whole number written as a JSON number (never text), or null when the member is absent or null; anything else is a rule this phone cannot read. */
    private fun JsonObject.num(k: String): Long? {
        val e = this[k]
        if (nul(e)) return null
        val p = e as? JsonPrimitive ?: throw Unreadable()
        if (p.isString) throw Unreadable()
        return p.longOrNull ?: throw Unreadable()
    }
    private fun JsonObject.req(k: String): Long = num(k) ?: throw Unreadable()
    private fun JsonObject.word(k: String): String? {
        val e = this[k]
        if (nul(e)) return null
        val p = e as? JsonPrimitive ?: throw Unreadable()
        if (!p.isString) throw Unreadable()
        return p.content
    }
    private fun JsonObject.objects(k: String): List<JsonObject> {
        val e = this[k]
        if (nul(e)) return emptyList()
        return (e as? JsonArray ?: throw Unreadable()).map { it as? JsonObject ?: throw Unreadable() }
    }
    private fun JsonObject.only(allowed: Set<String>) { if (keys.any { it !in allowed }) throw Unreadable() }

    /**
     * The served ladder `rule` (contract `LadderRule`) as the shared [PromoScheme], read as STRICTLY as the server reads the stored scheme (`PromoSchemeJson.parse`): a member this build
     * does not know, a number sent as text or a missing required member gives null, so the offer is skipped (a later server may add a member that changes the money).
     * `name_en` / `name_bn` on a gift are display members; the memo labels are read by [ladderTexts].
     */
    fun scheme(o: JsonObject): PromoScheme? = try {
        o.only(SCHEME_KEYS)
        o.word("memo_label_en"); o.word("memo_label_bn")
        val must = o.objects("must_include").map { m ->
            m.only(setOf("product_level", "product_id"))
            ProductRef(m.word("product_level")?.takeIf { it in REF_LEVELS } ?: throw Unreadable(), m.req("product_id"))
        }.toSet()
        val cap = o["cap"]?.takeUnless { nul(it) }?.let { c -> (c as? JsonObject ?: throw Unreadable()).also { it.only(setOf("limit_mtk")) }.req("limit_mtk") }
        val tiers = o.objects("tiers").map { t ->
            t.only(TIER_KEYS)
            SchemeTier(
                t.req("from_qty_base"), t.num("to_qty_base"), TierKind.entries.firstOrNull { it.wire == t.word("kind") } ?: throw Unreadable(), t.num("block_qty_base"),
                t.objects("benefits").map { b ->
                    b.only(BENEFIT_KEYS)
                    SchemeBenefit(
                        BenefitKind.entries.firstOrNull { it.wire == b.word("kind") } ?: throw Unreadable(), b.num("amount_mtk"), b.num("sku_id"), b.num("gift_id"), b.num("qty"),
                        b.objects("prizes").map { p ->
                            p.only(PRIZE_KEYS)
                            val w = p.req("weight")
                            if (w !in 0..Int.MAX_VALUE) throw Unreadable()
                            SchemePrize(w.toInt(), p.num("amount_mtk"), p.num("sku_id"), p.num("gift_id"), p.num("qty"))
                        },
                    )
                },
            )
        }
        val gap = o.word("gap_rule")?.let { g -> GapRule.entries.firstOrNull { it.wire == g } ?: throw Unreadable() } ?: GapRule.LOWER_TIER
        PromoScheme(QtyBasis.entries.firstOrNull { it.wire == o.word("basis") } ?: throw Unreadable(), tiers, o.num("min_qty_base"), o.num("max_qty_base"), gap, must, cap)
    } catch (e: Unreadable) { null }

    /**
     * What the review shows of each served ladder beyond its title (by offer version id): the memo label ("SS Reward") and the names of its gifts, which travel inside the offer row
     * (the phone has no gift catalogue for promotions). An offer that is not a ladder, or that has no rule object, has no entry.
     */
    fun ladderTexts(offersJson: String?): Map<Long, LadderText> {
        val arr = offersJson?.let { runCatching { lenient.parseToJsonElement(it) }.getOrNull() } as? JsonArray ?: return emptyMap()
        return arr.mapNotNull { e ->
            val o = obj(e) ?: return@mapNotNull null
            if (o.str("offer_type") != PromoType.LADDER.wire) return@mapNotNull null
            val id = o.long("offer_version_id") ?: return@mapNotNull null
            val rule = obj(o["rule"]) ?: return@mapNotNull null
            val gifts = HashMap<Long, OfferTitle>()
            fun gift(x: JsonObject) { val g = x.long("gift_id") ?: return; val en = x.str("name_en")?.takeIf { it.isNotBlank() } ?: return; gifts[g] = OfferTitle(en, x.str("name_bn")) }
            (rule["tiers"] as? JsonArray).orEmpty().forEach { t ->
                (obj(t)?.get("benefits") as? JsonArray).orEmpty().forEach { b -> obj(b)?.let { bo -> gift(bo); (bo["prizes"] as? JsonArray).orEmpty().forEach { p -> obj(p)?.let { gift(it) } } } }
            }
            id to LadderText(rule.str("memo_label_en")?.takeIf { it.isNotBlank() }, rule.str("memo_label_bn")?.takeIf { it.isNotBlank() }, gifts)
        }.toMap()
    }

    /** The group of each served offer (`id` to `group_code`; none or blank is left out): the daily cap of a ladder counts the cash of every offer of its group. */
    fun groups(offersJson: String?): Map<Long, String> {
        val arr = offersJson?.let { runCatching { lenient.parseToJsonElement(it) }.getOrNull() } as? JsonArray ?: return emptyMap()
        return arr.mapNotNull { e -> obj(e)?.let { o -> o.long("id")?.let { id -> o.str("group_code")?.takeIf { it.isNotEmpty() }?.let { id to it } } } }.toMap()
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
