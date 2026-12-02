package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AuthGuardDeps
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.Reach
import com.aktcl.aron.backend.platform.ReachResolver
import com.aktcl.aron.backend.platform.authenticated
import com.aktcl.aron.backend.platform.principal
import com.aktcl.aron.backend.platform.wire
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import com.aktcl.aron.rules.BusinessDate
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.datetime.toJavaLocalDate
import kotlinx.serialization.Serializable
import org.jdbi.v3.core.Handle
import java.time.Duration
import java.time.LocalDate
import java.time.OffsetDateTime

@Serializable
data class TeamDayRow(
    val user_id: Long, val full_name: String, val route_id: Long, val route_name: String?, val state: String, val visited: Int, val target_outlets: Int,
    val successful_calls: Int, val net_mtk: Long, val last_sync_at: String?,
)

/** Contract `AppHome`. `targets` stays null: target programmes are deferred (docs/27). */
@Serializable
data class AppHome(val as_of: String, val business_date: String, val node: NodeRefDto, val kpis: DashboardKpis, val team: List<TeamDayRow>, val targets: String? = null)

@Serializable
data class LastFix(val lat: Double, val lng: Double, val accuracy_m: Double?, val at: String, val source: String, val age_min: Int)

@Serializable
data class TeamLocation(
    val user_id: Long, val full_name: String, val route_ids: List<Long>, val last_fix: LastFix?,
    /** tso-manual B3 (contract 1.10.0, D-TSO-MAN-34, PER-17): the user's mock-location fixes of the business date (the anti-spoofing chip). */
    val mock_fixes_today: Int = 0,
)

@Serializable
data class TeamLocationList(val as_of: String, val items: List<TeamLocation>)

@Serializable
data class TeamStockSku(val sku_id: Long, val base_unit: String, val issued_qty_base: Long, val sold_qty_base: Long, val returned_qty_base: Long, val current_qty_base: Long)

/**
 * One SR of the team. Contract 1.11.0 (D-AMO-MAN-09, 40): every SR of the zone on the date is listed, also one with no stock rows
 * (`by_sku` empty); `route_names` in route order, `total_outlets` = active outlets on those routes, `phone` in clear only for an AMO
 * reading the SRs of their own zone, else null.
 */
@Serializable
data class TeamStockItem(
    val user_id: Long, val full_name: String, val by_sku: List<TeamStockSku>,
    val route_names: List<String> = emptyList(), val total_outlets: Int = 0, val phone: String? = null,
)

@Serializable
data class TeamStockList(val as_of: String, val business_date: String, val items: List<TeamStockItem>)

/** App home and team stock for AMO, TSO and the web roles (+ `GET /team/locations`, F-API-023; backend:sync's duplicate was dropped); the reach comes from the token, `zone_id` only narrows (403 outside). */
class TeamService(private val db: Database, private val dashboards: DashboardService, private val clock: AronClock = AronClock.SYSTEM) {

