package com.aktcl.aron.backend.platform

import com.aktcl.aron.rules.BenefitKind
import com.aktcl.aron.rules.GapRule
import com.aktcl.aron.rules.ProductRef
import com.aktcl.aron.rules.PromoScheme
import com.aktcl.aron.rules.QtyBasis
import com.aktcl.aron.rules.SchemeBenefit
import com.aktcl.aron.rules.SchemePrize
import com.aktcl.aron.rules.SchemeTier
import com.aktcl.aron.rules.TierKind
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * The JSON form of a ladder scheme (lane promo-engine-2, D-PROMO2-01): what the portal sends as `rule`, what `offer_version.rule -> 'scheme'` stores and what the phone is served
 * as the offer member `rule` (contract `LadderRule`). ONE strict reader for the admin API, the bundle and the sync re-check: an unknown member, a wrong type or a missing required
 * member throws [Bad] with a JSON pointer (relative to the scheme) and a stable code. The numeric and shape rules are `PromoSchemes.validate` (shared rules), not here.
 * `name_en` / `name_bn` on a gift benefit are display members the server adds when it serves the offer; they are accepted and ignored.
 */
object PromoSchemeJson {
    class Bad(val pointer: String, val code: String) : RuntimeException("$pointer: $code")

    private val SCHEME = setOf("basis", "min_qty_base", "max_qty_base", "gap_rule", "must_include", "cap", "memo_label_en", "memo_label_bn", "tiers")
    private val TIER = setOf("from_qty_base", "to_qty_base", "kind", "block_qty_base", "benefits")
    private val BENEFIT = setOf("kind", "amount_mtk", "sku_id", "gift_id", "qty", "prizes", "name_en", "name_bn")
    private val PRIZE = setOf("weight", "amount_mtk", "sku_id", "gift_id", "qty", "name_en", "name_bn")
    private val LEVELS = setOf("category", "brand", "variant", "sku")
    const val MAX_LABEL = 60

    private fun JsonObject.only(at: String, allowed: Set<String>) { keys.firstOrNull { it !in allowed }?.let { throw Bad("$at/$it", "unknown_member") } }
    private fun nul(e: JsonElement?) = e == null || e is JsonNull
    private fun JsonObject.long(at: String, k: String): Long? {
        val e = this[k]
        if (nul(e)) return null
        val p = e as? JsonPrimitive ?: throw Bad("$at/$k", "integer_required")
        if (p.isString) throw Bad("$at/$k", "integer_required")
        return p.longOrNull ?: throw Bad("$at/$k", "integer_required")
    }
    private fun JsonObject.req(at: String, k: String): Long = long(at, k) ?: throw Bad("$at/$k", "required")
    private fun JsonObject.text(at: String, k: String): String? {
        val e = this[k]
        if (nul(e)) return null
        val p = e as? JsonPrimitive ?: throw Bad("$at/$k", "string_required")
        if (!p.isString) throw Bad("$at/$k", "string_required")
        return p.content
    }
    private fun <T> JsonObject.pick(at: String, k: String, all: List<T>, wire: (T) -> String, default: T? = null): T {
        val s = text(at, k) ?: return default ?: throw Bad("$at/$k", "required")
        return all.firstOrNull { wire(it) == s } ?: throw Bad("$at/$k", "unknown_value")
    }
    private fun JsonObject.arr(at: String, k: String): List<JsonObject> {
        val e = this[k]
        if (nul(e)) return emptyList()
        val a = e as? JsonArray ?: throw Bad("$at/$k", "array_required")
        return a.mapIndexed { i, x -> x as? JsonObject ?: throw Bad("$at/$k/$i", "object_required") }
    }

    /** The two memo labels of a scheme (each null or 1..[MAX_LABEL] characters). */
    fun labels(o: JsonObject): Pair<String?, String?> {
        fun one(k: String): String? = o.text("", k)?.also { if (it.isBlank() || it.length > MAX_LABEL) throw Bad("/$k", "out_of_range") }
        return one("memo_label_en") to one("memo_label_bn")
    }

