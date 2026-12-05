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
 * The TSO downloads the semi-filled workbook of his territory and month (`GET .../template`: his routes, their SRs and the variants with last month's target and
 * sale, the new target to type and a real Excel formula for growth %), the portal reads the filled file in the browser and sends the rows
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
    }
}

/** Subject type key of a territory target set in the approval engine. */
const val TERRITORY_TARGET_SET_SUBJECT = "territory_target_set"

private val XLSX_TYPE = ContentType.parse("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")

/** Who submits a set: the TSO of the territory, or a head-office ADMIN with the targets module (the Target Portal Owner) and the SUPERADMIN. */
private val SET_ENTRY_ROLES = setOf(Role.TSO, Role.ADMIN, Role.SUPERADMIN)
private val SET_READ_ROLES = setOf(Role.TSO, Role.DMO, Role.WM, Role.NATIONAL, Role.ADMIN, Role.SUPERADMIN, Role.SUPPORT)
private const val SET_MAX_QTY = 1_000_000_000L
private const val SET_MAX_ERRORS = 1000
private const val SET_MAX_BODY_BYTES = 4L * 1024 * 1024
private val SET_MONTH_RE = Regex("^[0-9]{4}-(0[1-9]|1[0-2])$")
private val SET_INT_RE = Regex("^(0|[1-9][0-9]{0,17})$")
private val SET_SELLING_KINDS = listOf("sr", "normal", "manual")

/** The reason stored for a submission that names none (contract 1.67.0). */
internal const val SET_DEFAULT_REASON = "Monthly target submitted for approval"

/** Sheet and column names of the workbook; the portal's upload reader looks the columns up by these headers. */
internal object TerritoryTargetSheet {
    const val SHEET = "Target"
    val HEADERS = listOf("Route Code", "Route Name", "SR", "Variant ID", "Variant", "Category", "Unit", "Last Month Target", "Last Month Sale", "New Month Target", "Growth %")
    const val COL_LAST_TARGET = 7
    const val COL_NEW_TARGET = 9
    const val COL_GROWTH = 10
    val REPORT_HEADERS = listOf("Wing", "Division", "Territory", "Target Name", "Start Date", "End Date", "DMO Status", "WM Status", "National Status", "Upload Status")

