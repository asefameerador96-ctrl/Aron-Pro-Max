package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AuditLog
import com.aktcl.aron.backend.platform.AuthGuardDeps
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.ReachResolver
import com.aktcl.aron.backend.platform.ServerConfig
import com.aktcl.aron.backend.platform.WorkingCalendarRepo
import com.aktcl.aron.backend.platform.authenticated
import com.aktcl.aron.backend.platform.principal
import com.aktcl.aron.backend.platform.receiveStrict
import com.aktcl.aron.backend.platform.requestId
import com.aktcl.aron.backend.platform.wire
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import com.aktcl.aron.rules.BusinessDate
import com.aktcl.aron.rules.NodePath
import com.aktcl.aron.rules.Percent
import com.aktcl.aron.rules.Targets
import com.aktcl.aron.rules.TillDateBasis
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Base64
import java.util.UUID

@Serializable
data class DailyTrackingRow(
    val route_id: Long, val route_name: String, val zone_id: Long, val user_id: Long? = null, val user_name: String? = null, val state: String,
    val target_outlets: Int, val visited_outlets: Int, val successful_calls: Int, val active_memo_count: Int, val net_mtk: Long,
    val by_category: List<CategoryVolume> = emptyList(), val tilldate_target_achievement_pct: Double? = null, val bucket: String,
    /** Lead ruling R-W-06 (tso-manual X2): the till-date achievement in basis points, the one figure; the float member is it / 100. */
    val tilldate_target_achievement_bp: Long? = null,
)

@Serializable
data class TrackingBuckets(val ge_100: Int, val from_90: Int, val from_80: Int, val below_80: Int, val exception: Int, val not_logged_in: Int)

@Serializable
data class TrackingComparator(val business_date: String, val as_of_time: String, val buckets: TrackingBuckets)

@Serializable
data class DailyTrackingPage(val as_of: String, val business_date: String, val items: List<DailyTrackingRow>, val next_cursor: String? = null, val comparator: TrackingComparator? = null)

@Serializable
data class TrackingActionRequest(val action_uuid: String, val route_id: Long, val business_date: String, val note: String)

@Serializable
data class TrackingAction(val action_uuid: String, val route_id: Long, val business_date: String, val note: String, val created_by_user_id: Long, val created_at: String, val notified_user_ids: List<Long>)

/**
 * Daily Tracking (F-API-015). The achievement behind the buckets is the call productivity of the route-day: successful calls divided by
 * target outlets (docs/24 s12.4 strike rate). Buckets: >= 100, 90 to < 100, 80 to < 90, < 80, exception (an approved day exception
 * excuses the route), not logged in (planned, state not_started).
 * `tilldate_target_achievement_pct` (tso-manual B2, D-TSO-MAN-05/08) is the route's cigarette STD against its till-date target: A = sold
 * sticks of sale lines, business dates 1st..the tracked date; T' = the sum over the route's cigarette items (variants) of
 * Targets.tillDate(T_item, e, n) on the `cfg.kpi.tilldate_basis.tso` basis (working days at the route's zone); Percent.bp(A, T') printed
 * with two decimals. Null when the route has no cigarette target that month (T' = 0) or n = 0.
 * `tilldate_target_achievement_bp` (lead ruling R-W-06, tso-manual X2) is that Percent.bp itself, from the integers, rounded once;
 * the deprecated float member is the same bp / 100 (exact at two decimals), so the two never disagree.
 */
class DailyTrackingService(private val db: Database, private val config: ServerConfig, private val clock: AronClock = AronClock.SYSTEM) {

