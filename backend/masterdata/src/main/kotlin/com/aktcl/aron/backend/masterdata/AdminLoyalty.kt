package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.backend.config.AuditWriter
import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AronPrincipal
import com.aktcl.aron.backend.platform.AuthGuardDeps
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.Reach
import com.aktcl.aron.backend.platform.ReachResolver
import com.aktcl.aron.backend.platform.authenticated
import com.aktcl.aron.backend.platform.approval.ApprovalEngine
import com.aktcl.aron.backend.platform.approval.ApprovalRequestView
import com.aktcl.aron.backend.platform.approval.ApprovalSubject
import com.aktcl.aron.backend.platform.approval.SubmitInput
import com.aktcl.aron.backend.platform.approval.SubmitOutcome
import com.aktcl.aron.backend.platform.principal
import com.aktcl.aron.backend.platform.requestId
import com.aktcl.aron.backend.platform.wire
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import com.aktcl.aron.rules.BusinessDate
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.datetime.toJavaLocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.jdbi.v3.core.Handle
import java.math.BigDecimal
import java.security.MessageDigest
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID

// ---------------------------------------------------------------------------------------------------------------------
// Loyalty-programme portal, admin surface (lane portal-loyalty-api, train 2; D-LOY-API-05; contract 1.13.0; brief s5 to s7 defaults):
// programmes: listProgrammes, getProgramme, listProgrammeVersions, createProgramme (always a draft), updateProgramme (a new version while
// draft), setProgrammeStatus (draft -> active by a SUPERADMIN, active -> inactive by SUPERADMIN or ADMIN with `w`), listProgrammeEnrolments,
// putProgrammeEnrolments; gifts: listGifts, getGift, createGift, updateGift (SUPERADMIN only, brief Q3).
// Hooks only for the field: nothing here earns, redeems or posts points, changes the memo, print or the bundle (docs/27: the phone loyalty
// operations stay 501 in this train). No tier threshold, slab or gift is invented: everything is stored exactly as entered, in STD as stored.
// Writer rule (V0158): the portal copies the new version's name, period, dates, points expiry and rules into app.programme in the same
// transaction that sets current_version_id, only while the programme is a draft.
// ---------------------------------------------------------------------------------------------------------------------

@Serializable
data class LoyaltyTierOut(val tier_code: String, val sort_order: Int, val label_en: String, val label_bn: String?, val threshold: String?, val threshold_basis: String)

@Serializable
data class LoyaltyProductOut(val product_level: String, val product_id: Long)

@Serializable
data class LoyaltyScopeOut(val node_type: String, val node_id: Long)

@Serializable
data class ProgrammeVersionOut(
    val programme_version_id: Long, val programme_id: Long, val version_no: Int, val is_current: Boolean, val name_en: String, val name_bn: String?, val period_label: String?,
    val active_from: String, val active_to: String, val points_expire_on: String?, val rules: JsonObject, val tiers: List<LoyaltyTierOut>, val qualifying: List<LoyaltyProductOut>,
    val scope: List<LoyaltyScopeOut>, val change_reason: String?, val created_at: String,
)

@Serializable
data class ProgrammeVersionPageOut(val items: List<ProgrammeVersionOut>, val next_cursor: String?)

@Serializable
data class GiftOut(
    val gift_id: Long, val programme_id: Long, val code: String, val name_en: String, val name_bn: String?, val points_cost: Int?, val tier_codes: List<String>, val image_url: String?,
    val status: String, val version: Int,
)

@Serializable
data class GiftListOut(val items: List<GiftOut>)

@Serializable
data class EnrolmentOut(
    val programme_id: Long, val outlet_id: Long, val league_label: String?, val tier_code: String?, val base_target: String?, val valid_from: String, val valid_to: String?,
    val outlet_code: String, val outlet_name: String,
)

@Serializable
data class EnrolmentPageOut(val items: List<EnrolmentOut>, val next_cursor: String?)

@Serializable
data class BatchResultOut(val batch_uuid: String, val inserted: Int, val updated: Int, val unchanged: Int)

class AdminLoyaltyDeps(
    val db: Database, val reach: ReachResolver, val guard: AuthGuardDeps, val blob: BlobSasIssuer = UnconfiguredBlobSasIssuer, val clock: AronClock = AronClock.SYSTEM,
    /** Test seam only (null in production): called inside the adjustment transaction at "before_pair_lock", "after_balance_read" and "before_insert", so a test can make transactions really overlap with a latch. */
    val adjustHook: ((stage: String, h: Handle) -> Unit)? = null,
    /** The approval engine (D-PROGRAMME-RULES-02). Null, or a direct policy for the subject (the default of every subject), keeps every write exactly as it was. */
    val approvals: ApprovalEngine? = null,
)

private val LOY_READERS = setOf(Role.SUPERADMIN, Role.ADMIN, Role.NATIONAL, Role.TOP, Role.BRAND, Role.WM, Role.DMO, Role.TSO)
private val LOY_ENROLMENT_READERS = LOY_READERS - Role.BRAND          // outlet data: a BRAND user reads programmes and gifts, not outlets (brief s3)
private val LOY_WRITERS = setOf(Role.SUPERADMIN, Role.ADMIN)
private val LOY_NATIONAL = setOf(Role.SUPERADMIN, Role.ADMIN, Role.NATIONAL, Role.TOP)
private val LOY_UUID_V4 = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")
private val TIER_CODE = Regex("^[a-z][a-z0-9_]{1,40}$")
private val GIFT_CODE = Regex("^[a-z][a-z0-9_]{1,40}$")
private val THRESHOLD_RE = Regex("^\\d{1,13}(\\.\\d{1,3})?$")
private val DECIMAL3_RE = Regex("^-?\\d{1,13}(\\.\\d{1,3})?$")
private val LOY_KINDS = setOf("diamond_league", "astha", "campaign", "superstar")
private val LOY_STATUSES = setOf("draft", "active", "inactive")
private val LOY_PRODUCT_LEVELS = setOf("category", "brand", "variant", "sku")
private val LOY_SCOPE_TYPES = setOf("wing", "division", "territory", "zone", "route", "channel", "sub_channel")
private const val LOY_MODULE = "loyalty"
private const val MAX_BATCH_ROWS = 20_000
/** Debit rows (ALL of them, with or without allow_overdraw) per adjustment file: each debit outlet needs its pair lock, and advisory locks live in the shared lock table (D-LOY-API-38, D-LOY-API-40). Credits are not capped. */
private const val MAX_DEBIT_ROWS = 2_000
private const val MAX_LIST = 500

private enum class Need { READ, READ_ENROLMENTS, WRITE, SUPER }

/** All the programme and gift operations of contract 1.13.0. */
fun Route.adminLoyaltyRoutes(d: AdminLoyaltyDeps) {
    authenticated(d.guard) {
        get("/admin/programmes") { call.respond(listProgrammes(call, d)) }
        post("/admin/programmes") { val (o, code) = createProgramme(call, d); respondProgramme(call, o, code) }
        get("/admin/programmes/{id}") { respondProgramme(call, getProgramme(call, d), HttpStatusCode.OK) }
        patch("/admin/programmes/{id}") { respondProgramme(call, updateProgramme(call, d), HttpStatusCode.OK) }
        get("/admin/programmes/{id}/versions") { call.respond(listProgrammeVersions(call, d)) }
        post("/admin/programmes/{id}/status") {
            val r = setProgrammeStatus(call, d)
            if (r.pending != null) call.respond(HttpStatusCode.Accepted, pendingJson(r.pending)) else respondProgramme(call, r.view!!, HttpStatusCode.OK)
        }
        get("/admin/programmes/{id}/enrolments") { call.respond(listEnrolments(call, d)) }
        put("/admin/programmes/{id}/enrolments") { call.respond(putEnrolments(call, d)) }
        put("/admin/programmes/{id}/shops") { call.respond(putProgrammeShops(call, d)) }
        post("/admin/programmes/{id}/adjustments") { val (o, code) = postAdjustment(call, d); call.respond(code, o) }
        put("/admin/programmes/{id}/adjustments") { call.respond(putAdjustments(call, d)) }
        get("/admin/programmes/{id}/ledger") { call.respond(listLedger(call, d)) }
        get("/admin/gifts") { call.respond(listGifts(call, d)) }
        post("/admin/gifts") {
            val r = createGift(call, d)
            if (r.pending != null) call.respond(HttpStatusCode.Accepted, pendingJson(r.pending)) else respondGift(call, r.gift!!, HttpStatusCode.Created)
        }
        get("/admin/gifts/{id}") { respondGift(call, getGift(call, d), HttpStatusCode.OK) }
        patch("/admin/gifts/{id}") {
            val r = updateGift(call, d)
            if (r.pending != null) call.respond(HttpStatusCode.Accepted, pendingJson(r.pending)) else respondGift(call, r.gift!!, HttpStatusCode.OK)
        }
    }
}

private class ProgrammeView(val json: JsonObject, val version: Int, val status: String, val activeTo: LocalDate, val currentVid: Long?, val tierCodes: Set<String>, val spec: ProgSpec?)

private suspend fun respondProgramme(call: ApplicationCall, p: ProgrammeView, code: HttpStatusCode) {
    call.etag(p.version)
    call.respond(code, p.json)
}

private suspend fun respondGift(call: ApplicationCall, g: GiftOut, code: HttpStatusCode) {
    call.etag(g.version)
    call.respond(code, g)
}

// ------------------------------------------------------------------------------------------------ who may do what

private fun loyForbidden(what: String) = ApiProblem(ProblemCode.ERR_FORBIDDEN, what)

/** Portal only, role-gated, and the ADMIN module grant judged here too when the grants are live (the guard judged it first). */
private fun ApplicationCall.loyaltyPrincipal(need: Need, strict: Boolean = false): AronPrincipal {
    val p = principal
    if (p.isPhone) throw loyForbidden("the loyalty programmes are a portal screen")
    val allowed = when (need) { Need.READ -> LOY_READERS; Need.READ_ENROLMENTS -> LOY_ENROLMENT_READERS; Need.WRITE -> LOY_WRITERS; Need.SUPER -> setOf(Role.SUPERADMIN) }
    if (p.role !in allowed) throw loyForbidden(
        when (need) {
            Need.READ -> "loyalty programmes are not available to this role"
            Need.READ_ENROLMENTS -> "enrolled outlets are not available to this role"
            Need.WRITE -> "changing loyalty programmes needs the ADMIN or SUPERADMIN role"
            Need.SUPER -> "only a SUPERADMIN may do this (activation and the gift catalogue)"
        },
    )
    // [strict] (the points adjustment, L-A12 review 11): an ADMIN token WITHOUT the `modules` claim (grants not live) fails CLOSED here, where the older writers let it through (the guard judged the grant first).
    if (strict && p.role == Role.ADMIN && p.modules == null) throw loyForbidden("module grants are not available for this session")
    if (p.role == Role.ADMIN) p.modules?.let { m ->
        val a = m[LOY_MODULE] ?: throw loyForbidden("no access to module $LOY_MODULE")
        if (need == Need.WRITE && a != "w") throw loyForbidden("read-only access to module $LOY_MODULE")
    }
    return p
}

// The shop list upload (ProgrammeShops.kt) uses the same gate, reason, request id and fingerprint.
internal fun ApplicationCall.loyaltyWriter(): AronPrincipal = loyaltyPrincipal(Need.WRITE)
internal fun loyaltyReason(o: JsonObject): String = loyReason(o)
internal fun loyaltyRequestUuid(o: JsonObject, key: String): UUID = loyRequestUuid(o, key)
internal fun loyaltyFingerprint(kind: String, id: Long, o: JsonObject): String = fingerprint(kind, id, o, "batch_uuid")

/** What a reader may see (server-side, from rows: the token's `brands` and `geo` claims are informational and never read here). */
private sealed interface LVis {
    data object All : LVis
    data object Nobody : LVis
    data class Brands(val ids: List<Long>) : LVis
    data class Geo(val scope: com.aktcl.aron.backend.platform.ProgrammeScopeParams) : LVis
}

private fun loyVisibility(h: Handle, p: AronPrincipal, d: AdminLoyaltyDeps): LVis = when (p.role) {
    in LOY_NATIONAL -> LVis.All
    Role.BRAND -> h.createQuery("SELECT brand_id FROM app.user_brand_scope WHERE user_id = :u ORDER BY brand_id").bind("u", p.userId).mapTo(Long::class.java).list()
        .let { if (it.isEmpty()) LVis.Nobody else LVis.Brands(it) }
    Role.WM, Role.DMO, Role.TSO -> d.reach.reach(p.userId, p.role, p.scopeVersion, today(d)).let { r: Reach ->
        if (r.national) LVis.All else LVis.Geo(com.aktcl.aron.backend.platform.ProgrammeScopeParams.ofPortal(r))   // the ONE scope class (push B4); the portal keeps its held zones as both sets
    }
    else -> LVis.Nobody
}

private class LVisSql(val sql: String, val lists: Map<String, List<Long>>)

/**
 * SQL over a version row aliased [v] (LEFT JOINed: a programme made before the portal has none and shows to everyone who may read, as "no product,
 * no place"). Brand: the version names no product or one of its products is, or sits under, one of the user's brands. Geography: the version names
 * no wing/division/territory/zone/route (channel rows do not narrow geography) or one of them contains a zone of the user's reach (or is a route of it).
 */
private fun loyVisSql(vis: LVis, v: String): LVisSql? = when (vis) {
    LVis.All -> null
    LVis.Nobody -> LVisSql("FALSE", emptyMap())
    is LVis.Brands -> LVisSql(
        "(NOT EXISTS (SELECT 1 FROM app.programme_version_product x WHERE x.programme_version_id = $v.id) OR EXISTS (SELECT 1 FROM app.programme_version_product x WHERE x.programme_version_id = $v.id AND (" +
            "(x.product_level = 'brand' AND x.product_id IN (<vb>)) " +
            "OR (x.product_level = 'variant' AND EXISTS (SELECT 1 FROM app.product_node n WHERE n.id = x.product_id AND n.parent_id IN (<vb>))) " +
            "OR (x.product_level = 'sku' AND EXISTS (SELECT 1 FROM app.sku s JOIN app.product_node n ON n.id = s.variant_id WHERE s.id = x.product_id AND n.parent_id IN (<vb>))) " +
            "OR (x.product_level = 'category' AND EXISTS (SELECT 1 FROM app.product_node br JOIN app.product_node sg ON sg.id = br.parent_id WHERE br.id IN (<vb>) AND sg.parent_id = x.product_id)))))",
        mapOf("vb" to vis.ids),
    )
    is LVis.Geo -> LVisSql(com.aktcl.aron.backend.platform.ProgrammeScopeSql.geo(v), mapOf("vz" to com.aktcl.aron.backend.platform.ProgrammeScopeSql.ids(vis.scope.outletZones), "vr" to com.aktcl.aron.backend.platform.ProgrammeScopeSql.ids(vis.scope.routes), "vrz" to com.aktcl.aron.backend.platform.ProgrammeScopeSql.ids(vis.scope.reachZones)))   // the shared predicate (push B3/B4)
}

private fun org.jdbi.v3.core.statement.Query.bindLVis(s: LVisSql?): org.jdbi.v3.core.statement.Query { s?.lists?.forEach { (k, v) -> bindList(k, v) }; return this }

private fun today(d: AdminLoyaltyDeps): LocalDate = BusinessDate.of(d.clock.now().toEpochMilli()).toJavaLocalDate()

private fun loyConflict(msg: String, pointer: String = "body.request_uuid") = ApiProblem(ProblemCode.ERR_CONFLICT, msg, errors = listOf(FieldError(pointer, "reused")))

private fun noProgramme() = ApiProblem(ProblemCode.ERR_NOT_FOUND, "no loyalty programme with this id in your reach")

private fun Handle.lexists(sql: String, id: Long): Boolean = createQuery(sql).bind("i", id).mapTo(Int::class.java).findOne().isPresent

