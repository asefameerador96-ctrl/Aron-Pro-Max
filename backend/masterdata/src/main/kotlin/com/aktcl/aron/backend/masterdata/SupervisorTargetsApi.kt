package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.backend.config.AuditWriter
import com.aktcl.aron.backend.masterdata.AdminSupport.bad
import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AronPrincipal
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.ReachResolver
import com.aktcl.aron.backend.platform.ServerConfig
import com.aktcl.aron.backend.platform.approval.ApprovalRequestView
import com.aktcl.aron.backend.platform.approval.ApprovalSubject
import com.aktcl.aron.backend.platform.approval.SubmitInput
import com.aktcl.aron.backend.platform.approval.SubmitOutcome
import com.aktcl.aron.backend.platform.authenticated
import com.aktcl.aron.backend.platform.principal
import com.aktcl.aron.backend.platform.receiveStrict
import com.aktcl.aron.backend.platform.requestId
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.put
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
import java.security.MessageDigest
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

// ---------------------------------------------------------------------------------------------------------------------
// Supervisor (AMO) call targets (lane target-portal, D-TARGET-PORTAL-02; contract listSupervisorTargets, putSupervisorTargets, SupervisorTarget).
// `GET /v1/admin/supervisor-targets?month=&zone_id=` lists the stored rows of a month for the AMOs inside the caller's reach; `PUT` upserts rows
// (all-or-nothing, never negative), idempotent by `batch_uuid` through app.route_target_batch (same content replays, other content or user is 409), a month
// before the current Dhaka month is never rewritten. Under a non-direct approval policy the write waits as a request of the subject `supervisor_target_commit`.
// A per-user row wins over the cfg.amo.* chain in GET /v1/supervisor/call-targets; a user without a row keeps reading the chain.
// ---------------------------------------------------------------------------------------------------------------------

const val SUPERVISOR_TARGET_SUBJECT = "supervisor_target_commit"

private val SUP_READERS = setOf(Role.ADMIN, Role.SUPERADMIN, Role.SUPPORT, Role.NATIONAL)
private const val SUP_MAX_ROWS = 5000
private const val SUP_MAX_CALLS = 100_000
private const val SUP_MAX_BODY = 2L * 1024 * 1024
private val SUP_MONTH_RE = Regex("^[0-9]{4}-(0[1-9]|1[0-2])$")

fun Route.supervisorTargetRoutes(d: RouteTargetDeps) {
    authenticated(d.guard) {
        get("/admin/supervisor-targets") { call.respond(supList(call, d)) }
        put("/admin/supervisor-targets") { call.respond(supPut(call, d)) }
    }
}

private class SupRow(val i: Int, val user: Long?, val month: LocalDate?, val total: Int?, val control: Int?, val joint: Int?, val daily: Int?, val dailyBad: Boolean)
private class SupErr(val row: Int, val member: String, val code: String)

