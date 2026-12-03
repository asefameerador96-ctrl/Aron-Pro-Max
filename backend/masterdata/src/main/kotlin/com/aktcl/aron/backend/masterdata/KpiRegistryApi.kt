package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.backend.config.AuditWriter
import com.aktcl.aron.backend.masterdata.AdminSupport.bad
import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AronPrincipal
import com.aktcl.aron.backend.platform.AuthGuardDeps
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.approval.ApprovalEngine
import com.aktcl.aron.backend.platform.approval.ApprovalRequestView
import com.aktcl.aron.backend.platform.approval.ApprovalRules
import com.aktcl.aron.backend.platform.approval.ApprovalSubject
import com.aktcl.aron.backend.platform.approval.PreparedSubmission
import com.aktcl.aron.backend.platform.approval.SubmitInput
import com.aktcl.aron.backend.platform.approval.SubmitOutcome
import com.aktcl.aron.backend.platform.authenticated
import com.aktcl.aron.backend.platform.kpi.KpiFilters
import com.aktcl.aron.backend.platform.kpi.KpiMeasures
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
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/** [approvals]: the approval engine. Null (tests, old wiring) or a direct policy = the version is written at once. */
class KpiRegistryDeps(val db: Database, val guard: AuthGuardDeps, val clock: AronClock = AronClock.SYSTEM, val approvals: ApprovalEngine? = null)

/** Subject type key of a KPI definition version in the approval engine. */
const val KPI_DEF_SUBJECT = "kpi_def_commit"

private val WRITERS = setOf(Role.ADMIN, Role.SUPERADMIN)
private val READERS = setOf(Role.ADMIN, Role.SUPERADMIN, Role.SUPPORT, Role.NATIONAL, Role.TOP)
private val MONTH_RE = Regex("^[0-9]{4}-(0[1-9]|1[0-2])$")
private val WRITE_MEMBERS = setOf("request_uuid", "label_en", "label_bn", "measure", "unit", "filters", "period", "roles", "display_order", "active", "effective_month", "change_reason")

/**
 * D-KPI-REG-01 (T1, money-adjacent: the KPI figures decide what a field force is measured on): the KPI registry admin. A definition is a key with versions; a version names a
 * source measure from the FIXED catalogue ([KpiMeasures]; nothing is an expression), the whitelisted filters, the roles that see it, the order and the active flag, effective from the
 * first day of a month that is later than the current Dhaka month (a month is never computed under two definitions, and a past figure is never restated).
 * - `GET /admin/kpi-measures`: the catalogue the form offers; `GET /admin/kpi-defs`: the definitions in force on a date, with the latest version and any pending approval;
 *   `GET /admin/kpi-defs/{key}`: every version of one key, newest first.
 * - `PUT /admin/kpi-defs/{key}`: writes the next version. `If-Match` is the latest version the caller saw (`"0"` creates a key), a stale one is 412. Idempotent by `request_uuid`
 *   (same content and maker replays the stored answer, other content is 409). Under a non-direct approval policy of subject `kpi_def_commit` the version waits as an approval request
 *   (answer `status: pending_approval`) and its final approval writes it ([KpiDefCommitSubject]); under the direct policy (the default) it is written at once.
 * - Reach: the registry is global configuration, so the gate is the role (ADMIN and SUPERADMIN write, those and SUPPORT, NATIONAL read) and the module grant `targets` (AdminModules).
 */
fun Route.kpiRegistryRoutes(d: KpiRegistryDeps) {
    authenticated(d.guard) {
        get("/admin/kpi-measures") { gateRead(call); call.respond(KpiMeasures.toJson()) }
        get("/admin/kpi-defs") { call.respond(list(call, d)) }
        get("/admin/kpi-defs/{key}") { call.respond(detail(call, d)) }
        put("/admin/kpi-defs/{key}") { call.respond(write(call, d)) }
    }
}

