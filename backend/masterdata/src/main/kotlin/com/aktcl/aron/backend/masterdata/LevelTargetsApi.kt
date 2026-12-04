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
import com.aktcl.aron.backend.platform.approval.ApprovalRequestView
import com.aktcl.aron.backend.platform.approval.ApprovalRules
import com.aktcl.aron.backend.platform.approval.ApprovalSubject
import com.aktcl.aron.backend.platform.approval.SubmitInput
import com.aktcl.aron.backend.platform.approval.SubmitOutcome
import com.aktcl.aron.backend.platform.authenticated
import com.aktcl.aron.backend.platform.principal
import com.aktcl.aron.backend.platform.receiveStrict
import com.aktcl.aron.backend.platform.requestId
import com.aktcl.aron.backend.platform.wire
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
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
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

// ---------------------------------------------------------------------------------------------------------------------
// Level targets and their revisions (lane target-portal-2, D-TARGET-PORTAL-10..; contract putTargets, listTargets, listTargetRevisions, decideTargetRevision).
// A target at the level of a wing, division, territory or zone is ENTERED or UPLOADED, never derived from another level (the vendor's split rule is not known,
// D-TARGET-PORTAL-08). `PUT /v1/admin/targets` validates the lines, stores them as a revision (app.target_revision, status pending_approval) and submits it to the
// approval engine as the subject `target_revision`; under the direct policy (the default) the revision is applied in the same transaction. Applying closes the live
// rows of the same key whose numbers differ (superseded_by_revision_id) and inserts the new ones, so the history stays. `dry_run: true` writes nothing and answers
// the per-row preview (errors, warnings, counts, the hash of the content); a commit that names `preview_sha256` must carry exactly that content.
// ---------------------------------------------------------------------------------------------------------------------

/** Subject type of a level-target revision in the approval engine. */
const val TARGET_REVISION_SUBJECT = "target_revision"

private val LV_READERS = setOf(Role.ADMIN, Role.SUPERADMIN, Role.SUPPORT, Role.NATIONAL, Role.TSO, Role.DMO, Role.WM)
private val LV_UNJUDGED = setOf(Role.ADMIN, Role.SUPERADMIN, Role.SUPPORT)
private val LV_SCOPES = listOf("wing", "division", "territory", "zone", "route")
private val LV_WRITE_SCOPES = setOf("wing", "division", "territory", "zone")
private val LV_LEVELS = setOf("category", "brand", "variant", "sku")
private val LV_UNITS = setOf("stick", "piece", "dozen")
private val LV_MONTH_RE = Regex("^[0-9]{4}-(0[1-9]|1[0-2])$")
private val LV_STD_RE = Regex("^(0|[1-9][0-9]{0,12})(\\.[0-9]{1,3})?$")
private const val LV_MAX_BODY = 8L * 1024 * 1024
private const val LV_MAX_MEMO = 10_000_000
private const val LV_MAX_ISSUES = 1000
private val LV_MEMBERS = setOf("scope_type", "scope_id", "product_level", "product_id", "std_target", "std_unit", "memo_target")

fun Route.levelTargetRoutes(d: RouteTargetDeps) {
    authenticated(d.guard) {
        get("/admin/targets") { call.respond(lvList(call, d)) }
        put("/admin/targets") { call.respond(lvPut(call, d)) }
        get("/admin/target-revisions") { call.respond(revList(call, d)) }
        post("/admin/target-revisions/{revision_id}/decision") { call.respond(revDecide(call, d)) }
    }
}

private class LvRow(
    val i: Int, val scopeType: String?, val scopeId: Long?, val level: String?, val productId: Long?, val std: BigDecimal?, val unit: String?, val memo: Int?,
)

private class LvIssue(val row: Int, val column: String, val code: String)