// ------------------------------------------------------------------------------------------------ reading programmes

private class PRow(
    val id: Long, val kind: String, val code: String, val nameEn: String, val nameBn: String?, val period: String?, val from: LocalDate, val to: LocalDate, val expire: LocalDate?,
    val rules: String, val status: String, val version: Int, val createdAt: OffsetDateTime, val updatedAt: OffsetDateTime, val currentVid: Long?, val no: Int?, val reason: String?,
)

private const val PROGRAMME_SELECT = "SELECT p.id, p.kind, p.code, p.name_en, p.name_bn, p.period_label, p.active_from, p.active_to, p.points_expire_on, CAST(p.rules AS text) AS rules, p.status, " +
    "p.version, p.created_at, p.updated_at, p.current_version_id, v.version_no, v.change_reason FROM app.programme p LEFT JOIN app.programme_version v ON v.id = p.current_version_id"

private fun java.sql.ResultSet.prow() = PRow(
    getLong("id"), getString("kind"), getString("code"), getString("name_en"), getString("name_bn"), getString("period_label"), getObject("active_from", LocalDate::class.java),
    getObject("active_to", LocalDate::class.java), getObject("points_expire_on", LocalDate::class.java), getString("rules"), getString("status"), getInt("version"),
    getObject("created_at", OffsetDateTime::class.java), getObject("updated_at", OffsetDateTime::class.java), getObject("current_version_id") as Long?, getObject("version_no") as Int?, getString("change_reason"),
)

private class VExtras(val tiers: Map<Long, List<LoyaltyTierOut>>, val qual: Map<Long, List<LoyaltyProductOut>>, val scope: Map<Long, List<LoyaltyScopeOut>>)

private fun vextras(h: Handle, vids: List<Long>): VExtras {
    if (vids.isEmpty()) return VExtras(emptyMap(), emptyMap(), emptyMap())
    val v = vids.distinct()
    val tiers = h.createQuery("SELECT programme_version_id, tier_code, sort_order, label_en, label_bn, threshold, threshold_basis FROM app.programme_version_tier WHERE programme_version_id IN (<v>) ORDER BY programme_version_id, sort_order")
        .bindList("v", v).map { rs, _ -> rs.getLong(1) to LoyaltyTierOut(rs.getString(2), rs.getInt(3), rs.getString(4), rs.getString(5), rs.getBigDecimal(6)?.toPlainString(), rs.getString(7)) }.list().groupBy({ it.first }, { it.second })
    val qual = h.createQuery("SELECT programme_version_id, product_level, product_id FROM app.programme_version_product WHERE programme_version_id IN (<v>) ORDER BY programme_version_id, product_level, product_id")
        .bindList("v", v).map { rs, _ -> rs.getLong(1) to LoyaltyProductOut(rs.getString(2), rs.getLong(3)) }.list().groupBy({ it.first }, { it.second })
    val scope = h.createQuery("SELECT programme_version_id, node_type, node_id FROM app.programme_version_scope WHERE programme_version_id IN (<v>) ORDER BY programme_version_id, node_type, node_id")
        .bindList("v", v).map { rs, _ -> rs.getLong(1) to LoyaltyScopeOut(rs.getString(2), rs.getLong(3)) }.list().groupBy({ it.first }, { it.second })
    return VExtras(tiers, qual, scope)
}

private fun rulesObject(text: String): JsonObject = Json.parseToJsonElement(text) as? JsonObject ?: JsonObject(emptyMap())

private fun toSpec(r: PRow, e: VExtras) = ProgSpec(
    r.nameEn, r.nameBn, r.period, r.from, r.to, r.expire, rulesObject(r.rules),
    r.currentVid?.let { e.tiers[it] }.orEmpty().map { TierSpec(it.tier_code, it.sort_order, it.label_en, it.label_bn, it.threshold?.let(::BigDecimal)) },
    r.currentVid?.let { e.qual[it] }.orEmpty().map { it.product_level to it.product_id }, r.currentVid?.let { e.scope[it] }.orEmpty().map { it.node_type to it.node_id },
)

private fun programmeView(r: PRow, e: VExtras): ProgrammeView {
    val spec = toSpec(r, e)
    val json = buildJsonObject {
        put("programme_id", r.id); put("kind", r.kind); put("code", r.code); put("name_en", r.nameEn); put("name_bn", r.nameBn); put("period_label", r.period)
        put("active_from", r.from.toString()); put("active_to", r.to.toString()); put("points_expire_on", r.expire?.toString()); put("rules", rulesObject(r.rules))
        put("status", r.status); put("version", r.version)
        // Optional members of 1.13.0: absent (not null) for a programme made before the portal, which has no version.
        r.currentVid?.let { vid ->
            put("programme_version_id", vid); put("version_no", r.no!!)
            put("tiers", tiersJson(e.tiers[vid].orEmpty())); put("qualifying", qualJson(e.qual[vid].orEmpty())); put("scope", scopeJson(e.scope[vid].orEmpty()))
            put("change_reason", r.reason)
        }
        put("created_at", r.createdAt.toInstant().wire()); put("updated_at", r.updatedAt.toInstant().wire())
    }
    return ProgrammeView(json, r.version, r.status, r.to, r.currentVid, spec.tiers.map { it.code }.toSet(), if (r.currentVid != null) spec else null)
}

private fun tiersJson(l: List<LoyaltyTierOut>) = buildJsonArray { l.forEach { t -> add(buildJsonObject {
    put("tier_code", t.tier_code); put("sort_order", t.sort_order); put("label_en", t.label_en); put("label_bn", t.label_bn); put("threshold", t.threshold); put("threshold_basis", t.threshold_basis)
}) } }
private fun qualJson(l: List<LoyaltyProductOut>) = buildJsonArray { l.forEach { add(buildJsonObject { put("product_level", it.product_level); put("product_id", it.product_id) }) } }
private fun scopeJson(l: List<LoyaltyScopeOut>) = buildJsonArray { l.forEach { add(buildJsonObject { put("node_type", it.node_type); put("node_id", it.node_id) }) } }

private fun loadProgramme(h: Handle, id: Long, vis: LVisSql? = null, lock: Boolean = false): ProgrammeView? {
    val q = h.createQuery("$PROGRAMME_SELECT WHERE p.id = :o" + (vis?.let { " AND " + it.sql } ?: "") + if (lock) " FOR UPDATE OF p" else "").bind("o", id)
    val row = q.bindLVis(vis).map { rs, _ -> rs.prow() }.findOne().orElse(null) ?: return null
    return programmeView(row, vextras(h, listOfNotNull(row.currentVid)))
}

private fun listProgrammes(call: ApplicationCall, d: AdminLoyaltyDeps): JsonObject {
    val p = call.loyaltyPrincipal(Need.READ)
    val q = call.request.queryParameters
    val status = q["status"]?.also { if (it !in LOY_STATUSES) adminBad("query.status", "not_in_enum") }
    val kind = q["kind"]?.also { if (it !in LOY_KINDS) adminBad("query.kind", "not_in_enum") }
    return d.db.jdbi.withHandle<JsonObject, Exception> { h ->
        val vis = loyVisSql(loyVisibility(h, p, d), "v")
        val where = mutableListOf("TRUE")
        if (status != null) where += "p.status = :status"
        if (kind != null) where += "p.kind = :kind"
        if (vis != null) where += vis.sql
        val query = h.createQuery("$PROGRAMME_SELECT WHERE ${where.joinToString(" AND ")} ORDER BY p.id DESC LIMIT :lim").bind("lim", MAX_LIST)
        if (status != null) query.bind("status", status)
        if (kind != null) query.bind("kind", kind)
        val rows = query.bindLVis(vis).map { rs, _ -> rs.prow() }.list()
        val e = vextras(h, rows.mapNotNull { it.currentVid })
        buildJsonObject { put("items", buildJsonArray { rows.forEach { add(programmeView(it, e).json) } }) }
    }
}

private fun getProgramme(call: ApplicationCall, d: AdminLoyaltyDeps): ProgrammeView {
    val p = call.loyaltyPrincipal(Need.READ)
    val id = call.pathId()
    return d.db.jdbi.withHandle<ProgrammeView, Exception> { h -> loadProgramme(h, id, loyVisSql(loyVisibility(h, p, d), "v")) ?: throw noProgramme() }
}

