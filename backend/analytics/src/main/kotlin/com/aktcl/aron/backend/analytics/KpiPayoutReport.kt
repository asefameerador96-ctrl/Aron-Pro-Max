package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AronPrincipal
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.Reach
import com.aktcl.aron.backend.platform.WorkingCalendarRepo
import com.aktcl.aron.backend.platform.wire
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import com.aktcl.aron.rules.BusinessDate
import com.aktcl.aron.rules.KpiPayout
import com.aktcl.aron.rules.NodePath
import com.aktcl.aron.rules.Percent
import com.aktcl.aron.rules.TillDateBasis
import com.aktcl.aron.rules.TillDateDays
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.LocalDate
import java.time.YearMonth

/** One component of one SR: the inputs and what the shared rule made of them. */
internal class KpiPayoutCell(val component: KpiPlanComponent, val target: Long, val actual: Long, val amountMtk: Long, val result: KpiPayout.Result)

/** One SR row of the KPI Report. */
internal class KpiPayoutRow(
    val srUserId: Long, val wing: String, val division: String, val territoryCode: String, val territory: String, val zoneCode: String, val zone: String,
    val username: String, val fullname: String, val days: TillDateDays, val cells: List<KpiPayoutCell>,
) {
    val totalAmountMtk: Long get() = cells.sumOf { it.amountMtk }
    val totalEarnedMtk: Long get() = cells.sumOf { it.result.earnedMtk }
}

/** The computed report of a month for the caller's node: the plan, the components that are printed, and one row per SR. */
internal class KpiPayoutSheet(
    val plan: KpiPlan, val components: List<KpiPlanComponent>, val node: NodeRefDto, val today: LocalDate, val throughDate: LocalDate?, val days: TillDateDays,
    val rows: List<KpiPayoutRow>,
) {
    /** True once the month is over: the projection is the actual and the earned figure is the month's payout. */
    val isFinal: Boolean get() = today.isAfter(YearMonth.from(plan.month).atEndOfMonth())
    fun fileName(): String = "KPI Report List(${plan.name.replace(Regex("[^A-Za-z0-9 ._()-]"), " ")}).xlsx"
}

/**
 * The SR KPI payout (lane kpi-payout, contract 1.65.0, D-KPI-PAY-01..10; owner rulings 2026-12-04 sections 4 and 4a): the KPI Report of the current
 * portal, computed on read from the month's PUBLISHED plan ([KpiPlans]) by the shared rule ([KpiPayout], the same code the phone can run).
 * - Who: every SR that holds a route as its primary SR on the as-of date (the last counted day, at most the month's last day; the month's first day
 *   before anything is counted). An SR's figures cover ALL its routes; the SR is listed under the zone that holds most of its routes (then the
 *   lowest zone id), and is in the caller's node when that zone is (a route-only caller: when it holds one of the caller's routes). An SR with no
 *   route on that date has no row.
 * - Actuals: the daily aggregates (`dw.agg_daily_route_brand`, `dw.agg_daily_route_sku`, `dw.agg_daily_route`) from the 1st to the last counted
 *   day: sold base quantity per brand or category, memos containing the brand, and for the CPR successful calls over scheduled outlets (basis points,
 *   half up). The brand is the product tree as it is now.
 * - Targets by the component's source: `route_targets` = `app.route_monthly_target` summed over the SR's routes; `route_kpi_upload` = the memo
 *   target of `app.route_brand_kpi_target` summed, or the CPR target of `app.route_kpi_month` averaged over the SR's routes weighted by scheduled
 *   outlets (plain mean when none is scheduled yet); `plan_upload` = the target typed in the plan's amount rows.
 * - Amount and typed target: the most specific plan row wins: sr, zone, territory, division, wing, default; no row = 0.
 * - Days: the plan's basis; calendar days with today not counted by default, so after the month the projection is the actual. The working-days
 *   basis uses the working calendar at the SR's zone (Friday and the marked days off); the calendar basis ignores holidays.
 * - BRAND users: refused unless the month's plan says `brand_visible`; then only the components of their own brands (no BLM, no CPR), totals over those.
 * That is a plan WITHOUT engine rules. A month the KPI engine prepared ([KpiEngineService]) is read from its result table instead, and is locked once closed (D-KPI-ENGINE-01).
 */
class KpiPayoutService(private val db: Database, private val clock: AronClock = AronClock.SYSTEM) {

