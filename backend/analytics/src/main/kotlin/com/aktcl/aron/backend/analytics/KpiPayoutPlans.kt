package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronPrincipal
import com.aktcl.aron.backend.platform.AuditLog
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.wire
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.rules.KpiPayout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.jdbi.v3.core.Handle
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale

/** One earning component of a month's KPI plan (`app.kpi_plan_component`). */
internal class KpiPlanComponent(
    val key: String, val section: String, val labelEn: String, val labelBn: String?, val measure: String, val brandId: Long?, val category: String?,
    val targetSource: String, val thresholdBp: Int?, val capBp: Int?, val display: String, val order: Int, val active: Boolean,
) {
    fun json(): JsonObject = buildJsonObject {
        put("key", key); put("section", section); put("label_en", labelEn); put("label_bn", labelBn?.let { JsonPrimitive(it) } ?: JsonNull); put("measure", measure)
        put("brand_id", brandId?.let { JsonPrimitive(it) } ?: JsonNull); put("category_code", category?.let { JsonPrimitive(it) } ?: JsonNull)
        put("target_source", targetSource); put("threshold_bp", thresholdBp?.let { JsonPrimitive(it) } ?: JsonNull); put("cap_bp", capBp?.let { JsonPrimitive(it) } ?: JsonNull)
        put("display", display); put("display_order", order); put("active", active)
    }
}

/** The KPI amount (and the typed target) of a component at one scope (`app.kpi_plan_amount`). */
internal class KpiPlanAmount(val componentKey: String, val scopeType: String, val scopeId: Long, val amountMtk: Long?, val target: Long?) {
    fun json(): JsonObject = buildJsonObject {
        put("component_key", componentKey); put("scope_type", scopeType); put("scope_id", scopeId)
        put("amount_mtk", amountMtk?.let { JsonPrimitive(it) } ?: JsonNull); put("target_value", target?.let { JsonPrimitive(it) } ?: JsonNull)
    }
}

/** The KPI plan of one month: rule settings, components and amounts (`app.kpi_plan`). */
internal class KpiPlan(
    val month: LocalDate, val name: String, val status: String, val basis: String, val includeToday: Boolean, val thresholdBp: Int, val capBp: Int,
    val brandVisible: Boolean, val copiedFrom: LocalDate?, val multiplierBp: Int?, val reason: String, val version: Int, val updatedAt: Instant?,
    val components: List<KpiPlanComponent>, val amounts: List<KpiPlanAmount>,
    /** The engine rules as stored (`app.kpi_plan_engine`, contract KpiEngineRules); null for a plan that is calculated on read. */
    val rules: JsonObject? = null,
) {
    /** The rules in the engine's own form. */
    val engine: KpiEngine.Rules? by lazy { rules?.let(KpiPlans::engineRules) }

    /** The head members shared by the list row and the detail. */
    fun head(): Map<String, JsonElement> = buildJsonObject {
        put("month", YearMonth.from(month).toString()); put("name", name); put("status", status); put("projection_basis", basis); put("include_today", includeToday)
        put("threshold_bp", thresholdBp); put("cap_bp", capBp); put("brand_visible", brandVisible)
        put("copied_from", copiedFrom?.let { JsonPrimitive(YearMonth.from(it).toString()) } ?: JsonNull); put("multiplier_bp", multiplierBp?.let { JsonPrimitive(it) } ?: JsonNull)
        put("change_reason", reason); put("version", version); put("updated_at", updatedAt?.let { JsonPrimitive(it.wire()) } ?: JsonNull)
    }

    fun json(): JsonObject = JsonObject(head() + mapOf(
        "components" to buildJsonArray { ordered().forEach { add(it.json()) } },
        "amounts" to buildJsonArray { amounts.forEach { add(it.json()) } },
        "rules" to (rules ?: JsonNull),
    ))

    /** What the audit log keeps: the head, the components and the number of amount rows (the rows themselves can be thousands). */
    fun auditJson(): JsonObject = JsonObject(head() + mapOf("components" to buildJsonArray { ordered().forEach { add(it.json()) } }, "amount_rows" to JsonPrimitive(amounts.size), "rules" to (rules ?: JsonNull)))

    /** Components in print order: section (sales, memo, BLM, CPR), then the display order, then the key. */
    fun ordered(): List<KpiPlanComponent> = components.sortedWith(compareBy({ KpiPlans.SECTIONS.indexOf(it.section) }, { it.order }, { it.key }))

    /** Sum of the company-default amounts of the active components: the month's standard total per SR. */
    fun defaultTotalMtk(): Long {
        val active = components.filter { it.active }.map { it.key }.toSet()
        return amounts.filter { it.scopeType == "default" && it.componentKey in active }.sumOf { it.amountMtk ?: 0L }
    }
}

