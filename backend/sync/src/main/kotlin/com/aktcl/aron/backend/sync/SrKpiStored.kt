package com.aktcl.aron.backend.sync

import com.aktcl.aron.backend.platform.kpi.KpiMeasures
import com.aktcl.aron.backend.platform.kpi.KpiRegistry
import com.aktcl.aron.contract.Role
import com.aktcl.aron.rules.Percent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import org.jdbi.v3.core.Handle
import java.time.LocalDate

/**
 * The KPI money of the SR app, read from what the KPI engine stored (`app.kpi_sr_result`, D-KPI-ENGINE-07); nothing is calculated here. In a month the engine prepared and
 * calculated, the `kpi` object of a route carries its SR's figures: `allocated_mtk` and `achieved_mtk` (the amounts and the earned money of all lines), `achievement_bp`, per brand
 * `kpi_alloc_mtk` and `kpi_today_mtk` (its sales and memo lines together) and the CPR block. They belong to the SR and not to one route, and the phone adds the routes of its bundle up:
 * an SR with several routes in the bundle carries them on the first (lowest id) only, the others have null, so the money is never counted twice. Without a stored result every
 * member stays as [SrKpi] built it.
 * A member the KPI registry hides from the role stays null.
 */
object SrKpiStored {
    private class Line(val key: String, val brand: Long?, val target: Long, val actual: Long, val amount: Long, val earned: Long)

    fun addTo(h: Handle, kpi: Map<Long, JsonObject>, srs: Map<Long, Long>, date: LocalDate): Map<Long, JsonObject> {
        val users = kpi.keys.mapNotNull { srs[it] }.distinct()
        if (users.isEmpty()) return kpi
        val lines = HashMap<Long, MutableList<Line>>()
        h.createQuery(
            """
            SELECT x.user_id, x.component_key, CAST(c.value->>'brand_id' AS bigint), x.target, x.actual, x.amount_mtk, x.earned_mtk
              FROM app.kpi_preparation p JOIN app.kpi_sr_result x ON x.preparation_id = p.id
              JOIN LATERAL jsonb_array_elements(p.plan->'components') c ON c.value->>'key' = x.component_key
             WHERE p.month = :m AND p.is_current AND x.user_id = ANY(:u) AND x.calculated_at IS NOT NULL
            """,
        ).bind("m", date.withDayOfMonth(1)).bindArray("u", Long::class.javaObjectType, users).map { rs, _ ->
            val brand = rs.getLong(3).takeIf { !rs.wasNull() }
            lines.getOrPut(rs.getLong(1)) { ArrayList() } += Line(rs.getString(2), brand, rs.getLong(4), rs.getLong(5), rs.getLong(6), rs.getLong(7))
        }.list()
        if (lines.isEmpty()) return kpi
        val defs = KpiRegistry.view(h, date, Role.SR)
        val money = defs.single(KpiMeasures.MONTH_ALLOCATION) != null
        val cprShown = defs.single(KpiMeasures.CPR_BLOCK) != null
        val carrier = kpi.keys.filter { it in srs }.groupBy { srs.getValue(it) }.mapValues { it.value.min() }
        return kpi.mapValues { (route, obj) ->
            val sr = srs[route] ?: return@mapValues obj
            val own = lines[sr] ?: return@mapValues obj
            if (carrier[sr] != route) return@mapValues withoutMoney(obj)
            val out = LinkedHashMap(obj)
            if (money) {
                val allocated = own.sumOf { it.amount }; val earned = own.sumOf { it.earned }
                out["allocated_mtk"] = JsonPrimitive(allocated); out["achieved_mtk"] = JsonPrimitive(earned)
                out["achievement_bp"] = Percent.bp(earned, allocated)?.let { JsonPrimitive(it) } ?: JsonNull
            }
            val byBrand = own.filter { it.brand != null }.groupBy { it.brand!! }
            (obj["brands"] as? JsonArray)?.let { rows ->
                out["brands"] = JsonArray(rows.map { r ->
                    val b = (r.jsonObject["brand_id"] as? JsonPrimitive)?.longOrNull
                    byBrand[b]?.let { ls -> JsonObject(r.jsonObject + mapOf("kpi_alloc_mtk" to JsonPrimitive(ls.sumOf { it.amount }), "kpi_today_mtk" to JsonPrimitive(ls.sumOf { it.earned }))) } ?: r
                })
            }
            // The achieved figure of the CPR line is the call rate itself, in basis points, as its target is.
            own.firstOrNull { it.key == "cpr" }?.takeIf { cprShown }?.let { c ->
                out["cpr"] = JsonObject(mapOf("target_bp" to JsonPrimitive(c.target), "alloc_mtk" to JsonPrimitive(c.amount), "achieved_bp" to JsonPrimitive(c.actual)))
            }
            JsonObject(out)
        }
    }

    /** Another route of an SR whose money is on its first route: no money and no CPR block, also where the route has an uploaded allocation (a brand row holds 0, it has no null). */
    private fun withoutMoney(obj: JsonObject): JsonObject {
        val out = LinkedHashMap(obj)
        for (k in listOf("allocated_mtk", "achieved_mtk", "achievement_bp", "cpr")) if (k in out) out[k] = JsonNull
        (obj["brands"] as? JsonArray)?.let { rows -> out["brands"] = JsonArray(rows.map { JsonObject(it.jsonObject + mapOf("kpi_alloc_mtk" to JsonPrimitive(0), "kpi_today_mtk" to JsonNull)) }) }
        return JsonObject(out)
    }
}