private fun listProgrammeVersions(call: ApplicationCall, d: AdminLoyaltyDeps): ProgrammeVersionPageOut {
    val p = call.loyaltyPrincipal(Need.READ)
    val id = call.pathId(); val limit = call.pageLimit(); val cursor = call.pageCursor()
    return d.db.jdbi.withHandle<ProgrammeVersionPageOut, Exception> { h ->
        val vis = loyVisSql(loyVisibility(h, p, d), "v")
        // The programme must be visible through its current version; then each version is judged on its OWN scope (a version outside the caller's reach is not listed,
        // as for discounts): the visibility SQL runs on the version row.
        h.createQuery("SELECT p.id FROM app.programme p LEFT JOIN app.programme_version v ON v.id = p.current_version_id WHERE p.id = :o" + (vis?.let { " AND " + it.sql } ?: "")).bind("o", id).bindLVis(vis)
            .mapTo(Long::class.java).findOne().orElse(null) ?: throw noProgramme()
        val rows = h.createQuery(
            "SELECT v.id, v.version_no, v.name_en, v.name_bn, v.period_label, v.active_from, v.active_to, v.points_expire_on, CAST(v.rules AS text), v.change_reason, v.created_at, " +
                "(v.id = p.current_version_id) AS is_current FROM app.programme_version v JOIN app.programme p ON p.id = v.programme_id WHERE v.programme_id = :o" +
                (if (cursor != null) " AND v.version_no < :c" else "") + (vis?.let { " AND " + it.sql } ?: "") + " ORDER BY v.version_no DESC LIMIT :lim",
        ).bind("o", id).bind("lim", limit + 1).also { if (cursor != null) it.bind("c", cursor) }.bindLVis(vis)
            .map { rs, _ -> VRow(rs.getLong(1), rs.getInt(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getObject(6, LocalDate::class.java), rs.getObject(7, LocalDate::class.java),
                rs.getObject(8, LocalDate::class.java), rs.getString(9), rs.getString(10), rs.getObject(11, OffsetDateTime::class.java), rs.getBoolean(12)) }.list()
        val page = rows.take(limit)
        val e = vextras(h, page.map { it.vid })
        ProgrammeVersionPageOut(
            page.map {
                ProgrammeVersionOut(it.vid, id, it.no, it.current, it.nameEn, it.nameBn, it.period, it.from.toString(), it.to.toString(), it.expire?.toString(), rulesObject(it.rules),
                    e.tiers[it.vid].orEmpty(), e.qual[it.vid].orEmpty(), e.scope[it.vid].orEmpty(), it.reason, it.createdAt.toInstant().wire())
            },
            if (rows.size > limit) page.last().no.toString() else null,
        )
    }
}

private class VRow(
    val vid: Long, val no: Int, val nameEn: String, val nameBn: String?, val period: String?, val from: LocalDate, val to: LocalDate, val expire: LocalDate?, val rules: String,
    val reason: String?, val createdAt: OffsetDateTime, val current: Boolean,
)

// ------------------------------------------------------------------------------------------------ writing programmes: parsing

private class TierSpec(val code: String, val order: Int, val labelEn: String, val labelBn: String?, val threshold: BigDecimal?) {
    private fun norm() = listOf(code, order, labelEn, labelBn, threshold?.setScale(3)?.toPlainString())
    override fun equals(other: Any?) = other is TierSpec && norm() == other.norm()
    override fun hashCode() = norm().hashCode()
}

/** The definition of one version, normalised (the audit image and the no-change test are made from it). */
private class ProgSpec(
    val nameEn: String, val nameBn: String?, val period: String?, val from: LocalDate, val to: LocalDate, val expire: LocalDate?, val rules: JsonObject,
    val tiers: List<TierSpec>, val qualifying: List<Pair<String, Long>>, val scope: List<Pair<String, Long>>,
) {
    private fun norm() = listOf(nameEn, nameBn, period, from, to, expire, rules.toString(), tiers.sortedBy { it.order }, qualifying.sortedBy { "${it.first}:${it.second}" }, scope.sortedBy { "${it.first}:${it.second}" })
    override fun equals(other: Any?) = other is ProgSpec && norm() == other.norm()
    override fun hashCode() = norm().hashCode()
}

private val RULE_MEMBERS = setOf("name_en", "name_bn", "period_label", "active_from", "active_to", "points_expire_on", "rules", "tiers", "qualifying", "scope")

private fun JsonObject.ldate(k: String): LocalDate? {
    val v = this[k] ?: return null
    if (v is JsonNull) return null
    if (v !is JsonPrimitive || !v.isString) adminBad("body.$k", "not_a_date")
    return runCatching { LocalDate.parse(v.content) }.getOrNull()?.takeIf { it.toString() == v.content } ?: adminBad("body.$k", "not_a_date")
}

private fun JsonObject.lint(k: String, min: Long, max: Long, pointer: String = "body.$k", nullable: Boolean = false): Long? {
    val v = this[k] ?: return null
    if (v is JsonNull) { if (nullable) return null; adminBad(pointer, "null_not_allowed") }
    if (v !is JsonPrimitive || v.isString) adminBad(pointer, "not_an_integer")
    val n = v.content.toLongOrNull() ?: adminBad(pointer, "not_an_integer")
    if (n !in min..max) adminBad(pointer, "out_of_range")
    return n
}

/** Most members of a programme's `rules` object: the registered Lifting Star ladder (6 slabs, 4 status lines) fits in 50; the ladder limits of cfg.programme.star_* (up to 30 slabs and 12 status lines, 3 members each) need more. */
private const val MAX_RULE_KEYS = 160

private fun readRules(o: JsonObject): JsonObject {
    val v = o["rules"] ?: return JsonObject(emptyMap())
    val r = v as? JsonObject ?: adminBad("body.rules", "invalid_type")
    if (r.size > MAX_RULE_KEYS) adminBad("body.rules", "length")
    r.forEach { (k, e) ->
        if (k.length > 80) adminBad("body.rules/$k", "length")
        if (e !is JsonPrimitive) adminBad("body.rules/$k", "not_a_scalar")
        if (e.isString && e.content.length > 2000) adminBad("body.rules/$k", "length")
    }
    return JsonObject(r.toSortedMap())
}

private fun readTiers(o: JsonObject): List<TierSpec> {
    val v = o["tiers"] as? JsonArray ?: adminBad("body.tiers", "not_an_array")
    if (v.size > 10) adminBad("body.tiers", "out_of_range")
    val out = v.mapIndexed { i, e ->
        val t = e as? JsonObject ?: adminBad("body.tiers[$i]", "not_an_object")
        atElement("body.tiers[$i]") {
        t.only(setOf("tier_code", "sort_order", "label_en", "label_bn", "threshold", "threshold_basis"))
        val code = t.str("tier_code", 2, 41, required = true)!!.also { if (!TIER_CODE.matches(it)) adminBad("body.tiers[$i].tier_code", "pattern") }
        val order = (t.lint("sort_order", 1, 10, "body.tiers[$i].sort_order") ?: adminBad("body.tiers[$i].sort_order", "required")).toInt()
        val labelEn = t.str("label_en", 1, 80, required = true)!!
        val labelBn = t.str("label_bn", 0, 80, required = false, nullable = true)
        t["threshold_basis"]?.let { b -> if ((b as? JsonPrimitive)?.takeIf { it.isString }?.content != "std") adminBad("body.tiers[$i].threshold_basis", "not_in_enum") }
        val th = t["threshold"]?.let { x ->
            if (x is JsonNull) null else {
                val s = (x as? JsonPrimitive)?.takeIf { it.isString }?.content ?: adminBad("body.tiers[$i].threshold", "not_a_decimal")
                if (!THRESHOLD_RE.matches(s)) adminBad("body.tiers[$i].threshold", "not_a_decimal")
                BigDecimal(s)
            }
        }
        TierSpec(code, order, labelEn, labelBn, th)
        }
    }
    if (out.map { it.code }.toSet().size != out.size) adminBad("body.tiers", "duplicate_tier_code")
    if (out.map { it.order }.toSet().size != out.size) adminBad("body.tiers", "duplicate_sort_order")
    // Thresholds rise with the tier (brief s7): among the tiers that have one, strictly, in sort order. Never negative (the pattern has no minus sign).
    out.sortedBy { it.order }.mapNotNull { it.threshold }.zipWithNext().forEach { (a, b) -> if (b.compareTo(a) <= 0) adminBad("body.tiers", "thresholds_not_rising") }
    return out.sortedBy { it.order }
}

private fun readPairs(o: JsonObject, k: String, max: Int, idKey: String, kindKey: String, kinds: Set<String>): List<Pair<String, Long>> {
    val v = o[k] as? JsonArray ?: adminBad("body.$k", "not_an_array")
    if (v.size > max) adminBad("body.$k", "out_of_range")
    val out = LinkedHashSet<Pair<String, Long>>()
    v.forEachIndexed { i, e ->
        val x = e as? JsonObject ?: adminBad("body.$k[$i]", "not_an_object")
        val (kind, id) = atElement("body.$k[$i]") { x.only(setOf(kindKey, idKey)); x.enum(kindKey, kinds, required = true)!! to x.id(idKey, required = true)!! }
        if (!out.add(kind to id)) adminBad("body.$k[$i]", "duplicate")
    }
    return out.sortedWith(compareBy({ it.first }, { it.second }))
}

/** Reads the definition members present in [o] over [base] (null base = a create: name, window are required, the rest defaults to empty). */
private fun readSpec(o: JsonObject, base: ProgSpec?): ProgSpec {
    fun has(k: String) = o.containsKey(k)
    val nameEn = if (has("name_en")) o.str("name_en", 1, 120, required = true)!! else base?.nameEn ?: adminBad("body.name_en", "required")
    val nameBn = if (has("name_bn")) o.str("name_bn", 0, 120, required = false, nullable = true) else base?.nameBn
    val period = if (has("period_label")) o.str("period_label", 0, 40, required = false, nullable = true) else base?.period
    val from = if (has("active_from")) o.ldate("active_from") ?: adminBad("body.active_from", "required") else base?.from ?: adminBad("body.active_from", "required")
    val to = if (has("active_to")) o.ldate("active_to") ?: adminBad("body.active_to", "required") else base?.to ?: adminBad("body.active_to", "required")
    val expire = if (has("points_expire_on")) o.ldate("points_expire_on") else base?.expire
    val rules = if (has("rules")) readRules(o) else base?.rules ?: JsonObject(emptyMap())
    val tiers = if (has("tiers")) readTiers(o) else base?.tiers ?: emptyList()
    val qual = if (has("qualifying")) readPairs(o, "qualifying", 100, "product_id", "product_level", LOY_PRODUCT_LEVELS) else base?.qualifying ?: emptyList()
    val scope = if (has("scope")) readPairs(o, "scope", 200, "node_id", "node_type", LOY_SCOPE_TYPES) else base?.scope ?: emptyList()
    if (to.isBefore(from)) adminBad("body.active_to", "before_active_from")
    if (expire != null && expire.isBefore(to)) adminBad("body.points_expire_on", "before_active_to")
    if (scope.any { it.first == "channel" }) adminBad("body.scope", "channel_not_supported")   // no id exists for a channel yet (as for discounts)
    return ProgSpec(nameEn, nameBn, period, from, to, expire, rules, tiers, qual, scope)
}

private fun refsExist(h: Handle, s: ProgSpec) {
    s.qualifying.forEachIndexed { i, (level, id) ->
        val ok = if (level == "sku") h.lexists("SELECT 1 FROM app.sku WHERE id = :i", id)
        else h.createQuery("SELECT 1 FROM app.product_node WHERE id = :i AND level = :l").bind("i", id).bind("l", level).mapTo(Int::class.java).findOne().isPresent
        if (!ok) adminBad("body.qualifying[$i]", "not_found")
    }
    s.scope.forEachIndexed { i, (type, id) ->
        // A closed choice of literal statements: no text is ever put into SQL.
        val exists = when (type) {
            "wing" -> h.lexists("SELECT 1 FROM app.wing WHERE id = :i", id)
            "division" -> h.lexists("SELECT 1 FROM app.division WHERE id = :i", id)
            "territory" -> h.lexists("SELECT 1 FROM app.territory WHERE id = :i", id)
            "zone" -> h.lexists("SELECT 1 FROM app.zone WHERE id = :i", id)
            "route" -> h.lexists("SELECT 1 FROM app.route WHERE id = :i", id)
            "sub_channel" -> h.lexists("SELECT 1 FROM app.sub_channel WHERE id = :i", id)
            else -> adminBad("body.scope[$i]", "channel_not_supported")
        }
        if (!exists) adminBad("body.scope[$i]", "not_found")
    }
}

private fun loyReason(o: JsonObject, key: String = "change_reason"): String {
    val t = o.str(key, 1, 2000, required = true)!!.trim()
    if (t.length < 10 || t.length > 500) adminBad("body.$key", "length")
    return t
}

private fun loyRequestUuid(o: JsonObject, key: String = "request_uuid"): UUID {
    val s = o.str(key, 1, 64, required = true)!!
    if (!LOY_UUID_V4.matches(s)) adminBad("body.$key", "not_a_uuid")
    return UUID.fromString(s)
}

private fun canon(e: JsonElement): String = when (e) {
    is JsonObject -> e.entries.sortedBy { it.key }.joinToString(",", "{", "}") { "${it.key}:${canon(it.value)}" }
    is JsonArray -> e.map { canon(it) }.sorted().joinToString(";", "[", "]")
    is JsonPrimitive -> e.toString()
}

/** Canonical text of the SUPPLIED members of a request (not the merged result): a replay is told from a reused UUID by it. Reason trimmed. */
private fun fingerprint(kind: String, targetId: Long?, o: JsonObject, uuidKey: String = "request_uuid"): String {
    val canonText = buildString {
        append(kind).append('|').append(targetId ?: 0)
        for (k in o.keys.sorted()) {
            if (k == uuidKey) continue
            val v = o.getValue(k)
            append('|').append(k).append('=').append(if (k == "change_reason" || k == "reason") JsonPrimitive((v as? JsonPrimitive)?.content?.trim() ?: v.toString()).toString() else canon(v))
        }
    }
    return MessageDigest.getInstance("SHA-256").digest(canonText.toByteArray()).joinToString("") { "%02x".format(it) }
}

private fun specJson(s: ProgSpec): JsonObject = buildJsonObject {
    put("name_en", s.nameEn); put("name_bn", s.nameBn); put("period_label", s.period); put("active_from", s.from.toString()); put("active_to", s.to.toString())
    put("points_expire_on", s.expire?.toString()); put("rules", s.rules)
    put("tiers", buildJsonArray { s.tiers.forEach { t -> add(buildJsonObject { put("tier_code", t.code); put("sort_order", t.order); put("label_en", t.labelEn); put("label_bn", t.labelBn); put("threshold", t.threshold?.setScale(3)?.toPlainString()) }) } })
    put("qualifying", buildJsonArray { s.qualifying.forEach { add(buildJsonObject { put("product_level", it.first); put("product_id", it.second) }) } })
    put("scope", buildJsonArray { s.scope.forEach { add(buildJsonObject { put("node_type", it.first); put("node_id", it.second) }) } })
}

private fun insertVersion(h: Handle, programmeId: Long, no: Int, s: ProgSpec, reason: String, uuid: UUID, fp: String, actor: AronPrincipal, resultRow: Int): Long {
    val vid = h.createQuery(
        "INSERT INTO app.programme_version (programme_id, version_no, name_en, name_bn, period_label, active_from, active_to, points_expire_on, rules, change_reason, request_uuid, request_fingerprint, " +
            "result_row_version, created_by) VALUES (:p, :n, :ne, :nb, :pl, :af, :at, :ex, CAST(:rules AS jsonb), :why, :u, :fp, :rr, :by) RETURNING id",
    ).bind("p", programmeId).bind("n", no).bind("ne", s.nameEn).bind("nb", s.nameBn as Any?).bind("pl", s.period as Any?).bind("af", s.from).bind("at", s.to).bind("ex", s.expire as Any?)
        .bind("rules", s.rules.toString()).bind("why", reason).bind("u", uuid).bind("fp", fp).bind("rr", resultRow).bind("by", actor.userId).mapTo(Long::class.java).one()
    s.tiers.forEach { t ->
        h.createUpdate("INSERT INTO app.programme_version_tier (programme_version_id, tier_code, sort_order, label_en, label_bn, threshold, threshold_basis) VALUES (:v, :c, :o, :le, :lb, :th, 'std')")
            .bind("v", vid).bind("c", t.code).bind("o", t.order).bind("le", t.labelEn).bind("lb", t.labelBn as Any?).bind("th", t.threshold as Any?).execute()
    }
    s.qualifying.forEach { (level, id) -> h.createUpdate("INSERT INTO app.programme_version_product (programme_version_id, product_level, product_id) VALUES (:v, :l, :i)").bind("v", vid).bind("l", level).bind("i", id).execute() }
    s.scope.forEach { (type, id) -> h.createUpdate("INSERT INTO app.programme_version_scope (programme_version_id, node_type, node_id) VALUES (:v, :t, :i)").bind("v", vid).bind("t", type).bind("i", id).execute() }
    return vid
}

private fun lockRequest(h: Handle, uuid: UUID, ns: String = "programme_req") { h.createQuery("SELECT pg_advisory_xact_lock(hashtext(:k))").bind("k", "$ns:$uuid").mapTo(String::class.java).findOne() }

private class PriorVersion(val versionId: Long, val programmeId: Long, val versionNo: Int, val fingerprint: String, val resultRow: Int?)

private fun priorVersion(h: Handle, uuid: UUID): PriorVersion? = h.createQuery("SELECT id, programme_id, version_no, request_fingerprint, result_row_version FROM app.programme_version WHERE request_uuid = :u").bind("u", uuid)
    .map { rs, _ -> PriorVersion(rs.getLong(1), rs.getLong(2), rs.getInt(3), rs.getString(4), rs.getObject(5) as Int?) }.findOne().orElse(null)

private fun uuidUsedByStatus(h: Handle, uuid: UUID) = h.createQuery("SELECT 1 FROM app.programme_status_change WHERE request_uuid = :u").bind("u", uuid).mapTo(Int::class.java).findOne().isPresent
private fun uuidUsedByVersion(h: Handle, uuid: UUID) = priorVersion(h, uuid) != null

/** A replay answers the FIRST result: the version that call made, with the programme status and ETag it had right after the call (V0158 result_row_version). */
private fun firstProgramme(h: Handle, prior: PriorVersion, statusAfter: String): ProgrammeView {
    val row = h.createQuery("$PROGRAMME_SELECT WHERE p.id = :o").bind("o", prior.programmeId).map { rs, _ -> rs.prow() }.one()
    val v = h.createQuery(
        "SELECT v.name_en, v.name_bn, v.period_label, v.active_from, v.active_to, v.points_expire_on, CAST(v.rules AS text), v.change_reason FROM app.programme_version v WHERE v.id = :v",
    ).bind("v", prior.versionId).map { rs, _ -> arrayOf<Any?>(rs.getString(1), rs.getString(2), rs.getString(3), rs.getObject(4, LocalDate::class.java), rs.getObject(5, LocalDate::class.java), rs.getObject(6, LocalDate::class.java), rs.getString(7), rs.getString(8)) }.one()
    val first = PRow(
        row.id, row.kind, row.code, v[0] as String, v[1] as String?, v[2] as String?, v[3] as LocalDate, v[4] as LocalDate, v[5] as LocalDate?, v[6] as String, statusAfter,
        prior.resultRow ?: row.version, row.createdAt, row.updatedAt, prior.versionId, prior.versionNo, v[7] as String?,
    )
    return programmeView(first, vextras(h, listOf(prior.versionId)))
}

// ------------------------------------------------------------------------------------------------ writing programmes: handlers

private suspend fun createProgramme(call: ApplicationCall, d: AdminLoyaltyDeps): Pair<ProgrammeView, HttpStatusCode> {
    val p = call.loyaltyPrincipal(Need.WRITE)
    val o = call.bodyObject()
    if (o.containsKey("status")) adminBad("body.status", "use_status_endpoint")
    o.only(RULE_MEMBERS + setOf("request_uuid", "kind", "code", "change_reason"))
    val uuid = loyRequestUuid(o)
    val kind = o.enum("kind", LOY_KINDS, required = true)!!
    val code = o.str("code", 1, 40, required = true)!!.also { if (!CODE_RE.matches(it)) adminBad("body.code", "pattern") }
    val reason = loyReason(o)
    listOf("name_en", "active_from", "active_to").forEach { if (!o.containsKey(it)) adminBad("body.$it", "required") }
    val spec = readSpec(o, null)
    val fp = fingerprint("create", null, o)
    return mapDb {
        d.db.jdbi.inTransaction<Pair<ProgrammeView, HttpStatusCode>, Exception> { h ->
            lockRequest(h, uuid)
            priorVersion(h, uuid)?.let { prior ->
                if (prior.fingerprint != fp || prior.versionNo != 1) throw loyConflict("request_uuid already used for a different call")
                return@inTransaction firstProgramme(h, prior, "draft") to HttpStatusCode.Created
            }
            if (uuidUsedByStatus(h, uuid)) throw loyConflict("request_uuid already used for a status change")
            if (h.createQuery("SELECT 1 FROM app.programme WHERE code = :c").bind("c", code).mapTo(Int::class.java).findOne().isPresent)
                throw ApiProblem(ProblemCode.ERR_MASTER_DUPLICATE_CODE, "a loyalty programme with this code already exists", errors = listOf(FieldError("body.code", "duplicate")))
            refsExist(h, spec)
            val id = h.createQuery(
                "INSERT INTO app.programme (kind, code, name_en, name_bn, period_label, active_from, active_to, points_expire_on, rules, status, created_by, updated_by) " +
                    "VALUES (:k, :c, :ne, :nb, :pl, :af, :at, :ex, CAST(:rules AS jsonb), 'draft', :by, :by) RETURNING id",
            ).bind("k", kind).bind("c", code).bind("ne", spec.nameEn).bind("nb", spec.nameBn as Any?).bind("pl", spec.period as Any?).bind("af", spec.from).bind("at", spec.to).bind("ex", spec.expire as Any?)
                .bind("rules", spec.rules.toString()).bind("by", p.userId).mapTo(Long::class.java).one()
            val vid = insertVersion(h, id, 1, spec, reason, uuid, fp, p, resultRow = 2)   // insert (1) + the link to the first version (2)
            h.createUpdate("UPDATE app.programme SET current_version_id = :v WHERE id = :o").bind("v", vid).bind("o", id).execute()
            val after = JsonObject(specJson(spec) + mapOf("kind" to JsonPrimitive(kind), "code" to JsonPrimitive(code), "status" to JsonPrimitive("draft"), "version_no" to JsonPrimitive(1), "request_uuid" to JsonPrimitive(uuid.toString())))
            AuditWriter.write(h, p, "programme", id.toString(), "create", null, after, reason, call.requestId)
            loadProgramme(h, id)!! to HttpStatusCode.Created
        }
    }
}

private suspend fun updateProgramme(call: ApplicationCall, d: AdminLoyaltyDeps): ProgrammeView {
    val p = call.loyaltyPrincipal(Need.WRITE)
    val id = call.pathId()
    val ifMatch = call.ifMatch()
    val o = call.bodyObject()
    if (o.containsKey("status")) adminBad("body.status", "use_status_endpoint")
    o.only(RULE_MEMBERS + setOf("request_uuid", "change_reason"))      // kind and code are immutable: they are not members of ProgrammePatch (unknown_field, 400)
    val uuid = loyRequestUuid(o)
    val reason = loyReason(o)
    if (o.keys.none { it in RULE_MEMBERS }) adminBad("body", "no_change")
    val fp = fingerprint("patch", id, o)
    return mapDb {
        d.db.jdbi.inTransaction<ProgrammeView, Exception> { h ->
            lockRequest(h, uuid)
            priorVersion(h, uuid)?.let { prior ->
                if (prior.fingerprint != fp || prior.programmeId != id) throw loyConflict("request_uuid already used for a different call")
                return@inTransaction firstProgramme(h, prior, "draft")
            }
            if (uuidUsedByStatus(h, uuid)) throw loyConflict("request_uuid already used for a status change")
            val cur = loadProgramme(h, id, lock = true) ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "no loyalty programme with this id")
            if (cur.status != "draft") throw ApiProblem(ProblemCode.ERR_REQUEST_STATE, "only a draft can change; an ${cur.status} programme is final (create a new one)")
            if (cur.version != ifMatch) preconditionFailed(cur.version)
            val before = cur.spec ?: throw ApiProblem(ProblemCode.ERR_REQUEST_STATE, "this programme has no version")
            val spec = readSpec(o, before)
            if (spec == before) adminBad("body", "no_change")
            refsExist(h, spec)
            val no = h.createQuery("SELECT max(version_no) + 1 FROM app.programme_version WHERE programme_id = :o").bind("o", id).mapTo(Int::class.java).one()
            val vid = insertVersion(h, id, no, spec, reason, uuid, fp, p, resultRow = cur.version + 1)   // the one update that follows adds 1
            // Writer rule: the version is copied into app.programme in the same transaction, while the programme is a draft.
            h.createUpdate(
                "UPDATE app.programme SET name_en = :ne, name_bn = :nb, period_label = :pl, active_from = :af, active_to = :at, points_expire_on = :ex, rules = CAST(:rules AS jsonb), " +
                    "current_version_id = :v, updated_by = :by WHERE id = :o",
            ).bind("ne", spec.nameEn).bind("nb", spec.nameBn as Any?).bind("pl", spec.period as Any?).bind("af", spec.from).bind("at", spec.to).bind("ex", spec.expire as Any?)
                .bind("rules", spec.rules.toString()).bind("v", vid).bind("by", p.userId).bind("o", id).execute()
            AuditWriter.write(
                h, p, "programme", id.toString(), "new_version",
                JsonObject(specJson(before) + mapOf("version_no" to JsonPrimitive(cur.json.getValue("version_no").toString().toInt()))),
                JsonObject(specJson(spec) + mapOf("version_no" to JsonPrimitive(no), "request_uuid" to JsonPrimitive(uuid.toString()))), reason, call.requestId,
            )
            loadProgramme(h, id)!!
        }
    }
}

