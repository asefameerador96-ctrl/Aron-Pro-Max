package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AuthGuardDeps
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.Reach
import com.aktcl.aron.backend.platform.ReachResolver
import com.aktcl.aron.backend.platform.authenticated
import com.aktcl.aron.backend.platform.kpi.KpiMeasures
import com.aktcl.aron.backend.platform.kpi.KpiRegistry
import com.aktcl.aron.backend.platform.principal
import com.aktcl.aron.backend.platform.wire
import com.aktcl.aron.backend.sync.SrKpi
import com.aktcl.aron.backend.sync.SrMemoFigures
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import com.aktcl.aron.rules.BusinessDate
import com.aktcl.aron.rules.Percent
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.datetime.toJavaLocalDate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.YearMonth

/** Pack entries ordered by category, then pack size (a `Pair` is not Comparable, so the order is stated). */
private fun packMap(): java.util.TreeMap<Pair<String, Int>, LongArray> = java.util.TreeMap(compareBy<Pair<String, Int>>({ it.first }, { it.second }))

private fun kotlinx.serialization.json.JsonElement.longOrNullOf(): Long? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.longOrNull

/**
 * KPI dashboard (contract 1.29.0 `getDashboardKpi`, `GET /v1/dashboards/kpi`; lane portal-target-kpi, D-OWNER-PROMO-01).
 * The figures are the SR app's brand-wise KPI ([SrKpi], the same rule set that fills the bundle), summed over the routes of a node of the caller's
 * reach, so the portal and the phone agree: one source of targets (`app.route_monthly_target`, `app.route_brand_kpi_target`, `app.route_kpi_month`),
 * one source of achievement (accepted memos through the last CLOSED day, read from the stored day totals of every route, [SrMemoFigures.stored]), integer base units and basis points, one rounding per figure.
 * - Node: `level` + `node_id` as the other dashboards, 403 `ERR_OUT_OF_SCOPE` outside the reach; no id means the caller's top node. Scope comes from the token only.
 * - `children`: one entry per node one level down (national: wings; wing: divisions; division: territories; territory or house: zones; zone: routes with their SR).
 * - Brand rows carry the brand's name; a BRAND user reads only the brand rows of `app.user_brand_scope` (the token's `brands`): the month allocation, the CPR block,
 *   the category (BLM) rows and the cigarette volume total have no brand dimension, so they are null or empty for a BRAND user; the memo total is the sum of its own brands.
 * - `allocated_mtk`, `achieved_mtk`, `achievement_bp`: in a month the KPI engine calculated, the stored amounts and payouts of the SRs of the node (D-KPI-ENGINE-07), nothing is
 *   recalculated; in any other month the uploaded allocation, and null for the other two.
 * - `routes` counts every route of the node in `dw.dim_geo`, active or not (a retired route can still carry a month's memos); `routes_with_kpi` counts those with any target or sale.
 * READING COST: a read sums the stored day totals per route in the database and the routes of the node in the JVM. It no longer reads memos: with a full month loaded that took longer than the
 * request limit for one territory (pre-prod, 2026-12-30). The members of [routesAtOnce] routes are built, added to the node's and the child's sums and dropped before the next ones:
 * the members of all 11,000 routes of the country together filled the server's memory and restarted it (pre-prod, 2026-12-30).
 */
class DashboardKpiService(private val db: Database, private val clock: AronClock = AronClock.SYSTEM, private val routesAtOnce: Int = 400) {

    private class Geo(
        val route: Long, val routeCode: String, val routeName: String, val zone: Long, val zoneName: String,
        val territory: Long, val territoryName: String, val division: Long, val divisionName: String, val wing: Long, val wingName: String,
    )

    private class BrandAcc { var vt = 0L; var va = 0L; var mt = 0L; var ma = 0L; var alloc = 0L; val packs = packMap() }
    private class CatAcc { var vt = 0L; var va = 0L; val packs = packMap() }

