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
import com.aktcl.aron.backend.platform.approval.ApprovalEngine
import com.aktcl.aron.backend.platform.approval.ApprovalRequestView
import com.aktcl.aron.backend.platform.approval.ApprovalRules
import com.aktcl.aron.backend.platform.approval.ApprovalSubject
import com.aktcl.aron.backend.platform.approval.SubmitInput
import com.aktcl.aron.backend.platform.approval.SubmitOutcome
import com.aktcl.aron.backend.platform.audience.AudienceEval
import com.aktcl.aron.backend.platform.audience.AudienceMeasures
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
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jdbi.v3.core.Handle
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

/** [approvals]: the approval engine. Null (old wiring) or a direct policy = the version is written at once. [reach] is not read: the audience screens are admin-only and national. */
class AdminAudiencesDeps(val db: Database, val reach: ReachResolver, val guard: AuthGuardDeps, val clock: AronClock = AronClock.SYSTEM, val approvals: ApprovalEngine? = null)

/** Subject type key of an audience version in the approval engine; `subject_id` is the audience key. */
const val AUDIENCE_SUBJECT = "audience_publish"

private val AUDIENCE_ROLES = setOf(Role.SUPERADMIN, Role.ADMIN)
private val AUDIENCE_WRITE_MEMBERS = setOf("request_uuid", "label_en", "label_bn", "tree", "lookback_months", "change_reason")
private const val PREVIEW_SAMPLE = 50
private const val EVAL_TIMEOUT = "SET LOCAL statement_timeout = '20s'"

/**
 * Lane audience-rules (contract 1.57.0, V0337 and V0338): audience definitions. An audience is a key with immutable versions; a version holds a rule over what outlets bought
 * (a tree over the fixed catalogue [AudienceMeasures]) and a lookback of 1 to 6 complete months. Every stored version is published: the row is written on a direct apply or on
 * the final approval of an `audience_publish` request, and the worker job then computes its ONE frozen membership run (`sync/AudienceMaterializeJob`). An offer names a version
 * as a scope node (`audience`, the version id) once its run is complete.
 * - `GET /admin/audience-measures`: the catalogue. `GET /admin/audiences`: the keys with their latest version (or the version `version_id` names) and its run.
 *   `GET /admin/audiences/{key}`: every version with its run and the offers that name it. `GET /admin/audiences/{key}/versions/{version}/members`: the members with evidence.
 * - `POST /admin/audiences/preview`: evaluates a rule now, read-only, nothing stored.
 * - `PUT /admin/audiences/{key}`: writes the next version. `If-Match` is the latest version the caller saw (`"0"` creates the key), a stale one is 412. Idempotent by
 *   `request_uuid` (same maker and content replays, anything else is 409).
 * - Who: SUPERADMIN, or ADMIN with the `discounts` grant (`r` reads, `w` writes). Every other role is refused, the geography-scoped ones included: the members and their
 *   volumes are national data and are not reach-filtered.
 */
fun Route.adminAudiencesRoutes(d: AdminAudiencesDeps) {
    authenticated(d.guard) {
        get("/admin/audience-measures") { call.audiencePrincipal(write = false); call.respond(AudienceMeasures.toJson()) }
        get("/admin/audiences") { call.respond(audList(call, d)) }
        post("/admin/audiences/preview") { call.respond(audPreview(call, d)) }
        get("/admin/audiences/{key}") { call.respond(audDetail(call, d)) }
        put("/admin/audiences/{key}") { call.respond(audWrite(call, d)) }
        get("/admin/audiences/{key}/versions/{version}/members") { call.respond(audMembers(call, d)) }
    }
}

/** Portal only; SUPERADMIN, or ADMIN with the `discounts` module grant. No other role reads or writes an audience. */
internal fun ApplicationCall.audiencePrincipal(write: Boolean): AronPrincipal {
    val p = principal
    if (p.isPhone) throw forbidden("audiences are a portal screen")
    if (p.role !in AUDIENCE_ROLES) throw forbidden("audiences are available to the ADMIN and SUPERADMIN roles only")
    if (p.role == Role.ADMIN) p.modules?.let { m ->
        val a = m[MODULE] ?: throw forbidden("no access to module $MODULE")
        if (write && a != "w") throw forbidden("read-only access to module $MODULE")
    }
    return p
}