private fun gateRead(call: ApplicationCall) {
    if (call.principal.role !in READERS) throw AdminSupport.forbidden("the KPI registry is read by ADMIN, SUPERADMIN, SUPPORT and NATIONAL")
}

private fun keyParam(call: ApplicationCall): String = call.parameters["key"]?.takeIf { KpiMeasures.KEY_RE.matches(it) } ?: bad("path.key")

/** A stored version, as the API shows it. */
private class Version(
    val key: String, val version: Int, val effectiveFrom: LocalDate, val labelEn: String, val labelBn: String, val measure: String, val unit: String, val filters: JsonObject,
    val period: String, val roles: List<String>, val displayOrder: Int, val active: Boolean, val reason: String, val requestUuid: UUID, val maker: Long?, val createdAt: java.time.Instant, val approvalRequestId: Long?,
) {
    fun json(): JsonObject = buildJsonObject {
        put("key", key); put("version", version); put("effective_from", effectiveFrom.toString())
        put("label_en", labelEn); put("label_bn", labelBn); put("measure", measure); put("unit", unit); put("filters", filters); put("period", period)
        put("roles", buildJsonArray { roles.sorted().forEach { add(JsonPrimitive(it)) } })
        put("display_order", displayOrder); put("active", active); put("change_reason", reason)
        put("created_by", maker?.let { JsonPrimitive(it) } ?: JsonNull)
        put("created_at", createdAt.wire())
        put("approval_request_id", approvalRequestId?.let { JsonPrimitive(it) } ?: JsonNull)
    }
}

private const val VERSION_COLS = "d.def_key, v.version, v.effective_from, v.label_en, v.label_bn, v.measure_code, v.unit, v.filters::text, v.period, v.roles, v.display_order, v.active, v.change_reason, v.request_uuid, v.created_by, v.created_at, v.approval_request_id"

private fun java.sql.ResultSet.version(): Version = Version(
    getString(1), getInt(2), getObject(3, LocalDate::class.java), getString(4), getString(5), getString(6), getString(7), Json.parseToJsonElement(getString(8)) as JsonObject, getString(9),
    (getArray(10).array as Array<*>).map { it as String }, getInt(11), getBoolean(12), getString(13), getObject(14, UUID::class.java), getObject(15) as Long?, getTimestamp(16).toInstant(), getObject(17) as Long?,
)

private fun versionsOf(h: Handle, key: String): List<Version> =
    h.createQuery("SELECT $VERSION_COLS FROM app.kpi_def d JOIN app.kpi_def_version v ON v.kpi_def_id = d.id WHERE d.def_key = :k ORDER BY v.version DESC").bind("k", key).map { rs, _ -> rs.version() }.list()

private fun latestOf(h: Handle, key: String): Version? =
    h.createQuery("SELECT $VERSION_COLS FROM app.kpi_def d JOIN app.kpi_def_version v ON v.kpi_def_id = d.id WHERE d.def_key = :k ORDER BY v.version DESC LIMIT 1").bind("k", key).map { rs, _ -> rs.version() }.findOne().orElse(null)

private fun list(call: ApplicationCall, d: KpiRegistryDeps): JsonElement {
    gateRead(call)
    val asOf = AdminSupport.queryDate(call, "as_of") ?: AdminSupport.today(d.clock)
    return d.db.jdbi.withHandle<JsonElement, Exception> { h ->
        val all = h.createQuery("SELECT $VERSION_COLS FROM app.kpi_def d JOIN app.kpi_def_version v ON v.kpi_def_id = d.id ORDER BY d.def_key, v.version DESC").map { rs, _ -> rs.version() }.list().groupBy { it.key }
        val pending = h.createQuery("SELECT subject_id, id FROM app.approval_request WHERE subject_type = :t AND status = 'pending'").bind("t", KPI_DEF_SUBJECT).map { rs, _ -> rs.getString(1) to rs.getLong(2) }.list().toMap()
        buildJsonObject {
            put("as_of", asOf.toString())
            put("items", buildJsonArray {
                all.forEach { (key, versions) ->
                    val latest = versions.first()
                    // In force on the date: the greatest effective_from not after it, the latest written within a month.
                    val current = versions.filter { !it.effectiveFrom.isAfter(asOf) }.maxWithOrNull(compareBy<Version>({ it.effectiveFrom }, { it.version }))
                    add(buildJsonObject {
                        put("key", key); put("latest_version", latest.version)
                        put("current", current?.json() ?: JsonNull)
                        put("scheduled", if (current == null || current.version != latest.version) latest.json() else JsonNull)
                        put("pending_approval_request_id", pending[key]?.let { JsonPrimitive(it) } ?: JsonNull)
                    })
                }
            })
        }
    }
}

