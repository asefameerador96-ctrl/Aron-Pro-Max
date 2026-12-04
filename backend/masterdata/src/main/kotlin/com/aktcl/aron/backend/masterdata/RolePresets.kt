package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.backend.platform.AdminModules
import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronPrincipal
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.authenticated
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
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
import org.jdbi.v3.core.Handle

/*
 * Role presets and admin profiles (lane web-admin-2, V0393, contract 1.63.0, D-WEBADMIN-01..06; owner ruling 3 of 2026-12-04).
 * A preset is a named bundle of admin-module grants plus account-management limits; the Super Admin creates and edits presets and gives
 * one to an ADMIN user (the portal owners: Target, KPI, Promotion and Loyalty Portal Owner, Master Data Owner, User Manager, Report Viewer).
 * The limits of an ADMIN are enforced here, on the server: which roles it may create, edit, re-scope and reset; which presets it may give;
 * the highest geography level it may give as scope; how many accounts it may create per Dhaka day. An ADMIN without a profile row keeps the
 * reach ADMIN users had before V0393 ([AdminProfiles.LEGACY]).
 */

internal val PRESET_ROLES = listOf("SR", "AMO", "TSO", "DMO", "WM", "BRAND", "NATIONAL", "ADMIN")
internal val SCOPE_CEILINGS = listOf("wing", "division", "territory", "house", "zone")
private val PRESET_CODE_RE = Regex("^[a-z][a-z0-9_]{2,39}$")

internal data class AdminLimits(val creatable: List<String>, val assignable: List<String>, val ceiling: String, val dailyLimit: Int?) {
    fun json() = JsonObject(mapOf(
        "creatable_roles" to JsonArray(creatable.map { JsonPrimitive(it) }),
        "assignable_preset_codes" to JsonArray(assignable.map { JsonPrimitive(it) }),
        "scope_ceiling" to JsonPrimitive(ceiling),
        "daily_create_limit" to jv(dailyLimit),
    ))
}

internal data class AdminProfile(val presetId: Long?, val presetCode: String?, val customised: Boolean, val limits: AdminLimits)

internal data class RolePresetRow(
    val id: Long, val code: String, val nameEn: String, val nameBn: String?, val description: String?, val modules: Map<String, String>,
    val limits: AdminLimits, val isSystem: Boolean, val status: String, val version: Int, val updatedAt: Any?, val userCount: Long, val customisedCount: Long,
) {
    fun json() = JsonObject(mapOf(
        "code" to JsonPrimitive(code), "name_en" to JsonPrimitive(nameEn), "name_bn" to jv(nameBn), "description" to jv(description),
        "modules" to JsonObject(modules.mapValues { JsonPrimitive(it.value) }), "limits" to limits.json(), "is_system" to JsonPrimitive(isSystem),
        "status" to JsonPrimitive(status), "version" to JsonPrimitive(version), "user_count" to JsonPrimitive(userCount),
        "customised_count" to JsonPrimitive(customisedCount), "updated_at" to jv(updatedAt),
    ))
}

private fun csv(v: Any?): List<String> = (v as String?).orEmpty().split(',').filter { it.isNotEmpty() }
private fun limitsOf(r: Map<String, Any?>) = AdminLimits(
    PRESET_ROLES.filter { it in csv(r["creatable"]) }, csv(r["assignable"]).sorted(), r["scope_ceiling"] as String, (r["daily_create_limit"] as Number?)?.toInt(),
)

/** The module grants of a stored preset, in [AdminModules.ALL] order; a module name this build does not know is left out. */
private fun modulesOf(text: String): Map<String, String> {
    val o = Json.parseToJsonElement(text) as JsonObject
    return AdminModules.ALL.mapNotNull { m -> ((o[m] as? JsonPrimitive)?.content)?.takeIf { it == "r" || it == "w" }?.let { m to it } }.toMap()
}

