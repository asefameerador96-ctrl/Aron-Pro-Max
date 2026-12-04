package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.backend.config.AuditWriter
import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AronPrincipal
import com.aktcl.aron.backend.platform.AuthGuardDeps
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.PromoSchemeJson
import com.aktcl.aron.backend.platform.ReachResolver
import com.aktcl.aron.backend.platform.approval.ApprovalEngine
import com.aktcl.aron.backend.platform.approval.ApprovalRequestView
import com.aktcl.aron.backend.platform.approval.ApprovalRules
import com.aktcl.aron.backend.platform.approval.ApprovalSubject
import com.aktcl.aron.backend.platform.approval.SubmitInput
import com.aktcl.aron.backend.platform.approval.SubmitOutcome
import com.aktcl.aron.backend.platform.audience.AudienceMembership
import com.aktcl.aron.backend.platform.authenticated
import com.aktcl.aron.backend.platform.principal
import com.aktcl.aron.backend.platform.requestId
import com.aktcl.aron.backend.platform.wire
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import com.aktcl.aron.rules.BusinessDate
import com.aktcl.aron.rules.ComboItem
import com.aktcl.aron.rules.DiscountKind
import com.aktcl.aron.rules.MemoLine
import com.aktcl.aron.rules.MemoMath
import com.aktcl.aron.rules.Money
import com.aktcl.aron.rules.ProductRef
import com.aktcl.aron.rules.PromoDayContext
import com.aktcl.aron.rules.PromoLevel
import com.aktcl.aron.rules.PromoLine
import com.aktcl.aron.rules.PromoOffer
import com.aktcl.aron.rules.PromoPrice
import com.aktcl.aron.rules.PromoSlabStep
import com.aktcl.aron.rules.PromoType
import com.aktcl.aron.rules.Promotions
import com.aktcl.aron.rules.ScopeRef
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import kotlinx.datetime.toJavaLocalDate
import kotlinx.serialization.Serializable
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
import java.time.OffsetDateTime
import java.util.UUID

// ---------------------------------------------------------------------------------------------------------------------
// Campaign portal, admin surface (lane promo-portal, D-PROMO-PORTAL-01..; D-OWNER-CONFIG-PORTALS-01; contract 1.53.0).
// A campaign groups offers under one name, period, geography scope, sub-channel set and product set. It is published through the
// approval engine (subject `campaign_publish`): under the default `direct` policy a SUPERADMIN who is not a maker publishes it at once, as
// an offer is activated today; under maker_checker the submit makes a request and the final approval activates the member offers in the
// same transaction. Pause is reversible and keeps the offers active (the bundle leaves them out); end-early ends them. The numbers a
// business user previews come from the SAME shared rules module the phone and the server re-check use (Promotions.apply).
// Caps and budgets are stored and shown as inactive: nothing enforces them (the vendor rule is not stated).
// ---------------------------------------------------------------------------------------------------------------------

/** Subject type key of the campaign publication in the approval engine. */
const val CAMPAIGN_SUBJECT = "campaign_publish"

@Serializable
data class CampaignOfferOut(
    val offer_id: Long, val code: String, val title_en: String, val title_bn: String?, val status: String, val offer_version_id: Long, val offer_type: String, val level: String,
    val valid_from: String, val valid_to: String,
)

/** The cap and budget fields of a campaign. Stored only: [enforced] is always false (the vendor rule is not stated). */
@Serializable
data class CampaignLimitOut(
    val cap_kind: String? = null, val cap_value: Long? = null, val cap_reset: String? = null, val budget_mtk: Long? = null, val budget_qty_base: Long? = null, val enforced: Boolean = false,
)

@Serializable
data class CampaignOut(
    val id: Long, val code: String, val name_en: String, val name_bn: String?, val valid_from: String, val valid_to: String, val status: String,
    /** draft, pending, scheduled (approved, not started), live, paused or ended (ended early, or past its last day). */
    val phase: String,
    val version: Int, val cloned_from: Long?, val scope: List<OfferScopeOut>, val products: List<OfferQualOut>, val offers: List<CampaignOfferOut>, val limits: CampaignLimitOut,
    val approval_request_id: Long?, val made_by_you: Boolean, val created_at: String, val updated_at: String,
)

@Serializable
data class CampaignPageOut(val items: List<CampaignOut>, val next_cursor: String?)

@Serializable
data class CampaignEventOut(
    val id: Long, val event: String, val from_status: String?, val to_status: String, val actor_id: Long, val actor_username: String?, val reason: String,
    val approval_request_id: Long?, val detail: JsonObject, val business_date: String, val at: String,
)

@Serializable
data class CampaignEventPageOut(val items: List<CampaignEventOut>, val next_cursor: String?)

class AdminCampaignsDeps(
    val db: Database, val reach: ReachResolver, val guard: AuthGuardDeps, val clock: AronClock = AronClock.SYSTEM,
    /** The approval engine; null (an application that mounts none) = the direct policy only. */
    val approvals: ApprovalEngine? = null,
) {
    internal val offers: AdminOffersDeps get() = AdminOffersDeps(db, reach, guard, clock)
}

internal const val CAMPAIGN_NOT_DRAFT = "campaign_not_draft"
private val CAMPAIGN_SCOPE_TYPES = setOf("wing", "division", "territory", "zone", "route", "sub_channel")
private val CAP_KINDS = setOf("uses_per_outlet", "value_per_outlet", "once_per_outlet")
private val CAP_RESETS = setOf("daily", "weekly", "monthly")
private val CAMPAIGN_MEMBERS = setOf("code", "name_en", "name_bn", "valid_from", "valid_to", "scope", "products", "offer_ids", "limits")
private val GEO_TYPES = setOf("wing", "division", "territory", "zone", "route")
private const val MAX_OFFERS_PER_CAMPAIGN = 100

/** `listCampaigns`, `getCampaign`, `listCampaignEvents`, `createCampaign`, `updateCampaign`, `submitCampaign`, `pauseCampaign`, `resumeCampaign`, `endCampaign`, `cloneCampaign`, `simulateCampaign`. */
fun Route.adminCampaignsRoutes(d: AdminCampaignsDeps) {
    authenticated(d.guard) {
        get("/admin/campaigns") { call.respond(listCampaigns(call, d)) }
        post("/admin/campaigns/simulate") { call.respond(simulate(call, d)) }
        post("/admin/campaigns") { val o = createCampaign(call, d); respondCampaign(call, o, HttpStatusCode.Created) }
        get("/admin/campaigns/{id}") { respondCampaign(call, getCampaign(call, d), HttpStatusCode.OK) }
        patch("/admin/campaigns/{id}") { respondCampaign(call, updateCampaign(call, d), HttpStatusCode.OK) }
        get("/admin/campaigns/{id}/events") { call.respond(listEvents(call, d)) }
        post("/admin/campaigns/{id}/submit") { respondCampaign(call, submitCampaign(call, d), HttpStatusCode.OK) }
        post("/admin/campaigns/{id}/pause") { respondCampaign(call, transition(call, d, "pause"), HttpStatusCode.OK) }
        post("/admin/campaigns/{id}/resume") { respondCampaign(call, transition(call, d, "resume"), HttpStatusCode.OK) }
        post("/admin/campaigns/{id}/end") { respondCampaign(call, transition(call, d, "end"), HttpStatusCode.OK) }
        post("/admin/campaigns/{id}/clone") { respondCampaign(call, cloneCampaign(call, d), HttpStatusCode.Created) }
    }
}

private suspend fun respondCampaign(call: ApplicationCall, o: CampaignOut, code: HttpStatusCode) {
    call.etag(o.version)
    call.respond(code, o)
}

// ------------------------------------------------------------------------------------------------ who may do what

/** Portal only; the same readers and writers as the offers (module `discounts`, the ADMIN grant judged here too when the grants are live). */
private fun ApplicationCall.campaignPrincipal(write: Boolean): AronPrincipal {
    val p = principal
    if (p.isPhone) throw forbidden("campaigns are a portal screen")
    val allowed = if (write) OFFER_WRITERS else OFFER_READERS
    if (p.role !in allowed) throw forbidden(if (write) "changing campaigns needs the ADMIN or SUPERADMIN role" else "campaigns are not available to this role")
    if (p.role == Role.ADMIN) p.modules?.let { m ->
        val a = m[MODULE] ?: throw forbidden("no access to module $MODULE")
        if (write && a != "w") throw forbidden("read-only access to module $MODULE")
    }
    return p
}

private fun businessToday(clock: AronClock): LocalDate = BusinessDate.of(clock.now().toEpochMilli()).toJavaLocalDate()

/**
 * What a reader may see of a campaign, from its own scope rows (server-side; never from the client): geography = it names no wing/division/territory/zone/route or one of
 * them holds a zone of the user's reach; brand = it names no product or one of its products is, or sits under, one of the user's brands.
 */
private fun campaignVis(vis: Vis, c: String): VisSql? = when (vis) {
    Vis.All -> null
    Vis.Nobody -> VisSql("FALSE", emptyMap())
    is Vis.Brands -> VisSql(
        "(NOT EXISTS (SELECT 1 FROM app.campaign_product x WHERE x.campaign_id = $c.id) OR EXISTS (SELECT 1 FROM app.campaign_product x WHERE x.campaign_id = $c.id AND (" +
            "(x.product_level = 'brand' AND x.product_id IN (<vb>)) " +
            "OR (x.product_level = 'variant' AND EXISTS (SELECT 1 FROM app.product_node n WHERE n.id = x.product_id AND n.parent_id IN (<vb>))) " +
            "OR (x.product_level = 'sku' AND EXISTS (SELECT 1 FROM app.sku s JOIN app.product_node n ON n.id = s.variant_id WHERE s.id = x.product_id AND n.parent_id IN (<vb>))) " +
            "OR (x.product_level = 'category' AND EXISTS (SELECT 1 FROM app.product_node br JOIN app.product_node sg ON sg.id = br.parent_id WHERE br.id IN (<vb>) AND sg.parent_id = x.product_id)))))",
        mapOf("vb" to vis.ids),
    )
    is Vis.Geo -> VisSql(
        "(NOT EXISTS (SELECT 1 FROM app.campaign_scope s WHERE s.campaign_id = $c.id AND s.node_type IN ('wing','division','territory','zone','route')) " +
            "OR EXISTS (SELECT 1 FROM app.campaign_scope s WHERE s.campaign_id = $c.id AND (" +
            "(s.node_type = 'zone' AND s.node_id IN (<vz>)) " +
            "OR (s.node_type = 'territory' AND EXISTS (SELECT 1 FROM app.zone zz WHERE zz.territory_id = s.node_id AND zz.id IN (<vz>))) " +
            "OR (s.node_type = 'division' AND EXISTS (SELECT 1 FROM app.zone zz JOIN app.territory tt ON tt.id = zz.territory_id WHERE tt.division_id = s.node_id AND zz.id IN (<vz>))) " +
            "OR (s.node_type = 'wing' AND EXISTS (SELECT 1 FROM app.zone zz JOIN app.territory tt ON tt.id = zz.territory_id JOIN app.division dd ON dd.id = tt.division_id WHERE dd.wing_id = s.node_id AND zz.id IN (<vz>))) " +
            "OR (s.node_type = 'route' AND EXISTS (SELECT 1 FROM app.route rr WHERE rr.id = s.node_id AND (rr.zone_id IN (<vz>) OR rr.id IN (<vr>)))))))",
        mapOf("vz" to vis.zones.ifEmpty { listOf(-1L) }, "vr" to vis.routes.ifEmpty { listOf(-1L) }),
    )
}

