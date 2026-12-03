package com.aktcl.aron.backend.platform.kpi

import com.aktcl.aron.contract.Role
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jdbi.v3.core.Handle
import java.time.LocalDate

/**
 * The KPI registry (lane kpi-registry, D-KPI-REG-01, owner decision D-OWNER-CONFIG-PORTALS-01): what the SR KPI bundle, the KPI dashboard and the
 * KPI reports show is data, read from `app.kpi_def_version`, not code. A definition names a SOURCE MEASURE from the fixed catalogue [KpiMeasures]
 * (server measures that the code computes; nothing is an expression or SQL typed in the portal), the whitelisted filters of that measure, the
 * roles that see it, its order and whether it is active. Versions are effective-dated by the first day of a month; a reader takes, for a business
 * date, the version with the greatest `effective_from` not after the date ([KpiRegistry.effective]).
 */
object KpiMeasures {
    /** One catalogue entry: its unit, the filters it supports and whether at most one active definition of it may exist. */
    class Measure(val code: String, val unit: String, val filters: Set<String>, val singleton: Boolean, val labelEn: String, val labelBn: String)

    const val BRAND_ROWS = "brand_rows"
    const val VOLUME_TOTAL = "volume_total"
    const val MEMO_TOTAL = "memo_total"
    const val CATEGORY_VOLUME = "category_volume"
    const val MONTH_ALLOCATION = "month_allocation"
    const val CPR_BLOCK = "cpr_block"

    const val F_BRANDS = "brand_ids"
    const val F_CATEGORIES = "category_codes"
    const val F_SKUS = "sku_ids"

    /** The SKU categories of `app.sku.category_code` (the column's CHECK). */
    val SKU_CATEGORIES: Set<String> = setOf("cigarette", "bidi", "lighter", "match")

    /** The categories the category rows of the KPI screens may carry (the contract's `KpiCategory.category_code`). */
    val CATEGORY_ROW_CATEGORIES: Set<String> = setOf("bidi", "lighter", "match")

    val CATALOGUE: List<Measure> = listOf(
        // No brand cut until the bundle also sends the volume total's own packets over the same rows: a cut list would break the phone's packet total (the listed brands' packets stop adding up to volume.target).
        Measure(BRAND_ROWS, "mixed", emptySet(), true, "Brand rows (volume, memo and allocated KPI per brand)", "ব্র্যান্ডের সারি (ভলিউম, মেমো ও বরাদ্দ কেপিআই)"),
        // The phone and the dashboard show the volume total as the cigarette total in packets and the memo total as the all-memo count, and the bundle carries no brand or SKU filter: until it does, the measure takes only the cigarette category filter.
        Measure(VOLUME_TOTAL, "base_qty", setOf(F_CATEGORIES), true, "Volume total (sold quantity against the SKU targets, base units)", "ভলিউম মোট (বিক্রি বনাম এসকেইউ টার্গেট, বেস একক)"),
        Measure(MEMO_TOTAL, "memos", emptySet(), true, "Memo total (the sum of the brand rows' memo counts)", "মেমো মোট (ব্র্যান্ডের সারির মেমো সংখ্যার যোগফল)"),
        Measure(CATEGORY_VOLUME, "base_qty", setOf(F_CATEGORIES), false, "Category row (bidi, lighter or match volume)", "ক্যাটাগরির সারি (বিড়ি, লাইটার বা ম্যাচের ভলিউম)"),
        Measure(MONTH_ALLOCATION, "mtk", emptySet(), true, "Month KPI allocation (integer milli-taka)", "মাসের কেপিআই বরাদ্দ (পূর্ণসংখ্যা মিলি-টাকা)"),
        Measure(CPR_BLOCK, "bp", emptySet(), true, "CPR target block (basis points and allocation)", "সিপিআর টার্গেট ব্লক (বেসিস পয়েন্ট ও বরাদ্দ)"),
    )

    private val BY_CODE = CATALOGUE.associateBy { it.code }
    fun of(code: String): Measure? = BY_CODE[code]

    val PERIODS: Set<String> = setOf("month")
    val KEY_RE = Regex("^[a-z][a-z0-9_]{1,39}$")

    /** Every portal and phone role: the values of `roles`. */
    /** Roles whose phone screens show the volume and memo totals; those two measures must stay active for all of them. */
    val PHONE_REQUIRED_ROLES: Set<String> = setOf("SR", "AMO", "TSO")

    val ROLES: Set<String> = Role.entries.map { it.wire }.toSet()