private fun supInt(o: JsonObject, k: String): Int? =
    (o[k] as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.content?.takeIf { it.matches(Regex("^(0|[1-9][0-9]{0,5})$")) }?.toIntOrNull()?.takeIf { it in 0..SUP_MAX_CALLS }

private fun supParse(arr: JsonArray, pointer: String): List<SupRow> = arr.mapIndexed { i, el ->
    val o = el as? JsonObject ?: bad("$pointer/$i", "invalid_type")
    o.keys.firstOrNull { it !in setOf("user_id", "month", "total_call_target", "control_call_target", "joint_call_target", "daily_call_target") }?.let { bad("$pointer/$i/$it", "unknown_member") }
    val user = (o["user_id"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()?.takeIf { it >= 1 }
    val m = (o["month"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { SUP_MONTH_RE.matches(it) }?.let { YearMonth.parse(it).atDay(1) }
    val daily = o["daily_call_target"]
    val dailyBad = daily != null && daily !is JsonNull && supInt(o, "daily_call_target") == null
    SupRow(i, user, m, supInt(o, "total_call_target"), supInt(o, "control_call_target"), supInt(o, "joint_call_target"), if (daily == null || daily is JsonNull) null else supInt(o, "daily_call_target"), dailyBad)
}

/** The zone of each AMO of the batch (home zone, else the zone of the primary route assignment), by user id. */
private fun supZones(h: Handle, users: Collection<Long>, today: LocalDate): Map<Long, Pair<String, Long?>> =
    if (users.isEmpty()) emptyMap() else h.createQuery("SELECT u.id, u.role, u.status, ${AdminSupport.userZone("u")} AS zone_id FROM app.app_user u WHERE u.id = ANY(:ids)")
        .bindArray("ids", Long::class.javaObjectType, users.toList()).bind("today", today)
        .map { rs, _ -> rs.getLong(1) to ((if (rs.getString(2) == "AMO" && rs.getString(3) == "active") "ok" else "not_amo") to (rs.getObject(4) as Long?)) }.list().toMap()

private fun supCheck(h: Handle, rows: List<SupRow>, current: LocalDate, today: LocalDate, zoneOk: ((Long?) -> Boolean)?): Pair<List<SupErr>, Map<Long, Pair<String, Long?>>> {
    val zones = supZones(h, rows.mapNotNull { it.user }.distinct(), today)
    val errors = ArrayList<SupErr>()
    val seen = HashSet<Pair<Long, LocalDate>>()
    for (r in rows) {
        val row = r.i + 1
        var failed = false
        val u = r.user?.let { zones[it] }
        if (u == null) { errors += SupErr(row, "user_id", "unknown_user"); failed = true }
        else if (u.first != "ok") { errors += SupErr(row, "user_id", "not_an_amo"); failed = true }
        else if (zoneOk != null && !zoneOk(u.second)) { errors += SupErr(row, "user_id", "out_of_scope"); failed = true }
        if (r.month == null) { errors += SupErr(row, "month", "invalid_month"); failed = true }
        else if (r.month.isBefore(current)) { errors += SupErr(row, "month", "past_month"); failed = true }
        if (r.total == null) { errors += SupErr(row, "total_call_target", "invalid_quantity"); failed = true }
        if (r.control == null) { errors += SupErr(row, "control_call_target", "invalid_quantity"); failed = true }
        if (r.joint == null) { errors += SupErr(row, "joint_call_target", "invalid_quantity"); failed = true }
        if (r.dailyBad) { errors += SupErr(row, "daily_call_target", "invalid_quantity"); failed = true }
        // The portal's own rule: control and joint calls are kinds of the total, so they cannot exceed it.
        if (!failed && r.control!! + r.joint!! > r.total!!) { errors += SupErr(row, "total_call_target", "sum_exceeds_total"); failed = true }
        if (!failed && !seen.add(r.user!! to r.month!!)) { errors += SupErr(row, "user_id", "duplicate_row") }
    }
    return errors to zones
}

private fun supDigest(rows: List<SupRow>): ByteArray {
    val md = MessageDigest.getInstance("SHA-256")
    rows.map { "S|${it.user}|${it.month}|${it.total}|${it.control}|${it.joint}|${it.daily}" }.sorted().forEach { md.update(it.toByteArray()); md.update(10) }
    return md.digest()
}

private fun supLock(h: Handle) { h.createQuery("SELECT pg_advisory_xact_lock(hashtextextended('route-target-upload', 0))").mapTo(String::class.java).findOne() }

private fun supCell(total: Int, control: Int, joint: Int, daily: Int?) = TargetPortal.obj("total_call_target" to total, "control_call_target" to control, "joint_call_target" to joint, "daily_call_target" to daily)

private class SupCounts(val inserted: Int, val updated: Int, val unchanged: Int)

/** What the batch would do against the live rows: how many are new, changed and identical. */
private fun supCounts(h: Handle, rows: List<SupRow>): SupCounts {
    val stored = supStored(h, rows)
    var ins = 0; var upd = 0; var same = 0
    for (r in rows) {
        val old = stored[r.user!! to r.month!!]
        if (old == null) ins++ else if (old == supCell(r.total!!, r.control!!, r.joint!!, r.daily)) same++ else upd++
    }
    return SupCounts(ins, upd, same)
}

private fun supStored(h: Handle, rows: List<SupRow>): Map<Pair<Long, LocalDate>, JsonObject> =
    if (rows.isEmpty()) emptyMap() else h.createQuery(
        "SELECT t.user_id, t.month, t.total_call_target, t.control_call_target, t.joint_call_target, t.daily_call_target FROM app.supervisor_target t JOIN unnest(:u, CAST(:m AS date[])) AS k(user_id, month) ON t.user_id = k.user_id AND t.month = k.month",
    ).bindArray("u", Long::class.javaObjectType, rows.map { it.user!! }).bindArray("m", String::class.java, rows.map { it.month.toString() })
        .map { rs, _ -> (rs.getLong(1) to rs.getDate(2).toLocalDate()) to supCell(rs.getInt(3), rs.getInt(4), rs.getInt(5), rs.getObject(6) as Int?) }.list().toMap()

private fun supCommit(h: Handle, actor: AronPrincipal, makerId: Long, uuid: UUID, rows: List<SupRow>, sha: ByteArray, reason: String, requestId: String?, lc: LogCtx): JsonObject {
    val old = supStored(h, rows)
    val names = h.createQuery("SELECT id, username FROM app.app_user WHERE id = ANY(:ids)").bindArray("ids", Long::class.javaObjectType, rows.map { it.user!! }.distinct())
        .map { rs, _ -> rs.getLong(1) to rs.getString(2) }.list().toMap()
    // D-TARGET-PORTAL-13: the counts of this first commit are kept with the batch, so a replay answers them (a batch approved later keeps the counts of the moment it was applied).
    var ins = 0; var upd = 0; var same = 0
    for (r in rows) {
        val o = old[r.user!! to r.month!!]
        if (o == null) ins++ else if (o == supCell(r.total!!, r.control!!, r.joint!!, r.daily)) same++ else upd++
    }
    h.createUpdate("INSERT INTO app.route_target_batch (batch_uuid, content_sha256, row_count, committed_by, result) VALUES (:u, :h, :n, :by, CAST(:res AS jsonb))")
        .bind("u", uuid).bind("h", sha).bind("n", rows.size).bind("by", makerId)
        .bind("res", buildJsonObject { put("inserted", ins); put("updated", upd); put("unchanged", same) }.toString()).execute()
    val b = h.prepareBatch(
        "INSERT INTO app.supervisor_target (user_id, month, total_call_target, control_call_target, joint_call_target, daily_call_target, batch_uuid, updated_by) VALUES (:u, :m, :t, :c, :j, :d, :b, :by) " +
            "ON CONFLICT (user_id, month) DO UPDATE SET total_call_target = EXCLUDED.total_call_target, control_call_target = EXCLUDED.control_call_target, joint_call_target = EXCLUDED.joint_call_target, " +
            "daily_call_target = EXCLUDED.daily_call_target, batch_uuid = EXCLUDED.batch_uuid, updated_by = EXCLUDED.updated_by, updated_at = now()",
    )
    rows.forEach { r -> b.bind("u", r.user!!).bind("m", r.month).bind("t", r.total!!).bind("c", r.control!!).bind("j", r.joint!!).bind("d", r.daily as Int?).bind("b", uuid).bind("by", makerId).add() }
    b.execute()
    val changes = rows.map { r ->
        TargetPortal.Change("supervisor_call", "${names[r.user]}|${YearMonth.from(r.month!!)}", old[r.user!! to r.month], supCell(r.total!!, r.control!!, r.joint!!, r.daily), lc.correction(r.month))
    }
    TargetPortal.log(h, changes, uuid, lc.requestRowId, makerId, actor.userId, reason, lc.today)
    AuditWriter.write(h, actor, "supervisor_target", uuid.toString(), "upload", null, buildJsonObject {
        put("rows", rows.size); put("users", rows.mapNotNull { it.user }.distinct().size); put("total_call_target", rows.sumOf { (it.total ?: 0).toLong() })
    }, reason, requestId)
    return buildJsonObject { put("batch_uuid", uuid.toString()) }
}

private fun supResult(uuid: UUID, c: SupCounts) = buildJsonObject {
    put("batch_uuid", uuid.toString()); put("inserted", c.inserted); put("updated", c.updated); put("unchanged", c.unchanged)
}

private fun supPayload(rows: JsonArray, reason: String): JsonObject = buildJsonObject { put("change_reason", reason); put("rows", rows) }

private suspend fun supPut(call: ApplicationCall, d: RouteTargetDeps): JsonElement {
    val p = call.principal
    if (p.role !in TargetPortal.entryRoles(d.config)) throw AdminSupport.forbidden("supervisor targets are written by the roles of cfg.target.entry_roles")
    val body = call.receiveStrict(JsonObject.serializer(), SUP_MAX_BODY)
    body.keys.firstOrNull { it !in setOf("batch_uuid", "rows", "change_reason", "dry_run", "preview_sha256") }?.let { bad("body.$it", "unknown_member") }
    val uuid = AdminSupport.uuid((body["batch_uuid"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: bad("body.batch_uuid", "required"), "body.batch_uuid")
    val arr = body["rows"] as? JsonArray ?: bad("body.rows", "required")
    if (arr.size !in 1..minOf(SUP_MAX_ROWS, TargetPortal.maxRows(d.config))) bad("body.rows", "length")
    val dry = (body["dry_run"] as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.content.let { when (it) { null, "false" -> false; "true" -> true; else -> bad("body.dry_run") } }
    val preview = TargetPortal.previewHashOf(body)
    val hash = TargetPortal.contentHash("rows" to arr)
    val rows = supParse(arr, "body.rows")
    val today = AdminSupport.today(d.clock)
    val callerReach = TargetPortal.callerReach(d.reach, p, today)
    val zoneOk: ((Long?) -> Boolean)? = callerReach?.let { r -> { z -> z != null && r.coversZone(z) } }
    // D-TARGET-PORTAL-11: a dry run writes nothing and answers the per-row preview (errors, counts, the hash of the content a commit may name in `preview_sha256`).
    if (dry) return d.db.jdbi.withHandle<JsonElement, Exception> { h ->
        val (errors, _) = supCheck(h, rows, today.withDayOfMonth(1), today, zoneOk)
        val bad = errors.map { it.row }.toSet()
        val good = rows.filter { it.i + 1 !in bad }
        val c = supCounts(h, good)
        buildJsonObject {
            put("batch_uuid", uuid.toString()); put("dry_run", true); put("rows", rows.size); put("inserted", c.inserted); put("updated", c.updated); put("unchanged", c.unchanged)
            put("errors", buildJsonArray { errors.take(1000).forEach { e -> add(buildJsonObject { put("row", e.row); put("column", e.member); put("code", e.code) }) } }); put("errors_truncated", errors.size > 1000)
            put("warnings", buildJsonArray {}); put("warnings_truncated", false)
            put("content_sha256", hash)
        }
    }
    val reason = AdminSupport.reason((body["change_reason"] as? JsonPrimitive)?.takeIf { it.isString }?.content)
    AdminSupport.noNul("body.change_reason", reason)
    return admWrite {
        d.db.jdbi.inTransaction<JsonElement, Exception> { h ->
            supLock(h)
            val sha = supDigest(rows)
            // Replay first: the stored batch answers before the month window is judged again.
            h.createQuery("SELECT content_sha256, committed_by, result::text FROM app.route_target_batch WHERE batch_uuid = :u").bind("u", uuid)
                .map { rs, _ -> Triple(rs.getBytes(1), rs.getLong(2), rs.getString(3)) }.findOne().orElse(null)?.let { (stored, by, result) ->
                    if (!stored.contentEquals(sha) || by != p.userId) throw ApiProblem(ProblemCode.ERR_CONFLICT, "batch_uuid was already used for a different batch")
                    // The first result's counts (D-TARGET-PORTAL-13); a batch committed before V0329 has none and answers as it always did.
                    val first = result?.let { Json.parseToJsonElement(it) as? JsonObject }
                    return@inTransaction buildJsonObject {
                        put("batch_uuid", uuid.toString())
                        put("inserted", (first?.get("inserted") as? JsonPrimitive)?.content?.toIntOrNull() ?: 0)
                        put("updated", (first?.get("updated") as? JsonPrimitive)?.content?.toIntOrNull() ?: 0)
                        put("unchanged", (first?.get("unchanged") as? JsonPrimitive)?.content?.toIntOrNull() ?: rows.size)
                    }
                }
            val (errors, _) = supCheck(h, rows, today.withDayOfMonth(1), today, zoneOk)
            errors.firstOrNull { it.code == "out_of_scope" }?.let { throw TargetPortal.outOfScope("body.rows/${it.row - 1}/user_id") }
            if (errors.isNotEmpty()) throw ApiProblem(ProblemCode.ERR_VALIDATION, "${errors.size} row errors", errors = errors.take(1000).map { e -> FieldError("body.rows/${e.row - 1}/${e.member}", e.code) })
            TargetPortal.requireSamePreview(preview, hash)
            val counts = supCounts(h, rows)
            val approvals = d.approvals
            if (approvals != null && approvals.requiresApproval(h, SUPERVISOR_TARGET_SUBJECT)) {
                val o = approvals.submit(h, p, SubmitInput(uuid, SUPERVISOR_TARGET_SUBJECT, uuid.toString(), null, supPayload(arr, reason), reason, null), call.requestId)
                val sub = o as? SubmitOutcome.Submitted
                if (sub != null) return@inTransaction buildJsonObject {
                    put("batch_uuid", uuid.toString()); put("inserted", counts.inserted); put("updated", counts.updated); put("unchanged", counts.unchanged)
                    put("status", "pending_approval"); put("approval_request_id", sub.request.id); put("approval_request_uuid", sub.request.requestUuid.toString())
                }
            }
            supCommit(h, p, p.userId, uuid, rows, sha, reason, call.requestId, LogCtx(null, TargetPortal.lockAfterStart(d.config), today))
            supResult(uuid, counts)
        }
    }
}

private fun supList(call: ApplicationCall, d: RouteTargetDeps): JsonElement {
    val p = call.principal
    if (p.role !in SUP_READERS + TargetPortal.entryRoles(d.config)) throw AdminSupport.forbidden("supervisor targets are read by ADMIN, SUPERADMIN, SUPPORT, NATIONAL and the roles of cfg.target.entry_roles")
    val monthRaw = call.request.queryParameters["month"] ?: bad("query.month", "required")
    val month = monthRaw.takeIf { SUP_MONTH_RE.matches(it) }?.let { YearMonth.parse(it).atDay(1) } ?: bad("query.month")
    val zone = AdminSupport.queryId(call, "zone_id")
    val today = AdminSupport.today(d.clock)
    val reach = if (p.role in setOf(Role.ADMIN, Role.SUPERADMIN, Role.SUPPORT)) null else TargetPortal.callerReach(d.reach, p, today)
    if (zone != null && reach != null && !reach.coversZone(zone)) throw AdminSupport.outOfScope("the zone is outside your reach")
    return d.db.jdbi.withHandle<JsonElement, Exception> { h ->
        val zoneSql = AdminSupport.userZone("u")
        val q = h.createQuery(
            "SELECT t.user_id, t.total_call_target, t.control_call_target, t.joint_call_target, t.daily_call_target FROM app.supervisor_target t JOIN app.app_user u ON u.id = t.user_id " +
                "WHERE t.month = :m AND u.role = 'AMO'" + (if (zone != null) " AND $zoneSql = :zone" else "") +
                (if (reach != null && !reach.national) " AND $zoneSql = ANY(:reach_zones)" else "") + " ORDER BY t.user_id LIMIT 5000",
        ).bind("m", month).bind("today", today)
        if (zone != null) q.bind("zone", zone)
        if (reach != null && !reach.national) q.bindArray("reach_zones", Long::class.javaObjectType, reach.zoneIds.toList())
        val items = q.map { rs, _ -> listOf(rs.getLong(1), rs.getInt(2), rs.getInt(3), rs.getInt(4), rs.getObject(5) as Int?) }.list()
        buildJsonObject {
            put("items", buildJsonArray {
                items.forEach { r ->
                    add(buildJsonObject {
                        put("user_id", r[0] as Long); put("month", YearMonth.from(month).toString()); put("total_call_target", r[1] as Int); put("control_call_target", r[2] as Int); put("joint_call_target", r[3] as Int)
                        put("daily_call_target", (r[4] as Int?)?.let { JsonPrimitive(it) } ?: JsonNull)
                    })
                }
            })
        }
    }
}

/**
 * The approval subject of the supervisor target write (D-TARGET-PORTAL-02): under a non-direct policy `PUT /admin/supervisor-targets` validates as before and
 * submits the batch; the final approval makes the same commit (same tables, same audit entity, `updated_by` is the maker) in the same transaction as the last
 * decision. A row whose AMO left the maker's reach since submitting is refused at the approval, not applied.
 */
class SupervisorTargetCommitSubject(private val clock: AronClock = AronClock.SYSTEM, private val config: ServerConfig? = null, private val reach: ReachResolver? = null) : ApprovalSubject {
    override val type: String = SUPERVISOR_TARGET_SUBJECT

    private fun rowsOf(payload: JsonElement?): List<SupRow> = supParse((payload as JsonObject)["rows"] as JsonArray, "payload.rows")
    private fun reasonOf(payload: JsonElement?): String = ((payload as JsonObject)["change_reason"] as JsonPrimitive).content

    private fun makerZoneOk(request: ApprovalRequestView): ((Long?) -> Boolean)? {
        val role = Role.entries.firstOrNull { it.wire == request.makerRole } ?: return { false }
        if (!TargetPortal.reachJudged(role)) return null
        val r = TargetPortal.makerReach(reach, request.makerUserId, request.makerRole, AdminSupport.today(clock)) ?: return { false }
        return { z -> z != null && r.coversZone(z) }
    }

    override fun scopeZones(h: Handle, subjectId: String, payload: JsonElement?): Set<Long> =
        supZones(h, rowsOf(payload).mapNotNull { it.user }.distinct(), AdminSupport.today(clock)).values.mapNotNull { it.second }.toSet()

    override fun summarize(h: Handle, subjectId: String, payload: JsonElement?): JsonObject {
        val rows = rowsOf(payload)
        return buildJsonObject {
            put("rows", rows.size); put("users", rows.mapNotNull { it.user }.distinct().size)
            put("months", buildJsonArray { rows.mapNotNull { it.month }.distinct().sorted().forEach { m -> add(JsonPrimitive(YearMonth.from(m).toString())) } })
            put("total_call_target", rows.sumOf { (it.total ?: 0).toLong() })
        }
    }

    override fun validateAtDecide(h: Handle, request: ApprovalRequestView) {
        val uuid = AdminSupport.uuid(request.subjectId, "subject_id")
        val done = h.createQuery("SELECT EXISTS (SELECT 1 FROM app.route_target_batch WHERE batch_uuid = :u)").bind("u", uuid).mapTo(Boolean::class.java).one()
        if (done) throw ApiProblem(ProblemCode.ERR_CONFLICT, "the batch was already committed")
        val today = AdminSupport.today(clock)
        val (errors, _) = supCheck(h, rowsOf(request.payload), today.withDayOfMonth(1), today, makerZoneOk(request))
        if (errors.isNotEmpty()) throw ApiProblem(ProblemCode.ERR_CONFLICT, "${errors.size} rows are no longer valid or no longer in the maker's territory; submit the batch again")
    }

    override fun apply(h: Handle, request: ApprovalRequestView, actor: AronPrincipal) {
        supLock(h)
        validateAtDecide(h, request)
        val rows = rowsOf(request.payload)
        supCommit(h, actor, request.makerUserId, AdminSupport.uuid(request.subjectId, "subject_id"), rows, supDigest(rows), reasonOf(request.payload), null, LogCtx(request.id, TargetPortal.lockAfterStart(config), AdminSupport.today(clock)))
    }
}