// ------------------------------------------------------------------------------------------------ reading

private fun phaseOf(status: String, from: LocalDate, to: LocalDate, today: LocalDate): String = when (status) {
    "approved" -> if (today.isBefore(from)) "scheduled" else if (today.isAfter(to)) "ended" else "live"
    "paused" -> if (today.isAfter(to)) "ended" else "paused"
    else -> status
}

private const val CAMPAIGN_COLS = "c.id, c.code, c.name_en, c.name_bn, c.valid_from, c.valid_to, c.status, c.version, c.cloned_from, c.created_by, c.created_at, c.updated_at"

private class CampaignRow(
    val id: Long, val code: String, val nameEn: String, val nameBn: String?, val from: LocalDate, val to: LocalDate, val status: String, val version: Int, val clonedFrom: Long?,
    val createdBy: Long, val createdAt: OffsetDateTime, val updatedAt: OffsetDateTime,
)

private fun java.sql.ResultSet.campaignRow() = CampaignRow(
    getLong("id"), getString("code"), getString("name_en"), getString("name_bn"), getObject("valid_from", LocalDate::class.java), getObject("valid_to", LocalDate::class.java),
    getString("status"), getInt("version"), getObject("cloned_from") as Long?, getLong("created_by"), getObject("created_at", OffsetDateTime::class.java), getObject("updated_at", OffsetDateTime::class.java),
)

/** One campaign as the caller may see it ([vis] judges the campaign; [offerVis] the offers listed under it). Null when it does not exist or is outside the reach. */
internal fun loadCampaign(h: Handle, id: Long, today: LocalDate, vis: VisSql? = null, offerVis: VisSql? = null, me: Long? = null, lock: Boolean = false): CampaignOut? {
    val q = h.createQuery("SELECT $CAMPAIGN_COLS FROM app.campaign c WHERE c.id = :id" + (vis?.let { " AND " + it.sql } ?: "") + if (lock) " FOR UPDATE OF c" else "").bind("id", id)
    val r = q.bindVis(vis).map { rs, _ -> rs.campaignRow() }.findOne().orElse(null) ?: return null
    val scope = h.createQuery("SELECT node_type, node_id FROM app.campaign_scope WHERE campaign_id = :c ORDER BY node_type, node_id").bind("c", id).map { rs, _ -> OfferScopeOut(rs.getString(1), rs.getLong(2)) }.list()
    val products = h.createQuery("SELECT product_level, product_id FROM app.campaign_product WHERE campaign_id = :c ORDER BY product_level, product_id").bind("c", id).map { rs, _ -> OfferQualOut(rs.getString(1), rs.getLong(2)) }.list()
    val offers = h.createQuery(
        "SELECT o.id, o.code, o.status, v.id AS vid, v.title_en, v.title_bn, v.offer_type, v.level, v.valid_from, v.valid_to FROM app.campaign_offer co JOIN app.offer o ON o.id = co.offer_id " +
            "JOIN app.offer_version v ON v.id = o.current_version_id WHERE co.campaign_id = :c AND co.released_at IS NULL" + (offerVis?.let { " AND " + it.sql } ?: "") + " ORDER BY o.id",
    ).bind("c", id).bindVis(offerVis).map { rs, _ ->
        CampaignOfferOut(rs.getLong("id"), rs.getString("code"), rs.getString("title_en"), rs.getString("title_bn"), rs.getString("status"), rs.getLong("vid"), rs.getString("offer_type"), rs.getString("level"),
            rs.getObject("valid_from", LocalDate::class.java).toString(), rs.getObject("valid_to", LocalDate::class.java).toString())
    }.list()
    val limits = h.createQuery("SELECT cap_kind, cap_value, cap_reset, budget_mtk, budget_qty_base FROM app.campaign_limit WHERE campaign_id = :c").bind("c", id)
        .map { rs, _ -> CampaignLimitOut(rs.getString(1), rs.getObject(2) as Long?, rs.getString(3), rs.getObject(4) as Long?, rs.getObject(5) as Long?, false) }.findOne().orElse(CampaignLimitOut())
    val pending = h.createQuery("SELECT id FROM app.approval_request WHERE subject_type = :t AND subject_id = :s AND status = 'pending'").bind("t", CAMPAIGN_SUBJECT).bind("s", id.toString()).mapTo(Long::class.java).findOne().orElse(null)
    val mine = me != null && (r.createdBy == me || h.createQuery(
        "SELECT EXISTS (SELECT 1 FROM app.campaign_event e WHERE e.campaign_id = :c AND e.actor = :u AND e.event IN ('create', 'edit', 'clone')) OR EXISTS (SELECT 1 FROM app.campaign_offer co WHERE co.campaign_id = :c AND co.released_at IS NULL AND (" +
            "EXISTS (SELECT 1 FROM app.offer o WHERE o.id = co.offer_id AND o.created_by = :u) OR EXISTS (SELECT 1 FROM app.offer_version x WHERE x.offer_id = co.offer_id AND x.created_by = :u)))",
    ).bind("c", id).bind("u", me).mapTo(Boolean::class.java).one())
    return CampaignOut(
        r.id, r.code, r.nameEn, r.nameBn, r.from.toString(), r.to.toString(), r.status, phaseOf(r.status, r.from, r.to, today), r.version, r.clonedFrom, scope, products, offers, limits, pending, mine,
        r.createdAt.toInstant().wire(), r.updatedAt.toInstant().wire(),
    )
}

private fun listCampaigns(call: ApplicationCall, d: AdminCampaignsDeps): CampaignPageOut {
    val p = call.campaignPrincipal(write = false)
    val q = call.request.queryParameters
    val limit = call.pageLimit(); val cursor = call.pageCursor()
    val status = q["status"]?.also { if (it !in setOf("draft", "pending", "approved", "paused", "ended")) adminBad("query.status", "not_in_enum") }
    val on = q["valid_on"]?.let { runCatching { LocalDate.parse(it) }.getOrNull() ?: adminBad("query.valid_on") }
    val today = businessToday(d.clock)
    return d.db.jdbi.withHandle<CampaignPageOut, Exception> { h ->
        val vis = visibility(h, p, d.offers, today)
        val cv = campaignVis(vis, "c"); val ov = visSql(vis, "v")
        val where = mutableListOf("TRUE")
        if (status != null) where += "c.status = :status"
        if (on != null) where += "c.valid_from <= :on AND c.valid_to >= :on"
        if (cursor != null) where += "c.id < :cursor"
        if (cv != null) where += cv.sql
        val query = h.createQuery("SELECT c.id FROM app.campaign c WHERE ${where.joinToString(" AND ")} ORDER BY c.id DESC LIMIT :lim").bind("lim", limit + 1)
        if (status != null) query.bind("status", status)
        if (on != null) query.bind("on", on)
        if (cursor != null) query.bind("cursor", cursor)
        val ids = query.bindVis(cv).mapTo(Long::class.java).list()
        val page = ids.take(limit)
        CampaignPageOut(page.mapNotNull { loadCampaign(h, it, today, null, ov, p.userId) }, if (ids.size > limit) page.last().toString() else null)
    }
}

private fun getCampaign(call: ApplicationCall, d: AdminCampaignsDeps): CampaignOut {
    val p = call.campaignPrincipal(write = false)
    val id = call.pathId()
    val today = businessToday(d.clock)
    return d.db.jdbi.withHandle<CampaignOut, Exception> { h ->
        val vis = visibility(h, p, d.offers, today)
        loadCampaign(h, id, today, campaignVis(vis, "c"), visSql(vis, "v"), p.userId) ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "no campaign with this id in your reach")
    }
}

private fun listEvents(call: ApplicationCall, d: AdminCampaignsDeps): CampaignEventPageOut {
    val p = call.campaignPrincipal(write = false)
    val id = call.pathId(); val limit = call.pageLimit(); val cursor = call.pageCursor()
    val today = businessToday(d.clock)
    return d.db.jdbi.withHandle<CampaignEventPageOut, Exception> { h ->
        val cv = campaignVis(visibility(h, p, d.offers, today), "c")
        h.createQuery("SELECT c.id FROM app.campaign c WHERE c.id = :c" + (cv?.let { " AND " + it.sql } ?: "")).bind("c", id).bindVis(cv).mapTo(Long::class.java).findOne().orElse(null)
            ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "no campaign with this id in your reach")
        val rows = h.createQuery(
            "SELECT e.id, e.event, e.from_status, e.to_status, e.actor, u.username, e.reason, e.approval_request_id, e.detail::text, e.business_date, e.at FROM app.campaign_event e " +
                "LEFT JOIN app.app_user u ON u.id = e.actor WHERE e.campaign_id = :c" + (if (cursor != null) " AND e.id < :cursor" else "") + " ORDER BY e.id DESC LIMIT :lim",
        ).bind("c", id).bind("lim", limit + 1).also { if (cursor != null) it.bind("cursor", cursor) }.map { rs, _ ->
            CampaignEventOut(
                rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getLong(5), rs.getString(6), rs.getString(7), rs.getObject(8) as Long?,
                (kotlinx.serialization.json.Json.parseToJsonElement(rs.getString(9)) as JsonObject).let { o -> JsonObject(o - "request_fingerprint") },
                rs.getObject(10, LocalDate::class.java).toString(), rs.getObject(11, OffsetDateTime::class.java).toInstant().wire(),
            )
        }.list()
        val page = rows.take(limit)
        CampaignEventPageOut(page, if (rows.size > limit) page.last().id.toString() else null)
    }
}

// ------------------------------------------------------------------------------------------------ writing: parsing

private class LimitSpec(val capKind: String?, val capValue: Long?, val capReset: String?, val budgetMtk: Long?, val budgetQtyBase: Long?)

private class CampaignSpec(
    val code: String, val nameEn: String, val nameBn: String?, val from: LocalDate, val to: LocalDate, val scope: List<Pair<String, Long>>, val products: List<Pair<String, Long>>,
    val offerIds: List<Long>, val limits: LimitSpec?,
)

private fun readLimits(o: JsonObject): LimitSpec? {
    val v = o["limits"] ?: return null
    if (v is JsonNull) return LimitSpec(null, null, null, null, null)
    val l = v as? JsonObject ?: adminBad("body.limits", "not_an_object")
    l.only(setOf("cap_kind", "cap_value", "cap_reset", "budget_mtk", "budget_qty_base"))
    fun num(k: String, max: Long): Long? = atElement("body.limits") { l.long(k, 1, max, nullable = true) }
    val kind = atElement("body.limits") { l.enum("cap_kind", CAP_KINDS, required = false, nullable = true) }
    val value = num("cap_value", MAX_MTK_PER_UNIT)
    val reset = atElement("body.limits") { l.enum("cap_reset", CAP_RESETS, required = false, nullable = true) }
    val bm = num("budget_mtk", MAX_MTK_PER_UNIT)
    val bq = num("budget_qty_base", MAX_QTY_BASE * 1000)
    if (kind == null && (value != null || reset != null)) adminBad("body.limits.cap_kind", "required")
    if (kind != null && kind != "once_per_outlet" && value == null) adminBad("body.limits.cap_value", "required")
    if (kind == "once_per_outlet" && value != null) adminBad("body.limits.cap_value", "not_applicable")
    return LimitSpec(kind, value, reset, bm, bq)
}