/**
 * Runs an evaluation and maps a cancelled statement (SQLSTATE 57014, the `statement_timeout` the caller set) to 400 with the field code `preview_timeout`.
 * Every other failure passes through unchanged.
 */
internal fun <T> audienceTimed(block: () -> T): T = try {
    block()
} catch (e: ApiProblem) {
    throw e
} catch (e: Exception) {
    var c: Throwable? = e
    while (c != null) {
        if (c is java.sql.SQLException && c.sqlState == "57014") {
            throw ApiProblem(ProblemCode.ERR_VALIDATION, "the rule took too long to evaluate; name fewer products or a shorter window", errors = listOf(FieldError("body.tree", "preview_timeout")))
        }
        c = c.cause?.takeIf { it !== c }
    }
    throw e
}

private fun audKey(call: ApplicationCall): String = call.parameters["key"]?.takeIf { AudienceMeasures.KEY_RE.matches(it) } ?: bad("path.key")

/** A stored version, as the API shows it. */
private class AudVersion(
    val id: Long, val key: String, val version: Int, val labelEn: String, val labelBn: String?, val tree: JsonObject, val lookback: Int, val reason: String,
    val maker: Long?, val createdAt: Instant, val approvalRequestId: Long?, val latest: Int,
) {
    fun json(run: AudRun?, offers: List<JsonObject>? = null): JsonObject = buildJsonObject {
        put("audience_version_id", id); put("key", key); put("version", version); put("label_en", labelEn)
        put("label_bn", labelBn?.let { JsonPrimitive(it) } ?: JsonNull)
        put("tree", tree); put("lookback_months", lookback); put("change_reason", reason)
        put("created_by", maker?.let { JsonPrimitive(it) } ?: JsonNull)
        put("created_at", createdAt.wire())
        put("approval_request_id", approvalRequestId?.let { JsonPrimitive(it) } ?: JsonNull)
        put("run", run?.json() ?: JsonNull)
        if (offers != null) put("offers", buildJsonArray { offers.forEach { add(it) } })
    }

    /** What the audit log keeps of a version. */
    fun auditJson(): JsonObject = json(null)
}

private class AudRun(
    val status: String, val refusal: String?, val asOf: LocalDate, val from: LocalDate, val to: LocalDate, val members: Int, val evaluated: Int, val watermark: Instant?, val createdAt: Instant,
) {
    fun json(): JsonObject = buildJsonObject {
        put("status", status); put("refusal_code", refusal?.let { JsonPrimitive(it) } ?: JsonNull)
        put("as_of_month", asOf.toString()); put("window_from", from.toString()); put("window_to", to.toString())
        put("member_count", members); put("evaluated_outlets", evaluated)
        put("watermark_at", watermark?.let { JsonPrimitive(it.wire()) } ?: JsonNull)
        put("created_at", createdAt.wire())
    }
}

private const val AUD_COLS = "v.id, d.def_key, v.version, v.label_en, v.label_bn, v.tree::text, v.lookback_months, v.change_reason, v.created_by, v.created_at, v.approval_request_id, " +
    "(SELECT max(m.version) FROM app.audience_def_version m WHERE m.audience_def_id = d.id)"
private const val AUD_FROM = " FROM app.audience_def d JOIN app.audience_def_version v ON v.audience_def_id = d.id "

private fun java.sql.ResultSet.audVersion(): AudVersion = AudVersion(
    getLong(1), getString(2), getInt(3), getString(4), getString(5), Json.parseToJsonElement(getString(6)) as JsonObject, getInt(7), getString(8),
    getObject(9) as Long?, getTimestamp(10).toInstant(), getObject(11) as Long?, getInt(12),
)

private fun audVersionsOf(h: Handle, key: String): List<AudVersion> =
    h.createQuery("SELECT $AUD_COLS$AUD_FROM WHERE d.def_key = :k ORDER BY v.version DESC").bind("k", key).map { rs, _ -> rs.audVersion() }.list()

private fun audLatestOf(h: Handle, key: String): AudVersion? =
    h.createQuery("SELECT $AUD_COLS$AUD_FROM WHERE d.def_key = :k ORDER BY v.version DESC LIMIT 1").bind("k", key).map { rs, _ -> rs.audVersion() }.findOne().orElse(null)

