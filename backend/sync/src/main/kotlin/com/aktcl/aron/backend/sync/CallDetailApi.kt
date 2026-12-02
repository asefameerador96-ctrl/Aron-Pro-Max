package com.aktcl.aron.backend.sync

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AuthGuardDeps
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.ReachResolver
import com.aktcl.aron.backend.platform.authenticated
import com.aktcl.aron.backend.platform.principal
import com.aktcl.aron.backend.platform.wire
import com.aktcl.aron.contract.ConfigScopeType
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import com.aktcl.aron.rules.BusinessDate
import com.aktcl.aron.rules.ForceSaleLimit
import com.aktcl.aron.rules.GeoAction
import com.aktcl.aron.rules.GeoVerdict
import com.aktcl.aron.rules.GeoVerdictResult
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.toJavaLocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID

/** Contract `CallDetail` (1.40.0, D-CALLDETAIL-01). */
@Serializable
data class CallDetailDto(
    val visit_uuid: String, val business_date: String, val opened_at: String, val ended_at: String?, val visit_kind: String,
    val outlet_id: Long, val outlet_name: String, val user_id: Long, val user_name: String, val route_id: Long?,
    val outcome_code: String?, val call_declined: Boolean?, val is_zero_sale: Boolean?,
    val geo_verdict: String, val server_verdict: String?, val geo_action: String, val distance_m: Double?, val server_distance_m: Double?,
    val radius_m_used: Int, val location_basis: String, val outlet_location_basis: String?,
    val force_sale: Boolean, val force_reason_code: String?, val force_sale_max_m: Int, val beyond_force_limit: Boolean,
    val fix_lat: Double?, val fix_lng: Double?, val fix_accuracy_m: Double?, val fix_is_mock: Boolean?,
    val connection: JsonObject?, val reason_code_unlisted: Boolean,
)

class CallDetailDeps(val db: Database, val reach: ReachResolver, val guard: AuthGuardDeps, val clock: AronClock = AronClock.SYSTEM)

/** The portal levels that read a call (docs/34 s1). BRAND is not here: a call has no brand dimension (the Sale Position rule); SR has no portal. */
private val CALL_READERS = setOf(Role.AMO, Role.TSO, Role.DMO, Role.WM, Role.NATIONAL, Role.TOP, Role.ANALYST, Role.SUPPORT, Role.ADMIN, Role.SUPERADMIN)

private const val FORCE_KEY = "cfg.geo.force_sale_max_distance_m"

/**
 * `GET /v1/supervisor/calls/{visit_uuid}` (contract getCallDetail, 1.40.0, D-CALLDETAIL-01): one call with its geo facts, the force-sale distance and the outer
 * limit in force on the call's day, and the connection facts of 1.37.0. The call must be inside the caller's reach (zone of its route or outlet, or a covered
 * route; a national role sees all), the same rule as the call photo review; a call outside it and an unknown uuid are the SAME 404, so a reviewer cannot probe
 * for the existence of another territory's call. Nothing in the request widens the reach.
 */
fun Route.callDetailRoutes(d: CallDetailDeps) {
    authenticated(d.guard) {
        get("/supervisor/calls/{visit_uuid}") {
            val raw = call.parameters["visit_uuid"] ?: ""
            val id = runCatching { UUID.fromString(raw) }.getOrNull()?.takeIf { it.toString() == raw.lowercase() }
                ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "invalid visit_uuid", errors = listOf(FieldError("path.visit_uuid", "invalid_value")))
            val p = call.principal
            if (p.role !in CALL_READERS) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "the call detail is not available to this role")
            call.respond(withContext(Dispatchers.IO) { callDetail(d, p.userId, p.role, p.scopeVersion, id) })
        }
    }
}

private fun instantOf(v: Any?): Instant? = when (v) {
    is OffsetDateTime -> v.toInstant()
    is java.sql.Timestamp -> v.toInstant()
    else -> null
}