private fun readIds(o: JsonObject, k: String): List<Long>? {
    val v = o[k] ?: return null
    if (v !is JsonArray) adminBad("body.$k", "not_an_array")
    if (v.size > MAX_OFFERS_PER_CAMPAIGN) adminBad("body.$k", "out_of_range")
    val out = LinkedHashSet<Long>()
    v.forEachIndexed { i, e ->
        val n = (e as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()?.takeIf { it >= 1 } ?: adminBad("body.$k[$i]", "not_an_integer")
        if (!out.add(n)) adminBad("body.$k[$i]", "duplicate")
    }
    return out.sorted()
}

/** Reads the members present in [o] over [base] (null = a create: the required ones must be present). */
private fun readCampaign(o: JsonObject, base: CampaignSpec?): CampaignSpec {
    fun has(k: String) = o.containsKey(k)
    val code = if (has("code")) o.str("code", 1, 40, required = true)!!.also { if (!CODE_RE.matches(it)) adminBad("body.code", "pattern") } else base?.code ?: adminBad("body.code", "required")
    val nameEn = if (has("name_en")) o.str("name_en", 1, 200, required = true)!! else base?.nameEn ?: adminBad("body.name_en", "required")
    val nameBn = if (has("name_bn")) o.str("name_bn", 1, 200, required = false, nullable = true) else base?.nameBn
    val from = if (has("valid_from")) o.date("valid_from") ?: adminBad("body.valid_from", "required") else base?.from ?: adminBad("body.valid_from", "required")
    val to = if (has("valid_to")) o.date("valid_to") ?: adminBad("body.valid_to", "required") else base?.to ?: adminBad("body.valid_to", "required")
    if (to.isBefore(from)) adminBad("body.valid_to", "before_valid_from")
    val scope = if (has("scope")) o.pairs("scope", 200, "node_id", "node_type", CAMPAIGN_SCOPE_TYPES)!! else base?.scope ?: emptyList()
    val products = if (has("products")) o.pairs("products", 100, "product_id", "product_level", PRODUCT_LEVELS)!! else base?.products ?: emptyList()
    val offerIds = if (has("offer_ids")) readIds(o, "offer_ids")!! else base?.offerIds ?: emptyList()
    val limits = if (has("limits")) readLimits(o) else base?.limits
    return CampaignSpec(code, nameEn, nameBn, from, to, scope, products, offerIds, limits)
}

/** Canonical text of the SUPPLIED members of a request: a replay is told from a reused UUID by it. */
private fun cFingerprint(kind: String, id: Long?, o: JsonObject): String {
    val norm = JsonObject(
        o.filterKeys { it != "request_uuid" }.mapValues { (k, v) ->
            when {
                v is JsonArray && k in setOf("scope", "products", "offer_ids") -> JsonArray(v.sortedBy { ApprovalRules.canonical(it) })
                k == "change_reason" || k == "reason" -> JsonPrimitive((v as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim() ?: v.toString())
                else -> v
            }
        },
    )
    return ApprovalRules.sha256Hex("$kind|${id ?: 0}|" + ApprovalRules.canonical(norm))
}

private fun cReason(o: JsonObject, key: String): String {
    val t = o.str(key, 1, 2000, required = true)!!.trim()
    if (t.length < 10 || t.length > 500) adminBad("body.$key", "length")
    return t
}

// ------------------------------------------------------------------------------------------------ writing: shared steps

private fun lockUuid(h: Handle, uuid: UUID) { h.createQuery("SELECT pg_advisory_xact_lock(hashtext(:k))").bind("k", "campaign_req:$uuid").mapTo(String::class.java).findOne() }

private class StoredEvent(val campaignId: Long, val event: String, val fingerprint: String?, val toStatus: String, val resultRow: Int?)

private fun eventByUuid(h: Handle, uuid: UUID): StoredEvent? =
    h.createQuery("SELECT campaign_id, event, detail ->> 'request_fingerprint', to_status, result_row_version FROM app.campaign_event WHERE request_uuid = :u").bind("u", uuid)
        .map { rs, _ -> StoredEvent(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getObject(5) as Int?) }.findOne().orElse(null)

/** A replay answers the FIRST result: the status and the ETag the campaign had right after the first call. */
private fun firstResult(o: CampaignOut, e: StoredEvent): CampaignOut = if (e.resultRow == null) o else o.copy(status = e.toStatus, version = e.resultRow, phase = if (o.status == e.toStatus) o.phase else e.toStatus)

private fun insertEvent(
    h: Handle, campaignId: Long, event: String, from: String?, to: String, actorId: Long, reason: String, uuid: UUID?, rowVersion: Int, approvalRequestId: Long?, detail: JsonObject,
    fp: String?, today: LocalDate,
) {
    val full = if (fp != null) JsonObject(detail + ("request_fingerprint" to JsonPrimitive(fp))) else detail
    h.createUpdate(
        "INSERT INTO app.campaign_event (campaign_id, event, from_status, to_status, actor, reason, request_uuid, result_row_version, approval_request_id, detail, business_date) " +
            "VALUES (:c, :e, :f, :t, :a, :r, CAST(:u AS uuid), :rv, :ar, CAST(:d AS jsonb), :bd)",
    ).bind("c", campaignId).bind("e", event).bind("f", from).bind("t", to).bind("a", actorId).bind("r", reason).bind("u", uuid?.toString()).bind("rv", rowVersion).bind("ar", approvalRequestId)
        .bind("d", full.toString()).bind("bd", today).execute()
}

/** Moves the campaign row (status, version, who and when); returns the new row version. */
private fun bumpCampaign(h: Handle, id: Long, status: String?, actorId: Long): Int =
    h.createQuery("UPDATE app.campaign SET status = COALESCE(:s, status), version = version + 1, updated_by = :by, updated_at = now() WHERE id = :id RETURNING version")
        .bind("s", status).bind("by", actorId).bind("id", id).mapTo(Int::class.java).one()

private fun specOfCampaign(h: Handle, id: Long): CampaignSpec {
    val r = h.createQuery("SELECT code, name_en, name_bn, valid_from, valid_to FROM app.campaign WHERE id = :id").bind("id", id)
        .map { rs, _ -> arrayOf<Any?>(rs.getString(1), rs.getString(2), rs.getString(3), rs.getObject(4, LocalDate::class.java), rs.getObject(5, LocalDate::class.java)) }.one()
    val scope = h.createQuery("SELECT node_type, node_id FROM app.campaign_scope WHERE campaign_id = :c ORDER BY 1, 2").bind("c", id).map { rs, _ -> rs.getString(1) to rs.getLong(2) }.list()
    val products = h.createQuery("SELECT product_level, product_id FROM app.campaign_product WHERE campaign_id = :c ORDER BY 1, 2").bind("c", id).map { rs, _ -> rs.getString(1) to rs.getLong(2) }.list()
    val offers = h.createQuery("SELECT offer_id FROM app.campaign_offer WHERE campaign_id = :c AND released_at IS NULL ORDER BY offer_id").bind("c", id).mapTo(Long::class.java).list()
    val lim = h.createQuery("SELECT cap_kind, cap_value, cap_reset, budget_mtk, budget_qty_base FROM app.campaign_limit WHERE campaign_id = :c").bind("c", id)
        .map { rs, _ -> LimitSpec(rs.getString(1), rs.getObject(2) as Long?, rs.getString(3), rs.getObject(4) as Long?, rs.getObject(5) as Long?) }.findOne().orElse(null)
    return CampaignSpec(r[0] as String, r[1] as String, r[2] as String?, r[3] as LocalDate, r[4] as LocalDate, scope, products, offers, lim)
}

private fun specJson(s: CampaignSpec): JsonObject = buildJsonObject {
    put("code", s.code); put("name_en", s.nameEn); put("name_bn", s.nameBn); put("valid_from", s.from.toString()); put("valid_to", s.to.toString())
    put("scope", buildJsonArray { s.scope.forEach { add(buildJsonObject { put("node_type", it.first); put("node_id", it.second) }) } })
    put("products", buildJsonArray { s.products.forEach { add(buildJsonObject { put("product_level", it.first); put("product_id", it.second) }) } })
    put("offer_ids", buildJsonArray { s.offerIds.forEach { add(JsonPrimitive(it)) } })
    s.limits?.let { l -> put("limits", buildJsonObject { put("cap_kind", l.capKind); put("cap_value", l.capValue); put("cap_reset", l.capReset); put("budget_mtk", l.budgetMtk); put("budget_qty_base", l.budgetQtyBase); put("enforced", false) }) }
}

/** The node and product references of a campaign must exist (the same check the offers make for theirs). */
private fun campaignRefsExist(h: Handle, s: CampaignSpec) {
    s.scope.forEachIndexed { i, (type, id) ->
        val table = when (type) { "wing" -> "app.wing"; "division" -> "app.division"; "territory" -> "app.territory"; "zone" -> "app.zone"; "route" -> "app.route"; else -> "app.sub_channel" }
        if (!h.exists("SELECT 1 FROM $table WHERE id = :i", id)) adminBad("body.scope[$i]", "not_found")
    }
    s.products.forEachIndexed { i, (level, id) ->
        val ok = if (level == "sku") h.exists("SELECT 1 FROM app.sku WHERE id = :i", id) else h.exists("SELECT 1 FROM app.product_node WHERE id = :i AND level = '$level'", id)
        if (!ok) adminBad("body.products[$i]", "not_found")
    }
}

private fun saveLimits(h: Handle, id: Long, l: LimitSpec, actor: AronPrincipal) {
    h.createUpdate(
        "INSERT INTO app.campaign_limit (campaign_id, cap_kind, cap_value, cap_reset, budget_mtk, budget_qty_base, enforced, updated_by) VALUES (:c, :k, :v, :r, :bm, :bq, false, :by) " +
            "ON CONFLICT (campaign_id) DO UPDATE SET cap_kind = EXCLUDED.cap_kind, cap_value = EXCLUDED.cap_value, cap_reset = EXCLUDED.cap_reset, budget_mtk = EXCLUDED.budget_mtk, " +
            "budget_qty_base = EXCLUDED.budget_qty_base, enforced = false, updated_by = EXCLUDED.updated_by, updated_at = now()",
    ).bind("c", id).bind("k", l.capKind).bind("v", l.capValue).bind("r", l.capReset).bind("bm", l.budgetMtk).bind("bq", l.budgetQtyBase).bind("by", actor.userId).execute()
}

private fun writeSets(h: Handle, id: Long, s: CampaignSpec) {
    h.createUpdate("DELETE FROM app.campaign_scope WHERE campaign_id = :c").bind("c", id).execute()
    h.createUpdate("DELETE FROM app.campaign_product WHERE campaign_id = :c").bind("c", id).execute()
    s.scope.forEach { (t, n) -> h.createUpdate("INSERT INTO app.campaign_scope (campaign_id, node_type, node_id) VALUES (:c, :t, :n)").bind("c", id).bind("t", t).bind("n", n).execute() }
    s.products.forEach { (l, n) -> h.createUpdate("INSERT INTO app.campaign_product (campaign_id, product_level, product_id) VALUES (:c, :l, :n)").bind("c", id).bind("l", l).bind("n", n).execute() }
}

/** Replaces the open members by [ids]: a removed offer leaves the campaign, an added one joins it. */
private fun writeMembers(h: Handle, id: Long, ids: List<Long>, actor: AronPrincipal) {
    h.createUpdate("UPDATE app.campaign_offer SET released_at = now() WHERE campaign_id = :c AND released_at IS NULL AND offer_id <> ALL(:o)").bind("c", id).bindArray("o", Long::class.javaObjectType, ids).execute()
    ids.forEach { oid ->
        h.createUpdate(
            "INSERT INTO app.campaign_offer (campaign_id, offer_id, added_by) VALUES (:c, :o, :by) ON CONFLICT (campaign_id, offer_id) DO UPDATE SET released_at = NULL " +
                "WHERE app.campaign_offer.released_at IS NOT NULL",
        ).bind("c", id).bind("o", oid).bind("by", actor.userId).execute()
    }
}

// ------------------------------------------------------------------------------------------------ writing: composition rules

/** Route and zone tokens (`r:<id>`, `z:<id>`) a set of geography nodes covers: a node of a higher level covers every zone and route under it, a route only itself. */
private fun geoTokens(h: Handle, nodes: Collection<Pair<String, Long>>): Set<String> {
    fun ids(t: String) = nodes.filter { it.first == t }.map { it.second }
    if (nodes.none { it.first in GEO_TYPES }) return emptySet()
    val w = ids("wing"); val dv = ids("division"); val tr = ids("territory"); val z = ids("zone"); val r = ids("route")
    val zones = h.createQuery(
        "SELECT z.id FROM app.zone z JOIN app.territory t ON t.id = z.territory_id JOIN app.division d ON d.id = t.division_id " +
            "WHERE d.wing_id = ANY(:w) OR t.division_id = ANY(:dv) OR z.territory_id = ANY(:tr) OR z.id = ANY(:z)",
    ).bindArray("w", Long::class.javaObjectType, w).bindArray("dv", Long::class.javaObjectType, dv).bindArray("tr", Long::class.javaObjectType, tr).bindArray("z", Long::class.javaObjectType, z).mapTo(Long::class.java).list()
    val routes = h.createQuery(
        "SELECT r.id FROM app.route r JOIN app.zone z ON z.id = r.zone_id JOIN app.territory t ON t.id = z.territory_id JOIN app.division d ON d.id = t.division_id " +
            "WHERE d.wing_id = ANY(:w) OR t.division_id = ANY(:dv) OR z.territory_id = ANY(:tr) OR z.id = ANY(:z) OR r.id = ANY(:r)",
    ).bindArray("w", Long::class.javaObjectType, w).bindArray("dv", Long::class.javaObjectType, dv).bindArray("tr", Long::class.javaObjectType, tr).bindArray("z", Long::class.javaObjectType, z)
        .bindArray("r", Long::class.javaObjectType, r).mapTo(Long::class.java).list()
    return zones.map { "z:$it" }.toSet() + routes.map { "r:$it" }.toSet()
}

/** The zones (app.zone ids) a campaign's geography nodes concern, for the approval scope rule; a route counts as its zone. Empty = national. */
private fun zonesOfScope(h: Handle, nodes: Collection<Pair<String, Long>>): Set<Long> {
    val tokens = geoTokens(h, nodes)
    val routeIds = tokens.filter { it.startsWith("r:") }.map { it.substring(2).toLong() }
    val zoneIds = tokens.filter { it.startsWith("z:") }.map { it.substring(2).toLong() }.toMutableSet()
    if (routeIds.isNotEmpty()) zoneIds += h.createQuery("SELECT DISTINCT zone_id FROM app.route WHERE id = ANY(:r)").bindArray("r", Long::class.javaObjectType, routeIds).mapTo(Long::class.java).list()
    return zoneIds
}

/** Every SKU a set of product references covers (a category, brand or variant covers its SKUs). */
private fun skuSet(h: Handle, refs: Collection<Pair<String, Long>>): Set<Long> {
    if (refs.isEmpty()) return emptySet()
    fun ids(l: String) = refs.filter { it.first == l }.map { it.second }
    return h.createQuery(
        "SELECT s.id FROM app.sku s JOIN app.product_node v ON v.id = s.variant_id JOIN app.product_node b ON b.id = v.parent_id JOIN app.product_node sg ON sg.id = b.parent_id " +
            "WHERE s.id = ANY(:s) OR v.id = ANY(:v) OR b.id = ANY(:b) OR sg.parent_id = ANY(:c)",
    ).bindArray("s", Long::class.javaObjectType, ids("sku")).bindArray("v", Long::class.javaObjectType, ids("variant")).bindArray("b", Long::class.javaObjectType, ids("brand"))
        .bindArray("c", Long::class.javaObjectType, ids("category")).mapTo(Long::class.java).set()
}

/**
 * The member offers of a campaign judged against its period, scope, sub-channels and products. Every refusal names the offer (`<pointer>[i]`) and a stable code:
 * `offer_not_found`, `offer_not_draft` (an offer that is already active or ended cannot join), `offer_in_another_campaign`, `offer_outside_campaign_period|scope|channel|products`.
 * With [publish] also: the campaign and each offer must not be over (`campaign_period_past`, `offer_period_past`), there is at least one offer (`no_offers`) and the free goods
 * of a same-SKU offer are a qualifying SKU (the rule an offer is activated under).
 */
/**
 * Locks the member offers (ascending id, so two campaigns cannot deadlock) BEFORE anything judges them. An offer edit or status move in flight finishes first, so the campaign
 * reads the committed state (its newest version, its status, its makers) and the offer side, which reads the campaign membership after taking its own lock, sees the committed membership.
 */
private fun lockMemberOffers(h: Handle, offerIds: List<Long>, pointer: String) {
    offerIds.withIndex().sortedBy { it.value }.distinctBy { it.value }.forEach { (i, oid) -> loadOffer(h, oid, lock = true) ?: adminBad("$pointer[$i]", "offer_not_found") }
}

private fun checkMembers(h: Handle, campaignId: Long?, s: CampaignSpec, pointer: String, publish: Boolean, today: LocalDate) {
    if (publish) {
        if (s.offerIds.isEmpty()) adminBad(pointer, "no_offers")
        if (s.to.isBefore(today)) adminBad("body.valid_to", "campaign_period_past")
    }
    lockMemberOffers(h, s.offerIds, pointer)
    val cGeo = geoTokens(h, s.scope)
    val cSub = s.scope.filter { it.first == "sub_channel" }.map { it.second }.toSet()
    val cSkus = skuSet(h, s.products)
    s.offerIds.forEachIndexed { i, oid ->
        val at = "$pointer[$i]"
        val o = loadOffer(h, oid) ?: adminBad(at, "offer_not_found")
        if (o.status != "draft") adminBad(at, "offer_not_draft")
        h.createQuery("SELECT campaign_id FROM app.campaign_offer WHERE offer_id = :o AND released_at IS NULL AND campaign_id <> :c").bind("o", oid).bind("c", campaignId ?: -1L)
            .mapTo(Long::class.java).findOne().orElse(null)?.let { adminBad(at, "offer_in_another_campaign") }
        val from = LocalDate.parse(o.valid_from); val to = LocalDate.parse(o.valid_to)
        if (from.isBefore(s.from) || to.isAfter(s.to)) adminBad(at, "offer_outside_campaign_period")
        if (publish && to.isBefore(today)) adminBad(at, "offer_period_past")
        val oScope = o.scope.map { it.node_type to it.node_id }
        if (cGeo.isNotEmpty()) {
            val oGeo = geoTokens(h, oScope)
            if (oGeo.isEmpty() || !cGeo.containsAll(oGeo)) adminBad(at, "offer_outside_campaign_scope")
        }
        if (cSub.isNotEmpty()) {
            val oSub = oScope.filter { it.first == "sub_channel" }.map { it.second }.toSet()
            if (oSub.isEmpty() || !cSub.containsAll(oSub)) adminBad(at, "offer_outside_campaign_channel")
        }
        if (s.products.isNotEmpty()) {
            val all = o.qualifying.isEmpty() && o.combo.isEmpty()
            val oSkus = skuSet(h, o.qualifying.map { it.product_level to it.product_id }) + o.combo.map { it.sku_id } + listOfNotNull(o.reward_sku_id)
            if (all || !cSkus.containsAll(oSkus)) adminBad(at, "offer_outside_campaign_products")
        }
        if (publish && o.offer_type == "free_qty" && !o.cross_sku && o.combo.isEmpty() && o.reward_sku_id != null && !rewardQualifies(h, o.reward_sku_id, o.qualifying.map { it.product_level to it.product_id }))
            adminBad(at, REWARD_NOT_QUALIFYING)
    }
}

// ------------------------------------------------------------------------------------------------ writing: offers move with their campaign

/** Moves one member offer draft -> active or active -> inactive in the SAME transaction as its campaign, on the append-only trail of the offers (so reports, the audit and the re-check read it like any other move). */
private fun moveOffer(h: Handle, offerId: Long, from: String, to: String, actor: AronPrincipal?, actorId: Long, reason: String, uuid: UUID, requestId: String?, campaignCode: String) {
    val version = h.createQuery("UPDATE app.offer SET status = :t, updated_by = :by WHERE id = :o AND status = :f RETURNING version").bind("t", to).bind("by", actorId).bind("o", offerId).bind("f", from)
        .mapTo(Int::class.java).findOne().orElse(null) ?: throw ApiProblem(ProblemCode.ERR_CONFLICT, "offer $offerId is no longer $from", errors = listOf(FieldError("offers", "offer_not_$from")))
    h.createUpdate("INSERT INTO app.offer_status_change (offer_id, from_status, to_status, request_uuid, reason, actor, result_row_version) VALUES (:o, :f, :t, :u, :r, :a, :rr)")
        .bind("o", offerId).bind("f", from).bind("t", to).bind("u", uuid).bind("r", reason).bind("a", actorId).bind("rr", version).execute()
    AuditWriter.write(
        h, actor, "offer", offerId.toString(), if (to == "active") "activate" else "end", auditObj("status" to from),
        auditObj("status" to to, "request_uuid" to uuid.toString(), "campaign" to campaignCode, "checker" to actorId), reason, requestId,
    )
}

private fun offerMoveUuid(campaignId: Long, offerId: Long, key: String, step: String): UUID = UUID.nameUUIDFromBytes("campaign:$campaignId:$step:$offerId:$key".toByteArray())

/** The users who made a campaign: its creator, whoever created, edited or cloned it, and the makers of each member offer. Maker is not checker. */
private fun campaignMakers(h: Handle, id: Long): Set<Long> {
    val own = h.createQuery("SELECT created_by FROM app.campaign WHERE id = :c UNION SELECT actor FROM app.campaign_event WHERE campaign_id = :c AND event IN ('create', 'edit', 'clone')").bind("c", id).mapTo(Long::class.java).set()
    val offers = h.createQuery("SELECT offer_id FROM app.campaign_offer WHERE campaign_id = :c AND released_at IS NULL").bind("c", id).mapTo(Long::class.java).list().flatMap { makersOf(h, it) }
    return own + offers
}

/**
 * Publishes the campaign: its draft offers become active (each on the offers' own trail), the campaign becomes `approved` (scheduled when it starts later) and one event records it.
 * Runs inside the caller's transaction: under the direct policy the submit call, under maker_checker the decide transaction of the final approval (so a failure rolls the approval back).
 * Returns the new row version.
 */
private fun publishCampaign(h: Handle, id: Long, actor: AronPrincipal, today: LocalDate, event: String, approvalRequestId: Long?, uuid: UUID?, reason: String, requestId: String?, expectFrom: String, fp: String?): Int {
    val cur = loadCampaign(h, id, today, lock = true) ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "no campaign with this id")
    if (cur.status != expectFrom) throw ApiProblem(ProblemCode.ERR_REQUEST_STATE, "a ${cur.status} campaign cannot be published (expected $expectFrom)")
    val spec = specOfCampaign(h, id)
    checkMembers(h, id, spec, "offers", true, today)
    val key = (approvalRequestId?.toString() ?: uuid?.toString() ?: "direct")
    spec.offerIds.forEach { oid -> moveOffer(h, oid, "draft", "active", actor, actor.userId, reason, offerMoveUuid(id, oid, key, "publish"), requestId, cur.code) }
    val version = bumpCampaign(h, id, "approved", actor.userId)
    insertEvent(h, id, event, expectFrom, "approved", actor.userId, reason, uuid, version, approvalRequestId, auditObj("offers" to JsonArray(spec.offerIds.map { JsonPrimitive(it) }), "valid_from" to cur.valid_from, "valid_to" to cur.valid_to), fp, today)
    AuditWriter.write(h, actor, "campaign", id.toString(), event, auditObj("status" to expectFrom), auditObj("status" to "approved", "offers" to spec.offerIds.size, "approval_request_id" to approvalRequestId), reason, requestId)
    return version
}

// ------------------------------------------------------------------------------------------------ writing: handlers

private suspend fun createCampaign(call: ApplicationCall, d: AdminCampaignsDeps): CampaignOut {
    val p = call.campaignPrincipal(write = true)
    val o = call.bodyObject()
    o.only(CAMPAIGN_MEMBERS + setOf("request_uuid", "change_reason"))
    val uuid = requestUuid(o)
    val reason = cReason(o, "change_reason")
    val spec = readCampaign(o, null)
    val fp = cFingerprint("create", null, o)
    val today = businessToday(d.clock)
    return mapDb {
        d.db.jdbi.inTransaction<CampaignOut, Exception> { h ->
            lockUuid(h, uuid)
            eventByUuid(h, uuid)?.let { e ->
                if (e.event != "create" || e.fingerprint != fp) throw conflict("request_uuid already used for a different call")
                return@inTransaction firstResult(loadCampaign(h, e.campaignId, today, me = p.userId)!!, e)
            }
            if (h.createQuery("SELECT 1 FROM app.campaign WHERE code = :c").bind("c", spec.code).mapTo(Int::class.java).findOne().isPresent)
                throw ApiProblem(ProblemCode.ERR_MASTER_DUPLICATE_CODE, "a campaign with this code already exists", errors = listOf(FieldError("body.code", "duplicate")))
            campaignRefsExist(h, spec)
            checkMembers(h, null, spec, "body.offer_ids", false, today)
            val id = h.createQuery("INSERT INTO app.campaign (code, name_en, name_bn, valid_from, valid_to, created_by, updated_by) VALUES (:c, :ne, :nb, :vf, :vt, :by, :by) RETURNING id")
                .bind("c", spec.code).bind("ne", spec.nameEn).bind("nb", spec.nameBn).bind("vf", spec.from).bind("vt", spec.to).bind("by", p.userId).mapTo(Long::class.java).one()
            writeSets(h, id, spec)
            spec.limits?.let { saveLimits(h, id, it, p) }
            writeMembers(h, id, spec.offerIds, p)
            insertEvent(h, id, "create", null, "draft", p.userId, reason, uuid, 1, null, auditObj("offers" to spec.offerIds.size), fp, today)
            AuditWriter.write(h, p, "campaign", id.toString(), "create", null, JsonObject(specJson(spec) + ("status" to JsonPrimitive("draft"))), reason, call.requestId)
            loadCampaign(h, id, today, me = p.userId)!!
        }
    }
}

private suspend fun updateCampaign(call: ApplicationCall, d: AdminCampaignsDeps): CampaignOut {
    val p = call.campaignPrincipal(write = true)
    val id = call.pathId()
    val ifMatch = call.ifMatch()
    val o = call.bodyObject()
    o.only(CAMPAIGN_MEMBERS + setOf("request_uuid", "change_reason"))
    val uuid = requestUuid(o)
    val reason = cReason(o, "change_reason")
    if (o.keys.none { it in CAMPAIGN_MEMBERS }) adminBad("body", "no_change")
    val fp = cFingerprint("patch", id, o)
    val today = businessToday(d.clock)
    return mapDb {
        d.db.jdbi.inTransaction<CampaignOut, Exception> { h ->
            lockUuid(h, uuid)
            eventByUuid(h, uuid)?.let { e ->
                if (e.event != "edit" || e.fingerprint != fp || e.campaignId != id) throw conflict("request_uuid already used for a different call")
                return@inTransaction firstResult(loadCampaign(h, id, today, me = p.userId)!!, e)
            }
            val cur = loadCampaign(h, id, today, lock = true) ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "no campaign with this id")
            if (cur.status != "draft") throw ApiProblem(ProblemCode.ERR_REQUEST_STATE, "only a draft campaign can change; this one is ${cur.status}", errors = listOf(FieldError("path.id", CAMPAIGN_NOT_DRAFT)))
            if (cur.version != ifMatch) preconditionFailed(cur.version)
            val before = specOfCampaign(h, id)
            val spec = readCampaign(o, before)
            if (specJson(spec) == specJson(before)) adminBad("body", "no_change")
            if (spec.code != before.code && h.createQuery("SELECT 1 FROM app.campaign WHERE code = :c").bind("c", spec.code).mapTo(Int::class.java).findOne().isPresent)
                throw ApiProblem(ProblemCode.ERR_MASTER_DUPLICATE_CODE, "a campaign with this code already exists", errors = listOf(FieldError("body.code", "duplicate")))
            campaignRefsExist(h, spec)
            checkMembers(h, id, spec, "body.offer_ids", false, today)
            h.createUpdate("UPDATE app.campaign SET code = :c, name_en = :ne, name_bn = :nb, valid_from = :vf, valid_to = :vt WHERE id = :id")
                .bind("c", spec.code).bind("ne", spec.nameEn).bind("nb", spec.nameBn).bind("vf", spec.from).bind("vt", spec.to).bind("id", id).execute()
            writeSets(h, id, spec)
            spec.limits?.let { saveLimits(h, id, it, p) }
            writeMembers(h, id, spec.offerIds, p)
            val version = bumpCampaign(h, id, null, p.userId)
            insertEvent(h, id, "edit", "draft", "draft", p.userId, reason, uuid, version, null, auditObj("offers" to spec.offerIds.size), fp, today)
            AuditWriter.write(h, p, "campaign", id.toString(), "edit", specJson(before), JsonObject(specJson(spec) + ("request_uuid" to JsonPrimitive(uuid.toString()))), reason, call.requestId)
            loadCampaign(h, id, today, me = p.userId)!!
        }
    }
}

