package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.backend.config.AuditWriter
import com.aktcl.aron.backend.masterdata.AdminSupport.bad
import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AronPrincipal
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.Reach
import com.aktcl.aron.backend.platform.ReachResolver
import com.aktcl.aron.backend.platform.ServerConfig
import com.aktcl.aron.backend.platform.approval.ApprovalLevel
import com.aktcl.aron.backend.platform.approval.ApprovalPolicy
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
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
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
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.dhatim.fastexcel.Workbook
import org.jdbi.v3.core.Handle
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale
import java.util.UUID

/**
 * Lane targets-parity (owner ruling 2 of 2026-12-04, D-TARGET-SET-01..): the route-wise monthly target of a territory as ONE submission.
 * The TSO opens the prepared grid of his territory and month (`GET .../grid`, [TargetGrid]) or downloads it as a workbook (`GET .../template`), types the
 * target per route and variant, and the portal sends the rows with the hash of the grid they were typed into
 * (`PUT /admin/territory-target-sets`, `dry_run` first, then the commit). The commit is one request of the approval engine (subject type
 * [TERRITORY_TARGET_SET_SUBJECT]: the DMO of the division, the Wing Manager of the wing, then the Target Portal Owner). The final approval writes the lines to
 * `app.route_monthly_target`, the table every dashboard and app already reads; a rejection returns the set to the TSO with the reason.
 * `GET /admin/territory-target-sets` is one row per territory in the caller's reach (the approval panel and the Target Allocation Report);
 * `GET .../allocation-report` is that report as the workbook the current portal exports. Scope is judged on the server from the caller's reach.
 */
fun Route.territoryTargetSetRoutes(d: RouteTargetDeps) {
    authenticated(d.guard) {
        get("/admin/territory-target-sets") { call.respond(setList(call, d)) }
        get("/admin/territory-target-sets/template") {
            val (name, bytes) = setTemplate(call, d)
            call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"$name\"")
            call.respondBytes(bytes, XLSX_TYPE)
        }
        get("/admin/territory-target-sets/allocation-report") {
            val (name, bytes) = allocationReport(call, d)
            call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"$name\"")
            call.respondBytes(bytes, XLSX_TYPE)
        }
        put("/admin/territory-target-sets") { call.respond(setPut(call, d)) }
        get("/admin/territory-target-sets/grid") { call.respond(setGrid(call, d)) }
        delete("/admin/territory-target-sets/{set_id}") { call.respond(setDelete(call, d)) }
        territoryTargetReviseRoutes(d)
    }
}

/** Subject type key of a territory target set in the approval engine. */
const val TERRITORY_TARGET_SET_SUBJECT = "territory_target_set"

private val XLSX_TYPE = ContentType.parse("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")

/** Who submits a set: the TSO of the territory, or a head-office ADMIN with the targets module (the Target Portal Owner) and the SUPERADMIN. */
internal val SET_ENTRY_ROLES = setOf(Role.TSO, Role.ADMIN, Role.SUPERADMIN)
private val SET_READ_ROLES = setOf(Role.TSO, Role.DMO, Role.WM, Role.NATIONAL, Role.ADMIN, Role.SUPERADMIN, Role.SUPPORT)
internal const val SET_MAX_QTY = 1_000_000_000L
private const val SET_MAX_ERRORS = 1000
private const val SET_MAX_BODY_BYTES = 4L * 1024 * 1024
internal val SET_MONTH_RE = Regex("^[0-9]{4}-(0[1-9]|1[0-2])$")
private val SET_INT_RE = Regex("^(0|[1-9][0-9]{0,17})$")
private val SET_SELLING_KINDS = listOf("sr", "normal", "manual")

/** The reason stored for a submission that names none (contract 1.67.0). */
internal const val SET_DEFAULT_REASON = "Monthly target submitted for approval"

/** Headers of the Target Allocation Report and the text rule every workbook of this module follows. */
internal object TerritoryTargetSheet {
    val REPORT_HEADERS = listOf("Wing", "Division", "Territory", "Target Name", "Start Date", "End Date", "DMO Status", "WM Status", "National Status", "Upload Status")

    /** A text cell never starts a formula (CSV and formula injection). */
    fun text(s: String): String {
        val first = s.trimStart(' ').firstOrNull() ?: return s
        return if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r' || first == '\n') "'$s" else s
    }
}

internal object TerritoryTargets {
    class Territory(val id: Long, val code: String, val name: String, val divisionName: String, val wingName: String, val zones: Set<Long>)

    fun territory(h: Handle, id: Long): Territory? {
        val zones = h.createQuery("SELECT id FROM app.zone WHERE territory_id = :t").bind("t", id).mapTo(Long::class.java).list().toSet()
        return h.createQuery("SELECT t.id, t.code, t.name, d.name, w.name FROM app.territory t JOIN app.division d ON d.id = t.division_id JOIN app.wing w ON w.id = d.wing_id WHERE t.id = :t")
            .bind("t", id).map { rs, _ -> Territory(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), zones) }.findOne().orElse(null)
    }

    /** [reach] null = national by role (ADMIN, SUPERADMIN). A TSO, DMO or WM must cover every zone of the territory; a territory without zones is for national reach only. */
    fun inReach(t: Territory, reach: Reach?): Boolean = reach == null || reach.national || (t.zones.isNotEmpty() && reach.zoneIds.containsAll(t.zones))

    /** The name the vendor stores and the reports print (two spaces before the second and after the third hyphen, as stored). */
    fun setName(territoryName: String, month: LocalDate): String =
        "Territory - $territoryName  - Route Wise Target of -  ${month.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)}-${month.year}"

    fun subjectId(territoryId: Long, month: LocalDate): String = "$territoryId:${YearMonth.from(month)}"

    fun lock(h: Handle, territoryId: Long, month: LocalDate) {
        h.createQuery("SELECT pg_advisory_xact_lock(hashtextextended(:k, 0))").bind("k", "territory-target-set:$territoryId:$month").mapTo(String::class.java).findOne()
    }
}

private class SetRow(val index: Int, val route: String?, val variantId: Long?, val qty: Long?)
private class SetError(val row: Int, val column: String, val code: String, val route: String? = null)
internal class SetLine(val routeId: Long, val routeCode: String, val variantId: Long, val qty: Long, val srUserId: Long?)
private class SetChecked(val errors: List<SetError>, val warnings: List<Pair<String, String>>, val lines: List<SetLine>)