    /** Growth % of Excel row [n] (1-based): (new - last) / last, empty until a new target is typed or when there was no target last month. */
    fun growthFormula(n: Int): String = "IF(AND(ISNUMBER(J$n),H$n>0),(J$n-H$n)/H$n,\"\")"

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
private class SetError(val row: Int, val column: String, val code: String)
private class SetLine(val routeId: Long, val routeCode: String, val variantId: Long, val qty: Long, val srUserId: Long?)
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

private fun linesOf(text: String): List<SetLine> = (Json.parseToJsonElement(text) as JsonArray).map { e ->
    val o = e as JsonObject
    fun long(k: String) = (o.getValue(k) as JsonPrimitive).content.toLong()
    SetLine(long("route_id"), (o.getValue("route_code") as JsonPrimitive).content, long("variant_id"), long("qty_base"), (o["sr_user_id"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toLongOrNull())
}

private fun fieldErrors(c: SetChecked): List<FieldError> = c.errors.take(SET_MAX_ERRORS).map { e ->
    FieldError("body.rows/${e.row - 1}/" + when (e.column) { "route" -> "route_code"; "variant" -> "variant_id"; else -> "qty_base" }, e.code)
}

private suspend fun setPut(call: ApplicationCall, d: RouteTargetDeps): JsonElement {
    val p = call.principal
    if (p.role !in SET_ENTRY_ROLES) throw AdminSupport.forbidden("a territory target set is submitted by the TSO of the territory or by the Target Portal Owner")
    val body = call.receiveStrict(JsonObject.serializer(), SET_MAX_BODY_BYTES)
    body.keys.firstOrNull { it !in setOf("batch_uuid", "territory_id", "month", "source", "rows", "dry_run", "change_reason", "preview_sha256") }?.let { bad("body.$it", "unknown_member") }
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
    val hash = TargetPortal.contentHash("territory_id" to JsonPrimitive(territoryId), "month" to JsonPrimitive(monthRaw), "rows" to arr)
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
            put("errors", buildJsonArray { c.errors.take(SET_MAX_ERRORS).forEach { e -> add(buildJsonObject { put("row", e.row); put("column", e.column); put("code", e.code) }) } })
            put("errors_truncated", c.errors.size > SET_MAX_ERRORS)
            put("warnings", buildJsonArray { c.warnings.forEach { (route, code) -> add(buildJsonObject { put("route_code", route); put("code", code) }) } })
            put("content_sha256", hash); put("replayed", false)
        } + more,
    )
    if (dry) return d.db.jdbi.withHandle<JsonElement, Exception> { h ->
        val t = territoryOf(h)
        val c = checkSet(h, t.id, rows, today)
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
            val c = checkSet(h, t.id, rows, today)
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
    class Stored(val territoryId: Long, val month: LocalDate, val batch: UUID, val hash: String, val lines: String, val reason: String, val maker: Long, val status: String)
    val s = h.createQuery("SELECT territory_id, month, batch_uuid, content_sha256, lines::text, change_reason, created_by, status FROM app.territory_target_set WHERE id = :i FOR UPDATE").bind("i", setId)
        .map { rs, _ -> Stored(rs.getLong(1), rs.getObject(2, LocalDate::class.java), rs.getObject(3, UUID::class.java), rs.getString(4), rs.getString(5), rs.getString(6), rs.getLong(7), rs.getString(8)) }.one()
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
    TargetPortal.log(
        h,
        cells.map { c -> TargetPortal.Change("route_volume", "${c.routeCode}|${c.skuCode}|$ym", c.old?.let { q -> TargetPortal.obj("qty_base" to q) }, TargetPortal.obj("qty_base" to c.new), lc.correction(s.month)) },
        s.batch, requestRowId, s.maker, actor.userId, s.reason, lc.today,
    )
    h.createUpdate("UPDATE app.territory_target_set SET status = 'superseded', closed_at = now() WHERE territory_id = :t AND month = :m AND status = 'approved'").bind("t", s.territoryId).bind("m", s.month).execute()
    h.createUpdate("UPDATE app.territory_target_set SET status = 'approved', applied_at = now() WHERE id = :i").bind("i", setId).execute()
    AuditWriter.write(h, actor, "territory_target_set", setId.toString(), "apply", null, buildJsonObject {
        put("territory_id", s.territoryId); put("month", ym.toString()); put("lines", lines.size); put("total_qty_base", lines.sumOf { it.qty })
        put("zeroed_rows", cells.count { it.new == 0L }); put("maker_user_id", s.maker)
    }, s.reason, requestId)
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
        levels = listOf(ApprovalLevel(listOf(Role.DMO.wire)), ApprovalLevel(listOf(Role.WM.wire)), ApprovalLevel(listOf(Role.ADMIN.wire, Role.SUPERADMIN.wire))),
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

    override fun apply(h: Handle, request: ApprovalRequestView, actor: AronPrincipal) {
        // Lead merge rule 2: the final approval is the Target Portal Owner's, an ADMIN who holds the targets write (the approvals write is the engine's own condition).
        if (actor.role == Role.ADMIN) {
            val owner = h.createQuery("SELECT EXISTS (SELECT 1 FROM app.user_module_grant WHERE user_id = :u AND module = 'targets' AND access = 'w')").bind("u", actor.userId).mapTo(Boolean::class.java).one()
            if (!owner) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "the final approval of a target set belongs to the Target Portal Owner (targets write)")
        }
        val (tid, month) = parts(request.subjectId)
        TerritoryTargets.lock(h, tid, month)
        validateAtDecide(h, request)
        applySet(h, setIdOf(h, request), actor, request.id, null, LogCtx(request.id, TargetPortal.lockAfterStart(config), AdminSupport.today(clock)))
    }

    override fun onReject(h: Handle, request: ApprovalRequestView, actor: AronPrincipal, comment: String?) {
        h.createUpdate("UPDATE app.territory_target_set SET status = 'rejected', closed_at = now() WHERE approval_request_id = :r AND status = 'pending_approval'").bind("r", request.id).execute()
    }

    override fun onClosed(h: Handle, request: ApprovalRequestView, status: String) {
        h.createUpdate("UPDATE app.territory_target_set SET status = 'superseded', closed_at = now() WHERE approval_request_id = :r AND status = 'pending_approval'").bind("r", request.id).execute()
    }
}

// ---------------------------------------------------------------------------------------------------------------- reads

private class ReadCtx(val p: AronPrincipal, val reach: Reach?, val today: LocalDate, val month: LocalDate)

private fun readCtx(call: ApplicationCall, d: RouteTargetDeps): ReadCtx {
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
            "${levelCell(1)} AS l1, ${levelCell(2)} AS l2, ${levelCell(3)} AS l3 " +
            "FROM app.territory t JOIN app.division d ON d.id = t.division_id JOIN app.wing w ON w.id = d.wing_id " +
            "LEFT JOIN LATERAL (SELECT x.* FROM app.territory_target_set x WHERE x.territory_id = t.id AND x.month = :m ORDER BY x.revision_no DESC LIMIT 1) s ON true " +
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
            put("can_submit", open && c.p.role in SET_ENTRY_ROLES && !(pending && maker != c.p.userId))
        }
    }.list()
}