/**
 * The store and the validation of the SR KPI payout plan (lane kpi-payout, V0400, contract 1.65.0; owner rulings 2026-12-04 sections 4 and 4a).
 * Everything the rule needs is set PER KPI MONTH by the KPI Portal Owner (an ADMIN holding module `kpi`): nothing is a constant. A plan is saved as
 * a whole (`If-Match` = the version read, `"0"` creates the month); a month is copied from another with a multiplier in basis points (20000 doubles
 * every amount: the owner doubled the SR total from November 2026). Every write is in the hash-chained audit log.
 */
internal object KpiPlans {
    val SECTIONS = listOf("cig_sales", "cig_memo", "blm", "cpr")
    val SECTION_LABEL = mapOf("cig_sales" to "Cigarette Sales", "cig_memo" to "Cigarette Memo", "blm" to "BLM", "cpr" to "CPR")
    /** The measure of each section and the target sources it may read (the first is the default). */
    val SECTION_MEASURE = mapOf("cig_sales" to "sales_volume_brand", "cig_memo" to "memo_count_brand", "blm" to "sales_volume_category", "cpr" to "cpr")
    val SOURCES = mapOf(
        "sales_volume_brand" to listOf("route_targets", "plan_upload"), "memo_count_brand" to listOf("route_kpi_upload", "plan_upload"),
        "sales_volume_category" to listOf("route_targets", "plan_upload"), "cpr" to listOf("route_kpi_upload", "plan_upload"),
    )
    private val CATEGORIES = setOf("cigarette", "bidi", "lighter", "match")
    private val SCOPES = listOf("default", "wing", "division", "territory", "zone", "sr")
    private val KEY_RE = Regex("^[a-z][a-z0-9_]{1,39}$")
    private val MONTH_RE = Regex("^[0-9]{4}-(0[1-9]|1[0-2])$")
    private val PLAN_MEMBERS = setOf("name", "status", "projection_basis", "include_today", "threshold_bp", "cap_bp", "brand_visible", "change_reason", "components", "amounts", "rules")
    private val COMPONENT_MEMBERS = setOf("key", "section", "label_en", "label_bn", "measure", "brand_id", "category_code", "target_source", "threshold_bp", "cap_bp", "display", "display_order", "active")
    private val AMOUNT_MEMBERS = setOf("component_key", "scope_type", "scope_id", "amount_mtk", "target_value")
    private val COPY_MEMBERS = setOf("from_month", "multiplier_bp", "name", "change_reason")
    const val MAX_COMPONENTS = 60
    const val MAX_AMOUNT_ROWS = 20_000

    fun bad(pointer: String, code: String = "invalid_value"): Nothing = throw ApiProblem(ProblemCode.ERR_VALIDATION, "invalid $pointer", errors = listOf(FieldError(pointer, code)))

    /** `YYYY-MM` to the first day of the month. */
    fun month(raw: String?, pointer: String): LocalDate = raw?.takeIf { MONTH_RE.matches(it) }?.let { YearMonth.parse(it).atDay(1) } ?: bad(pointer, if (raw == null) "required" else "invalid_value")

    /** The default name of a month's plan, as the current portal lists it: `SR KPI November 2026`. */
    fun defaultName(month: LocalDate): String = "SR KPI ${month.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)} ${month.year}"