    /** The sums over a group of routes. */
    private class Agg(val brandFilter: Set<Long>?, val volumeShown: Boolean = true) {
        var routesWithKpi = 0
        var volT = 0L; var volA = 0L; var memT = 0L; var memA = 0L
        var alloc = 0L; var hasAlloc = false; var cprAlloc = 0L; var hasCprAlloc = false
        var asOf: Instant = Instant.EPOCH
        /** The KPI engine's money of the SRs of these routes ([Money]); null in a month the engine did not calculate. */
        var money: LongArray? = null
        val brands = java.util.TreeMap<Long, BrandAcc>(); val cats = java.util.TreeMap<String, CatAcc>()

        fun add(k: JsonObject) {
            routesWithKpi++
            k["as_of"]?.jsonPrimitive?.content?.let { runCatching { Instant.parse(it) }.getOrNull() }?.let { if (it.isAfter(asOf)) asOf = it }
            if (brandFilter == null) {
                k["allocated_mtk"]?.longOrNullOf()?.let { alloc += it; hasAlloc = true }
                k["cpr"]?.takeIf { it !is JsonNull }?.jsonObject?.get("alloc_mtk")?.longOrNullOf()?.let { cprAlloc += it; hasCprAlloc = true }
                k["volume"]!!.jsonObject.let { volT += it["target"]!!.jsonPrimitive.content.toLong(); volA += it["achieved"]!!.jsonPrimitive.content.toLong() }
                k["memo"]!!.jsonObject.let { memT += it["target"]!!.jsonPrimitive.content.toLong(); memA += it["achieved"]!!.jsonPrimitive.content.toLong() }
                k["categories"]!!.jsonArray.forEach { c ->
                    val o = c.jsonObject
                    val a = cats.getOrPut(o["category_code"]!!.jsonPrimitive.content) { CatAcc() }
                    a.vt += o["volume_target"]!!.jsonPrimitive.content.toLong(); a.va += o["volume_achieved"]!!.jsonPrimitive.content.toLong()
                    addPacks(a.packs, o["by_pack"]!!.jsonArray)
                }
            }
            k["brands"]!!.jsonArray.forEach { b ->
                val o = b.jsonObject
                val id = o["brand_id"]!!.jsonPrimitive.content.toLong()
                if (brandFilter != null && id !in brandFilter) return@forEach
                val a = brands.getOrPut(id) { BrandAcc() }
                a.vt += o["volume_target"]!!.jsonPrimitive.content.toLong(); a.va += o["volume_achieved"]!!.jsonPrimitive.content.toLong()
                a.mt += o["memo_target"]!!.jsonPrimitive.content.toLong(); a.ma += o["memo_achieved"]!!.jsonPrimitive.content.toLong()
                a.alloc += o["kpi_alloc_mtk"]!!.jsonPrimitive.content.toLong()
                addPacks(a.packs, o["by_pack"]!!.jsonArray)
            }
        }
        /** Unfiltered: the routes' own memo totals; a BRAND user: the sum of its own brand rows. */
        fun memoTarget() = if (brandFilter == null) memT else brands.values.sumOf { it.mt }
        fun memoAchieved() = if (brandFilter == null) memA else brands.values.sumOf { it.ma }
    }