private fun geoFilters(call: ApplicationCall): Triple<Long?, Long?, Long?> =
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

/** The Target Allocation Report as the workbook the current portal exports: the ten columns of the owner's sample, one row per territory in reach. */
private fun allocationReport(call: ApplicationCall, d: RouteTargetDeps): Pair<String, ByteArray> {
    val c = readCtx(call, d)
    val (wing, division, territory) = geoFilters(call)
    val rows = d.db.jdbi.withHandle<List<JsonObject>, Exception> { h -> allocationRows(h, c, wing, division, territory) }
    fun text(o: JsonObject, k: String) = (o.getValue(k) as JsonPrimitive).content
    val ym = YearMonth.from(c.month)
    val out = ByteArrayOutputStream()
    Workbook(out, "Aron", "1.0").use { wb ->
        val ws = wb.newWorksheet("Target Allocation Report")
        TerritoryTargetSheet.REPORT_HEADERS.forEachIndexed { i, hd -> ws.value(0, i, hd); ws.style(0, i).bold().set() }
        rows.forEachIndexed { n, o ->
            val r = n + 1
            ws.value(r, 0, TerritoryTargetSheet.text(text(o.getValue("wing") as JsonObject, "name")))
            ws.value(r, 1, TerritoryTargetSheet.text(text(o.getValue("division") as JsonObject, "name")))
            ws.value(r, 2, TerritoryTargetSheet.text(text(o.getValue("territory") as JsonObject, "name")))
            ws.value(r, 3, TerritoryTargetSheet.text(text(o, "target_name")))
            val has = text(o, "status") != "not_uploaded"
            ws.value(r, 4, if (has) text(o, "start_date") else ""); ws.value(r, 5, if (has) text(o, "end_date") else "")
            ws.value(r, 6, text(o, "dmo_status")); ws.value(r, 7, text(o, "wm_status")); ws.value(r, 8, text(o, "national_status")); ws.value(r, 9, text(o, "upload_status"))
        }
        listOf(18.0, 18.0, 22.0, 60.0, 12.0, 12.0, 30.0, 30.0, 30.0, 14.0).forEachIndexed { i, w -> ws.width(i, w) }
    }
    return "Target Allocation Report($ym-01 to ${ym.atEndOfMonth()}).xlsx" to out.toByteArray()
}

/**
 * The semi-filled workbook of one territory and month (owner ruling 2): one row per route and variant with the SR of the route, last month's target and sale
 * (base units), the new month target (empty, or what the latest pending or approved set of the month holds) and a real Excel formula for growth %.
 */
