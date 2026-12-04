package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.backend.config.AuditWriter
import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AronPrincipal
import com.aktcl.aron.backend.platform.ReachResolver
import com.aktcl.aron.backend.platform.ServerConfig
import com.aktcl.aron.backend.platform.approval.ApprovalRequestView
import com.aktcl.aron.backend.platform.approval.ApprovalRules
import com.aktcl.aron.backend.platform.approval.ApprovalSubject
import com.aktcl.aron.backend.platform.approval.SubmitInput
import com.aktcl.aron.backend.platform.approval.SubmitOutcome
import com.aktcl.aron.backend.platform.authenticated
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jdbi.v3.core.Handle
import java.time.LocalDate
import java.util.UUID

// ---------------------------------------------------------------------------------------------------------------------
// Sales plan (reconcile row 9, D-WEBPORTAL-01): the SKUs that sell in a zone. Vendor rule: the TSO ticks the SKUs per zone and the
// zone row is the unit of save. `GET/PUT /v1/admin/sales-plans/{zone_id}` (contract getSalesPlan, putSalesPlan).
//
// The table app.sales_plan is effective-dated (one row per zone, SKU and period, no overlap). A PUT replaces the plan from `valid_from`
// (never earlier than today: the past is not rewritten): rows that start after that date (or on it with another SKU set) are removed, rows in force on it are
// closed at it unless their SKU stays enabled and the row is open, and every ticked SKU without an open row gets one from the date.
// The end state depends only on the body, so a replay changes nothing and writes no audit row. An empty list means "no plan = every
// SKU sells" on the phone (BundleService sales_plan_sku_ids; SalesPlanFilter), which is what a zone without a plan does today.
// ---------------------------------------------------------------------------------------------------------------------

/** Roles that write a zone's plan: the TSO (own zones only, from the token's reach) and the administrators. */
internal val SALES_PLAN_WRITERS = setOf(Role.TSO, Role.ADMIN, Role.SUPERADMIN)

private data class PlanRow(val sku: Long, val from: LocalDate, val to: LocalDate?)

private fun rowsFrom(h: Handle, zone: Long, from: LocalDate): List<PlanRow> =
    h.createQuery("SELECT sku_id, valid_from, valid_to FROM app.sales_plan WHERE zone_id = :z AND (valid_to IS NULL OR valid_to > :f) ORDER BY sku_id, valid_from")
        .bind("z", zone).bind("f", from).map { rs, _ -> PlanRow(rs.getLong(1), rs.getDate(2).toLocalDate(), rs.getDate(3)?.toLocalDate()) }.list()

private fun planJson(zone: Long, on: LocalDate, rows: List<PlanRow>): JsonObject {
    val inForce = rows.filter { it.from <= on && (it.to == null || it.to > on) }
    return JsonObject(mapOf(
        "zone_id" to JsonPrimitive(zone),
        "valid_from" to JsonPrimitive((inForce.maxOfOrNull { it.from } ?: on).toString()),
        "valid_to" to (inForce.mapNotNull { it.to }.minOrNull()?.let { JsonPrimitive(it.toString()) } ?: JsonNull),
        "sku_ids" to JsonArray(inForce.map { it.sku }.sorted().map { JsonPrimitive(it) }),
    ))
}

private fun rowsJson(rows: List<PlanRow>) = JsonArray(rows.map { JsonObject(mapOf("sku_id" to JsonPrimitive(it.sku), "valid_from" to JsonPrimitive(it.from.toString()), "valid_to" to (it.to?.let { t -> JsonPrimitive(t.toString()) } ?: JsonNull))) })

private fun requireZoneInReach(h: Handle, ctx: AdminCtx, zone: Long) {
    h.createQuery("SELECT 1 FROM app.zone WHERE id = :z").bind("z", zone).mapTo(Int::class.java).findOne().orElse(null) ?: admNotFound("zone not found")
    if (!ctx.reach.coversZone(zone)) throw ApiProblem(ProblemCode.ERR_OUT_OF_SCOPE, "the zone is outside your reach")
}

private suspend fun getSalesPlan(call: ApplicationCall, d: AdminMasterDeps) {
    val p = call.admPrincipal(MASTER_READERS, "the sales plan")
    val zone = call.admId("zone_id")
    val ctx = d.ctx(call, p)
    val on = call.admDate("valid_on") ?: ctx.today
    val body = d.db.jdbi.withHandle<JsonObject, Exception> { h -> requireZoneInReach(h, ctx, zone); planJson(zone, on, rowsFrom(h, zone, on)) }
    call.admRespond(HttpStatusCode.OK, body)
}