    private class Sr(val id: Long, val username: String, val fullname: String) { val routes = ArrayList<Long>(); val zones = HashMap<Long, Int>(); var zone = 0L }
    private class Zone(val id: Long, val code: String, val name: String, val territoryId: Long, val territoryCode: String, val territory: String, val divisionId: Long, val division: String, val wingId: Long, val wing: String)

    private fun today(): LocalDate = BusinessDate.of(clock.now().toEpochMilli()).toJavaLocalDate()

    /** Every plan month, newest first, with its head, the count of active components and amount rows and the default total per SR. */
    fun plans(): JsonObject = db.jdbi.withHandle<JsonObject, Exception> { h ->
        buildJsonObject {
            put("items", buildJsonArray {
                KpiPlans.list(h, false).forEach { p ->
                    add(JsonObject(p.head() + mapOf("components" to JsonPrimitive(p.components.count { it.active }), "amount_rows" to JsonPrimitive(p.amounts.size), "default_total_mtk" to JsonPrimitive(p.defaultTotalMtk()))))
                }
            })
        }
    }

    /** The plan of [monthRaw] (`YYYY-MM`) with its components and amount rows; 404 when the month has none. */
    fun plan(monthRaw: String?): JsonObject {
        val month = KpiPlans.month(monthRaw, "path.month")
        return db.jdbi.withHandle<JsonObject?, Exception> { h -> KpiPlans.load(h, month)?.json() } ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "no KPI plan for this month")
    }

    /** Saves the month's plan as a whole ([KpiPlans.put]); [ifMatch] is the version read, 0 creates the month. */
    fun putPlan(actor: AronPrincipal, monthRaw: String?, ifMatch: Int, body: JsonObject, requestId: String?): JsonObject =
        KpiPlans.put(db, actor, KpiPlans.month(monthRaw, "path.month"), ifMatch, body, requestId)

    /** Creates the month's plan as a draft copy of another month with a multiplier ([KpiPlans.copy]). */
    fun copyPlan(actor: AronPrincipal, monthRaw: String?, body: JsonObject, requestId: String?): JsonObject =
        KpiPlans.copy(db, actor, KpiPlans.month(monthRaw, "path.month"), body, requestId)

    /** The published months, newest first: the KPI Month List of the report page. */
    fun months(role: Role): JsonObject = db.jdbi.withHandle<JsonObject, Exception> { h ->
        // An engine month is listed once it is prepared (its plan can be an earlier month's); a month calculated on read when its plan is published.
        val prepared = KpiEngineStore.months(h)
        val listed = (prepared + KpiPlans.list(h, true).filter { p -> p.rules == null && prepared.none { it.month == p.month } }).sortedByDescending { it.month }
        buildJsonObject {
            put("items", buildJsonArray {
                listed.filter { role != Role.BRAND || it.brandVisible }.forEach { add(buildJsonObject { put("month", YearMonth.from(it.month).toString()); put("name", it.name) }) }
            })
        }
    }

    // D-SCALE-04 (scale audit finding 5): the sheet is a read-only report over the month's facts, so it runs on the read pool like every other report
    // (it ran on the write pool, the one the phones' uploads use). The plan editor's reads above stay on the write pool: they follow a save.
    internal fun sheet(reach: Reach, role: Role, brands: List<Long>?, monthRaw: String?, level: String?, nodeId: Long?, nodeIds: List<Long> = emptyList()): KpiPayoutSheet = db.readJdbi.withHandle<KpiPayoutSheet, Exception> { h ->
        val month = KpiPlans.month(monthRaw, "query.month")
        KpiEngineStore.current(h, month)?.let { return@withHandle storedSheet(h, it, reach, role, brands, level, nodeId, nodeIds) }
        val plan = KpiPlans.load(h, month)?.takeIf { it.status == "published" && it.rules == null } ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "no published KPI plan for ${YearMonth.from(month)}")
        if (role == Role.BRAND && !plan.brandVisible) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "the KPI report of this month is not open to brand users")
        val own = brands.orEmpty().toSet()
        val components = plan.ordered().filter { it.active && (role != Role.BRAND || (it.brandId != null && it.brandId in own)) }
        val node = area(h, reach, level, nodeId, nodeIds)
        val today = today()
        val ym = YearMonth.from(month)
        val counted = if (plan.includeToday) today else today.minusDays(1)
        val through = (if (counted.isAfter(ym.atEndOfMonth())) ym.atEndOfMonth() else counted).takeIf { !it.isBefore(month) }
        val asOf = through ?: month

        // Who holds which route on the as-of date, and where each SR belongs.
        val srs = LinkedHashMap<Long, Sr>()
        h.createQuery(
            """
            SELECT a.user_id, a.route_id, r.zone_id, u.username, u.full_name
              FROM app.route_assignment a JOIN app.route r ON r.id = a.route_id JOIN app.app_user u ON u.id = a.user_id
             WHERE a.kind = 'primary' AND a.valid_from <= :d AND (a.valid_to IS NULL OR a.valid_to > :d) AND r.kind = 'sr' AND u.role = 'SR'
             ORDER BY a.user_id, a.route_id
            """,
        ).bind("d", asOf).map { rs, _ ->
            val sr = srs.getOrPut(rs.getLong(1)) { Sr(rs.getLong(1), rs.getString(4), rs.getString(5)) }
            sr.routes += rs.getLong(2); sr.zones.merge(rs.getLong(3), 1) { a, b -> a + b }
        }.list()
        srs.values.forEach { sr -> sr.zone = sr.zones.entries.sortedWith(compareBy({ -it.value }, { it.key })).first().key }
        val nodeRoutes = node.routes?.toSet()
        val nodeZones = node.zones?.toSet()
        val kept = srs.values.filter { sr ->
            when {
                nodeRoutes != null -> sr.routes.any { it in nodeRoutes }
                nodeZones != null -> sr.zone in nodeZones
                else -> true
            }
        }
        val zones = if (kept.isEmpty()) emptyMap() else h.createQuery(
            """
            SELECT z.id, z.code, z.name, t.id, t.code, t.name, d.id, d.name, w.id, w.name
              FROM app.zone z JOIN app.territory t ON t.id = z.territory_id JOIN app.division d ON d.id = t.division_id JOIN app.wing w ON w.id = d.wing_id
             WHERE z.id = ANY(:z)
            """,
        ).bindArray("z", Long::class.javaObjectType, kept.map { it.zone }.distinct())
            .map { rs, _ -> Zone(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getString(5), rs.getString(6), rs.getLong(7), rs.getString(8), rs.getLong(9), rs.getString(10)) }
            .list().associateBy { it.id }
        val routeIds = kept.flatMap { it.routes }
        val routeSr = HashMap<Long, Long>().also { m -> kept.forEach { sr -> sr.routes.forEach { m[it] = sr.id } } }
        val measures = components.map { it.measure }.toSet()
        val sources = components.map { it.measure to it.targetSource }.toSet()

        /** Sums rows of (route, key, value...) to the SR that holds the route. */
        fun <K> fold(sql: String, dated: Boolean, key: (java.sql.ResultSet) -> K, width: Int): Map<Pair<Long, K>, LongArray> {
            val out = HashMap<Pair<Long, K>, LongArray>()
            if (routeIds.isEmpty() || (dated && through == null)) return out
            val q = h.createQuery(sql).bindArray("r", Long::class.javaObjectType, routeIds)
            if (dated) q.bind("f", month).bind("t", through) else q.bind("m", month)
            q.map { rs, _ ->
                val acc = out.getOrPut(routeSr.getValue(rs.getLong(1)) to key(rs)) { LongArray(width) }
                for (i in 0 until width) acc[i] += rs.getLong(3 + i)
            }.list()
            return out
        }
        val window = "business_date BETWEEN :f AND :t AND route_id = ANY(:r)"
        val brandActual: Map<Pair<Long, Long?>, LongArray> = if ("sales_volume_brand" in measures || "memo_count_brand" in measures) {
            fold("SELECT route_id, brand_id, sum(sold_qty_base), sum(memo_count) FROM dw.agg_daily_route_brand WHERE $window GROUP BY 1, 2", true, { it.getLong(2) }, 2)
        } else emptyMap()
        val categoryActual: Map<Pair<Long, String?>, LongArray> = if ("sales_volume_category" in measures) {
            fold("SELECT a.route_id, s.category_code, sum(a.sold_qty_base) FROM dw.agg_daily_route_sku a JOIN app.sku s ON s.id = a.sku_id WHERE a.business_date BETWEEN :f AND :t AND a.route_id = ANY(:r) GROUP BY 1, 2", true, { it.getString(2) }, 1)
        } else emptyMap()
        // Per route, not per SR: the CPR target of an SR is weighted by each route's scheduled outlets.
        val routeCalls = HashMap<Long, LongArray>()
        if ("cpr" in measures && routeIds.isNotEmpty() && through != null) {
            h.createQuery("SELECT route_id, sum(successful_calls), sum(target_outlets) FROM dw.agg_daily_route WHERE $window GROUP BY 1")
                .bindArray("r", Long::class.javaObjectType, routeIds).bind("f", month).bind("t", through)
                .map { rs, _ -> routeCalls[rs.getLong(1)] = longArrayOf(rs.getLong(2), rs.getLong(3)) }.list()
        }
        val brandTarget: Map<Pair<Long, Long?>, LongArray> = if (("sales_volume_brand" to "route_targets") in sources) {
            fold(
                "SELECT t.route_id, b.id, sum(t.qty_base) FROM app.route_monthly_target t JOIN app.sku s ON s.id = t.sku_id JOIN app.product_node v ON v.id = s.variant_id " +
                    "JOIN app.product_node b ON b.id = v.parent_id WHERE t.route_id = ANY(:r) AND t.month = :m GROUP BY 1, 2",
                false, { it.getLong(2) }, 1,
            )
        } else emptyMap()
        val categoryTarget: Map<Pair<Long, String?>, LongArray> = if (("sales_volume_category" to "route_targets") in sources) {
            fold("SELECT t.route_id, s.category_code, sum(t.qty_base) FROM app.route_monthly_target t JOIN app.sku s ON s.id = t.sku_id WHERE t.route_id = ANY(:r) AND t.month = :m GROUP BY 1, 2", false, { it.getString(2) }, 1)
        } else emptyMap()
        val memoTarget: Map<Pair<Long, Long?>, LongArray> = if (("memo_count_brand" to "route_kpi_upload") in sources) {
            fold("SELECT route_id, brand_id, sum(memo_target) FROM app.route_brand_kpi_target WHERE route_id = ANY(:r) AND month = :m GROUP BY 1, 2", false, { it.getLong(2) }, 1)
        } else emptyMap()
        val routeCprTarget = HashMap<Long, Long>()
        if (("cpr" to "route_kpi_upload") in sources && routeIds.isNotEmpty()) {
            h.createQuery("SELECT route_id, cpr_target_bp FROM app.route_kpi_month WHERE route_id = ANY(:r) AND month = :m AND cpr_target_bp IS NOT NULL")
                .bindArray("r", Long::class.javaObjectType, routeIds).bind("m", month).map { rs, _ -> routeCprTarget[rs.getLong(1)] = rs.getLong(2) }.list()
        }
        val planRows = plan.amounts.associateBy { Triple(it.componentKey, it.scopeType, it.scopeId) }
        val calendars = if (plan.basis == "working_days") WorkingCalendarRepo.load(h, ym, clock.now(), null) else null
        val kMonth = kotlinx.datetime.YearMonth(ym.year, ym.monthValue)
        val calendarDays = KpiPayout.days(TillDateBasis.CALENDAR_DAYS, kMonth, today.toKotlinLocalDate(), plan.includeToday)
        val daysByZone = HashMap<Long, TillDateDays>()

        val rows = kept.mapNotNull { sr ->
            val z = zones[sr.zone] ?: return@mapNotNull null
            val days = if (calendars == null) calendarDays else daysByZone.getOrPut(z.id) {
                KpiPayout.days(TillDateBasis.WORKING_DAYS, kMonth, today.toKotlinLocalDate(), plan.includeToday, calendars.at(NodePath(z.wingId, z.divisionId, z.territoryId, z.id)))
            }
            val chain = listOf("sr" to sr.id, "zone" to z.id, "territory" to z.territoryId, "division" to z.divisionId, "wing" to z.wingId, "default" to 0L)
            val calls = sr.routes.sumOf { routeCalls[it]?.get(0) ?: 0L }
            val scheduled = sr.routes.sumOf { routeCalls[it]?.get(1) ?: 0L }
            val cells = components.map { c ->
                val amount = chain.firstNotNullOfOrNull { (type, id) -> planRows[Triple(c.key, type, id)]?.amountMtk } ?: 0L
                val typed = chain.firstNotNullOfOrNull { (type, id) -> planRows[Triple(c.key, type, id)]?.target } ?: 0L
                val actual = when (c.measure) {
                    "sales_volume_brand" -> brandActual[sr.id to c.brandId]?.get(0) ?: 0L
                    "memo_count_brand" -> brandActual[sr.id to c.brandId]?.get(1) ?: 0L
                    "sales_volume_category" -> categoryActual[sr.id to c.category]?.get(0) ?: 0L
                    else -> Percent.bp(calls, scheduled) ?: 0L
                }
                val target = when {
                    c.targetSource == "plan_upload" -> typed
                    c.measure == "sales_volume_brand" -> brandTarget[sr.id to c.brandId]?.get(0) ?: 0L
                    c.measure == "memo_count_brand" -> memoTarget[sr.id to c.brandId]?.get(0) ?: 0L
                    c.measure == "sales_volume_category" -> categoryTarget[sr.id to c.category]?.get(0) ?: 0L
                    else -> cprTarget(sr.routes, routeCprTarget, routeCalls)
                }
                val t = target.coerceIn(0L, KpiPayout.MAX_QUANTITY)
                val a = actual.coerceIn(0L, KpiPayout.MAX_QUANTITY)
                val result = KpiPayout.compute(
                    KpiPayout.Input(t, a, amount, c.thresholdBp ?: plan.thresholdBp, c.capBp ?: plan.capBp, days.period, days.elapsed, c.measure != "cpr", KpiPayout.Display.fromWire(c.display)),
                )
                KpiPayoutCell(c, t, a, amount, result)
            }
            KpiPayoutRow(sr.id, z.wing, z.division, z.territoryCode, z.territory, z.code, z.name, sr.username, sr.fullname, days, cells)
        }.sortedWith(compareBy({ it.wing }, { it.division }, { it.territory }, { it.zone }, { it.username }))
        KpiPayoutSheet(plan, components, node.ref, today, through, calendarDays, rows)
    }

    /** The node of the report: one node, or the union of several of one level ([nodeIds], the multi-select of the page). Every one must be inside the reach. */
    private fun area(h: org.jdbi.v3.core.Handle, reach: Reach, level: String?, nodeId: Long?, nodeIds: List<Long>): ScopedNode {
        // A house is its zones (`app.zone.house_id`), those the reach has.
        if (level == "house" && (nodeIds.isNotEmpty() || nodeId != null)) {
            val ids = nodeIds.ifEmpty { listOf(nodeId!!) }
            val byHouse = h.createQuery("SELECT house_id, id FROM app.zone WHERE house_id = ANY(:h)").bindArray("h", Long::class.javaObjectType, ids)
                .map { rs, _ -> rs.getLong(1) to rs.getLong(2) }.list().filter { reach.national || it.second in reach.zoneIds }.groupBy({ it.first }, { it.second })
            if (ids.any { it !in byHouse }) throw ApiProblem(ProblemCode.ERR_OUT_OF_SCOPE, "node is outside your reach")
            return ScopedNode(NodeRefDto("house", ids.first(), null, null), byHouse.values.flatten())
        }
        if (nodeIds.isEmpty()) return resolveScopedNode(h, reach, level, nodeId, ProblemCode.ERR_OUT_OF_SCOPE)
        val nodes = nodeIds.map { resolveScopedNode(h, reach, level, it, ProblemCode.ERR_OUT_OF_SCOPE) }
        return ScopedNode(nodes.first().ref, nodes.flatMap { it.zones.orEmpty() }.distinct())
    }

    /** The sheet of an engine month: what the KPI engine stored under the current preparation, nothing calculated here. A line the SR does not have (a removed brand) prints zeros. */
    private fun storedSheet(h: org.jdbi.v3.core.Handle, prep: KpiPreparation, reach: Reach, role: Role, brands: List<Long>?, level: String?, nodeId: Long?, nodeIds: List<Long>): KpiPayoutSheet {
        val plan = prep.plan
        if (role == Role.BRAND && !plan.brandVisible) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "the KPI report of this month is not open to brand users")
        val own = brands.orEmpty().toSet()
        val components = plan.ordered().filter { it.active && (role != Role.BRAND || (it.brandId != null && it.brandId in own)) }
        val node = area(h, reach, level, nodeId, nodeIds)
        val last = KpiEngineStore.lastRun(h, prep.id)
        val days = TillDateDays(last?.second ?: 0, prep.daysTotal)
        val scope = when { node.routes != null -> " AND p.route_ids && :ids"; node.zones != null -> " AND p.zone_id = ANY(:ids)"; else -> "" }
        fun <T : org.jdbi.v3.core.statement.Query> scoped(q: T): T { (node.routes ?: node.zones)?.let { q.bindArray("ids", Long::class.javaObjectType, it.toList()) }; return q }
        val cells = HashMap<Long, HashMap<String, KpiPayoutCell>>()
        val byKey = components.associateBy { it.key }
        scoped(h.createQuery(
            "SELECT x.user_id, x.component_key, x.target, x.actual, x.amount_mtk, x.projection_milli, x.raw_bp, x.printed_bp, x.earned_mtk, x.status FROM app.kpi_sr_result x " +
                "JOIN app.kpi_prepared_sr p ON p.preparation_id = x.preparation_id AND p.user_id = x.user_id WHERE x.preparation_id = :p$scope",
        ).bind("p", prep.id)).map { rs, _ ->
            val c = byKey[rs.getString(2)]
            if (c != null) {
                val projection = rs.getLong(6).takeIf { !rs.wasNull() }
                val r = KpiPayout.Result(projection, rs.getLong(7), rs.getLong(8), rs.getLong(9), KpiPayout.Status.entries.first { s -> s.wire == rs.getString(10) })
                cells.getOrPut(rs.getLong(1)) { HashMap() }[c.key] = KpiPayoutCell(c, rs.getLong(3), rs.getLong(4), rs.getLong(5), r)
            }
        }.list()
        val rows = scoped(h.createQuery(
            """
            SELECT p.user_id, w.name, d.name, t.code, t.name, z.code, z.name, u.username, u.full_name
              FROM app.kpi_prepared_sr p JOIN app.app_user u ON u.id = p.user_id JOIN app.zone z ON z.id = p.zone_id JOIN app.territory t ON t.id = p.territory_id
              JOIN app.division d ON d.id = t.division_id JOIN app.wing w ON w.id = d.wing_id WHERE p.preparation_id = :p$scope
            """,
        ).bind("p", prep.id)).map { rs, _ ->
            val id = rs.getLong(1)
            KpiPayoutRow(id, rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9), days, components.map { c ->
                cells[id]?.get(c.key) ?: KpiPayoutCell(c, 0L, 0L, 0L, KpiPayout.Result(if (c.measure == "cpr") null else 0L, 0L, 0L, 0L, KpiPayout.Status.NO_AMOUNT))
            })
        }.list().sortedWith(compareBy({ it.wing }, { it.division }, { it.territory }, { it.zone }, { it.username }))
        return KpiPayoutSheet(plan, components, node.ref, today(), last?.first, days, rows)
    }

    /**
     * One SR's month line by line, removed brands included: target, actual, days, projection, achievement, amount, bonus and the reason of the territory decision, as stored.
     * Only for an engine month; an SR outside the caller's reach is answered like one that does not exist.
     */
    fun explain(reach: Reach, role: Role, monthRaw: String?, userId: Long): JsonObject = db.readJdbi.withHandle<JsonObject, Exception> { h ->
        val month = KpiPlans.month(monthRaw, "query.month")
        fun missing() = ApiProblem(ProblemCode.ERR_NOT_FOUND, "no KPI result of this SR for ${YearMonth.from(month)}")
        if (role == Role.BRAND) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "the lines of one SR are not open to brand users")
        val prep = KpiEngineStore.current(h, month) ?: throw missing()
        val node = resolveScopedNode(h, reach, null, null, ProblemCode.ERR_OUT_OF_SCOPE)
        class Who(val zoneId: Long, val territoryId: Long, val routes: List<Long>, val previousCpr: Int?, val username: String, val name: String, val zone: String, val territory: String)
        val who = h.createQuery(
            "SELECT p.zone_id, p.territory_id, p.route_ids, p.previous_cpr_bp, u.username, u.full_name, z.name, t.name FROM app.kpi_prepared_sr p JOIN app.app_user u ON u.id = p.user_id " +
                "JOIN app.zone z ON z.id = p.zone_id JOIN app.territory t ON t.id = p.territory_id WHERE p.preparation_id = :p AND p.user_id = :u",
        ).bind("p", prep.id).bind("u", userId).map { rs, _ ->
            @Suppress("UNCHECKED_CAST")
            Who(rs.getLong(1), rs.getLong(2), (rs.getArray(3).array as Array<Long>).toList(), rs.getInt(4).takeIf { !rs.wasNull() }, rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8))
        }.findOne().orElse(null) ?: throw missing()
        val routes = node.routes; val zones = node.zones
        if (routes != null && who.routes.none { it in routes }) throw missing()
        if (routes == null && zones != null && who.zoneId !in zones) throw missing()
        val last = KpiEngineStore.lastRun(h, prep.id)
        val stored = h.createQuery("SELECT to_jsonb(x)::text FROM app.kpi_sr_result x WHERE preparation_id = :p AND user_id = :u").bind("p", prep.id).bind("u", userId).mapTo(String::class.java).list()
            .map { kotlinx.serialization.json.Json.parseToJsonElement(it) as JsonObject }.associateBy { (it.getValue("component_key") as JsonPrimitive).content }
        val decisions = h.createQuery("SELECT component_key, previous_sales, reason FROM app.kpi_territory_decision WHERE preparation_id = :p AND territory_id = :t").bind("p", prep.id).bind("t", who.territoryId)
            .map { rs, _ -> rs.getString(1) to (rs.getLong(2) to rs.getString(3)) }.list().toMap()
        buildJsonObject {
            put("month", YearMonth.from(month).toString()); put("name", prep.plan.name); put("sr_user_id", userId); put("username", who.username); put("fullname", who.name); put("zone", who.zone); put("territory", who.territory)
            put("version", prep.version); put("prepared_at", prep.preparedAt.wire()); put("closed_at", prep.closedAt?.wire()?.let { JsonPrimitive(it) } ?: JsonNull)
            put("through_date", last?.first?.let { JsonPrimitive(it.toString()) } ?: JsonNull); put("days_total", prep.daysTotal); put("days_elapsed", last?.second ?: 0)
            put("previous_cpr_bp", who.previousCpr?.let { JsonPrimitive(it) } ?: JsonNull)
            put("lines", buildJsonArray {
                prep.plan.ordered().filter { it.active }.forEach { c ->
                    val x = stored[c.key]; val d = decisions[c.key]
                    fun figure(k: String) = x?.get(k) ?: JsonPrimitive(0)
                    add(buildJsonObject {
                        put("key", c.key); put("section", c.section); put("label_en", c.labelEn); put("label_bn", c.labelBn?.let { JsonPrimitive(it) } ?: JsonNull)
                        put("reason", d?.second ?: if (x == null) "no_calls" else "eligible"); put("previous_sales", d?.first?.let { JsonPrimitive(it) } ?: JsonNull)
                        put("target", figure("target")); put("actual", figure("actual")); put("projection_milli", x?.get("projection_milli") ?: JsonNull); put("raw_bp", figure("raw_bp")); put("printed_bp", figure("printed_bp"))
                        put("amount_mtk", figure("amount_mtk")); put("bonus_mtk", figure("bonus_mtk")); put("earned_mtk", figure("earned_mtk")); put("status", x?.get("status") ?: JsonPrimitive("no_amount"))
                        put("threshold_bp", c.thresholdBp ?: prep.plan.thresholdBp); put("cap_bp", c.capBp ?: prep.plan.capBp)
                    })
                }
            })
        }
    }

    /** The preparations and run requests of a KPI month. */
    fun runs(monthRaw: String?): JsonObject { val month = KpiPlans.month(monthRaw, "path.month"); return db.jdbi.withHandle<JsonObject, Exception> { h -> KpiEngineStore.runs(h, month) } }

    /** "Run preparation again" for a KPI month; the worker does it within a minute or two. */
    fun requestRun(actor: AronPrincipal, monthRaw: String?, body: JsonObject, requestId: String?): JsonObject {
        val month = KpiPlans.month(monthRaw, "path.month")
        body.keys.firstOrNull { it != "request_uuid" && it != "reason" }?.let { KpiPlans.bad("body.$it", "unknown_member") }
        fun str(k: String) = (body[k] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim() ?: KpiPlans.bad("body.$k", "required")
        val uuid = runCatching { java.util.UUID.fromString(str("request_uuid")) }.getOrNull() ?: KpiPlans.bad("body.request_uuid")
        val reason = str("reason").also { if (it.length !in 10..500 || it.any(Char::isISOControl)) KpiPlans.bad("body.reason", "length") }
        if (month.isAfter(today())) KpiPlans.bad("path.month", "in_the_future")
        return KpiEngineStore.request(db, actor, month, uuid, reason, requestId)
    }

    /** The SR's CPR target: the route targets weighted by scheduled outlets, half up to 1 bp; the plain mean when nothing is scheduled yet; 0 when no route has one. */
    private fun cprTarget(routes: List<Long>, targets: Map<Long, Long>, calls: Map<Long, LongArray>): Long {
        val with = routes.filter { it in targets }
        if (with.isEmpty()) return 0L
        val weight = with.sumOf { calls[it]?.get(1) ?: 0L }
        return if (weight > 0L) Percent.whole(with.sumOf { targets.getValue(it) * (calls[it]?.get(1) ?: 0L) }, weight * 100L) ?: 0L
        else Percent.whole(with.sumOf { targets.getValue(it) }, with.size * 100L) ?: 0L
    }

    /** The report as JSON: the header (sections and components) and at most [limit] SR rows; `row_count` is the whole count. Integers only. */
    fun report(reach: Reach, role: Role, brands: List<Long>?, monthRaw: String?, level: String?, nodeId: Long?, limit: Int = DEFAULT_ROWS, nodeIds: List<Long> = emptyList()): JsonObject {
        val s = sheet(reach, role, brands, monthRaw, level, nodeId, nodeIds)
        return buildJsonObject {
            put("month", YearMonth.from(s.plan.month).toString()); put("name", s.plan.name); put("file_name", s.fileName())
            put("node", buildJsonObject { put("type", s.node.type); put("id", s.node.id); put("name", s.node.name?.let { JsonPrimitive(it) } ?: JsonNull) })
            put("projection_basis", s.plan.basis); put("include_today", s.plan.includeToday); put("threshold_bp", s.plan.thresholdBp); put("cap_bp", s.plan.capBp)
            put("through_date", s.throughDate?.let { JsonPrimitive(it.toString()) } ?: JsonNull); put("days_total", s.days.period); put("days_elapsed", s.days.elapsed); put("final", s.isFinal)
            put("sections", buildJsonArray {
                KpiPlans.SECTIONS.forEach { key ->
                    val cs = s.components.filter { it.section == key }
                    if (cs.isNotEmpty()) add(buildJsonObject {
                        put("key", key); put("label", KpiPlans.SECTION_LABEL.getValue(key))
                        put("components", buildJsonArray { cs.forEach { c -> add(buildJsonObject { put("key", c.key); put("label_en", c.labelEn); put("label_bn", c.labelBn?.let { JsonPrimitive(it) } ?: JsonNull) }) } })
                    })
                }
            })
            put("row_count", s.rows.size); put("truncated", s.rows.size > limit)
            put("total_amount_mtk", s.rows.sumOf { it.totalAmountMtk }); put("total_earned_mtk", s.rows.sumOf { it.totalEarnedMtk })
            put("rows", buildJsonArray {
                s.rows.take(limit).forEach { r ->
                    add(buildJsonObject {
                        put("sr_user_id", r.srUserId); put("wing", r.wing); put("division", r.division); put("territory_code", r.territoryCode); put("territory", r.territory)
                        put("zone_code", r.zoneCode); put("zone", r.zone); put("username", r.username); put("fullname", r.fullname)
                        put("days_total", r.days.period); put("days_elapsed", r.days.elapsed)
                        put("total_amount_mtk", r.totalAmountMtk); put("total_earned_mtk", r.totalEarnedMtk)
                        put("achievement_bp", KpiPayout.achievementBp(r.totalEarnedMtk, r.totalAmountMtk)?.let { JsonPrimitive(it) } ?: JsonNull)
                        put("components", buildJsonArray {
                            r.cells.forEach { c ->
                                add(buildJsonObject {
                                    put("key", c.component.key); put("target", c.target); put("actual", c.actual)
                                    put("projection_milli", c.result.projectionMilli?.let { JsonPrimitive(it) } ?: JsonNull)
                                    put("raw_bp", c.result.rawBp); put("printed_bp", c.result.printedBp); put("amount_mtk", c.amountMtk); put("earned_mtk", c.result.earnedMtk)
                                    put("status", c.result.status.wire)
                                })
                            }
                        })
                    })
                }
            })
        }
    }

    /** The report as the workbook the current portal exports ([KpiPayoutXlsx]): file name and bytes, every SR row of the node. */
    fun workbook(reach: Reach, role: Role, brands: List<Long>?, monthRaw: String?, level: String?, nodeId: Long?, nodeIds: List<Long> = emptyList()): Pair<String, ByteArray> {
        val s = sheet(reach, role, brands, monthRaw, level, nodeId, nodeIds)
        return s.fileName() to KpiPayoutXlsx.bytes(s)
    }

    companion object {
        const val DEFAULT_ROWS = 200
        const val MAX_ROWS = 2_000
    }
}