/** What a programme status call answers: the programme (committed) or the approval request that now holds the activation (HTTP 202). */
private class StatusOutcome(val view: ProgrammeView?, val pending: SubmitOutcome.Submitted?)

/** The 202 body of every write that waits for approval (`ApprovalPendingResult`). */
private fun pendingJson(s: SubmitOutcome.Submitted): JsonObject = buildJsonObject {
    put("status", "pending_approval"); put("approval_request_id", s.request.id); put("approval_request_uuid", s.request.requestUuid.toString()); put("replayed", s.replayed)
}

/** True when the subject's policy is maker-checker today (read in its own short transaction, for the early role judgement only; the write re-reads it inside its transaction). */
private fun AdminLoyaltyDeps.needsApproval(type: String): Boolean = approvals?.let { e -> db.jdbi.withHandle<Boolean, Exception> { h -> e.requiresApproval(h, type) } } ?: false

/** Subject type of a programme activation in the approval engine. */
const val PROGRAMME_ACTIVATION_SUBJECT = "programme_activation"

/** The rules of a status move (draft to active, active to inactive; an ended programme never activates), shared by the direct path and the approved one. */
private fun checkStatusMove(cur: ProgrammeView, to: String, today: LocalDate) {
    val allowed = (cur.status == "draft" && to == "active") || (cur.status == "active" && to == "inactive")
    if (!allowed) throw ApiProblem(ProblemCode.ERR_REQUEST_STATE, "a ${cur.status} programme cannot move to $to (allowed: draft to active, active to inactive)")
    if (to == "active") {
        if (cur.currentVid == null) throw ApiProblem(ProblemCode.ERR_REQUEST_STATE, "this programme has no version to activate")
        if (cur.activeTo.isBefore(today))
            throw ApiProblem(ProblemCode.ERR_VALIDATION, "the programme ended on ${cur.activeTo}; make a new version with a later active_to first", errors = listOf(FieldError("body.active_to", "past")))
    }
}

/** The status move itself: the journal row (by the maker), the status, the audit row (by [actor], who made it real). One function for the direct call and the approved request. */
private fun commitStatus(h: Handle, actor: AronPrincipal, makerId: Long, id: Long, cur: ProgrammeView, to: String, uuid: UUID, fp: String, reason: String, requestId: String?, approvalRequestId: Long?): ProgrammeView {
    h.createUpdate("INSERT INTO app.programme_status_change (programme_id, from_status, to_status, request_uuid, request_fingerprint, reason, result_row_version, actor) VALUES (:o, :f, :t, :u, :fp, :r, :rr, :a)")
        .bind("o", id).bind("f", cur.status).bind("t", to).bind("u", uuid).bind("fp", fp).bind("r", reason).bind("rr", cur.version + 1).bind("a", makerId).execute()
    h.createUpdate("UPDATE app.programme SET status = :t, updated_by = :by WHERE id = :o").bind("t", to).bind("by", actor.userId).bind("o", id).execute()
    AuditWriter.write(
        h, actor, "programme", id.toString(), if (to == "active") "activate" else "end",
        auditObj("status" to cur.status), auditObj("status" to to, "request_uuid" to uuid.toString(), "approval_request_id" to approvalRequestId), reason, requestId,
    )
    return loadProgramme(h, id)!!
}

private suspend fun setProgrammeStatus(call: ApplicationCall, d: AdminLoyaltyDeps): StatusOutcome {
    val p = call.loyaltyPrincipal(Need.WRITE)
    val id = call.pathId()
    val o = call.bodyObject()
    o.only(setOf("request_uuid", "to_status", "reason"))
    val uuid = loyRequestUuid(o)
    val to = o.enum("to_status", setOf("active", "inactive"), required = true)!!
    val reason = loyReason(o, "reason")
    // A replay of a stored request_uuid is answered BEFORE If-Match is parsed or judged (a retry that carries a stale or even malformed ETag still gets the first result).
    val ifMatchRaw: String? = call.request.headers["If-Match"]
    // Activation is the owner's decision (brief s10 Q3, as for prices and discounts): SUPERADMIN only while the policy of `programme_activation` is direct (the default).
    // Under a maker-checker policy an ADMIN with the loyalty write grant may ask, and the people the policy names decide (D-PROGRAMME-RULES-02). Ending is a write like any other.
    if (to == "active" && p.role != Role.SUPERADMIN && !d.needsApproval(PROGRAMME_ACTIVATION_SUBJECT)) throw loyForbidden("only a SUPERADMIN activates a loyalty programme")
    val fp = fingerprint("status", id, o)
    return mapDb {
        d.db.jdbi.inTransaction<StatusOutcome, Exception> { h ->
            lockRequest(h, uuid)
            h.createQuery("SELECT programme_id, request_fingerprint, to_status, result_row_version FROM app.programme_status_change WHERE request_uuid = :u").bind("u", uuid)
                .map { rs, _ -> arrayOf<Any?>(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getObject(4) as Int?) }.findOne().orElse(null)?.let { r ->
                    if (r[0] != id || r[1] != fp) throw loyConflict("request_uuid already used for a different call")
                    return@inTransaction StatusOutcome(loadProgramme(h, id)!!.let { cur -> (r[3] as Int?)?.let { rv -> replayStatus(h, id, r[2] as String, rv) } ?: cur }, null)
                }
            if (uuidUsedByVersion(h, uuid)) throw loyConflict("request_uuid already used for a create or an update")
            // An If-Match is optional here (the move is judged by the status itself); when given it must be well formed and the programme's current row version.
            val ifMatchGiven: Int? = ifMatchRaw?.let { call.ifMatch() }
            val cur = loadProgramme(h, id, lock = true) ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "no loyalty programme with this id")
            ifMatchGiven?.let { if (it != cur.version) preconditionFailed(cur.version) }
            checkStatusMove(cur, to, today(d))
            val engine = d.approvals
            if (to == "active" && engine != null && engine.requiresApproval(h, PROGRAMME_ACTIVATION_SUBJECT)) {
                // D-PROGRAMME-RULES-02: the activation waits as a request; its apply (ProgrammeActivationSubject) makes the very same move. The programme stays a draft meanwhile.
                val payload = buildJsonObject { put("programme_id", id); put("to_status", to); put("fingerprint", fp); put("reason", reason) }
                val sub = engine.submit(h, p, SubmitInput(uuid, PROGRAMME_ACTIVATION_SUBJECT, id.toString(), cur.version, payload, reason, null), call.requestId) as? SubmitOutcome.Submitted
                if (sub != null) return@inTransaction StatusOutcome(null, sub)
            }
            if (to == "active" && p.role != Role.SUPERADMIN) throw loyForbidden("only a SUPERADMIN activates a loyalty programme")
            StatusOutcome(commitStatus(h, p, p.userId, id, cur, to, uuid, fp, reason, call.requestId, null), null)
        }
    }
}

/**
 * The zones a programme or gift decision concerns, for the approval engine's reach check. Programmes are national objects written only by national roles, so a decision on one
 * may only be taken by a national reach: this returns EVERY zone, which a non-national approver can never cover (and `-1` when no zone exists, so the set is never empty, as an
 * empty set means "no geography" and is open to the listed roles when scope_rule is off). A WM, DMO or TSO named in the policy therefore neither sees nor decides these requests.
 */
private fun allZonesForReach(h: Handle): Set<Long> = h.createQuery("SELECT id FROM app.zone").mapTo(Long::class.java).list().toSet().ifEmpty { setOf(-1L) }

/**
 * Programme activation in the approval engine (D-PROGRAMME-RULES-02). Under a non-direct policy `POST /admin/programmes/{id}/status` to `active` records a request
 * (the programme stays a draft); the final approval runs [apply], the same move the direct path makes, in the same transaction as the last decision. The request
 * is valid only while the programme is still the draft it was submitted for (same row version, not ended); a draft edited meanwhile is a 409 to approve and the maker asks again.
 */
class ProgrammeActivationSubject(private val clock: AronClock = AronClock.SYSTEM) : ApprovalSubject {
    override val type: String = PROGRAMME_ACTIVATION_SUBJECT

    override fun scopeZones(h: Handle, subjectId: String, payload: JsonElement?): Set<Long> = allZonesForReach(h)

    private fun today(): LocalDate = BusinessDate.of(clock.now().toEpochMilli()).toJavaLocalDate()
    private fun idOf(subjectId: String): Long = subjectId.toLongOrNull()?.takeIf { it >= 1 } ?: adminBad("body.subject_id", "invalid_value")

    override fun summarize(h: Handle, subjectId: String, payload: JsonElement?): JsonObject {
        val row = h.createQuery("SELECT kind, code, name_en, active_from, active_to, (SELECT count(*) FROM app.gift g WHERE g.programme_id = p.id) FROM app.programme p WHERE p.id = :i")
            .bind("i", idOf(subjectId)).map { rs, _ -> arrayOf<Any?>(rs.getString(1), rs.getString(2), rs.getString(3), rs.getObject(4).toString(), rs.getObject(5).toString(), rs.getLong(6)) }.findOne().orElse(null)
            ?: return JsonObject(emptyMap())
        return buildJsonObject { put("kind", row[0] as String); put("code", row[1] as String); put("name_en", row[2] as String); put("active_from", row[3] as String); put("active_to", row[4] as String); put("gifts", row[5] as Long) }
    }

    override fun validateAtDecide(h: Handle, request: ApprovalRequestView) {
        val id = idOf(request.subjectId)
        val cur = loadProgramme(h, id, lock = true) ?: throw ApiProblem(ProblemCode.ERR_CONFLICT, "the programme no longer exists")
        if (cur.status != "draft") throw ApiProblem(ProblemCode.ERR_CONFLICT, "the programme is no longer a draft (it is ${cur.status})")
        if (request.subjectVersion != null && cur.version != request.subjectVersion) throw ApiProblem(ProblemCode.ERR_CONFLICT, "the programme changed after the request was made; ask again for the version you want approved")
        checkStatusMove(cur, "active", today())
    }

    override fun apply(h: Handle, request: ApprovalRequestView, actor: AronPrincipal) {
        val id = idOf(request.subjectId)
        validateAtDecide(h, request)
        val cur = loadProgramme(h, id, lock = true)!!
        val o = request.payload as JsonObject
        commitStatus(h, actor, request.makerUserId, id, cur, "active", request.requestUuid, (o["fingerprint"] as JsonPrimitive).content, (o["reason"] as JsonPrimitive).content, null, request.id)
    }
}

/** The programme as it was right after a stored status move: the status that move set and the row version it produced (the version/definition is unchanged by a move). */
private fun replayStatus(h: Handle, id: Long, statusAfter: String, rowVersion: Int): ProgrammeView {
    val row = h.createQuery("$PROGRAMME_SELECT WHERE p.id = :o").bind("o", id).map { rs, _ -> rs.prow() }.one()
    val first = PRow(row.id, row.kind, row.code, row.nameEn, row.nameBn, row.period, row.from, row.to, row.expire, row.rules, statusAfter, rowVersion, row.createdAt, row.updatedAt, row.currentVid, row.no, row.reason)
    return programmeView(first, vextras(h, listOfNotNull(row.currentVid)))
}

// ------------------------------------------------------------------------------------------------ enrolments

private fun listEnrolments(call: ApplicationCall, d: AdminLoyaltyDeps): EnrolmentPageOut {
    val p = call.loyaltyPrincipal(Need.READ_ENROLMENTS)
    val id = call.pathId(); val limit = call.pageLimit(); val cursor = call.pageCursor(); val zone = call.queryId("zone_id")
    return d.db.jdbi.withHandle<EnrolmentPageOut, Exception> { h ->
        val vis = loyVisibility(h, p, d)
        val pv = loyVisSql(vis, "v")
        h.createQuery("SELECT p.id FROM app.programme p LEFT JOIN app.programme_version v ON v.id = p.current_version_id WHERE p.id = :o" + (pv?.let { " AND " + it.sql } ?: "")).bind("o", id).bindLVis(pv)
            .mapTo(Long::class.java).findOne().orElse(null) ?: throw noProgramme()
        val where = mutableListOf("e.programme_id = :p")
        if (cursor != null) where += "e.id < :cursor"
        if (zone != null) where += "o.zone_id = :zone"
        val geo = vis as? LVis.Geo
        if (geo != null) {
            if (zone != null && zone !in geo.scope.reachZones &&
                h.createQuery("SELECT 1 FROM app.route WHERE zone_id = :z AND id IN (<vr>)").bind("z", zone).bindList("vr", geo.scope.routes.ifEmpty { listOf(-1L) }).mapTo(Int::class.java).findOne().isEmpty
            ) throw loyForbidden("zone $zone is outside your reach")
            where += "(o.zone_id IN (<vz>) OR o.route_id IN (<vr>))"
        } else if (vis == LVis.Nobody) where += "FALSE"
        val q = h.createQuery(
            "SELECT e.id, e.programme_id, e.outlet_id, e.league_label, e.tier_code, e.base_target, e.valid_from, e.valid_to, o.code, o.name FROM app.programme_enrolment e JOIN app.outlet o ON o.id = e.outlet_id " +
                "WHERE ${where.joinToString(" AND ")} ORDER BY e.id DESC LIMIT :lim",
        ).bind("p", id).bind("lim", limit + 1)
        if (cursor != null) q.bind("cursor", cursor)
        if (zone != null) q.bind("zone", zone)
        if (geo != null) { q.bindList("vz", geo.scope.reachZones.ifEmpty { listOf(-1L) }); q.bindList("vr", geo.scope.routes.ifEmpty { listOf(-1L) }) }   // held zones and routes, as before B4
        val rows = q.map { rs, _ ->
            rs.getLong(1) to EnrolmentOut(rs.getLong(2), rs.getLong(3), rs.getString(4), rs.getString(5), rs.getBigDecimal(6)?.toPlainString(), rs.getObject(7, LocalDate::class.java).toString(), rs.getObject(8, LocalDate::class.java)?.toString(), rs.getString(9), rs.getString(10))
        }.list()
        val page = rows.take(limit)
        EnrolmentPageOut(page.map { it.second }, if (rows.size > limit) page.last().first.toString() else null)
    }
}