private suspend fun putSalesPlan(call: ApplicationCall, d: AdminMasterDeps) {
    val p = call.admPrincipal(SALES_PLAN_WRITERS, "changing the sales plan")
    val zone = call.admId("zone_id")
    val f = call.admBody(setOf("valid_from", "sku_ids", "change_reason"))
    for (k in listOf("valid_from", "sku_ids", "change_reason")) if (!f.has(k)) admBad("body.$k", "required", "$k is required")
    val ctx = d.ctx(call, p)
    val from = parseDate("body.valid_from", f.obj["valid_from"]) ?: admBad("body.valid_from")
    if (from < ctx.today) admBad("body.valid_from", "in_the_past", "a plan change starts today or later; the past is not rewritten")
    val arr = f.obj["sku_ids"] as? JsonArray ?: admBad("body.sku_ids", "invalid_type")
    if (arr.size > 500) admBad("body.sku_ids", "length")
    val skus = arr.mapIndexed { i, el -> (el as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()?.takeIf { it >= 1 } ?: admBad("body.sku_ids/$i", "out_of_range") }.toSortedSet()
    if (skus.size != arr.size) admBad("body.sku_ids", "duplicate")
    val reason = f.reason(true)!!
    val result = admWrite {
        d.db.jdbi.inTransaction<JsonObject, Exception> { h ->
            h.execute("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", "sales_plan:$zone")
            requireZoneInReach(h, ctx, zone)
            checkSkus(h, skus)
            val approvals = d.approvals
            if (approvals != null && approvals.requiresApproval(h, SALES_PLAN_SUBJECT)) {
                // D-TARGET-PORTAL-06: under a non-direct policy the replacement waits as a request; its apply (SalesPlanChangeSubject) makes the very same replacement.
                val payload = planPayload(zone, from, skus, reason)
                // One request per submission: a uuid derived from the content would replay a closed (withdrawn, rejected, expired) request for the same plan and leave nothing pending.
                // A genuine retry meets the engine's one-pending-request-per-subject rule: the maker's own earlier pending request is superseded by the identical one.
                val uuid = UUID.randomUUID()
                val o = approvals.submit(h, p, SubmitInput(uuid, SALES_PLAN_SUBJECT, "zone-$zone", null, payload, reason, null), ctx.requestId)
                val sub = o as? SubmitOutcome.Submitted
                if (sub != null) return@inTransaction JsonObject(planJson(zone, ctx.today, rowsFrom(h, zone, ctx.today)) + mapOf(
                    "status" to JsonPrimitive("pending_approval"), "approval_request_id" to JsonPrimitive(sub.request.id), "approval_request_uuid" to JsonPrimitive(sub.request.requestUuid.toString()),
                ))
            }
            replacePlan(h, p, p.userId, zone, from, skus, reason, ctx.requestId)
        }
    }
    call.admRespond(HttpStatusCode.OK, result)
}

private fun checkSkus(h: Handle, skus: Collection<Long>) {
    if (skus.isEmpty()) return
    val known = h.createQuery("SELECT id FROM app.sku WHERE id IN (<ids>)").bindList("ids", skus.toList()).mapTo(Long::class.java).list().toSet()
    skus.sorted().withIndex().firstOrNull { it.value !in known }?.let { admBad("body.sku_ids/${it.index}", "unknown_sku", "SKU ${it.value} does not exist") }
}

/** The replacement itself, shared by the direct path and the apply of an approved request. [makerId] is the author of the new rows; [actor] the audit actor. */
private fun replacePlan(h: Handle, actor: AronPrincipal, makerId: Long, zone: Long, from: LocalDate, skus: Set<Long>, reason: String, requestId: String?): JsonObject {
    val before = rowsFrom(h, zone, from)
    // Rows that start on or after the date go; rows in force on it are closed at it unless the SKU stays ticked and the row is open.
    h.createUpdate("DELETE FROM app.sales_plan WHERE zone_id = :z AND valid_from >= :f AND NOT (valid_from = :f AND valid_to IS NULL AND sku_id = ANY(:s))")
        .bind("z", zone).bind("f", from).bindArray("s", Long::class.javaObjectType, skus.toList()).execute()
    h.createUpdate("UPDATE app.sales_plan SET valid_to = :f WHERE zone_id = :z AND valid_from < :f AND (valid_to IS NULL OR valid_to > :f) AND (valid_to IS NOT NULL OR sku_id <> ALL(:s))")
        .bind("z", zone).bind("f", from).bindArray("s", Long::class.javaObjectType, skus.toList()).execute()
    val open = h.createQuery("SELECT sku_id FROM app.sales_plan WHERE zone_id = :z AND valid_from <= :f AND valid_to IS NULL").bind("z", zone).bind("f", from).mapTo(Long::class.java).list().toSet()
    for (s in skus) if (s !in open) {
        h.createUpdate("INSERT INTO app.sales_plan (zone_id, sku_id, valid_from, created_by) VALUES (:z, :s, :f, :by)").bind("z", zone).bind("s", s).bind("f", from).bind("by", makerId).execute()
    }
    val after = rowsFrom(h, zone, from)
    if (after.toSet() != before.toSet()) {
        AuditWriter.write(h, actor, "sales_plan", zone.toString(), "replace", JsonObject(mapOf("rows" to rowsJson(before))), JsonObject(mapOf("valid_from" to JsonPrimitive(from.toString()), "rows" to rowsJson(after))), reason, requestId)
    }
    return planJson(zone, from, after)
}

/** Subject type key of the sales plan replacement in the approval engine. */
const val SALES_PLAN_SUBJECT = "sales_plan_change"

private fun planPayload(zone: Long, from: LocalDate, skus: Set<Long>, reason: String): JsonObject = JsonObject(mapOf(
    "zone_id" to JsonPrimitive(zone), "valid_from" to JsonPrimitive(from.toString()), "sku_ids" to JsonArray(skus.sorted().map { JsonPrimitive(it) }), "change_reason" to JsonPrimitive(reason),
))

/**
 * The approval subject of the sales plan (D-TARGET-PORTAL-06): under a non-direct policy `PUT /admin/sales-plans/{zone_id}` validates as before and submits
 * the replacement of the zone's plan (one pending request per zone: a newer submission replaces it); the final approval runs the same replacement in the
 * same transaction as the last decision. A request whose start date has passed, whose SKU was removed or whose zone left the maker's reach is refused at the approval.
 */
class SalesPlanChangeSubject(private val clock: AronClock = AronClock.SYSTEM, private val config: ServerConfig? = null, private val reach: ReachResolver? = null) : ApprovalSubject {
    override val type: String = SALES_PLAN_SUBJECT

    private fun o(payload: JsonElement?) = payload as JsonObject
    private fun zoneOf(payload: JsonElement?) = (o(payload)["zone_id"] as JsonPrimitive).content.toLong()
    private fun fromOf(payload: JsonElement?) = LocalDate.parse((o(payload)["valid_from"] as JsonPrimitive).content)
    private fun skusOf(payload: JsonElement?) = (o(payload)["sku_ids"] as JsonArray).map { (it as JsonPrimitive).content.toLong() }.toSortedSet()
    private fun reasonOf(payload: JsonElement?) = (o(payload)["change_reason"] as JsonPrimitive).content

    override fun scopeZones(h: Handle, subjectId: String, payload: JsonElement?): Set<Long> = setOf(zoneOf(payload))

    override fun summarize(h: Handle, subjectId: String, payload: JsonElement?): JsonObject {
        val zone = zoneOf(payload); val from = fromOf(payload); val skus = skusOf(payload)
        val now = rowsFrom(h, zone, from).filter { it.from <= from && (it.to == null || it.to > from) }.map { it.sku }.toSet()
        return JsonObject(mapOf(
            "zone_id" to JsonPrimitive(zone), "valid_from" to JsonPrimitive(from.toString()), "skus" to JsonPrimitive(skus.size),
            "added_skus" to JsonPrimitive((skus - now).size), "removed_skus" to JsonPrimitive((now - skus).size),
        ))
    }

    override fun validateAtDecide(h: Handle, request: ApprovalRequestView) {
        val zone = zoneOf(request.payload); val from = fromOf(request.payload); val skus = skusOf(request.payload)
        val today = AdminSupport.today(clock)
        if (from < today) throw ApiProblem(ProblemCode.ERR_CONFLICT, "the start date of the plan has passed; submit the plan again")
        h.createQuery("SELECT 1 FROM app.zone WHERE id = :z").bind("z", zone).mapTo(Int::class.java).findOne().orElse(null) ?: throw ApiProblem(ProblemCode.ERR_CONFLICT, "the zone no longer exists")
        if (skus.isNotEmpty()) {
            val known = h.createQuery("SELECT id FROM app.sku WHERE id IN (<ids>)").bindList("ids", skus.toList()).mapTo(Long::class.java).list().toSet()
            if (skus.any { it !in known }) throw ApiProblem(ProblemCode.ERR_CONFLICT, "a SKU of the plan no longer exists; submit the plan again")
        }
        val role = Role.entries.firstOrNull { it.wire == request.makerRole }
        if (role == null || TargetPortal.reachJudged(role)) {
            val r = TargetPortal.makerReach(reach, request.makerUserId, request.makerRole, today)
            if (r == null || !r.coversZone(zone)) throw ApiProblem(ProblemCode.ERR_CONFLICT, "the zone is no longer in the maker's territory; submit the plan again")
        }
    }

    override fun apply(h: Handle, request: ApprovalRequestView, actor: AronPrincipal) {
        val zone = zoneOf(request.payload)
        h.execute("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", "sales_plan:$zone")
        validateAtDecide(h, request)
        replacePlan(h, actor, request.makerUserId, zone, fromOf(request.payload), skusOf(request.payload), reasonOf(request.payload), null)
    }
}

/** `GET/PUT /v1/admin/sales-plans/{zone_id}` (tag admin-products). */
fun Route.salesPlanRoutes(d: AdminMasterDeps) {
    authenticated(d.guard) {
        get("/admin/sales-plans/{zone_id}") { getSalesPlan(call, d) }
        put("/admin/sales-plans/{zone_id}") { putSalesPlan(call, d) }
    }
}