private fun audRunsOf(h: Handle, versionIds: List<Long>): Map<Long, AudRun> =
    if (versionIds.isEmpty()) emptyMap()
    else h.createQuery(
        "SELECT audience_version_id, status, refusal_code, as_of_month, window_from, window_to, member_count, evaluated_outlets, watermark_at, created_at FROM app.audience_run WHERE audience_version_id = ANY(:v)",
    ).bindArray("v", Long::class.javaObjectType, versionIds).map { rs, _ ->
        rs.getLong(1) to AudRun(
            rs.getString(2), rs.getString(3), rs.getObject(4, LocalDate::class.java), rs.getObject(5, LocalDate::class.java), rs.getObject(6, LocalDate::class.java),
            rs.getInt(7), rs.getInt(8), rs.getTimestamp(9)?.toInstant(), rs.getTimestamp(10).toInstant(),
        )
    }.list().toMap()

/** The offers (by their current version) that name each audience version as a scope node, at most 500 per version. */
private fun audOffersOf(h: Handle, versionIds: List<Long>): Map<Long, List<JsonObject>> =
    if (versionIds.isEmpty()) emptyMap()
    else h.createQuery(
        "SELECT s.node_id, o.id, o.code, ov.title_en, o.status FROM app.offer_version_scope s JOIN app.offer_version ov ON ov.id = s.offer_version_id " +
            "JOIN app.offer o ON o.id = ov.offer_id AND o.current_version_id = ov.id WHERE s.node_type = 'audience' AND s.node_id = ANY(:v) ORDER BY s.node_id, o.id",
    ).bindArray("v", Long::class.javaObjectType, versionIds).map { rs, _ ->
        rs.getLong(1) to buildJsonObject { put("offer_id", rs.getLong(2)); put("code", rs.getString(3)); put("title_en", rs.getString(4)); put("status", rs.getString(5)) }
    }.list().groupBy({ it.first }, { it.second }).mapValues { it.value.take(500) }

private fun audApprovalRequired(h: Handle, d: AdminAudiencesDeps): Boolean = d.approvals?.requiresApproval(h, AUDIENCE_SUBJECT) ?: false

private fun audList(call: ApplicationCall, d: AdminAudiencesDeps): JsonElement {
    call.audiencePrincipal(write = false)
    val versionId = AdminSupport.queryId(call, "version_id")
    val limit = AdminSupport.limit(call)
    val after = AdminSupport.decodeCursor(call, 1)?.single()?.also { if (!AudienceMeasures.KEY_RE.matches(it)) bad("query.cursor") } ?: ""
    return d.db.jdbi.withHandle<JsonElement, Exception> { h ->
        val rows = if (versionId != null) {
            h.createQuery("SELECT $AUD_COLS$AUD_FROM WHERE v.id = :vid AND d.def_key > :after ORDER BY d.def_key LIMIT :lim").bind("vid", versionId).bind("after", after).bind("lim", limit + 1)
                .map { rs, _ -> rs.audVersion() }.list()
        } else {
            h.createQuery(
                "SELECT $AUD_COLS$AUD_FROM WHERE v.version = (SELECT max(x.version) FROM app.audience_def_version x WHERE x.audience_def_id = d.id) AND d.def_key > :after ORDER BY d.def_key LIMIT :lim",
            ).bind("after", after).bind("lim", limit + 1).map { rs, _ -> rs.audVersion() }.list()
        }
        val page = rows.take(limit)
        val runs = audRunsOf(h, page.map { it.id })
        val pending = h.createQuery("SELECT subject_id, id FROM app.approval_request WHERE subject_type = :t AND status = 'pending'").bind("t", AUDIENCE_SUBJECT)
            .map { rs, _ -> rs.getString(1) to rs.getLong(2) }.list().toMap()
        buildJsonObject {
            put("items", buildJsonArray {
                page.forEach { v ->
                    add(buildJsonObject {
                        put("key", v.key); put("latest_version", v.latest); put("version", v.json(runs[v.id]))
                        put("pending_approval_request_id", pending[v.key]?.let { JsonPrimitive(it) } ?: JsonNull)
                    })
                }
            })
            put("next_cursor", if (rows.size > limit) JsonPrimitive(AdminSupport.encodeCursor(page.last().key)) else JsonNull)
            put("approval_required", audApprovalRequired(h, d))
        }
    }
}