/** The payload an approval request holds: what the final approval publishes, with each member offer's version, so a change of any of them before the decision refuses it. */
private fun publishPayload(h: Handle, id: Long, version: Int, spec: CampaignSpec): JsonObject = buildJsonObject {
    put("campaign_id", id); put("campaign_code", spec.code); put("campaign_version", version); put("valid_from", spec.from.toString()); put("valid_to", spec.to.toString())
    put("offers", buildJsonArray {
        spec.offerIds.forEach { oid ->
            val vid = h.createQuery("SELECT current_version_id FROM app.offer WHERE id = :o").bind("o", oid).mapTo(Long::class.java).one()
            add(buildJsonObject { put("offer_id", oid); put("offer_version_id", vid) })
        }
    })
}

private suspend fun submitCampaign(call: ApplicationCall, d: AdminCampaignsDeps): CampaignOut {
    val p = call.campaignPrincipal(write = true)
    val id = call.pathId()
    val o = call.bodyObject()
    o.only(setOf("request_uuid", "reason"))
    val uuid = requestUuid(o)
    val reason = cReason(o, "reason")
    val ifMatchGiven: Int? = call.request.headers["If-Match"]?.let { call.ifMatch() }
    val fp = cFingerprint("submit", id, o)
    val today = businessToday(d.clock)
    var refused: ApiProblem? = null
    val out = mapDb {
        refused = null
        d.db.jdbi.inTransaction<CampaignOut, Exception> { h ->
            lockUuid(h, uuid)
            eventByUuid(h, uuid)?.let { e ->
                if ((e.event != "submit" && e.event != "publish") || e.fingerprint != fp || e.campaignId != id) throw conflict("request_uuid already used for a different call")
                return@inTransaction firstResult(loadCampaign(h, id, today, me = p.userId)!!, e)
            }
            val cur = loadCampaign(h, id, today, lock = true) ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "no campaign with this id")
            ifMatchGiven?.let { if (it != cur.version) preconditionFailed(cur.version) }
            if (cur.status != "draft") throw ApiProblem(ProblemCode.ERR_REQUEST_STATE, "only a draft campaign can be submitted; this one is ${cur.status}", errors = listOf(FieldError("path.id", CAMPAIGN_NOT_DRAFT)))
            val spec = specOfCampaign(h, id)
            checkMembers(h, id, spec, "offers", true, today)
            val approvals = d.approvals
            if (approvals != null && approvals.requiresApproval(h, CAMPAIGN_SUBJECT)) {
                val sub = approvals.submit(h, p, SubmitInput(uuid, CAMPAIGN_SUBJECT, id.toString(), cur.version, publishPayload(h, id, cur.version, spec), reason, null), call.requestId) as SubmitOutcome.Submitted
                val version = bumpCampaign(h, id, "pending", p.userId)
                insertEvent(h, id, "submit", "draft", "pending", p.userId, reason, uuid, version, sub.request.id, auditObj("offers" to spec.offerIds.size, "levels_required" to sub.request.levelsRequired), fp, today)
                AuditWriter.write(h, p, "campaign", id.toString(), "submit", auditObj("status" to "draft"), auditObj("status" to "pending", "approval_request_id" to sub.request.id), reason, call.requestId)
                return@inTransaction loadCampaign(h, id, today, me = p.userId)!!
            }
            // The default (direct) policy: publishing is the owner's decision, as activating an offer is today (SUPERADMIN only), and maker is not checker.
            if (p.role != Role.SUPERADMIN) throw forbidden("only a SUPERADMIN publishes a campaign while no approval policy is set for it")
            val makers = campaignMakers(h, id)
            if (p.userId in makers) {
                AuditWriter.write(
                    h, p, "campaign", id.toString(), "publish_refused", auditObj("status" to cur.status),
                    auditObj("status" to cur.status, "refused" to MAKER_IS_CHECKER, "request_uuid" to uuid.toString(), "makers" to JsonArray(makers.sorted().map { JsonPrimitive(it) })), reason, call.requestId,
                )
                refused = ApiProblem(ProblemCode.ERR_FORBIDDEN, "the user who created or edited this campaign or its offers cannot publish it", errors = listOf(FieldError("body.reason", MAKER_IS_CHECKER, MAKER_IS_CHECKER_MSG)))
                return@inTransaction cur
            }
            publishCampaign(h, id, p, today, "publish", null, uuid, reason, call.requestId, "draft", fp)
            loadCampaign(h, id, today, me = p.userId)!!
        }
    }
    refused?.let { throw it }
    return out
}