    fun load(h: Handle, month: LocalDate): KpiPlan? {
        val components = h.createQuery(
            "SELECT component_key, section, label_en, label_bn, measure, brand_id, category_code, target_source, threshold_bp, cap_bp, display, display_order, active FROM app.kpi_plan_component WHERE month = :m",
        ).bind("m", month).map { rs, _ ->
            KpiPlanComponent(
                rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getLong(6).takeIf { !rs.wasNull() }, rs.getString(7), rs.getString(8),
                rs.getInt(9).takeIf { !rs.wasNull() }, rs.getInt(10).takeIf { !rs.wasNull() }, rs.getString(11), rs.getInt(12), rs.getBoolean(13),
            )
        }.list()
        val amounts = h.createQuery("SELECT component_key, scope_type, scope_id, amount_mtk, target_value FROM app.kpi_plan_amount WHERE month = :m ORDER BY component_key, scope_type, scope_id")
            .bind("m", month).map { rs, _ -> KpiPlanAmount(rs.getString(1), rs.getString(2), rs.getLong(3), rs.getLong(4).takeIf { !rs.wasNull() }, rs.getLong(5).takeIf { !rs.wasNull() }) }.list()
        val rules = h.createQuery("SELECT rules::text FROM app.kpi_plan_engine WHERE month = :m").bind("m", month).mapTo(String::class.java).findOne().orElse(null)?.let { Json.parseToJsonElement(it).jsonObject }
        return h.createQuery(
            "SELECT name, status, projection_basis, include_today, threshold_bp, cap_bp, brand_visible, copied_from, multiplier_bp, change_reason, version, updated_at FROM app.kpi_plan WHERE month = :m",
        ).bind("m", month).map { rs, _ ->
            KpiPlan(
                month, rs.getString(1), rs.getString(2), rs.getString(3), rs.getBoolean(4), rs.getInt(5), rs.getInt(6), rs.getBoolean(7), rs.getObject(8, LocalDate::class.java),
                rs.getInt(9).takeIf { !rs.wasNull() }, rs.getString(10), rs.getInt(11), rs.getTimestamp(12)?.toInstant(), components, amounts, rules,
            )
        }.findOne().orElse(null)
    }

    /**
     * The engine plan of a KPI month: its own published plan, else the latest published engine plan before it, renamed to the month (a plan applies until the next one). Null when
     * the month has a published plan that is calculated on read, or no engine plan reaches it.
     */
    fun effective(h: Handle, month: LocalDate): KpiPlan? {
        val own = load(h, month)?.takeIf { it.status == "published" }
        if (own != null) return own.takeIf { it.rules != null }
        val from = h.createQuery("SELECT max(p.month) FROM app.kpi_plan p JOIN app.kpi_plan_engine e ON e.month = p.month WHERE p.status = 'published' AND p.month < :m").bind("m", month)
            .map { rs, _ -> rs.getObject(1, LocalDate::class.java) }.list().singleOrNull() ?: return null
        val p = load(h, from) ?: return null
        return KpiPlan(from, defaultName(month), p.status, p.basis, p.includeToday, p.thresholdBp, p.capBp, p.brandVisible, p.copiedFrom, p.multiplierBp, p.reason, p.version, p.updatedAt, p.components, p.amounts, p.rules)
    }

    /** A plan read back from the copy a preparation keeps. */
    fun ofSnapshot(month: LocalDate, snapshot: JsonObject): KpiPlan = parse(month, JsonObject(snapshot.filterKeys { it in PLAN_MEMBERS }))

    /** One row per plan month, newest first (the plan list and the KPI Month List of the report). */
    fun list(h: Handle, publishedOnly: Boolean): List<KpiPlan> =
        h.createQuery("SELECT month FROM app.kpi_plan" + (if (publishedOnly) " WHERE status = 'published'" else "") + " ORDER BY month DESC")
            .mapTo(LocalDate::class.java).list().mapNotNull { load(h, it) }