    /**
     * [audience] is the caller's role: the KPI registry (D-KPI-REG-01) says which figures that role sees (a figure no definition shows to the role is null or empty here), and the
     * definitions in force on the figures' date are returned as `defs`. The default shows everything the registry holds for the highest role.
     */
    fun kpi(reach: Reach, brandIds: List<Long>?, brandUser: Boolean, monthParam: String?, level: String?, nodeId: Long?, audience: Role = Role.SUPERADMIN): JsonObject {
        val month = monthParam?.let { m -> if (MONTH.matches(m)) YearMonth.parse(m) else throw bad("query.month", "invalid_value") } ?: throw bad("query.month", "required")
        val now = clock.now()
        val today = BusinessDate.of(now.toEpochMilli()).toJavaLocalDate()
        val current = YearMonth.from(today)
        // The bundle's rule: figures run through the last CLOSED day. Current month: yesterday (empty on the 1st); a past month is complete; a future month has no figures.
        val date = when { month == current -> today; month < current -> month.atEndOfMonth(); else -> month.atDay(1) }
        val through = when { month == current -> today.minusDays(1); month < current -> month.atEndOfMonth(); else -> month.atDay(1).minusDays(1) }
        val filter: Set<Long>? = if (brandUser) brandIds.orEmpty().toSet() else null
        return db.readJdbi.withHandle<JsonObject, Exception> { h ->
            val node = resolveScopedNode(h, reach, level, nodeId, ProblemCode.ERR_OUT_OF_SCOPE)
            val geos = node.bind(h.createQuery(
                """
                SELECT g.route_id, g.route_code, g.route_name, g.zone_id, g.zone_name, g.territory_id, g.territory_name, g.division_id, g.division_name, g.wing_id, g.wing_name
                  FROM dw.dim_geo g WHERE ${node.clause("g.zone_id", "g.route_id")} ORDER BY g.route_id
                """,
            )).map { rs, _ -> Geo(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getString(5), rs.getLong(6), rs.getString(7), rs.getLong(8), rs.getString(9), rs.getLong(10), rs.getString(11)) }.list()
            val view = KpiRegistry.view(h, date, audience)
            val ids = geos.map { it.route }
            val volumeShown = view.single(KpiMeasures.VOLUME_TOTAL) != null
            val names = h.createQuery("SELECT id, name, name_bn FROM app.product_node WHERE level = 'brand'").map { rs, _ -> rs.getLong(1) to (rs.getString(2) to rs.getString(3)) }.list().toMap()
            val money = if (filter == null && view.single(KpiMeasures.MONTH_ALLOCATION) != null) storedMoney(h, month.atDay(1)) else emptyList()
            val all = Agg(filter, volumeShown).also { it.money = moneyOf(money, geos, false) }
            val groups = when (node.ref.type) {
                "national" -> geos.groupBy { Triple("wing", it.wing, it.wingName) }
                "wing" -> geos.groupBy { Triple("division", it.division, it.divisionName) }
                "division" -> geos.groupBy { Triple("territory", it.territory, it.territoryName) }
                "territory", "house" -> geos.groupBy { Triple("zone", it.zone, it.zoneName) }
                else -> geos.groupBy { Triple("route", it.route, "${it.routeCode} ${it.routeName}") }
            }
            val srNames = if (node.ref.type == "zone" && geos.isNotEmpty()) srNamesOf(h, geos.map { it.route }, date) else emptyMap()
            val shown = groups.entries.sortedBy { it.key.third }.take(MAX_CHILDREN).map { (key, members) ->
                Triple(key, members, Agg(filter, volumeShown).also { it.money = moneyOf(money, members, key.first == "route") })
            }
            val childOf = HashMap<Long, Agg>().also { m -> shown.forEach { (_, members, a) -> members.forEach { g -> m[g.route] = a } } }
            val figures = SrMemoFigures.stored(h, ids, month.atDay(1), through)
            val dim = SrMemoFigures.dim(h)
            ids.chunked(routesAtOnce).forEach { part ->
                val own = HashMap<Long, SrMemoFigures.Achieved>().also { m -> part.forEach { id -> figures.remove(id)?.let { m[id] = it } } }
                SrKpi.loadFrom(h, part, date, through, own, dim, view).forEach { (route, k) -> all.add(k); childOf[route]?.add(k) }
            }
            val children = shown.map { (key, members, a) ->
                buildJsonObject {
                    put("node", buildJsonObject { put("type", key.first); put("id", key.second); put("code", if (key.first == "route") members.first().routeCode else null as String?); put("name", key.third) })
                    if (key.first == "route") put("sr_name", srNames[key.second]?.let(::JsonPrimitive) ?: JsonNull)
                    put("routes", members.size)
                    putFigures(a)
                }
            }
            buildJsonObject {
                put("month", month.toString()); put("through_date", through.toString()); put("as_of", (if (all.routesWithKpi == 0) now else all.asOf).wire())
                put("node", buildJsonObject { put("type", node.ref.type); put("id", node.ref.id); put("code", node.ref.code); put("name", node.ref.name) })
                put("routes", geos.size); put("routes_with_kpi", all.routesWithKpi)
                putFigures(all)
                put("defs", KpiRegistry.defsJson(view))
                put("brands", buildJsonArray {
                    all.brands.entries.map { (id, b) -> id to b }.sortedWith(compareBy({ names[it.first]?.first ?: "" }, { it.first })).take(MAX_BRANDS).forEach { (id, b) ->
                        add(buildJsonObject {
                            put("brand_id", id); put("name", names[id]?.first ?: id.toString()); put("name_bn", names[id]?.second)
                            put("volume_target", b.vt); put("volume_achieved", b.va); put("volume_bp", bp(b.va, b.vt))
                            put("memo_target", b.mt); put("memo_achieved", b.ma); put("memo_bp", bp(b.ma, b.mt))
                            put("kpi_alloc_mtk", b.alloc); put("kpi_today_mtk", JsonNull)
                            put("by_pack", packsJson(b.packs))
                        })
                    }
                })
                put("categories", buildJsonArray {
                    all.cats.forEach { (code, c) -> add(buildJsonObject { put("category_code", code); put("volume_target", c.vt); put("volume_achieved", c.va); put("volume_bp", bp(c.va, c.vt)); put("by_pack", packsJson(c.packs)) }) }
                })
                put("children", JsonArray(children))
                put("children_truncated", groups.size > MAX_CHILDREN)
            }
        }
    }