    /** Zones the call may read: the reach, narrowed by [zoneId]. null = every zone. Outside the reach, or unknown, is 403. */
    private fun zones(h: Handle, reach: Reach, zoneId: Long?): List<Long>? {
        if (zoneId == null) return if (reach.national) null else reach.zoneIds.toList().ifEmpty { listOf(-1L) }
        val known = h.createQuery("SELECT count(*) FROM dw.dim_geo WHERE zone_id = :z").bind("z", zoneId).mapTo(Long::class.java).one() > 0
        if (!known || (!reach.national && zoneId !in reach.zoneIds)) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "zone is outside your reach")
        return listOf(zoneId)
    }

    private fun clause(z: List<Long>?, col: String) = if (z == null) "true" else "$col = ANY(:zones)"
    private fun bindZones(q: org.jdbi.v3.core.statement.Query, z: List<Long>?) = q.also { if (z != null) it.bindArray("zones", Long::class.javaObjectType, z) }

    /**
     * An SR's home strip: the same KPI definitions over the route-days of the SR's own routes, so the phone's local strip equals it after sync
     * (docs/24 s12.4); since V0274 the geo % counts completed calls only (vendor rule) while the phone's local strip may still count all visits: follow-up for the Android lane. Zone and territory callers get the dashboard rollup of their reach.
     */
    private fun routeHome(reach: Reach, date: LocalDate): AppHome = db.readJdbi.withHandle<AppHome, Exception> { h ->
        val ids = reach.routeIds.toList().ifEmpty { listOf(-1L) }
        val row = h.createQuery(
            """
            SELECT g.route_id, g.route_name, g.route_code, a.day_state, a.planned, a.exception_approved, a.target_outlets, a.visited_outlets, a.successful_calls, a.visits,
                   a.completed_calls, a.completed_geo_valid_calls, a.force_sale_visits, a.mock_visits, a.suspicious_visits, a.active_memo_count, a.gross_mtk, a.net_mtk, a.updated_at
              FROM dw.agg_daily_route a JOIN dw.dim_geo g ON g.route_id = a.route_id WHERE a.business_date = :d AND a.route_id = ANY(:r) ORDER BY g.route_code
            """,
        ).bind("d", date).bindArray("r", Long::class.javaObjectType, ids).map { rs, _ -> rs.toRow() }.list()
        val target = row.filter { it.planned && !it.excused }
        val tr = target.size.toLong(); val lr = target.count { it.state != "not_started" }.toLong(); val sr = target.count { it.state == "sales_submitted" || it.state == "final_submitted" }.toLong()
        val tout = target.sumOf { it.targetOutlets.toLong() }; val sc = row.sumOf { it.calls.toLong() }; val vis = row.sumOf { it.visits.toLong() }; val cc = row.sumOf { it.completedCalls.toLong() }
        val k = DashboardKpis(
            tr.toInt(), lr.toInt(), pct(lr, tr), sr.toInt(), pct(sr, lr), pct(sr, tr), tout.toInt(), row.sumOf { it.visited }, sc.toInt(), pct(sc, tout), row.sumOf { it.memos },
            row.sumOf { it.gross }, row.sumOf { it.net }, pct(row.sumOf { it.geoValid.toLong() }, cc), pct(row.sumOf { it.force.toLong() }, vis), row.sumOf { it.mock }, row.sumOf { it.susp },
        )
        val first = row.firstOrNull()
        val asOf = row.maxOfOrNull { it.updatedAt } ?: clock.now()
        AppHome(asOf.wire(), date.toString(), NodeRefDto("route", first?.routeId ?: 0, first?.code, first?.name), k, team = emptyList())
    }

    private class RouteRow(
        val routeId: Long, val name: String, val code: String, val state: String, val planned: Boolean, val excused: Boolean, val targetOutlets: Int, val visited: Int, val calls: Int, val visits: Int,
        val completedCalls: Int, val geoValid: Int, val force: Int, val mock: Int, val susp: Int, val memos: Int, val gross: Long, val net: Long, val updatedAt: java.time.Instant,
    )

    private fun java.sql.ResultSet.toRow() = RouteRow(
        getLong("route_id"), getString("route_name"), getString("route_code"), getString("day_state"), getBoolean("planned"), getBoolean("exception_approved"), getInt("target_outlets"), getInt("visited_outlets"),
        getInt("successful_calls"), getInt("visits"), getInt("completed_calls"), getInt("completed_geo_valid_calls"), getInt("force_sale_visits"), getInt("mock_visits"), getInt("suspicious_visits"), getInt("active_memo_count"),
        getLong("gross_mtk"), getLong("net_mtk"), getObject("updated_at", OffsetDateTime::class.java).toInstant(),
    )

    fun home(reach: Reach, date: LocalDate): AppHome {
        if (reach.ownRecordsOnly) return routeHome(reach, date)
        val s = dashboards.summary(reach, null, null, date, date)
        val team = db.readJdbi.withHandle<List<TeamDayRow>, Exception> { h ->
            val z = zones(h, reach, null)
            bindZones(
                h.createQuery(
                    """
                    SELECT u.id AS uid, u.full_name, a.route_id, g.route_name, a.day_state, a.visited_outlets, a.target_outlets, a.successful_calls, a.net_mtk, rd.last_batch_at
                      FROM dw.agg_daily_route a JOIN dw.dim_geo g ON g.route_id = a.route_id JOIN app.route_day rd ON rd.route_id = a.route_id AND rd.business_date = a.business_date
                      JOIN app.app_user u ON u.id = coalesce(rd.acting_user_id, rd.assigned_user_id)
                     WHERE a.business_date = :d AND a.planned AND ${clause(z, "a.zone_id")} ORDER BY g.route_code LIMIT 200
                    """,
                ).bind("d", date), z,
            ).map { rs, _ ->
                TeamDayRow(rs.getLong("uid"), rs.getString("full_name"), rs.getLong("route_id"), rs.getString("route_name"), rs.getString("day_state"), rs.getInt("visited_outlets"),
                    rs.getInt("target_outlets"), rs.getInt("successful_calls"), rs.getLong("net_mtk"), rs.getObject("last_batch_at", OffsetDateTime::class.java)?.toInstant()?.wire())
            }.list()
        }
        return AppHome(s.as_of, date.toString(), s.node, s.kpis, team)
    }

    fun locations(reach: Reach, zoneId: Long?, date: LocalDate): TeamLocationList {
        val now = clock.now()
        val items = db.readJdbi.withHandle<List<TeamLocation>, Exception> { h ->
            val z = zones(h, reach, zoneId)
            // The newest usable (non-mock) fix of the business date per SR, from check-in/out, visits and breadcrumbs the phone has synced.
            bindZones(
                h.createQuery(
                    """
                    WITH team AS (SELECT u.id AS uid, u.full_name, array_agg(DISTINCT rd.route_id ORDER BY rd.route_id) AS routes
                                    FROM app.route_day rd JOIN dw.dim_geo g ON g.route_id = rd.route_id JOIN app.app_user u ON u.id = coalesce(rd.acting_user_id, rd.assigned_user_id)
                                   WHERE rd.business_date = :d AND ${clause(z, "g.zone_id")} GROUP BY u.id, u.full_name),
                    fixes AS (
                      SELECT user_id, fix_lat AS lat, fix_lng AS lng, fix_accuracy_m AS acc, captured_at, kind AS source FROM app.attendance_event
                        WHERE business_date = :d AND voided_at IS NULL AND closed_by = 'rep' AND fix_lat IS NOT NULL AND coalesce(fix_is_mock, false) = false
                      UNION ALL SELECT user_id, fix_lat, fix_lng, fix_accuracy_m, opened_at, 'visit' FROM app.visit
                        WHERE business_date = :d AND voided_at IS NULL AND fix_lat IS NOT NULL AND coalesce(fix_is_mock, false) = false
                      UNION ALL SELECT user_id, fix_lat, fix_lng, fix_accuracy_m, captured_at, 'breadcrumb' FROM app.geo_breadcrumb
                        WHERE business_date = :d AND voided_at IS NULL AND fix_lat IS NOT NULL AND coalesce(fix_is_mock, false) = false),
                    last AS (SELECT DISTINCT ON (user_id) * FROM fixes WHERE user_id IN (SELECT uid FROM team) ORDER BY user_id, captured_at DESC),
                    -- tso-manual B3 (PER-17): the same three sources, the fixes flagged as mock locations (never a last_fix).
                    mock AS (SELECT user_id, count(*) AS n FROM (
                      SELECT user_id FROM app.attendance_event WHERE business_date = :d AND voided_at IS NULL AND closed_by = 'rep' AND fix_is_mock
                      UNION ALL SELECT user_id FROM app.visit WHERE business_date = :d AND voided_at IS NULL AND fix_is_mock
                      UNION ALL SELECT user_id FROM app.geo_breadcrumb WHERE business_date = :d AND voided_at IS NULL AND fix_is_mock) m
                      WHERE user_id IN (SELECT uid FROM team) GROUP BY user_id)
                    SELECT t.uid, t.full_name, t.routes, l.lat, l.lng, l.acc, l.captured_at, l.source, coalesce(mk.n, 0) AS mock_fixes
                      FROM team t LEFT JOIN last l ON l.user_id = t.uid LEFT JOIN mock mk ON mk.user_id = t.uid ORDER BY t.full_name, t.uid
                    """,
                ).bind("d", date), z,
            ).map { rs, _ ->
                val at = rs.getObject("captured_at", OffsetDateTime::class.java)?.toInstant()
                TeamLocation(
                    rs.getLong("uid"), rs.getString("full_name"), (rs.getArray("routes").array as Array<*>).map { (it as Number).toLong() },
                    at?.let { LastFix(rs.getDouble("lat"), rs.getDouble("lng"), rs.getObject("acc") as Double?, it.wire(), rs.getString("source"), Duration.between(it, now).toMinutes().coerceAtLeast(0).toInt()) },
                    rs.getLong("mock_fixes").coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                )
            }.list()
        }
        return TeamLocationList(now.wire(), items)
    }

    fun stock(reach: Reach, zoneId: Long?, date: LocalDate, role: Role? = null): TeamStockList {
        val rows = db.readJdbi.withHandle<List<TeamStockItem>, Exception> { h ->
            val z = zones(h, reach, zoneId)
            // D-AMO-MAN-09: phones in clear only for an AMO reading exactly their OWN home zone (an AMO scoped wider, or to several zones, gets null).
            val phonesInClear = role == Role.AMO && !reach.national && z != null && z.size == 1 &&
                h.createQuery("SELECT home_zone_id FROM app.app_user WHERE id = :u").bind("u", reach.userId).mapTo(Long::class.javaObjectType).findOne().orElse(null) == z[0]
            // current = issued - sold - free (promo, DRP reward, sample lines leave the bag too) - returned, plus signed adjustments and minus damaged and short stock.
            val flat = bindZones(
                h.createQuery(
                    """
                    SELECT u.id AS uid, u.full_name, p.sku_id, p.base_unit, sum(a.issued_qty_base) iss, sum(a.sold_qty_base) sold, sum(a.returned_qty_base) ret,
                           sum(a.issued_qty_base - a.sold_qty_base - a.free_qty_base - a.returned_qty_base + coalesce(mv.adj, 0)) cur
                      FROM dw.agg_daily_route_sku a JOIN dw.dim_geo g ON g.route_id = a.route_id JOIN dw.dim_product p ON p.sku_id = a.sku_id
                      LEFT JOIN (SELECT route_id, sku_id, sum(CASE kind WHEN 'adjustment' THEN qty_base WHEN 'damaged' THEN -qty_base WHEN 'short' THEN -qty_base ELSE 0 END) AS adj
                                   FROM app.stock_movement WHERE business_date = :d AND voided_at IS NULL GROUP BY 1, 2) mv ON mv.route_id = a.route_id AND mv.sku_id = a.sku_id
                      JOIN app.route_day rd ON rd.route_id = a.route_id AND rd.business_date = a.business_date
                      JOIN app.app_user u ON u.id = coalesce(rd.acting_user_id, rd.assigned_user_id)
                     WHERE a.business_date = :d AND ${clause(z, "g.zone_id")} GROUP BY u.id, u.full_name, p.sku_id, p.base_unit ORDER BY u.full_name, u.id, p.sku_id
                    """,
                ).bind("d", date), z,
            ).map { rs, _ -> Triple(rs.getLong("uid") to rs.getString("full_name"), rs.getLong("sku_id"), listOf(rs.getString("base_unit"), rs.getLong("iss"), rs.getLong("sold"), rs.getLong("ret"), rs.getLong("cur"))) }.list()
            val bySr = flat.groupBy { it.first.first }
            // The roster: every active SR with an assignment valid on the date, or the day's own assignee, on an active SR route of the reach (a vacant route has none).
            val roster = bindZones(
                h.createQuery(
                    """
                    WITH rr AS (
                      SELECT ra.user_id AS uid, ra.route_id FROM app.route_assignment ra JOIN app.route r ON r.id = ra.route_id AND r.status = 'active' AND r.kind = 'sr'
                       WHERE ra.valid_from <= :d AND (ra.valid_to IS NULL OR ra.valid_to > :d) AND ${clause(z, "r.zone_id")}
                      UNION
                      SELECT coalesce(rd.acting_user_id, rd.assigned_user_id), rd.route_id FROM app.route_day rd JOIN app.route r ON r.id = rd.route_id AND r.kind = 'sr'
                       WHERE rd.business_date = :d AND coalesce(rd.acting_user_id, rd.assigned_user_id) IS NOT NULL AND ${clause(z, "r.zone_id")}),
                    oc AS (SELECT o.route_id, count(*) AS n FROM app.outlet o WHERE o.status = 'active' AND o.route_id IN (SELECT route_id FROM rr) GROUP BY o.route_id)
                    SELECT u.id AS uid, u.full_name, u.phone, array_agg(r.name ORDER BY r.sequence_no NULLS LAST, r.code) AS route_names, coalesce(sum(oc.n), 0)::int AS outlets
                      FROM rr JOIN app.app_user u ON u.id = rr.uid AND u.role = 'SR' AND u.status = 'active' JOIN app.route r ON r.id = rr.route_id LEFT JOIN oc ON oc.route_id = rr.route_id
                     GROUP BY u.id, u.full_name, u.phone ORDER BY u.full_name, u.id
                    """,
                ).bind("d", date), z,
            ).map { rs, _ ->
                TeamStockItem(
                    rs.getLong("uid"), rs.getString("full_name"), emptyList(), (rs.getArray("route_names").array as Array<*>).map { it.toString() }, rs.getInt("outlets"),
                    // D-AMO-MAN-09: an AMO reads the phones of the SRs of their own zone (the reach is the token's zone); everyone else gets null.
                    if (phonesInClear) rs.getString("phone") else null,
                )
            }.list()
            fun skus(uid: Long) = bySr[uid].orEmpty().map { (_, sku, v) -> TeamStockSku(sku, v[0] as String, v[1] as Long, v[2] as Long, v[3] as Long, v[4] as Long) }
            val listed = roster.map { it.user_id }.toSet()
            // A user with stock rows but no roster line (stood in on the day only, or no longer an active SR) keeps the older row shape.
            (roster.map { it.copy(by_sku = skus(it.user_id)) } +
                bySr.filterKeys { it !in listed }.map { (uid, sk) -> TeamStockItem(uid, sk.first().first.second, skus(uid)) })
                .sortedWith(compareBy({ it.full_name }, { it.user_id }))
        }
        return TeamStockList(clock.now().wire(), date.toString(), rows)
    }
}