    private fun prim(o: JsonObject, k: String): JsonPrimitive? = (o[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }

    private fun text(o: JsonObject, k: String, min: Int, max: Int, pointer: String): String {
        val p = prim(o, k) ?: bad(pointer, "required")
        if (!p.isString) bad(pointer, "invalid_type")
        val v = p.content.trim()
        if (v.length !in min..max) bad(pointer, "length")
        if (v.any { it.isISOControl() }) bad(pointer, "invalid_character")
        return v
    }

    private fun optText(o: JsonObject, k: String, max: Int, pointer: String): String? = if (prim(o, k) == null) null else text(o, k, 1, max, pointer)

    private fun oneOf(o: JsonObject, k: String, allowed: Collection<String>, pointer: String): String {
        val p = prim(o, k) ?: bad(pointer, "required")
        return p.content.takeIf { p.isString && it in allowed } ?: bad(pointer)
    }

    private fun bool(o: JsonObject, k: String, pointer: String): Boolean {
        val p = prim(o, k) ?: bad(pointer, "required")
        return p.takeIf { !it.isString }?.booleanOrNull ?: bad(pointer, "invalid_type")
    }

    private fun optLong(o: JsonObject, k: String, range: LongRange, pointer: String): Long? {
        val p = prim(o, k) ?: return null
        val v = p.takeIf { !it.isString }?.longOrNull ?: bad(pointer, "invalid_type")
        return v.takeIf { it in range } ?: bad(pointer, "out_of_range")
    }

    private fun long(o: JsonObject, k: String, range: LongRange, pointer: String): Long = optLong(o, k, range, pointer) ?: bad(pointer, "required")

    /** Shape and whitelist checks of a plan body (no database). The version, the copy fields and the update time are not the caller's to set. */
    fun parse(month: LocalDate, body: JsonObject): KpiPlan {
        body.keys.firstOrNull { it !in PLAN_MEMBERS }?.let { bad("body.$it", "unknown_member") }
        val threshold = long(body, "threshold_bp", 0L..20_000L, "body.threshold_bp").toInt()
        val cap = long(body, "cap_bp", 10_000L..100_000L, "body.cap_bp").toInt()
        if (threshold > cap) bad("body.threshold_bp", "above_cap")
        val rawComponents = body["components"] as? JsonArray ?: bad("body.components", "required")
        if (rawComponents.size > MAX_COMPONENTS) bad("body.components", "too_many")
        val components = rawComponents.mapIndexed { i, e ->
            val at = "body.components[$i]"
            val o = e as? JsonObject ?: bad(at, "invalid_type")
            o.keys.firstOrNull { it !in COMPONENT_MEMBERS }?.let { bad("$at.$it", "unknown_member") }
            val key = text(o, "key", 2, 40, "$at.key").takeIf { KEY_RE.matches(it) } ?: bad("$at.key")
            val section = oneOf(o, "section", SECTIONS, "$at.section")
            val measure = oneOf(o, "measure", SOURCES.keys, "$at.measure")
            if (SECTION_MEASURE[section] != measure) bad("$at.measure", "wrong_section")
            val brand = optLong(o, "brand_id", 1L..Long.MAX_VALUE, "$at.brand_id")
            val category = if (prim(o, "category_code") == null) null else oneOf(o, "category_code", CATEGORIES, "$at.category_code")
            val brandMeasure = measure == "sales_volume_brand" || measure == "memo_count_brand"
            if (brandMeasure != (brand != null)) bad("$at.brand_id", if (brandMeasure) "required" else "not_allowed")
            if ((measure == "sales_volume_category") != (category != null)) bad("$at.category_code", if (category == null) "required" else "not_allowed")
            val cThreshold = optLong(o, "threshold_bp", 0L..20_000L, "$at.threshold_bp")?.toInt()
            val cCap = optLong(o, "cap_bp", 10_000L..100_000L, "$at.cap_bp")?.toInt()
            if ((cThreshold ?: threshold) > (cCap ?: cap)) bad("$at.threshold_bp", "above_cap")
            KpiPlanComponent(
                key, section, text(o, "label_en", 1, 80, "$at.label_en"), optText(o, "label_bn", 160, "$at.label_bn"), measure, brand, category,
                oneOf(o, "target_source", SOURCES.getValue(measure), "$at.target_source"), cThreshold, cCap,
                oneOf(o, "display", KpiPayout.Display.entries.map { it.wire }, "$at.display"), long(o, "display_order", 0L..9_999L, "$at.display_order").toInt(), bool(o, "active", "$at.active"),
            )
        }
        components.groupBy { it.key }.values.firstOrNull { it.size > 1 }?.let { bad("body.components", "duplicate_key") }
        components.groupBy { Triple(it.measure, it.brandId, it.category) }.values.firstOrNull { it.size > 1 }?.let { bad("body.components", "duplicate_measure") }
        val keys = components.map { it.key }.toSet()
        val rawAmounts = body["amounts"] as? JsonArray ?: bad("body.amounts", "required")
        if (rawAmounts.size > MAX_AMOUNT_ROWS) bad("body.amounts", "too_many")
        val amounts = rawAmounts.mapIndexed { i, e ->
            val at = "body.amounts[$i]"
            val o = e as? JsonObject ?: bad(at, "invalid_type")
            o.keys.firstOrNull { it !in AMOUNT_MEMBERS }?.let { bad("$at.$it", "unknown_member") }
            val key = text(o, "component_key", 2, 40, "$at.component_key").takeIf { it in keys } ?: bad("$at.component_key", "unknown_component")
            val scope = oneOf(o, "scope_type", SCOPES, "$at.scope_type")
            val id = long(o, "scope_id", 0L..Long.MAX_VALUE, "$at.scope_id")
            if ((scope == "default") != (id == 0L)) bad("$at.scope_id")
            val amount = optLong(o, "amount_mtk", 0L..KpiPayout.MAX_AMOUNT_MTK, "$at.amount_mtk")
            if (amount != null && amount % 10L != 0L) bad("$at.amount_mtk", "more_than_two_decimals")
            val target = optLong(o, "target_value", 0L..KpiPayout.MAX_QUANTITY, "$at.target_value")
            if (amount == null && target == null) bad(at, "empty_row")
            KpiPlanAmount(key, scope, id, amount, target)
        }
        amounts.groupBy { Triple(it.componentKey, it.scopeType, it.scopeId) }.values.firstOrNull { it.size > 1 }?.let { bad("body.amounts", "duplicate_row") }
        val status = oneOf(body, "status", listOf("draft", "published"), "body.status")
        if (status == "published" && components.none { it.active }) bad("body.components", "nothing_to_pay")
        val rules = (body["rules"] as? JsonElement)?.takeIf { it !is JsonNull }?.let { rulesOf(it as? JsonObject ?: bad("body.rules", "invalid_type"), components) }
        if (rules != null) {
            // The engine decides per territory and counts up to yesterday: an amount below the territory, a typed target or a day of today would be ignored, so it is refused.
            amounts.indexOfFirst { it.scopeType == "zone" || it.scopeType == "sr" }.takeIf { it >= 0 }?.let { bad("body.amounts[$it].scope_type", "not_allowed") }
            amounts.indexOfFirst { it.target != null }.takeIf { it >= 0 }?.let { bad("body.amounts[$it].target_value", "not_allowed") }
            if (bool(body, "include_today", "body.include_today")) bad("body.include_today", "not_allowed")
        }
        return KpiPlan(
            month, text(body, "name", 1, 80, "body.name"), status, oneOf(body, "projection_basis", listOf("calendar_days", "working_days"), "body.projection_basis"),
            bool(body, "include_today", "body.include_today"), threshold, cap, bool(body, "brand_visible", "body.brand_visible"), null, null,
            text(body, "change_reason", 10, 500, "body.change_reason"), 0, null, components, amounts, rules,
        )
    }

    private val RULE_MEMBERS = setOf("working_days", "leading_pair", "leading_halve_below", "kept_pair", "min_sales", "memo_pair", "cpr")

    /** The checked engine rules: every pair and every least-sales entry names a line of its own section. */
    private fun rulesOf(o: JsonObject, components: List<KpiPlanComponent>): JsonObject {
        o.keys.firstOrNull { it !in RULE_MEMBERS }?.let { bad("body.rules.$it", "unknown_member") }
        fun keys(section: String) = components.filter { it.section == section }.map { it.key }.toSet()
        fun pair(name: String, section: String): JsonElement {
            val at = "body.rules.$name"
            val a = when (val e = o[name]) { null, is JsonNull -> return JsonNull; is JsonArray -> e; else -> bad(at, "invalid_type") }
            val named = a.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: bad(at, "invalid_type") }
            if (named.size != 2 || named[0] == named[1]) bad(at)
            if (named.any { it !in keys(section) }) bad(at, "unknown_component")
            return a
        }
        val sales = keys("cig_sales")
        val least = (o["min_sales"] as? JsonArray ?: bad("body.rules.min_sales", "required")).mapIndexed { i, e ->
            val at = "body.rules.min_sales[$i]"
            val m = e as? JsonObject ?: bad(at, "invalid_type")
            m.keys.firstOrNull { it != "component_key" && it != "min_sales" }?.let { bad("$at.$it", "unknown_member") }
            val key = text(m, "component_key", 2, 40, "$at.component_key").takeIf { it in sales } ?: bad("$at.component_key", "unknown_component")
            key to long(m, "min_sales", 0L..KpiPayout.MAX_QUANTITY, "$at.min_sales")
        }
        if (least.map { it.first }.toSet().size != least.size) bad("body.rules.min_sales", "duplicate_key")
        val c = o["cpr"] as? JsonObject ?: bad("body.rules.cpr", "required")
        c.keys.firstOrNull { it !in setOf("floor_bp", "raise_bp", "keep_above_bp", "cap_bp") }?.let { bad("body.rules.cpr.$it", "unknown_member") }
        fun band(k: String) = long(c, k, 0L..10_000L, "body.rules.cpr.$k")
        if (band("floor_bp") > band("cap_bp")) bad("body.rules.cpr.floor_bp", "above_cap")
        if (band("cap_bp") == 0L) bad("body.rules.cpr.cap_bp")
        return buildJsonObject {
            put("working_days", optLong(o, "working_days", 1L..31L, "body.rules.working_days")?.let { JsonPrimitive(it) } ?: JsonNull)
            put("leading_pair", pair("leading_pair", "cig_sales")); put("leading_halve_below", long(o, "leading_halve_below", 0L..KpiPayout.MAX_QUANTITY, "body.rules.leading_halve_below"))
            put("kept_pair", pair("kept_pair", "cig_sales"))
            put("min_sales", buildJsonArray { least.forEach { (k, v) -> add(buildJsonObject { put("component_key", k); put("min_sales", v) }) } })
            put("memo_pair", pair("memo_pair", "cig_memo"))
            put("cpr", buildJsonObject { listOf("floor_bp", "raise_bp", "keep_above_bp", "cap_bp").forEach { put(it, band(it)) } })
        }
    }