    /** One SR's month as the KPI engine stored it: the zone it is listed under, its routes, the amount and the earned money of all its lines. */
    private class Money(val zone: Long, val routes: Set<Long>, val amount: Long, val earned: Long)

    private fun storedMoney(h: org.jdbi.v3.core.Handle, month: java.time.LocalDate): List<Money> = h.createQuery(
        """
        SELECT s.zone_id, s.route_ids, sum(x.amount_mtk)::bigint, sum(x.earned_mtk)::bigint
          FROM app.kpi_preparation p JOIN app.kpi_prepared_sr s ON s.preparation_id = p.id JOIN app.kpi_sr_result x ON x.preparation_id = p.id AND x.user_id = s.user_id
         WHERE p.month = :m AND p.is_current AND x.calculated_at IS NOT NULL GROUP BY s.user_id, s.zone_id, s.route_ids
        """,
    ).bind("m", month).map { rs, _ ->
        @Suppress("UNCHECKED_CAST")
        Money(rs.getLong(1), (rs.getArray(2).array as Array<Long>).toSet(), rs.getLong(3), rs.getLong(4))
    }.list()

    /** Amount and earned of the SRs listed under the zones of [members], each SR once; for a single route ([byRoute]) only an SR that holds no other route, whose money is that route's. */
    private fun moneyOf(all: List<Money>, members: List<Geo>, byRoute: Boolean): LongArray? {
        if (all.isEmpty()) return null
        val zones = members.map { it.zone }.toSet(); val routes = members.map { it.route }.toSet()
        val own = all.filter { m -> if (byRoute) m.routes.size == 1 && m.routes.single() in routes else m.zone in zones && m.routes.any { it in routes } }
        return if (own.isEmpty()) null else longArrayOf(own.sumOf { it.amount }, own.sumOf { it.earned })
    }

    private fun srNamesOf(h: org.jdbi.v3.core.Handle, routes: List<Long>, date: java.time.LocalDate): Map<Long, String> =
        h.createQuery(
            """
            SELECT a.route_id, u.full_name FROM app.route_assignment a JOIN app.app_user u ON u.id = a.user_id
             WHERE a.route_id = ANY(:r) AND a.kind = 'primary' AND a.valid_from <= :d AND (a.valid_to IS NULL OR a.valid_to > :d) AND a.ended_at IS NULL
            """,
        ).bindArray("r", Long::class.javaObjectType, routes).bind("d", date).map { rs, _ -> rs.getLong(1) to rs.getString(2) }.list().toMap()

    private fun bad(field: String, reason: String) = ApiProblem(ProblemCode.ERR_VALIDATION, "bad ${field.removePrefix("query.")}", errors = listOf(FieldError(field, reason)))