private fun detail(call: ApplicationCall, d: KpiRegistryDeps): JsonElement {
    gateRead(call)
    val key = keyParam(call)
    val out = d.db.jdbi.withHandle<JsonObject, Exception> { h ->
        val versions = versionsOf(h, key)
        if (versions.isEmpty()) throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "no such KPI definition")
        val pending = h.createQuery("SELECT id FROM app.approval_request WHERE subject_type = :t AND subject_id = :k AND status = 'pending'").bind("t", KPI_DEF_SUBJECT).bind("k", key).mapTo(Long::class.java).findOne().orElse(null)
        buildJsonObject {
            put("key", key); put("latest_version", versions.first().version)
            put("pending_approval_request_id", pending?.let { JsonPrimitive(it) } ?: JsonNull)
            put("versions", buildJsonArray { versions.forEach { add(it.json()) } })
        }
    }
    call.response.headers.append("ETag", "\"${(out["latest_version"] as JsonPrimitive).content}\"")
    return out
}

/** The content of a request, validated (shape, whitelist, ranges) but not yet checked against the database. */
private class Content(
    val key: String, val labelEn: String, val labelBn: String, val measure: String, val unit: String, val filters: KpiFilters, val period: String, val roles: List<String>,
    val displayOrder: Int, val active: Boolean, val effectiveMonth: LocalDate, val reason: String,
) {
    /** The payload an approval request keeps and the hash input: canonical, so the same content is the same hash. */
    fun payload(baseVersion: Int): JsonObject = buildJsonObject {
        put("key", key); put("base_version", baseVersion); put("label_en", labelEn); put("label_bn", labelBn); put("measure", measure); put("unit", unit)
        put("filters", filters.toJson()); put("period", period); put("roles", buildJsonArray { roles.sorted().forEach { add(JsonPrimitive(it)) } })
        put("display_order", displayOrder); put("active", active); put("effective_from", effectiveMonth.toString()); put("change_reason", reason)
    }

    /** What the idempotency hash covers: everything except the base version (a retry after the version moved is the same request). */
    fun hash(): ByteArray = ApprovalRules.sha256Hex(ApprovalRules.canonical(JsonObject(payload(0).toMap() - "base_version"))).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}

private fun text(o: JsonObject, k: String, max: Int, pointer: String = "body.$k"): String {
    val p = o[k] as? JsonPrimitive
    if (p == null || p is JsonNull) bad(pointer, "required")
    if (!p.isString) bad(pointer, "invalid_type")
    val v = p.content.trim()
    if (v.isEmpty() || v.length > max) bad(pointer, "length")
    if (v.any { it.isISOControl() }) bad(pointer, "invalid_character")
    return v
}