private const val PRESET_COLS = "p.id, p.code, p.name_en, p.name_bn, p.description, p.modules::text AS modules, array_to_string(p.creatable_roles, ',') AS creatable, " +
    "array_to_string(p.assignable_preset_codes, ',') AS assignable, p.scope_ceiling, p.daily_create_limit, p.is_system, p.status, p.version, p.updated_at, " +
    "(SELECT count(*) FROM app.user_admin_profile f WHERE f.preset_id = p.id) AS user_count, " +
    "(SELECT count(*) FROM app.user_admin_profile f WHERE f.preset_id = p.id AND f.customised) AS customised_count"

private fun presetOf(r: Map<String, Any?>) = RolePresetRow(
    (r["id"] as Number).toLong(), r["code"] as String, r["name_en"] as String, r["name_bn"] as String?, r["description"] as String?, modulesOf(r["modules"] as String),
    limitsOf(r), r["is_system"] as Boolean, r["status"] as String, (r["version"] as Number).toInt(), r["updated_at"], (r["user_count"] as Number).toLong(), (r["customised_count"] as Number).toLong(),
)

internal object AdminProfiles {
    /** The limits of an ADMIN without a profile row: what ADMIN users could do before V0393 (D-AUTHZ-ADMIN-CREDS-01), so every existing account works as before. */
    val LEGACY = AdminLimits(listOf("SR", "AMO", "TSO", "DMO", "WM", "BRAND", "NATIONAL"), emptyList(), "wing", null)

    fun preset(h: Handle, code: String, lock: Boolean = false): RolePresetRow? =
        h.row("SELECT $PRESET_COLS FROM app.role_preset p WHERE p.code = :c" + if (lock) " FOR UPDATE OF p" else "", "c" to code)?.let { presetOf(it) }

    fun presets(h: Handle, status: String?): List<RolePresetRow> =
        h.createQuery("SELECT $PRESET_COLS FROM app.role_preset p" + (if (status != null) " WHERE p.status = :s" else "") + " ORDER BY p.code")
            .also { q -> if (status != null) q.bind("s", status) }.mapToMap().list().map { presetOf(it) }

    fun load(h: Handle, userId: Long): AdminProfile? = h.row(
        "SELECT f.preset_id, r.code AS preset_code, f.customised, array_to_string(f.creatable_roles, ',') AS creatable, array_to_string(f.assignable_preset_codes, ',') AS assignable, " +
            "f.scope_ceiling, f.daily_create_limit FROM app.user_admin_profile f LEFT JOIN app.role_preset r ON r.id = f.preset_id WHERE f.user_id = :u", "u" to userId,
    )?.let { AdminProfile((it["preset_id"] as Number?)?.toLong(), it["preset_code"] as String?, it["customised"] as Boolean, limitsOf(it)) }

    fun effective(h: Handle, userId: Long): AdminLimits = load(h, userId)?.limits ?: LEGACY

    fun profileJson(h: Handle, userId: Long, role: String): JsonElement {
        if (role != "ADMIN") return JsonNull
        val f = load(h, userId)
        return JsonObject(mapOf(
            "preset_code" to jv(f?.presetCode), "customised" to JsonPrimitive(f?.customised ?: false), "limits" to (f?.limits ?: LEGACY).json(), "legacy" to JsonPrimitive(f == null),
        ))
    }

    private fun above(detail: String): Nothing = throw ApiProblem(ProblemCode.ERR_AUTHZ_ROLE_ABOVE_GRANT, detail)