internal fun callDetail(d: CallDetailDeps, userId: Long, role: Role, scopeVersion: Long, id: UUID): CallDetailDto {
    val today = BusinessDate.of(d.clock.now().toEpochMilli()).toJavaLocalDate()
    val reach = d.reach.reach(userId, role, scopeVersion, today)
    val notFound = ApiProblem(ProblemCode.ERR_NOT_FOUND, "call not found")
    if (!reach.national && reach.zoneIds.isEmpty() && reach.routeIds.isEmpty()) throw notFound
    return d.db.readJdbi.withHandle<CallDetailDto, Exception> { h ->
        val sql = """
            SELECT v.client_uuid::text AS vu, v.business_date, v.opened_at, v.ended_at, v.visit_kind, v.outlet_id, o.name AS outlet_name, o.location_basis AS outlet_basis,
                   v.user_id, u.full_name, v.route_id, v.outcome_code, v.call_declined, v.is_zero_sale, v.verdict, v.server_verdict, v.geo_action, v.distance_m, v.server_distance_m,
                   v.radius_m_used, v.location_basis, v.force_reason_code, v.fix_lat, v.fix_lng, v.fix_accuracy_m, v.fix_is_mock,
                   coalesce(v.reason_code_unlisted, false) AS unlisted, v.call_connection::text AS conn,
                   o.zone_id AS o_zone, z.territory_id, t.division_id, d.wing_id, g.ordinal AS geo_ord, o.route_id AS o_route,
                   (SELECT ordinal FROM app.role_def WHERE role = u.role) AS role_ord
              FROM app.visit v
              JOIN app.outlet o ON o.id = v.outlet_id
              JOIN app.app_user u ON u.id = v.user_id
              LEFT JOIN app.route r ON r.id = v.route_id
              LEFT JOIN app.zone z ON z.id = o.zone_id
              LEFT JOIN app.territory t ON t.id = z.territory_id
              LEFT JOIN app.division d ON d.id = t.division_id
              LEFT JOIN app.geo_class_def g ON g.geo_class = o.geo_class
             WHERE v.client_uuid = CAST(:u AS uuid) AND v.voided_at IS NULL
               ${if (reach.national) "" else "AND (coalesce(r.zone_id, o.zone_id) = ANY(:zones) OR v.route_id = ANY(:routes))"}
             ORDER BY v.business_date DESC LIMIT 1
        """.trimIndent()
        val query = h.createQuery(sql).bind("u", id.toString())
        if (!reach.national) {
            query.bindArray("zones", Long::class.javaObjectType, reach.zoneIds.toList())
            query.bindArray("routes", Long::class.javaObjectType, reach.routeIds.toList())
        }
        val r = query.mapToMap().findOne().orElse(null) ?: throw notFound
        fun long(k: String) = (r[k] as Number?)?.toLong()
        fun dbl(k: String) = (r[k] as Number?)?.toDouble()
        val openedAt = instantOf(r["opened_at"]) ?: throw notFound
        // The outer limit in force on the day of the call, resolved through the same scope chain as the phone's bundle and the ingest re-check.
        val cfg = ScopedConfig.load(h, openedAt, openedAt, setOf(FORCE_KEY))
        val chain = ScopedConfig.Chain.of(
            ConfigScopeType.ROLE to long("role_ord"), ConfigScopeType.WING to long("wing_id"), ConfigScopeType.DIVISION to long("division_id"),
            ConfigScopeType.TERRITORY to long("territory_id"), ConfigScopeType.GEO_CLASS to long("geo_ord"),
            ConfigScopeType.ZONE to long("o_zone"), ConfigScopeType.ROUTE to (long("route_id") ?: long("o_route")), ConfigScopeType.OUTLET to long("outlet_id"),
        )
        val limit = ForceSaleLimit.resolve(cfg.int(FORCE_KEY, chain, ForceSaleLimit.DEFAULT_M))
        val action = r["geo_action"] as String
        val verdictWire = r["verdict"] as String
        val phoneVerdict = GeoVerdict.entries.firstOrNull { it.wire == verdictWire }
        val beyond = action == GeoAction.FORCE_SALE.wire && phoneVerdict != null &&
            ForceSaleLimit.beyond(GeoVerdictResult(phoneVerdict, GeoAction.FORCE_SALE, dbl("distance_m")), dbl("fix_accuracy_m"), limit)
        CallDetailDto(
            r["vu"] as String, r["business_date"].toString(), openedAt.wire(), instantOf(r["ended_at"])?.wire(), r["visit_kind"] as String,
            long("outlet_id")!!, r["outlet_name"] as String, long("user_id")!!, r["full_name"] as String, long("route_id"),
            r["outcome_code"] as String?, r["call_declined"] as Boolean?, r["is_zero_sale"] as Boolean?,
            verdictWire, r["server_verdict"] as String?, action, dbl("distance_m"), dbl("server_distance_m"),
            (r["radius_m_used"] as Number).toInt(), r["location_basis"] as String, r["outlet_basis"] as String?,
            action == GeoAction.FORCE_SALE.wire, r["force_reason_code"] as String?, limit, beyond,
            dbl("fix_lat"), dbl("fix_lng"), dbl("fix_accuracy_m"), r["fix_is_mock"] as Boolean?,
            (r["conn"] as String?)?.let { c -> runCatching { Json.parseToJsonElement(c) as? JsonObject }.getOrNull() }, r["unlisted"] as Boolean,
        )
    }
}