/** pause (approved -> paused), resume (paused -> approved), end (approved or paused -> ended with its offers; a draft is discarded). Each with a reason, idempotent by request_uuid. */
private suspend fun transition(call: ApplicationCall, d: AdminCampaignsDeps, kind: String): CampaignOut {
    val p = call.campaignPrincipal(write = true)
    val id = call.pathId()
    val o = call.bodyObject()
    o.only(setOf("request_uuid", "reason"))
    val uuid = requestUuid(o)
    val reason = cReason(o, "reason")
    val ifMatchGiven: Int? = call.request.headers["If-Match"]?.let { call.ifMatch() }
    val fp = cFingerprint(kind, id, o)
    val today = businessToday(d.clock)
    return mapDb {
        d.db.jdbi.inTransaction<CampaignOut, Exception> { h ->
            lockUuid(h, uuid)
            eventByUuid(h, uuid)?.let { e ->
                if (e.event !in setOf("pause", "resume", "end", "discard") || e.fingerprint != fp || e.campaignId != id) throw conflict("request_uuid already used for a different call")
                return@inTransaction firstResult(loadCampaign(h, id, today, me = p.userId)!!, e)
            }
            val cur = loadCampaign(h, id, today, lock = true) ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "no campaign with this id")
            ifMatchGiven?.let { if (it != cur.version) preconditionFailed(cur.version) }
            val from = cur.status
            val (event, to) = when {
                kind == "pause" && from == "approved" -> "pause" to "paused"
                kind == "resume" && from == "paused" -> "resume" to "approved"
                kind == "end" && (from == "approved" || from == "paused") -> "end" to "ended"
                kind == "end" && from == "draft" -> "discard" to "ended"
                else -> throw ApiProblem(ProblemCode.ERR_REQUEST_STATE, "a $from campaign cannot be ${if (kind == "end") "ended" else kind + "d"}", errors = listOf(FieldError("path.id", "campaign_state")))
            }
            if ((kind == "pause" || kind == "resume") && LocalDate.parse(cur.valid_to).isBefore(today))
                throw ApiProblem(ProblemCode.ERR_REQUEST_STATE, "the campaign period is over (${cur.valid_to})", errors = listOf(FieldError("path.id", "campaign_period_past")))
            val moved = mutableListOf<Long>()
            when (event) {
                "pause" -> h.createUpdate("INSERT INTO app.campaign_pause (campaign_id, paused_on) VALUES (:c, :d)").bind("c", id).bind("d", today).execute()
                "resume" -> h.createUpdate("UPDATE app.campaign_pause SET resumed_on = :d WHERE campaign_id = :c AND resumed_on IS NULL").bind("c", id).bind("d", today).execute()
                else -> {
                    h.createUpdate("UPDATE app.campaign_pause SET resumed_on = :d WHERE campaign_id = :c AND resumed_on IS NULL").bind("c", id).bind("d", today).execute()
                    cur.offers.forEach { off ->
                        if (off.status == "active" && from != "draft") { moveOffer(h, off.offer_id, "active", "inactive", p, p.userId, reason, offerMoveUuid(id, off.offer_id, uuid.toString(), "end"), call.requestId, cur.code); moved += off.offer_id }
                        else if (off.status == "draft" || from == "draft") h.createUpdate("UPDATE app.campaign_offer SET released_at = now() WHERE campaign_id = :c AND offer_id = :o AND released_at IS NULL").bind("c", id).bind("o", off.offer_id).execute()
                    }
                }
            }
            val version = bumpCampaign(h, id, to, p.userId)
            insertEvent(h, id, event, from, to, p.userId, reason, uuid, version, null, auditObj("offers_ended" to JsonArray(moved.map { JsonPrimitive(it) })), fp, today)
            AuditWriter.write(h, p, "campaign", id.toString(), event, auditObj("status" to from), auditObj("status" to to, "offers_ended" to moved.size), reason, call.requestId)
            loadCampaign(h, id, today, me = p.userId)!!
        }
    }
}