    /**
     * May the ADMIN [p] create, edit, re-scope or reset a user of [targetRole]? A SUPERADMIN always may; a caller of another role is not judged
     * here. SUPERADMIN, ANALYST, SUPPORT and TOP users stay the Super Admin's. An ADMIN user is managed by an ADMIN only when the caller's limits
     * name ADMIN, the target is not the caller, and the target is either new (no grants, no profile) or bound, not customised, to a preset the
     * caller may give. Every other role must be among the caller's creatable roles. 403 `ERR_AUTHZ_ROLE_ABOVE_GRANT` otherwise.
     */
    fun requireMayManage(h: Handle, p: AronPrincipal, targetRole: Role, targetUserId: Long?, verb: String = "manages") {
        if (p.role != Role.ADMIN) return
        if (targetRole == Role.SUPERADMIN) above("only a SUPERADMIN $verb ADMIN and SUPERADMIN users")
        if (targetRole == Role.ANALYST || targetRole == Role.SUPPORT || targetRole == Role.TOP) above("only a SUPERADMIN $verb ANALYST and SUPPORT users")
        val limits = effective(h, p.userId)
        if (targetRole == Role.ADMIN) {
            val ok = "ADMIN" in limits.creatable && targetUserId != p.userId && (targetUserId == null || run {
                val f = load(h, targetUserId)
                if (f == null) h.count("SELECT count(*) FROM app.user_module_grant WHERE user_id = :u", "u" to targetUserId) == 0L
                else !f.customised && f.presetCode != null && f.presetCode in limits.assignable
            })
            if (!ok) above("only a SUPERADMIN $verb ADMIN and SUPERADMIN users")
            return
        }
        if (targetRole.wire !in limits.creatable) above("your admin profile does not cover ${targetRole.wire} users")
    }

    /** The daily account limit of the ADMIN [p] (Asia/Dhaka day), counted over the accounts it created: 403 `ERR_FORBIDDEN`, field code `daily_create_limit`. */
    fun requireUnderDailyLimit(h: Handle, p: AronPrincipal) {
        if (p.role != Role.ADMIN) return
        val limit = effective(h, p.userId).dailyLimit ?: return
        val made = h.count(
            "SELECT count(*) FROM app.app_user WHERE created_by = :u AND (created_at AT TIME ZONE 'Asia/Dhaka')::date = (now() AT TIME ZONE 'Asia/Dhaka')::date", "u" to p.userId,
        )
        if (made >= limit) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "you have created $made accounts today; your limit is $limit", errors = listOf(FieldError("body", "daily_create_limit")))
    }

    /** The scope ceiling of the ADMIN [p]: a node of a level above it is not the caller's to give (403 `ERR_OUT_OF_SCOPE`). */
    fun requireScopeLevel(h: Handle, p: AronPrincipal, nodeType: String) {
        if (p.role != Role.ADMIN) return
        val ceiling = effective(h, p.userId).ceiling
        if (SCOPE_CEILINGS.indexOf(nodeType) < SCOPE_CEILINGS.indexOf(ceiling))
            throw ApiProblem(ProblemCode.ERR_OUT_OF_SCOPE, "your admin profile gives scope up to the $ceiling level; $nodeType is above it")
    }

    fun upsert(h: Handle, userId: Long, presetId: Long?, customised: Boolean, l: AdminLimits, by: Long) {
        h.createUpdate(
            "INSERT INTO app.user_admin_profile (user_id, preset_id, customised, creatable_roles, assignable_preset_codes, scope_ceiling, daily_create_limit, updated_by) " +
                "VALUES (:u, :p, :c, COALESCE(string_to_array(NULLIF(:cr, ''), ','), '{}'::text[]), COALESCE(string_to_array(NULLIF(:asg, ''), ','), '{}'::text[]), :sc, CAST(:d AS int), :by) " +
                "ON CONFLICT (user_id) DO UPDATE SET preset_id = EXCLUDED.preset_id, customised = EXCLUDED.customised, creatable_roles = EXCLUDED.creatable_roles, " +
                "assignable_preset_codes = EXCLUDED.assignable_preset_codes, scope_ceiling = EXCLUDED.scope_ceiling, daily_create_limit = EXCLUDED.daily_create_limit, " +
                "updated_at = now(), updated_by = EXCLUDED.updated_by",
        ).bind("u", userId).bindAny("p", presetId).bind("c", customised).bind("cr", l.creatable.joinToString(",")).bind("asg", l.assignable.joinToString(","))
            .bind("sc", l.ceiling).bindAny("d", l.dailyLimit).bind("by", by).execute()
    }

    fun replaceModules(h: Handle, userId: Long, modules: Map<String, String>, by: Long) {
        h.createUpdate("DELETE FROM app.user_module_grant WHERE user_id = :u").bind("u", userId).execute()
        modules.forEach { (m, lvl) ->
            h.createUpdate("INSERT INTO app.user_module_grant (user_id, module, access, granted_by) VALUES (:u, :m, :a, :by)").bind("u", userId).bind("m", m).bind("a", lvl).bind("by", by).execute()
        }
    }

    /**
     * Gives [preset] to the ADMIN user [userId]: its module grants become the preset's, its profile takes the preset's limits (not customised),
     * its scope version moves (so the token it holds answers 401 ERR_SCOPE_CHANGED once and the refreshed one carries the new grants), and the
     * change is audited (entity `user_access`, action `apply_preset`, before and after). Returns the new access and its version.
     */
    fun applyPreset(h: Handle, ctx: AdminCtx, userId: Long, preset: RolePresetRow, reason: String): Pair<JsonObject, Long> {
        val u = h.row("SELECT id, role, scope_version FROM app.app_user WHERE id = :i FOR UPDATE", "i" to userId) ?: admNotFound()
        val before = accessJson(h, u)
        replaceModules(h, userId, preset.modules, ctx.p.userId)
        upsert(h, userId, preset.id, false, preset.limits, ctx.p.userId)
        h.createUpdate("UPDATE app.app_user SET scope_version = scope_version + 1, updated_by = :by WHERE id = :u").bind("u", userId).bind("by", ctx.p.userId).execute()
        val fresh = h.row("SELECT id, role, scope_version FROM app.app_user WHERE id = :i", "i" to userId)!!
        val after = accessJson(h, fresh)
        ctx.audit(h, "user_access", userId.toString(), "apply_preset", before, after, reason)
        return after to (fresh["scope_version"] as Number).toLong()
    }
}