/** Shape and whitelist checks of a write body (no database). */
private fun parseContent(key: String, body: JsonObject, pointerBase: String = "body"): Content {
    body.keys.firstOrNull { it !in WRITE_MEMBERS }?.let { bad("$pointerBase.$it", "unknown_member") }
    val measure = text(body, "measure", 40, "$pointerBase.measure")
    val m = KpiMeasures.of(measure) ?: bad("$pointerBase.measure", "unknown_measure")
    val unit = text(body, "unit", 20, "$pointerBase.unit")
    if (unit != m.unit) bad("$pointerBase.unit", "unit_not_of_measure")
    val period = text(body, "period", 20, "$pointerBase.period")
    if (period !in KpiMeasures.PERIODS) bad("$pointerBase.period", "unsupported_period")
    val filtersObj = body["filters"]?.let { it as? JsonObject ?: bad("$pointerBase.filters", "invalid_type") } ?: JsonObject(emptyMap())
    val (filters, ferrors) = KpiFilters.parse(filtersObj)
    if (filters == null) throw ApiProblem(ProblemCode.ERR_VALIDATION, "invalid filters", errors = ferrors.map { FieldError("$pointerBase.filters.${it.first}", it.second) })
    val allowed = m.filters
    for ((k, present) in listOf(KpiMeasures.F_BRANDS to (filters.brandIds != null), KpiMeasures.F_CATEGORIES to (filters.categoryCodes != null), KpiMeasures.F_SKUS to (filters.skuIds != null))) {
        if (present && k !in allowed) bad("$pointerBase.filters.$k", "filter_not_of_measure")
    }
    if (m.code == KpiMeasures.CATEGORY_VOLUME) {
        val c = filters.categoryCodes
        if (c == null || c.size != 1 || c.single() !in KpiMeasures.CATEGORY_ROW_CATEGORIES) bad("$pointerBase.filters.category_codes", "one_category_required")
    }
    if (m.code == KpiMeasures.VOLUME_TOTAL && filters.categoryCodes != setOf("cigarette")) bad("$pointerBase.filters.category_codes", "cigarette_only_required")
    val rolesArr = body["roles"] as? JsonArray ?: bad("$pointerBase.roles", "required")
    if (rolesArr.isEmpty() || rolesArr.size > KpiMeasures.ROLES.size) bad("$pointerBase.roles", "length")
    val roles = rolesArr.map { e -> (e as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it in KpiMeasures.ROLES } ?: bad("$pointerBase.roles", "invalid_value") }
    if (roles.toSet().size != roles.size) bad("$pointerBase.roles", "duplicate")
    val order = (body["display_order"] as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.content?.takeIf { Regex("^(0|[1-9][0-9]{0,3})$").matches(it) }?.toInt() ?: bad("$pointerBase.display_order", "invalid_value")
    val active = (body["active"] as? JsonPrimitive)?.takeIf { !it.isString }?.content.let { when (it) { "true" -> true; "false" -> false; else -> bad("$pointerBase.active", "required") } }
    // The phone's KPI screen cannot tell a hidden figure from a real zero (the bundle carries no definitions), so the two totals stay shown to every field role until the bundle says "not shown" and the phone honours it.
    // The brand rows feed the phone's packet total and the brand screens; the memo total and brand rows also feed the dashboard's memo figure, which has no "hidden" form.
    if (m.code == KpiMeasures.VOLUME_TOTAL || m.code == KpiMeasures.MEMO_TOTAL || m.code == KpiMeasures.BRAND_ROWS) {
        if (!active) bad("$pointerBase.active", "measure_required_on_phone")
        val required = if (m.code == KpiMeasures.VOLUME_TOTAL) KpiMeasures.PHONE_REQUIRED_ROLES else KpiMeasures.SHOWN_REQUIRED_ROLES
        if (!roles.containsAll(required)) bad("$pointerBase.roles", "measure_required_on_phone")
    }
    val monthRaw = text(body, "effective_month", 7, "$pointerBase.effective_month")
    if (!MONTH_RE.matches(monthRaw)) bad("$pointerBase.effective_month", "invalid_month")
    val reason = AdminSupport.reason((body["change_reason"] as? JsonPrimitive)?.takeIf { it.isString }?.content, "$pointerBase.change_reason")
    AdminSupport.noNul("$pointerBase.change_reason", reason)
    return Content(key, text(body, "label_en", 80, "$pointerBase.label_en"), text(body, "label_bn", 160, "$pointerBase.label_bn"), measure, unit, filters, period, roles, order, active, YearMonth.parse(monthRaw).atDay(1), reason)
}

/**
 * Checks of a content against the database and the clock: the month window, the existence of the named brands and SKUs, and the one-slot rule (at most one definition
 * of a singleton measure, or of a category row's category, is active for the same role). Throws the problem; used by the write, the approval submit and the final approval.
 */
private fun checkAgainstData(h: Handle, c: Content, latest: Version?, today: LocalDate, pointerBase: String = "body") {
    val firstAllowed = YearMonth.from(today).plusMonths(1).atDay(1)
    if (c.effectiveMonth.isBefore(firstAllowed)) bad("$pointerBase.effective_month", "must_be_a_later_month")
    if (latest != null && c.effectiveMonth.isBefore(latest.effectiveFrom)) bad("$pointerBase.effective_month", "before_latest_version")
    // A key keeps its measure for good: otherwise a required measure (volume total, memo total, brand rows) could be turned into another one in two steps and vanish from the views.
    if (latest != null && latest.measure != c.measure) bad("$pointerBase.measure", "measure_immutable")
    c.filters.brandIds?.let { ids ->
        val n = h.createQuery("SELECT count(*) FROM app.product_node WHERE level = 'brand' AND id = ANY(:i)").bindArray("i", Long::class.javaObjectType, ids.toList()).mapTo(Int::class.java).one()
        if (n != ids.size) bad("$pointerBase.filters.brand_ids", "unknown_brand")
    }
    c.filters.skuIds?.let { ids ->
        val n = h.createQuery("SELECT count(*) FROM app.sku WHERE id = ANY(:i)").bindArray("i", Long::class.javaObjectType, ids.toList()).mapTo(Int::class.java).one()
        if (n != ids.size) bad("$pointerBase.filters.sku_ids", "unknown_sku")
    }
    if (!c.active) return
    // One slot per (measure, category row category) and role: another key whose LATEST version is active, of the same measure and category, and whose roles overlap, would show a second figure in the same place.
    val others = h.createQuery(
        """
        SELECT d.def_key, v.filters::text, v.roles FROM app.kpi_def d JOIN LATERAL (SELECT * FROM app.kpi_def_version x WHERE x.kpi_def_id = d.id ORDER BY x.version DESC LIMIT 1) v ON true
         WHERE d.def_key <> :k AND v.measure_code = :m AND v.active
        """,
    ).bind("k", c.key).bind("m", c.measure).map { rs, _ -> Triple(rs.getString(1), Json.parseToJsonElement(rs.getString(2)) as JsonObject, (rs.getArray(3).array as Array<*>).map { it as String }) }.list()
    for ((other, filters, roles) in others) {
        if (roles.none { it in c.roles }) continue
        if (c.measure == KpiMeasures.CATEGORY_VOLUME && KpiFilters.parseStored(filters).categoryCodes != c.filters.categoryCodes) continue
        throw ApiProblem(ProblemCode.ERR_CONFLICT, "another active definition ($other) already shows this measure to the same role", errors = listOf(FieldError("$pointerBase.measure", "measure_in_use")))
    }
}

private fun lock(h: Handle, key: String) { h.createQuery("SELECT pg_advisory_xact_lock(hashtextextended(:k, 0))").bind("k", "kpi-def:$key").mapTo(String::class.java).findOne() }

/** Writes the next version of [c.key] (creating the key when it has none). The caller holds the key lock and has checked the content. */
private fun insertVersion(h: Handle, actor: AronPrincipal?, makerId: Long, c: Content, requestUuid: UUID, approvalRequestId: Long?, requestId: String?): Version {
    val latest = latestOf(h, c.key)
    val defId = h.createQuery("INSERT INTO app.kpi_def (def_key, created_by) VALUES (:k, :by) ON CONFLICT (def_key) DO UPDATE SET def_key = EXCLUDED.def_key RETURNING id").bind("k", c.key).bind("by", makerId).mapTo(Long::class.java).one()
    val next = (latest?.version ?: 0) + 1
    h.createUpdate(
        "INSERT INTO app.kpi_def_version (kpi_def_id, version, effective_from, label_en, label_bn, measure_code, unit, filters, period, roles, display_order, active, change_reason, request_uuid, content_sha256, approval_request_id, created_by) " +
            "VALUES (:d, :v, :ef, :en, :bn, :m, :u, CAST(:f AS jsonb), :p, :r, :o, :a, :why, :ru, :h, :ar, :by)",
    ).bind("d", defId).bind("v", next).bind("ef", c.effectiveMonth).bind("en", c.labelEn).bind("bn", c.labelBn).bind("m", c.measure).bind("u", c.unit).bind("f", c.filters.toJson().toString())
        .bind("p", c.period).bindArray("r", String::class.java, c.roles.sorted()).bind("o", c.displayOrder).bind("a", c.active).bind("why", c.reason).bind("ru", requestUuid).bind("h", c.hash())
        .bind("ar", approvalRequestId).bind("by", makerId).execute()
    val saved = latestOf(h, c.key)!!
    AuditWriter.write(h, actor, "kpi_def", c.key, if (latest == null) "create" else "revise", latest?.json(), saved.json(), c.reason, requestId)
    return saved
}

private fun ifMatchOrBad(call: ApplicationCall): Int = AdminSupport.ifMatch(call)

private suspend fun write(call: ApplicationCall, d: KpiRegistryDeps): JsonElement {
    val p = call.principal
    if (p.role !in WRITERS) throw AdminSupport.forbidden("the KPI registry is written by ADMIN and SUPERADMIN")
    val key = keyParam(call)
    val ifMatch = ifMatchOrBad(call)
    val body = call.receiveStrict(JsonObject.serializer(), 64L * 1024)
    val uuidText = (body["request_uuid"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: bad("body.request_uuid", "required")
    val uuid = AdminSupport.uuid(uuidText, "body.request_uuid")
    val content = parseContent(key, JsonObject(body.toMap() - "request_uuid"))
    return admWrite {
        d.db.jdbi.inTransaction<JsonElement, Exception> { h ->
            lock(h, key)
            // Replay first, before the version is judged again: a retry after the commit has a stale If-Match and an earlier effective month would now be past.
            h.createQuery("SELECT $VERSION_COLS, v.content_sha256 FROM app.kpi_def d JOIN app.kpi_def_version v ON v.kpi_def_id = d.id WHERE v.request_uuid = :u").bind("u", uuid)
                .map { rs, _ -> rs.version() to rs.getBytes(18) }.findOne().orElse(null)?.let { (old, sha) ->
                    if (old.key != key || old.maker != p.userId || !sha.contentEquals(content.hash())) throw ApiProblem(ProblemCode.ERR_CONFLICT, "request_uuid was already used for a different request")
                    return@inTransaction result(old, "committed", true, null, null)
                }
            val approvals = d.approvals
            val requested = approvals != null && h.createQuery("SELECT EXISTS (SELECT 1 FROM app.approval_request WHERE request_uuid = :u)").bind("u", uuid).mapTo(Boolean::class.java).one()
            val latest = latestOf(h, key)
            // A retry of a request that is already pending carries the base version the stored request holds (the key may have moved since).
            val base = if (requested) h.createQuery("SELECT (payload ->> 'base_version')::int FROM app.approval_request WHERE request_uuid = :u").bind("u", uuid).mapTo(Int::class.java).findOne().orElse(0) else (latest?.version ?: 0)
            if (!requested && (latest?.version ?: 0) != ifMatch) throw AdminSupport.preconditionFailed()
            val today = AdminSupport.today(d.clock)
            if (!requested) checkAgainstData(h, content, latest, today)
            if (approvals != null && (requested || approvals.requiresApproval(h, KPI_DEF_SUBJECT))) {
                val o = approvals.submit(h, p, SubmitInput(uuid, KPI_DEF_SUBJECT, key, base, content.payload(base), content.reason, null), call.requestId)
                if (o is SubmitOutcome.Submitted) return@inTransaction result(null, "pending_approval", o.replayed, o.request.id, o.request.requestUuid)
            }
            val saved = insertVersion(h, p, p.userId, content, uuid, null, call.requestId)
            result(saved, "committed", false, null, null)
        }
    }
}

private fun result(v: Version?, status: String, replayed: Boolean, requestId: Long?, requestUuid: UUID?): JsonObject = buildJsonObject {
    put("status", status); put("replayed", replayed)
    put("version", v?.json() ?: JsonNull)
    put("approval_request_id", requestId?.let { JsonPrimitive(it) } ?: JsonNull)
    put("approval_request_uuid", requestUuid?.let { JsonPrimitive(it.toString()) } ?: JsonNull)
}

/**
 * The approval subject of a KPI definition version (D-KPI-REG-03): under a non-direct policy `PUT /admin/kpi-defs/{key}` validates and submits; the final approval writes the version in the
 * same transaction as the last decision, only if the key still stands at the version the maker saw (else 409: submit again). Under the direct policy the engine is never touched.
 */
class KpiDefCommitSubject(private val clock: AronClock = AronClock.SYSTEM) : ApprovalSubject {
    override val type: String = KPI_DEF_SUBJECT

    private fun contentOf(payload: JsonElement?): Content {
        val o = payload as JsonObject
        val key = (o["key"] as JsonPrimitive).content
        val month = (o["effective_from"] as JsonPrimitive).content
        // The stored payload is the validated content; it is parsed again so a tampered row cannot slip past the rules.
        return parseContent(key, JsonObject(o.toMap() - "key" - "base_version" - "effective_from" + ("effective_month" to JsonPrimitive(month.substring(0, 7)))), "payload")
    }

    override fun summarize(h: Handle, subjectId: String, payload: JsonElement?): JsonObject {
        val c = contentOf(payload)
        val latest = latestOf(h, c.key)
        return buildJsonObject {
            put("key", c.key); put("label_en", c.labelEn); put("measure", c.measure); put("active", c.active); put("effective_from", c.effectiveMonth.toString())
            put("roles", c.roles.size); put("base_version", latest?.version ?: 0); put("new", latest == null)
            if (latest != null) { put("before_label_en", latest.labelEn); put("before_active", latest.active) }
        }
    }

    /** Submitting through the generic route is not offered: the write route validates against the version the maker saw. */
    override fun prepareSubmit(h: Handle, actor: AronPrincipal, subjectId: String, subjectVersion: Int?, body: JsonObject?): PreparedSubmission? = null

    override fun validateAtDecide(h: Handle, request: ApprovalRequestView) {
        val c = contentOf(request.payload)
        lock(h, c.key)
        val base = (request.payload as JsonObject)["base_version"].let { (it as JsonPrimitive).content.toInt() }
        val latest = latestOf(h, c.key)
        if ((latest?.version ?: 0) != base) throw ApiProblem(ProblemCode.ERR_CONFLICT, "the KPI definition changed since the request was made; submit it again")
        val today = BusinessDateOf.today(clock)
        try { checkAgainstData(h, c, latest, today, "payload") } catch (e: ApiProblem) {
            throw ApiProblem(ProblemCode.ERR_CONFLICT, "the request is no longer valid (${e.message}); submit it again")
        }
    }

    override fun apply(h: Handle, request: ApprovalRequestView, actor: AronPrincipal) {
        validateAtDecide(h, request)
        insertVersion(h, actor, request.makerUserId, contentOf(request.payload), request.requestUuid, request.id, null)
    }
}

private object BusinessDateOf { fun today(clock: AronClock): LocalDate = AdminSupport.today(clock) }
