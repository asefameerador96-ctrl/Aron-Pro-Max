package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.backend.platform.AdminModules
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jdbi.v3.core.Handle

private val SENIOR_ROLES = setOf("ADMIN", "SUPERADMIN")

/** The tables are db's (docs/requests/db-backend-authz-roles.md, migrations B and C); until they land the routes answer 503. */
private fun accessTablesReady(h: Handle) =
    h.createQuery("SELECT to_regclass('app.user_module_grant') IS NOT NULL AND to_regclass('app.user_brand_scope') IS NOT NULL").mapTo(Boolean::class.java).one()

private fun notReady(): Nothing = throw ApiProblem(ProblemCode.ERR_SERVICE_UNAVAILABLE, "user access grants are not deployed in this environment")

/** The user, or 404; an ADMIN may not see a SUPERADMIN, nor another ADMIN unless its admin profile lets it manage that ADMIN ([AdminProfiles.requireMayManage]); it sees itself. */
private fun target(h: Handle, p: com.aktcl.aron.backend.platform.AronPrincipal, id: Long, lock: Boolean): Map<String, Any?> {
    val u = h.row("SELECT id, role, scope_version FROM app.app_user WHERE id = :i" + if (lock) " FOR UPDATE" else "", "i" to id) ?: admNotFound()
    if (p.role == Role.ADMIN && u["role"] in SENIOR_ROLES && p.userId != id)
        AdminProfiles.requireMayManage(h, p, if (u["role"] == "ADMIN") Role.ADMIN else Role.SUPERADMIN, id)
    return u
}

internal fun accessJson(h: Handle, u: Map<String, Any?>): JsonObject {
    val id = (u["id"] as Number).toLong()
    val modules = h.createQuery("SELECT module, access FROM app.user_module_grant WHERE user_id = :u").bind("u", id).map { rs, _ -> rs.getString(1) to rs.getString(2) }.list().toMap()
    val brands = h.createQuery("SELECT brand_id FROM app.user_brand_scope WHERE user_id = :u ORDER BY brand_id").bind("u", id).mapTo(Long::class.java).list()
    return JsonObject(mapOf(
        "user_id" to JsonPrimitive(id), "role" to JsonPrimitive(u["role"] as String), "version" to JsonPrimitive((u["scope_version"] as Number).toLong()),
        "modules" to JsonObject(AdminModules.ALL.filter { it in modules }.associateWith { JsonPrimitive(modules.getValue(it)) }),
        "brand_ids" to JsonArray(brands.map { JsonPrimitive(it) }),
        "profile" to AdminProfiles.profileJson(h, id, u["role"] as String),
    ))
}

private suspend fun getAccess(call: ApplicationCall, d: AdminMasterDeps) {
    val p = call.admPrincipal(MASTER_WRITERS, "user access")
    val id = call.admId()
    val out = d.db.jdbi.withHandle<Pair<JsonObject, Long>, Exception> { h ->
        if (!accessTablesReady(h)) notReady()
        val u = target(h, p, id, false)
        accessJson(h, u) to (u["scope_version"] as Number).toLong()
    }
    call.admRespond(HttpStatusCode.OK, out.first, out.second.toInt())
}

/**
 * `PUT /v1/admin/users/{id}/access` (`If-Match: "<version>"`): replaces the module grants of an ADMIN user, gives it a role preset, or replaces the brand scope of
 * a BRAND user. Exactly one of `modules`, `brand_ids` and `preset_code`; `limits` may accompany `modules` or stand alone for an ADMIN user (Super Admin only).
 * A SUPERADMIN may send any of them. An ADMIN may send only `preset_code`, only for another ADMIN its profile lets it manage and only a preset among its
 * assignable presets (it cannot grant more than the Super Admin delegated to it). Nobody changes the own access. The version is `app_user.scope_version`,
 * bumped by the write so the user's next token carries the new claims and an older token answers 401 ERR_SCOPE_CHANGED. Every change is audited (entity
 * `user_access`) with the reason and the before and after sets.
 */