    fun page(reach: com.aktcl.aron.backend.platform.Reach, date: LocalDate, level: String?, nodeId: Long?, limit: Int, afterRoute: Long?): DailyTrackingPage {
        val nowDhaka = clock.now().atZone(ZoneId.of("Asia/Dhaka"))
        var comparator: TrackingComparator? = null
        val (items, next) = db.readJdbi.withHandle<Pair<List<DailyTrackingRow>, Long?>, Exception> { h ->
            val node = resolveScopedNode(h, reach, level, nodeId, from = date)
            val login = DashboardSummaries.successfulLoginSql(h)
            val asWas = AsWasSql.probe(h, date)
            val rows = node.bind(
                h.createQuery(
                    """
                    SELECT a.route_id, g.route_name, a.zone_id, u.id AS uid, u.full_name, a.day_state, a.target_outlets, a.visited_outlets, a.successful_calls, a.active_memo_count, a.net_mtk,
                           a.exception_approved, ($login) AS login_ok
                      FROM dw.agg_daily_route a JOIN dw.dim_geo g ON g.route_id = a.route_id
                      LEFT JOIN app.route_day rd ON rd.route_id = a.route_id AND rd.business_date = a.business_date
                      LEFT JOIN app.app_user u ON u.id = coalesce(rd.acting_user_id, rd.assigned_user_id)
                     WHERE a.business_date = :d AND (a.planned OR a.exception_approved) AND ${node.clause("a.zone_id", "a.route_id")} AND (CAST(:after AS bigint) IS NULL OR a.route_id > :after)
                     ORDER BY a.route_id LIMIT :lim
                    """,
                ).bind("d", date).bind("after", afterRoute).bind("lim", limit + 1),
            ).map { rs, _ ->
                val target = rs.getInt("target_outlets"); val calls = rs.getInt("successful_calls"); val state = rs.getString("day_state")
                val achievement = if (target > 0) BigDecimal(calls).multiply(BigDecimal(100)).divide(BigDecimal(target), 2, RoundingMode.HALF_UP) else null
                DailyTrackingRow(
                    rs.getLong("route_id"), rs.getString("route_name"), rs.getLong("zone_id"), rs.getObject("uid") as Long?, rs.getString("full_name"), state, target,
                    rs.getInt("visited_outlets"), calls, rs.getInt("active_memo_count"), rs.getLong("net_mtk"),
                    bucket = bucket(rs.getBoolean("exception_approved"), state, rs.getBoolean("login_ok"), achievement),
                )
            }.list()
            // Same-time-yesterday (F-WEB-038): only for the live Dhaka day; the previous day with route rows in reach, rebuilt from login time and memo commit times.
            // It is the same figure for the whole list, so only the first page carries it.
            if (afterRoute == null && date == nowDhaka.toLocalDate()) comparator = comparator(h, node, date, nowDhaka.toLocalTime().withSecond(0).withNano(0))
            val page = rows.take(limit)
            // Lead ruling R-W-20 (tso-manual X2): the sold quantity of sale lines only, no free or DRP lines (D-TSO-MAN-09), the one
            // sales quantity of every dashboard (DashboardSummary.by_category, the national Sales card); was sold plus free.
            val cats = if (page.isEmpty()) emptyMap() else h.createQuery(
                """
                SELECT a.route_id, p.category_code, p.base_unit, sum(a.sold_qty_base) qty, sum(a.gross_mtk) gross
                  FROM dw.agg_daily_route_sku a ${AsWasSql.product("p", "a.sku_id", "a.business_date", "JOIN", lo = ":d", hi = ":d", plain = asWas.product)}
                 WHERE a.business_date = :d AND a.route_id = ANY(:rids) GROUP BY 1, 2, 3 ORDER BY 1, 2
                """,
            ).bind("d", date).bindArray("rids", Long::class.javaObjectType, page.map { it.route_id })
                .map { rs, _ -> rs.getLong(1) to CategoryVolume(rs.getString(2), rs.getString(3), rs.getLong(4), rs.getLong(5)) }.list().groupBy({ it.first }, { it.second })
            val tillDate = tillDateBp(h, page, date)
            page.map { r ->
                val bp = tillDate[r.route_id]
                r.copy(by_category = cats[r.route_id].orEmpty(), tilldate_target_achievement_bp = bp, tilldate_target_achievement_pct = bp?.let { BigDecimal.valueOf(it, 2).toDouble() })
            } to (if (rows.size > limit) page.last().route_id else null)
        }
        return DailyTrackingPage(clock.now().wire(), date.toString(), items, next?.let { Base64.getUrlEncoder().withoutPadding().encodeToString("r|$it".toByteArray()) }, comparator)
    }

