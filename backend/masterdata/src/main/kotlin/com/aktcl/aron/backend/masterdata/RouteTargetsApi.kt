package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.backend.config.AuditWriter
import com.aktcl.aron.backend.masterdata.AdminSupport.bad
import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AronPrincipal
import com.aktcl.aron.backend.platform.AuthGuardDeps
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.ReachResolver
import com.aktcl.aron.backend.platform.ServerConfig
import com.aktcl.aron.backend.platform.authenticated
import com.aktcl.aron.backend.platform.principal
import com.aktcl.aron.backend.platform.approval.ApprovalEngine
import com.aktcl.aron.backend.platform.approval.ApprovalRequestView
import com.aktcl.aron.backend.platform.approval.ApprovalSubject
import com.aktcl.aron.backend.platform.approval.PreparedSubmission
import com.aktcl.aron.backend.platform.approval.SubmitInput
import com.aktcl.aron.backend.platform.approval.SubmitOutcome
import com.aktcl.aron.backend.platform.receiveStrict
import com.aktcl.aron.backend.platform.requestId
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.put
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

/** [approvals]: the approval engine (D-APPROVAL-CORE-03). Null (tests, old wiring) or a direct policy = the commit is made at once, as it always was. */
class RouteTargetDeps(
    val db: Database, val guard: AuthGuardDeps, val clock: AronClock = AronClock.SYSTEM, val approvals: ApprovalEngine? = null,
    /** D-TARGET-PORTAL-03: the registry values (`cfg.target.entry_roles`, `upload_max_rows`, `lock_after_month_start`) and the reach of a TSO, DMO or WM maker. Null = the defaults (ADMIN and SUPERADMIN, 20000 rows, no reach roles). */
    val config: ServerConfig? = null, val reach: ReachResolver? = null,
)

private val READERS = setOf(Role.ADMIN, Role.SUPERADMIN, Role.SUPPORT)
private const val MAX_QTY = 1_000_000_000L
private const val MAX_ERRORS = 1000
private const val MAX_BODY_BYTES = 4L * 1024 * 1024
private val MONTH_RE = Regex("^[0-9]{4}-(0[1-9]|1[0-2])$")
/** Route kinds that can carry a target: today `sr`; `normal` and `manual` once db renames the kinds (docs/34 s2). */
private val SELLING_KINDS = setOf("sr", "normal", "manual")

/**
 * D-TARGET-MIN-01 (T1, money-adjacent): the route x SKU monthly target upload. The portal reads the Excel sheet in the browser and sends JSON.
 * `PUT /admin/route-targets` with `dry_run: true` validates and reports every row error without writing; `dry_run: false` commits all rows
 * or none, upserting by (route, SKU, month), audited with the reason. Idempotent by `batch_uuid` (same content replays, other content is a
 * conflict). A month before the current Dhaka month is never rewritten.
 */
fun Route.routeTargetRoutes(d: RouteTargetDeps) {
    authenticated(d.guard) {
        get("/admin/route-targets") { call.respond(list(call, d)) }
        put("/admin/route-targets") { call.respond(put(call, d)) }
    }
}

private class ParsedRow(val index: Int, val route: String?, val sku: String?, val month: LocalDate?, val monthOk: Boolean, val qty: Long?, val monthRaw: String?)

private class RowError(val row: Int, val column: String, val code: String)

private fun tableReady(h: Handle) = h.createQuery("SELECT to_regclass('app.route_monthly_target') IS NOT NULL AND to_regclass('app.route_target_batch') IS NOT NULL").mapTo(Boolean::class.java).one()

