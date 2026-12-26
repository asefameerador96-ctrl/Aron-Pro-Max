package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.backend.config.AuditWriter
import com.aktcl.aron.backend.masterdata.AdminSupport.bad
import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AronPrincipal
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.ReachResolver
import com.aktcl.aron.backend.platform.ServerConfig
import com.aktcl.aron.backend.platform.approval.ApprovalPolicy
import com.aktcl.aron.backend.platform.approval.ApprovalRequestView
import com.aktcl.aron.backend.platform.approval.ApprovalSubject
import com.aktcl.aron.backend.platform.approval.SubmitInput
import com.aktcl.aron.backend.platform.approval.SubmitOutcome
import com.aktcl.aron.backend.platform.principal
import com.aktcl.aron.backend.platform.receiveStrict
import com.aktcl.aron.backend.platform.requestId
import com.aktcl.aron.contract.ProblemCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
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
import java.time.YearMonth
import java.util.UUID

/** Subject type key of the request to revise an approved territory target set. */
const val TERRITORY_TARGET_REVISE_SUBJECT = "territory_target_revise"

private const val REVISE_REASON = "Revision of the approved monthly target requested"

/**
 * Taking a target back and opening an approved one again (lane portal-parity, handover 5.4, D-TARGET-ENGINE-04):
 * `DELETE /admin/territory-target-sets/{set_id}` before any level approved, or after the revise request was approved by all three;
 * `POST .../{set_id}/revise` the request (DMO, Wing Manager, National through the approval engine); `GET .../revisions` the Target Revise List.
 */
internal fun Route.territoryTargetReviseRoutes(d: RouteTargetDeps) {
    get("/admin/territory-target-sets/revisions") { call.respond(reviseList(call, d)) }
    post("/admin/territory-target-sets/{set_id}/revise") { call.respond(revisePost(call, d)) }
}

/** The prepared grid of a territory and month with the figures of its live set, for the page, the preview and the read-only view. */
internal fun setGrid(call: ApplicationCall, d: RouteTargetDeps): JsonElement {
    val c = readCtx(call, d)
    val territoryId = AdminSupport.queryId(call, "territory_id") ?: bad("query.territory_id", "required")
    return d.db.jdbi.inTransaction<JsonElement, Exception> { h ->
        val t = TerritoryTargets.territory(h, territoryId) ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "territory $territoryId")
        if (!TerritoryTargets.inReach(t, c.reach)) throw TargetPortal.outOfScope("query.territory_id")
        val g = TargetGrid.prepare(h, t, c.month, c.today, d.config)
        val live = liveLines(h, t.id, c.month)
        JsonObject(
            g.content + mapOf(
                "territory" to buildJsonObject { put("id", t.id); put("code", t.code); put("name", t.name) }, "division" to JsonPrimitive(t.divisionName), "wing" to JsonPrimitive(t.wingName),
                "month" to JsonPrimitive(YearMonth.from(c.month).toString()), "grid_sha256" to JsonPrimitive(g.sha256),
                "set" to (live?.let { (id, status, lines) ->
                    buildJsonObject {
                        put("set_id", id); put("status", status)
                        put("lines", buildJsonArray { lines.forEach { l -> add(buildJsonObject { put("route_id", l.routeId); put("variant_id", l.variantId); put("qty_base", l.qty) }) } })
                    }
                } ?: JsonNull),
            ),
        )
    }
}

/** The set the territory and month hold now: the latest one that is pending, approved or rejected (a rejected target is corrected from what was typed). */
internal fun liveLines(h: Handle, territoryId: Long, month: LocalDate): Triple<Long, String, List<SetLine>>? =
    h.createQuery("SELECT id, status, lines::text FROM app.territory_target_set s WHERE territory_id = :t AND month = :m AND NOT EXISTS (SELECT 1 FROM app.territory_target_set_deletion y WHERE y.set_id = s.id) AND status IN ('pending_approval', 'approved', 'rejected') ORDER BY revision_no DESC LIMIT 1")
        .bind("t", territoryId).bind("m", month).map { rs, _ -> Triple(rs.getLong(1), rs.getString(2), linesOf(rs.getString(3))) }.findOne().orElse(null)

