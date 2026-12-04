package com.aktcl.aron.backend.platform.audience

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.contract.ProblemCode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The audience measure catalogue, v1 (lane audience-rules, contract 1.57.0). An audience is a set of outlets chosen by a RULE over what each outlet bought: a tree
 * `{"op":"all","items":[leaf, ...]}` of 1 to [MAX_LEAVES] leaves, all of which must hold. A leaf names a measure of this FIXED catalogue (nothing is an expression or SQL typed
 * in the portal), the brands or SKUs it counts, a mode and a threshold: `{"measure":"brand_qty"|"sku_qty","ids":[..],"mode":"every_month"|"total","threshold":n}`. The
 * comparison is always "at least"; quantities are BASE units (integer, no division, no float). Unknown members are refused.
 */
object AudienceMeasures {
    /** One catalogue entry: the unit of its threshold, the kind of id its `ids` carry and the modes it supports. */
    class Measure(val code: String, val unit: String, val idKind: String, val modes: List<String>, val labelEn: String, val labelBn: String)

    const val BRAND_QTY = "brand_qty"
    const val SKU_QTY = "sku_qty"
    const val EVERY_MONTH = "every_month"
    const val TOTAL = "total"

    const val MAX_LEAVES = 4
    const val MAX_IDS = 20
    const val MAX_LOOKBACK_MONTHS = 6

    /** More members than this and a run is refused (`too_many_members`); a preview and a write answer 400 with the same field code. */
    const val MAX_MEMBERS = 300_000

    const val MIXED_UNITS = "mixed_units"
    const val TOO_MANY_MEMBERS = "too_many_members"
    const val AGGREGATES_NOT_READY = "aggregates_not_ready"

    val KEY_RE = Regex("^[a-z][a-z0-9_]{1,39}$")
    private val MODES = listOf(EVERY_MONTH, TOTAL)
    private val POSITIVE_LONG = Regex("^[1-9][0-9]{0,17}$")
    private val LEAF_MEMBERS = setOf("measure", "ids", "mode", "threshold")
    private val TREE_MEMBERS = setOf("op", "items")
    private val CONTENT_MEMBERS = setOf("tree", "lookback_months")

    val CATALOGUE: List<Measure> = listOf(
        Measure(BRAND_QTY, "base_qty", "brand", MODES, "Brand quantity bought (base units, the brand of each sale day)", "ব্র্যান্ডের ক্রয়ের পরিমাণ (বেস একক)"),
        Measure(SKU_QTY, "base_qty", "sku", MODES, "SKU quantity bought (base units)", "এসকেইউ-এর ক্রয়ের পরিমাণ (বেস একক)"),
    )

    private val BY_CODE = CATALOGUE.associateBy { it.code }
    fun of(code: String): Measure? = BY_CODE[code]

    fun toJson(): JsonObject = buildJsonObject {
        put("measures", buildJsonArray {
            CATALOGUE.forEach { m ->
                add(buildJsonObject {
                    put("code", m.code); put("unit", m.unit); put("id_kind", m.idKind)
                    put("modes", buildJsonArray { m.modes.forEach { add(JsonPrimitive(it)) } })
                    put("label_en", m.labelEn); put("label_bn", m.labelBn)
                })
            }
        })
        put("max_leaves", MAX_LEAVES); put("max_ids", MAX_IDS); put("max_lookback_months", MAX_LOOKBACK_MONTHS)
    }

    /** One condition: the outlet bought at least [threshold] base units of [ids] in every month of the window ([EVERY_MONTH]) or over the whole window ([TOTAL]). [ids] is ascending. */
    data class Leaf(val measure: String, val ids: List<Long>, val mode: String, val threshold: Long) {
        fun toJson(): JsonObject = buildJsonObject {
            put("measure", measure); put("ids", buildJsonArray { ids.forEach { add(JsonPrimitive(it)) } }); put("mode", mode); put("threshold", threshold)
        }
    }