class AppTeamDeps(val service: TeamService, val reach: ReachResolver, val guard: AuthGuardDeps, val clock: AronClock = AronClock.SYSTEM)

private val TEAM_ROLES = Role.entries.toSet() - Role.SR - Role.SUPPORT
/** The SR reads its own strip; stock and the team list are for supervisors. */
private val HOME_ROLES = TEAM_ROLES + Role.SR

private fun ApplicationCall.dateParam(name: String, today: LocalDate, required: Boolean = false): LocalDate {
    val raw = request.queryParameters[name] ?: if (required) throw ApiProblem(ProblemCode.ERR_VALIDATION, "$name is required", errors = listOf(FieldError("query.$name", "required"))) else return today
    return runCatching { LocalDate.parse(raw) }.getOrNull() ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "bad $name", errors = listOf(FieldError("query.$name", "invalid_value")))
}

private fun ApplicationCall.zoneParam(): Long? = request.queryParameters["zone_id"]?.let {
    it.toLongOrNull()?.takeIf { v -> v >= 1 } ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "bad zone_id", errors = listOf(FieldError("query.zone_id", "invalid_value")))
}

fun Route.appTeamRoutes(d: AppTeamDeps) {
    authenticated(d.guard) {
        get("/app/home") {
            val p = call.principal
            if (p.role !in HOME_ROLES) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "app home is not available to this role")
            val today = BusinessDate.of(d.clock.now().toEpochMilli()).toJavaLocalDate()
            call.respond(d.service.home(d.reach.reach(p.userId, p.role, p.scopeVersion, today), call.dateParam("business_date", today)))
        }
        get("/team/locations") {
            val p = call.principal
            if (p.role !in TEAM_ROLES) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "the team map is not available to this role")
            val today = BusinessDate.of(d.clock.now().toEpochMilli()).toJavaLocalDate()
            call.respond(d.service.locations(d.reach.reach(p.userId, p.role, p.scopeVersion, today), call.zoneParam(), call.dateParam("business_date", today)))
        }
        get("/team/stock") {
            val p = call.principal
            if (p.role !in TEAM_ROLES) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "team stock is not available to this role")
            val today = BusinessDate.of(d.clock.now().toEpochMilli()).toJavaLocalDate()
            call.respond(d.service.stock(d.reach.reach(p.userId, p.role, p.scopeVersion, today), call.zoneParam(), call.dateParam("business_date", today, required = true), p.role))
        }
    }
}