private class SetRef(val id: Long, val territory: TerritoryTargets.Territory, val month: LocalDate, val status: String, val batch: UUID, val maker: Long, val requestId: Long?, val name: String, val deleted: Boolean)

/** The set of the path for a caller who enters targets for its territory; a set outside the reach answers 404 like one that does not exist. Locks the set's row. */
private fun setRef(h: Handle, call: ApplicationCall, d: RouteTargetDeps, p: AronPrincipal, today: LocalDate): SetRef {
    if (p.role !in SET_ENTRY_ROLES) throw AdminSupport.forbidden("a territory target is entered by the TSO of the territory or by the Target Portal Owner")
    val id = call.parameters["set_id"]?.toLongOrNull()?.takeIf { it >= 1 } ?: bad("path.set_id")
    fun missing() = ApiProblem(ProblemCode.ERR_NOT_FOUND, "territory target set $id")
    val head = h.createQuery("SELECT territory_id, month FROM app.territory_target_set WHERE id = :i").bind("i", id).map { rs, _ -> rs.getLong(1) to rs.getObject(2, LocalDate::class.java) }.findOne().orElse(null) ?: throw missing()
    val t = TerritoryTargets.territory(h, head.first) ?: throw missing()
    if (!TerritoryTargets.inReach(t, TargetPortal.callerReach(d.reach, p, today))) throw missing()
    TerritoryTargets.lock(h, t.id, head.second)
    return h.createQuery("SELECT status, batch_uuid, created_by, approval_request_id, name, EXISTS (SELECT 1 FROM app.territory_target_set_deletion y WHERE y.set_id = :i) FROM app.territory_target_set WHERE id = :i FOR UPDATE").bind("i", id)
        .map { rs, _ -> SetRef(id, t, head.second, rs.getString(1), rs.getObject(2, UUID::class.java), rs.getLong(3), rs.getObject(4) as Long?, rs.getString(5), rs.getBoolean(6)) }.one()
}

private fun deleted(s: SetRef, replayed: Boolean): JsonObject = buildJsonObject {
    put("set_id", s.id); put("territory_id", s.territory.id); put("month", YearMonth.from(s.month).toString()); put("deleted", true); put("replayed", replayed)
}

internal fun setDelete(call: ApplicationCall, d: RouteTargetDeps): JsonElement {
    val p = call.principal
    val today = AdminSupport.today(d.clock)
    val approvals = d.approvals ?: throw ApiProblem(ProblemCode.ERR_SERVICE_UNAVAILABLE, "the approval engine is not available in this environment")
    return admWrite {
        d.db.jdbi.inTransaction<JsonElement, Exception> { h ->
            val s = setRef(h, call, d, p, today)
            if (s.deleted) return@inTransaction deleted(s, true)
            when (s.status) {
                // The engine refuses anyone but the maker, and the subject refuses once a level has approved.
                "pending_approval" -> approvals.withdraw(h, p, s.requestId ?: throw ApiProblem(ProblemCode.ERR_CONFLICT, "the target has no approval request"), null, null, call.requestId)
                "approved" -> removeApplied(h, s, p, today, call.requestId, d.config)
                else -> throw ApiProblem(ProblemCode.ERR_CONFLICT, "the target is already ${s.status}")
            }
            h.createUpdate("UPDATE app.territory_target_set SET status = 'superseded', closed_at = COALESCE(closed_at, now()) WHERE id = :i").bind("i", s.id).execute()
            h.createUpdate("INSERT INTO app.territory_target_set_deletion (set_id, deleted_by) VALUES (:i, :by)").bind("i", s.id).bind("by", p.userId).execute()
            AuditWriter.write(h, p, "territory_target_set", s.id.toString(), "delete", buildJsonObject { put("status", s.status) }, buildJsonObject { put("status", "superseded") }, null, call.requestId)
            deleted(s, false)
        }
    }
}