    /** The validated tree: every leaf must hold. */
    data class Tree(val leaves: List<Leaf>) {
        fun toJson(): JsonObject = buildJsonObject { put("op", "all"); put("items", buildJsonArray { leaves.forEach { add(it.toJson()) } }) }
    }

    /** A validated rule: the tree and the number of complete months it looks back over. */
    data class Content(val tree: Tree, val lookbackMonths: Int) {
        fun toJson(): JsonObject = buildJsonObject { put("tree", tree.toJson()); put("lookback_months", lookbackMonths) }
    }

    private fun bad(pointer: String, code: String): Nothing = throw ApiProblem(ProblemCode.ERR_VALIDATION, "invalid $pointer", errors = listOf(FieldError(pointer, code)))

    private fun word(o: JsonObject, k: String, pointer: String): String {
        val p = o[k] as? JsonPrimitive
        if (p == null || p is JsonNull) bad(pointer, "required")
        if (!p.isString) bad(pointer, "invalid_type")
        return p.content
    }

    private fun positive(e: JsonElement?, pointer: String): Long {
        val p = e as? JsonPrimitive
        if (p == null || p is JsonNull) bad(pointer, "required")
        if (p.isString || !POSITIVE_LONG.matches(p.content)) bad(pointer, "invalid_value")
        return p.content.toLong()
    }

    /** Shape and whitelist checks of a tree (no database): the stored form is exactly [Tree.toJson]. */
    fun parseTree(e: JsonElement?, pointer: String = "body.tree"): Tree {
        if (e == null || e is JsonNull) bad(pointer, "required")
        val o = e as? JsonObject ?: bad(pointer, "invalid_type")
        o.keys.firstOrNull { it !in TREE_MEMBERS }?.let { bad("$pointer.$it", "unknown_member") }
        if (word(o, "op", "$pointer.op") != "all") bad("$pointer.op", "unsupported_op")
        val items = o["items"] as? JsonArray ?: bad("$pointer.items", "required")
        if (items.isEmpty() || items.size > MAX_LEAVES) bad("$pointer.items", "length")
        return Tree(items.mapIndexed { i, item ->
            val at = "$pointer.items[$i]"
            val l = item as? JsonObject ?: bad(at, "invalid_type")
            l.keys.firstOrNull { it !in LEAF_MEMBERS }?.let { bad("$at.$it", "unknown_member") }
            val measure = word(l, "measure", "$at.measure")
            val m = of(measure) ?: bad("$at.measure", "unknown_measure")
            val mode = word(l, "mode", "$at.mode")
            if (mode !in m.modes) bad("$at.mode", "unsupported_mode")
            val idsArr = l["ids"] as? JsonArray ?: bad("$at.ids", "required")
            if (idsArr.isEmpty() || idsArr.size > MAX_IDS) bad("$at.ids", "length")
            val ids = idsArr.mapIndexed { j, id -> positive(id, "$at.ids[$j]") }
            if (ids.toSet().size != ids.size) bad("$at.ids", "duplicate")
            Leaf(measure, ids.sorted(), mode, positive(l["threshold"], "$at.threshold"))
        })
    }

    fun parseLookback(e: JsonElement?, pointer: String = "body.lookback_months"): Int {
        val p = e as? JsonPrimitive
        if (p == null || p is JsonNull) bad(pointer, "required")
        if (p.isString) bad(pointer, "invalid_type")
        return p.content.toIntOrNull()?.takeIf { it in 1..MAX_LOOKBACK_MONTHS } ?: bad(pointer, "out_of_range")
    }

    /** The rule of a request or of a stored payload: exactly `tree` and `lookback_months`; any other member is refused. */
    fun parseContent(body: JsonObject, pointerBase: String = "body"): Content {
        body.keys.firstOrNull { it !in CONTENT_MEMBERS }?.let { bad("$pointerBase.$it", "unknown_member") }
        return Content(parseTree(body["tree"], "$pointerBase.tree"), parseLookback(body["lookback_months"], "$pointerBase.lookback_months"))
    }
}