/** `{module: "r"|"w"}` over [AdminModules.ALL]; anything else is a 400. */
internal fun parseModules(el: JsonElement?, ptr: String): Map<String, String> {
    val o = el as? JsonObject ?: admBad(ptr, "invalid_type")
    return o.entries.associate { (k, v) ->
        if (k !in AdminModules.ALL) admBad("$ptr/$k", "unknown_member", "unknown module $k")
        val lvl = (v as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (lvl != "r" && lvl != "w") admBad("$ptr/$k", "invalid", "the level is r or w")
        k to lvl
    }
}

private fun strings(el: JsonElement?, ptr: String, max: Int): List<String> {
    if (el == null) return emptyList()
    val a = el as? JsonArray ?: admBad(ptr, "invalid_type")
    if (a.size > max) admBad(ptr, "length")
    val out = a.mapIndexed { i, x -> (x as? JsonPrimitive)?.takeIf { it.isString }?.content ?: admBad("$ptr/$i", "invalid_type") }
    if (out.toSet().size != out.size) admBad(ptr, "duplicate")
    return out
}

/**
 * The limits object of a preset or of a user. `ADMIN` among the creatable roles needs at least one assignable preset and the reverse; every
 * assignable preset exists, is not the preset itself ([selfCode]) and names no ADMIN among its own creatable roles (a delegated admin can
 * never mint another delegator).
 */
internal fun parseLimits(h: Handle, el: JsonElement?, ptr: String, selfCode: String?): AdminLimits {
    val o = el as? JsonObject ?: admBad(ptr, "invalid_type")
    o.keys.firstOrNull { it !in setOf("creatable_roles", "assignable_preset_codes", "scope_ceiling", "daily_create_limit") }?.let { admBad("$ptr/$it", "unknown_member") }
    val creatable = strings(o["creatable_roles"], "$ptr/creatable_roles", PRESET_ROLES.size)
    creatable.withIndex().firstOrNull { it.value !in PRESET_ROLES }?.let { admBad("$ptr/creatable_roles/${it.index}", "invalid_value", "one of ${PRESET_ROLES.joinToString(", ")}") }
    val assignable = strings(o["assignable_preset_codes"], "$ptr/assignable_preset_codes", 50)
    val ceiling = when (val c = o["scope_ceiling"]) {
        null -> "wing"
        else -> (c as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it in SCOPE_CEILINGS } ?: admBad("$ptr/scope_ceiling", "invalid_value", "one of ${SCOPE_CEILINGS.joinToString(", ")}")
    }
    val daily = when (val d = o["daily_create_limit"]) {
        null, is JsonNull -> null
        else -> (d as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull()?.takeIf { it in 1..100000 } ?: admBad("$ptr/daily_create_limit", "out_of_range")
    }
    if (("ADMIN" in creatable) != assignable.isNotEmpty())
        admBad("$ptr/assignable_preset_codes", if (assignable.isEmpty()) "required" else "invalid", "ADMIN among the creatable roles and the assignable presets go together")
    for ((i, code) in assignable.withIndex()) {
        if (code == selfCode) admBad("$ptr/assignable_preset_codes/$i", "invalid", "a preset cannot give itself")
        val other = AdminProfiles.preset(h, code) ?: admBad("$ptr/assignable_preset_codes/$i", "unknown", "preset $code does not exist")
        if ("ADMIN" in other.limits.creatable) admBad("$ptr/assignable_preset_codes/$i", "invalid", "preset $code can itself create ADMIN users, so it cannot be delegated")
    }
    return AdminLimits(PRESET_ROLES.filter { it in creatable }, assignable.sorted(), ceiling, daily)
}

private val NAME_EN = Col("name_en", Kind.TEXT, min = 1, max = 80)
private val NAME_BN = Col("name_bn", Kind.TEXT, nullable = true, max = 80)
private val DESCRIPTION = Col("description", Kind.TEXT, nullable = true, max = 500)
private val STATUS = Col("status", Kind.ENUM, values = setOf("active", "inactive"))

private fun ApplicationCall.presetCode(): String = parameters["code"]?.takeIf { PRESET_CODE_RE.matches(it) } ?: admBad("path.code")

private fun modulesJsonText(m: Map<String, String>) = JsonObject(m.mapValues { JsonPrimitive(it.value) }).toString()

private suspend fun createPreset(call: ApplicationCall, d: AdminMasterDeps) {
    val p = call.admPrincipal(setOf(Role.SUPERADMIN), "role preset changes")
    val f = call.admBody(setOf("code", "name_en", "name_bn", "description", "modules", "limits", "status", "change_reason"))
    for (m in listOf("code", "name_en", "modules")) if (!f.has(m)) admBad("body.$m", "required")
    val code = f.value(Col("code", Kind.TEXT, min = 3, max = 40, pattern = PRESET_CODE_RE)) as String
    val nameEn = (f.value(NAME_EN) as String).trim().ifEmpty { admBad("body.name_en", "required") }
    val nameBn = if (f.has("name_bn")) f.value(NAME_BN) as String? else null
    val description = if (f.has("description")) f.value(DESCRIPTION) as String? else null
    val modules = parseModules(f.obj["modules"], "body.modules")
    val status = if (f.has("status")) f.value(STATUS) as String else "active"
    val reason = f.reason(true)!!
    val ctx = d.ctx(call, p)
    val out = admWrite {
        d.db.jdbi.inTransaction<RolePresetRow, Exception> { h ->
            val limits = if (f.has("limits")) parseLimits(h, f.obj["limits"], "body.limits", code) else AdminLimits(emptyList(), emptyList(), "wing", null)
            h.createUpdate(
                "INSERT INTO app.role_preset (code, name_en, name_bn, description, modules, creatable_roles, assignable_preset_codes, scope_ceiling, daily_create_limit, status, created_by, updated_by) " +
                    "VALUES (:code, :en, :bn, :ds, CAST(:m AS jsonb), COALESCE(string_to_array(NULLIF(:cr, ''), ','), '{}'::text[]), COALESCE(string_to_array(NULLIF(:asg, ''), ','), '{}'::text[]), :sc, CAST(:d AS int), :st, :by, :by)",
            ).bind("code", code).bind("en", nameEn).bindAny("bn", nameBn).bindAny("ds", description).bind("m", modulesJsonText(modules)).bind("cr", limits.creatable.joinToString(","))
                .bind("asg", limits.assignable.joinToString(",")).bind("sc", limits.ceiling).bindAny("d", limits.dailyLimit).bind("st", status).bind("by", p.userId).execute()
            val row = AdminProfiles.preset(h, code)!!
            ctx.audit(h, "role_preset", code, "create", null, row.json(), reason)
            row
        }
    }
    call.admRespond(HttpStatusCode.Created, out.json(), out.version)
}

/**
 * `PUT /v1/admin/role-presets/{code}` (SUPERADMIN, `If-Match`): changes the members sent. With `propagate` (default true) every user bound to
 * the preset and not customised gets the new modules and limits in the same transaction (each with its own `user_access` audit row and a
 * scope-version bump); customised users are listed and left alone. A preset is never deleted: `status` inactive stops new use.
 */
private suspend fun updatePreset(call: ApplicationCall, d: AdminMasterDeps) {
    val p = call.admPrincipal(setOf(Role.SUPERADMIN), "role preset changes")
    val code = call.presetCode()
    val f = call.admBody(setOf("name_en", "name_bn", "description", "modules", "limits", "status", "propagate", "change_reason"))
    val ifMatch = call.admIfMatch()
    val reason = f.reason(true)!!
    val propagate = if (f.has("propagate")) f.value(Col("propagate", Kind.BOOL)) as Boolean else true
    val nameEn = if (f.has("name_en")) (f.value(NAME_EN) as String).trim().ifEmpty { admBad("body.name_en", "required") } else null
    val modules = if (f.has("modules")) parseModules(f.obj["modules"], "body.modules") else null
    val status = if (f.has("status")) f.value(STATUS) as String else null
    val ctx = d.ctx(call, p)
    val out = admWrite {
        d.db.jdbi.inTransaction<JsonObject, Exception> { h ->
            val cur = AdminProfiles.preset(h, code, lock = true) ?: admNotFound()
            if (cur.version != ifMatch) throw AdminSupport.preconditionFailed()
            val limits = if (f.has("limits")) parseLimits(h, f.obj["limits"], "body.limits", code) else cur.limits
            val nameBn = if (f.has("name_bn")) f.value(NAME_BN) as String? else cur.nameBn
            val description = if (f.has("description")) f.value(DESCRIPTION) as String? else cur.description
            h.createUpdate(
                "UPDATE app.role_preset SET name_en = :en, name_bn = :bn, description = :ds, modules = CAST(:m AS jsonb), creatable_roles = COALESCE(string_to_array(NULLIF(:cr, ''), ','), '{}'::text[]), " +
                    "assignable_preset_codes = COALESCE(string_to_array(NULLIF(:asg, ''), ','), '{}'::text[]), scope_ceiling = :sc, daily_create_limit = CAST(:d AS int), status = :st, updated_by = :by WHERE id = :id",
            ).bind("en", nameEn ?: cur.nameEn).bindAny("bn", nameBn).bindAny("ds", description).bind("m", modulesJsonText(modules ?: cur.modules)).bind("cr", limits.creatable.joinToString(","))
                .bind("asg", limits.assignable.joinToString(",")).bind("sc", limits.ceiling).bindAny("d", limits.dailyLimit).bind("st", status ?: cur.status).bind("by", p.userId).bind("id", cur.id).execute()
            val now = AdminProfiles.preset(h, code)!!
            ctx.audit(h, "role_preset", code, "update", cur.json(), now.json(), reason)
            val bound = h.createQuery("SELECT user_id, customised FROM app.user_admin_profile WHERE preset_id = :p ORDER BY user_id").bind("p", cur.id)
                .map { rs, _ -> rs.getLong(1) to rs.getBoolean(2) }.list()
            val propagated = ArrayList<Long>()
            if (propagate && (now.modules != cur.modules || now.limits != cur.limits)) {
                for ((uid, customised) in bound) if (!customised) { AdminProfiles.applyPreset(h, ctx, uid, now, reason); propagated += uid }
                ctx.audit(h, "role_preset", code, "propagate", null, JsonObject(mapOf("user_ids" to JsonArray(propagated.map { JsonPrimitive(it) }))), reason)
            }
            JsonObject(mapOf(
                "preset" to AdminProfiles.preset(h, code)!!.json(),
                "propagated_user_ids" to JsonArray(propagated.map { JsonPrimitive(it) }),
                "skipped_customised_user_ids" to JsonArray(bound.filter { it.second }.map { JsonPrimitive(it.first) }),
            ))
        }
    }
    call.admRespond(HttpStatusCode.OK, out, ((out["preset"] as JsonObject)["version"] as JsonPrimitive).content.toInt())
}

private val PRESET_READERS = setOf(Role.ADMIN, Role.SUPERADMIN)

/** `GET/POST /v1/admin/role-presets`, `GET/PUT /v1/admin/role-presets/{code}`, `GET /v1/admin/role-presets/{code}/users` (tag admin-role-presets, module `users`). */
fun Route.rolePresetRoutes(d: AdminMasterDeps) {
    authenticated(d.guard) {
        get("/admin/role-presets") {
            call.admPrincipal(PRESET_READERS, "role presets")
            val status = call.admStatus(setOf("active", "inactive"))
            val items = d.db.jdbi.withHandle<List<RolePresetRow>, Exception> { h -> AdminProfiles.presets(h, status) }
            call.admRespond(HttpStatusCode.OK, JsonObject(mapOf("items" to JsonArray(items.map { it.json() }), "next_cursor" to JsonNull)))
        }
        post("/admin/role-presets") { createPreset(call, d) }
        get("/admin/role-presets/{code}") {
            call.admPrincipal(PRESET_READERS, "role presets")
            val code = call.presetCode()
            val row = d.db.jdbi.withHandle<RolePresetRow?, Exception> { h -> AdminProfiles.preset(h, code) } ?: admNotFound()
            call.admRespond(HttpStatusCode.OK, row.json(), row.version)
        }
        put("/admin/role-presets/{code}") { updatePreset(call, d) }
        get("/admin/role-presets/{code}/users") {
            call.admPrincipal(PRESET_READERS, "role presets")
            val code = call.presetCode()
            val items = d.db.jdbi.withHandle<List<JsonObject>, Exception> { h ->
                val preset = AdminProfiles.preset(h, code) ?: admNotFound()
                h.createQuery(
                    "SELECT u.id, u.username, u.full_name, u.status, f.customised FROM app.user_admin_profile f JOIN app.app_user u ON u.id = f.user_id WHERE f.preset_id = :p ORDER BY u.username LIMIT 500",
                ).bind("p", preset.id).mapToMap().list().map { r ->
                    JsonObject(mapOf("user_id" to jv(r["id"]), "username" to jv(r["username"]), "full_name" to jv(r["full_name"]), "status" to jv(r["status"]), "customised" to jv(r["customised"])))
                }
            }
            call.admRespond(HttpStatusCode.OK, JsonObject(mapOf("items" to JsonArray(items), "next_cursor" to JsonNull)))
        }
    }
}