    /**
     * Buckets of the previous business day (the latest earlier date with planned routes in scope, within 7 days) as they stood at [time] Dhaka:
     * a route counts as logged in (successful login: login, download and check-in, each stamp at or before that instant) and its successful calls are the distinct outlets with an
     * active memo committed by then (the same definition as the daily aggregate). Both inputs are immutable timestamps, so the figure is exact
     * apart from a memo voided after that moment, which the facts no longer show as active. Null when there is no earlier day.
     */
    private fun comparator(h: org.jdbi.v3.core.Handle, node: ScopedNode, date: LocalDate, time: LocalTime): TrackingComparator? {
        val prev = node.bind(h.createQuery("SELECT max(business_date) FROM dw.agg_daily_route a WHERE business_date < :d AND business_date >= :d - 7 AND (a.planned OR a.exception_approved) AND ${node.clause("a.zone_id", "a.route_id")}").bind("d", date))
            .mapTo(LocalDate::class.java).findOne().orElse(null) ?: return null
        val cutoff = prev.atTime(time).atZone(ZoneId.of("Asia/Dhaka")).toInstant()
        val loginAt = DashboardSummaries.successfulLoginAtSql(h, "a", "cut")
        val counts = node.bind(
            h.createQuery(
                """
                WITH r AS (
                  SELECT a.route_id, a.exception_approved AS ex, a.target_outlets,
                         ($loginAt) AS logged,
                         (SELECT count(DISTINCT m.outlet_id) FROM dw.fact_memo m WHERE m.business_date = a.business_date AND m.route_id = a.route_id AND m.status = 'active' AND m.line_count > 0 AND m.committed_at <= :cut) AS calls
                    FROM dw.agg_daily_route a WHERE a.business_date = :p AND (a.planned OR a.exception_approved) AND ${node.clause("a.zone_id", "a.route_id")}),
                b AS (SELECT CASE WHEN ex THEN 'exception' WHEN NOT logged THEN 'not_logged_in' WHEN target_outlets <= 0 THEN 'below_80'
                                  WHEN calls * 100 >= target_outlets * 100 THEN 'ge_100' WHEN calls * 100 >= target_outlets * 90 THEN 'from_90'
                                  WHEN calls * 100 >= target_outlets * 80 THEN 'from_80' ELSE 'below_80' END AS bucket FROM r)
                SELECT bucket, count(*)::int FROM b GROUP BY 1
                """,
            ).bind("p", prev).bind("cut", OffsetDateTime.ofInstant(cutoff, java.time.ZoneOffset.UTC)),
        ).map { rs, _ -> rs.getString(1) to rs.getInt(2) }.list().toMap()
        return TrackingComparator(
            prev.toString(), "%02d:%02d".format(time.hour, time.minute),
            TrackingBuckets(counts["ge_100"] ?: 0, counts["from_90"] ?: 0, counts["from_80"] ?: 0, counts["below_80"] ?: 0, counts["exception"] ?: 0, counts["not_logged_in"] ?: 0),
        )
    }