    companion object {
        private val MONTH = Regex("^\\d{4}-(0[1-9]|1[0-2])$")
        const val MAX_CHILDREN = 300
        const val MAX_BRANDS = 200

        internal fun bp(a: Long, t: Long): JsonPrimitive = Percent.bp(a, t)?.let { JsonPrimitive(it) } ?: JsonNull

        private fun addPacks(into: java.util.TreeMap<Pair<String, Int>, LongArray>, arr: JsonArray) = arr.forEach { e ->
            val o = e.jsonObject
            val a = into.getOrPut(o["category_code"]!!.jsonPrimitive.content to o["pack_factor"]!!.jsonPrimitive.content.toInt()) { LongArray(2) }
            a[0] += o["target"]!!.jsonPrimitive.content.toLong(); a[1] += o["achieved"]!!.jsonPrimitive.content.toLong()
        }

        private fun packsJson(m: Map<Pair<String, Int>, LongArray>) = buildJsonArray {
            m.forEach { (k, v) -> if (v[0] > 0 || v[1] > 0) add(buildJsonObject { put("pack_factor", k.second); put("category_code", k.first); put("target", v[0]); put("achieved", v[1]) }) }
        }

        /** The figure members shared by the node and each child: month allocation, cigarette volume, memo, CPR allocation. Null where the caller's scope has no such total. */
        private fun kotlinx.serialization.json.JsonObjectBuilder.putFigures(a: Agg) {
            val brandUser = a.brandFilter != null
            val money = a.money
            if (money != null) { put("allocated_mtk", money[0]); put("achieved_mtk", money[1]); put("achievement_bp", bp(money[1], money[0])) } else {
                if (!brandUser && a.hasAlloc) put("allocated_mtk", a.alloc) else put("allocated_mtk", JsonNull)
                put("achieved_mtk", JsonNull); put("achievement_bp", JsonNull)
            }
            if (brandUser || !a.volumeShown) put("volume", JsonNull) else put("volume", buildJsonObject { put("target", a.volT); put("achieved", a.volA); put("bp", bp(a.volA, a.volT)) })
            val mt = a.memoTarget(); val ma = a.memoAchieved()
            put("memo", buildJsonObject { put("target", mt); put("achieved", ma); put("bp", bp(ma, mt)) })
            if (!brandUser && a.hasCprAlloc) put("cpr_alloc_mtk", a.cprAlloc) else put("cpr_alloc_mtk", JsonNull)
        }
    }
}

/** Who reads the KPI dashboard: the dashboard readers (TSO and above, ANALYST, ADMIN) and BRAND (own brands only). SR and AMO have it in their apps; SUPPORT reads sync health only. */
internal val KPI_ROLES: Set<Role> = DASHBOARD_ROLES

/**
 * [cards] keeps an answer per caller scope and question ([NationalCardCache]): the figures run through the last closed day, so users of one scope ask for the same sums again and again,
 * and the country view adds up 11,000 routes. Off (0) unless the wiring sets a time.
 */
class DashboardKpiDeps(
    val service: DashboardKpiService, val reach: ReachResolver, val guard: AuthGuardDeps, val clock: AronClock = AronClock.SYSTEM, val cards: NationalCardCache = NationalCardCache(0),
) {
    /** Mounts the route on [route]: one appended line in Wiring.kt's routes block. */
    fun install(route: Route) = route.dashboardKpiRoutes(this)
}

fun Route.dashboardKpiRoutes(d: DashboardKpiDeps) {
    authenticated(d.guard) {
        get("/dashboards/kpi") {
            val p = call.principal
            if (p.role !in KPI_ROLES) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "the KPI dashboard is not available to this role")
            val q = call.request.queryParameters
            val nodeId = q["node_id"]?.let { it.toLongOrNull()?.takeIf { v -> v >= 0 } ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "bad node_id", errors = listOf(FieldError("query.node_id", "invalid_value"))) }
            val today = BusinessDate.of(d.clock.now().toEpochMilli()).toJavaLocalDate()
            val reach = d.reach.reach(p.userId, p.role, p.scopeVersion, today)
            val answer: JsonObject = d.cards.get("kpi", NationalCaller(reach, if (p.role == Role.BRAND) p.brands.orEmpty().toSet() else null, p.pii), listOf(q["month"], q["level"], nodeId)) {
                d.service.kpi(reach, p.brands, p.role == Role.BRAND, q["month"], q["level"], nodeId, p.role)
            }
            call.respond(answer)
        }
    }
}