/** After an approved revise request: every target row the set wrote becomes no target, in the transaction that closes the set. */
private fun removeApplied(h: Handle, s: SetRef, actor: AronPrincipal, today: LocalDate, requestId: String?, config: ServerConfig?) {
    val open = h.createQuery("SELECT id FROM app.territory_target_revise WHERE set_id = :i AND status = 'approved' FOR UPDATE").bind("i", s.id).mapTo(Long::class.java).findOne().orElse(null)
        ?: throw ApiProblem(ProblemCode.ERR_CONFLICT, "an approved target is deleted only after its revise request was approved", errors = listOf(FieldError("path.set_id", "revise_required")))
    val ym = YearMonth.from(s.month)
    val rows = h.createQuery(
        "SELECT t.route_id, t.sku_id, t.qty_base, r.code, k.code FROM app.route_monthly_target t JOIN app.route r ON r.id = t.route_id JOIN app.sku k ON k.id = t.sku_id WHERE t.batch_uuid = :b AND t.month = :m AND t.qty_base <> 0",
    ).bind("b", s.batch).bind("m", s.month).map { rs, _ -> Triple(rs.getLong(1) to rs.getLong(2), rs.getLong(3), "${rs.getString(4)}|${rs.getString(5)}") }.list()
    h.createUpdate("UPDATE app.route_monthly_target SET qty_base = 0, updated_by = :by, updated_at = now() WHERE batch_uuid = :b AND month = :m AND qty_base <> 0").bind("by", actor.userId).bind("b", s.batch).bind("m", s.month).execute()
    val memo = writeMemoTargets(h, s.territory.id, s.month, emptyList(), s.batch, actor.userId)
    val lc = LogCtx(null, TargetPortal.lockAfterStart(config), today)
    TargetPortal.log(
        h,
        rows.map { (_, q, key) -> TargetPortal.Change("route_volume", "$key|$ym", TargetPortal.obj("qty_base" to q), TargetPortal.obj("qty_base" to 0L), lc.correction(s.month)) } +
            memo.map { TargetPortal.Change("route_kpi_brand", "${it.route}|${it.brand}|$ym", it.old?.let { o -> TargetPortal.obj("memo_target" to o) }, TargetPortal.obj("memo_target" to it.new), lc.correction(s.month)) },
        s.batch, null, s.maker, actor.userId, "Target deleted after an approved revise request", today,
    )
    h.createUpdate("UPDATE app.territory_target_revise SET status = 'closed', closed_at = now() WHERE id = :i").bind("i", open).execute()
}