    /**
     * The till-date target achievement of each route on [date] in basis points (see the class comment): cigarette sticks, item till-date
     * rounded once per variant and summed (R-F-01), one Percent.bp rounding, null without a cigarette target, when n = 0 (R-F-15) and when
     * T' = 0. The integer is the figure (R-W-06); the float member is derived from it.
     */
    private fun tillDateBp(h: org.jdbi.v3.core.Handle, rows: List<DailyTrackingRow>, date: LocalDate): Map<Long, Long?> {
        if (rows.isEmpty()) return emptyMap()
        val ids = rows.map { it.route_id }
        val month = java.time.YearMonth.from(date)
        val basis = TillDateBasis.fromWire(runCatching { config.string(TargetAchievementService.BASIS_TSO) }.getOrNull())
        val targets = h.createQuery(
            """
            SELECT t.route_id, p.variant_id, sum(t.qty_base) FROM app.route_monthly_target t JOIN dw.dim_product p ON p.sku_id = t.sku_id
             WHERE t.month = :m AND t.route_id = ANY(:r) AND p.category_code = 'cigarette' GROUP BY 1, 2
            """,
        ).bind("m", month.atDay(1)).bindArray("r", Long::class.javaObjectType, ids).map { rs, _ -> rs.getLong(1) to rs.getLong(3) }.list().groupBy({ it.first }, { it.second })
        val achieved = h.createQuery(
            """
            SELECT a.route_id, sum(a.sold_qty_base) FROM dw.agg_daily_route_sku a JOIN dw.dim_product p ON p.sku_id = a.sku_id
             WHERE a.business_date BETWEEN :f AND :d AND a.route_id = ANY(:r) AND p.category_code = 'cigarette' GROUP BY 1
            """,
        ).bind("f", month.atDay(1)).bind("d", date).bindArray("r", Long::class.javaObjectType, ids).map { rs, _ -> rs.getLong(1) to rs.getLong(2) }.list().toMap()
        val cals = if (basis == TillDateBasis.WORKING_DAYS) WorkingCalendarRepo.load(h, month, clock.now(), config) else null
        val paths = if (cals != null) WorkingCalendarRepo.zonePaths(h, rows.map { it.zone_id }) else emptyMap()
        val ym = kotlinx.datetime.YearMonth(month.year, month.monthValue)
        return rows.associate { row ->
            val items = targets[row.route_id]
            val days = Targets.days(basis, ym, date.toKotlinLocalDate(), cals?.at(paths[row.zone_id] ?: NodePath.GLOBAL))
            val td = if (items == null || days.period == 0) null else items.fold(0L) { s, t -> Math.addExact(s, Targets.tillDate(t, days) ?: 0L) }
            row.route_id to td?.let { Percent.bp((achieved[row.route_id] ?: 0L).coerceAtLeast(0L), it) }
        }
    }

    private fun bucket(exception: Boolean, state: String, loginOk: Boolean, pct: BigDecimal?): String = when {
        exception -> "exception"
        state == "not_started" || !loginOk -> "not_logged_in"
        pct == null -> "below_80"
        pct >= BigDecimal(100) -> "ge_100"
        pct >= BigDecimal(90) -> "from_90"
        pct >= BigDecimal(80) -> "from_80"
        else -> "below_80"
    }