private class EnrolRow(val outlet: Long, val league: String?, val tier: String?, val target: BigDecimal?, val from: LocalDate, val to: LocalDate?)

private fun readEnrolRows(o: JsonObject, programmeId: Long): List<EnrolRow> {
    val a = o["rows"] as? JsonArray ?: adminBad("body.rows", "required")
    if (a.isEmpty() || a.size > MAX_BATCH_ROWS) adminBad("body.rows", "out_of_range")
    val seen = HashSet<Pair<Long, LocalDate>>()
    return a.mapIndexed { i, e ->
        val r = e as? JsonObject ?: adminBad("body.rows[$i]", "not_an_object")
        atElement("body.rows[$i]") {
        r.only(setOf("programme_id", "outlet_id", "league_label", "tier_code", "base_target", "valid_from", "valid_to"))
        val pid = r.id("programme_id", required = true)!!
        if (pid != programmeId) adminBad("body.rows[$i].programme_id", "path_mismatch")
        val outlet = r.id("outlet_id", required = true)!!
        val league = r.str("league_label", 0, 40, required = false, nullable = true)?.ifEmpty { null }
        val tier = r.str("tier_code", 0, 41, required = false, nullable = true)?.ifEmpty { null }?.also { if (!TIER_CODE.matches(it)) adminBad("body.rows[$i].tier_code", "pattern") }
        val target = r["base_target"]?.let { x ->
            if (x is JsonNull) null else {
                val s = (x as? JsonPrimitive)?.takeIf { it.isString }?.content ?: adminBad("body.rows[$i].base_target", "not_a_decimal")
                if (!DECIMAL3_RE.matches(s)) adminBad("body.rows[$i].base_target", "not_a_decimal")
                BigDecimal(s).also { if (it.signum() < 0) adminBad("body.rows[$i].base_target", "negative") }   // the -37,500% bug: targets are never negative
            }
        }
        val from = r.ldate("valid_from") ?: adminBad("body.rows[$i].valid_from", "required")
        val to = r.ldate("valid_to")
        if (to != null && !to.isAfter(from)) adminBad("body.rows[$i].valid_to", "before_valid_from")      // exclusive end, as the table CHECK
        if (!seen.add(outlet to from)) adminBad("body.rows[$i]", "duplicate")
        EnrolRow(outlet, league, tier, target, from, to)
        }
    }
}

private suspend fun putEnrolments(call: ApplicationCall, d: AdminLoyaltyDeps): BatchResultOut {
    val p = call.loyaltyPrincipal(Need.WRITE)
    val id = call.pathId()
    val o = call.bodyObject()
    o.only(setOf("batch_uuid", "rows", "change_reason"))
    val batch = loyRequestUuid(o, "batch_uuid")
    val reason = loyReason(o)
    val rows = readEnrolRows(o, id)
    val fp = fingerprint("enrol", id, o, "batch_uuid")
    return mapDb {
        d.db.jdbi.inTransaction<BatchResultOut, Exception> { h ->
            lockRequest(h, batch, "enrol_batch")
            h.createQuery("SELECT programme_id, request_fingerprint, inserted, updated, unchanged FROM app.programme_enrolment_batch WHERE batch_uuid = :b").bind("b", batch)
                .map { rs, _ -> arrayOf<Any>(rs.getLong(1), rs.getString(2), rs.getInt(3), rs.getInt(4), rs.getInt(5)) }.findOne().orElse(null)?.let { r ->
                    if (r[0] != id || r[1] != fp) throw loyConflict("batch_uuid already used for a different batch", "body.batch_uuid")
                    return@inTransaction BatchResultOut(batch.toString(), r[2] as Int, r[3] as Int, r[4] as Int)
                }
            val prog = loadProgramme(h, id, lock = true) ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "no loyalty programme with this id")
            if (prog.status == "inactive") throw ApiProblem(ProblemCode.ERR_REQUEST_STATE, "an ended programme takes no new enrolments")
            rows.forEachIndexed { i, r ->
                if (r.tier != null && prog.tierCodes.isNotEmpty() && r.tier !in prog.tierCodes) adminBad("body.rows[$i].tier_code", "unknown_tier")
            }
            val known = h.createQuery("SELECT id FROM app.outlet WHERE id IN (<ids>)").bindList("ids", rows.map { it.outlet }.distinct()).mapTo(Long::class.java).list().toSet()
            rows.forEachIndexed { i, r -> if (r.outlet !in known) adminBad("body.rows[$i].outlet_id", "not_found") }
            var inserted = 0; var updated = 0; var unchanged = 0
            for (r in rows) {
                val cur = h.createQuery("SELECT id, league_label, tier_code, base_target, valid_to FROM app.programme_enrolment WHERE programme_id = :p AND outlet_id = :o AND valid_from = :f").bind("p", id).bind("o", r.outlet).bind("f", r.from)
                    .map { rs, _ -> arrayOf<Any?>(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getBigDecimal(4), rs.getObject(5, LocalDate::class.java)) }.findOne().orElse(null)
                if (cur == null) {
                    h.createUpdate("INSERT INTO app.programme_enrolment (programme_id, outlet_id, league_label, tier_code, base_target, valid_from, valid_to, created_by) VALUES (:p, :o, :l, :t, :b, :f, :to, :by)")
                        .bind("p", id).bind("o", r.outlet).bind("l", r.league as Any?).bind("t", r.tier as Any?).bind("b", r.target as Any?).bind("f", r.from).bind("to", r.to as Any?).bind("by", p.userId).execute()
                    inserted++
                } else {
                    val curTarget = cur[3] as BigDecimal?
                    val sameTarget = (curTarget == null && r.target == null) || (curTarget != null && r.target != null && curTarget.compareTo(r.target) == 0)
                    val same = cur[1] == r.league && cur[2] == r.tier && sameTarget && cur[4] == r.to
                    if (same) unchanged++ else {
                        h.createUpdate("UPDATE app.programme_enrolment SET league_label = :l, tier_code = :t, base_target = :b, valid_to = :to WHERE id = :i")
                            .bind("l", r.league as Any?).bind("t", r.tier as Any?).bind("b", r.target as Any?).bind("to", r.to as Any?).bind("i", cur[0] as Long).execute()
                        updated++
                    }
                }
            }
            h.createUpdate("INSERT INTO app.programme_enrolment_batch (batch_uuid, programme_id, request_fingerprint, row_count, inserted, updated, unchanged, reason, actor) VALUES (:b, :p, :fp, :n, :i, :u, :c, :r, :a)")
                .bind("b", batch).bind("p", id).bind("fp", fp).bind("n", rows.size).bind("i", inserted).bind("u", updated).bind("c", unchanged).bind("r", reason).bind("a", p.userId).execute()
            AuditWriter.write(h, p, "programme", id.toString(), "enrol", null, auditObj("batch_uuid" to batch.toString(), "rows" to rows.size, "inserted" to inserted, "updated" to updated, "unchanged" to unchanged), reason, call.requestId)
            BatchResultOut(batch.toString(), inserted, updated, unchanged)
        }
    }
}

// ------------------------------------------------------------------------------------------------ gifts

private const val GIFT_SELECT = "SELECT g.id, g.programme_id, g.code, g.name_en, g.name_bn, g.points_cost, g.tier_codes, g.status, g.version, a.blob_path " +
    "FROM app.gift g JOIN app.programme p ON p.id = g.programme_id LEFT JOIN app.programme_version v ON v.id = p.current_version_id LEFT JOIN app.admin_asset a ON a.asset_id = g.image_asset_id"

private fun giftOf(rs: java.sql.ResultSet, d: AdminLoyaltyDeps) = giftOf(rs, d.blob)

private fun giftOf(rs: java.sql.ResultSet, blob: BlobSasIssuer) = GiftOut(
    rs.getLong("id"), rs.getLong("programme_id"), rs.getString("code"), rs.getString("name_en"), rs.getString("name_bn"), rs.getObject("points_cost") as Int?,
    (rs.getArray("tier_codes").array as Array<*>).map { it.toString() }, rs.getString("blob_path")?.let { runCatching { blob.readUrl(it) }.getOrNull() },   // the portal resolves the picture from image_asset_id only (the V0007 image_url column is never read)
    rs.getString("status"), rs.getInt("version"),
)

private fun loadGift(h: Handle, d: AdminLoyaltyDeps, id: Long, vis: LVisSql? = null, lock: Boolean = false): GiftOut? = loadGift(h, d.blob, id, vis, lock)

private fun loadGift(h: Handle, blob: BlobSasIssuer, id: Long, vis: LVisSql? = null, lock: Boolean = false): GiftOut? =
    h.createQuery("$GIFT_SELECT WHERE g.id = :g" + (vis?.let { " AND " + it.sql } ?: "") + if (lock) " FOR UPDATE OF g" else "").bind("g", id).bindLVis(vis).map { rs, _ -> giftOf(rs, blob) }.findOne().orElse(null)

private fun listGifts(call: ApplicationCall, d: AdminLoyaltyDeps): GiftListOut {
    val p = call.loyaltyPrincipal(Need.READ)
    val programme = call.queryId("programme_id"); val status = call.queryStatus()
    return d.db.jdbi.withHandle<GiftListOut, Exception> { h ->
        val vis = loyVisSql(loyVisibility(h, p, d), "v")
        val where = mutableListOf("TRUE")
        if (programme != null) where += "g.programme_id = :prog"
        if (status != null) where += "g.status = :status"
        if (vis != null) where += vis.sql
        val q = h.createQuery("$GIFT_SELECT WHERE ${where.joinToString(" AND ")} ORDER BY g.id DESC LIMIT :lim").bind("lim", MAX_LIST)
        if (programme != null) q.bind("prog", programme)
        if (status != null) q.bind("status", status)
        GiftListOut(q.bindLVis(vis).map { rs, _ -> giftOf(rs, d) }.list())
    }
}

private fun getGift(call: ApplicationCall, d: AdminLoyaltyDeps): GiftOut {
    val p = call.loyaltyPrincipal(Need.READ)
    val id = call.pathId()
    return d.db.jdbi.withHandle<GiftOut, Exception> { h -> loadGift(h, d, id, loyVisSql(loyVisibility(h, p, d), "v")) ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "no gift with this id in your reach") }
}

private fun currentTierCodes(h: Handle, programmeId: Long): Set<String> =
    h.createQuery("SELECT t.tier_code FROM app.programme_version_tier t JOIN app.programme p ON p.current_version_id = t.programme_version_id WHERE p.id = :p").bind("p", programmeId).mapTo(String::class.java).list().toSet()

private fun readTierCodes(o: JsonObject): List<String> {
    val a = o["tier_codes"] as? JsonArray ?: adminBad("body.tier_codes", "not_an_array")
    if (a.size > 10) adminBad("body.tier_codes", "out_of_range")
    val out = a.mapIndexed { i, e -> (e as? JsonPrimitive)?.takeIf { it.isString }?.content?.also { if (!TIER_CODE.matches(it)) adminBad("body.tier_codes[$i]", "pattern") } ?: adminBad("body.tier_codes[$i]", "invalid_type") }
    if (out.toSet().size != out.size) adminBad("body.tier_codes", "duplicate")
    return out
}

private fun readImageAsset(o: JsonObject): String? = o.str("image_asset_id", 36, 36, required = false, nullable = true)?.also { if (!LOY_UUID_V4.matches(it)) adminBad("body.image_asset_id", "not_a_uuid") }

private fun checkGiftImage(h: Handle, asset: String) {
    val purpose = h.createQuery("SELECT purpose FROM app.admin_asset WHERE asset_id = CAST(:a AS uuid)").bind("a", asset).mapTo(String::class.java).findOne().orElse(null) ?: adminBad("body.image_asset_id", "unknown_asset")
    if (purpose != "gift_image") adminBad("body.image_asset_id", "wrong_purpose")
}

/**
 * The first result of a gift call, as stored in the append-only journal: the gift with `image_url` NULL plus the `image_asset_id` it was made with. A signed
 * read URL never goes into a journal row (it expires, and an append-only row could never lose it); the URL is resolved again whenever the gift is answered.
 */
private fun giftSnapshotJson(g: GiftOut, asset: String?): String =
    JsonObject(Json.encodeToJsonElement(GiftOut.serializer(), g.copy(image_url = null)).let { it as JsonObject } + mapOf("image_asset_id" to (asset?.let { JsonPrimitive(it) } ?: JsonNull))).toString()

private class PriorGift(val giftId: Long, val fingerprint: String, val kind: String, val gift: GiftOut, val asset: String?)

/** A stored first result answered again: the picture URL is resolved now from the asset. */
private fun resolvedGift(h: Handle, d: AdminLoyaltyDeps, prior: PriorGift): GiftOut {
    val url = prior.asset?.let { a ->
        h.createQuery("SELECT blob_path FROM app.admin_asset WHERE asset_id = CAST(:a AS uuid)").bind("a", a).mapTo(String::class.java).findOne().orElse(null)?.let { runCatching { d.blob.readUrl(it) }.getOrNull() }
    }
    return prior.gift.copy(image_url = url)
}

private fun giftAudit(g: GiftOut, asset: String?) = buildJsonObject {
    put("programme_id", g.programme_id); put("code", g.code); put("name_en", g.name_en); put("name_bn", g.name_bn); put("points_cost", g.points_cost)
    put("tier_codes", buildJsonArray { g.tier_codes.forEach { add(JsonPrimitive(it)) } }); put("status", g.status); put("image_asset_id", asset)
}

private fun giftAssetOf(h: Handle, id: Long): String? = h.createQuery("SELECT image_asset_id::text FROM app.gift WHERE id = :g").bind("g", id).mapTo(String::class.java).findOne().orElse(null)

private val SnapshotJson = Json { ignoreUnknownKeys = true }