/**
 * Clones a campaign into a NEW draft: the header with a new code and period, the scope, the products, the cap fields, and a copy of every member offer as a new draft offer
 * (code `<new code>-<n>`, version 1, no ids kept) with its dates moved by the same number of days as the period and kept inside the new period. Nothing of the source changes.
 */
private suspend fun cloneCampaign(call: ApplicationCall, d: AdminCampaignsDeps): CampaignOut {
    val p = call.campaignPrincipal(write = true)
    val srcId = call.pathId()
    val o = call.bodyObject()
    o.only(setOf("request_uuid", "reason", "code", "name_en", "name_bn", "valid_from", "valid_to"))
    val uuid = requestUuid(o)
    val reason = cReason(o, "reason")
    val code = o.str("code", 1, 34, required = true)!!.also { if (!CODE_RE.matches(it)) adminBad("body.code", "pattern") }
    val from = o.date("valid_from") ?: adminBad("body.valid_from", "required")
    val to = o.date("valid_to") ?: adminBad("body.valid_to", "required")
    if (to.isBefore(from)) adminBad("body.valid_to", "before_valid_from")
    val fp = cFingerprint("clone", srcId, o)
    val today = businessToday(d.clock)
    return mapDb {
        d.db.jdbi.inTransaction<CampaignOut, Exception> { h ->
            lockUuid(h, uuid)
            eventByUuid(h, uuid)?.let { e ->
                if (e.event != "clone" || e.fingerprint != fp) throw conflict("request_uuid already used for a different call")
                return@inTransaction firstResult(loadCampaign(h, e.campaignId, today, me = p.userId)!!, e)
            }
            val src = loadCampaign(h, srcId, today, lock = false) ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "no campaign with this id")
            val nameEn = if (o.containsKey("name_en")) o.str("name_en", 1, 200, required = true)!! else src.name_en
            val nameBn = if (o.containsKey("name_bn")) o.str("name_bn", 1, 200, required = false, nullable = true) else src.name_bn
            val names = (1..src.offers.size).map { "$code-$it" }
            if (h.createQuery("SELECT 1 FROM app.campaign WHERE code = :c").bind("c", code).mapTo(Int::class.java).findOne().isPresent)
                throw ApiProblem(ProblemCode.ERR_MASTER_DUPLICATE_CODE, "a campaign with this code already exists", errors = listOf(FieldError("body.code", "duplicate")))
            if (names.isNotEmpty() && h.createQuery("SELECT 1 FROM app.offer WHERE code = ANY(:c) LIMIT 1").bindArray("c", String::class.java, names).mapTo(Int::class.java).findOne().isPresent)
                throw ApiProblem(ProblemCode.ERR_MASTER_DUPLICATE_CODE, "an offer code of the clone already exists", errors = listOf(FieldError("body.code", "duplicate")))
            val srcFrom = LocalDate.parse(src.valid_from)
            val delta = java.time.temporal.ChronoUnit.DAYS.between(srcFrom, from)
            val newId = h.createQuery("INSERT INTO app.campaign (code, name_en, name_bn, valid_from, valid_to, cloned_from, created_by, updated_by) VALUES (:c, :ne, :nb, :vf, :vt, :src, :by, :by) RETURNING id")
                .bind("c", code).bind("ne", nameEn).bind("nb", nameBn).bind("vf", from).bind("vt", to).bind("src", srcId).bind("by", p.userId).mapTo(Long::class.java).one()
            val spec0 = specOfCampaign(h, srcId)
            writeSets(h, newId, CampaignSpec(code, nameEn, nameBn, from, to, spec0.scope, spec0.products, emptyList(), null))
            spec0.limits?.let { saveLimits(h, newId, it, p) }
            val newOffers = ArrayList<Long>()
            src.offers.forEachIndexed { i, so ->
                val srcOffer = loadOffer(h, so.offer_id) ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "offer ${so.offer_id}")
                val s = specOf(srcOffer)
                val f = maxOf(from, s.from.plusDays(delta)); val t = minOf(to, s.to.plusDays(delta))
                if (f.isAfter(t)) adminBad("body.valid_from", "clone_period_too_short")
                val spec = s.copy(from = f, to = t)
                refsExist(h, spec)
                val oid = h.createQuery("INSERT INTO app.offer (code, group_code, status, created_by, updated_by) VALUES (:c, :g, 'draft', :by, :by) RETURNING id")
                    .bind("c", names[i]).bind("g", srcOffer.group_code).bind("by", p.userId).mapTo(Long::class.java).one()
                val vid = insertVersion(h, oid, 1, spec, "Cloned from offer ${srcOffer.code} of campaign ${src.code}", offerMoveUuid(newId, oid, uuid.toString(), "clone"), "clone:$uuid", p, resultRow = 2)
                h.createUpdate("UPDATE app.offer SET current_version_id = :v WHERE id = :o").bind("v", vid).bind("o", oid).execute()
                AuditWriter.write(h, p, "offer", oid.toString(), "create", null, JsonObject(specJson(spec) + ("code" to JsonPrimitive(names[i])) + ("status" to JsonPrimitive("draft"))), "Cloned from offer ${srcOffer.code}", call.requestId)
                newOffers += oid
            }
            writeMembers(h, newId, newOffers, p)
            val full = specOfCampaign(h, newId)
            checkMembers(h, newId, full, "offers", false, today)
            insertEvent(h, newId, "clone", null, "draft", p.userId, reason, uuid, 1, null, auditObj("cloned_from" to srcId, "offers" to newOffers.size), fp, today)
            AuditWriter.write(h, p, "campaign", newId.toString(), "clone", null, JsonObject(specJson(full) + ("cloned_from" to JsonPrimitive(srcId))), reason, call.requestId)
            loadCampaign(h, newId, today, me = p.userId)!!
        }
    }
}

// ------------------------------------------------------------------------------------------------ the approval subject

/**
 * The approval subject of a campaign publication (D-PROMO-PORTAL-02): the request holds the campaign and the version of each member offer; the final approval runs
 * [publishCampaign] in the same transaction (the member offers become active, the campaign `approved`); a rejection, a withdrawal, an expiry or a superseding request
 * returns the campaign to `draft`. A change of any member offer after the submit (it is frozen while the campaign is pending, but the check is made anyway) refuses the decision.
 */
class CampaignPublishSubject(private val clock: AronClock = AronClock.SYSTEM) : ApprovalSubject {
    override val type: String = CAMPAIGN_SUBJECT