    /** "Take action" note (idempotent by `action_uuid`): allowed from cfg.day.take_action_after (Dhaka) of the business date. */
    fun createAction(p: com.aktcl.aron.backend.platform.AronPrincipal, reach: com.aktcl.aron.backend.platform.Reach, req: TrackingActionRequest, requestId: String?): TrackingAction {
        val id = runCatching { UUID.fromString(req.action_uuid) }.getOrNull()?.takeIf { it.toString() == req.action_uuid }
            ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "bad action_uuid", errors = listOf(FieldError("/action_uuid", "invalid_value")))
        val date = runCatching { LocalDate.parse(req.business_date) }.getOrNull() ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "bad business_date", errors = listOf(FieldError("/business_date", "invalid_value")))
        if (req.note.trim().length < 3 || req.note.length > 500) throw ApiProblem(ProblemCode.ERR_VALIDATION, "note must be 3..500 characters", errors = listOf(FieldError("/note", "out_of_range")))
        return db.jdbi.inTransaction<TrackingAction, Exception> { h ->
            // One writer per action_uuid at a time: two concurrent posts of the same uuid serialise here, the second then replays the first.
            h.execute("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", "tracking_action:" + req.action_uuid)
            // Replay first: the caller's own action under this uuid answers before the reach check, so a retry after the caller's
            // reach changed still gets the stored action (it is their own row, nothing outside their reach is shown). A different
            // body under it is a conflict. Another user's uuid is answered only after the reach check, as before.
            val stored = h.createQuery("SELECT actor_user_id, after, at FROM app.audit_log WHERE entity = 'tracking_action' AND entity_id = :id ORDER BY id LIMIT 1").bind("id", req.action_uuid)
                .map { rs, _ -> Triple(rs.getLong(1), kotlinx.serialization.json.Json.parseToJsonElement(rs.getString(2)).let { it as kotlinx.serialization.json.JsonObject }, rs.getObject(3, OffsetDateTime::class.java).toInstant()) }
                .findOne().orElse(null)
            stored?.takeIf { it.first == p.userId }?.let { (by, after, at) ->
                fun s(k: String) = (after[k] as? kotlinx.serialization.json.JsonPrimitive)?.content
                if (s("route_id") != req.route_id.toString() || s("business_date") != req.business_date || s("note") != req.note) throw ApiProblem(ProblemCode.ERR_CONFLICT, "action_uuid already used for a different action")
                return@inTransaction TrackingAction(req.action_uuid, req.route_id, req.business_date, req.note, by, at.wire(), (after["notified_user_ids"] as kotlinx.serialization.json.JsonArray).map { (it as kotlinx.serialization.json.JsonPrimitive).content.toLong() })
            }
            // A route outside the caller's reach, or unknown, is 403 (no existence leak). The route's zone is read live from app.route (D-REPORTS-NODEASWAS-11), not from dw.dim_geo, which lags a route move by the refresh bound. A route the caller holds by assignment is in reach
            // too, so a route-only TSO acts on the routes its Daily Tracking lists (D-BC-DASH-ROUTE-KEYED-01).
            val geo = h.createQuery("SELECT r.zone_id, z.territory_id FROM app.route r JOIN app.zone z ON z.id = r.zone_id WHERE r.id = :r").bind("r", req.route_id).map { rs, _ -> rs.getLong(1) to rs.getLong(2) }.findOne().orElse(null)
            if (geo == null || !reach.coversRoute(req.route_id, geo.first)) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "route is outside your reach")
            if (stored != null) throw ApiProblem(ProblemCode.ERR_CONFLICT, "action_uuid already used for a different action")
            if (!h.createQuery("SELECT EXISTS (SELECT 1 FROM app.route_day WHERE route_id = :r AND business_date = :d)").bind("r", req.route_id).bind("d", date).mapTo(Boolean::class.java).one())
                throw ApiProblem(ProblemCode.ERR_REQUEST_STATE, "the route has no route-day on that date")
            val after = runCatching { LocalTime.parse(config.string("cfg.day.take_action_after")) }.getOrDefault(LocalTime.of(17, 0))
            val opensAt = date.atTime(after).atZone(ZoneId.of("Asia/Dhaka")).toInstant()
            if (clock.now().isBefore(opensAt)) throw ApiProblem(ProblemCode.ERR_REQUEST_STATE, "take action opens at $after Dhaka time on the business date")
            // The route's TSO and AMO: active users of those roles whose scope covers the route's zone or territory.
            val notified = h.createQuery(
                """
                SELECT DISTINCT s.user_id FROM app.user_scope s JOIN app.app_user u ON u.id = s.user_id
                 WHERE u.role IN ('TSO', 'AMO') AND u.status = 'active' AND s.valid_from <= :d AND (s.valid_to IS NULL OR s.valid_to >= :d)
                   AND ((s.node_type = 'zone' AND s.node_id = :z) OR (s.node_type = 'territory' AND s.node_id = :t)) ORDER BY 1 LIMIT 10
                """,
            ).bind("d", date).bind("z", geo.first).bind("t", geo.second).mapTo(Long::class.java).list()
            val body = buildJsonObject {
                put("route_id", req.route_id); put("business_date", req.business_date); put("note", req.note)
                put("scope", auditScope(reach))
                put("notified_user_ids", buildJsonArray { notified.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
            }
            // The stored row's own timestamp is the action's created_at, so a replay answers with exactly the same value.
            AuditLog.write(h, p, "tracking_action", req.action_uuid, "create", null, body, null, requestId, via = "api")
            val now = h.createQuery("SELECT at FROM app.audit_log WHERE entity = 'tracking_action' AND entity_id = :id ORDER BY id LIMIT 1").bind("id", req.action_uuid)
                .map { rs, _ -> rs.getObject(1, OffsetDateTime::class.java).toInstant() }.one()
            // The FCM nudge to the route's TSO and AMO is the notify module's: it needs `tracking_action.created` in app.domain_event_type
            // (docs/requests/backend-reports-db-indexes-and-events.md); no unregistered event is written meanwhile. `notified_user_ids` names who it will reach.
            TrackingAction(req.action_uuid, req.route_id, req.business_date, req.note, p.userId, now.wire(), notified)
        }
    }
}