private suspend fun putAccess(call: ApplicationCall, d: AdminMasterDeps) {
    val p = call.admPrincipal(MASTER_WRITERS, "user access changes")
    val id = call.admId()
    val f = call.admBody(setOf("modules", "brand_ids", "preset_code", "limits", "change_reason"))
    val ifMatch = call.admIfMatch()
    val hasModules = f.has("modules"); val hasBrands = f.has("brand_ids"); val hasPreset = f.has("preset_code"); val hasLimits = f.has("limits")
    if (p.role != Role.SUPERADMIN && (hasModules || hasBrands || hasLimits || !hasPreset))
        throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "only a SUPERADMIN sets module grants, limits and brand scopes; an ADMIN gives a role preset its profile names")
    val kinds = listOf(hasModules, hasBrands, hasPreset).count { it }
    if (kinds == 0 && !hasLimits) admBad("body.modules", "required", "send exactly one of modules, brand_ids and preset_code")
    if (kinds > 1) admBad(if (hasModules && hasBrands) "body.brand_ids" else "body.preset_code", "invalid", "send exactly one of modules, brand_ids and preset_code")
    if (hasLimits && (hasBrands || hasPreset)) admBad("body.limits", "invalid", "limits accompany modules or stand alone; a preset brings its own limits")
    val reason = f.reason(true)!!
    val modules: Map<String, String>? = if (hasModules) parseModules(f.obj["modules"], "body.modules") else null
    val presetCode: String? = if (hasPreset) f.value(Col("preset_code", Kind.TEXT, min = 3, max = 40)) as String else null
    val brands: List<Long>? = if (hasBrands) {
        val a = f.obj["brand_ids"] as? JsonArray ?: admBad("body.brand_ids", "invalid_type")
        if (a.isEmpty()) admBad("body.brand_ids", "required", "a brand user needs at least one brand")
        if (a.size > 200) admBad("body.brand_ids", "length")
        val ids = a.mapIndexed { i, el -> (el as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()?.takeIf { it >= 1 } ?: admBad("body.brand_ids/$i", "out_of_range") }
        if (ids.toSet().size != ids.size) admBad("body.brand_ids", "duplicate")
        ids.sorted()
    } else null
    val ctx = d.ctx(call, p)
    val out = admWrite {
        d.db.jdbi.inTransaction<Pair<JsonObject, Long>, Exception> { h ->
            if (!accessTablesReady(h)) notReady()
            if (p.userId == id) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "you cannot change your own access")
            val u = target(h, p, id, true)
            val role = u["role"] as String
            if ((modules != null || hasLimits) && role != "ADMIN") admBad(if (modules != null) "body.modules" else "body.limits", "role_mismatch", "module grants and limits are for ADMIN users; this user is $role")
            if (presetCode != null && role != "ADMIN") admBad("body.preset_code", "role_mismatch", "role presets are for ADMIN users; this user is $role")
            if (brands != null && role != "BRAND") admBad("body.brand_ids", "role_mismatch", "brand scopes are for BRAND users; this user is $role")
            if ((u["scope_version"] as Number).toLong() != ifMatch.toLong()) throw AdminSupport.preconditionFailed()
            if (presetCode != null) {
                val preset = AdminProfiles.preset(h, presetCode)?.takeIf { it.status == "active" } ?: admBad("body.preset_code", "unknown", "preset $presetCode does not exist or is inactive")
                if (p.role == Role.ADMIN && presetCode !in AdminProfiles.effective(h, p.userId).assignable)
                    throw ApiProblem(ProblemCode.ERR_AUTHZ_ROLE_ABOVE_GRANT, "your admin profile does not let you give the preset $presetCode")
                AdminProfiles.applyPreset(h, ctx, id, preset, reason)
            } else {
                if (brands != null) {
                    val known = h.createQuery("SELECT id FROM app.product_node WHERE id IN (<ids>) AND level = 'brand'").bindList("ids", brands).mapTo(Long::class.java).list().toSet()
                    brands.withIndex().firstOrNull { it.value !in known }?.let { admBad("body.brand_ids/${it.index}", "unknown", "brand ${it.value} does not exist or is not a brand node") }
                }
                val before = accessJson(h, u)
                if (brands != null) {
                    h.createUpdate("DELETE FROM app.user_brand_scope WHERE user_id = :u").bind("u", id).execute()
                    brands.forEach { b -> h.createUpdate("INSERT INTO app.user_brand_scope (user_id, brand_id, granted_by) VALUES (:u, :b, :by)").bind("u", id).bind("b", b).bind("by", p.userId).execute() }
                } else {
                    if (modules != null) AdminProfiles.replaceModules(h, id, modules, p.userId)
                    // The profile follows: hand-set limits are stored, and a user whose modules or limits no longer equal its preset is marked customised
                    // (a later change of the preset leaves it alone).
                    val profile = AdminProfiles.load(h, id)
                    val limits = if (hasLimits) parseLimits(h, f.obj["limits"], "body.limits", null) else profile?.limits
                    if (limits != null) {
                        val bound = profile?.presetCode?.let { AdminProfiles.preset(h, it) }
                        val nowModules = (accessJson(h, u).getValue("modules") as JsonObject).mapValues { (it.value as JsonPrimitive).content }
                        AdminProfiles.upsert(h, id, bound?.id, bound != null && (bound.modules != nowModules || bound.limits != limits), limits, p.userId)
                    }
                }
                h.createUpdate("UPDATE app.app_user SET scope_version = scope_version + 1, updated_by = :by WHERE id = :u").bind("u", id).bind("by", p.userId).execute()
                val fresh = h.row("SELECT id, role, scope_version FROM app.app_user WHERE id = :i", "i" to id)!!
                val after = accessJson(h, fresh)
                ctx.audit(h, "user_access", id.toString(), if (brands != null) "set_brands" else if (modules != null) "set_modules" else "set_limits", before, after, reason)
                after to (fresh["scope_version"] as Number).toLong()
            }
        }
    }
    call.admRespond(HttpStatusCode.OK, out.first, out.second.toInt())
}

/** `GET/PUT /v1/admin/users/{id}/access` (tag admin-users). */
fun Route.userAccessRoutes(d: AdminMasterDeps) {
    authenticated(d.guard) {
        get("/admin/users/{id}/access") { getAccess(call, d) }
        put("/admin/users/{id}/access") { putAccess(call, d) }
    }
}