private fun parseRows(arr: JsonArray): List<ParsedRow> = arr.mapIndexed { i, el ->
    val o = el as? JsonObject ?: bad("body.rows/$i", "invalid_type")
    o.keys.firstOrNull { it !in setOf("route_code", "sku_code", "month", "qty_base") }?.let { bad("body.rows/$i/$it", "unknown_member") }
    fun text(k: String): String? = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() && it.length <= 40 && '\u0000' !in it }
    val monthRaw = (o["month"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    val month = monthRaw?.takeIf { MONTH_RE.matches(it) }?.let { YearMonth.parse(it).atDay(1) }
    // An integer in range only: 12.5, "12", true, null and 1e3 are not quantities.
    val q = o["qty_base"]?.let { it as? JsonPrimitive }?.takeIf { !it.isString && it !is JsonNull }?.let { p -> p.content.takeIf { c -> c.matches(Regex("^(0|[1-9][0-9]{0,11})$")) }?.toLongOrNull() }?.takeIf { it in 0..MAX_QTY }
    ParsedRow(i, text("route_code"), text("sku_code"), month, month != null, q, monthRaw)
}

private class Checked(val errors: List<RowError>, val routeIds: Map<String, Long>, val skuIds: Map<String, Long>, val ok: List<ParsedRow>)

/** [inScope] (route id, zone id) judges a TSO, DMO or WM line by reach; null = no reach judgement (ADMIN, SUPERADMIN, a read of a stored request). */
private fun check(h: Handle, rows: List<ParsedRow>, currentMonth: LocalDate, inScope: ((Long, Long) -> Boolean)? = null): Checked {
    val routeCodes = rows.mapNotNull { it.route }.distinct()
    val skuCodes = rows.mapNotNull { it.sku }.distinct()
    val routes = HashMap<String, Triple<Long, String, Long>>()
    h.createQuery("SELECT id, code, kind, zone_id FROM app.route WHERE code = ANY(:c) AND status = 'active'").bindArray("c", String::class.java, routeCodes)
        .map { rs, _ -> rs.getString("code") to Triple(rs.getLong("id"), rs.getString("kind"), rs.getLong("zone_id")) }.list().forEach { routes[it.first] = it.second }
    val skus = HashMap<String, Long>()
    h.createQuery("SELECT id, code FROM app.sku WHERE code = ANY(:c) AND status = 'active'").bindArray("c", String::class.java, skuCodes)
        .map { rs, _ -> rs.getString("code") to rs.getLong("id") }.list().forEach { skus[it.first] = it.second }
    val errors = ArrayList<RowError>()
    val ok = ArrayList<ParsedRow>()
    val seen = HashSet<Triple<String, String, LocalDate>>()
    for (r in rows) {
        val row = r.index + 1
        var failed = false
        val rt = r.route?.let { routes[it] }
        if (rt == null) { errors += RowError(row, "route", "unknown_route"); failed = true }
        else if (rt.second !in SELLING_KINDS) { errors += RowError(row, "route", "not_selling_route"); failed = true }
        else if (inScope != null && !inScope(rt.first, rt.third)) { errors += RowError(row, "route", "out_of_scope"); failed = true }
        if (r.sku == null || skus[r.sku] == null) { errors += RowError(row, "sku", "unknown_sku"); failed = true }
        if (r.month == null) { errors += RowError(row, "month", "invalid_month"); failed = true }
        else if (r.month.isBefore(currentMonth)) { errors += RowError(row, "month", "past_month"); failed = true }
        if (r.qty == null) { errors += RowError(row, "quantity", "invalid_quantity"); failed = true }
        if (!failed && !seen.add(Triple(r.route!!, r.sku!!, r.month!!))) { errors += RowError(row, "route", "duplicate_row"); failed = true }
        if (!failed) ok += r
    }
    return Checked(errors, routes.mapValues { it.value.first }, skus, ok)
}

private const val MATCH = "app.route_monthly_target t JOIN unnest(:r, :s, CAST(:m AS date[])) AS u(route_id, sku_id, month) ON t.route_id = u.route_id AND t.sku_id = u.sku_id AND t.month = u.month"

private fun <T : org.jdbi.v3.core.statement.SqlStatement<T>> T.bindKeys(c: Checked): T =
    bindArray("r", Long::class.javaObjectType, c.ok.map { c.routeIds.getValue(it.route!!) })
        .bindArray("s", Long::class.javaObjectType, c.ok.map { c.skuIds.getValue(it.sku!!) })
        .bindArray("m", String::class.java, c.ok.map { it.month.toString() })

private fun replaces(h: Handle, c: Checked): Int =
    if (c.ok.isEmpty()) 0 else h.createQuery("SELECT count(*) FROM $MATCH").bindKeys(c).mapTo(Int::class.java).one()

private fun replacedTotal(h: Handle, c: Checked): Long =
    if (c.ok.isEmpty()) 0 else h.createQuery("SELECT COALESCE(sum(t.qty_base), 0) FROM $MATCH").bindKeys(c).mapTo(Long::class.java).one()

/** The quantity each key of the batch holds now, for the history (a missing key is an insert). */
private fun storedQty(h: Handle, c: Checked): Map<Triple<Long, Long, LocalDate>, Long> =
    if (c.ok.isEmpty()) emptyMap() else h.createQuery("SELECT t.route_id, t.sku_id, t.month, t.qty_base FROM $MATCH").bindKeys(c)
        .map { rs, _ -> Triple(rs.getLong(1), rs.getLong(2), rs.getDate(3).toLocalDate()) to rs.getLong(4) }.list().toMap()

/** Order-independent digest of the batch content: two sends of the same rows in another order are the same batch. */
private fun digest(rows: List<ParsedRow>): ByteArray {
    val md = MessageDigest.getInstance("SHA-256")
    rows.map { "${it.route}|${it.sku}|${it.month}|${it.qty}" }.sorted().forEach { md.update(it.toByteArray()); md.update(10) }
    return md.digest()
}

private fun lock(h: Handle) { h.createQuery("SELECT pg_advisory_xact_lock(hashtextextended('route-target-upload', 0))").mapTo(String::class.java).findOne() }

private fun currentMonth(d: RouteTargetDeps): LocalDate = AdminSupport.today(d.clock).withDayOfMonth(1)

private suspend fun put(call: ApplicationCall, d: RouteTargetDeps): JsonElement {
    val p = call.principal
    if (p.role !in TargetPortal.entryRoles(d.config)) throw AdminSupport.forbidden("route targets are written by the roles of cfg.target.entry_roles")
    val body = call.receiveStrict(JsonObject.serializer(), MAX_BODY_BYTES)
    body.keys.firstOrNull { it !in setOf("batch_uuid", "rows", "dry_run", "change_reason", "preview_sha256") }?.let { bad("body.$it", "unknown_member") }
    val uuid = AdminSupport.uuid((body["batch_uuid"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: bad("body.batch_uuid", "required"), "body.batch_uuid")
    val dry = (body["dry_run"] as? JsonPrimitive)?.takeIf { !it.isString }?.content.let { when (it) { "true" -> true; "false" -> false; else -> bad("body.dry_run", "required") } }
    val arr = body["rows"] as? JsonArray ?: bad("body.rows", "required")
    if (arr.size !in 1..TargetPortal.maxRows(d.config)) bad("body.rows", "length")
    val rows = parseRows(arr)
    val preview = TargetPortal.previewHashOf(body)
    val hash = TargetPortal.contentHash("rows" to arr)
    val month = currentMonth(d)
    val today = AdminSupport.today(d.clock)
    val callerReach = TargetPortal.callerReach(d.reach, p, today)
    val scopeFn: ((Long, Long) -> Boolean)? = callerReach?.let { r -> { rid, zid -> r.coversRoute(rid, zid) } }
    val lc = { requestId: Long? -> LogCtx(requestId, TargetPortal.lockAfterStart(d.config), today) }
    if (dry) return d.db.jdbi.withHandle<JsonElement, Exception> { h ->
        if (!tableReady(h)) throw ApiProblem(ProblemCode.ERR_SERVICE_UNAVAILABLE, "route targets are not deployed in this environment")
        val c = check(h, rows, month, scopeFn)
        buildJsonObject {
            put("batch_uuid", uuid.toString()); put("rows", rows.size)
            put("routes", c.ok.mapNotNull { it.route }.distinct().size); put("skus", c.ok.mapNotNull { it.sku }.distinct().size)
            put("months", buildJsonArray { c.ok.mapNotNull { it.month }.distinct().sorted().forEach { m -> add(JsonPrimitive(YearMonth.from(m).toString())) } })
            put("total_qty_base", c.ok.sumOf { it.qty!! }); put("replaces", replaces(h, c))
            put("errors", buildJsonArray { c.errors.take(MAX_ERRORS).forEach { e -> add(buildJsonObject { put("row", e.row); put("column", e.column); put("code", e.code) }) } })
            put("errors_truncated", c.errors.size > MAX_ERRORS)
            put("content_sha256", hash)
        }
    }
    val reason = AdminSupport.reason((body["change_reason"] as? JsonPrimitive)?.takeIf { it.isString }?.content)
    AdminSupport.noNul("body.change_reason", reason)
    return admWrite {
        d.db.jdbi.inTransaction<JsonElement, Exception> { h ->
            if (!tableReady(h)) throw ApiProblem(ProblemCode.ERR_SERVICE_UNAVAILABLE, "route targets are not deployed in this environment")
            lock(h)
            val sha = digest(rows)
            // Replay first: the stored batch answers before the month window is judged again (a retry after midnight of the last day must not fail).
            h.createQuery("SELECT content_sha256, row_count, committed_by FROM app.route_target_batch WHERE batch_uuid = :u").bind("u", uuid)
                .map { rs, _ -> Triple(rs.getBytes(1), rs.getInt(2), rs.getLong(3)) }.findOne().orElse(null)?.let { (stored, n, by) ->
                    if (!stored.contentEquals(sha) || by != p.userId) throw ApiProblem(ProblemCode.ERR_CONFLICT, "batch_uuid was already used for a different batch")
                    return@inTransaction buildJsonObject { put("batch_uuid", uuid.toString()); put("rows", n); put("replayed", true) }
                }
            val c = check(h, rows, month, scopeFn)
            c.errors.firstOrNull { it.code == "out_of_scope" }?.let { throw TargetPortal.outOfScope("body.rows/${it.row - 1}/route_code") }
            if (c.errors.isNotEmpty()) throw ApiProblem(ProblemCode.ERR_VALIDATION, "${c.errors.size} row errors", errors = c.errors.take(MAX_ERRORS).map { e ->
                FieldError("body.rows/${e.row - 1}/" + when (e.column) { "route" -> "route_code"; "sku" -> "sku_code"; "quantity" -> "qty_base"; else -> "month" }, e.code)
            })
            TargetPortal.requireSamePreview(preview, hash)
            val approvals = d.approvals
            if (approvals != null && approvals.requiresApproval(h, ROUTE_TARGET_SUBJECT)) {
                // D-APPROVAL-CORE-03: under a non-direct policy the commit waits as a request; its apply (RouteTargetCommitSubject) makes the very same commit.
                val payload = payloadOf(c, reason)
                val o = approvals.submit(h, p, SubmitInput(uuid, ROUTE_TARGET_SUBJECT, uuid.toString(), null, payload, reason, null), call.requestId)
                val sub = o as? SubmitOutcome.Submitted ?: return@inTransaction commitBatch(h, p, p.userId, uuid, rows, c, sha, reason, call.requestId, lc(null))
                return@inTransaction buildJsonObject {
                    put("batch_uuid", uuid.toString()); put("rows", rows.size); put("replayed", sub.replayed)
                    put("status", "pending_approval"); put("approval_request_id", sub.request.id); put("approval_request_uuid", sub.request.requestUuid.toString())
                }
            }
            commitBatch(h, p, p.userId, uuid, rows, c, sha, reason, call.requestId, lc(null))
        }
    }
}

/** The commit itself, shared by the direct path and the apply of an approved request: the batch record, the upserts, the audit row. */
private fun commitBatch(h: Handle, actor: AronPrincipal, makerId: Long, uuid: java.util.UUID, rows: List<ParsedRow>, c: Checked, sha: ByteArray, reason: String, requestId: String?, lc: LogCtx): JsonObject {
    val replaced = replaces(h, c)
    val before = replacedTotal(h, c)
    val old = storedQty(h, c)
    h.createUpdate("INSERT INTO app.route_target_batch (batch_uuid, content_sha256, row_count, committed_by) VALUES (:u, :h, :n, :by)")
        .bind("u", uuid).bind("h", sha).bind("n", rows.size).bind("by", makerId).execute()
    val batch = h.prepareBatch(
        "INSERT INTO app.route_monthly_target (route_id, sku_id, month, qty_base, batch_uuid, updated_by) VALUES (:r, :s, :m, :q, :b, :by) " +
            "ON CONFLICT (route_id, sku_id, month) DO UPDATE SET qty_base = EXCLUDED.qty_base, batch_uuid = EXCLUDED.batch_uuid, updated_by = EXCLUDED.updated_by, updated_at = now()",
    )
    c.ok.forEach { r -> batch.bind("r", c.routeIds.getValue(r.route!!)).bind("s", c.skuIds.getValue(r.sku!!)).bind("m", r.month).bind("q", r.qty!!).bind("b", uuid).bind("by", makerId).add() }
    batch.execute()
    TargetPortal.log(
        h,
        c.ok.map { r ->
            TargetPortal.Change("route_volume", "${r.route}|${r.sku}|${YearMonth.from(r.month!!)}", old[Triple(c.routeIds.getValue(r.route!!), c.skuIds.getValue(r.sku!!), r.month)]?.let { q -> TargetPortal.obj("qty_base" to q) }, TargetPortal.obj("qty_base" to r.qty!!), lc.correction(r.month))
        },
        uuid, lc.requestRowId, makerId, actor.userId, reason, lc.today,
    )
    AuditWriter.write(h, actor, "route_target", uuid.toString(), "upload", null, buildJsonObject {
        put("rows", rows.size); put("replaced_rows", replaced); put("replaced_total_qty_base", before); put("total_qty_base", c.ok.sumOf { it.qty!! })
        put("months", buildJsonArray { c.ok.mapNotNull { it.month }.distinct().sorted().forEach { m -> add(JsonPrimitive(YearMonth.from(m).toString())) } })
    }, reason, requestId)
    return buildJsonObject { put("batch_uuid", uuid.toString()); put("rows", rows.size); put("replayed", false) }
}

/** Subject type key of the route x SKU target commit in the approval engine. */
const val ROUTE_TARGET_SUBJECT = "route_target_commit"

/** What the request stores: the validated rows, sorted so the same batch in any order is the same payload, and the reason the maker gave. */
private fun payloadOf(c: Checked, reason: String): JsonObject = buildJsonObject {
    put("change_reason", reason)
    put("rows", buildJsonArray {
        c.ok.sortedWith(compareBy({ it.route }, { it.sku }, { it.month })).forEach { r ->
            add(buildJsonObject { put("route_code", r.route!!); put("sku_code", r.sku!!); put("month", YearMonth.from(r.month!!).toString()); put("qty_base", r.qty!!) })
        }
    })
}

/**
 * The reference subject of the approval engine (D-APPROVAL-CORE-03): the route x SKU target batch commit. Under a non-direct policy
 * `PUT /admin/route-targets` (dry_run false) validates the batch as before and then submits it; the final approval runs [apply], which
 * makes the same commit the direct path makes (same tables, same audit entity, `committed_by` and `updated_by` are the maker), in the
 * same transaction as the last decision. Under the direct policy (the default) the engine is not touched and nothing changes.
 */
class RouteTargetCommitSubject(private val clock: AronClock = AronClock.SYSTEM, private val config: ServerConfig? = null, private val reach: ReachResolver? = null) : ApprovalSubject {
    override val type: String = ROUTE_TARGET_SUBJECT

    private fun rowsOf(payload: JsonElement?): List<ParsedRow> = parseRows((payload as JsonObject)["rows"] as JsonArray)
    private fun reasonOf(payload: JsonElement?): String = ((payload as JsonObject)["change_reason"] as JsonPrimitive).content
    private fun month(): LocalDate = AdminSupport.today(clock).withDayOfMonth(1)

    /** The maker's reach as it is when the request is applied (a TSO, DMO or WM whose territory changed since submitting is refused); null for ADMIN and SUPERADMIN. */
    private fun makerScope(request: ApprovalRequestView): ((Long, Long) -> Boolean)? {
        val role = Role.entries.firstOrNull { it.wire == request.makerRole } ?: return { _, _ -> false }
        if (!TargetPortal.reachJudged(role)) return null
        val r = TargetPortal.makerReach(reach, request.makerUserId, request.makerRole, AdminSupport.today(clock)) ?: return { _, _ -> false }
        return { rid, zid -> r.coversRoute(rid, zid) }
    }

    override fun scopeZones(h: Handle, subjectId: String, payload: JsonElement?): Set<Long> {
        val codes = rowsOf(payload).mapNotNull { it.route }.distinct()
        if (codes.isEmpty()) return emptySet()
        return h.createQuery("SELECT DISTINCT zone_id FROM app.route WHERE code = ANY(:c)").bindArray("c", String::class.java, codes).mapTo(Long::class.java).list().toSet()
    }

    override fun summarize(h: Handle, subjectId: String, payload: JsonElement?): JsonObject {
        val rows = rowsOf(payload)
        val c = check(h, rows, month())
        return buildJsonObject {
            put("rows", rows.size); put("routes", rows.mapNotNull { it.route }.distinct().size); put("skus", rows.mapNotNull { it.sku }.distinct().size)
            put("months", buildJsonArray { rows.mapNotNull { it.month }.distinct().sorted().forEach { m -> add(JsonPrimitive(YearMonth.from(m).toString())) } })
            put("total_qty_base", rows.sumOf { it.qty ?: 0L }); put("replaced_rows", replaces(h, c)); put("replaced_total_qty_base", replacedTotal(h, c))
        }
    }

    /** The generic `POST /v1/admin/approvals` for this subject: `subject_id` is the batch uuid, the payload `{rows, change_reason}` is the upload body. */
    override fun prepareSubmit(h: Handle, actor: AronPrincipal, subjectId: String, subjectVersion: Int?, body: JsonObject?): PreparedSubmission {
        if (actor.role !in TargetPortal.entryRoles(config)) throw AdminSupport.forbidden("route targets are written by the roles of cfg.target.entry_roles")
        AdminSupport.uuid(subjectId, "body.subject_id")
        val arr = body?.get("rows") as? JsonArray ?: bad("body.payload.rows", "required")
        if (arr.size !in 1..TargetPortal.maxRows(config)) bad("body.payload.rows", "length")
        val rows = parseRows(arr)
        val reason = AdminSupport.reason((body["change_reason"] as? JsonPrimitive)?.takeIf { it.isString }?.content)
        AdminSupport.noNul("body.payload.change_reason", reason)
        if (!tableReady(h)) throw ApiProblem(ProblemCode.ERR_SERVICE_UNAVAILABLE, "route targets are not deployed in this environment")
        val callerReach = TargetPortal.callerReach(reach, actor, AdminSupport.today(clock))
        val c = check(h, rows, month(), callerReach?.let { r -> { rid, zid -> r.coversRoute(rid, zid) } })
        c.errors.firstOrNull { it.code == "out_of_scope" }?.let { throw TargetPortal.outOfScope("body.payload.rows/${it.row - 1}/route_code") }
        if (c.errors.isNotEmpty()) throw ApiProblem(ProblemCode.ERR_VALIDATION, "${c.errors.size} row errors", errors = c.errors.take(MAX_ERRORS).map { e ->
            FieldError("body.payload.rows/${e.row - 1}/" + when (e.column) { "route" -> "route_code"; "sku" -> "sku_code"; "quantity" -> "qty_base"; else -> "month" }, e.code)
        })
        return PreparedSubmission(payloadOf(c, reason))
    }

    override fun validateAtDecide(h: Handle, request: ApprovalRequestView) {
        if (!tableReady(h)) throw ApiProblem(ProblemCode.ERR_SERVICE_UNAVAILABLE, "route targets are not deployed in this environment")
        val uuid = AdminSupport.uuid(request.subjectId, "subject_id")
        val done = h.createQuery("SELECT EXISTS (SELECT 1 FROM app.route_target_batch WHERE batch_uuid = :u)").bind("u", uuid).mapTo(Boolean::class.java).one()
        if (done) throw ApiProblem(ProblemCode.ERR_CONFLICT, "the batch was already committed")
        val c = check(h, rowsOf(request.payload), month(), makerScope(request))
        if (c.errors.isNotEmpty()) throw ApiProblem(ProblemCode.ERR_CONFLICT, "${c.errors.size} rows are no longer valid or no longer in the maker's territory; submit the batch again")
    }

    override fun apply(h: Handle, request: ApprovalRequestView, actor: AronPrincipal) {
        lock(h)
        validateAtDecide(h, request)
        val rows = rowsOf(request.payload)
        val c = check(h, rows, month(), makerScope(request))
        commitBatch(h, actor, request.makerUserId, AdminSupport.uuid(request.subjectId, "subject_id"), rows, c, digest(rows), reasonOf(request.payload), null, LogCtx(request.id, TargetPortal.lockAfterStart(config), AdminSupport.today(clock)))
    }
}

private fun list(call: ApplicationCall, d: RouteTargetDeps): JsonElement {
    val p = call.principal
    if (p.role !in READERS + Role.NATIONAL + TargetPortal.entryRoles(d.config)) throw AdminSupport.forbidden("route targets are read by ADMIN, SUPERADMIN, SUPPORT, NATIONAL and the roles of cfg.target.entry_roles")
    val callerReach = if (p.role in READERS) null else TargetPortal.callerReach(d.reach, p, AdminSupport.today(d.clock))
    val monthRaw = call.request.queryParameters["month"]
    val month = if (monthRaw == null) currentMonth(d) else (monthRaw.takeIf { MONTH_RE.matches(it) } ?: bad("query.month")).let { YearMonth.parse(it).atDay(1) }
    val limit = AdminSupport.limit(call, 100, 500)
    val after = AdminSupport.decodeCursor(call, 2)
    return d.db.jdbi.withHandle<JsonElement, Exception> { h ->
        if (!tableReady(h)) throw ApiProblem(ProblemCode.ERR_SERVICE_UNAVAILABLE, "route targets are not deployed in this environment")
        val q = h.createQuery(
            "SELECT r.code AS route_code, r.name AS route_name, k.code AS sku_code, t.qty_base FROM app.route_monthly_target t JOIN app.route r ON r.id = t.route_id JOIN app.sku k ON k.id = t.sku_id " +
                "WHERE t.month = :m" + (if (callerReach != null && !callerReach.national) " AND r.zone_id = ANY(:zones)" else "") + (if (after != null) " AND (r.code COLLATE \"C\", k.code COLLATE \"C\") > (CAST(:rc AS text) COLLATE \"C\", CAST(:sc AS text) COLLATE \"C\")" else "") + " ORDER BY r.code COLLATE \"C\", k.code COLLATE \"C\" LIMIT :lim",
        ).bind("m", month).bind("lim", limit + 1)
        if (after != null) q.bind("rc", after[0]).bind("sc", after[1])
        if (callerReach != null && !callerReach.national) q.bindArray("zones", Long::class.javaObjectType, callerReach.zoneIds.toList())
        val rows = q.map { rs, _ -> Triple(rs.getString("route_code"), rs.getString("route_name"), rs.getString("sku_code") to rs.getLong("qty_base")) }.list()
        val page = rows.take(limit)
        buildJsonObject {
            put("items", buildJsonArray {
                page.forEach { (rc, rn, sk) -> add(buildJsonObject { put("route_code", rc); put("route_name", rn); put("sku_code", sk.first); put("month", YearMonth.from(month).toString()); put("qty_base", sk.second) }) }
            })
            if (rows.size > limit) put("next_cursor", AdminSupport.encodeCursor(page.last().first, page.last().third.first)) else put("next_cursor", JsonNull)
        }
    }
}