    /** Stored rules (already checked by [rulesOf]) in the engine's form. */
    fun engineRules(o: JsonObject): KpiEngine.Rules {
        fun pair(k: String) = (o[k] as? JsonArray)?.map { (it as JsonPrimitive).content }?.let { KpiEngine.Pair2(it[0], it[1]) }
        fun int(from: JsonObject, k: String) = (from.getValue(k) as JsonPrimitive).content.toInt()
        val c = o.getValue("cpr").jsonObject
        return KpiEngine.Rules(
            prim(o, "working_days")?.content?.toInt(), pair("leading_pair"), (o.getValue("leading_halve_below") as JsonPrimitive).content.toLong(), pair("kept_pair"),
            (o.getValue("min_sales") as JsonArray).associate { (it.jsonObject.getValue("component_key") as JsonPrimitive).content to (it.jsonObject.getValue("min_sales") as JsonPrimitive).content.toLong() },
            pair("memo_pair"), KpiEngine.CprBands(int(c, "floor_bp"), int(c, "raise_bp"), int(c, "keep_above_bp"), int(c, "cap_bp")),
        )
    }

    /** The checks that need the database: every brand is a brand node and every scope id names a row of its level. */
    private fun checkAgainstData(h: Handle, plan: KpiPlan) {
        val brands = plan.components.mapNotNull { it.brandId }.distinct()
        if (brands.isNotEmpty()) {
            val known = h.createQuery("SELECT id FROM app.product_node WHERE id = ANY(:ids) AND level = 'brand'").bindArray("ids", Long::class.javaObjectType, brands).mapTo(Long::class.javaObjectType).set()
            plan.components.indexOfFirst { it.brandId != null && it.brandId !in known }.takeIf { it >= 0 }?.let { bad("body.components[$it].brand_id", "unknown_brand") }
        }
        for ((scope, sql) in listOf(
            "wing" to "SELECT id FROM app.wing WHERE id = ANY(:ids)", "division" to "SELECT id FROM app.division WHERE id = ANY(:ids)",
            "territory" to "SELECT id FROM app.territory WHERE id = ANY(:ids)", "zone" to "SELECT id FROM app.zone WHERE id = ANY(:ids)",
            "sr" to "SELECT id FROM app.app_user WHERE id = ANY(:ids) AND role = 'SR'",
        )) {
            val ids = plan.amounts.filter { it.scopeType == scope }.map { it.scopeId }.distinct()
            if (ids.isEmpty()) continue
            val known = h.createQuery(sql).bindArray("ids", Long::class.javaObjectType, ids).mapTo(Long::class.javaObjectType).set()
            plan.amounts.indexOfFirst { it.scopeType == scope && it.scopeId !in known }.takeIf { it >= 0 }?.let { bad("body.amounts[$it].scope_id", "unknown_scope") }
        }
    }