    private fun idOf(subjectId: String): Long = subjectId.toLongOrNull()?.takeIf { it >= 1 } ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "invalid subject_id", errors = listOf(FieldError("body.subject_id", "invalid_value")))

    override fun summarize(h: Handle, subjectId: String, payload: JsonElement?): JsonObject {
        val id = idOf(subjectId)
        val s = specOfCampaign(h, id)
        return buildJsonObject {
            put("code", s.code); put("name_en", s.nameEn); put("valid_from", s.from.toString()); put("valid_to", s.to.toString())
            put("offers", s.offerIds.size); put("scope_nodes", s.scope.size); put("product_refs", s.products.size)
        }
    }

    override fun scopeZones(h: Handle, subjectId: String, payload: JsonElement?): Set<Long> = zonesOfScope(h, specOfCampaign(h, idOf(subjectId)).scope)

    override fun validateAtDecide(h: Handle, request: ApprovalRequestView) {
        val id = idOf(request.subjectId)
        val status = h.createQuery("SELECT status FROM app.campaign WHERE id = :c FOR UPDATE").bind("c", id).mapTo(String::class.java).findOne().orElse(null)
            ?: throw ApiProblem(ProblemCode.ERR_CONFLICT, "the campaign no longer exists")
        if (status != "pending") throw ApiProblem(ProblemCode.ERR_CONFLICT, "the campaign is $status, not pending")
        val spec = specOfCampaign(h, id)
        lockMemberOffers(h, spec.offerIds, "offers")
        val asked = ((request.payload as? JsonObject)?.get("offers") as? JsonArray).orEmpty().map { e -> (e as JsonObject).let { (it["offer_id"] as JsonPrimitive).content.toLong() to (it["offer_version_id"] as JsonPrimitive).content.toLong() } }.sortedBy { it.first }
        val now = spec.offerIds.map { oid -> oid to h.createQuery("SELECT current_version_id FROM app.offer WHERE id = :o").bind("o", oid).mapTo(Long::class.java).one() }
        if (asked != now) throw ApiProblem(ProblemCode.ERR_CONFLICT, "the offers of the campaign changed after it was submitted; withdraw the request and submit again")
        try { checkMembers(h, id, spec, "offers", true, BusinessDate.of(clock.now().toEpochMilli()).toJavaLocalDate()) } catch (e: ApiProblem) {
            if (e.code == ProblemCode.ERR_VALIDATION) throw ApiProblem(ProblemCode.ERR_CONFLICT, "the campaign is no longer valid: ${e.errors.firstOrNull()?.code ?: "invalid"}", errors = e.errors)
            throw e
        }
    }

    override fun apply(h: Handle, request: ApprovalRequestView, actor: AronPrincipal) {
        val id = idOf(request.subjectId)
        validateAtDecide(h, request)
        // maker is not checker, as for an offer: whoever created or edited the campaign, or made one of its offers, cannot give the final approval
        if (actor.userId in campaignMakers(h, id)) throw ApiProblem(ProblemCode.ERR_SEPARATION_OF_DUTIES, "the creator or an editor of a campaign or of its offers cannot give the final approval of its publication")
        publishCampaign(h, id, actor, BusinessDate.of(clock.now().toEpochMilli()).toJavaLocalDate(), "approve", request.id, null, "Approved through approval request #${request.id}", null, "pending", null)
    }

    override fun onReject(h: Handle, request: ApprovalRequestView, actor: AronPrincipal, comment: String?) {
        backToDraft(h, request, actor.userId, "reject", comment?.trim()?.takeIf { it.length >= 10 } ?: "Rejected through approval request #${request.id}", actor)
    }

    override fun onClosed(h: Handle, request: ApprovalRequestView, status: String) {
        backToDraft(h, request, request.closedBy ?: request.makerUserId, "withdraw", "Approval request #${request.id} was $status", null)
    }

    private fun backToDraft(h: Handle, request: ApprovalRequestView, actorId: Long, event: String, reason: String, actor: AronPrincipal?) {
        val id = idOf(request.subjectId)
        val status = h.createQuery("SELECT status FROM app.campaign WHERE id = :c FOR UPDATE").bind("c", id).mapTo(String::class.java).findOne().orElse(null) ?: return
        if (status != "pending") return
        val version = bumpCampaign(h, id, "draft", actorId)
        val today = BusinessDate.of(clock.now().toEpochMilli()).toJavaLocalDate()
        insertEvent(h, id, event, "pending", "draft", actorId, reason.take(500), null, version, request.id, auditObj("request_status" to request.status), null, today)
        // a withdrawal or an expiry has no acting principal here (the engine audits the request itself); a rejection is audited with its checker
        if (actor != null) AuditWriter.write(h, actor, "campaign", id.toString(), event, auditObj("status" to "pending"), auditObj("status" to "draft", "approval_request_id" to request.id), reason.take(500), null)
    }
}

// ------------------------------------------------------------------------------------------------ preview / simulation

@Serializable
data class SimulatedLineOut(val sku_id: Long, val qty_base: Long, val unit_price_mtk: Long, val price_per_qty: Long, val gross_mtk: Long, val free: Boolean)

@Serializable
data class SimulatedAppliedOut(
    val line_index: Int, val offer_id: Long, val offer_code: String, val offer_version_id: Long, val kind: String, val sku_id: Long, val qty_base: Long, val value_mtk: Long, val basis_qty_base: Long,
    /** Contract 1.59.0 (ladder rows): the 1-based tier, the prize entry drawn and the gift given; null on a row of an older offer type. Always sent. */
    val tier_no: Int? = null, val prize_no: Int? = null, val gift_id: Long? = null,
)

@Serializable
data class SimulatedTotalsOut(
    val sale_gross_mtk: Long, val free_goods_value_mtk: Long, val cash_discount_mtk: Long, val offer_discount_mtk: Long, val gross_mtk: Long, val raw_mtk: Long, val net_mtk: Long, val round_adj_mtk: Long,
)

@Serializable
data class SimulatedOfferOut(val offer_id: Long, val code: String, val status: String, val offer_version_id: Long, val source: String, val eligible: Boolean)

@Serializable
data class SimulationOut(
    val date: String, val price_type: String, val lines: List<SimulatedLineOut>, val applied: List<SimulatedAppliedOut>, val totals: SimulatedTotalsOut, val offers_considered: List<SimulatedOfferOut>,
    val warnings: List<String>,
)

private val PRICE_TYPES = setOf("outlet", "cc", "distributor")
private const val MAX_SIM_LINES = 50
private const val MAX_SIM_OFFERS = 300

/** The shared calculator's input for one offer version of the portal's own read model (the same members the bundle builder maps from the table row). */
private fun promoOfferOf(o: OfferOut): PromoOffer? {
    val type = PromoType.entries.firstOrNull { it.wire == o.offer_type } ?: return null
    val level = PromoLevel.entries.firstOrNull { it.wire == o.level } ?: return null
    if (type == PromoType.LADDER) return runCatching {
        PromoOffer(
            o.id, o.offer_version_id, type, kotlinx.datetime.LocalDate.parse(o.valid_from), kotlinx.datetime.LocalDate.parse(o.valid_to),
            qualifying = o.qualifying.map { ProductRef(it.product_level, it.product_id) }.toSet(), scope = o.scope.map { ScopeRef(it.node_type, it.node_id) }.toSet(), level = level,
            scheme = PromoSchemeJson.parse(o.rule!!), additive = o.stacking == "additive", groupCode = o.group_code,
        )
    }.getOrNull()
    return runCatching {
        PromoOffer(
            o.id, o.offer_version_id, type, kotlinx.datetime.LocalDate.parse(o.valid_from), kotlinx.datetime.LocalDate.parse(o.valid_to), o.threshold_qty_base?.toLong(), o.discount_bp, o.discount_mtk_per_unit,
            o.reward_sku_id, o.reward_qty_base?.toLong(), o.qualifying.map { ProductRef(it.product_level, it.product_id) }.toSet(), o.scope.map { ScopeRef(it.node_type, it.node_id) }.toSet(),
            o.tiers.map { PromoSlabStep(it.from_qty_base, it.discount_bp, it.discount_mtk_per_unit, it.to_qty_base, it.reward_qty_base?.toLong()) }, o.cross_sku, level, o.min_memo_value_mtk,
            o.stacking == "stackable", o.combo.map { ComboItem(it.sku_id, it.qty_base) }, o.per_set, o.max_sets, additive = o.stacking == "additive", groupCode = o.group_code,
        )
    }.getOrNull()
}

/** The outlet's own scope chain (the same read the server re-check makes: wing, division, territory, zone, route, sub-channel). */
private fun nodesOfOutlet(h: Handle, outletId: Long): Pair<Set<ScopeRef>, Long?>? =
    h.createQuery(
        "SELECT d.wing_id, t.division_id, z.territory_id, z.id, o.route_id, o.sub_channel_id FROM app.outlet o LEFT JOIN app.route r ON r.id = o.route_id " +
            "JOIN app.zone z ON z.id = COALESCE(r.zone_id, o.zone_id) JOIN app.territory t ON t.id = z.territory_id JOIN app.division d ON d.id = t.division_id WHERE o.id = :o",
    ).bind("o", outletId).map { rs, _ ->
        fun l(i: Int): Long? = rs.getLong(i).takeUnless { rs.wasNull() }
        listOfNotNull(l(1)?.let { ScopeRef("wing", it) }, l(2)?.let { ScopeRef("division", it) }, l(3)?.let { ScopeRef("territory", it) }, l(4)?.let { ScopeRef("zone", it) },
            l(5)?.let { ScopeRef("route", it) }, l(6)?.let { ScopeRef("sub_channel", it) }).toSet() to l(4)
    }.findOne().orElse(null)?.let { (own, zone) ->
        // lane audience-rules: plus the audience versions the outlet is a frozen member of (the same read the server re-check makes)
        (own + AudienceMembership.versionIdsOf(h, outletId).map { ScopeRef("audience", it) }) to zone
    }

private fun nodesOfRoute(h: Handle, routeId: Long, subChannelId: Long?): Pair<Set<ScopeRef>, Long?>? =
    h.createQuery(
        "SELECT d.wing_id, t.division_id, z.territory_id, z.id FROM app.route r JOIN app.zone z ON z.id = r.zone_id JOIN app.territory t ON t.id = z.territory_id JOIN app.division d ON d.id = t.division_id WHERE r.id = :r",
    ).bind("r", routeId).map { rs, _ ->
        setOf(ScopeRef("wing", rs.getLong(1)), ScopeRef("division", rs.getLong(2)), ScopeRef("territory", rs.getLong(3)), ScopeRef("zone", rs.getLong(4)), ScopeRef("route", routeId)) +
            listOfNotNull(subChannelId?.let { ScopeRef("sub_channel", it) }) to rs.getLong(4)
    }.findOne().orElse(null)

/**
 * Previews a basket against offers with the SAME shared calculator the phone and the server re-check run (`Promotions.apply`, `MemoMath.totals`): nothing is stored.
 * Body: `date` (default today, Dhaka), `price_type`, one of `outlet_id` or `route_id` (+ optional `sub_channel_id`), `lines` of `sku_id` + `qty_base`, and the offers to
 * judge: `campaign_id` (its member offers as they are now, a draft included) and/or `include_active` (every active offer not of a paused campaign, what the phone would be served).
 * The outlet or route must be in the caller's reach and, for a brand user, every SKU under one of their brands (403 ERR_OUT_OF_SCOPE).
 */