private suspend fun revisePost(call: ApplicationCall, d: RouteTargetDeps): JsonElement {
    val p = call.principal
    val today = AdminSupport.today(d.clock)
    val body = call.receiveStrict(JsonObject.serializer(), 4096)
    body.keys.firstOrNull { it != "request_uuid" }?.let { bad("body.$it", "unknown_member") }
    val uuid = AdminSupport.uuid((body["request_uuid"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: bad("body.request_uuid", "required"), "body.request_uuid")
    val approvals = d.approvals ?: throw ApiProblem(ProblemCode.ERR_SERVICE_UNAVAILABLE, "the approval engine is not available in this environment")
    return admWrite {
        d.db.jdbi.inTransaction<JsonElement, Exception> { h ->
            val s = setRef(h, call, d, p, today)
            fun answer(status: String, request: Long?, replayed: Boolean) = buildJsonObject {
                put("set_id", s.id); put("revise_status", status); put("approval_request_id", request?.let { JsonPrimitive(it) } ?: JsonNull); put("replayed", replayed)
            }
            h.createQuery("SELECT set_id, status, approval_request_id, created_by FROM app.territory_target_revise WHERE request_uuid = :u").bind("u", uuid)
                .map { rs, _ -> arrayOf<Any?>(rs.getLong(1), rs.getString(2), rs.getObject(3), rs.getLong(4)) }.findOne().orElse(null)?.let { o ->
                    if (o[0] != s.id || o[3] != p.userId) throw ApiProblem(ProblemCode.ERR_CONFLICT, "request_uuid was already used for a different request")
                    return@inTransaction answer(o[1] as String, o[2] as Long?, true)
                }
            if (s.month.isBefore(today.withDayOfMonth(1))) throw ApiProblem(ProblemCode.ERR_CONFLICT, "the month of the target has passed")
            if (s.status != "approved") throw ApiProblem(ProblemCode.ERR_CONFLICT, "only a target approved by all levels is revised")
            if (h.createQuery("SELECT EXISTS (SELECT 1 FROM app.territory_target_revise WHERE set_id = :i AND status IN ('pending_approval', 'approved'))").bind("i", s.id).mapTo(Boolean::class.java).one()) {
                throw ApiProblem(ProblemCode.ERR_CONFLICT, "a revise request of this target is already open")
            }
            val payload = buildJsonObject { put("set_id", s.id); put("name", s.name); put("month", YearMonth.from(s.month).toString()) }
            val sub = approvals.submit(h, p, SubmitInput(uuid, TERRITORY_TARGET_REVISE_SUBJECT, s.id.toString(), null, payload, REVISE_REASON, null), call.requestId) as? SubmitOutcome.Submitted
            val status = if (sub == null) "approved" else "pending_approval"
            h.createUpdate("INSERT INTO app.territory_target_revise (set_id, request_uuid, status, approval_request_id, created_by, business_date) VALUES (:s, :u, :st, :r, :by, :bd)")
                .bind("s", s.id).bind("u", uuid).bind("st", status).bind("r", sub?.request?.id).bind("by", p.userId).bind("bd", today).execute()
            answer(status, sub?.request?.id, false)
        }
    }
}

/** The Target Revise List: the revise requests of the caller's reach that wait or were decided for the current month and later, newest first. */
private fun reviseList(call: ApplicationCall, d: RouteTargetDeps): JsonElement {
    val c = readCtx(call, d)
    val (wing, division, territory) = geoFilters(call)
    val zones = c.reach?.takeIf { !it.national }?.zoneIds?.toList()
    return d.db.jdbi.withHandle<JsonElement, Exception> { h ->
        val q = h.createQuery(
            "SELECT v.id, v.status, v.approval_request_id, v.created_by, s.id AS sid, s.name AS sname, s.month, t.id AS tid, t.code AS tcode, t.name AS tname, d.id AS did, d.name AS dname, w.id AS wid, w.name AS wname, " +
                "r.current_level, r.row_version, r.policy::text AS policy, (SELECT max(x.level) FROM app.approval_decision x WHERE x.request_id = r.id AND x.decision = 'approve') AS approved_level " +
                "FROM app.territory_target_revise v JOIN app.territory_target_set s ON s.id = v.set_id JOIN app.territory t ON t.id = s.territory_id JOIN app.division d ON d.id = t.division_id JOIN app.wing w ON w.id = d.wing_id " +
                "LEFT JOIN app.approval_request r ON r.id = v.approval_request_id WHERE s.month >= :from" +
                (if (zones != null) " AND EXISTS (SELECT 1 FROM app.zone z WHERE z.territory_id = t.id) AND NOT EXISTS (SELECT 1 FROM app.zone z WHERE z.territory_id = t.id AND NOT (z.id = ANY(:zones)))" else "") +
                (if (wing != null) " AND w.id = :wing" else "") + (if (division != null) " AND d.id = :division" else "") + (if (territory != null) " AND t.id = :territory" else "") +
                " ORDER BY v.id DESC LIMIT 1000",
        ).bind("from", c.today.withDayOfMonth(1))
        if (zones != null) q.bindArray("zones", Long::class.javaObjectType, zones)
        if (wing != null) q.bind("wing", wing)
        if (division != null) q.bind("division", division)
        if (territory != null) q.bind("territory", territory)
        val items = q.map { rs, _ ->
            val pending = rs.getString("status") == "pending_approval"
            val policy = rs.getString("policy")?.let { ApprovalPolicy.fromJson(Json.parseToJsonElement(it) as JsonObject) }
            buildJsonObject {
                put("id", rs.getLong("id")); put("set_id", rs.getLong("sid")); put("target_name", rs.getString("sname")); put("month", YearMonth.from(rs.getObject("month", LocalDate::class.java)).toString())
                put("territory", buildJsonObject { put("id", rs.getLong("tid")); put("code", rs.getString("tcode")); put("name", rs.getString("tname")) })
                put("division", buildJsonObject { put("id", rs.getLong("did")); put("name", rs.getString("dname")) })
                put("wing", buildJsonObject { put("id", rs.getLong("wid")); put("name", rs.getString("wname")) })
                put("status", rs.getString("status"))
                put("approved_level", rs.getInt("approved_level")); put("current_level", if (pending) JsonPrimitive(rs.getInt("current_level")) else JsonNull)
                put("approval_request_id", (rs.getObject("approval_request_id") as Long?)?.let { JsonPrimitive(it) } ?: JsonNull)
                put("approval_row_version", if (rs.getString("policy") == null) JsonNull else JsonPrimitive(rs.getInt("row_version")))
                put("can_decide", pending && policy != null && rs.getLong("created_by") != c.p.userId && policy.levelAllows(rs.getInt("current_level"), c.p.role, c.p.userId))
            }
        }.list()
        buildJsonObject { put("items", JsonArray(items)) }
    }
}

/** The approval subject of a revise request. Subject id = the set's id; the same three levels as the target itself. Its last approval only lets the maker delete the set. */
class TerritoryTargetReviseSubject(clock: AronClock = AronClock.SYSTEM, config: ServerConfig? = null, reach: ReachResolver? = null) : ApprovalSubject {
    private val target = TerritoryTargetSetSubject(clock, config, reach)
    override val type: String = TERRITORY_TARGET_REVISE_SUBJECT

    override fun defaultPolicy(): ApprovalPolicy = target.defaultPolicy().let {
        ApprovalPolicy(
            subjectType = type, version = 0, mode = it.mode, levels = it.levels, valueBands = emptyList(), scopeRule = true, distinctApprovers = true,
            fallbackUserId = null, expireAfterDays = null, effectiveFrom = null,
        )
    }

    private fun setId(subjectId: String): Long = subjectId.toLongOrNull() ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "invalid subject_id", errors = listOf(FieldError("body.subject_id", "invalid_value")))

    override fun scopeZones(h: Handle, subjectId: String, payload: JsonElement?): Set<Long> =
        h.createQuery("SELECT z.id FROM app.zone z JOIN app.territory_target_set s ON s.territory_id = z.territory_id WHERE s.id = :i").bind("i", setId(subjectId)).mapTo(Long::class.java).list().toSet()

    override fun summarize(h: Handle, subjectId: String, payload: JsonElement?): JsonObject = payload as JsonObject

    override fun validateAtDecide(h: Handle, request: ApprovalRequestView) {
        val status = h.createQuery("SELECT status FROM app.territory_target_set WHERE id = :i FOR UPDATE").bind("i", setId(request.subjectId)).mapTo(String::class.java).one()
        if (status != "approved") throw ApiProblem(ProblemCode.ERR_CONFLICT, "the target is already $status")
    }

    private fun close(h: Handle, request: ApprovalRequestView, status: String) {
        h.createUpdate("UPDATE app.territory_target_revise SET status = :s, closed_at = CASE WHEN :s = 'approved' THEN NULL ELSE now() END WHERE approval_request_id = :r AND status = 'pending_approval'")
            .bind("s", status).bind("r", request.id).execute()
    }

    override fun apply(h: Handle, request: ApprovalRequestView, actor: AronPrincipal) {
        target.requireOwner(h, actor)
        validateAtDecide(h, request)
        close(h, request, "approved")
    }

    override fun onReject(h: Handle, request: ApprovalRequestView, actor: AronPrincipal, comment: String?) = close(h, request, "rejected")
    override fun onClosed(h: Handle, request: ApprovalRequestView, status: String) = close(h, request, "closed")
}