    private fun lock(h: Handle, month: LocalDate) {
        h.createQuery("SELECT pg_advisory_xact_lock(hashtextextended(:k, 0))").bind("k", "kpi-plan:$month").mapTo(String::class.java).findOne()
    }

    private fun store(h: Handle, actor: AronPrincipal, plan: KpiPlan, exists: Boolean) {
        if (exists) {
            h.createUpdate("DELETE FROM app.kpi_plan_amount WHERE month = :m").bind("m", plan.month).execute()
            h.createUpdate("DELETE FROM app.kpi_plan_component WHERE month = :m").bind("m", plan.month).execute()
            h.createUpdate(
                "UPDATE app.kpi_plan SET name = :n, status = :s, projection_basis = :b, include_today = :t, threshold_bp = :h, cap_bp = :c, brand_visible = :bv, change_reason = :why, updated_by = :by WHERE month = :m",
            ).bind("n", plan.name).bind("s", plan.status).bind("b", plan.basis).bind("t", plan.includeToday).bind("h", plan.thresholdBp).bind("c", plan.capBp).bind("bv", plan.brandVisible)
                .bind("why", plan.reason).bind("by", actor.userId).bind("m", plan.month).execute()
        } else {
            h.createUpdate(
                "INSERT INTO app.kpi_plan (month, name, status, projection_basis, include_today, threshold_bp, cap_bp, brand_visible, copied_from, multiplier_bp, change_reason, created_by, updated_by) " +
                    "VALUES (:m, :n, :s, :b, :t, :h, :c, :bv, :cf, :mb, :why, :by, :by)",
            ).bind("m", plan.month).bind("n", plan.name).bind("s", plan.status).bind("b", plan.basis).bind("t", plan.includeToday).bind("h", plan.thresholdBp).bind("c", plan.capBp)
                .bind("bv", plan.brandVisible).bind("cf", plan.copiedFrom).bind("mb", plan.multiplierBp).bind("why", plan.reason).bind("by", actor.userId).execute()
        }
        val components = h.prepareBatch(
            "INSERT INTO app.kpi_plan_component (month, component_key, section, label_en, label_bn, measure, brand_id, category_code, target_source, threshold_bp, cap_bp, display, display_order, active) " +
                "VALUES (:m, :k, :s, :en, :bn, :me, :b, :c, :ts, :h, :cap, :d, :o, :a)",
        )
        plan.components.forEach {
            components.bind("m", plan.month).bind("k", it.key).bind("s", it.section).bind("en", it.labelEn).bind("bn", it.labelBn).bind("me", it.measure).bind("b", it.brandId).bind("c", it.category)
                .bind("ts", it.targetSource).bind("h", it.thresholdBp).bind("cap", it.capBp).bind("d", it.display).bind("o", it.order).bind("a", it.active).add()
        }
        if (plan.components.isNotEmpty()) components.execute()
        val amounts = h.prepareBatch("INSERT INTO app.kpi_plan_amount (month, component_key, scope_type, scope_id, amount_mtk, target_value) VALUES (:m, :k, :st, :si, :a, :t)")
        plan.amounts.forEach { amounts.bind("m", plan.month).bind("k", it.componentKey).bind("st", it.scopeType).bind("si", it.scopeId).bind("a", it.amountMtk).bind("t", it.target).add() }
        if (plan.amounts.isNotEmpty()) amounts.execute()
        if (exists) h.createUpdate("DELETE FROM app.kpi_plan_engine WHERE month = :m").bind("m", plan.month).execute()
        plan.rules?.let { h.createUpdate("INSERT INTO app.kpi_plan_engine (month, rules) VALUES (:m, CAST(:r AS jsonb))").bind("m", plan.month).bind("r", it.toString()).execute() }
    }

