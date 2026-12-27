package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AuthGuardDeps
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.ReachResolver
import com.aktcl.aron.backend.platform.authenticated
import com.aktcl.aron.backend.platform.principal
import com.aktcl.aron.backend.platform.receiveStrict
import com.aktcl.aron.backend.platform.requestId
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import com.aktcl.aron.rules.BusinessDate
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.datetime.toJavaLocalDate
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class KpiPayoutDeps(val service: KpiPayoutService, val reach: ReachResolver, val guard: AuthGuardDeps, val clock: AronClock = AronClock.SYSTEM) {
    /** Mounts the routes on [route]: one appended line in Wiring.kt's routes block. */
    fun install(route: Route) = route.kpiPayoutRoutes(this)
}

/** The KPI plan is configured by ADMIN (module `kpi`, judged by the module gate) and SUPERADMIN only. */
private val PLAN_ROLES = setOf(Role.ADMIN, Role.SUPERADMIN)
private val XLSX = ContentType.parse("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
private val IF_MATCH = Regex("^\"([0-9]{1,9})\"$")

private fun planRole(call: ApplicationCall) {
    if (call.principal.role !in PLAN_ROLES) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "the KPI plan is configured by the KPI Portal Owner")
}

private fun reportRole(call: ApplicationCall) {
    if (call.principal.role !in KPI_ROLES) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "the KPI report is not available to this role")
}

private suspend fun respondPlan(call: ApplicationCall, plan: JsonObject) {
    call.response.header(HttpHeaders.ETag, "\"${(plan["version"] as JsonPrimitive).content}\"")
    call.respond(plan)
}

private fun nodeId(call: ApplicationCall): Long? = call.request.queryParameters["area_id"]?.let {
    it.toLongOrNull()?.takeIf { v -> v >= 0 } ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "bad area_id", errors = listOf(FieldError("query.area_id", "invalid_value")))
}

/** `area_ids`: several nodes of `area_level`, comma separated; not together with `area_id`. */
private fun nodeIds(call: ApplicationCall): List<Long> {
    val raw = call.request.queryParameters["area_ids"] ?: return emptyList()
    fun bad(code: String): Nothing = throw ApiProblem(ProblemCode.ERR_VALIDATION, "bad area_ids", errors = listOf(FieldError("query.area_ids", code)))
    if (call.request.queryParameters["area_id"] != null) bad("not_allowed")
    val ids = raw.split(',').map { it.toLongOrNull()?.takeIf { v -> v >= 1 } ?: bad("invalid_value") }.distinct()
    if (ids.size > MAX_AREAS) bad("too_many")
    return ids
}

private const val MAX_AREAS = 200

/**
 * The SR KPI payout routes (lane kpi-payout, contract 1.65.0).
 * - `GET /admin/kpi-plans`, `GET /admin/kpi-plans/{month}`, `PUT /admin/kpi-plans/{month}` (`If-Match` = the version read, `"0"` creates),
 *   `POST /admin/kpi-plans/{month}/copy`: the plan of a KPI month ([KpiPlans]); module `kpi`, ADMIN and SUPERADMIN.
 * - `GET /dashboards/kpi-payout/months`, `GET /dashboards/kpi-payout`, `GET /dashboards/kpi-payout/xlsx`: the KPI Report of a published month for a
 *   node of the caller's reach (`area_level` and `area_id`; [KpiPayoutService]); the dashboard readers by reach, BRAND only when the month's plan opens it.
 */
fun Route.kpiPayoutRoutes(d: KpiPayoutDeps) {
    authenticated(d.guard) {
        get("/admin/kpi-plans") {
            planRole(call)
            call.respond(d.service.plans())
        }
        get("/admin/kpi-plans/{month}") {
            planRole(call)
            respondPlan(call, d.service.plan(call.parameters["month"]))
        }
        put("/admin/kpi-plans/{month}") {
            planRole(call)
            val raw = call.request.headers["If-Match"] ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "If-Match is required", errors = listOf(FieldError("header.If-Match", "required")))
            val ifMatch = IF_MATCH.matchEntire(raw)?.groupValues?.get(1)?.toIntOrNull()
                ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "bad If-Match", errors = listOf(FieldError("header.If-Match", "invalid_value")))
            val body = call.receiveStrict(JsonObject.serializer(), 4L * 1024 * 1024)
            respondPlan(call, d.service.putPlan(call.principal, call.parameters["month"], ifMatch, body, call.requestId))
        }
        post("/admin/kpi-plans/{month}/copy") {
            planRole(call)
            val body = call.receiveStrict(JsonObject.serializer(), 16L * 1024)
            respondPlan(call, d.service.copyPlan(call.principal, call.parameters["month"], body, call.requestId))
        }
        get("/admin/kpi-plans/{month}/runs") {
            planRole(call)
            call.respond(d.service.runs(call.parameters["month"]))
        }
        post("/admin/kpi-plans/{month}/runs") {
            planRole(call)
            val body = call.receiveStrict(JsonObject.serializer(), 16L * 1024)
            call.respond(HttpStatusCode.Accepted, d.service.requestRun(call.principal, call.parameters["month"], body, call.requestId))
        }
        get("/dashboards/kpi-payout/srs/{user_id}") {
            reportRole(call)
            val p = call.principal
            val id = call.parameters["user_id"]?.toLongOrNull()?.takeIf { it >= 1 } ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "bad user_id", errors = listOf(FieldError("path.user_id", "invalid_value")))
            val reach = d.reach.reach(p.userId, p.role, p.scopeVersion, BusinessDate.of(d.clock.now().toEpochMilli()).toJavaLocalDate())
            call.respond(d.service.explain(reach, p.role, call.request.queryParameters["month"], id))
        }
        get("/dashboards/kpi-payout/months") {
            reportRole(call)
            call.respond(d.service.months(call.principal.role))
        }
        get("/dashboards/kpi-payout") {
            reportRole(call)
            val p = call.principal
            val q = call.request.queryParameters
            val limit = q["limit"]?.let {
                it.toIntOrNull()?.takeIf { v -> v in 1..KpiPayoutService.MAX_ROWS } ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "bad limit", errors = listOf(FieldError("query.limit", "invalid_value")))
            } ?: KpiPayoutService.DEFAULT_ROWS
            val reach = d.reach.reach(p.userId, p.role, p.scopeVersion, BusinessDate.of(d.clock.now().toEpochMilli()).toJavaLocalDate())
            call.respond(d.service.report(reach, p.role, p.brands, q["month"], q["area_level"], nodeId(call), limit, nodeIds(call)))
        }
        get("/dashboards/kpi-payout/xlsx") {
            reportRole(call)
            val p = call.principal
            val q = call.request.queryParameters
            val reach = d.reach.reach(p.userId, p.role, p.scopeVersion, BusinessDate.of(d.clock.now().toEpochMilli()).toJavaLocalDate())
            val (name, bytes) = d.service.workbook(reach, p.role, p.brands, q["month"], q["area_level"], nodeId(call), nodeIds(call))
            call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"$name\"")
            call.respondBytes(bytes, XLSX)
        }
    }
}