private fun setTemplate(call: ApplicationCall, d: RouteTargetDeps): Pair<String, ByteArray> {
    val c = readCtx(call, d)
    val territoryId = AdminSupport.queryId(call, "territory_id") ?: bad("query.territory_id", "required")
    return d.db.jdbi.withHandle<Pair<String, ByteArray>, Exception> { h ->
        val t = TerritoryTargets.territory(h, territoryId) ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "territory $territoryId")
        if (!TerritoryTargets.inReach(t, c.reach)) throw TargetPortal.outOfScope("query.territory_id")
        val prev = c.month.minusMonths(1)
        val routes = h.createQuery(
            "SELECT r.id, r.code, r.name, coalesce(u.full_name, u.username, '') FROM app.route r JOIN app.zone z ON z.id = r.zone_id " +
                "LEFT JOIN app.route_assignment ra ON ra.route_id = r.id AND ra.kind = 'primary' AND ra.valid_from <= :d AND (ra.valid_to IS NULL OR ra.valid_to > :d) " +
                "LEFT JOIN app.app_user u ON u.id = ra.user_id WHERE z.territory_id = :t AND r.status = 'active' AND r.kind = ANY(:kinds) ORDER BY r.code COLLATE \"C\"",
        ).bind("t", t.id).bind("d", c.today).bindArray("kinds", String::class.java, SET_SELLING_KINDS)
            .map { rs, _ -> arrayOf<Any>(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4)) }.list()
        val variants = h.createQuery(
            "SELECT n.id, n.name, min(k.category_code), min(k.base_unit) FROM app.product_node n JOIN app.sku k ON k.variant_id = n.id AND k.status = 'active' " +
                "WHERE n.level = 'variant' AND n.status = 'active' GROUP BY n.id, n.name, n.sort ORDER BY min(k.category_code), n.sort, n.name, n.id",
        ).map { rs, _ -> arrayOf<Any>(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4)) }.list()
        fun cells(sql: String, withMonth: Boolean): Map<Pair<Long, Long>, Long> = h.createQuery(sql).bind("t", t.id).bind("pm", prev).also { q -> if (withMonth) q.bind("m", c.month) }
            .map { rs, _ -> (rs.getLong(1) to rs.getLong(2)) to rs.getLong(3) }.list().toMap()
        val lastTarget = cells(
            "SELECT x.route_id, k.variant_id, sum(x.qty_base) FROM app.route_monthly_target x JOIN app.sku k ON k.id = x.sku_id JOIN app.route r ON r.id = x.route_id JOIN app.zone z ON z.id = r.zone_id " +
                "WHERE z.territory_id = :t AND x.month = :pm GROUP BY 1, 2",
            false,
        )
        val lastSale = cells(
            "SELECT a.route_id, k.variant_id, sum(a.sold_qty_base) FROM dw.agg_daily_route_sku a JOIN app.sku k ON k.id = a.sku_id JOIN app.route r ON r.id = a.route_id JOIN app.zone z ON z.id = r.zone_id " +
                "WHERE z.territory_id = :t AND a.business_date >= :pm AND a.business_date < :m GROUP BY 1, 2",
            true,
        )
        val entered = h.createQuery("SELECT lines::text FROM app.territory_target_set WHERE territory_id = :t AND month = :m AND status IN ('pending_approval', 'approved') ORDER BY revision_no DESC LIMIT 1")
            .bind("t", t.id).bind("m", c.month).mapTo(String::class.java).findOne().orElse(null)?.let { linesOf(it) }.orEmpty().associate { (it.routeId to it.variantId) to it.qty }
        val ym = YearMonth.from(c.month)
        val out = ByteArrayOutputStream()
        Workbook(out, "Aron", "1.0").use { wb ->
            val ws = wb.newWorksheet(TerritoryTargetSheet.SHEET)
            TerritoryTargetSheet.HEADERS.forEachIndexed { i, hd -> ws.value(0, i, hd); ws.style(0, i).bold().set() }
            var r = 0
            for (route in routes) for (v in variants) {
                r++
                val key = (route[0] as Long) to (v[0] as Long)
                ws.value(r, 0, TerritoryTargetSheet.text(route[1] as String)); ws.value(r, 1, TerritoryTargetSheet.text(route[2] as String)); ws.value(r, 2, TerritoryTargetSheet.text(route[3] as String))
                ws.value(r, 3, v[0] as Long); ws.value(r, 4, TerritoryTargetSheet.text(v[1] as String)); ws.value(r, 5, v[2] as String); ws.value(r, 6, v[3] as String)
                ws.value(r, TerritoryTargetSheet.COL_LAST_TARGET, lastTarget[key] ?: 0L); ws.value(r, 8, lastSale[key] ?: 0L)
                entered[key]?.let { ws.value(r, TerritoryTargetSheet.COL_NEW_TARGET, it) }
                ws.formula(r, TerritoryTargetSheet.COL_GROWTH, TerritoryTargetSheet.growthFormula(r + 1))
                ws.style(r, TerritoryTargetSheet.COL_GROWTH).format("0.00%").set()
            }
            listOf(14.0, 28.0, 24.0, 10.0, 28.0, 12.0, 8.0, 18.0, 16.0, 18.0, 12.0).forEachIndexed { i, w -> ws.width(i, w) }
            ws.freezePane(0, 1)
            val info = wb.newWorksheet("Info")
            listOf(
                "Target Name" to TerritoryTargets.setName(t.name, c.month), "Territory Code" to t.code, "Territory" to t.name, "Division" to t.divisionName, "Wing" to t.wingName,
                "Month" to ym.toString(), "Start Date" to c.month.toString(), "End Date" to ym.atEndOfMonth().toString(),
                "How to fill" to "Type the new month target in the column New Month Target (base units: sticks, pieces, dozens). Leave a cell empty or 0 for no target. Growth % is calculated by the sheet. Do not change the other columns.",
            ).forEachIndexed { i, (k, v) -> info.value(i, 0, k); info.value(i, 1, TerritoryTargetSheet.text(v)) }
            info.width(0, 18.0); info.width(1, 80.0)
        }
        "target-${t.code}-$ym.xlsx" to out.toByteArray()
    }
}