private fun priorGift(h: Handle, uuid: UUID): PriorGift? =
    h.createQuery("SELECT gift_id, request_fingerprint, change_kind, CAST(snapshot AS text) FROM app.gift_change WHERE request_uuid = :u").bind("u", uuid)
        .map { rs, _ ->
            val text = rs.getString(4)
            val asset = (Json.parseToJsonElement(text) as JsonObject)["image_asset_id"]?.let { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
            PriorGift(rs.getLong(1), rs.getString(2), rs.getString(3), SnapshotJson.decodeFromString(GiftOut.serializer(), text), asset)
        }.findOne().orElse(null)

/** What a gift write answers: the gift (committed) or the approval request that now holds the change (HTTP 202). */
private class GiftOutcome(val gift: GiftOut?, val pending: SubmitOutcome.Submitted?)

/** Subject type of a gift catalogue change (create or update: name, points cost, tiers, picture, status) in the approval engine. */
const val GIFT_CHANGE_SUBJECT = "gift_change"

private class GiftCreateIn(
    val uuid: UUID, val programmeId: Long, val code: String, val nameEn: String, val nameBn: String?, val cost: Int?, val tiers: List<String>, val asset: String?, val status: String,
    val reason: String, val fp: String,
)

private fun readGiftCreate(o: JsonObject): GiftCreateIn {
    o.only(setOf("request_uuid", "programme_id", "code", "name_en", "name_bn", "points_cost", "tier_codes", "image_asset_id", "status", "change_reason"))
    val uuid = loyRequestUuid(o)
    val programmeId = o.id("programme_id", required = true)!!
    val code = o.str("code", 2, 41, required = true)!!.also { if (!GIFT_CODE.matches(it)) adminBad("body.code", "pattern") }
    val nameEn = o.str("name_en", 1, 120, required = true)!!
    val nameBn = o.str("name_bn", 0, 120, required = false, nullable = true)
    val cost = o.lint("points_cost", 1, 100_000, nullable = true)?.toInt()
    val tiers = if (o.containsKey("tier_codes")) readTierCodes(o) else emptyList()
    val asset = readImageAsset(o)
    val status = if (o.containsKey("status")) o.enum("status", setOf("active", "inactive"), required = true)!! else "active"
    val reason = loyReason(o)
    return GiftCreateIn(uuid, programmeId, code, nameEn, nameBn, cost, tiers, asset, status, reason, fingerprint("gift_create", null, o))
}

/** The rules a new gift must meet (the programme is not ended, its tiers, the picture, a free code); the same for the direct call, the request and its approval. */
private fun checkGiftCreate(h: Handle, g: GiftCreateIn) {
    val prog = loadProgramme(h, g.programmeId, lock = true) ?: adminBad("body.programme_id", "not_found")
    if (prog.status == "inactive") throw ApiProblem(ProblemCode.ERR_REQUEST_STATE, "an ended programme takes no new gifts")
    if (prog.tierCodes.isNotEmpty()) g.tiers.forEachIndexed { i, t -> if (t !in prog.tierCodes) adminBad("body.tier_codes[$i]", "unknown_tier") }
    g.asset?.let { checkGiftImage(h, it) }
    if (h.createQuery("SELECT 1 FROM app.gift WHERE programme_id = :p AND code = :c").bind("p", g.programmeId).bind("c", g.code).mapTo(Int::class.java).findOne().isPresent)
        throw ApiProblem(ProblemCode.ERR_MASTER_DUPLICATE_CODE, "a gift with this code already exists in the programme", errors = listOf(FieldError("body.code", "duplicate")))
}

private fun commitGiftCreate(h: Handle, blob: BlobSasIssuer, actor: AronPrincipal, makerId: Long, g: GiftCreateIn, requestId: String?, approvalRequestId: Long?): GiftOut {
    val id = h.createQuery(
        "INSERT INTO app.gift (programme_id, code, name_en, name_bn, points_cost, tier_codes, status, image_asset_id) VALUES (:p, :c, :ne, :nb, :pc, CAST(:tc AS text[]), :st, CAST(:img AS uuid)) RETURNING id",
    ).bind("p", g.programmeId).bind("c", g.code).bind("ne", g.nameEn).bind("nb", g.nameBn as Any?).bind("pc", g.cost as Any?).bind("tc", "{" + g.tiers.joinToString(",") + "}").bind("st", g.status).bind("img", g.asset as Any?).mapTo(Long::class.java).one()
    val out = loadGift(h, blob, id)!!
    h.createUpdate("INSERT INTO app.gift_change (gift_id, change_kind, request_uuid, request_fingerprint, reason, snapshot, result_row_version, actor) VALUES (:g, 'create', :u, :fp, :r, CAST(:s AS jsonb), :rv, :a)")
        .bind("g", id).bind("u", g.uuid).bind("fp", g.fp).bind("r", g.reason).bind("s", giftSnapshotJson(out, g.asset)).bind("rv", out.version).bind("a", makerId).execute()
    AuditWriter.write(
        h, actor, "gift", id.toString(), "create", null,
        JsonObject(giftAudit(out, g.asset) + mapOf("request_uuid" to JsonPrimitive(g.uuid.toString())) + (approvalRequestId?.let { mapOf("approval_request_id" to JsonPrimitive(it)) } ?: emptyMap())), g.reason, requestId,
    )
    return out
}

private suspend fun createGift(call: ApplicationCall, d: AdminLoyaltyDeps): GiftOutcome {
    // The gift catalogue is SUPERADMIN-only while the policy of `gift_change` is direct (the default); under maker-checker an ADMIN with the loyalty write grant may ask.
    val p = call.loyaltyPrincipal(if (d.needsApproval(GIFT_CHANGE_SUBJECT)) Need.WRITE else Need.SUPER)
    val g = readGiftCreate(call.bodyObject())
    return mapDb {
        d.db.jdbi.inTransaction<GiftOutcome, Exception> { h ->
            lockRequest(h, g.uuid, "gift_req")
            priorGift(h, g.uuid)?.let { prior ->
                if (prior.fingerprint != g.fp || prior.kind != "create") throw loyConflict("request_uuid already used for a different call")
                return@inTransaction GiftOutcome(resolvedGift(h, d, prior), null)
            }
            checkGiftCreate(h, g)
            val engine = d.approvals
            if (engine != null && engine.requiresApproval(h, GIFT_CHANGE_SUBJECT)) {
                // D-PROGRAMME-RULES-02: the new gift waits as a request; its apply (GiftChangeSubject) makes the very same insert.
                val payload = buildJsonObject {
                    put("op", "create"); put("programme_id", g.programmeId); put("code", g.code); put("name_en", g.nameEn); put("name_bn", g.nameBn); put("points_cost", g.cost)
                    put("tier_codes", buildJsonArray { g.tiers.forEach { add(JsonPrimitive(it)) } }); put("image_asset_id", g.asset); put("status", g.status); put("fingerprint", g.fp); put("reason", g.reason)
                }
                val sub = engine.submit(h, p, SubmitInput(g.uuid, GIFT_CHANGE_SUBJECT, "new-${g.uuid}", null, payload, g.reason, null), call.requestId) as? SubmitOutcome.Submitted
                if (sub != null) return@inTransaction GiftOutcome(null, sub)
            }
            if (p.role != Role.SUPERADMIN) throw loyForbidden("only a SUPERADMIN may do this (activation and the gift catalogue)")
            GiftOutcome(commitGiftCreate(h, d.blob, p, p.userId, g, call.requestId, null), null)
        }
    }
}

private class GiftPatchIn(
    val uuid: UUID, val reason: String, val fp: String, val nameEn: String?, val hasBn: Boolean, val nameBn: String?, val hasCost: Boolean, val cost: Int?, val tiers: List<String>?,
    val hasAsset: Boolean, val asset: String?, val status: String?,
)

private fun readGiftPatch(id: Long, o: JsonObject): GiftPatchIn {
    o.only(setOf("request_uuid", "name_en", "name_bn", "points_cost", "tier_codes", "image_asset_id", "status", "change_reason"))   // code and programme_id are immutable (not members of GiftPatch)
    val uuid = loyRequestUuid(o)
    val reason = loyReason(o)
    val members = setOf("name_en", "name_bn", "points_cost", "tier_codes", "image_asset_id", "status")
    if (o.keys.none { it in members }) adminBad("body", "no_change")
    val fp = fingerprint("gift_patch", id, o)
    val nameEn = if (o.containsKey("name_en")) o.str("name_en", 1, 120, required = true)!! else null
    val hasBn = o.containsKey("name_bn"); val nameBn = if (hasBn) o.str("name_bn", 0, 120, required = false, nullable = true) else null
    val hasCost = o.containsKey("points_cost"); val cost = if (hasCost) o.lint("points_cost", 1, 100_000, nullable = true)?.toInt() else null
    val tiers = if (o.containsKey("tier_codes")) readTierCodes(o) else null
    val hasAsset = o.containsKey("image_asset_id"); val asset = if (hasAsset) readImageAsset(o) else null
    val status = if (o.containsKey("status")) o.enum("status", setOf("active", "inactive"), required = true)!! else null
    return GiftPatchIn(uuid, reason, fp, nameEn, hasBn, nameBn, hasCost, cost, tiers, hasAsset, asset, status)
}

private class GiftNext(val next: GiftOut, val nextAsset: String?, val curAsset: String?)

/** The gift after the patch, judged against its current state (nothing changes = 400 no_change; tiers of the programme; the picture). Shared by the call, the request and its approval. */
private fun checkGiftPatch(h: Handle, cur: GiftOut, g: GiftPatchIn): GiftNext {
    val curAsset = giftAssetOf(h, cur.gift_id)
    val next = GiftOut(
        cur.gift_id, cur.programme_id, cur.code, g.nameEn ?: cur.name_en, if (g.hasBn) g.nameBn else cur.name_bn, if (g.hasCost) g.cost else cur.points_cost, g.tiers ?: cur.tier_codes, cur.image_url, g.status ?: cur.status, cur.version,
    )
    val nextAsset = if (g.hasAsset) g.asset else curAsset
    if (next.name_en == cur.name_en && next.name_bn == cur.name_bn && next.points_cost == cur.points_cost && next.tier_codes == cur.tier_codes && next.status == cur.status && nextAsset == curAsset) adminBad("body", "no_change")
    if (g.tiers != null) currentTierCodes(h, cur.programme_id).let { all -> if (all.isNotEmpty()) g.tiers.forEachIndexed { i, t -> if (t !in all) adminBad("body.tier_codes[$i]", "unknown_tier") } }
    if (g.hasAsset && g.asset != null && g.asset != curAsset) checkGiftImage(h, g.asset)
    return GiftNext(next, nextAsset, curAsset)
}

private fun commitGiftPatch(h: Handle, blob: BlobSasIssuer, actor: AronPrincipal, makerId: Long, id: Long, cur: GiftOut, n: GiftNext, g: GiftPatchIn, requestId: String?, approvalRequestId: Long?): GiftOut {
    h.createUpdate("UPDATE app.gift SET name_en = :ne, name_bn = :nb, points_cost = :pc, tier_codes = CAST(:tc AS text[]), status = :st, image_asset_id = CAST(:img AS uuid) WHERE id = :g")
        .bind("ne", n.next.name_en).bind("nb", n.next.name_bn as Any?).bind("pc", n.next.points_cost as Any?).bind("tc", "{" + n.next.tier_codes.joinToString(",") + "}").bind("st", n.next.status).bind("img", n.nextAsset as Any?).bind("g", id).execute()
    val after = loadGift(h, blob, id)!!
    h.createUpdate("INSERT INTO app.gift_change (gift_id, change_kind, request_uuid, request_fingerprint, reason, snapshot, result_row_version, actor) VALUES (:g, 'update', :u, :fp, :r, CAST(:s AS jsonb), :rv, :a)")
        .bind("g", id).bind("u", g.uuid).bind("fp", g.fp).bind("r", g.reason).bind("s", giftSnapshotJson(after, n.nextAsset)).bind("rv", after.version).bind("a", makerId).execute()
    AuditWriter.write(
        h, actor, "gift", id.toString(), "update", giftAudit(cur, n.curAsset),
        JsonObject(giftAudit(after, n.nextAsset) + mapOf("request_uuid" to JsonPrimitive(g.uuid.toString())) + (approvalRequestId?.let { mapOf("approval_request_id" to JsonPrimitive(it)) } ?: emptyMap())), g.reason, requestId,
    )
    return after
}

private suspend fun updateGift(call: ApplicationCall, d: AdminLoyaltyDeps): GiftOutcome {
    val p = call.loyaltyPrincipal(if (d.needsApproval(GIFT_CHANGE_SUBJECT)) Need.WRITE else Need.SUPER)
    val id = call.pathId()
    val ifMatch = call.ifMatch()
    val g = readGiftPatch(id, call.bodyObject())
    return mapDb {
        d.db.jdbi.inTransaction<GiftOutcome, Exception> { h ->
            lockRequest(h, g.uuid, "gift_req")
            priorGift(h, g.uuid)?.let { prior ->
                if (prior.fingerprint != g.fp || prior.giftId != id || prior.kind != "update") throw loyConflict("request_uuid already used for a different call")
                return@inTransaction GiftOutcome(resolvedGift(h, d, prior), null)
            }
            val cur = loadGift(h, d, id, lock = true) ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "no gift with this id")
            if (cur.version != ifMatch) preconditionFailed(cur.version)
            val n = checkGiftPatch(h, cur, g)
            val engine = d.approvals
            if (engine != null && engine.requiresApproval(h, GIFT_CHANGE_SUBJECT)) {
                // D-PROGRAMME-RULES-02: the change waits as a request for exactly this gift row version; its apply (GiftChangeSubject) makes the very same update.
                val payload = buildJsonObject {
                    put("op", "update"); put("gift_id", id); put("fingerprint", g.fp); put("reason", g.reason)
                    g.nameEn?.let { put("name_en", it) }; if (g.hasBn) put("name_bn", g.nameBn); if (g.hasCost) put("points_cost", g.cost)
                    g.tiers?.let { t -> put("tier_codes", buildJsonArray { t.forEach { add(JsonPrimitive(it)) } }) }; if (g.hasAsset) put("image_asset_id", g.asset); g.status?.let { put("status", it) }
                }
                val sub = engine.submit(h, p, SubmitInput(g.uuid, GIFT_CHANGE_SUBJECT, id.toString(), cur.version, payload, g.reason, null), call.requestId) as? SubmitOutcome.Submitted
                if (sub != null) return@inTransaction GiftOutcome(null, sub)
            }
            if (p.role != Role.SUPERADMIN) throw loyForbidden("only a SUPERADMIN may do this (activation and the gift catalogue)")
            GiftOutcome(commitGiftPatch(h, d.blob, p, p.userId, id, cur, n, g, call.requestId, null), null)
        }
    }
}

/**
 * Gift catalogue changes in the approval engine (D-PROGRAMME-RULES-02): a gift create, or an update of its name, points cost, tiers, picture or status. Under a non-direct
 * policy the write records a request instead; the final approval runs [apply], the same insert or update the direct path makes, in the same transaction as the last
 * decision. An update is valid only for the gift row version it was asked for (a gift changed meanwhile is a 409 to approve); a create is judged again (programme not ended,
 * code still free). The journal row names the maker; the audit row names the approver.
 */
class GiftChangeSubject(private val blob: BlobSasIssuer = UnconfiguredBlobSasIssuer) : ApprovalSubject {
    override val type: String = GIFT_CHANGE_SUBJECT

    override fun scopeZones(h: Handle, subjectId: String, payload: JsonElement?): Set<Long> = allZonesForReach(h)

    private fun op(r: ApprovalRequestView) = ((r.payload as JsonObject)["op"] as JsonPrimitive).content
    private fun fp(r: ApprovalRequestView) = ((r.payload as JsonObject)["fingerprint"] as JsonPrimitive).content
    private fun reason(r: ApprovalRequestView) = ((r.payload as JsonObject)["reason"] as JsonPrimitive).content

    /** The patch members of the stored payload read back through the one reader of the call (so the approval applies exactly what the call validated). */
    private fun patchOf(r: ApprovalRequestView): GiftPatchIn {
        val o = r.payload as JsonObject
        val body = JsonObject(o.filterKeys { it in setOf("name_en", "name_bn", "points_cost", "tier_codes", "image_asset_id", "status") } + mapOf("request_uuid" to JsonPrimitive(r.requestUuid.toString()), "change_reason" to JsonPrimitive(reason(r))))
        return readGiftPatch(r.subjectId.toLong(), body).let { GiftPatchIn(r.requestUuid, it.reason, fp(r), it.nameEn, it.hasBn, it.nameBn, it.hasCost, it.cost, it.tiers, it.hasAsset, it.asset, it.status) }
    }