private fun audDetail(call: ApplicationCall, d: AdminAudiencesDeps): JsonElement {
    call.audiencePrincipal(write = false)
    val key = audKey(call)
    val out = d.db.jdbi.withHandle<JsonObject, Exception> { h ->
        val versions = audVersionsOf(h, key)
        if (versions.isEmpty()) throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "no such audience")
        val ids = versions.map { it.id }
        val runs = audRunsOf(h, ids); val offers = audOffersOf(h, ids)
        val pending = h.createQuery("SELECT id FROM app.approval_request WHERE subject_type = :t AND subject_id = :k AND status = 'pending'").bind("t", AUDIENCE_SUBJECT).bind("k", key)
            .mapTo(Long::class.java).findOne().orElse(null)
        buildJsonObject {
            put("key", key); put("latest_version", versions.first().version)
            put("pending_approval_request_id", pending?.let { JsonPrimitive(it) } ?: JsonNull)
            put("approval_required", audApprovalRequired(h, d))
            put("versions", buildJsonArray { versions.forEach { add(it.json(runs[it.id], offers[it.id].orEmpty())) } })
        }
    }
    call.response.headers.append("ETag", "\"${(out["latest_version"] as JsonPrimitive).content}\"")
    return out
}

private fun audMembers(call: ApplicationCall, d: AdminAudiencesDeps): JsonElement {
    call.audiencePrincipal(write = false)
    val key = audKey(call)
    val version = call.parameters["version"]?.toIntOrNull()?.takeIf { it >= 1 } ?: bad("path.version")
    val limit = AdminSupport.limit(call)
    val after = AdminSupport.decodeCursor(call, 1)?.single()?.let { it.toLongOrNull()?.takeIf { v -> v >= 1 } ?: bad("query.cursor") } ?: 0L
    return d.db.jdbi.withHandle<JsonElement, Exception> { h ->
        val vid = h.createQuery("SELECT v.id$AUD_FROM WHERE d.def_key = :k AND v.version = :n").bind("k", key).bind("n", version).mapTo(Long::class.java).findOne().orElse(null)
            ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "no such audience version")
        // A version with no run yet, or a refused one, has no member: an empty page.
        val rows = h.createQuery(
            "SELECT m.outlet_id, m.evidence::text FROM app.audience_member m JOIN app.audience_run r ON r.id = m.run_id " +
                "WHERE r.audience_version_id = :v AND r.status = 'complete' AND m.outlet_id > :after ORDER BY m.outlet_id LIMIT :lim",
        ).bind("v", vid).bind("after", after).bind("lim", limit + 1).map { rs, _ -> rs.getLong(1) to Json.parseToJsonElement(rs.getString(2)) }.list()
        val page = rows.take(limit)
        buildJsonObject {
            put("items", buildJsonArray { page.forEach { (outlet, evidence) -> add(buildJsonObject { put("outlet_id", outlet); put("evidence", evidence) }) } })
            put("next_cursor", if (rows.size > limit) JsonPrimitive(AdminSupport.encodeCursor(page.last().first)) else JsonNull)
        }
    }
}

/** The named brands (product nodes of level `brand`) and SKUs must exist. */
private fun audCheckIds(h: Handle, tree: AudienceMeasures.Tree, pointer: String) {
    tree.leaves.forEachIndexed { i, l ->
        val brand = l.measure == AudienceMeasures.BRAND_QTY
        val n = h.createQuery(if (brand) "SELECT count(*) FROM app.product_node WHERE level = 'brand' AND id = ANY(:i)" else "SELECT count(*) FROM app.sku WHERE id = ANY(:i)")
            .bindArray("i", Long::class.javaObjectType, l.ids).mapTo(Int::class.java).one()
        if (n != l.ids.size) bad("$pointer.items[$i].ids", if (brand) "unknown_brand" else "unknown_sku")
    }
}

