package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.backend.platform.ServerConfig
import com.aktcl.aron.backend.platform.approval.ApprovalRules
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.jdbi.v3.core.Handle
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth

/**
 * The prepared target grid of a territory and month (lane portal-parity, D-TARGET-ENGINE-02): reads the history from the daily aggregates, lets [TargetEngine]
 * judge it and stores the answer as one snapshot (`app.territory_target_grid`). The screen, the workbook and the check of an upload read that snapshot.
 */
internal object TargetGrid {
    private const val UPLIFT_KEY = "cfg.target.memo_uplift_pct"
    private const val CAP_KEY = "cfg.target.memo_cap_pct"
    private val DAYS = listOf("Sat", "Sun", "Mon", "Tue", "Wed", "Thu")
    private val KINDS = listOf("sr", "normal", "manual")

    class Snapshot(val id: Long, val sha256: String, val content: JsonObject) {
        val routes: List<JsonObject> get() = content.getValue("routes").jsonArray.map { it.jsonObject }
        val variants: List<JsonObject> get() = content.getValue("variants").jsonArray.map { it.jsonObject }
    }

    class MemoLine(val routeId: Long, val variantId: Long, val memoTarget: Long)

    private class RouteRow(val id: Long, val code: String, val name: String, val zoneId: Long, val zone: String, val house: String, val mask: Int, val sr: String, val outlets: Long)
    private class VariantRow(val id: Long, val name: String, val unit: String, val category: String, val brandId: Long, val brand: String)

    private fun pct(config: ServerConfig?, key: String, default: Int, range: IntRange): Int =
        runCatching { config?.value(key)?.jsonPrimitive?.int }.getOrNull()?.coerceIn(range) ?: default

    /** `6` and `(Sat, Mon, Wed)`: visit days a week and their names, without the Friday a daily mask carries. */
    fun frequency(mask: Int): Int = Integer.bitCount(mask and 63)
    fun serviceDay(mask: Int): String = DAYS.filterIndexed { i, _ -> (mask shr i) and 1 == 1 }.joinToString(", ", "(", ")")

    private fun map(h: Handle, where: String, bind: (org.jdbi.v3.core.statement.Query) -> Unit): Snapshot? =
        h.createQuery("SELECT g.id, g.content_sha256, g.content::text FROM app.territory_target_grid g $where").also(bind)
            .map { rs, _ -> Snapshot(rs.getLong(1), rs.getString(2), Json.parseToJsonElement(rs.getString(3)).jsonObject) }.findOne().orElse(null)

    fun byHash(h: Handle, territoryId: Long, month: LocalDate, sha256: String): Snapshot? =
        map(h, "WHERE g.territory_id = :t AND g.month = :m AND g.content_sha256 = :s") { it.bind("t", territoryId).bind("m", month).bind("s", sha256) }

    fun byId(h: Handle, id: Long): Snapshot? = map(h, "WHERE g.id = :i") { it.bind("i", id) }

    /**
     * The grid to work on. A pending or approved set keeps the grid it was filled from. Otherwise the grid prepared today (Dhaka) answers, unless the target of
     * the level above changed after it; else it is prepared again. Preparing the same content again keeps the stored row.
     */
    fun prepare(h: Handle, t: TerritoryTargets.Territory, month: LocalDate, today: LocalDate, config: ServerConfig?): Snapshot {
        map(h, "JOIN app.territory_target_set_grid l ON l.grid_id = g.id JOIN app.territory_target_set s ON s.id = l.set_id WHERE s.territory_id = :t AND s.month = :m AND s.status IN ('pending_approval', 'approved') ORDER BY s.revision_no DESC LIMIT 1") {
            it.bind("t", t.id).bind("m", month)
        }?.let { return it }
        map(
            h,
            "WHERE g.territory_id = :t AND g.month = :m AND (g.prepared_at AT TIME ZONE 'Asia/Dhaka')::date = :d " +
                "AND g.prepared_at > COALESCE((SELECT max(x.updated_at) FROM app.target x WHERE x.scope_type = 'territory' AND x.scope_id = :t AND x.month = :m), '-infinity') ORDER BY g.prepared_at DESC LIMIT 1",
        ) { it.bind("t", t.id).bind("m", month).bind("d", today) }?.let { return it }
        val content = build(h, t, month, today, config)
        val sha = ApprovalRules.hashOf(content)
        val id = h.createQuery(
            "INSERT INTO app.territory_target_grid (territory_id, month, content, content_sha256) VALUES (:t, :m, CAST(:c AS jsonb), :s) " +
                "ON CONFLICT (territory_id, month, content_sha256) DO UPDATE SET prepared_at = clock_timestamp() RETURNING id",
        ).bind("t", t.id).bind("m", month).bind("c", content.toString()).bind("s", sha).mapTo(Long::class.java).one()
        return Snapshot(id, sha, content)
    }