    private fun createOf(r: ApprovalRequestView): GiftCreateIn {
        val o = r.payload as JsonObject
        val body = JsonObject(o.filterKeys { it in setOf("programme_id", "code", "name_en", "name_bn", "points_cost", "tier_codes", "image_asset_id", "status") } + mapOf("request_uuid" to JsonPrimitive(r.requestUuid.toString()), "change_reason" to JsonPrimitive(reason(r))))
        return readGiftCreate(body).let { GiftCreateIn(r.requestUuid, it.programmeId, it.code, it.nameEn, it.nameBn, it.cost, it.tiers, it.asset, it.status, it.reason, fp(r)) }
    }

    override fun summarize(h: Handle, subjectId: String, payload: JsonElement?): JsonObject {
        val o = payload as JsonObject
        return buildJsonObject {
            put("op", (o["op"] as JsonPrimitive).content)
            val programme = (o["programme_id"] as? JsonPrimitive)?.content?.toLongOrNull()
                ?: (o["gift_id"] as? JsonPrimitive)?.content?.toLongOrNull()?.let { h.createQuery("SELECT programme_id FROM app.gift WHERE id = :g").bind("g", it).mapTo(Long::class.java).findOne().orElse(null) }
            programme?.let { put("programme_id", it) }
            (o["code"] as? JsonPrimitive)?.let { put("code", it.content) }
            (o["gift_id"] as? JsonPrimitive)?.content?.toLongOrNull()?.let { g -> h.createQuery("SELECT code, points_cost FROM app.gift WHERE id = :g").bind("g", g).map { rs, _ -> rs.getString(1) to rs.getObject(2) as Int? }.findOne().orElse(null)?.let { (c, cost) -> put("code", c); put("points_cost_before", cost) } }
            (o["name_en"] as? JsonPrimitive)?.let { put("name_en", it.content) }
            o["points_cost"]?.let { put("points_cost", it) }
            (o["status"] as? JsonPrimitive)?.let { put("status", it.content) }
        }
    }

    override fun validateAtDecide(h: Handle, request: ApprovalRequestView) {
        when (op(request)) {
            "create" -> {
                val c = createOf(request)
                val done = h.createQuery("SELECT EXISTS (SELECT 1 FROM app.gift_change WHERE request_uuid = :u)").bind("u", request.requestUuid).mapTo(Boolean::class.java).one()
                if (done) throw ApiProblem(ProblemCode.ERR_CONFLICT, "the gift was already created")
                try { checkGiftCreate(h, c) } catch (e: ApiProblem) { throw ApiProblem(ProblemCode.ERR_CONFLICT, "the gift can no longer be created: ${e.message}") }
            }
            else -> {
                val id = request.subjectId.toLongOrNull() ?: throw ApiProblem(ProblemCode.ERR_CONFLICT, "invalid gift")
                val cur = loadGift(h, blob, id, lock = true) ?: throw ApiProblem(ProblemCode.ERR_CONFLICT, "the gift no longer exists")
                if (request.subjectVersion != null && cur.version != request.subjectVersion) throw ApiProblem(ProblemCode.ERR_CONFLICT, "the gift changed after the request was made; ask again")
                try { checkGiftPatch(h, cur, patchOf(request)) } catch (e: ApiProblem) { throw ApiProblem(ProblemCode.ERR_CONFLICT, "the change can no longer be applied: ${e.message}") }
            }
        }
    }

    override fun apply(h: Handle, request: ApprovalRequestView, actor: AronPrincipal) {
        validateAtDecide(h, request)
        if (op(request) == "create") {
            commitGiftCreate(h, blob, actor, request.makerUserId, createOf(request), null, request.id)
        } else {
            val id = request.subjectId.toLong()
            val cur = loadGift(h, blob, id, lock = true)!!
            val g = patchOf(request)
            commitGiftPatch(h, blob, actor, request.makerUserId, id, cur, checkGiftPatch(h, cur, g), g, null, request.id)
        }
    }
}

// ------------------------------------------------------------------------------------------------ points adjustments (D-LOY-API-35)
// The portal's way to load or correct points: one signed `adjustment` row of app.loyalty_ledger per outlet and programme (no earning rule is invented: the amount is
// whatever the admin enters, with a reason). Idempotent by the client's id with NO new table: `source_id` of the ledger row IS the request uuid (single) or
// "<batch_uuid>:<row index>" (bulk), and the ledger is UNIQUE on (source_type, source_id); a replay is told from a reused id by comparing the stored row. Writers:
// SUPERADMIN and ADMIN with the `loyalty` write grant. Scope: the programme must be visible to the caller and its CURRENT VERSION's scope must contain the outlet
// (ProgrammeScopeSql.outlet, the rule of the bundle's balances: points on an outlet outside the scope would never be shown). The audit row (hash-chained by the
// database) is written in the same transaction. The ledger job needs no change: it finds an adjustment by id window and, for a late commit, by the daily sweep.

private const val ADJ_SOURCE = "adjustment"
private const val MAX_ADJ_POINTS = 1_000_000L
private const val MAX_ADJ_ERRORS = 200

private class AdjRow(val outlet: Long, val points: Int, val expires: LocalDate?)
private class AdjErr(val row: Int, val column: String, val code: String, val balance: Long? = null)

private fun adjRows(o: JsonObject, bulk: Boolean): Pair<List<AdjRow?>, List<AdjErr>> {
    val a = o["rows"] as? JsonArray ?: adminBad("body.rows", "required")
    if (a.isEmpty() || a.size > MAX_BATCH_ROWS) adminBad("body.rows", "out_of_range")
    val errs = ArrayList<AdjErr>()
    val seen = HashSet<Long>()
    val rows = a.mapIndexed { i, e ->
        try {
            val r = e as? JsonObject ?: adminBad("body.rows[$i]", "not_an_object")
            atElement("body.rows[$i]") {
                r.only(setOf("outlet_id", "points", "expires_on"))
                val row = adjRow(r)
                if (bulk && !seen.add(row.outlet)) adminBad("body.rows[$i].outlet_id", "duplicate")
                row
            }
        } catch (p: ApiProblem) {
            val ptr = p.errors.firstOrNull()?.pointer ?: "body.rows[$i]"
            errs += AdjErr(i, if (ptr.endsWith("]")) "row" else ptr.substringAfterLast('.'), p.errors.firstOrNull()?.code ?: "invalid_value"); null
        }
    }
    return rows to errs
}

private fun adjAllow(o: JsonObject): Boolean = o["allow_overdraw"]?.let { (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.content.let { c -> when (c) { "true" -> true; "false" -> false; else -> adminBad("body.allow_overdraw", "not_a_boolean") } } } ?: false

private fun adjRow(r: JsonObject): AdjRow {
    val outlet = r.id("outlet_id", required = true)!!
    val points = r.int("points", -MAX_ADJ_POINTS, MAX_ADJ_POINTS, required = true)!!
    if (points == 0) adminBad("body.points", "zero")
    val exp = r.ldate("expires_on")
    if (exp != null && points < 0) adminBad("body.expires_on", "debit_has_no_expiry")
    return AdjRow(outlet, points, exp)
}

/** The programme's current version id, when the programme is visible to the caller; a programme the caller cannot see is 404 (never told apart from a missing one). */
private class AdjProg(val status: String, val versionId: Long?, val kind: String)

private fun adjProgramme(h: Handle, p: AronPrincipal, d: AdminLoyaltyDeps, id: Long, lock: Boolean = true): AdjProg {
    val vis = loyVisSql(loyVisibility(h, p, d), "v")
    return h.createQuery("SELECT p.status, p.current_version_id, p.kind FROM app.programme p LEFT JOIN app.programme_version v ON v.id = p.current_version_id WHERE p.id = :o" + (vis?.let { " AND " + it.sql } ?: "") + (if (lock) " FOR SHARE OF p" else ""))
        .bind("o", id).bindLVis(vis).map { rs, _ -> AdjProg(rs.getString(1), rs.getObject(2) as Long?, rs.getString(3)) }.findOne().orElse(null) ?: throw noProgramme()
}

/** Outlets that exist and, among them, those inside the programme version's scope AND the caller's own reach (a writer's reach is national today; a narrower one is honoured). */
private class AdjOutlets(val known: Set<Long>, val inScope: Set<Long>, val enrolled: Set<Long>)

private fun adjOutlets(h: Handle, p: AronPrincipal, d: AdminLoyaltyDeps, prog: AdjProg, programme: Long, ids: List<Long>): AdjOutlets {
    if (ids.isEmpty()) return AdjOutlets(emptySet(), emptySet(), emptySet())
    val known = h.createQuery("SELECT id FROM app.outlet WHERE id IN (<ids>)").bindList("ids", ids).mapTo(Long::class.java).list().toSet()
    val geo = loyVisibility(h, p, d)
    val sql = StringBuilder("SELECT o.id FROM app.outlet o LEFT JOIN app.programme_version v ON v.id = :vid WHERE o.id IN (<ids>) AND " + com.aktcl.aron.backend.platform.ProgrammeScopeSql.outlet("v", "o"))
    if (geo === LVis.Nobody) sql.append(" AND FALSE") else if (geo is LVis.Geo) sql.append(" AND (o.zone_id IN (<vz>) OR o.route_id IN (<vr>))")
    val q = h.createQuery(sql.toString()).bind("vid", prog.versionId as Any?).bindList("ids", ids)
    if (geo is LVis.Geo) { q.bindList("vz", geo.scope.reachZones.ifEmpty { listOf(-1L) }); q.bindList("vr", geo.scope.routes.ifEmpty { listOf(-1L) }) }
    val scoped = q.mapTo(Long::class.java).list().toSet()
    // Enrolled TODAY, for EVERY kind (the bundle's loyalty[] is built from programme_enrolment only, a campaign included): points on an outlet the phone never shows would be dead.
    val day = today(d)
    val enrolled = h.createQuery("SELECT DISTINCT outlet_id FROM app.programme_enrolment WHERE programme_id = :p AND outlet_id IN (<ids>) AND valid_from <= :d AND (valid_to IS NULL OR valid_to > :d)")
        .bind("p", programme).bindList("ids", ids).bind("d", day).mapTo(Long::class.java).list().toSet()
    return AdjOutlets(known, scoped, enrolled)
}

/**
 * The pair lock of the ledger job (LoyaltyLedger.lockPair, the SAME key from the shared `LoyaltyPairLock.key` and the same call), for the outlets of EVERY debit row (with or without allow_overdraw: the guard AND the
 * 'overdraw' flag and balance_before are decided under it), in ONE statement over the sorted array (two bulks, and the job, never wait in a cycle). Credits take none (a credit racing a debit only
 * makes the debit's check more conservative). Advisory locks live in the shared lock table, so the caller caps the number (MAX_DEBIT_ROWS); SQLSTATE 53200 is still mapped to a clean refusal (adjDb).
 */
private fun adjLockPairs(h: Handle, programme: Long, outlets: Collection<Long>) {
    val sorted = outlets.distinct().sorted()
    if (sorted.isEmpty()) return
    // the keys come from the ONE shared function (LoyaltyPairLock), in outlet order; the statement keeps that order (ORDINALITY + OFFSET 0 fence)
    h.createQuery("SELECT count(*) FROM (SELECT pg_advisory_xact_lock(hashtextextended(s.k, 0)) FROM (SELECT k FROM unnest(CAST(:k AS text[])) WITH ORDINALITY AS u(k, n) ORDER BY n OFFSET 0) s) x")
        .bindArray("k", String::class.java, sorted.map { com.aktcl.aron.backend.platform.LoyaltyPairLock.key(it, programme) }).mapTo(Long::class.java).one()
}

/** The two per-uuid locks in ONE fixed order in both handlers (a uuid is a request or a batch, never both): batch first, then request. */
private fun adjLockUuid(h: Handle, uuid: UUID) {
    lockRequest(h, uuid, "adjustment_batch")
    lockRequest(h, uuid, "adjustment_req")
}

/** mapDb plus SQLSTATE 53200 (the shared lock table is full: another load holds many locks) as a clean 503, never a 500. */
private fun <T> adjDb(block: () -> T): T = mapDb {
    try { block() } catch (e: org.jdbi.v3.core.statement.UnableToExecuteStatementException) {
        if ((e.cause as? java.sql.SQLException)?.sqlState == "53200")
            throw ApiProblem(ProblemCode.ERR_SERVICE_UNAVAILABLE, "the database has no free lock slots right now; try again shortly or send a smaller file")
        throw e
    }
}

/**
 * The balance the phone shows for the pair: every ledger row MINUS the points of stored, non-voided redemptions the ledger job has not posted yet (the rule of `loyalty[].balance_points`).
 * An adjustment that would take it below zero needs `allow_overdraw` (the owner has not decided the overdraw policy).
 */
private fun adjBalances(h: Handle, programme: Long, outlets: List<Long>): Map<Long, Long> {
    if (outlets.isEmpty()) return emptyMap()
    // ONE statement (one snapshot): the ledger sum minus the unposted redemptions, with the pair locks held by the caller so the ledger job cannot move rows between two reads.
    return h.createQuery(
        "SELECT o.id, COALESCE((SELECT sum(l.points) FROM app.loyalty_ledger l WHERE l.programme_id = :p AND l.outlet_id = o.id), 0) - " +
            "COALESCE((SELECT sum(r.points_total) FROM app.redemption r WHERE r.programme_id = :p AND r.outlet_id = o.id AND r.voided_at IS NULL " +
            "AND NOT EXISTS (SELECT 1 FROM app.loyalty_ledger l WHERE l.source_type = 'redemption' AND l.source_id = r.client_uuid::text)), 0) " +
            "FROM unnest(CAST(:o AS bigint[])) AS o(id)",
    ).bind("p", programme).bindArray("o", Long::class.javaObjectType, outlets).map { rs, _ -> rs.getLong(1) to rs.getLong(2) }.list().toMap()
}

private fun overdraw(balance: Long, points: Int, pointer: String) = ApiProblem(
    ProblemCode.ERR_CONFLICT, "this debit would take the balance below zero; send allow_overdraw: true to allow it", errors = listOf(FieldError(pointer, "would_overdraw")),
    context = mapOf("balance_points" to JsonPrimitive(balance), "points" to JsonPrimitive(points)),
)

private fun adjLedgerJson(rs: java.sql.ResultSet): JsonObject = buildJsonObject {
    put("ledger_id", rs.getLong("id")); put("source_type", rs.getString("source_type")); put("source_id", rs.getString("source_id"))
    put("outlet_id", rs.getLong("outlet_id")); put("programme_id", rs.getLong("programme_id")); put("points", rs.getInt("points"))
    put("business_date", rs.getObject("business_date", LocalDate::class.java).toString()); put("expires_on", rs.getObject("expires_on", LocalDate::class.java)?.toString())
    put("flags", buildJsonArray { (rs.getArray("flags").array as Array<*>).forEach { add(JsonPrimitive(it.toString())) } })
    put("reason", rs.getString("reason")); put("created_at", rs.getObject("created_at", OffsetDateTime::class.java).toInstant().wire())
}

private const val ADJ_SELECT = "SELECT l.id, l.source_type, l.source_id, l.outlet_id, l.programme_id, l.points, l.business_date, l.expires_on, l.flags, l.created_at, " +
    "(SELECT a.reason FROM app.audit_log a WHERE a.entity = 'programme_adjustment' AND a.entity_id = split_part(l.source_id, ':', 1) AND l.source_type = 'adjustment' ORDER BY a.id LIMIT 1) AS reason " +
    "FROM app.loyalty_ledger l"

private fun posted0(rows: List<AdjRow?>, i: Int): Int = rows[i]!!.points

private fun adjErrorProblem(errs: List<AdjErr>) = ApiProblem(ProblemCode.ERR_VALIDATION, "invalid body", errors = errs.take(MAX_ADJ_ERRORS).map { FieldError(if (it.column == "row") "body.rows[${it.row}]" else "body.rows[${it.row}].${it.column}", it.code) })

private suspend fun postAdjustment(call: ApplicationCall, d: AdminLoyaltyDeps): Pair<JsonObject, HttpStatusCode> {
    val p = call.loyaltyPrincipal(Need.WRITE, strict = true)
    val id = call.pathId()
    val o = call.bodyObject()
    o.only(setOf("request_uuid", "outlet_id", "points", "reason", "expires_on", "allow_overdraw"))
    val request = loyRequestUuid(o)
    val reason = loyReason(o, "reason")
    val row = adjRow(o)
    val allow = adjAllow(o)
    val today = today(d)
    return adjDb {
        d.db.jdbi.inTransaction<Pair<JsonObject, HttpStatusCode>, Exception> { h ->
            adjLockUuid(h, request)                            // one uuid is either a request or a batch, never both (judged below); the two locks in one fixed order
            val prog = adjProgramme(h, p, d, id)               // 404: a programme outside the caller's reach is never told apart from a missing one
            // A genuine resend gets its stored row FIRST (the scope may have narrowed since; an ended programme still answers its own resend).
            val prior = h.createQuery("$ADJ_SELECT WHERE l.source_type = :t AND l.source_id = :s").bind("t", ADJ_SOURCE).bind("s", request.toString()).map { rs, _ -> adjLedgerJson(rs) }.findOne().orElse(null)
            if (prior != null) {
                val same = prior.getValue("programme_id").jsonPrimitive.content.toLong() == id && prior.getValue("outlet_id").jsonPrimitive.content.toLong() == row.outlet &&
                    prior.getValue("points").jsonPrimitive.content.toInt() == row.points && prior["expires_on"]?.jsonPrimitive?.contentOrNull == row.expires?.toString()
                if (!same) throw loyConflict("request_uuid already used for a different adjustment")
                return@inTransaction prior to HttpStatusCode.OK
            }
            // A batch's rows are `<uuid>:0..n-1` and all-or-nothing, so row 0 is always there: an EQUALITY probe on the unique index (no LIKE prefix, which cannot seek under a non-C collation).
            if (h.createQuery("SELECT 1 FROM app.loyalty_ledger WHERE source_type = 'adjustment' AND source_id = :s").bind("s", "$request:0").mapTo(Int::class.java).findOne().isPresent)
                throw loyConflict("this uuid is already a batch_uuid")
            val ao = adjOutlets(h, p, d, prog, id, listOf(row.outlet))
            if (row.outlet !in ao.known) adminBad("body.outlet_id", "not_found")
            if (row.outlet !in ao.inScope) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "outlet ${row.outlet} is outside the programme's scope or your reach", errors = listOf(FieldError("body.outlet_id", "out_of_scope")))
            if (prog.status != "active") throw ApiProblem(ProblemCode.ERR_REQUEST_STATE, "points are adjusted on an active programme only")
            if (row.outlet !in ao.enrolled) adminBad("body.outlet_id", "not_enrolled")
            if (row.expires != null && row.expires.isBefore(today)) adminBad("body.expires_on", "in_the_past")
            // A DEBIT reads the balance under the job's pair lock and in ONE statement, so two admin debits (two admins, a single beside a bulk) and a ledger-job pass cannot both pass the guard
            // (a phone redemption arriving at the same instant is not serialised with it: the ledger job's next pass and the 'overdraw' flag show it). A credit needs no lock.
            if (row.points < 0) { d.adjustHook?.invoke("before_pair_lock", h); adjLockPairs(h, id, listOf(row.outlet)) }
            val before = adjBalances(h, id, listOf(row.outlet)).getValue(row.outlet)
            d.adjustHook?.invoke("after_balance_read", h)
            val below = row.points < 0 && before + row.points < 0
            if (below && !allow) throw overdraw(before, row.points, "body.points")
            d.adjustHook?.invoke("before_insert", h)
            h.createUpdate("INSERT INTO app.loyalty_ledger (outlet_id, programme_id, source_type, source_id, points, business_date, expires_on, flags) VALUES (:o, :p, 'adjustment', :sid, :pts, :bd, :exp, CAST(:fl AS text[]))")
                .bind("o", row.outlet).bind("p", id).bind("sid", request.toString()).bind("pts", row.points).bind("bd", today).bind("exp", row.expires as Any?).bind("fl", if (below) "{portal,overdraw}" else "{portal}").execute()
            AuditWriter.write(h, p, "programme_adjustment", request.toString(), "post", null,
                auditObj("programme_id" to id, "outlet_id" to row.outlet, "points" to row.points, "expires_on" to row.expires?.toString(), "business_date" to today.toString(), "allow_overdraw" to allow, "balance_before" to before, "overdrawn" to below), reason, call.requestId)
            h.createQuery("$ADJ_SELECT WHERE l.source_type = :t AND l.source_id = :s").bind("t", ADJ_SOURCE).bind("s", request.toString()).map { rs, _ -> adjLedgerJson(rs) }.one() to HttpStatusCode.Created
        }
    }
}