class DailyTrackingDeps(val service: DailyTrackingService, val reach: ReachResolver, val guard: AuthGuardDeps, val clock: AronClock = AronClock.SYSTEM)

private val ACTION_ROLES = setOf(Role.TSO, Role.DMO, Role.WM, Role.ADMIN, Role.SUPERADMIN)

fun Route.dailyTrackingRoutes(d: DailyTrackingDeps) {
    authenticated(d.guard) {
        get("/dashboards/daily-tracking") {
            val p = call.principal
            if (p.role !in DASHBOARD_ROLES) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "dashboards are not available to this role")
            val q = call.request.queryParameters
            val today = BusinessDate.of(d.clock.now().toEpochMilli()).toJavaLocalDate()
            val date = q["business_date"]?.let { runCatching { LocalDate.parse(it) }.getOrNull() ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "bad business_date", errors = listOf(FieldError("query.business_date", "invalid_value"))) }
                ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "business_date is required", errors = listOf(FieldError("query.business_date", "required")))
            val limit = q["limit"]?.let { it.toIntOrNull()?.takeIf { v -> v in 1..500 } ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "bad limit", errors = listOf(FieldError("query.limit", "out_of_range"))) } ?: 100
            val nodeId = q["node_id"]?.let { it.toLongOrNull()?.takeIf { v -> v >= 0 } ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "bad node_id", errors = listOf(FieldError("query.node_id", "invalid_value"))) }
            val after = q["cursor"]?.let { c ->
                runCatching { String(Base64.getUrlDecoder().decode(c)).removePrefix("r|").toLong().also { require(String(Base64.getUrlDecoder().decode(c)).startsWith("r|")) } }.getOrNull()
                    ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "bad cursor", errors = listOf(FieldError("query.cursor", "invalid_value")))
            }
            call.respond(d.service.page(d.reach.reach(p.userId, p.role, p.scopeVersion, today), date, q["level"], nodeId, limit, after))
        }
        post("/dashboards/daily-tracking/actions") {
            val p = call.principal
            if (p.role !in ACTION_ROLES) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "taking action is for TSO and above")
            val req = call.receiveStrict(TrackingActionRequest.serializer())
            val today = BusinessDate.of(d.clock.now().toEpochMilli()).toJavaLocalDate()
            call.respond(HttpStatusCode.Created, d.service.createAction(p, d.reach.reach(p.userId, p.role, p.scopeVersion, today), req, call.requestId))
        }
    }
}