private fun lvParse(arr: JsonArray, pointer: String): List<LvRow> = arr.mapIndexed { i, el ->
    val o = el as? JsonObject ?: bad("$pointer/$i", "invalid_type")
    o.keys.firstOrNull { it !in LV_MEMBERS }?.let { bad("$pointer/$i/$it", "unknown_member") }
    fun text(k: String): String? = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
    fun id(k: String): Long? = (o[k] as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.content?.takeIf { Regex("^[1-9][0-9]{0,17}$").matches(it) }?.toLongOrNull()
    val stdText = text("std_target")
    val std = stdText?.takeIf { LV_STD_RE.matches(it) }?.let { BigDecimal(it).setScale(3) }
    val memo = (o["memo_target"] as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.content?.takeIf { Regex("^(0|[1-9][0-9]{0,8})$").matches(it) }?.toIntOrNull()?.takeIf { it in 0..LV_MAX_MEMO }
    LvRow(i, text("scope_type"), id("scope_id"), text("product_level"), id("product_id"), std, text("std_unit"), memo)
}

private class LvScope(val code: String, val active: Boolean, val zones: Set<Long>)
private class LvProduct(val code: String, val level: String, val active: Boolean, val baseUnit: String?)

private class LvChecked(
    val errors: List<LvIssue>, val warnings: List<LvIssue>, val ok: List<LvRow>,
    val scopes: Map<Pair<String, Long>, LvScope>, val products: Map<Pair<String, Long>, LvProduct>, val live: Map<List<Any>, Triple<BigDecimal, String, Int>>,
)

private fun lvScopes(h: Handle, rows: List<LvRow>): Map<Pair<String, Long>, LvScope> {
    val out = HashMap<Pair<String, Long>, LvScope>()
    for (type in LV_WRITE_SCOPES) {
        val ids = rows.filter { it.scopeType == type }.mapNotNull { it.scopeId }.distinct()
        if (ids.isEmpty()) continue
        val sql = when (type) {
            "wing" -> "SELECT w.id, w.code, w.status, COALESCE(array_agg(z.id) FILTER (WHERE z.id IS NOT NULL), '{}') FROM app.wing w LEFT JOIN app.division d ON d.wing_id = w.id " +
                "LEFT JOIN app.territory t ON t.division_id = d.id LEFT JOIN app.zone z ON z.territory_id = t.id WHERE w.id = ANY(:ids) GROUP BY w.id"
            "division" -> "SELECT d.id, d.code, d.status, COALESCE(array_agg(z.id) FILTER (WHERE z.id IS NOT NULL), '{}') FROM app.division d LEFT JOIN app.territory t ON t.division_id = d.id " +
                "LEFT JOIN app.zone z ON z.territory_id = t.id WHERE d.id = ANY(:ids) GROUP BY d.id"
            "territory" -> "SELECT t.id, t.code, t.status, COALESCE(array_agg(z.id) FILTER (WHERE z.id IS NOT NULL), '{}') FROM app.territory t LEFT JOIN app.zone z ON z.territory_id = t.id " +
                "WHERE t.id = ANY(:ids) GROUP BY t.id"
            else -> "SELECT z.id, z.code, z.status, ARRAY[z.id] FROM app.zone z WHERE z.id = ANY(:ids)"
        }
        h.createQuery(sql).bindArray("ids", Long::class.javaObjectType, ids).map { rs, _ ->
            val zones = (rs.getArray(4).array as Array<*>).map { (it as Number).toLong() }.toSet()
            (type to rs.getLong(1)) to LvScope(rs.getString(2), rs.getString(3) == "active", zones)
        }.list().forEach { out[it.first] = it.second }
    }
    return out
}

private fun lvProducts(h: Handle, rows: List<LvRow>): Map<Pair<String, Long>, LvProduct> {
    val out = HashMap<Pair<String, Long>, LvProduct>()
    val skuIds = rows.filter { it.level == "sku" }.mapNotNull { it.productId }.distinct()
    if (skuIds.isNotEmpty()) h.createQuery("SELECT id, code, base_unit, status FROM app.sku WHERE id = ANY(:ids)").bindArray("ids", Long::class.javaObjectType, skuIds)
        .map { rs, _ -> ("sku" to rs.getLong(1)) to LvProduct(rs.getString(2), "sku", rs.getString(4) == "active", rs.getString(3)) }.list().forEach { out[it.first] = it.second }
    val nodeIds = rows.filter { it.level != null && it.level != "sku" }.mapNotNull { it.productId }.distinct()
    if (nodeIds.isNotEmpty()) h.createQuery("SELECT id, COALESCE(code, id::text), level, status FROM app.product_node WHERE id = ANY(:ids)").bindArray("ids", Long::class.javaObjectType, nodeIds)
        .map { rs, _ -> (rs.getString(3) to rs.getLong(1)) to LvProduct(rs.getString(2), rs.getString(3), rs.getString(4) == "active", null) }.list().forEach { out[it.first] = it.second }
    return out
}

private fun lvKey(r: LvRow, month: LocalDate): List<Any> = listOf(month.toString(), r.scopeType!!, r.scopeId!!, r.level!!, r.productId!!)

/** The live rows of the keys of [rows] in [month] (key = month, scope type, scope id, product level, product id). */
private fun lvLive(h: Handle, rows: List<LvRow>, month: LocalDate): Map<List<Any>, Triple<BigDecimal, String, Int>> {
    val keyed = rows.filter { it.scopeType != null && it.scopeId != null && it.level != null && it.productId != null }
    if (keyed.isEmpty()) return emptyMap()
    return h.createQuery(
        "SELECT t.scope_type, t.scope_id, t.product_level, t.product_id, t.std_target, t.std_unit, t.memo_target FROM app.target t " +
            "JOIN unnest(CAST(:st AS text[]), CAST(:si AS bigint[]), CAST(:pl AS text[]), CAST(:pi AS bigint[])) AS k(scope_type, scope_id, product_level, product_id) " +
            "ON t.scope_type = k.scope_type AND t.scope_id = k.scope_id AND t.product_level = k.product_level AND t.product_id = k.product_id " +
            "WHERE t.month = :m AND t.superseded_by_revision_id IS NULL",
    ).bindArray("st", String::class.java, keyed.map { it.scopeType!! }).bindArray("si", Long::class.javaObjectType, keyed.map { it.scopeId!! })
        .bindArray("pl", String::class.java, keyed.map { it.level!! }).bindArray("pi", Long::class.javaObjectType, keyed.map { it.productId!! }).bind("m", month)
        .map { rs, _ -> listOf<Any>(month.toString(), rs.getString(1), rs.getLong(2), rs.getString(3), rs.getLong(4)) to Triple(rs.getBigDecimal(5).setScale(3), rs.getString(6), rs.getInt(7)) }.list().toMap()
}

/** [zoneOk]: the zones of a scope are all inside the maker's reach; null = no reach judgement (ADMIN, SUPERADMIN, a national reach). */
private fun lvCheck(h: Handle, rows: List<LvRow>, month: LocalDate, current: LocalDate, zoneOk: ((Set<Long>) -> Boolean)?): LvChecked {
    val scopes = lvScopes(h, rows)
    val products = lvProducts(h, rows)
    val live = lvLive(h, rows, month)
    val errors = ArrayList<LvIssue>()
    val warnings = ArrayList<LvIssue>()
    val ok = ArrayList<LvRow>()
    val seen = HashSet<List<Any>>()
    if (month.isBefore(current)) errors += LvIssue(1, "month", "past_month")
    for (r in rows) {
        val n = r.i + 1
        var failed = false
        fun err(column: String, code: String) { errors += LvIssue(n, column, code); failed = true }
        when {
            r.scopeType == null || r.scopeType !in LV_SCOPES -> err("scope", "invalid_scope_type")
            r.scopeType !in LV_WRITE_SCOPES -> err("scope", "use_route_targets")
            r.scopeId == null -> err("scope", "invalid_scope")
            else -> {
                val s = scopes[r.scopeType to r.scopeId]
                when {
                    s == null -> err("scope", "unknown_scope")
                    !s.active -> err("scope", "inactive_scope")
                    zoneOk != null && (s.zones.isEmpty() || !zoneOk(s.zones)) -> err("scope", "out_of_scope")
                }
            }
        }
        if (r.level == null || r.level !in LV_LEVELS) err("product", "invalid_product_level")
        else if (r.productId == null) err("product", "invalid_product")
        else {
            val p = products[r.level to r.productId]
            when {
                p == null -> err("product", "unknown_product")
                !p.active -> err("product", "inactive_product")
                r.unit != null && p.baseUnit != null && r.unit in LV_UNITS && r.unit != p.baseUnit -> err("unit", "unit_not_base")
            }
        }
        if (r.std == null) err("quantity", "invalid_quantity")
        if (r.unit == null || r.unit !in LV_UNITS) err("unit", "invalid_unit")
        if (r.memo == null) err("memo", "invalid_memo")
        if (!failed && !seen.add(lvKey(r, month))) err("scope", "duplicate_row")
        if (!failed) {
            ok += r
            val old = live[lvKey(r, month)]
            when {
                old == null -> {}
                old.first.compareTo(r.std!!) == 0 && old.second == r.unit && old.third == r.memo -> warnings += LvIssue(n, "row", "unchanged")
                else -> warnings += LvIssue(n, "row", "replaces_live")
            }
            if (r.std!!.signum() == 0 && r.memo == 0) warnings += LvIssue(n, "quantity", "zero_target")
        }
    }
    return LvChecked(errors, warnings, ok, scopes, products, live)
}

private class LvCounts(val inserted: Int, val updated: Int, val unchanged: Int)

private fun lvCounts(c: LvChecked, month: LocalDate): LvCounts {
    var ins = 0; var upd = 0; var same = 0
    for (r in c.ok) {
        val old = c.live[lvKey(r, month)]
        if (old == null) ins++ else if (old.first.compareTo(r.std!!) == 0 && old.second == r.unit && old.third == r.memo) same++ else upd++
    }
    return LvCounts(ins, upd, same)
}

/** The lines of a revision as stored and as the approval request keeps them: normalised (three decimals) and sorted, so one content has one text. */
private fun lvLines(rows: List<LvRow>): JsonArray = buildJsonArray {
    rows.sortedWith(compareBy({ it.scopeType }, { it.scopeId }, { it.level }, { it.productId })).forEach { r ->
        add(buildJsonObject {
            put("scope_type", r.scopeType!!); put("scope_id", r.scopeId!!); put("product_level", r.level!!); put("product_id", r.productId!!)
            put("std_target", r.std!!.toPlainString()); put("std_unit", r.unit!!); put("memo_target", r.memo!!)
        })
    }
}

private fun lvScopeSummary(rows: List<LvRow>): String =
    LV_SCOPES.mapNotNull { t -> rows.count { it.scopeType == t }.takeIf { it > 0 }?.let { "$t $it" } }.joinToString(" · ").take(200)

private fun lvLock(h: Handle, month: LocalDate) {
    h.createQuery("SELECT pg_advisory_xact_lock(hashtextextended(:k, 0))").bind("k", "target-level:$month").mapTo(String::class.java).findOne()
}

private fun issuesJson(list: List<LvIssue>) = buildJsonArray {
    list.take(LV_MAX_ISSUES).forEach { e -> add(buildJsonObject { put("row", e.row); put("column", e.column); put("code", e.code) }) }
}

/** The caller's judgement of a scope: the zones of the scope must all be inside the reach; null for an unjudged role or a national reach. */
private fun zoneJudge(reach: Reach?): ((Set<Long>) -> Boolean)? = reach?.takeIf { !it.national }?.let { r -> { zones: Set<Long> -> r.zoneIds.containsAll(zones) } }

private fun lvChange(r: LvRow, month: LocalDate, c: LvChecked, lc: LogCtx): TargetPortal.Change {
    val sc = c.scopes[r.scopeType!! to r.scopeId!!]!!
    val pr = c.products[r.level!! to r.productId!!]!!
    val old = c.live[lvKey(r, month)]
    fun cell(std: BigDecimal, unit: String, memo: Int) = TargetPortal.obj("std_target" to std.toPlainString(), "std_unit" to unit, "memo_target" to memo)
    return TargetPortal.Change("level_target", "${r.scopeType}:${sc.code}|${r.level}:${pr.code}|${YearMonth.from(month)}", old?.let { cell(it.first, it.second, it.third) }, cell(r.std!!, r.unit!!, r.memo!!), lc.correction(month))
}

/**
 * Writes a revision's lines to the live table (the commit shared by the direct path and the apply of an approved request): the live rows whose numbers differ are closed
 * by this revision, the new numbers are inserted, an identical row is left alone. The history gets one line per changed cell, the revision becomes approved.
 */
private fun lvApply(h: Handle, actor: AronPrincipal, makerId: Long, revisionId: Long, month: LocalDate, setId: Long, c: LvChecked, uuid: UUID, reason: String, requestId: String?, lc: LogCtx) {
    val changed = c.ok.filter { r -> val old = c.live[lvKey(r, month)]; old == null || !(old.first.compareTo(r.std!!) == 0 && old.second == r.unit && old.third == r.memo) }
    val replaced = changed.filter { c.live[lvKey(it, month)] != null }
    if (replaced.isNotEmpty()) {
        h.createUpdate(
            "UPDATE app.target t SET superseded_by_revision_id = :rev, updated_at = now() FROM unnest(CAST(:st AS text[]), CAST(:si AS bigint[]), CAST(:pl AS text[]), CAST(:pi AS bigint[])) AS k(scope_type, scope_id, product_level, product_id) " +
                "WHERE t.month = :m AND t.superseded_by_revision_id IS NULL AND t.scope_type = k.scope_type AND t.scope_id = k.scope_id AND t.product_level = k.product_level AND t.product_id = k.product_id",
        ).bind("rev", revisionId).bind("m", month).bindArray("st", String::class.java, replaced.map { it.scopeType!! }).bindArray("si", Long::class.javaObjectType, replaced.map { it.scopeId!! })
            .bindArray("pl", String::class.java, replaced.map { it.level!! }).bindArray("pi", Long::class.javaObjectType, replaced.map { it.productId!! }).execute()
    }
    if (changed.isNotEmpty()) {
        val b = h.prepareBatch(
            "INSERT INTO app.target (target_set_id, revision_id, month, scope_type, scope_id, product_level, product_id, std_target, std_unit, memo_target, source) VALUES (:set, :rev, :m, :st, :si, :pl, :pi, :std, :unit, :memo, 'admin')",
        )
        changed.forEach { r ->
            b.bind("set", setId).bind("rev", revisionId).bind("m", month).bind("st", r.scopeType!!).bind("si", r.scopeId!!).bind("pl", r.level!!).bind("pi", r.productId!!)
                .bind("std", r.std!!).bind("unit", r.unit!!).bind("memo", r.memo!!).add()
        }
        b.execute()
    }
    h.createUpdate("UPDATE app.target_revision SET status = 'approved', applied_at = now() WHERE id = :i").bind("i", revisionId).execute()
    TargetPortal.log(h, c.ok.map { lvChange(it, month, c, lc) }, uuid, lc.requestRowId, makerId, actor.userId, reason, lc.today)
    AuditWriter.write(h, actor, "target_revision", revisionId.toString(), "apply", null, buildJsonObject {
        put("month", YearMonth.from(month).toString()); put("rows", c.ok.size); put("changed", changed.size); put("replaced", replaced.size); put("batch_uuid", uuid.toString())
    }, reason, requestId)
}

private fun targetSetId(h: Handle, month: LocalDate, by: Long): Long {
    h.createUpdate("INSERT INTO app.target_set (month, created_by) VALUES (:m, :by) ON CONFLICT (month) DO NOTHING").bind("m", month).bind("by", by).execute()
    return h.createQuery("SELECT id FROM app.target_set WHERE month = :m").bind("m", month).mapTo(Long::class.java).one()
}

private fun lvPayload(month: LocalDate, reason: String, lines: JsonArray): JsonObject = buildJsonObject {
    put("month", YearMonth.from(month).toString()); put("change_reason", reason); put("rows", lines)
}

private suspend fun lvPut(call: ApplicationCall, d: RouteTargetDeps): JsonElement {
    val p = call.principal
    if (p.role !in TargetPortal.entryRoles(d.config)) throw AdminSupport.forbidden("targets are written by the roles of cfg.target.entry_roles")
    val body = call.receiveStrict(JsonObject.serializer(), LV_MAX_BODY)
    body.keys.firstOrNull { it !in setOf("batch_uuid", "month", "rows", "change_reason", "dry_run", "preview_sha256") }?.let { bad("body.$it", "unknown_member") }
    val uuid = AdminSupport.uuid((body["batch_uuid"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: bad("body.batch_uuid", "required"), "body.batch_uuid")
    val monthText = (body["month"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { LV_MONTH_RE.matches(it) } ?: bad("body.month", "required")
    val month = YearMonth.parse(monthText).atDay(1)
    val dry = (body["dry_run"] as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.content.let { when (it) { null, "false" -> false; "true" -> true; else -> bad("body.dry_run") } }
    val arr = body["rows"] as? JsonArray ?: bad("body.rows", "required")
    if (arr.size !in 1..TargetPortal.maxRows(d.config)) bad("body.rows", "length")
    val preview = TargetPortal.previewHashOf(body)
    val rows = lvParse(arr, "body.rows")
    val hash = TargetPortal.contentHash("month" to JsonPrimitive(monthText), "rows" to arr)
    val today = AdminSupport.today(d.clock)
    val current = today.withDayOfMonth(1)
    val zoneOk = zoneJudge(TargetPortal.callerReach(d.reach, p, today))
    if (dry) return d.db.jdbi.withHandle<JsonElement, Exception> { h ->
        val c = lvCheck(h, rows, month, current, zoneOk)
        val n = lvCounts(c, month)
        buildJsonObject {
            put("batch_uuid", uuid.toString()); put("dry_run", true); put("rows", rows.size); put("inserted", n.inserted); put("updated", n.updated); put("unchanged", n.unchanged)
            put("errors", issuesJson(c.errors)); put("errors_truncated", c.errors.size > LV_MAX_ISSUES)
            put("warnings", issuesJson(c.warnings)); put("warnings_truncated", c.warnings.size > LV_MAX_ISSUES)
            put("content_sha256", hash)
        }
    }
    val reason = AdminSupport.reason((body["change_reason"] as? JsonPrimitive)?.takeIf { it.isString }?.content)
    AdminSupport.noNul("body.change_reason", reason)
    return admWrite {
        d.db.jdbi.inTransaction<JsonElement, Exception> { h ->
            lvLock(h, month)
            val lines = lvLines(rows.filter { it.scopeType != null && it.scopeId != null && it.level != null && it.productId != null && it.std != null && it.unit != null && it.memo != null })
            // Replay first: the stored revision answers before the month window is judged again; the same maker and the same lines get the first result with the status it has now.
            h.createQuery("SELECT r.id, r.created_by, r.lines::text, r.result::text, r.status, s.month FROM app.target_revision r JOIN app.target_set s ON s.id = r.target_set_id WHERE r.batch_uuid = :u").bind("u", uuid)
                .map { rs, _ -> arrayOf<Any?>(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getDate(6).toLocalDate()) }.findOne().orElse(null)?.let { s ->
                    val same = s[1] == p.userId && s[5] == month && s[2] != null && lines.size == (Json.parseToJsonElement(s[2] as String) as JsonArray).size &&
                        ApprovalRules.canonical(Json.parseToJsonElement(s[2] as String)) == ApprovalRules.canonical(lines)
                    if (!same) throw ApiProblem(ProblemCode.ERR_CONFLICT, "batch_uuid was already used for a different batch", errors = listOf(FieldError("body.batch_uuid", "batch_uuid_reused")))
                    val first = s[3]?.let { Json.parseToJsonElement(it as String) as? JsonObject } ?: buildJsonObject { put("batch_uuid", uuid.toString()); put("inserted", 0); put("updated", 0); put("unchanged", rows.size) }
                    return@inTransaction JsonObject(first + mapOf("revision_id" to JsonPrimitive(s[0] as Long), "revision_status" to JsonPrimitive(s[4] as String)))
                }
            val c = lvCheck(h, rows, month, current, zoneOk)
            c.errors.firstOrNull { it.code == "out_of_scope" }?.let { throw TargetPortal.outOfScope("body.rows/${it.row - 1}/scope_id") }
            if (c.errors.isNotEmpty()) throw ApiProblem(ProblemCode.ERR_VALIDATION, "${c.errors.size} row errors", errors = c.errors.take(LV_MAX_ISSUES).map { e ->
                FieldError(if (e.column == "month") "body.month" else "body.rows/${e.row - 1}/" + when (e.column) { "scope" -> "scope_id"; "product" -> "product_id"; "quantity" -> "std_target"; "unit" -> "std_unit"; else -> "memo_target" }, e.code)
            })
            TargetPortal.requireSamePreview(preview, hash)
            val n = lvCounts(c, month)
            val setId = targetSetId(h, month, p.userId)
            val revNo = h.createQuery("SELECT COALESCE(max(revision_no), 0) + 1 FROM app.target_revision WHERE target_set_id = :s").bind("s", setId).mapTo(Int::class.java).one()
            val summaryText = lvScopeSummary(c.ok)
            val approvals = d.approvals
            val submitted = if (approvals != null && approvals.requiresApproval(h, TARGET_REVISION_SUBJECT))
                approvals.submit(h, p, SubmitInput(uuid, TARGET_REVISION_SUBJECT, uuid.toString(), null, lvPayload(month, reason, lines), reason, null), call.requestId) as? SubmitOutcome.Submitted
            else null
            val result = buildJsonObject {
                put("batch_uuid", uuid.toString()); put("inserted", n.inserted); put("updated", n.updated); put("unchanged", n.unchanged)
                if (submitted != null) {
                    put("status", "pending_approval"); put("approval_request_id", submitted.request.id); put("approval_request_uuid", submitted.request.requestUuid.toString())
                }
            }
            val revisionId = h.createQuery(
                "INSERT INTO app.target_revision (target_set_id, revision_no, batch_uuid, source, change_reason, result, created_by, status, lines, lines_count, scope_summary, approval_request_id) " +
                    "VALUES (:s, :n, :u, 'admin', :r, CAST(:res AS jsonb), :by, :st, CAST(:lines AS jsonb), :cnt, :sum, :req) RETURNING id",
            ).bind("s", setId).bind("n", revNo).bind("u", uuid).bind("r", reason).bind("by", p.userId).bind("st", if (submitted != null) "pending_approval" else "approved")
                .bind("lines", lines.toString()).bind("cnt", lines.size).bind("sum", summaryText).bind("req", submitted?.request?.id)
                .bind("res", JsonObject(result + mapOf("revision_status" to JsonPrimitive(if (submitted != null) "pending_approval" else "approved"))).toString()).mapTo(Long::class.java).one()
            if (submitted == null) lvApply(h, p, p.userId, revisionId, month, setId, c, uuid, reason, call.requestId, LogCtx(null, TargetPortal.lockAfterStart(d.config), today))
            else AuditWriter.write(h, p, "target_revision", revisionId.toString(), "submit", null, buildJsonObject {
                put("month", monthText); put("rows", lines.size); put("approval_request_id", submitted.request.id); put("batch_uuid", uuid.toString())
            }, reason, call.requestId)
            JsonObject(result + mapOf("revision_id" to JsonPrimitive(revisionId), "revision_status" to JsonPrimitive(if (submitted != null) "pending_approval" else "approved")))
        }
    }
}

private fun lvList(call: ApplicationCall, d: RouteTargetDeps): JsonElement {
    val p = call.principal
    if (p.role !in LV_READERS + TargetPortal.entryRoles(d.config)) throw AdminSupport.forbidden("targets are read by ADMIN, SUPERADMIN, SUPPORT, NATIONAL, TSO, DMO and WM")
    val monthText = call.request.queryParameters["month"]?.takeIf { LV_MONTH_RE.matches(it) } ?: bad("query.month", "required")
    val month = YearMonth.parse(monthText).atDay(1)
    val scopeType = call.request.queryParameters["scope_type"]?.also { if (it !in LV_SCOPES) bad("query.scope_type") }
    val zone = AdminSupport.queryId(call, "zone_id")
    val limit = AdminSupport.limit(call, 100, 500)
    val after = AdminSupport.decodeCursor(call, 1)?.get(0)?.toLongOrNull() ?: if (call.request.queryParameters["cursor"] != null) bad("query.cursor") else null
    val today = AdminSupport.today(d.clock)
    val reach = if (p.role in LV_UNJUDGED) null else TargetPortal.callerReach(d.reach, p, today)
    if (zone != null && reach != null && !reach.coversZone(zone)) throw AdminSupport.outOfScope("the zone is outside your reach")
    val judged = reach != null && !reach.national
    return d.db.jdbi.withHandle<JsonElement, Exception> { h ->
        val q = h.createQuery(
            "WITH t AS (SELECT t.id, t.scope_type, t.scope_id, t.product_level, t.product_id, t.std_target, t.std_unit, t.memo_target, t.source, t.updated_at, CASE t.scope_type " +
                "WHEN 'zone' THEN ARRAY(SELECT z.id FROM app.zone z WHERE z.id = t.scope_id) " +
                "WHEN 'territory' THEN ARRAY(SELECT z.id FROM app.zone z WHERE z.territory_id = t.scope_id) " +
                "WHEN 'division' THEN ARRAY(SELECT z.id FROM app.zone z JOIN app.territory tt ON tt.id = z.territory_id WHERE tt.division_id = t.scope_id) " +
                "WHEN 'wing' THEN ARRAY(SELECT z.id FROM app.zone z JOIN app.territory tt ON tt.id = z.territory_id JOIN app.division dv ON dv.id = tt.division_id WHERE dv.wing_id = t.scope_id) " +
                "ELSE ARRAY(SELECT r.zone_id FROM app.route r WHERE r.id = t.scope_id) END AS zones FROM app.target t WHERE t.month = :m AND t.superseded_by_revision_id IS NULL" +
                (if (scopeType != null) " AND t.scope_type = :st" else "") + (if (after != null) " AND t.id > :after" else "") + ") " +
                "SELECT * FROM t WHERE TRUE" + (if (zone != null) " AND :zone = ANY(zones)" else "") + (if (judged) " AND cardinality(zones) > 0 AND zones <@ CAST(:reach AS bigint[])" else "") + " ORDER BY id LIMIT :lim",
        ).bind("m", month).bind("lim", limit + 1)
        if (scopeType != null) q.bind("st", scopeType)
        if (after != null) q.bind("after", after)
        if (zone != null) q.bind("zone", zone)
        if (judged) q.bindArray("reach", Long::class.javaObjectType, reach!!.zoneIds.toList())
        val rows = q.map { rs, _ ->
            rs.getLong("id") to buildJsonObject {
                put("id", rs.getLong("id")); put("scope_type", rs.getString("scope_type")); put("scope_id", rs.getLong("scope_id")); put("month", monthText)
                put("product_level", rs.getString("product_level")); put("product_id", rs.getLong("product_id")); put("std_target", rs.getBigDecimal("std_target").setScale(3).toPlainString())
                put("std_unit", rs.getString("std_unit")); put("memo_target", rs.getInt("memo_target")); put("source", rs.getString("source")); put("updated_at", rs.getTimestamp("updated_at").toInstant().wire())
            }
        }.list()
        val page = rows.take(limit)
        buildJsonObject {
            put("items", buildJsonArray { page.forEach { add(it.second) } })
            if (rows.size > limit) put("next_cursor", AdminSupport.encodeCursor(page.last().first)) else put("next_cursor", JsonNull)
        }
    }
}

// ----- revisions -----

private const val REV_SELECT =
    "SELECT r.id, r.batch_uuid, s.month, r.status, r.lines_count, r.scope_summary, r.created_by, r.created_at, r.approval_request_id, r.change_reason, q.current_level, q.levels_required, q.status AS req_status, " +
        "q.scope_zone_ids FROM app.target_revision r JOIN app.target_set s ON s.id = r.target_set_id LEFT JOIN app.approval_request q ON q.id = r.approval_request_id"

private fun revJson(h: Handle, where: String, bind: (org.jdbi.v3.core.statement.Query) -> Unit, tail: String): List<JsonObject> {
    val q = h.createQuery("$REV_SELECT WHERE $where $tail")
    bind(q)
    class R(val json: JsonObject, val requestId: Long?)
    val rows = q.map { rs, _ ->
        val reqId = rs.getObject("approval_request_id") as Long?
        val status = rs.getString("status")
        val level = if (reqId == null) 1 else if (status == "approved") rs.getInt("levels_required") else rs.getInt("current_level")
        R(
            buildJsonObject {
                put("revision_id", rs.getLong("id")); put("batch_uuid", rs.getString("batch_uuid")); put("month", YearMonth.from(rs.getDate("month").toLocalDate()).toString()); put("status", status)
                put("level", level.coerceIn(1, 5)); put("rows", rs.getInt("lines_count")); put("scope_summary", rs.getString("scope_summary")?.let { JsonPrimitive(it) } ?: JsonNull)
                put("created_by_user_id", rs.getLong("created_by")); put("created_at", rs.getTimestamp("created_at").toInstant().wire())
                put("approval_request_id", reqId?.let { JsonPrimitive(it) } ?: JsonNull); put("change_reason", rs.getString("change_reason")?.let { JsonPrimitive(it) } ?: JsonNull)
            },
            reqId,
        )
    }.list()
    val ids = rows.mapNotNull { it.requestId }
    val decisions = HashMap<Long, MutableList<JsonObject>>()
    if (ids.isNotEmpty()) h.createQuery("SELECT request_id, level, decision, decided_by, decided_at, comment FROM app.approval_decision WHERE request_id = ANY(:ids) ORDER BY request_id, level").bindArray("ids", Long::class.javaObjectType, ids)
        .map { rs, _ ->
            rs.getLong(1) to buildJsonObject {
                put("level", rs.getInt(2)); put("decision", rs.getString(3)); put("user_id", rs.getLong(4)); put("at", rs.getTimestamp(5).toInstant().wire())
                put("note", rs.getString(6)?.let { JsonPrimitive(it) } ?: JsonNull)
            }
        }.list().forEach { decisions.getOrPut(it.first) { ArrayList() }.add(it.second) }
    return rows.map { r -> JsonObject(r.json + mapOf("decisions" to JsonArray(decisions[r.requestId] ?: emptyList()))) }
}

private fun revList(call: ApplicationCall, d: RouteTargetDeps): JsonElement {
    val p = call.principal
    if (p.role !in LV_READERS + TargetPortal.entryRoles(d.config)) throw AdminSupport.forbidden("target revisions are read by ADMIN, SUPERADMIN, SUPPORT, NATIONAL, TSO, DMO and WM")
    val month = call.request.queryParameters["month"]?.let { m -> m.takeIf { LV_MONTH_RE.matches(it) }?.let { YearMonth.parse(it).atDay(1) } ?: bad("query.month") }
    val status = call.request.queryParameters["status"]?.also { if (it !in setOf("pending_approval", "approved", "rejected", "superseded")) bad("query.status") }
    val limit = AdminSupport.limit(call, 50, 200)
    val after = AdminSupport.decodeCursor(call, 1)?.get(0)?.toLongOrNull() ?: if (call.request.queryParameters["cursor"] != null) bad("query.cursor") else null
    val today = AdminSupport.today(d.clock)
    val reach = if (p.role in LV_UNJUDGED) null else TargetPortal.callerReach(d.reach, p, today)
    val judged = reach != null && !reach.national
    return d.db.jdbi.withHandle<JsonElement, Exception> { h ->
        val where = "TRUE" + (if (month != null) " AND s.month = :m" else "") + (if (status != null) " AND r.status = :st" else "") + (if (after != null) " AND r.id < :after" else "") +
            (if (judged) " AND (r.created_by = :me OR (q.id IS NOT NULL AND cardinality(q.scope_zone_ids) > 0 AND q.scope_zone_ids <@ CAST(:reach AS bigint[])))" else "")
        val items = revJson(h, where, { q ->
            if (month != null) q.bind("m", month)
            if (status != null) q.bind("st", status)
            if (after != null) q.bind("after", after)
            if (judged) q.bind("me", p.userId).bindArray("reach", Long::class.javaObjectType, reach!!.zoneIds.toList())
            q.bind("lim", limit + 1)
        }, "ORDER BY r.id DESC LIMIT :lim")
        val page = items.take(limit)
        buildJsonObject {
            put("items", JsonArray(page))
            if (items.size > limit) put("next_cursor", AdminSupport.encodeCursor((page.last()["revision_id"] as JsonPrimitive).content)) else put("next_cursor", JsonNull)
        }
    }
}

private suspend fun revDecide(call: ApplicationCall, d: RouteTargetDeps): JsonElement {
    val p = call.principal
    if (p.role !in LV_READERS + TargetPortal.entryRoles(d.config)) throw AdminSupport.forbidden("target revisions are decided by the roles a policy names")
    val id = call.parameters["revision_id"]?.toLongOrNull()?.takeIf { it >= 1 } ?: bad("path.revision_id")
    val body = call.receiveStrict(JsonObject.serializer())
    body.keys.firstOrNull { it !in setOf("decision", "note") }?.let { bad("body.$it", "unknown_member") }
    val decision = (body["decision"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it == "approve" || it == "reject" } ?: bad("body.decision")
    val note = (body["note"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    val engine = d.approvals ?: throw ApiProblem(ProblemCode.ERR_REQUEST_STATE, "no approval is configured here: a revision is applied when it is written")
    engine.expireDue()
    return admWrite {
        d.db.jdbi.inTransaction<JsonElement, Exception> { h ->
            val found = h.createQuery("SELECT approval_request_id FROM app.target_revision WHERE id = :i").bind("i", id).map { rs, _ -> (rs.getObject(1) as Long?) ?: 0L }.findOne().orElse(null)
                ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "target revision $id")
            if (found == 0L) throw ApiProblem(ProblemCode.ERR_REQUEST_STATE, "the revision was applied without an approval request")
            val req: Long = found
            // The decision uuid is derived from the request, the person and the decision: a retry of the same decision replays, a different decision by the same person does not.
            val decisionUuid = UUID.nameUUIDFromBytes("target-revision-decision:$req:${p.userId}:$decision".toByteArray())
            engine.decide(h, p, req, decision, note, decisionUuid, null, call.requestId)
            revJson(h, "r.id = :i", { q -> q.bind("i", id) }, "").first()
        }
    }
}

/**
 * The approval subject of a level-target revision (D-TARGET-PORTAL-10): `subject_id` is the batch uuid, the payload keeps `{month, change_reason, rows}`. The final
 * approval applies the lines (same tables, same history and audit, the maker stays the maker of record); a rejection marks the revision rejected, a request closed
 * without a decision (withdrawn, superseded, expired) marks it superseded. A line whose scope left the maker's reach since submitting is refused at the approval.
 */
class TargetRevisionSubject(private val clock: AronClock = AronClock.SYSTEM, private val config: ServerConfig? = null, private val reach: ReachResolver? = null) : ApprovalSubject {
    override val type: String = TARGET_REVISION_SUBJECT

    private fun rowsOf(payload: JsonElement?): List<LvRow> = lvParse((payload as JsonObject)["rows"] as JsonArray, "payload.rows")
    private fun monthOf(payload: JsonElement?): LocalDate = YearMonth.parse(((payload as JsonObject)["month"] as JsonPrimitive).content).atDay(1)
    private fun reasonOf(payload: JsonElement?): String = ((payload as JsonObject)["change_reason"] as JsonPrimitive).content

    private fun makerZoneOk(request: ApprovalRequestView): ((Set<Long>) -> Boolean)? {
        val role = Role.entries.firstOrNull { it.wire == request.makerRole } ?: return { false }
        if (!TargetPortal.reachJudged(role)) return null
        val r = TargetPortal.makerReach(reach, request.makerUserId, request.makerRole, AdminSupport.today(clock)) ?: return { false }
        return zoneJudge(r)
    }

    override fun scopeZones(h: Handle, subjectId: String, payload: JsonElement?): Set<Long> = lvScopes(h, rowsOf(payload)).values.flatMap { it.zones }.toSet()

    override fun summarize(h: Handle, subjectId: String, payload: JsonElement?): JsonObject {
        val rows = rowsOf(payload)
        return buildJsonObject {
            put("month", YearMonth.from(monthOf(payload)).toString()); put("rows", rows.size)
            LV_SCOPES.forEach { t -> rows.count { it.scopeType == t }.takeIf { it > 0 }?.let { put(t, it) } }
        }
    }

    private fun revisionOf(h: Handle, request: ApprovalRequestView): Pair<Long, String> =
        h.createQuery("SELECT id, status FROM app.target_revision WHERE batch_uuid = :u FOR UPDATE").bind("u", AdminSupport.uuid(request.subjectId, "subject_id"))
            .map { rs, _ -> rs.getLong(1) to rs.getString(2) }.findOne().orElse(null) ?: throw ApiProblem(ProblemCode.ERR_CONFLICT, "the revision of this request does not exist")

    override fun validateAtDecide(h: Handle, request: ApprovalRequestView) {
        if (revisionOf(h, request).second != "pending_approval") throw ApiProblem(ProblemCode.ERR_CONFLICT, "the revision is no longer pending")
        val today = AdminSupport.today(clock)
        val c = try {
            lvCheck(h, rowsOf(request.payload), monthOf(request.payload), today.withDayOfMonth(1), makerZoneOk(request))
        } catch (e: ApiProblem) {
            throw ApiProblem(ProblemCode.ERR_CONFLICT, "the revision can no longer be read; submit it again")
        }
        if (c.errors.isNotEmpty()) throw ApiProblem(ProblemCode.ERR_CONFLICT, "${c.errors.size} lines are no longer valid or no longer in the maker's territory; submit the revision again")
    }

    override fun apply(h: Handle, request: ApprovalRequestView, actor: AronPrincipal) {
        val month = monthOf(request.payload)
        lvLock(h, month)
        validateAtDecide(h, request)
        val today = AdminSupport.today(clock)
        val c = lvCheck(h, rowsOf(request.payload), month, today.withDayOfMonth(1), makerZoneOk(request))
        val setId = targetSetId(h, month, request.makerUserId)
        lvApply(h, actor, request.makerUserId, revisionOf(h, request).first, month, setId, c, AdminSupport.uuid(request.subjectId, "subject_id"), reasonOf(request.payload), null, LogCtx(request.id, TargetPortal.lockAfterStart(config), today))
    }

    override fun onReject(h: Handle, request: ApprovalRequestView, actor: AronPrincipal, comment: String?) {
        h.createUpdate("UPDATE app.target_revision SET status = 'rejected' WHERE batch_uuid = :u AND status = 'pending_approval'").bind("u", AdminSupport.uuid(request.subjectId, "subject_id")).execute()
    }

    override fun onClosed(h: Handle, request: ApprovalRequestView, status: String) {
        h.createUpdate("UPDATE app.target_revision SET status = 'superseded' WHERE batch_uuid = :u AND status = 'pending_approval'").bind("u", AdminSupport.uuid(request.subjectId, "subject_id")).execute()
    }
}