private suspend fun putAdjustments(call: ApplicationCall, d: AdminLoyaltyDeps): JsonObject {
    val p = call.loyaltyPrincipal(Need.WRITE, strict = true)
    val id = call.pathId()
    val o = call.bodyObject()
    o.only(setOf("batch_uuid", "dry_run", "change_reason", "rows", "allow_overdraw"))
    val batch = loyRequestUuid(o, "batch_uuid")
    val dry = (o["dry_run"] as? JsonPrimitive)?.takeIf { !it.isString }?.content.let { when (it) { "true" -> true; "false" -> false; else -> adminBad("body.dry_run", "required") } }
    val reason = loyReason(o)
    val allow = adjAllow(o)
    val (parsed, shapeErrs) = adjRows(o, bulk = true)
    // The cap on DEBIT rows (every debit outlet needs its pair lock, allow_overdraw or not), judged at the dry run too and before any database work; counted on the raw rows (a malformed row still counts), like the mock.
    if ((o["rows"] as? JsonArray).orEmpty().count { r -> ((r as? JsonObject)?.get("points") as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()?.let { it < 0 } == true } > MAX_DEBIT_ROWS) adminBad("body.rows", "too_many_debit_rows")
    val today = today(d)
    return adjDb {
        d.db.jdbi.inTransaction<JsonObject, Exception> { h ->
            adjLockUuid(h, batch)
            val prog = adjProgramme(h, p, d, id)
            val errs = ArrayList(shapeErrs)
            val ok = parsed.withIndex().filter { it.value != null }.map { it.index to it.value!! }
            // Replay FIRST: the rows of this batch uuid already exist (all-or-nothing, so all or none); equal = replayed (answered even when the scope or the state has changed since),
            // other rows = 409. A replay is judged on the stored rows, not on today's dates, scope or balances.
            // The rows are looked up by EQUALITY on the unique index: `<batch>:0..n` (n = the size of THIS file, so a stored batch of any other size shows up as a different row count or as row n).
            val prior = h.createQuery("SELECT source_id, outlet_id, programme_id, points, expires_on FROM app.loyalty_ledger WHERE source_type = 'adjustment' AND source_id = ANY(CAST(:ids AS text[]))")
                .bindArray("ids", String::class.java, (0..parsed.size).map { "$batch:$it" }).map { rs, _ -> rs.getString(1) to listOf(rs.getLong(2), rs.getLong(3), rs.getInt(4).toLong(), rs.getObject(5, LocalDate::class.java)?.toString()) }.list().toMap()
            val replayed = prior.isNotEmpty()
            if (replayed) {
                val same = errs.isEmpty() && prior.size == parsed.size && parsed.withIndex().all { (i, r) -> r != null && prior["$batch:$i"] == listOf(r.outlet, id, r.points.toLong(), r.expires?.toString()) }
                if (!same) throw loyConflict("batch_uuid already used for a different batch", "body.batch_uuid")
            } else if (h.createQuery("SELECT 1 FROM app.loyalty_ledger WHERE source_type = 'adjustment' AND source_id = :s").bind("s", batch.toString()).mapTo(Int::class.java).findOne().isPresent)
                throw loyConflict("this uuid is already a request_uuid", "body.batch_uuid")
            val ao = adjOutlets(h, p, d, prog, id, ok.map { it.second.outlet }.distinct())
            var firstScope: AdjErr? = null
            if (!replayed) for ((i, r) in ok) {
                if (r.outlet !in ao.known) errs += AdjErr(i, "outlet_id", "not_found")
                else if (r.outlet !in ao.inScope) { errs += AdjErr(i, "outlet_id", "out_of_scope").also { if (firstScope == null) firstScope = it } }
                else if (r.outlet !in ao.enrolled) errs += AdjErr(i, "outlet_id", "not_enrolled")
                else if (r.expires != null && r.expires.isBefore(today)) errs += AdjErr(i, "expires_on", "in_the_past")
            }
            // The balances under the job's pair locks (sorted) and in ONE statement; a debit row is checked against the balance BEFORE the file (an outlet appears once per file).
            val debitOutlets = ok.filter { it.second.points < 0 && it.second.outlet in ao.enrolled }.map { it.second.outlet }.distinct()
            val flagged = HashSet<Int>()
            // The outlets of EVERY debit row are locked (one statement, sorted), allow_overdraw or not, and the balances, the guard and the 'overdraw' flag are decided AFTER the lock;
            // a credit-only file takes no pair lock at all.
            if (!replayed && !dry && debitOutlets.isNotEmpty()) { d.adjustHook?.invoke("before_pair_lock", h); adjLockPairs(h, id, debitOutlets) }
            var bal = emptyMap<Long, Long>()
            if (!replayed) {
                bal = adjBalances(h, id, debitOutlets)
                d.adjustHook?.invoke("after_balance_read", h)
                for ((i, r) in ok) if (r.points < 0 && r.outlet in ao.enrolled) bal[r.outlet]?.let { b -> if (b + r.points < 0) { if (allow) flagged += i else errs += AdjErr(i, "points", "would_overdraw", b) } }
            }
            errs.sortBy { it.row }
            val good = errs.isEmpty()
            val posted = parsed.filterNotNull()
            val total = posted.sumOf { it.points.toLong() }
            if (dry) return@inTransaction buildJsonObject {
                put("batch_uuid", batch.toString()); put("dry_run", true); put("rows", parsed.size); put("valid", good && (replayed || prog.status == "active"))
                put("replayed", replayed); put("outlets", posted.map { it.outlet }.distinct().size)
                put("credit_points", posted.filter { it.points > 0 }.sumOf { it.points.toLong() }); put("debit_points", posted.filter { it.points < 0 }.sumOf { it.points.toLong() }); put("total_points", total)
                put("programme_status", prog.status)
                put("errors", buildJsonArray { errs.take(MAX_ADJ_ERRORS).forEach { e -> add(buildJsonObject { put("row", e.row); put("column", e.column); put("code", e.code); e.balance?.let { b -> put("balance_points", b) } }) } })
                put("error_count", errs.size); put("errors_truncated", errs.size > MAX_ADJ_ERRORS)
            }
            if (!good) {
                if (firstScope != null && errs.all { it.code == "out_of_scope" }) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "an outlet is outside the programme's scope or your reach", errors = listOf(FieldError("body.rows[${firstScope!!.row}].outlet_id", "out_of_scope")))
                errs.firstOrNull { it.code == "would_overdraw" }?.takeIf { errs.all { e -> e.code == "would_overdraw" } }?.let { e -> throw overdraw(e.balance!!, posted0(parsed, e.row), "body.rows[${e.row}].points") }
                throw adjErrorProblem(errs)
            }
            if (replayed) return@inTransaction buildJsonObject { put("batch_uuid", batch.toString()); put("dry_run", false); put("rows", parsed.size); put("posted", 0); put("replayed", true); put("total_points", total) }
            if (prog.status != "active") throw ApiProblem(ProblemCode.ERR_REQUEST_STATE, "points are adjusted on an active programme only")
            val n = posted.size
            d.adjustHook?.invoke("before_insert", h)
            val flags = parsed.withIndex().filter { it.value != null }.map { (i, _) -> if (flagged.contains(i)) "{portal,overdraw}" else "{portal}" }      // one pass, no indexOf scan
            val n1 = h.createUpdate(
                "INSERT INTO app.loyalty_ledger (outlet_id, programme_id, source_type, source_id, points, business_date, expires_on, flags) " +
                    "SELECT t.o, :p, 'adjustment', :b || ':' || (t.i - 1), t.pts, :bd, t.exp, CAST(t.fl AS text[]) FROM unnest(CAST(:outlets AS bigint[]), CAST(:pts AS int[]), CAST(:exp AS date[]), CAST(:fl AS text[])) WITH ORDINALITY AS t(o, pts, exp, fl, i)",
            ).bind("p", id).bind("b", batch.toString()).bind("bd", today)
                .bindArray("outlets", Long::class.javaObjectType, posted.map { it.outlet }).bindArray("pts", Int::class.javaObjectType, posted.map { it.points }).bindArray("exp", String::class.java, posted.map { it.expires?.toString() })
                .bindArray("fl", String::class.java, flags).execute()
            check(n1 == n) { "adjustment batch wrote $n1 of $n rows" }
            AuditWriter.write(h, p, "programme_adjustment", batch.toString(), "post_batch", null,
                auditObj("programme_id" to id, "rows" to n, "total_points" to total, "business_date" to today.toString(), "allow_overdraw" to allow, "overdrawn_rows" to flagged.size,
                    // which outlets went below zero and what each held before the file (at most 200, in row order; the count above is the whole)
                    "overdrawn" to buildJsonArray { flagged.sorted().take(MAX_ADJ_ERRORS).forEach { i -> val r = parsed[i]!!; add(buildJsonObject { put("row", i); put("outlet_id", r.outlet); put("balance_before", bal[r.outlet] ?: 0L) }) } }), reason, call.requestId)
            buildJsonObject { put("batch_uuid", batch.toString()); put("dry_run", false); put("rows", n); put("posted", n1); put("replayed", false); put("total_points", total) }
        }
    }
}

private fun listLedger(call: ApplicationCall, d: AdminLoyaltyDeps): JsonObject {
    val p = call.loyaltyPrincipal(Need.READ_ENROLMENTS)
    val id = call.pathId(); val limit = call.pageLimit(); val cursor = call.pageCursor(); val outlet = call.queryId("outlet_id")
    val type = call.request.queryParameters["source_type"]?.also { if (!Regex("^[a-z][a-z_]{1,40}$").matches(it)) adminBad("query.source_type", "pattern") }
    return d.db.jdbi.withHandle<JsonObject, Exception> { h ->
        val prog = adjProgramme(h, p, d, id, lock = false)
        val where = mutableListOf("l.programme_id = :p")
        if (cursor != null) where += "l.id < :cursor"
        if (outlet != null) where += "l.outlet_id = :out"
        if (type != null) where += "l.source_type = :type"
        val geo = loyVisibility(h, p, d)
        if (geo is LVis.Geo) where += "EXISTS (SELECT 1 FROM app.outlet o WHERE o.id = l.outlet_id AND (o.zone_id IN (<vz>) OR o.route_id IN (<vr>)))"
        else if (geo === LVis.Nobody) where += "FALSE"
        val q = h.createQuery("$ADJ_SELECT WHERE ${where.joinToString(" AND ")} ORDER BY l.id DESC LIMIT :lim").bind("p", id).bind("lim", limit + 1)
        if (cursor != null) q.bind("cursor", cursor); if (outlet != null) q.bind("out", outlet); if (type != null) q.bind("type", type)
        if (geo is LVis.Geo) { q.bindList("vz", geo.scope.reachZones.ifEmpty { listOf(-1L) }); q.bindList("vr", geo.scope.routes.ifEmpty { listOf(-1L) }) }
        val rows = q.map { rs, _ -> adjLedgerJson(rs) }.list()
        val page = rows.take(limit)
        buildJsonObject {
            put("programme_id", id); put("programme_status", prog.status)
            put("items", buildJsonArray { page.forEach { add(it) } })
            put("next_cursor", if (rows.size > limit) page.last().getValue("ledger_id").jsonPrimitive.content else null)
        }
    }
}