private fun parseSetRows(arr: JsonArray): List<SetRow> = arr.mapIndexed { i, el ->
    val o = el as? JsonObject ?: bad("body.rows/$i", "invalid_type")
    o.keys.firstOrNull { it !in setOf("route_code", "variant_id", "qty_base") }?.let { bad("body.rows/$i/$it", "unknown_member") }
    val route = (o["route_code"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() && it.length <= 40 && '\u0000' !in it }
    // An integer only: 12.5, "12", true, null and 1e3 are not numbers here.
    fun int(k: String): Long? = (o[k] as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.content?.takeIf { c -> SET_INT_RE.matches(c) }?.toLongOrNull()
    SetRow(i, route, int("variant_id")?.takeIf { it >= 1 }, int("qty_base")?.takeIf { it in 0..SET_MAX_QTY })
}

/**
 * Judges the rows of one territory: a route must be an active selling route of the territory, a variant an active variant with an active SKU, a quantity an
 * integer of 0 to 1,000,000,000 base units (0 = no target for the cell) and a (route, variant) pair may come once. The lines are the valid cells above zero.
 */
private fun checkSet(h: Handle, territoryId: Long, rows: List<SetRow>, today: LocalDate): SetChecked {
    val routes = HashMap<String, Triple<Long, String, Long>>()
    h.createQuery("SELECT r.id, r.code, r.kind, z.territory_id FROM app.route r JOIN app.zone z ON z.id = r.zone_id WHERE r.code = ANY(:c) AND r.status = 'active'")
        .bindArray("c", String::class.java, rows.mapNotNull { it.route }.distinct())
        .map { rs, _ -> rs.getString(2) to Triple(rs.getLong(1), rs.getString(3), rs.getLong(4)) }.list().forEach { routes[it.first] = it.second }
    val variants = h.createQuery(
        "SELECT n.id FROM app.product_node n WHERE n.id = ANY(:v) AND n.level = 'variant' AND n.status = 'active' AND EXISTS (SELECT 1 FROM app.sku s WHERE s.variant_id = n.id AND s.status = 'active')",
    ).bindArray("v", Long::class.javaObjectType, rows.mapNotNull { it.variantId }.distinct()).mapTo(Long::class.java).list().toSet()
    val srs = HashMap<Long, Long>()
    h.createQuery("SELECT ra.route_id, ra.user_id FROM app.route_assignment ra WHERE ra.route_id = ANY(:r) AND ra.kind = 'primary' AND ra.valid_from <= :d AND (ra.valid_to IS NULL OR ra.valid_to > :d)")
        .bindArray("r", Long::class.javaObjectType, routes.values.map { it.first }).bind("d", today)
        .map { rs, _ -> rs.getLong(1) to rs.getLong(2) }.list().forEach { srs[it.first] = it.second }
    val errors = ArrayList<SetError>()
    val lines = ArrayList<SetLine>()
    val seen = HashSet<Pair<String, Long>>()
    for (r in rows) {
        val row = r.index + 1
        var failed = false
        val rt = r.route?.let { routes[it] }
        if (rt == null) { errors += SetError(row, "route", "unknown_route"); failed = true }
        else if (rt.second !in SET_SELLING_KINDS) { errors += SetError(row, "route", "not_selling_route"); failed = true }
        else if (rt.third != territoryId) { errors += SetError(row, "route", "route_not_in_territory"); failed = true }
        if (r.variantId == null || r.variantId !in variants) { errors += SetError(row, "variant", "unknown_variant"); failed = true }
        if (r.qty == null) { errors += SetError(row, "quantity", "invalid_quantity"); failed = true }
        if (!failed && !seen.add(r.route!! to r.variantId!!)) { errors += SetError(row, "route", "duplicate_row"); failed = true }
        if (!failed && r.qty!! > 0) lines += SetLine(rt!!.first, r.route!!, r.variantId!!, r.qty, srs[rt.first])
    }
    val warnings = lines.filter { it.srUserId == null }.map { it.routeCode }.distinct().sorted().map { it to "route_has_no_sr" }
    return SetChecked(errors, warnings, lines.sortedWith(compareBy({ it.routeCode }, { it.variantId })))
}

private fun linesJson(lines: List<SetLine>): JsonArray = buildJsonArray {
    lines.forEach { l ->
        add(buildJsonObject {
            put("route_id", l.routeId); put("route_code", l.routeCode); put("variant_id", l.variantId); put("qty_base", l.qty)
            put("sr_user_id", l.srUserId?.let { JsonPrimitive(it) } ?: JsonNull)
        })
    }
}

internal fun linesOf(text: String): List<SetLine> = (Json.parseToJsonElement(text) as JsonArray).map { e ->
    val o = e as JsonObject
    fun long(k: String) = (o.getValue(k) as JsonPrimitive).content.toLong()
    SetLine(long("route_id"), (o.getValue("route_code") as JsonPrimitive).content, long("variant_id"), long("qty_base"), (o["sr_user_id"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toLongOrNull())
}

private val GRID_SHA_RE = Regex("^[0-9a-f]{64}$")

private fun gridOf(h: Handle, territoryId: Long, month: LocalDate, sha: String?): TargetGrid.Snapshot? = sha?.let {
    TargetGrid.byHash(h, territoryId, month, it) ?: throw ApiProblem(ProblemCode.ERR_CONFLICT, "the grid of this file is not a grid of the territory and month; download the sample again", errors = listOf(FieldError("body.grid_sha256", "unknown_grid")))
}

/** Every route of the grid must come back at least once (row 0 names the missing route's code in [SetError.route]) and no variant may be outside the grid. */
private fun againstGrid(c: SetChecked, rows: List<SetRow>, grid: TargetGrid.Snapshot?): SetChecked {
    if (grid == null) return c
    val sent = rows.mapNotNull { it.route }.toSet()
    val variants = grid.variants.map { it.getValue("id").jsonPrimitive.long }.toSet()
    val missing = grid.routes.map { it.getValue("code").jsonPrimitive.content }.filter { it !in sent }.map { SetError(0, "route", "missing_route", it) }
    val outside = rows.filter { it.variantId != null && it.variantId !in variants }.map { SetError(it.index + 1, "variant", "variant_not_in_grid") }
    val known = c.errors.map { it.row to it.column }.toSet()
    return SetChecked(missing + c.errors + outside.filter { (it.row to it.column) !in known }, c.warnings, c.lines)
}

/**
 * Owner's rule (handover 5.4): a submission may be replaced only while no level has approved it; an approved target is opened again by a revise request that
 * went through the three levels, after which the TSO deletes it.
 */
private fun requireOpenForSubmit(h: Handle, territoryId: Long, month: LocalDate) {
    val state = h.createQuery(
        "SELECT CASE WHEN s.status = 'approved' THEN 'revise_required' WHEN EXISTS (SELECT 1 FROM app.approval_decision d WHERE d.request_id = s.approval_request_id) THEN 'approval_started' END " +
            "FROM app.territory_target_set s WHERE s.territory_id = :t AND s.month = :m AND s.status IN ('approved', 'pending_approval') ORDER BY s.revision_no DESC LIMIT 1",
    ).bind("t", territoryId).bind("m", month).mapTo(String::class.java).findOne().orElse(null) ?: return
    throw ApiProblem(ProblemCode.ERR_CONFLICT, if (state == "revise_required") "the target is approved; ask for a revision first" else "an approval level has already approved this target", errors = listOf(FieldError("body.month", state)))
}

private fun fieldErrors(c: SetChecked): List<FieldError> = c.errors.take(SET_MAX_ERRORS).map { e ->
    if (e.row == 0) FieldError("body.rows", e.code, e.route) else FieldError("body.rows/${e.row - 1}/" + when (e.column) { "route" -> "route_code"; "variant" -> "variant_id"; else -> "qty_base" }, e.code)
}

private suspend fun setPut(call: ApplicationCall, d: RouteTargetDeps): JsonElement {
    val p = call.principal
    if (p.role !in SET_ENTRY_ROLES) throw AdminSupport.forbidden("a territory target set is submitted by the TSO of the territory or by the Target Portal Owner")
    val body = call.receiveStrict(JsonObject.serializer(), SET_MAX_BODY_BYTES)
    body.keys.firstOrNull { it !in setOf("batch_uuid", "territory_id", "month", "source", "rows", "dry_run", "change_reason", "preview_sha256", "grid_sha256") }?.let { bad("body.$it", "unknown_member") }
    val uuid = AdminSupport.uuid((body["batch_uuid"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: bad("body.batch_uuid", "required"), "body.batch_uuid")
    val dry = (body["dry_run"] as? JsonPrimitive)?.takeIf { !it.isString }?.content.let { when (it) { "true" -> true; "false" -> false; else -> bad("body.dry_run", "required") } }
    val territoryId = (body["territory_id"] as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.content?.takeIf { SET_INT_RE.matches(it) }?.toLongOrNull()?.takeIf { it >= 1 } ?: bad("body.territory_id", "required")
    val monthRaw = (body["month"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: bad("body.month", "required")
    val month = monthRaw.takeIf { SET_MONTH_RE.matches(it) }?.let { YearMonth.parse(it).atDay(1) } ?: bad("body.month")
    val source = body["source"]?.let { s -> (s as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it == "grid" || it == "excel" } ?: bad("body.source") } ?: "excel"
    val arr = body["rows"] as? JsonArray ?: bad("body.rows", "required")
    if (arr.size !in 1..TargetPortal.maxRows(d.config)) bad("body.rows", "length")
    val rows = parseSetRows(arr)
    val preview = TargetPortal.previewHashOf(body)
    // The grid the figures were typed into (D-TARGET-ENGINE-03): its history is locked, so a submission names it and every route of it must come back.
    val gridSha = body["grid_sha256"]?.takeIf { it !is JsonNull }?.let { e -> (e as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { GRID_SHA_RE.matches(it) } ?: bad("body.grid_sha256") }
    val parts = listOf<Pair<String, JsonElement?>>("territory_id" to JsonPrimitive(territoryId), "month" to JsonPrimitive(monthRaw), "rows" to arr) + (gridSha?.let { listOf("grid_sha256" to JsonPrimitive(it)) } ?: emptyList())
    val hash = TargetPortal.contentHash(*parts.toTypedArray())
    val today = AdminSupport.today(d.clock)
    val reach = TargetPortal.callerReach(d.reach, p, today)
    fun territoryOf(h: Handle): TerritoryTargets.Territory {
        val t = TerritoryTargets.territory(h, territoryId) ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "territory $territoryId")
        if (!TerritoryTargets.inReach(t, reach)) throw TargetPortal.outOfScope("body.territory_id")
        return t
    }
    fun answer(t: TerritoryTargets.Territory, c: SetChecked, dryRun: Boolean, more: Map<String, JsonElement>): JsonObject = JsonObject(
        buildJsonObject {
            put("batch_uuid", uuid.toString()); put("dry_run", dryRun); put("territory_id", t.id); put("month", monthRaw); put("target_name", TerritoryTargets.setName(t.name, month))
            put("rows", rows.size); put("lines", c.lines.size); put("routes", c.lines.map { it.routeId }.distinct().size); put("variants", c.lines.map { it.variantId }.distinct().size)
            put("total_qty_base", c.lines.sumOf { it.qty })
            put("errors", buildJsonArray { c.errors.take(SET_MAX_ERRORS).forEach { e -> add(buildJsonObject { put("row", e.row); put("column", e.column); put("code", e.code); if (e.route != null) put("route_code", e.route) }) } })
            put("errors_truncated", c.errors.size > SET_MAX_ERRORS)
            put("warnings", buildJsonArray { c.warnings.forEach { (route, code) -> add(buildJsonObject { put("route_code", route); put("code", code) }) } })
            put("content_sha256", hash); put("replayed", false)
        } + more,
    )
    if (dry) return d.db.jdbi.withHandle<JsonElement, Exception> { h ->
        val t = territoryOf(h)
        val c = againstGrid(checkSet(h, t.id, rows, today), rows, gridOf(h, t.id, month, gridSha))
        val all = if (month.isBefore(today.withDayOfMonth(1))) SetChecked(listOf(SetError(0, "month", "past_month")) + c.errors, c.warnings, c.lines) else c
        answer(t, all, true, emptyMap())
    }
    if (month.isBefore(today.withDayOfMonth(1))) bad("body.month", "past_month")
    // Lane portal-familiarity (contract 1.67.0, D-PORTAL-FAM-04): the current portal asks no reason on upload, so a submission may come without one and the
    // standard line is stored (the column, the approval request and the change log keep a reason). A reason that is sent is judged as before (10 to 500 characters).
    val reasonRaw = body["change_reason"]?.takeIf { it !is JsonNull }
    val reason = if (reasonRaw == null) SET_DEFAULT_REASON else AdminSupport.reason((reasonRaw as? JsonPrimitive)?.takeIf { it.isString }?.content)
    AdminSupport.noNul("body.change_reason", reason)
    val approvals = d.approvals ?: throw ApiProblem(ProblemCode.ERR_SERVICE_UNAVAILABLE, "the approval engine is not available in this environment")
    return admWrite {
        d.db.jdbi.inTransaction<JsonElement, Exception> { h ->
            val t = territoryOf(h)
            TerritoryTargets.lock(h, t.id, month)
            // Replay first: the stored submission answers before anything is judged again.
            h.createQuery("SELECT id, content_sha256, created_by, status, approval_request_id FROM app.territory_target_set WHERE batch_uuid = :u").bind("u", uuid)
                .map { rs, _ -> arrayOf<Any?>(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getString(4), rs.getObject(5) as Long?) }.findOne().orElse(null)?.let { s ->
                    if (s[1] != hash || s[2] != p.userId) throw ApiProblem(ProblemCode.ERR_CONFLICT, "batch_uuid was already used for a different submission")
                    return@inTransaction buildJsonObject {
                        put("batch_uuid", uuid.toString()); put("dry_run", false); put("territory_id", t.id); put("month", monthRaw); put("rows", rows.size); put("content_sha256", hash)
                        put("set_id", s[0] as Long); put("status", s[3] as String); put("approval_request_id", (s[4] as Long?)?.let { JsonPrimitive(it) } ?: JsonNull); put("replayed", true)
                    }
                }
            requireOpenForSubmit(h, t.id, month)
            val grid = gridOf(h, t.id, month, gridSha)
            val c = againstGrid(checkSet(h, t.id, rows, today), rows, grid)
            if (c.errors.isNotEmpty()) throw ApiProblem(ProblemCode.ERR_VALIDATION, "${c.errors.size} row errors", errors = fieldErrors(c))
            if (c.lines.isEmpty()) bad("body.rows", "empty_set")
            TargetPortal.requireSamePreview(preview, hash)
            val name = TerritoryTargets.setName(t.name, month)
            val lines = linesJson(c.lines)
            val payload = buildJsonObject { put("name", name); put("change_reason", reason); put("batch_uuid", uuid.toString()); put("lines", lines) }
            val sub = approvals.submit(h, p, SubmitInput(uuid, TERRITORY_TARGET_SET_SUBJECT, TerritoryTargets.subjectId(t.id, month), null, payload, reason, null), call.requestId) as? SubmitOutcome.Submitted
            val revision = h.createQuery("SELECT COALESCE(max(revision_no), 0) + 1 FROM app.territory_target_set WHERE territory_id = :t AND month = :m").bind("t", t.id).bind("m", month).mapTo(Int::class.java).one()
            val setId = h.createQuery(
                "INSERT INTO app.territory_target_set (territory_id, month, revision_no, name, status, source, batch_uuid, content_sha256, lines, lines_count, total_qty_base, change_reason, approval_request_id, created_by, business_date) " +
                    "VALUES (:t, :m, :rev, :name, 'pending_approval', :src, :u, :hash, CAST(:lines AS jsonb), :n, :total, :reason, :req, :by, :bd) RETURNING id",
            ).bind("t", t.id).bind("m", month).bind("rev", revision).bind("name", name).bind("src", source).bind("u", uuid).bind("hash", hash).bind("lines", lines.toString()).bind("n", c.lines.size)
                .bind("total", c.lines.sumOf { it.qty }).bind("reason", reason).bind("req", sub?.request?.id).bind("by", p.userId).bind("bd", today).mapTo(Long::class.java).one()
            if (grid != null) h.createUpdate("INSERT INTO app.territory_target_set_grid (set_id, grid_id, memo_lines) VALUES (:s, :g, CAST(:memo AS jsonb))")
                .bind("s", setId).bind("g", grid.id).bind("memo", TargetGrid.memoJson(TargetGrid.memoLines(grid)).toString()).execute()
            // A direct policy (stored by the SUPERADMIN in the portal) commits at once; the default chain leaves the set pending.
            if (sub == null) applySet(h, setId, p, null, call.requestId, LogCtx(null, TargetPortal.lockAfterStart(d.config), today))
            answer(t, c, false, mapOf(
                "set_id" to JsonPrimitive(setId), "status" to JsonPrimitive(if (sub == null) "approved" else "pending_approval"),
                "approval_request_id" to (sub?.request?.id?.let { JsonPrimitive(it) } ?: JsonNull),
            ))
        }
    }
}

/**
 * The final step: the lines of the set become the route targets of the territory and month. A variant target is carried by the variant's lowest-id active SKU
 * (else its lowest id) in `app.route_monthly_target`, so every reader that adds up to the variant or above shows the exact figure (D-TARGET-SET-02). The set
 * is a full snapshot: a target row of the territory and month that the set does not name becomes zero. One change-log line per changed cell, one audit row.
 */
private fun applySet(h: Handle, setId: Long, actor: AronPrincipal, requestRowId: Long?, requestId: String?, lc: LogCtx) {
    class Stored(val territoryId: Long, val month: LocalDate, val batch: UUID, val hash: String, val lines: String, val reason: String, val maker: Long, val status: String, val memo: String?)
    val s = h.createQuery("SELECT territory_id, month, batch_uuid, content_sha256, lines::text, change_reason, created_by, status, (SELECT g.memo_lines::text FROM app.territory_target_set_grid g WHERE g.set_id = :i) FROM app.territory_target_set WHERE id = :i FOR UPDATE").bind("i", setId)
        .map { rs, _ -> Stored(rs.getLong(1), rs.getObject(2, LocalDate::class.java), rs.getObject(3, UUID::class.java), rs.getString(4), rs.getString(5), rs.getString(6), rs.getLong(7), rs.getString(8), rs.getString(9)) }.one()
    if (s.status != "pending_approval") throw ApiProblem(ProblemCode.ERR_CONFLICT, "the target set is already ${s.status}")
    val lines = linesOf(s.lines)
    val carriers = HashMap<Long, Pair<Long, String>>()
    h.createQuery("SELECT DISTINCT ON (k.variant_id) k.variant_id, k.id, k.code FROM app.sku k WHERE k.variant_id = ANY(:v) ORDER BY k.variant_id, (k.status = 'active') DESC, k.id")
        .bindArray("v", Long::class.javaObjectType, lines.map { it.variantId }.distinct()).map { rs, _ -> rs.getLong(1) to (rs.getLong(2) to rs.getString(3)) }.list().forEach { carriers[it.first] = it.second }
    lines.firstOrNull { it.variantId !in carriers }?.let { throw ApiProblem(ProblemCode.ERR_CONFLICT, "variant ${it.variantId} has no SKU any more; submit the set again") }
    class Cell(val routeId: Long, val skuId: Long, val routeCode: String, val skuCode: String, val old: Long?, val new: Long)
    val old = HashMap<Pair<Long, Long>, Triple<Long, String, String>>()
    h.createQuery(
        "SELECT t.route_id, t.sku_id, t.qty_base, r.code, k.code FROM app.route_monthly_target t JOIN app.route r ON r.id = t.route_id JOIN app.zone z ON z.id = r.zone_id JOIN app.sku k ON k.id = t.sku_id " +
            "WHERE z.territory_id = :t AND t.month = :m",
    ).bind("t", s.territoryId).bind("m", s.month).map { rs, _ -> (rs.getLong(1) to rs.getLong(2)) to Triple(rs.getLong(3), rs.getString(4), rs.getString(5)) }.list().forEach { old[it.first] = it.second }
    val cells = ArrayList<Cell>()
    val named = HashSet<Pair<Long, Long>>()
    lines.forEach { l ->
        val (skuId, skuCode) = carriers.getValue(l.variantId)
        named += l.routeId to skuId
        cells += Cell(l.routeId, skuId, l.routeCode, skuCode, old[l.routeId to skuId]?.first, l.qty)
    }
    // Full snapshot: what the territory had for the month and the set does not name is no target any more.
    old.forEach { (key, v) -> if (key !in named && v.first != 0L) cells += Cell(key.first, key.second, v.second, v.third, v.first, 0L) }
    h.createUpdate("INSERT INTO app.route_target_batch (batch_uuid, content_sha256, row_count, committed_by) VALUES (:u, decode(:h, 'hex'), :n, :by)")
        .bind("u", s.batch).bind("h", s.hash).bind("n", cells.size.coerceIn(1, TargetPortal.ROW_CAP)).bind("by", s.maker).execute()
    val batch = h.prepareBatch(
        "INSERT INTO app.route_monthly_target (route_id, sku_id, month, qty_base, batch_uuid, updated_by) VALUES (:r, :s, :m, :q, :b, :by) " +
            "ON CONFLICT (route_id, sku_id, month) DO UPDATE SET qty_base = EXCLUDED.qty_base, batch_uuid = EXCLUDED.batch_uuid, updated_by = EXCLUDED.updated_by, updated_at = now()",
    )
    cells.forEach { c -> batch.bind("r", c.routeId).bind("s", c.skuId).bind("m", s.month).bind("q", c.new).bind("b", s.batch).bind("by", s.maker).add() }
    batch.execute()
    val ym = YearMonth.from(s.month)
    val memo = s.memo?.let { writeMemoTargets(h, s.territoryId, s.month, TargetGrid.memoLinesOf(it), s.batch, s.maker) }.orEmpty()
    TargetPortal.log(
        h,
        cells.map { c -> TargetPortal.Change("route_volume", "${c.routeCode}|${c.skuCode}|$ym", c.old?.let { q -> TargetPortal.obj("qty_base" to q) }, TargetPortal.obj("qty_base" to c.new), lc.correction(s.month)) } +
            memo.map { TargetPortal.Change("route_kpi_brand", "${it.route}|${it.brand}|$ym", it.old?.let { o -> TargetPortal.obj("memo_target" to o) }, TargetPortal.obj("memo_target" to it.new), lc.correction(s.month)) },
        s.batch, requestRowId, s.maker, actor.userId, s.reason, lc.today,
    )
    h.createUpdate("UPDATE app.territory_target_set SET status = 'superseded', closed_at = now() WHERE territory_id = :t AND month = :m AND status = 'approved'").bind("t", s.territoryId).bind("m", s.month).execute()
    h.createUpdate("UPDATE app.territory_target_set SET status = 'approved', applied_at = now() WHERE id = :i").bind("i", setId).execute()
    AuditWriter.write(h, actor, "territory_target_set", setId.toString(), "apply", null, buildJsonObject {
        put("territory_id", s.territoryId); put("month", ym.toString()); put("lines", lines.size); put("total_qty_base", lines.sumOf { it.qty })
        put("zeroed_rows", cells.count { it.new == 0L }); put("maker_user_id", s.maker)
    }, s.reason, requestId)
}

internal class MemoChange(val route: String, val brand: String, val old: Int?, val new: Int)

/**
 * The memo targets of a set become the route's memo targets per variant, and their sum per brand the memo target of `app.route_brand_kpi_target` (the KPI amount
 * of that row is another lane's figure and stays). A full snapshot: a variant of the territory and month the set does not name becomes zero.
 */
internal fun writeMemoTargets(h: Handle, territoryId: Long, month: LocalDate, lines: List<TargetGrid.MemoLine>, batchUuid: UUID, maker: Long): List<MemoChange> {
    h.createUpdate("UPDATE app.route_variant_memo_target x SET memo_target = 0, batch_uuid = :b, updated_by = :by, updated_at = now() FROM app.route r JOIN app.zone z ON z.id = r.zone_id WHERE r.id = x.route_id AND z.territory_id = :t AND x.month = :m AND x.memo_target <> 0")
        .bind("b", batchUuid).bind("by", maker).bind("t", territoryId).bind("m", month).execute()
    val live = lines.filter { it.memoTarget > 0 }
    if (live.isNotEmpty()) {
        val b = h.prepareBatch(
            "INSERT INTO app.route_variant_memo_target (route_id, variant_id, month, memo_target, batch_uuid, updated_by) VALUES (:r, :v, :m, :q, :b, :by) " +
                "ON CONFLICT (route_id, variant_id, month) DO UPDATE SET memo_target = EXCLUDED.memo_target, batch_uuid = EXCLUDED.batch_uuid, updated_by = EXCLUDED.updated_by, updated_at = now()",
        )
        live.forEach { l -> b.bind("r", l.routeId).bind("v", l.variantId).bind("m", month).bind("q", l.memoTarget.coerceAtMost(1_000_000)).bind("b", batchUuid).bind("by", maker).add() }
        b.execute()
    }
    val changes = h.createQuery(
        "WITH n AS (SELECT x.route_id, v.parent_id AS brand_id, least(sum(x.memo_target), 1000000)::int AS memo FROM app.route_variant_memo_target x JOIN app.product_node v ON v.id = x.variant_id " +
            "JOIN app.route r ON r.id = x.route_id JOIN app.zone z ON z.id = r.zone_id WHERE z.territory_id = :t AND x.month = :m GROUP BY 1, 2) " +
            "SELECT n.route_id, n.brand_id, r.code, coalesce(p.code, p.name), o.memo_target, n.memo FROM n JOIN app.route r ON r.id = n.route_id JOIN app.product_node p ON p.id = n.brand_id " +
            "LEFT JOIN app.route_brand_kpi_target o ON o.route_id = n.route_id AND o.brand_id = n.brand_id AND o.month = :m WHERE o.memo_target IS DISTINCT FROM n.memo",
    ).bind("t", territoryId).bind("m", month).map { rs, _ -> Triple(rs.getLong(1), rs.getLong(2), MemoChange(rs.getString(3), rs.getString(4), rs.getObject(5) as Int?, rs.getInt(6))) }.list()
    if (changes.isEmpty()) return emptyList()
    val k = h.prepareBatch(
        "INSERT INTO app.route_brand_kpi_target (route_id, brand_id, month, memo_target, batch_uuid, updated_by) VALUES (:r, :p, :m, :q, :b, :by) " +
            "ON CONFLICT (route_id, brand_id, month) DO UPDATE SET memo_target = EXCLUDED.memo_target, batch_uuid = EXCLUDED.batch_uuid, updated_by = EXCLUDED.updated_by, updated_at = now()",
    )
    changes.forEach { (r, p, c) -> k.bind("r", r).bind("p", p).bind("m", month).bind("q", c.new).bind("b", batchUuid).bind("by", maker).add() }
    k.execute()
    return changes.map { it.third }
}

/**
 * The approval subject of a territory target set. Subject id `<territory_id>:<YYYY-MM>`: the engine's one-pending-per-subject rule gives one pending set per
 * territory and month (the maker's own earlier request is superseded by a new one). The built-in default policy is the owner's chain (ruling 2): the DMO of the
 * division, the Wing Manager of the wing, then the Target Portal Owner (an ADMIN with the approvals and the targets write, or the SUPERADMIN), each judged by
 * reach on the server (`scope_rule`). The SUPERADMIN can store another chain in the approval-policy page; a stored version replaces the default.
 */
class TerritoryTargetSetSubject(private val clock: AronClock = AronClock.SYSTEM, private val config: ServerConfig? = null, private val reach: ReachResolver? = null) : ApprovalSubject {
    override val type: String = TERRITORY_TARGET_SET_SUBJECT

    private fun parts(subjectId: String): Pair<Long, LocalDate> {
        val tid = subjectId.substringBefore(':').toLongOrNull()
        val month = subjectId.substringAfter(':', "").takeIf { SET_MONTH_RE.matches(it) }?.let { YearMonth.parse(it).atDay(1) }
        if (tid == null || month == null) throw ApiProblem(ProblemCode.ERR_VALIDATION, "invalid subject_id", errors = listOf(FieldError("body.subject_id", "invalid_value")))
        return tid to month
    }

    override fun defaultPolicy(): ApprovalPolicy = ApprovalPolicy(
        subjectType = type, version = 0, mode = "maker_checker",
        levels = listOf(ApprovalLevel(listOf(Role.DMO.wire)), ApprovalLevel(listOf(Role.WM.wire)), ApprovalLevel(listOf(Role.NATIONAL.wire, Role.ADMIN.wire, Role.SUPERADMIN.wire))),
        valueBands = emptyList(), scopeRule = true, distinctApprovers = true, fallbackUserId = null, expireAfterDays = null, effectiveFrom = null,
    )

    override fun scopeZones(h: Handle, subjectId: String, payload: JsonElement?): Set<Long> =
        h.createQuery("SELECT id FROM app.zone WHERE territory_id = :t").bind("t", parts(subjectId).first).mapTo(Long::class.java).list().toSet()

    override fun summarize(h: Handle, subjectId: String, payload: JsonElement?): JsonObject {
        val (tid, month) = parts(subjectId)
        val o = payload as JsonObject
        val lines = linesOf(o.getValue("lines").toString())
        val code = h.createQuery("SELECT code FROM app.territory WHERE id = :t").bind("t", tid).mapTo(String::class.java).findOne().orElse("")
        return buildJsonObject {
            put("name", (o.getValue("name") as JsonPrimitive).content); put("month", YearMonth.from(month).toString()); put("territory_code", code)
            put("rows", lines.size); put("routes", lines.map { it.routeId }.distinct().size); put("variants", lines.map { it.variantId }.distinct().size); put("total_qty_base", lines.sumOf { it.qty })
        }
    }

    private fun setIdOf(h: Handle, request: ApprovalRequestView): Long =
        h.createQuery("SELECT id FROM app.territory_target_set WHERE approval_request_id = :r").bind("r", request.id).mapTo(Long::class.java).findOne().orElse(null)
            ?: throw ApiProblem(ProblemCode.ERR_CONFLICT, "the target set of this request does not exist")

    override fun validateAtDecide(h: Handle, request: ApprovalRequestView) {
        val (tid, month) = parts(request.subjectId)
        val setId = setIdOf(h, request)
        val status = h.createQuery("SELECT status FROM app.territory_target_set WHERE id = :i FOR UPDATE").bind("i", setId).mapTo(String::class.java).one()
        if (status != "pending_approval") throw ApiProblem(ProblemCode.ERR_CONFLICT, "the target set is already $status")
        val today = AdminSupport.today(clock)
        if (month.isBefore(today.withDayOfMonth(1))) throw ApiProblem(ProblemCode.ERR_CONFLICT, "the month of the target set has passed; it can no longer be approved")
        val t = TerritoryTargets.territory(h, tid) ?: throw ApiProblem(ProblemCode.ERR_CONFLICT, "the territory does not exist any more")
        // The maker's reach as it is now: a TSO who left the territory since submitting is refused.
        val makerRole = Role.entries.firstOrNull { it.wire == request.makerRole }
        if (makerRole == null || (TargetPortal.reachJudged(makerRole) && !TerritoryTargets.inReach(t, TargetPortal.makerReach(reach, request.makerUserId, request.makerRole, today) ?: Reach(request.makerUserId, makerRole, today, false, emptySet(), emptySet(), false, emptyList())))) {
            throw ApiProblem(ProblemCode.ERR_CONFLICT, "the territory is no longer in the maker's reach; submit the set again")
        }
        val lines = linesOf((request.payload as JsonObject).getValue("lines").toString())
        val c = checkSet(h, tid, lines.map { SetRow(0, it.routeCode, it.variantId, it.qty) }, today)
        if (c.errors.isNotEmpty() || c.lines.size != lines.size) throw ApiProblem(ProblemCode.ERR_CONFLICT, "${c.errors.size} lines are no longer valid for the territory; submit the set again")
    }

    /** Lead merge rule 2: an ADMIN takes the National level only as the Target Portal Owner, who holds the targets write (the approvals write is the engine's own condition). */
    internal fun requireOwner(h: Handle, actor: AronPrincipal) {
        if (actor.role == Role.ADMIN) {
            val owner = h.createQuery("SELECT EXISTS (SELECT 1 FROM app.user_module_grant WHERE user_id = :u AND module = 'targets' AND access = 'w')").bind("u", actor.userId).mapTo(Boolean::class.java).one()
            if (!owner) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "the final approval of a target set belongs to the Target Portal Owner (targets write)")
        }
    }

    override fun apply(h: Handle, request: ApprovalRequestView, actor: AronPrincipal) {
        requireOwner(h, actor)
        val (tid, month) = parts(request.subjectId)
        TerritoryTargets.lock(h, tid, month)
        validateAtDecide(h, request)
        applySet(h, setIdOf(h, request), actor, request.id, null, LogCtx(request.id, TargetPortal.lockAfterStart(config), AdminSupport.today(clock)))
    }

    /** The TSO takes a target back only while no level has approved it (handover 5.4), whichever page asks for it. */
    override fun validateWithdraw(h: Handle, request: ApprovalRequestView) {
        val started = h.createQuery("SELECT EXISTS (SELECT 1 FROM app.approval_decision WHERE request_id = :r)").bind("r", request.id).mapTo(Boolean::class.java).one()
        if (started) throw ApiProblem(ProblemCode.ERR_CONFLICT, "an approval level has already approved this target")
    }

    override fun onReject(h: Handle, request: ApprovalRequestView, actor: AronPrincipal, comment: String?) {
        h.createUpdate("UPDATE app.territory_target_set SET status = 'rejected', closed_at = now() WHERE approval_request_id = :r AND status = 'pending_approval'").bind("r", request.id).execute()
    }

    override fun onClosed(h: Handle, request: ApprovalRequestView, status: String) {
        h.createUpdate("UPDATE app.territory_target_set SET status = 'superseded', closed_at = now() WHERE approval_request_id = :r AND status = 'pending_approval'").bind("r", request.id).execute()
    }
}

// ---------------------------------------------------------------------------------------------------------------- reads

internal class ReadCtx(val p: AronPrincipal, val reach: Reach?, val today: LocalDate, val month: LocalDate)

internal fun readCtx(call: ApplicationCall, d: RouteTargetDeps): ReadCtx {
    val p = call.principal
    if (p.role !in SET_READ_ROLES) throw AdminSupport.forbidden("territory target sets are read by the portal levels (TSO, DMO, Wing Manager, National, Admin)")
    val today = AdminSupport.today(d.clock)
    val monthRaw = call.request.queryParameters["month"]
    val month = if (monthRaw == null) today.withDayOfMonth(1) else (monthRaw.takeIf { SET_MONTH_RE.matches(it) } ?: bad("query.month")).let { YearMonth.parse(it).atDay(1) }
    return ReadCtx(p, TargetPortal.callerReach(d.reach, p, today), today, month)
}

/** The status cell of approval level [n] as the Target Allocation Report prints it: `approved (yyyy-mm-dd hh:mm AM/PM)` in Dhaka time, `rejected (...)`, `pending`, or `-` (level not needed or not reached). */
private fun levelCell(n: Int): String =
    "CASE WHEN s.id IS NULL THEN '' WHEN d$n.id IS NOT NULL THEN (CASE d$n.decision WHEN 'approve' THEN 'approved' ELSE 'rejected' END) || ' (' || to_char(d$n.decided_at AT TIME ZONE 'Asia/Dhaka', 'YYYY-MM-DD HH12:MI AM') || ')' " +
        "WHEN r.status = 'pending' AND r.levels_required >= $n THEN 'pending' ELSE '-' END"

/** One row per active territory in the caller's reach for the month, with its latest set (if any). Sorted by wing, division, territory. */
private fun allocationRows(h: Handle, c: ReadCtx, wing: Long?, division: Long?, territory: Long?): List<JsonObject> {
    val zones: List<Long>? = c.reach?.takeIf { !it.national }?.zoneIds?.toList()
    val scoped = zones != null
    val q = h.createQuery(
        "SELECT t.id AS tid, t.code AS tcode, t.name AS tname, d.id AS did, d.name AS dname, w.id AS wid, w.name AS wname, " +
            "s.id AS sid, s.name AS sname, s.revision_no, s.status AS sstatus, s.lines_count, s.total_qty_base, s.approval_request_id, s.created_by, " +
            "to_char(s.created_at AT TIME ZONE 'Asia/Dhaka', 'YYYY-MM-DD HH12:MI AM') AS uploaded_at, " +
            "r.status AS rstatus, r.current_level, r.row_version, r.close_comment, r.policy::text AS policy, " +
            "(SELECT count(*) FROM app.territory_target_set x WHERE x.territory_id = t.id AND x.month = :m AND x.status = 'rejected') AS rejects, " +
            "(SELECT count(*) FROM app.approval_decision x WHERE x.request_id = r.id) AS decided, " +
            "(SELECT v.status FROM app.territory_target_revise v WHERE v.set_id = s.id ORDER BY v.id DESC LIMIT 1) AS revise, " +
            "${levelCell(1)} AS l1, ${levelCell(2)} AS l2, ${levelCell(3)} AS l3 " +
            "FROM app.territory t JOIN app.division d ON d.id = t.division_id JOIN app.wing w ON w.id = d.wing_id " +
            "LEFT JOIN LATERAL (SELECT x.* FROM app.territory_target_set x WHERE x.territory_id = t.id AND x.month = :m AND NOT EXISTS (SELECT 1 FROM app.territory_target_set_deletion y WHERE y.set_id = x.id) ORDER BY x.revision_no DESC LIMIT 1) s ON true " +
            "LEFT JOIN app.approval_request r ON r.id = s.approval_request_id " +
            "LEFT JOIN app.approval_decision d1 ON d1.request_id = r.id AND d1.level = 1 LEFT JOIN app.approval_decision d2 ON d2.request_id = r.id AND d2.level = 2 " +
            "LEFT JOIN app.approval_decision d3 ON d3.request_id = r.id AND d3.level = 3 " +
            "WHERE t.status = 'active'" +
            (if (scoped) " AND EXISTS (SELECT 1 FROM app.zone z WHERE z.territory_id = t.id) AND NOT EXISTS (SELECT 1 FROM app.zone z WHERE z.territory_id = t.id AND NOT (z.id = ANY(:zones)))" else "") +
            (if (wing != null) " AND w.id = :wing" else "") + (if (division != null) " AND d.id = :division" else "") + (if (territory != null) " AND t.id = :territory" else "") +
            " ORDER BY w.name, d.name, t.name, t.id LIMIT 5000",
    ).bind("m", c.month)
    if (zones != null) q.bindArray("zones", Long::class.javaObjectType, zones)
    if (wing != null) q.bind("wing", wing)
    if (division != null) q.bind("division", division)
    if (territory != null) q.bind("territory", territory)
    val ym = YearMonth.from(c.month)
    val open = !c.month.isBefore(c.today.withDayOfMonth(1))
    return q.map { rs, _ ->
        val setId = rs.getObject("sid") as Long?
        val pending = rs.getString("rstatus") == "pending"
        val policy = rs.getString("policy")?.let { ApprovalPolicy.fromJson(Json.parseToJsonElement(it) as JsonObject) }
        val maker = rs.getObject("created_by") as Long?
        val canDecide = pending && policy != null && maker != c.p.userId && policy.levelAllows(rs.getInt("current_level"), c.p.role, c.p.userId)
        buildJsonObject {
            put("territory", buildJsonObject { put("id", rs.getLong("tid")); put("code", rs.getString("tcode")); put("name", rs.getString("tname")) })
            put("division", buildJsonObject { put("id", rs.getLong("did")); put("name", rs.getString("dname")) })
            put("wing", buildJsonObject { put("id", rs.getLong("wid")); put("name", rs.getString("wname")) })
            put("month", ym.toString())
            put("target_name", rs.getString("sname") ?: "")
            put("start_date", c.month.toString()); put("end_date", ym.atEndOfMonth().toString())
            put("set_id", setId?.let { JsonPrimitive(it) } ?: JsonNull)
            put("revision_no", if (setId == null) JsonNull else JsonPrimitive(rs.getInt("revision_no")))
            put("status", if (setId == null) "not_uploaded" else rs.getString("sstatus"))
            put("dmo_status", rs.getString("l1")); put("wm_status", rs.getString("l2")); put("national_status", rs.getString("l3"))
            put("upload_status", if (setId == null) "Not Uploaded" else "Uploaded")
            put("uploaded_at", rs.getString("uploaded_at")?.let { JsonPrimitive(it) } ?: JsonNull)
            put("lines", if (setId == null) 0 else rs.getInt("lines_count")); put("total_qty_base", if (setId == null) 0L else rs.getLong("total_qty_base"))
            put("approval_request_id", (rs.getObject("approval_request_id") as Long?)?.let { JsonPrimitive(it) } ?: JsonNull)
            put("approval_row_version", if (rs.getString("rstatus") == null) JsonNull else JsonPrimitive(rs.getInt("row_version")))
            put("current_level", if (pending) JsonPrimitive(rs.getInt("current_level")) else JsonNull)
            put("reject_reason", if (rs.getString("rstatus") == "rejected") (rs.getString("close_comment")?.let { JsonPrimitive(it) } ?: JsonNull) else JsonNull)
            put("can_decide", canDecide)
            val entry = open && c.p.role in SET_ENTRY_ROLES
            val approved = rs.getString("sstatus") == "approved"
            val started = rs.getInt("decided") > 0
            val revise = rs.getString("revise")
            put("reject_count", rs.getInt("rejects"))
            put("revise_status", if (approved && revise != null) JsonPrimitive(revise) else JsonNull)
            put("can_submit", entry && !approved && !(pending && (maker != c.p.userId || started)))
            put("can_delete", entry && pending && maker == c.p.userId && !started)
            put("can_revise", entry && approved && revise != "pending_approval" && revise != "approved")
            put("can_delete_target", entry && approved && revise == "approved")
        }
    }.list()
}

internal fun geoFilters(call: ApplicationCall): Triple<Long?, Long?, Long?> =
    Triple(AdminSupport.queryId(call, "wing_id"), AdminSupport.queryId(call, "division_id"), AdminSupport.queryId(call, "territory_id"))

private fun setList(call: ApplicationCall, d: RouteTargetDeps): JsonElement {
    val c = readCtx(call, d)
    val (wing, division, territory) = geoFilters(call)
    return d.db.jdbi.withHandle<JsonElement, Exception> { h ->
        val ym = YearMonth.from(c.month)
        buildJsonObject {
            put("month", ym.toString()); put("start_date", c.month.toString()); put("end_date", ym.atEndOfMonth().toString())
            put("items", JsonArray(allocationRows(h, c, wing, division, territory)))
        }
    }
}

private const val REPORT_MONTHS_MAX = 12L

/**
 * The Target Allocation Report as the workbook the current portal exports: the title in A1, the ten columns of the owner's sample in row 4, one row per territory in
 * reach and month from row 5. `from` and `to` (dates, both or none) take every month they touch; without them the report is of `month`. `territory_ids` narrows it.
 */
private fun allocationReport(call: ApplicationCall, d: RouteTargetDeps): Pair<String, ByteArray> {
    val c = readCtx(call, d)
    val (wing, division, territory) = geoFilters(call)
    val from = AdminSupport.queryDate(call, "from")
    val to = AdminSupport.queryDate(call, "to")
    if ((from == null) != (to == null)) bad(if (from == null) "query.from" else "query.to", "required")
    if (from != null && to != null && (to.isBefore(from) || !to.isBefore(from.withDayOfMonth(1).plusMonths(REPORT_MONTHS_MAX)))) bad("query.to", "out_of_range")
    val picked = call.request.queryParameters["territory_ids"]?.let { raw -> raw.split(',').map { it.toLongOrNull()?.takeIf { v -> v >= 1 } ?: bad("query.territory_ids") }.toSet() }
    val first = from ?: c.month
    val last = to ?: YearMonth.from(c.month).atEndOfMonth()
    val months = generateSequence(first.withDayOfMonth(1)) { it.plusMonths(1) }.takeWhile { !it.isAfter(last) }.toList()
    val rows = d.db.jdbi.withHandle<List<JsonObject>, Exception> { h ->
        months.flatMap { m -> allocationRows(h, ReadCtx(c.p, c.reach, c.today, m), wing, division, territory) }
            .filter { o -> picked == null || ((o.getValue("territory") as JsonObject).getValue("id") as JsonPrimitive).content.toLong() in picked }
    }
    fun text(o: JsonObject, k: String) = (o.getValue(k) as JsonPrimitive).content
    val out = ByteArrayOutputStream()
    Workbook(out, "Aron", "1.0").use { wb ->
        val ws = wb.newWorksheet("Target Allocation Report")
        ws.value(0, 0, "Target Allocation Report ($first To $last)"); ws.range(0, 0, 0, 5).merge(); ws.style(0, 0).bold().set()
        TerritoryTargetSheet.REPORT_HEADERS.forEachIndexed { i, hd -> ws.value(3, i, hd); ws.style(3, i).bold().set() }
        rows.forEachIndexed { n, o ->
            val r = n + 4
            ws.value(r, 0, TerritoryTargetSheet.text(text(o.getValue("wing") as JsonObject, "name")))
            ws.value(r, 1, TerritoryTargetSheet.text(text(o.getValue("division") as JsonObject, "name")))
            ws.value(r, 2, TerritoryTargetSheet.text(text(o.getValue("territory") as JsonObject, "name")))
            ws.value(r, 3, TerritoryTargetSheet.text(text(o, "target_name")))
            val has = text(o, "status") != "not_uploaded"
            ws.value(r, 4, if (has) text(o, "start_date") else ""); ws.value(r, 5, if (has) text(o, "end_date") else "")
            ws.value(r, 6, text(o, "dmo_status")); ws.value(r, 7, text(o, "wm_status")); ws.value(r, 8, text(o, "national_status")); ws.value(r, 9, text(o, "upload_status"))
        }
        listOf(22.0, 22.0, 22.0, 40.0, 28.0, 20.0, 22.0, 22.0, 22.0, 40.0).forEachIndexed { i, w -> ws.width(i, w) }
    }
    return "Target Allocation Report($first to $last).xlsx" to out.toByteArray()
}

/** The grid of one territory and month as the workbook the TSO fills ([TargetGridXlsx]), with the figures of the territory's current set typed in. */
private fun setTemplate(call: ApplicationCall, d: RouteTargetDeps): Pair<String, ByteArray> {
    val c = readCtx(call, d)
    val territoryId = AdminSupport.queryId(call, "territory_id") ?: bad("query.territory_id", "required")
    return d.db.jdbi.inTransaction<Pair<String, ByteArray>, Exception> { h ->
        val t = TerritoryTargets.territory(h, territoryId) ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "territory $territoryId")
        if (!TerritoryTargets.inReach(t, c.reach)) throw TargetPortal.outOfScope("query.territory_id")
        val grid = TargetGrid.prepare(h, t, c.month, c.today, d.config)
        val entered = liveLines(h, t.id, c.month)?.third.orEmpty().associate { (it.routeId to it.variantId) to it.qty }
        TargetGridXlsx.fileName(t.name, c.month) to TargetGridXlsx.write(t, c.month, grid, entered)
    }
}