    /** Saves the month's plan as a whole. [ifMatch] is the version the caller read (0 creates the month); a stale one is 412. */
    fun put(db: Database, actor: AronPrincipal, month: LocalDate, ifMatch: Int, body: JsonObject, requestId: String?): JsonObject {
        parse(month, body) // the shape is judged before any lock
        return db.jdbi.inTransaction<JsonObject, Exception> { h ->
            lock(h, month)
            val before = load(h, month)
            // A body without `rules` keeps the rules the plan has (a caller that does not know them must not drop them); an explicit null removes them.
            val kept = before?.rules?.takeIf { "rules" !in body }
            val plan = parse(month, if (kept == null) body else JsonObject(body + ("rules" to kept)))
            if ((before?.version ?: 0) != ifMatch) throw ApiProblem(ProblemCode.ERR_PRECONDITION_FAILED, "the plan changed since you read it")
            checkAgainstData(h, plan)
            store(h, actor, plan, before != null)
            val saved = load(h, month) ?: throw IllegalStateException("the plan of $month was not stored")
            AuditLog.write(h, actor, "kpi_plan", YearMonth.from(month).toString(), if (before == null) "create" else "update", before?.auditJson(), saved.auditJson(), plan.reason, requestId)
            saved.json()
        }
    }

    /**
     * Creates the month's plan as a DRAFT copy of another month: the same rule, components and scopes, every amount times `multiplier_bp` / 10000
     * (half up to two decimals of a taka), the typed targets as they are. The month must not have a plan yet (409).
     */
    fun copy(db: Database, actor: AronPrincipal, month: LocalDate, body: JsonObject, requestId: String?): JsonObject {
        body.keys.firstOrNull { it !in COPY_MEMBERS }?.let { bad("body.$it", "unknown_member") }
        val from = month((prim(body, "from_month"))?.takeIf { it.isString }?.content, "body.from_month")
        if (from == month) bad("body.from_month", "same_month")
        val multiplier = long(body, "multiplier_bp", 1L..1_000_000L, "body.multiplier_bp").toInt()
        val reason = text(body, "change_reason", 10, 500, "body.change_reason")
        val name = optText(body, "name", 80, "body.name") ?: defaultName(month)
        return db.jdbi.inTransaction<JsonObject, Exception> { h ->
            lock(h, month)
            if (load(h, month) != null) throw ApiProblem(ProblemCode.ERR_CONFLICT, "the month already has a KPI plan")
            val source = load(h, from) ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "no KPI plan for ${YearMonth.from(from)}")
            val amounts = source.amounts.map { a ->
                val scaled = a.amountMtk?.let { KpiPayout.scaleAmount(it, multiplier) }
                if (scaled != null && scaled > KpiPayout.MAX_AMOUNT_MTK) bad("body.multiplier_bp", "amount_too_large")
                KpiPlanAmount(a.componentKey, a.scopeType, a.scopeId, scaled, a.target)
            }
            val plan = KpiPlan(month, name, "draft", source.basis, source.includeToday, source.thresholdBp, source.capBp, source.brandVisible, from, multiplier, reason, 0, null, source.components, amounts, source.rules)
            store(h, actor, plan, false)
            val saved = load(h, month) ?: throw IllegalStateException("the plan of $month was not stored")
            AuditLog.write(h, actor, "kpi_plan", YearMonth.from(month).toString(), "copy", null, saved.auditJson(), reason, requestId)
            saved.json()
        }
    }
}