    /**
     * Roles that must always see the memo total and the brand rows: the phone roles and every role the KPI dashboard serves (all but SUPPORT, which reads sync health only). The dashboard
     * contract has no "hidden" memo, so hiding either measure from one of them would show a real-looking zero or an empty brand list.
     */
    val SHOWN_REQUIRED_ROLES: Set<String> = ROLES - Role.SUPPORT.wire

    fun toJson(): JsonObject = buildJsonObject {
        put("measures", buildJsonArray {
            CATALOGUE.forEach { m ->
                add(buildJsonObject {
                    put("code", m.code); put("unit", m.unit); put("singleton", m.singleton)
                    put("filters", buildJsonArray { m.filters.sorted().forEach { add(JsonPrimitive(it)) } })
                    put("label_en", m.labelEn); put("label_bn", m.labelBn)
                    put(
                        "categories",
                        when {
                            m.code == CATEGORY_VOLUME -> buildJsonArray { CATEGORY_ROW_CATEGORIES.sorted().forEach { add(JsonPrimitive(it)) } }
                            F_CATEGORIES in m.filters -> buildJsonArray { SKU_CATEGORIES.sorted().forEach { add(JsonPrimitive(it)) } }
                            else -> JsonArray(emptyList())
                        },
                    )
                })
            }
        })
        put("periods", buildJsonArray { PERIODS.forEach { add(JsonPrimitive(it)) } })
        put("roles", buildJsonArray { Role.entries.forEach { add(JsonPrimitive(it.wire)) } })
    }
}

/** The whitelisted filters of a definition; null = no filter on that dimension. Lists are never empty (an empty list is a validation error, not "match nothing"). */
class KpiFilters(val brandIds: Set<Long>?, val categoryCodes: Set<String>?, val skuIds: Set<Long>?) {
    fun toJson(): JsonObject = buildJsonObject {
        brandIds?.let { put(KpiMeasures.F_BRANDS, buildJsonArray { it.sorted().forEach { v -> add(JsonPrimitive(v)) } }) }
        categoryCodes?.let { put(KpiMeasures.F_CATEGORIES, buildJsonArray { it.sorted().forEach { v -> add(JsonPrimitive(v)) } }) }
        skuIds?.let { put(KpiMeasures.F_SKUS, buildJsonArray { it.sorted().forEach { v -> add(JsonPrimitive(v)) } }) }
    }

    companion object {
        val NONE = KpiFilters(null, null, null)
        const val MAX_BRANDS = 200
        const val MAX_SKUS = 2000
        private val ID_RE = Regex("^[1-9][0-9]{0,17}$")

        /** Parses a stored object (trusted: written by the validated API). */
        fun parseStored(o: JsonObject): KpiFilters {
            val (f, errors) = parse(o)
            return f ?: error("stored filters invalid: $errors")
        }

        /** Parses an untrusted object: the filters, or the list of `(member, code)` errors. */
        fun parse(o: JsonObject): Pair<KpiFilters?, List<Pair<String, String>>> {
            val errors = ArrayList<Pair<String, String>>()
            for (k in o.keys) if (k !in setOf(KpiMeasures.F_BRANDS, KpiMeasures.F_CATEGORIES, KpiMeasures.F_SKUS)) errors += k to "unknown_member"
            fun longs(key: String, max: Int): Set<Long>? {
                val e = o[key] ?: return null
                val arr = e as? JsonArray
                if (arr == null) { errors += key to "invalid_type"; return null }
                if (arr.isEmpty() || arr.size > max) { errors += key to "length"; return null }
                val out = LinkedHashSet<Long>()
                for (x in arr) {
                    val p = x as? JsonPrimitive
                    val v = p?.takeIf { !it.isString && it !is JsonNull }?.content?.takeIf { ID_RE.matches(it) }?.toLongOrNull()
                    if (v == null) { errors += key to "invalid_value"; return null }
                    if (!out.add(v)) { errors += key to "duplicate"; return null }
                }
                return out
            }
            fun cats(): Set<String>? {
                val e = o[KpiMeasures.F_CATEGORIES] ?: return null
                val arr = e as? JsonArray
                if (arr == null) { errors += KpiMeasures.F_CATEGORIES to "invalid_type"; return null }
                if (arr.isEmpty() || arr.size > KpiMeasures.SKU_CATEGORIES.size) { errors += KpiMeasures.F_CATEGORIES to "length"; return null }
                val out = LinkedHashSet<String>()
                for (x in arr) {
                    val s = (x as? JsonPrimitive)?.takeIf { it.isString }?.content
                    if (s == null || s !in KpiMeasures.SKU_CATEGORIES) { errors += KpiMeasures.F_CATEGORIES to "invalid_value"; return null }
                    if (!out.add(s)) { errors += KpiMeasures.F_CATEGORIES to "duplicate"; return null }
                }
                return out
            }
            val c = cats(); val b = longs(KpiMeasures.F_BRANDS, MAX_BRANDS); val s = longs(KpiMeasures.F_SKUS, MAX_SKUS)
            return if (errors.isEmpty()) KpiFilters(b, c, s) to emptyList() else null to errors
        }
    }
}