/** Evaluates under the 20 second limit inside the caller's transaction and refuses the two results a version may not have. */
private fun audEvaluate(h: Handle, rule: AudienceMeasures.Content, asOf: LocalDate, limit: Int, pointer: String): AudienceEval.Result {
    h.execute(EVAL_TIMEOUT)
    val r = AudienceEval.evaluate(h, rule.tree, rule.lookbackMonths, asOf, limit)
    if (r.mixedUnits) bad(pointer, AudienceMeasures.MIXED_UNITS)
    if (r.memberCount > AudienceMeasures.MAX_MEMBERS) bad(pointer, AudienceMeasures.TOO_MANY_MEMBERS)
    return r
}

private suspend fun audPreview(call: ApplicationCall, d: AdminAudiencesDeps): JsonElement {
    call.audiencePrincipal(write = false)
    val rule = AudienceMeasures.parseContent(call.receiveStrict(JsonObject.serializer(), 64L * 1024))
    val asOf = AudienceEval.asOfMonth(d.clock.now())
    return audienceTimed {
        d.db.jdbi.inTransaction<JsonElement, Exception> { h ->
            h.execute("SET TRANSACTION READ ONLY")
            audCheckIds(h, rule.tree, "body.tree")
            val r = audEvaluate(h, rule, asOf, PREVIEW_SAMPLE, "body.tree")
            val watermark = AudienceEval.watermark(h)
            buildJsonObject {
                put("as_of_month", asOf.toString()); put("member_count", r.memberCount); put("evaluated_outlets", r.evaluated)
                put("watermark_at", watermark?.let { JsonPrimitive(it.wire()) } ?: JsonNull)
                put("sample", buildJsonArray { r.members.forEach { m -> add(buildJsonObject { put("outlet_id", m.outletId); put("evidence", m.evidence) }) } })
            }
        }
    }
}

/** The content of a write, validated (shape, whitelist, ranges) but not yet checked against the database. */
private class AudContent(val key: String, val labelEn: String, val labelBn: String?, val rule: AudienceMeasures.Content, val reason: String) {
    private fun content(): JsonObject = buildJsonObject {
        put("key", key); put("label_en", labelEn); put("label_bn", labelBn?.let { JsonPrimitive(it) } ?: JsonNull)
        put("tree", rule.tree.toJson()); put("lookback_months", rule.lookbackMonths); put("change_reason", reason)
    }

    /** The payload an approval request keeps: the content, the version it is based on and what the maker saw at submit. */
    fun payload(baseVersion: Int, memberCountAtSubmit: Int, asOfMonth: String): JsonObject =
        JsonObject(content() + mapOf("base_version" to JsonPrimitive(baseVersion), "member_count_at_submit" to JsonPrimitive(memberCountAtSubmit), "as_of_month" to JsonPrimitive(asOfMonth)))

    /** What the idempotency hash covers: the content alone (a retry after the key moved, or after the data changed, is the same request). */
    fun hash(): ByteArray = ApprovalRules.sha256Hex(ApprovalRules.canonical(content())).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}

private val PAYLOAD_ONLY = setOf("key", "base_version", "member_count_at_submit", "as_of_month")

private fun audText(o: JsonObject, k: String, max: Int, pointer: String): String {
    val p = o[k] as? JsonPrimitive
    if (p == null || p is JsonNull) bad(pointer, "required")
    if (!p.isString) bad(pointer, "invalid_type")
    val v = p.content.trim()
    if (v.isEmpty() || v.length > max) bad(pointer, "length")
    if (v.any { it.isISOControl() }) bad(pointer, "invalid_character")
    return v
}

/** Shape and whitelist checks of a write body without its `request_uuid` (no database). */
private fun audParse(key: String, body: JsonObject, pointerBase: String = "body"): AudContent {
    body.keys.firstOrNull { it !in AUDIENCE_WRITE_MEMBERS }?.let { bad("$pointerBase.$it", "unknown_member") }
    val labelEn = audText(body, "label_en", 80, "$pointerBase.label_en")
    val labelBn = body["label_bn"]?.takeIf { it !is JsonNull }?.let { audText(body, "label_bn", 80, "$pointerBase.label_bn") }
    val rule = AudienceMeasures.parseContent(JsonObject(body.filterKeys { it == "tree" || it == "lookback_months" }), pointerBase)
    val reason = AdminSupport.reason((body["change_reason"] as? JsonPrimitive)?.takeIf { it.isString }?.content, "$pointerBase.change_reason")
    AdminSupport.noNul("$pointerBase.change_reason", reason)
    return AudContent(key, labelEn, labelBn, rule, reason)
}

