package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.authenticated
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jdbi.v3.core.Handle
import java.time.LocalDate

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
    val reason = f.reason(true)
    val result = admWrite {
        d.db.jdbi.inTransaction<JsonObject, Exception> { h ->
            h.execute("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", "sales_plan:$zone")
            requireZoneInReach(h, ctx, zone)
            if (skus.isNotEmpty()) {
                val known = h.createQuery("SELECT id FROM app.sku WHERE id IN (<ids>)").bindList("ids", skus.toList()).mapTo(Long::class.java).list().toSet()
                skus.firstOrNull { it !in known }?.let { missing -> admBad("body.sku_ids/${skus.indexOf(missing)}", "unknown_sku", "SKU $missing does not exist") }
            }
            val before = rowsFrom(h, zone, from)
            // Rows that start on or after the date go; rows in force on it are closed at it unless the SKU stays ticked and the row is open.
            h.createUpdate("DELETE FROM app.sales_plan WHERE zone_id = :z AND valid_from >= :f AND NOT (valid_from = :f AND valid_to IS NULL AND sku_id = ANY(:s))")
                .bind("z", zone).bind("f", from).bindArray("s", Long::class.javaObjectType, skus.toList()).execute()
            h.createUpdate("UPDATE app.sales_plan SET valid_to = :f WHERE zone_id = :z AND valid_from < :f AND (valid_to IS NULL OR valid_to > :f) AND (valid_to IS NOT NULL OR sku_id <> ALL(:s))")
                .bind("z", zone).bind("f", from).bindArray("s", Long::class.javaObjectType, skus.toList()).execute()
            val open = h.createQuery("SELECT sku_id FROM app.sales_plan WHERE zone_id = :z AND valid_from <= :f AND valid_to IS NULL").bind("z", zone).bind("f", from).mapTo(Long::class.java).list().toSet()
            for (s in skus) if (s !in open) {
                h.createUpdate("INSERT INTO app.sales_plan (zone_id, sku_id, valid_from, created_by) VALUES (:z, :s, :f, :by)").bind("z", zone).bind("s", s).bind("f", from).bind("by", p.userId).execute()
            }
            val after = rowsFrom(h, zone, from)
            if (after.toSet() != before.toSet()) ctx.audit(h, "sales_plan", zone.toString(), "replace", JsonObject(mapOf("rows" to rowsJson(before))), JsonObject(mapOf("valid_from" to JsonPrimitive(from.toString()), "rows" to rowsJson(after))), reason)
            planJson(zone, from, after)
        }
    }
    call.admRespond(HttpStatusCode.OK, result)
}

/** `GET/PUT /v1/admin/sales-plans/{zone_id}` (tag admin-products). */
fun Route.salesPlanRoutes(d: AdminMasterDeps) {
    authenticated(d.guard) {
        get("/admin/sales-plans/{zone_id}") { getSalesPlan(call, d) }
        put("/admin/sales-plans/{zone_id}") { putSalesPlan(call, d) }
    }
}