private suspend fun simulate(call: ApplicationCall, d: AdminCampaignsDeps): SimulationOut {
    val p = call.campaignPrincipal(write = false)
    val o = call.bodyObject()
    o.only(setOf("date", "price_type", "outlet_id", "route_id", "sub_channel_id", "lines", "campaign_id", "include_active", "offer_ids", "memo_uuid", "day_prior", "cap_prior"))
    val today = businessToday(d.clock)
    val date = o.date("date") ?: today
    val priceType = o.enum("price_type", PRICE_TYPES, required = true)!!
    val outletId = o.id("outlet_id", required = false); val routeId = o.id("route_id", required = false); val subId = o.id("sub_channel_id", required = false)
    if ((outletId == null) == (routeId == null)) adminBad("body.outlet_id", "one_of_outlet_or_route")
    if (outletId != null && subId != null) adminBad("body.sub_channel_id", "not_applicable")
    val campaignId = o.id("campaign_id", required = false)
    val includeActive = (o["include_active"] as? JsonPrimitive)?.let { if (it.isString) adminBad("body.include_active", "not_a_boolean") else it.content.toBooleanStrictOrNull() ?: adminBad("body.include_active", "not_a_boolean") } ?: false
    // contract 1.59.0 (lane promo-engine-2): offers named one by one (any status, so a DRAFT ladder can be tried before it is published), the seed of the prize draw, and what the
    // outlet already got earlier the same day (day-total ladders and the daily cap)
    val offerIds = (o["offer_ids"]?.takeUnless { it is JsonNull })?.let { e ->
        val a = e as? JsonArray ?: adminBad("body.offer_ids", "not_an_array")
        if (a.size > 50) adminBad("body.offer_ids", "out_of_range")
        a.mapIndexed { i, x -> (x as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()?.takeIf { it >= 1 } ?: adminBad("body.offer_ids[$i]", "invalid_value") }.distinct()
    }.orEmpty()
    if (campaignId == null && !includeActive && offerIds.isEmpty()) adminBad("body.campaign_id", "campaign_or_include_active")
    val seed = (o["memo_uuid"]?.takeUnless { it is JsonNull })?.let { e -> runCatching { java.util.UUID.fromString((e as JsonPrimitive).takeIf { it.isString }!!.content) }.getOrNull() ?: adminBad("body.memo_uuid", "not_a_uuid") }
    fun priors(k: String, idKey: String, valueKey: String, max: Long): List<Pair<JsonPrimitive, Long>> = (o[k]?.takeUnless { it is JsonNull })?.let { e ->
        val a = e as? JsonArray ?: adminBad("body.$k", "not_an_array")
        if (a.size > 50) adminBad("body.$k", "out_of_range")
        a.mapIndexed { i, x ->
            val m = x as? JsonObject ?: adminBad("body.$k[$i]", "not_an_object")
            m.keys.firstOrNull { it != idKey && it != valueKey }?.let { adminBad("body.$k[$i].$it", "unknown_field") }
            val id = m[idKey] as? JsonPrimitive ?: adminBad("body.$k[$i].$idKey", "required")
            val v = (m[valueKey] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()?.takeIf { it in 0..max } ?: adminBad("body.$k[$i].$valueKey", "out_of_range")
            id to v
        }
    }.orEmpty()
    val dayPrior = priors("day_prior", "offer_id", "qty_base", MAX_QTY_BASE).map { (id, v) -> (id.takeIf { !it.isString }?.content?.toLongOrNull() ?: adminBad("body.day_prior", "invalid_value")) to v }
    val capPrior = priors("cap_prior", "group_code", "value_mtk", 1_000_000_000_000L).map { (id, v) -> (id.takeIf { it.isString }?.content ?: adminBad("body.cap_prior", "invalid_value")) to v }
    val arr = o["lines"] as? JsonArray ?: adminBad("body.lines", "required")
    if (arr.isEmpty() || arr.size > MAX_SIM_LINES) adminBad("body.lines", "out_of_range")
    val wanted = arr.mapIndexed { i, e ->
        val l = e as? JsonObject ?: adminBad("body.lines[$i]", "not_an_object")
        l.keys.firstOrNull { it !in setOf("sku_id", "qty_base") }?.let { adminBad("body.lines[$i].$it", "unknown_field") }
        val sku = atElement("body.lines[$i]") { l.id("sku_id", required = true)!! }
        val qty = atElement("body.lines[$i]") { l.long("qty_base", 1, MAX_QTY_BASE, nullable = false) } ?: adminBad("body.lines[$i].qty_base", "required")
        sku to qty
    }
    wanted.groupBy { it.first }.entries.firstOrNull { it.value.size > 1 }?.let { adminBad("body.lines", "duplicate_sku") }
    return mapDb {
        d.db.jdbi.withHandle<SimulationOut, Exception> { h ->
            val vis = visibility(h, p, d.offers, today)
            if (vis == Vis.Nobody) throw ApiProblem(ProblemCode.ERR_OUT_OF_SCOPE, "no reach")
            val (nodes, zone) = (if (outletId != null) nodesOfOutlet(h, outletId) else nodesOfRoute(h, routeId!!, subId)) ?: adminBad(if (outletId != null) "body.outlet_id" else "body.route_id", "not_found")
            if (vis is Vis.Geo && zone !in vis.zones && (routeId ?: -1L) !in vis.routes && nodes.firstOrNull { it.type == "route" }?.id !in vis.routes)
                throw ApiProblem(ProblemCode.ERR_OUT_OF_SCOPE, "the outlet or route is outside your reach")
            if (subId != null && !h.exists("SELECT 1 FROM app.sub_channel WHERE id = :i", subId)) adminBad("body.sub_channel_id", "not_found")
            val skuIds = wanted.map { it.first }
            val refs = h.createQuery(
                "SELECT s.id, s.variant_id, b.id, c.id FROM app.sku s JOIN app.product_node v ON v.id = s.variant_id JOIN app.product_node b ON b.id = v.parent_id " +
                    "JOIN app.product_node sg ON sg.id = b.parent_id JOIN app.product_node c ON c.id = sg.parent_id WHERE s.id = ANY(:s)",
            ).bindArray("s", Long::class.javaObjectType, skuIds).map { rs, _ ->
                rs.getLong(1) to (setOf(ProductRef("sku", rs.getLong(1)), ProductRef("variant", rs.getLong(2)), ProductRef("brand", rs.getLong(3)), ProductRef("category", rs.getLong(4))) to rs.getLong(3))
            }.list().toMap()
            wanted.forEachIndexed { i, (sku, _) ->
                val r = refs[sku] ?: adminBad("body.lines[$i].sku_id", "not_found")
                if (vis is Vis.Brands && r.second !in vis.ids) throw ApiProblem(ProblemCode.ERR_OUT_OF_SCOPE, "the product is outside your brands")
            }
            val prices = h.createQuery(
                "SELECT sku_id, amount_mtk, per_base_qty FROM app.sku_price WHERE sku_id = ANY(:s) AND price_type = :t AND valid_from <= :d AND (valid_to IS NULL OR valid_to > :d)",
            ).bindArray("s", Long::class.javaObjectType, skuIds).bind("t", priceType).bind("d", date).map { rs, _ -> rs.getLong(1) to PromoPrice(rs.getLong(2), rs.getLong(3)) }.list().toMap()
            val warnings = ArrayList<String>()
            val simLines = wanted.mapIndexed { i, (sku, qty) ->
                val pr = prices[sku] ?: adminBad("body.lines[$i].sku_id", "no_price")
                PromoLine(sku, qty, Money.lineGrossMtk(qty, pr.unitPriceMtk, pr.pricePerQty), pr.unitPriceMtk, pr.pricePerQty, refs.getValue(sku).first)
            }
            // the offers to judge: the campaign's members (as they are now) and/or the active ones the phone would be served
            val ov = visSql(vis, "v")
            val source = LinkedHashMap<Long, Pair<OfferOut, String>>()
            if (campaignId != null) {
                val cv = campaignVis(vis, "c")
                val c = loadCampaign(h, campaignId, today, cv, ov, p.userId) ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "no campaign with this id in your reach")
                c.offers.forEach { m -> loadOffer(h, m.offer_id, null, ov)?.let { source[it.id] = it to "campaign" } }
            }
            if (includeActive) {
                val ids = h.createQuery(
                    "SELECT o.id FROM app.offer o JOIN app.offer_version v ON v.id = o.current_version_id WHERE o.status = 'active' AND v.valid_from <= :d AND v.valid_to >= :d " +
                        "AND NOT EXISTS (SELECT 1 FROM app.campaign_offer co JOIN app.campaign c ON c.id = co.campaign_id WHERE co.offer_id = o.id AND co.released_at IS NULL AND c.status = 'paused') ORDER BY o.id LIMIT :lim",
                ).bind("d", date).bind("lim", MAX_SIM_OFFERS + 1).mapTo(Long::class.java).list()
                if (ids.size > MAX_SIM_OFFERS) warnings += "more_than_${MAX_SIM_OFFERS}_active_offers_only_the_first_considered"
                ids.take(MAX_SIM_OFFERS).forEach { id -> if (id !in source) loadOffer(h, id, null, ov)?.let { source[it.id] = it to "active" } }
            }
            offerIds.forEach { id -> if (id !in source) (loadOffer(h, id, null, ov) ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "no offer $id in your reach")).let { source[it.id] = it to "named" } }
            val converted = source.values.map { (off, src) -> Triple(off, src, promoOfferOf(off)) }
            converted.filter { it.third == null }.forEach { warnings += "offer_${it.first.code}_not_understood_by_the_calculator" }
            val offers = converted.mapNotNull { it.third }
            // lane audience-rules: audience membership is per outlet, so a route-only simulation can never show an audience offer applying; say so instead of a silent "not eligible"
            if (outletId == null && offers.any { po -> po.scope.any { it.type == "audience" } }) warnings += "audience_offer_needs_outlet"
            val rewardPrices = rewardPricesOf(h, offers, priceType, date)
            val kDate = kotlinx.datetime.LocalDate(date.year, date.monthValue, date.dayOfMonth)
            val versionOf = offers.associate { it.offerId to it.offerVersionId }
            val ctx = PromoDayContext(seed?.mostSignificantBits, seed?.leastSignificantBits, dayPrior.mapNotNull { (id, v) -> versionOf[id]?.let { it to v } }.toMap(), capPrior.toMap())
            if (seed == null && offers.any { po -> po.scheme?.tiers?.any { t -> t.benefits.any { it.prizes.isNotEmpty() } } == true }) warnings += "prize_needs_memo_uuid"
            val result = Promotions.apply(simLines, offers, kDate, nodes, rewardPrices, ctx = ctx)
            val codeOf = source.values.associate { it.first.id to it.first.code }
            // the memo as the phone would draw it: the sale lines and a free line per free-goods row (priced like a sale line, offset by its discount row)
            val memoLines = simLines.map { MemoLine(it.skuId, it.qtyBase, it.grossMtk, it.unitPriceMtk, it.pricePerQty) } +
                result.applied.filter { it.kind == DiscountKind.FREE_GOODS && it.giftId == null }.map { MemoLine(it.skuId, it.qtyBase, it.valueMtk, it.unitPriceMtk.takeIf { u -> u > 0 }, it.pricePerQty) }
            val totals = MemoMath.totals(memoLines, result.discountLines(), emptyList())
            val free = result.applied.filter { it.kind == DiscountKind.FREE_GOODS }.fold(0L) { a, x -> Math.addExact(a, x.valueMtk) }
            val sale = simLines.fold(0L) { a, x -> Math.addExact(a, x.grossMtk) }
            SimulationOut(
                date.toString(), priceType,
                simLines.map { SimulatedLineOut(it.skuId, it.qtyBase, it.unitPriceMtk, it.pricePerQty, it.grossMtk, false) } +
                    result.applied.filter { it.kind == DiscountKind.FREE_GOODS && it.giftId == null }.map { SimulatedLineOut(it.skuId, it.qtyBase, it.unitPriceMtk, it.pricePerQty, it.valueMtk, true) },
                result.applied.map { SimulatedAppliedOut(it.lineIndex, it.offerId, codeOf[it.offerId] ?: "", it.offerVersionId, it.kind.wire, it.skuId, it.qtyBase, it.valueMtk, it.basisQtyBase, it.tierNo, it.prizeNo, it.giftId) },
                SimulatedTotalsOut(sale, free, Math.subtractExact(result.offerDiscountMtk, free), result.offerDiscountMtk, totals.grossMtk, totals.rawMtk, totals.netMtk, totals.roundAdjMtk),
                converted.filter { it.third != null }.map { (off, src, po) -> SimulatedOfferOut(off.id, off.code, off.status, off.offer_version_id, src, Promotions.eligible(po!!, kDate, nodes)) },
                warnings,
            )
        }
    }
}

/** The list price of the reward SKU of every cross-SKU free-goods offer (the same read the server re-check makes). */
private fun rewardPricesOf(h: Handle, offers: List<PromoOffer>, priceType: String, on: LocalDate): Map<Long, PromoPrice> {
    val skus = (offers.filter { it.type == PromoType.FREE_QTY }.mapNotNull { it.rewardSkuId } + offers.mapNotNull { it.scheme }.flatMap { PromoSchemeJson.skuIds(it) }).distinct()
    if (skus.isEmpty()) return emptyMap()
    return h.createQuery("SELECT sku_id, amount_mtk, per_base_qty FROM app.sku_price WHERE sku_id = ANY(:s) AND price_type = :t AND valid_from <= :d AND (valid_to IS NULL OR valid_to > :d)")
        .bindArray("s", Long::class.javaObjectType, skus).bind("t", priceType).bind("d", on).map { rs, _ -> rs.getLong(1) to PromoPrice(rs.getLong(2), rs.getLong(3)) }.list().toMap()
}