private fun audLock(h: Handle, key: String) { h.createQuery("SELECT pg_advisory_xact_lock(hashtextextended(:k, 0))").bind("k", "audience-def:$key").mapTo(String::class.java).findOne() }

/** Writes the next version of [c.key] (creating the key when it has none). The caller holds the key lock and has checked the content. The worker job creates the run. */
private fun audInsertVersion(h: Handle, actor: AronPrincipal?, makerId: Long, c: AudContent, requestUuid: UUID, approvalRequestId: Long?, requestId: String?, at: Instant): AudVersion {
    val latest = audLatestOf(h, c.key)
    // The definition row is immutable (no UPDATE), so an existing key is read, never touched.
    h.createUpdate("INSERT INTO app.audience_def (def_key, created_by) VALUES (:k, :by) ON CONFLICT (def_key) DO NOTHING").bind("k", c.key).bind("by", makerId).execute()
    val defId = h.createQuery("SELECT id FROM app.audience_def WHERE def_key = :k").bind("k", c.key).mapTo(Long::class.java).one()
    val next = (latest?.version ?: 0) + 1
    h.createUpdate(
        "INSERT INTO app.audience_def_version (audience_def_id, version, label_en, label_bn, tree, lookback_months, content_sha256, change_reason, request_uuid, approval_request_id, created_by, created_at) " +
            "VALUES (:d, :v, :en, :bn, CAST(:t AS jsonb), :n, :h, :why, :ru, :ar, :by, :at)",
    ).bind("d", defId).bind("v", next).bind("en", c.labelEn).bind("bn", c.labelBn).bind("t", c.rule.tree.toJson().toString()).bind("n", c.rule.lookbackMonths).bind("h", c.hash())
        .bind("why", c.reason).bind("ru", requestUuid).bind("ar", approvalRequestId).bind("by", makerId).bind("at", OffsetDateTime.ofInstant(at, ZoneOffset.UTC)).execute()
    val saved = audLatestOf(h, c.key)!!
    AuditWriter.write(h, actor, "audience_def", c.key, if (latest == null) "create" else "revise", latest?.auditJson(), saved.auditJson(), c.reason, requestId)
    return saved
}

private fun audResult(v: AudVersion?, status: String, replayed: Boolean, approvalRequestId: Long?): JsonObject = buildJsonObject {
    put("status", status); put("replayed", replayed)
    put("version", v?.let { JsonPrimitive(it.version) } ?: JsonNull)
    put("audience_version_id", v?.let { JsonPrimitive(it.id) } ?: JsonNull)
    put("approval_request_id", (approvalRequestId ?: v?.approvalRequestId)?.let { JsonPrimitive(it) } ?: JsonNull)
}