/** One definition as a reader sees it: the version in force on a date. */
class KpiDef(
    val key: String, val version: Int, val effectiveFrom: LocalDate, val labelEn: String, val labelBn: String, val measure: String, val unit: String,
    val filters: KpiFilters, val period: String, val roles: Set<String>, val displayOrder: Int, val active: Boolean,
) {
    fun visibleTo(role: Role): Boolean = active && role.wire in roles

    fun toJson(): JsonObject = buildJsonObject {
        put("key", key); put("version", version); put("effective_from", effectiveFrom.toString())
        put("label_en", labelEn); put("label_bn", labelBn); put("measure", measure); put("unit", unit)
        put("filters", filters.toJson()); put("period", period)
        put("roles", buildJsonArray { roles.sorted().forEach { add(JsonPrimitive(it)) } })
        put("display_order", displayOrder); put("active", active)
    }
}

/** The definitions in force on one date, with the lookups the figure code needs. */
class KpiView(val defs: List<KpiDef>, private val audience: Role) {
    private fun visible(measure: String) = defs.filter { it.measure == measure && it.visibleTo(audience) }.sortedWith(compareBy({ it.displayOrder }, { it.key }))

    /** The single visible definition of a singleton measure; null = not shown to this audience. If more than one is visible (the API refuses that) the first by order and key wins. */
    fun single(measure: String): KpiDef? = visible(measure).firstOrNull()

    /** The visible category rows in display order, one per category (the first by order and key wins on a duplicate category). */
    fun categoryRows(): List<Pair<String, KpiDef>> {
        val out = ArrayList<Pair<String, KpiDef>>(); val seen = HashSet<String>()
        for (d in visible(KpiMeasures.CATEGORY_VOLUME)) {
            val c = d.filters.categoryCodes?.singleOrNull() ?: continue
            if (c in KpiMeasures.CATEGORY_ROW_CATEGORIES && seen.add(c)) out += c to d
        }
        return out
    }

    /** The visible definitions for the screens (the dashboard's `defs`): in display order. */
    fun visibleDefs(): List<KpiDef> = defs.filter { it.visibleTo(audience) }.sortedWith(compareBy({ it.displayOrder }, { it.key }))
}

object KpiRegistry {
    /**
     * The versions in force on [on]: for every key the version with the greatest `effective_from` not after the date, the latest written among versions of one month (inactive ones included: a retired KPI
     * has an inactive version in force). A key with no version yet in force is absent.
     */
    fun effective(h: Handle, on: LocalDate): List<KpiDef> = h.createQuery(
        """
        SELECT DISTINCT ON (d.id) d.def_key, v.version, v.effective_from, v.label_en, v.label_bn, v.measure_code, v.unit, v.filters::text, v.period, v.roles, v.display_order, v.active
          FROM app.kpi_def d JOIN app.kpi_def_version v ON v.kpi_def_id = d.id
         WHERE v.effective_from <= :on ORDER BY d.id, v.effective_from DESC, v.version DESC
        """,
    ).bind("on", on).map { rs, _ ->
        KpiDef(
            rs.getString(1), rs.getInt(2), rs.getObject(3, LocalDate::class.java), rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7),
            KpiFilters.parseStored(Json.parseToJsonElement(rs.getString(8)) as JsonObject), rs.getString(9),
            (rs.getArray(10).array as Array<*>).map { it as String }.toSet(), rs.getInt(11), rs.getBoolean(12),
        )
    }.list()

    fun view(h: Handle, on: LocalDate, audience: Role): KpiView = KpiView(effective(h, on), audience)

    /** The `defs` member of a response: the definitions shown to the audience, in display order. */
    fun defsJson(view: KpiView): JsonElement = buildJsonArray { view.visibleDefs().forEach { add(it.toJson()) } }
}