    fun parse(o: JsonObject): PromoScheme {
        o.only("", SCHEME)
        labels(o)
        val must = o.arr("", "must_include").mapIndexed { i, m ->
            val at = "/must_include/$i"
            m.only(at, setOf("product_level", "product_id"))
            val level = m.text(at, "product_level") ?: throw Bad("$at/product_level", "required")
            if (level !in LEVELS) throw Bad("$at/product_level", "unknown_value")
            ProductRef(level, m.req(at, "product_id"))
        }.toSet()
        val cap = o["cap"]?.takeUnless { nul(it) }?.let { c ->
            val co = c as? JsonObject ?: throw Bad("/cap", "object_required")
            co.only("/cap", setOf("limit_mtk"))
            co.req("/cap", "limit_mtk")
        }
        val tiers = o.arr("", "tiers").mapIndexed { i, t ->
            val at = "/tiers/$i"
            t.only(at, TIER)
            SchemeTier(
                t.req(at, "from_qty_base"), t.long(at, "to_qty_base"), t.pick(at, "kind", TierKind.entries, { it.wire }), t.long(at, "block_qty_base"),
                t.arr(at, "benefits").mapIndexed { j, b ->
                    val bat = "$at/benefits/$j"
                    b.only(bat, BENEFIT)
                    SchemeBenefit(
                        b.pick(bat, "kind", BenefitKind.entries, { it.wire }), b.long(bat, "amount_mtk"), b.long(bat, "sku_id"), b.long(bat, "gift_id"), b.long(bat, "qty"),
                        b.arr(bat, "prizes").mapIndexed { k, p ->
                            val pat = "$bat/prizes/$k"
                            p.only(pat, PRIZE)
                            val w = p.req(pat, "weight")
                            if (w !in 0..Int.MAX_VALUE) throw Bad("$pat/weight", "out_of_range")
                            SchemePrize(w.toInt(), p.long(pat, "amount_mtk"), p.long(pat, "sku_id"), p.long(pat, "gift_id"), p.long(pat, "qty"))
                        },
                    )
                },
            )
        }
        return PromoScheme(
            o.pick("", "basis", QtyBasis.entries, { it.wire }), tiers, o.long("", "min_qty_base"), o.long("", "max_qty_base"),
            o.pick("", "gap_rule", GapRule.entries, { it.wire }, GapRule.LOWER_TIER), must, cap,
        )
    }

    /** The scheme of a version's `rule` jsonb text (`{"scheme":{...}}`), or null when there is none. Throws [Bad] on a scheme this reader refuses. */
    fun fromRule(rule: String?): PromoScheme? = schemeObject(rule)?.let { parse(it) }

    fun schemeObject(rule: String?): JsonObject? =
        (rule?.let { kotlinx.serialization.json.Json.parseToJsonElement(it) } as? JsonObject)?.get("scheme") as? JsonObject

    /** The SKUs a scheme can give free (benefits and prize entries). */
    fun skuIds(s: PromoScheme): Set<Long> = s.tiers.flatMap { t -> t.benefits.flatMap { b -> listOfNotNull(b.skuId) + b.prizes.mapNotNull { it.skuId } } }.toSet()

    /** The gifts a scheme can give (benefits and prize entries). */
    fun giftIds(s: PromoScheme): Set<Long> = s.tiers.flatMap { t -> t.benefits.flatMap { b -> listOfNotNull(b.giftId) + b.prizes.mapNotNull { it.giftId } } }.toSet()

    /** [scheme] with `name_en` / `name_bn` set on every gift benefit and gift prize entry from [names] (gift id to the two names); what the phone is served. */
    fun withGiftNames(scheme: JsonObject, names: Map<Long, Pair<String, String?>>): JsonObject {
        fun named(o: JsonObject): JsonObject {
            val id = (o["gift_id"] as? JsonPrimitive)?.longOrNull
            val n = id?.let { names[it] }
            val m = LinkedHashMap<String, JsonElement>(o)
            if (n != null) { m["name_en"] = JsonPrimitive(n.first); m["name_bn"] = n.second?.let { JsonPrimitive(it) } ?: JsonNull }
            (o["prizes"] as? JsonArray)?.let { ps -> m["prizes"] = JsonArray(ps.map { p -> (p as? JsonObject)?.let { named(it) } ?: p }) }
            return JsonObject(m)
        }
        val m = LinkedHashMap<String, JsonElement>(scheme)
        (scheme["tiers"] as? JsonArray)?.let { ts ->
            m["tiers"] = JsonArray(ts.map { t ->
                val to = t as? JsonObject ?: return@map t
                val tm = LinkedHashMap<String, JsonElement>(to)
                (to["benefits"] as? JsonArray)?.let { bs -> tm["benefits"] = JsonArray(bs.map { b -> (b as? JsonObject)?.let { named(it) } ?: b }) }
                JsonObject(tm)
            })
        }
        return JsonObject(m)
    }
}