private suspend fun audWrite(call: ApplicationCall, d: AdminAudiencesDeps): JsonElement {
    val p = call.audiencePrincipal(write = true)
    val key = audKey(call)
    val ifMatch = AdminSupport.ifMatch(call)
    val body = call.receiveStrict(JsonObject.serializer(), 64L * 1024)
    val uuidText = (body["request_uuid"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: bad("body.request_uuid", "required")
    val uuid = AdminSupport.uuid(uuidText, "body.request_uuid")
    val content = audParse(key, JsonObject(body.toMap() - "request_uuid"))
    val now = d.clock.now()
    return audienceTimed {
        admWrite {
            d.db.jdbi.inTransaction<JsonElement, Exception> { h ->
                audLock(h, key)
                // Replay first, before the version is judged again: a retry after the commit carries a stale If-Match.
                h.createQuery("SELECT $AUD_COLS, v.content_sha256$AUD_FROM WHERE v.request_uuid = :u").bind("u", uuid)
                    .map { rs, _ -> rs.audVersion() to rs.getBytes(13) }.findOne().orElse(null)?.let { (old, sha) ->
                        if (old.key != key || old.maker != p.userId || !sha.contentEquals(content.hash())) throw ApiProblem(ProblemCode.ERR_CONFLICT, "request_uuid was already used for a different request")
                        return@inTransaction audResult(old, "committed", true, null)
                    }
                val approvals = d.approvals
                // A retry of a request that is already pending carries what the stored request holds (the key and the sales may have moved since).
                val stored = if (approvals == null) null else h.createQuery("SELECT payload::text FROM app.approval_request WHERE request_uuid = :u AND subject_type = :t AND subject_id = :k").bind("u", uuid).bind("t", AUDIENCE_SUBJECT).bind("k", key)
                    .mapTo(String::class.java).findOne().orElse(null)?.let { Json.parseToJsonElement(it) as? JsonObject }
                val latest = audLatestOf(h, key)
                val base: Int; val memberCount: Int; val asOf: String
                if (stored != null) {
                    base = (stored["base_version"] as JsonPrimitive).content.toInt()
                    memberCount = (stored["member_count_at_submit"] as JsonPrimitive).content.toInt()
                    asOf = (stored["as_of_month"] as JsonPrimitive).content
                } else {
                    if ((latest?.version ?: 0) != ifMatch) throw AdminSupport.preconditionFailed()
                    audCheckIds(h, content.rule.tree, "body.tree")
                    val month = AudienceEval.asOfMonth(now)
                    base = latest?.version ?: 0
                    memberCount = audEvaluate(h, content.rule, month, 1, "body.tree").memberCount
                    asOf = month.toString()
                    h.execute("SET LOCAL statement_timeout TO DEFAULT")
                }
                if (approvals != null && (stored != null || approvals.requiresApproval(h, AUDIENCE_SUBJECT))) {
                    val o = approvals.submit(h, p, SubmitInput(uuid, AUDIENCE_SUBJECT, key, base, content.payload(base, memberCount, asOf), content.reason, null), call.requestId)
                    if (o is SubmitOutcome.Submitted) return@inTransaction audResult(null, "pending_approval", o.replayed, o.request.id)
                }
                audResult(audInsertVersion(h, p, p.userId, content, uuid, null, call.requestId, now), "committed", false, null)
            }
        }
    }
}

/**
 * The approval subject of an audience version: under a non-direct policy `PUT /admin/audiences/{key}` validates and submits; the final approval writes the version in the same
 * transaction as the last decision, only if the key still stands at the version the maker saw (else 409: submit again). The worker job then computes the membership run. Under
 * the direct policy (the default) the engine is never touched.
 */
class AudiencePublishSubject(private val clock: AronClock = AronClock.SYSTEM) : ApprovalSubject {
    override val type: String = AUDIENCE_SUBJECT

    /** The stored payload is the validated content; it is parsed again so a tampered row cannot slip past the rules. */
    private fun contentOf(payload: JsonElement?): AudContent {
        val o = payload as JsonObject
        return audParse((o["key"] as JsonPrimitive).content, JsonObject(o.toMap() - PAYLOAD_ONLY), "payload")
    }

    override fun summarize(h: Handle, subjectId: String, payload: JsonElement?): JsonObject {
        val c = contentOf(payload)
        val o = payload as JsonObject
        return buildJsonObject {
            put("label_en", c.labelEn); put("lookback_months", c.rule.lookbackMonths); put("leaf_count", c.rule.tree.leaves.size)
            put("member_count_at_submit", (o["member_count_at_submit"] as JsonPrimitive).content.toInt()); put("as_of_month", (o["as_of_month"] as JsonPrimitive).content)
        }
    }

    override fun validateAtDecide(h: Handle, request: ApprovalRequestView) {
        val c = contentOf(request.payload)
        audLock(h, c.key)
        val base = ((request.payload as JsonObject)["base_version"] as JsonPrimitive).content.toInt()
        if ((audLatestOf(h, c.key)?.version ?: 0) != base) throw ApiProblem(ProblemCode.ERR_CONFLICT, "the audience changed since the request was made; submit it again")
        try { audCheckIds(h, c.rule.tree, "payload.tree") } catch (e: ApiProblem) {
            throw ApiProblem(ProblemCode.ERR_CONFLICT, "the request is no longer valid (${e.message}); submit it again")
        }
    }

    override fun apply(h: Handle, request: ApprovalRequestView, actor: AronPrincipal) {
        validateAtDecide(h, request)
        audInsertVersion(h, actor, request.makerUserId, contentOf(request.payload), request.requestUuid, request.id, null, clock.now())
    }
}