    private fun build(h: Handle, t: TerritoryTargets.Territory, month: LocalDate, today: LocalDate, config: ServerConfig?): JsonObject {
        val from = month.minusMonths(TargetEngine.HISTORY_MONTHS.toLong())
        val months = (0 until TargetEngine.HISTORY_MONTHS).map { from.plusMonths(it.toLong()) }
        val uplift = pct(config, UPLIFT_KEY, TargetEngine.DEFAULT_UPLIFT_PCT, 0..100)
        val cap = pct(config, CAP_KEY, TargetEngine.DEFAULT_CAP_PCT, 1..100)
        val routes = h.createQuery(
            "SELECT r.id, r.code, r.name, z.id, z.name, coalesce(hs.name, ''), r.visit_days_mask, coalesce(u.full_name, u.username, ''), " +
                "(SELECT count(*) FROM app.outlet o WHERE o.route_id = r.id AND o.status = 'active') " +
                "FROM app.route r JOIN app.zone z ON z.id = r.zone_id LEFT JOIN app.house hs ON hs.id = z.house_id " +
                "LEFT JOIN app.route_assignment ra ON ra.route_id = r.id AND ra.kind = 'primary' AND ra.valid_from <= :d AND (ra.valid_to IS NULL OR ra.valid_to > :d) " +
                "LEFT JOIN app.app_user u ON u.id = ra.user_id WHERE z.territory_id = :t AND r.status = 'active' AND r.kind = ANY(:kinds) " +
                "ORDER BY z.name, z.id, r.sequence_no NULLS LAST, r.code COLLATE \"C\", r.id",
        ).bind("t", t.id).bind("d", today).bindArray("kinds", String::class.java, KINDS)
            .map { rs, _ -> RouteRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getString(5), rs.getString(6), rs.getInt(7), rs.getString(8), rs.getLong(9)) }.list().distinctBy { it.id }
        val variants = h.createQuery(
            "SELECT v.id, v.name, min(k.base_unit), min(k.category_code), b.id, b.name FROM app.product_node v JOIN app.product_node b ON b.id = v.parent_id " +
                "LEFT JOIN app.product_node s ON s.id = b.parent_id LEFT JOIN app.product_node c ON c.id = s.parent_id JOIN app.sku k ON k.variant_id = v.id AND k.status = 'active' " +
                "WHERE v.level = 'variant' AND v.status = 'active' GROUP BY v.id, v.name, v.sort, b.id, b.name, b.sort, c.sort " +
                "ORDER BY array_position(ARRAY['cigarette', 'bidi', 'lighter', 'match'], min(k.category_code)) NULLS LAST, c.sort, b.sort, b.id, v.sort, v.id",
        ).map { rs, _ -> VariantRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getLong(5), rs.getString(6)) }.list()
        val sales = HashMap<Triple<Long, Long, LocalDate>, Pair<Long, Long>>()
        h.createQuery(
            "SELECT a.route_id, a.variant_id, date_trunc('month', a.business_date)::date, sum(a.sold_qty_base)::bigint, sum(a.memo_count)::bigint FROM dw.agg_daily_route_variant a " +
                "WHERE a.route_id = ANY(:r) AND a.business_date >= :f AND a.business_date < :m GROUP BY 1, 2, 3",
        ).bindArray("r", Long::class.javaObjectType, routes.map { it.id }).bind("f", from).bind("m", month)
            .map { rs, _ -> Triple(rs.getLong(1), rs.getLong(2), rs.getObject(3, LocalDate::class.java)) to (rs.getLong(4).coerceAtLeast(0) to rs.getLong(5).coerceAtLeast(0)) }
            .list().forEach { sales[it.first] = it.second }
        // The territory's own variant target, in the variant's base unit; a figure in another unit is not converted, it is not used.
        val above = h.createQuery(
            "SELECT t.product_id, t.std_unit, round(t.std_target)::bigint FROM app.target t WHERE t.scope_type = 'territory' AND t.scope_id = :t AND t.month = :m AND t.product_level = 'variant' AND t.superseded_by_revision_id IS NULL",
        ).bind("t", t.id).bind("m", month).map { rs, _ -> rs.getLong(1) to (rs.getString(2) to rs.getLong(3)) }.list().toMap()
        val ym = YearMonth.from(month)
        val holidays = h.createQuery(
            "SELECT DISTINCT c.date FROM app.calendar_holiday c JOIN app.territory t ON t.id = :t JOIN app.division d ON d.id = t.division_id WHERE c.revoked_at IS NULL AND NOT c.selling_day AND c.date BETWEEN :m AND :e " +
                "AND (c.scope_type = 'global' OR (c.scope_type = 'territory' AND c.scope_id = t.id) OR (c.scope_type = 'division' AND c.scope_id = d.id) OR (c.scope_type = 'wing' AND c.scope_id = d.wing_id))",
        ).bind("t", t.id).bind("m", month).bind("e", ym.atEndOfMonth()).mapTo(LocalDate::class.java).list().toSet()
        val planned = routes.map { it.outlets * TargetEngine.visitDays(it.mask, ym, holidays) }
        fun targetOf(v: VariantRow): Long? = above[v.id]?.takeIf { it.first == v.unit }?.second
        val histories = variants.map { v ->
            routes.map { r -> months.map { m -> sales[Triple(r.id, v.id, m)] ?: (0L to 0L) }.let { x -> TargetEngine.History(x.map { it.first }, x.map { it.second }) } }
        }
        val cells = variants.mapIndexed { i, v -> TargetEngine.variant(histories[i], planned, targetOf(v), uplift, cap) }
        fun longs(x: List<Long>): JsonArray = JsonArray(x.map { JsonPrimitive(it) })
        fun orNull(x: Long?): JsonElement = x?.let { JsonPrimitive(it) } ?: JsonNull
        return buildJsonObject {
            put("target_name", TerritoryTargets.setName(t.name, month))
            put("months", buildJsonArray { months.forEach { add(JsonPrimitive(YearMonth.from(it).toString())) } })
            put("memo_uplift_pct", uplift); put("memo_cap_pct", cap)
            put("variants", buildJsonArray {
                variants.forEach { v ->
                    add(buildJsonObject {
                        put("id", v.id); put("name", v.name); put("unit", v.unit); put("category", v.category); put("brand_id", v.brandId); put("brand", v.brand); put("territory_target", orNull(targetOf(v)))
                    })
                }
            })
            put("routes", buildJsonArray {
                routes.forEachIndexed { ri, r ->
                    add(buildJsonObject {
                        put("id", r.id); put("code", r.code); put("name", r.name); put("zone_id", r.zoneId); put("zone", r.zone); put("house", r.house)
                        put("frequency", frequency(r.mask)); put("service_day", serviceDay(r.mask)); put("sr", r.sr); put("planned_visits", planned[ri])
                        put("cells", buildJsonArray {
                            variants.indices.forEach { vi ->
                                val c = cells[vi][ri]
                                add(buildJsonObject {
                                    put("variant_id", variants[vi].id); put("sales", longs(histories[vi][ri].sales)); put("avg", c.avg.setScale(2, RoundingMode.HALF_EVEN))
                                    put("cont", c.cont.setScale(6, RoundingMode.HALF_EVEN)); put("prefilled", orNull(c.prefilled)); put("memos", longs(histories[vi][ri].memos)); put("memo_target", c.memoTarget)
                                })
                            }
                        })
                    })
                }
            })
        }
    }

    fun memoLines(s: Snapshot): List<MemoLine> = s.routes.flatMap { r ->
        val route = r.getValue("id").jsonPrimitive.long
        r.getValue("cells").jsonArray.map { it.jsonObject }.map { MemoLine(route, it.getValue("variant_id").jsonPrimitive.long, it.getValue("memo_target").jsonPrimitive.long) }
    }

    fun memoJson(lines: List<MemoLine>): JsonArray = buildJsonArray {
        lines.forEach { l -> add(buildJsonObject { put("route_id", l.routeId); put("variant_id", l.variantId); put("memo_target", l.memoTarget) }) }
    }

    fun memoLinesOf(text: String): List<MemoLine> = Json.parseToJsonElement(text).jsonArray.map { it.jsonObject }.map { o ->
        MemoLine(o.getValue("route_id").jsonPrimitive.long, o.getValue("variant_id").jsonPrimitive.long, o.getValue("memo_target").jsonPrimitive.long)
    }

    /** The territory targets of the grid, for the row above the figures; null where the level above set none. */
    fun territoryTarget(v: JsonObject): Long? = v.getValue("territory_target").jsonPrimitive.longOrNull
}
