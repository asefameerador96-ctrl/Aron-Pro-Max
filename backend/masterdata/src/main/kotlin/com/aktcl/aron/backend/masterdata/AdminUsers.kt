package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronPrincipal
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.Reach
import com.aktcl.aron.backend.platform.authenticated
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jdbi.v3.core.Handle
import java.security.SecureRandom
import java.time.LocalDate

private val PHONE_RE = Regex("^01[3-9][0-9]{8}$")
private val USERNAME_RE = Regex("^[A-Za-z][A-Za-z0-9._-]{2,39}$")
private val MEMO_USERNAME_RE = MasterRules.MEMO_USERNAME
private val ROLE_VALUES = Role.entries.map { it.wire }.toSet()
private val SENIOR = setOf(Role.ADMIN, Role.SUPERADMIN)
/**
 * Internal service roles (docs/34 s1: not portal levels) and the retired TOP: only a SUPERADMIN creates, re-roles or
 * resets them. An ADMIN holding users:w and credentials:w manages every portal level below ADMIN, NATIONAL and BRAND
 * included (lead ruling D-AUTHZ-ADMIN-CREDS-01); ADMIN and SUPERADMIN logins stay SUPERADMIN-only ([SENIOR]).
 */
private val SUPERADMIN_MANAGED = setOf(Role.ANALYST, Role.SUPPORT, Role.TOP)

/** Users in reach: the home zone or a live route assignment lies in a zone of the caller's reach. */
private val userReach: (Reach, Geo) -> Pred? = { reach, _ ->
    if (reach.national) null else if (reach.zoneIds.isEmpty()) Pred.NONE else Pred(
        "(t.home_zone_id IN (<r_ids>) OR EXISTS (SELECT 1 FROM app.route_assignment a JOIN app.route r ON r.id = a.route_id WHERE a.user_id = t.id AND a.ended_at IS NULL AND r.zone_id IN (<r_ids>)))",
        mapOf("r_ids" to reach.zoneIds.toList()),
    )
}

private fun userJson(r: Map<String, Any?>, p: AronPrincipal) = JsonObject(mapOf(
    "id" to jv(r["id"]), "username" to jv(r["username"]), "full_name" to jv(r["full_name"]), "role" to jv(r["role"]),
    "designation" to jv(r["designation"]), "employee_code" to jv(r["employee_code"]),
    "phone" to jv(if (p.pii) r["phone"] else null), "email" to jv(r["email"]), "locale" to jv(r["locale"]), "home_zone_id" to jv(r["home_zone_id"]),
    "status" to jv(r["status"]), "mfa_enabled" to jv(r["mfa_enabled"]), "pilot" to jv(r["pilot"]), "last_login_at" to jv(r["last_login_at"]),
    "created_at" to jv(r["created_at"]), "updated_at" to jv(r["updated_at"]), "version" to jv(r["version"]),
))

private fun roleOf(v: Any?): Role? = Role.entries.firstOrNull { it.wire == v }

private fun Handle.revokeFull(userId: Any?, reason: String, now: java.time.Instant) {
    createUpdate("UPDATE app.refresh_family SET revoked_at = :at, revoke_reason = :r WHERE user_id = :u AND grant_kind = 'full' AND revoked_at IS NULL")
        .bind("at", odt(now)).bind("r", reason).bind("u", userId).execute()
}

internal val USER = MasterEntity(
    audit = "user", table = "app.app_user", statuses = setOf("active", "disabled"), createReason = false,
    cols = listOf(
        Col("username", Kind.TEXT, required = true, onPatch = false, min = 3, max = 40, pattern = USERNAME_RE),
        Col("full_name", Kind.TEXT, required = true, min = 1, max = 120),
        Col("role", Kind.ENUM, required = true, values = ROLE_VALUES),
        Col("designation", Kind.TEXT, nullable = true, max = 60),
        Col("employee_code", Kind.TEXT, nullable = true, max = 40),
        Col("phone", Kind.TEXT, nullable = true, pattern = PHONE_RE, digits = true, phone = true),
        Col("email", Kind.TEXT, nullable = true, max = 120),
        Col("locale", Kind.ENUM, required = true, values = setOf("bn", "en")),
        Col("home_zone_id", Kind.LONG, nullable = true, min = 1),
        Col("status", Kind.ENUM, onCreate = false, values = setOf("active", "disabled")),
        Col("pilot", Kind.BOOL),
    ),
    reach = userReach, zoneCol = "home_zone_id", searchCols = listOf("username", "full_name"),
    out = { r, p -> userJson(r, p) },
    validate = { h, ctx, merged, cur, changes ->
        val newRole = roleOf(merged["role"])!!
        val curRole = cur?.let { roleOf(it["role"]) }
        // D-AUTHZ-ADMIN-CREDS-01 and D-WEBADMIN-03 (V0393): an ADMIN manages the roles its admin profile names (no profile = every portal level below
        // ADMIN, as before); SUPERADMIN and the internal service roles are the Super Admin's (an ADMIN would otherwise mint itself a SUPPORT login
        // with reach outside its module grants). The role the user has and the role it is given are both judged.
        val curId = (cur?.get("id") as Number?)?.toLong()
        if (curRole != null) AdminProfiles.requireMayManage(h, ctx.p, curRole, curId)
        if (curRole != newRole) AdminProfiles.requireMayManage(h, ctx.p, newRole, curId)
        if (cur == null) AdminProfiles.requireUnderDailyLimit(h, ctx.p)
        if (cur != null && cur["id"] == ctx.p.userId && ("role" in changes && changes["role"] != cur["role"] || changes["status"] == "disabled"))
            throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "you cannot change your own role or disable yourself")
        if (cur == null || "role" in changes && changes["role"] != cur["role"]) {
            // D-ROLES-02: TOP is retired (NATIONAL replaces it); a new role code is usable once its migration landed.
            if (newRole == Role.TOP) admBad("body.role", "retired", "TOP is retired; use NATIONAL")
            if (h.count("SELECT count(*) FROM app.role_def WHERE role = :r", "r" to newRole.wire) == 0L)
                admBad("body.role", "not_available", "${newRole.wire} is not available yet (its migration has not landed)")
        }
        if (newRole in setOf(Role.SR, Role.AMO) && !MEMO_USERNAME_RE.matches(merged["username"] as String))
            admBad("body.username", "memo_username", "SR and AMO usernames are 3 to 32 lower-case letters and digits (memo numbers embed them)")
        // B2 (push 1b): the installed app (before the release that carries the relaxed memo rule) throws on a 3-character username, so such a rep could not sell.
        // Create, or a role change into SR/AMO, of a short username is refused until cfg.release.short_rep_id_version_code says that release is the minimum.
        if (newRole in setOf(Role.SR, Role.AMO) && (merged["username"] as String).length < 4 && (cur == null || roleOf(cur["role"]) != newRole) && !shortRepIdAllowed(h, newRole))
            admBad("body.username", "needs_app_release",
                "an SR or AMO username of 3 characters needs the app release that accepts it; set cfg.release.short_rep_id_version_code once that release is the minimum app version (cfg.release.min_version_code)")
        if (merged["home_zone_id"] != null && (cur == null || "home_zone_id" in changes)) {
            val z = merged["home_zone_id"] as Long
            val ok = ctx.reach.coversZone(z) && h.count("SELECT count(*) FROM app.zone WHERE id = :z AND status = 'active'", "z" to z) > 0
            if (!ok) admBad("body.home_zone_id", "unknown_zone", "the zone does not exist or is outside your reach")
        }
    },
    derive = { _, ctx, _, cur, changes, _ ->
        if (cur == null) emptyMap() else buildMap {
            if ("status" in changes) put("disabled_at", if (changes["status"] == "disabled") odt(ctx.now) else null)
            if (changes.keys.any { it == "role" || it == "status" || it == "home_zone_id" }) put("scope_version", (cur["scope_version"] as Number).toLong() + 1)
        }
    },
    after = { h, ctx, row, cur, changes, _ ->
        if (cur != null && changes["status"] == "disabled") h.revokeFull(row["id"], "user_disabled", ctx.now)
        // D-ROLES-02: a new role starts with a new login; no session of the old role refreshes into it.
        else if (cur != null && "role" in changes && changes["role"] != cur["role"]) h.revokeFull(row["id"], "admin_force_logout", ctx.now)
        // Checker row 2 (N3): module grants and brand scopes belong to the role they were given for; a role change drops
        // them (the user row's audit image records the change), so a later change back starts from nothing (fail closed).
        if (cur != null && "role" in changes && changes["role"] != cur["role"]) {
            // Each dropped set has its own audit row (round 2, N-c: every grant change is audited, docs/34 s1).
            for ((t, col) in listOf("user_module_grant" to "module || ':' || access", "user_brand_scope" to "brand_id::text", "user_admin_profile" to "coalesce(preset_id::text, 'none')")) {
                if (h.count("SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = 'app' AND c.relname = :t", "t" to t) == 0L) continue
                val dropped = h.createQuery("DELETE FROM app.$t WHERE user_id = :u RETURNING $col").bind("u", row["id"]).mapTo(String::class.java).list().sorted()
                if (dropped.isNotEmpty()) ctx.audit(h, t, row["id"].toString(), "drop_on_role_change", JsonArray(dropped.map { JsonPrimitive(it) }), null,
                    "role changed from ${cur["role"]} to ${changes["role"]}")
            }
        }
    },
)

private fun tempPassword(): String {
    val rng = SecureRandom()
    val upper = "ABCDEFGHJKLMNPQRSTUVWXYZ"; val lower = "abcdefghijkmnpqrstuvwxyz"; val digit = "23456789"
    val all = upper + lower + digit
    val chars = mutableListOf(upper[rng.nextInt(upper.length)], lower[rng.nextInt(lower.length)], digit[rng.nextInt(digit.length)])
    repeat(11) { chars += all[rng.nextInt(all.length)] }
    chars.shuffle(rng)
    return chars.joinToString("")
}

private suspend fun createUser(call: ApplicationCall, d: AdminMasterDeps) {
    val p = call.admPrincipal(MASTER_WRITERS, "user changes")
    val f = call.admBody(USER.allowedCreate)
    val vals = f.read(USER.cols, true)
    val ctx = d.ctx(call, p)
    val temp = tempPassword()
    val hash = d.hashPassword(temp)
    val row = admWrite {
        d.db.jdbi.inTransaction<Map<String, Any?>, Exception> { h ->
            // V0353: the expiry the answer names is stored, and the login enforces it (D-REAL-ACCOUNTS-07).
            adminInsert(h, ctx, USER, vals, f, null, mapOf("password_hash" to hash, "must_change_password" to true, "temp_password_expires_at" to odt(ctx.now.plusSeconds(d.tempPasswordTtlH() * 3600))))
        }
    }
    call.admRespond(
        HttpStatusCode.Created,
        JsonObject(mapOf(
            "user" to userJson(row, p), "temporary_password" to JsonPrimitive(temp),
            "temporary_password_expires_at" to jv(ctx.now.plusSeconds(d.tempPasswordTtlH() * 3600)),
        )),
        (row["version"] as Number).toInt(),
    )
}

// ---- credentials -------------------------------------------------------------------------------------------------

private val CRED_ACTIONS = setOf("reset_password", "unlock", "force_logout", "reset_mfa")

private suspend fun credentials(call: ApplicationCall, d: AdminMasterDeps) {
    val p = call.admPrincipal(setOf(Role.TSO, Role.SUPPORT, Role.ADMIN, Role.SUPERADMIN), "credential actions")
    val id = call.admId()
    val f = call.admBody(setOf("action", "reason"))
    val action = Col("action", Kind.ENUM, values = CRED_ACTIONS).let { if (!f.has("action")) admBad("body.action", "required"); f.value(it) as String }
    val reason = f.reason(true, "reason")
    if (p.role == Role.TSO && action !in setOf("reset_password", "unlock")) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "a TSO may reset passwords and unlock only")
    if (action == "reset_mfa" && p.role !in setOf(Role.ADMIN, Role.SUPERADMIN)) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "only an ADMIN resets MFA")
    val ctx = d.ctx(call, p)
    val temp = if (action == "reset_password") tempPassword() else null
    val hash = temp?.let { d.hashPassword(it) }
    val out = admWrite {
        d.db.jdbi.inTransaction<JsonObject, Exception> { h ->
            val u = ctx.visibleRow(h, USER, id, true) ?: admNotFound()
            val role = roleOf(u["role"])!!
            if (p.role == Role.TSO && role !in setOf(Role.SR, Role.AMO)) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "a TSO acts on SR and AMO users only")
            if (role in SENIOR && p.role !in SENIOR) throw ApiProblem(ProblemCode.ERR_AUTHZ_ROLE_ABOVE_GRANT, "only a SUPERADMIN acts on ADMIN and SUPERADMIN users")
            // D-WEBADMIN-03 (V0393): an ADMIN resets only logins of the roles its admin profile names.
            AdminProfiles.requireMayManage(h, p, role, id, "acts on")
            // D-AUTHZ-ADMIN-CREDS-01: a reset hands over the account; the internal service roles are the Super Admin's.
            if (role in SUPERADMIN_MANAGED && p.role != Role.SUPERADMIN) throw ApiProblem(ProblemCode.ERR_AUTHZ_ROLE_ABOVE_GRANT, "only a SUPERADMIN acts on ANALYST and SUPPORT users")
            when (action) {
                "reset_password" -> {
                    h.createUpdate("UPDATE app.app_user SET password_hash = :h, must_change_password = true, password_changed_at = NULL, temp_password_expires_at = :exp, scope_version = scope_version + 1 WHERE id = :id")
                        .bind("h", hash).bind("exp", odt(ctx.now.plusSeconds(d.tempPasswordTtlH() * 3600))).bind("id", id).execute()
                    h.revokeFull(id, "password_changed", ctx.now)
                    unlock(h, u["username"] as String)
                }
                "unlock" -> { unlock(h, u["username"] as String); unlockMfa(h, id) }
                "force_logout" -> {
                    h.revokeFull(id, "admin_force_logout", ctx.now)
                    h.createUpdate("UPDATE app.app_user SET scope_version = scope_version + 1 WHERE id = :id").bind("id", id).execute()
                }
                else -> {
                    h.createUpdate("DELETE FROM app.mfa_secret WHERE user_id = :id").bind("id", id).execute()
                    unlockMfa(h, id)
                    h.createUpdate("UPDATE app.app_user SET mfa_enabled = false, scope_version = scope_version + 1 WHERE id = :id").bind("id", id).execute()
                    h.revokeFull(id, "admin_force_logout", ctx.now)
                }
            }
            // D-AUTHZ-ADMIN-CREDS-01: every reset names the target's role (the actor and the reason are the row's own).
            ctx.audit(h, "user", id.toString(), "credentials.$action", null, JsonObject(mapOf("action" to JsonPrimitive(action), "target_role" to JsonPrimitive(role.wire))), reason)
            JsonObject(buildMap {
                put("action", JsonPrimitive(action)); put("done_at", jv(ctx.now))
                if (temp != null) { put("temporary_password", JsonPrimitive(temp)); put("temporary_password_expires_at", jv(ctx.now.plusSeconds(d.tempPasswordTtlH() * 3600))) }
            })
        }
    }
    call.admRespond(HttpStatusCode.OK, out)
}

/** Lockout keys start with the lower-cased username (`username`, `username|device`, `username|device|ip`). */
private fun unlock(h: Handle, username: String) {
    val u = username.lowercase().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
    h.createUpdate("DELETE FROM app.auth_lockout WHERE lower(lock_key) = :u OR lower(lock_key) LIKE :p").bind("u", username.lowercase()).bind("p", "$u|%").execute()
}

/** The TOTP step's lockout (backend-core F-WEB-043, key `mfa|<user id>`): cleared by unlock and by reset_mfa. */
private fun unlockMfa(h: Handle, userId: Long) {
    h.createUpdate("DELETE FROM app.auth_lockout WHERE lock_key = :k").bind("k", "mfa|$userId").execute()
}

// ---- scope -------------------------------------------------------------------------------------------------------

// `house` from contract 1.7.0 (D-SCOPE-TREE-01): the node reaches the zones whose zone.house_id it is (ReachCalculator).
private val SCOPE_TYPES = setOf("national", "wing", "division", "territory", "house", "zone")
private val SCOPE_TABLES = mapOf("wing" to "app.wing", "division" to "app.division", "territory" to "app.territory", "house" to "app.house", "zone" to "app.zone")

private fun scopeNodes(h: Handle, userId: Long, today: LocalDate): List<Map<String, Any?>> =
    h.createQuery("SELECT node_type, node_id, valid_from, valid_to FROM app.user_scope WHERE user_id = :u AND (valid_to IS NULL OR valid_to > :t) ORDER BY valid_from, node_type, node_id LIMIT 100")
        .bind("u", userId).bind("t", today).mapToMap().list()

private fun scopeJson(h: Handle, userId: Long, today: LocalDate): JsonObject {
    val sv = h.scalarLong("SELECT scope_version FROM app.app_user WHERE id = :u", "u" to userId)
    return JsonObject(mapOf(
        "user_id" to JsonPrimitive(userId), "scope_version" to JsonPrimitive(sv),
        "nodes" to JsonArray(scopeNodes(h, userId, today).map { n ->
            JsonObject(mapOf("node_type" to jv(n["node_type"]), "node_id" to jv(n["node_id"]), "valid_from" to jv(n["valid_from"]), "valid_to" to jv(n["valid_to"])))
        }),
    ))
}

private suspend fun getScope(call: ApplicationCall, d: AdminMasterDeps) {
    val p = call.admPrincipal(USER_READERS, "user scope")
    val id = call.admId()
    val ctx = d.ctx(call, p)
    val out = d.db.jdbi.withHandle<JsonObject, Exception> { h ->
        ctx.visibleRow(h, USER, id, false) ?: admNotFound()
        scopeJson(h, id, ctx.today)
    }
    call.admRespond(HttpStatusCode.OK, out)
}

private suspend fun putScope(call: ApplicationCall, d: AdminMasterDeps) {
    val p = call.admPrincipal(MASTER_WRITERS, "user scope changes")
    val id = call.admId()
    val f = call.admBody(setOf("valid_from", "nodes", "change_reason"))
    if (!f.has("valid_from")) admBad("body.valid_from", "required")
    val from = parseDate("body.valid_from", f.obj["valid_from"]) ?: admBad("body.valid_from")
    val arr = f.obj["nodes"] as? JsonArray ?: admBad("body.nodes", "required")
    if (arr.size > 100) admBad("body.nodes", "length")
    val wanted = arr.mapIndexed { i, el ->
        val o = el as? JsonObject ?: admBad("body.nodes/$i", "invalid_type")
        o.keys.firstOrNull { it !in setOf("node_type", "node_id", "valid_to") }?.let { admBad("body.nodes/$i/$it", "unknown_member") }
        val nf = Fields(o, setOf("node_type", "node_id", "valid_to"))
        if (!nf.has("node_type")) admBad("body.nodes/$i/node_type", "required")
        if (!nf.has("node_id")) admBad("body.nodes/$i/node_id", "required")
        val type = nf.value(Col("node_type", Kind.ENUM, values = SCOPE_TYPES)) as String
        val nid = nf.value(Col("node_id", Kind.LONG, min = 0)) as Long
        if ((type == "national") != (nid == 0L)) admBad("body.nodes/$i/node_id", "scope_mismatch", "national has node_id 0 and every other type a node id")
        // valid_to (contract v1.3, R20) is an EXCLUSIVE end: the first Dhaka business date the node is no longer in scope.
        val to = o["valid_to"]?.takeIf { it !is JsonNull }?.let { parseDate("body.nodes/$i/valid_to", it) }
        if (to != null && !to.isAfter(from)) admBad("body.nodes/$i/valid_to", "before_valid_from", "valid_to is exclusive and must be after valid_from")
        Triple(type, nid, to)
    }
    if (wanted.map { it.first to it.second }.toSet().size != wanted.size) admBad("body.nodes", "duplicate_node")
    val reason = f.reason(true)
    val ctx = d.ctx(call, p)
    if (from.isBefore(ctx.today)) throw ApiProblem(ProblemCode.ERR_MASTER_EFFECTIVE_DATE_PAST, "the scope change must take effect today or later", errors = listOf(FieldError("body.valid_from", "past")))
    val out = admWrite {
        d.db.jdbi.inTransaction<JsonObject, Exception> { h ->
            val u = ctx.visibleRow(h, USER, id, true) ?: admNotFound()
            val role = roleOf(u["role"])!!
            // Contract 1.7.0 PUT /v1/admin/users/{id}/scope: ADMIN, SUPERADMIN and the internal service roles are the Super Admin's here too; since V0393 an
            // ADMIN re-scopes only the roles its admin profile names, and gives no node above its scope ceiling (D-WEBADMIN-03/04).
            AdminProfiles.requireMayManage(h, p, role, id)
            if (role == Role.SR) admBad("body.nodes", "scope_not_applicable", "an SR's reach comes from route assignments, not scope nodes")
            val geo = d.geo.geoCovering()
            for ((i, n) in wanted.withIndex()) {
                val (type, nid) = n
                if (type == "national") {
                    if (!ctx.reach.national) throw ApiProblem(ProblemCode.ERR_OUT_OF_SCOPE, "national scope needs national reach")
                    // D-ROLES-02 (checker row 2, round 2): a national login is the Super Admin's to give (docs/34 s1).
                    if (p.role != Role.SUPERADMIN) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "only a SUPERADMIN gives national scope")
                    continue
                }
                AdminProfiles.requireScopeLevel(h, p, type)
                // An inactive (merged or closed) house is not offered by the scope tree (D-SCOPE-TREE-01) and is not given either.
                val exists = h.count("SELECT count(*) FROM ${SCOPE_TABLES.getValue(type)} WHERE id = :i" + if (type == "house") " AND status = 'active'" else "", "i" to nid) > 0
                if (!exists || (!ctx.reach.national && geo.zonesUnder(type, nid).none { it in ctx.reach.zoneIds })) admBad("body.nodes/$i/node_id", "unknown_node", "the node does not exist or is outside your reach")
            }
            val pending = wanted.associate { (it.first to it.second) to it.third }.toMutableMap()
            val existing = h.createQuery("SELECT id, node_type, node_id, valid_from, valid_to FROM app.user_scope WHERE user_id = :u AND (valid_to IS NULL OR valid_to > :f) ORDER BY id FOR UPDATE")
                .bind("u", id).bind("f", from).mapToMap().list()
            val before = ArrayList<JsonElement>(); val after = ArrayList<JsonElement>()
            fun node(r: Map<String, Any?>) = JsonObject(mapOf("node_type" to jv(r["node_type"]), "node_id" to jv(r["node_id"]), "valid_from" to jv(r["valid_from"]), "valid_to" to jv(r["valid_to"])))
            for (row in existing) {
                val key = (row["node_type"] as String) to (row["node_id"] as Number).toLong()
                val rf = (row["valid_from"] as java.sql.Date).toLocalDate()
                val rt = (row["valid_to"] as java.sql.Date?)?.toLocalDate()
                val inNew = key in pending
                val wantedTo = pending[key]
                if (!rf.isAfter(from)) {
                    if (inNew) {
                        pending.remove(key)
                        if (rt != wantedTo) {
                            before += node(row)
                            h.createUpdate("UPDATE app.user_scope SET valid_to = :t WHERE id = :i").bind("t", wantedTo).bind("i", row["id"]).execute()
                            after += JsonObject(mapOf("node_type" to jv(row["node_type"]), "node_id" to jv(row["node_id"]), "valid_from" to jv(row["valid_from"]), "valid_to" to jv(wantedTo)))
                        }
                    } else {
                        before += node(row)
                        if (rf == from) h.createUpdate("DELETE FROM app.user_scope WHERE id = :i").bind("i", row["id"]).execute()
                        else h.createUpdate("UPDATE app.user_scope SET valid_to = :t WHERE id = :i").bind("t", from).bind("i", row["id"]).execute()
                    }
                } else {
                    before += node(row); h.createUpdate("DELETE FROM app.user_scope WHERE id = :i").bind("i", row["id"]).execute()
                }
            }
            for ((key, to) in pending) {
                val (type, nid) = key
                h.createUpdate("INSERT INTO app.user_scope (user_id, node_type, node_id, valid_from, valid_to, created_by, reason) VALUES (:u, :t, :n, :f, :to, :by, :r)")
                    .bind("u", id).bind("t", type).bind("n", nid).bind("f", from).bind("to", to).bind("by", p.userId).bind("r", reason).execute()
                after += JsonObject(mapOf("node_type" to JsonPrimitive(type), "node_id" to JsonPrimitive(nid), "valid_from" to JsonPrimitive(from.toString()), "valid_to" to jv(to)))
            }
            if (before.isNotEmpty() || after.isNotEmpty()) {
                h.createUpdate("UPDATE app.app_user SET scope_version = scope_version + 1 WHERE id = :u").bind("u", id).execute()
                ctx.audit(h, "user_scope", id.toString(), "put", JsonArray(before), JsonArray(after), reason)
            }
            scopeJson(h, id, ctx.today)
        }
    }
    call.admRespond(HttpStatusCode.OK, out)
}

/** `GET/POST /v1/admin/users`, `GET/PATCH /v1/admin/users/{id}`, `GET/PUT .../scope`, `POST .../credentials` (tag admin-users; the permission matrix is not here). */
fun Route.adminUsersRoutes(d: AdminMasterDeps) {
    authenticated(d.guard) {
        get("/admin/users") {
            val p = call.admPrincipal(USER_READERS, "users")
            val role = call.request.queryParameters["role"]?.also { if (it !in ROLE_VALUES) admBad("query.role") }
            call.admRespond(HttpStatusCode.OK, adminList(call, d, p, USER, extraWhere = role?.let { "t.role = :role" to mapOf("role" to it) }))
        }
        post("/admin/users") { createUser(call, d) }
        get("/admin/users/{id}") { val p = call.admPrincipal(USER_READERS, "users"); adminGet(call, d, p, USER, call.admId()) }
        patch("/admin/users/{id}") { val p = call.admPrincipal(MASTER_WRITERS, "user changes"); adminPatch(call, d, p, USER, call.admId()) }
        get("/admin/users/{id}/scope") { getScope(call, d) }
        put("/admin/users/{id}/scope") { putScope(call, d) }
        post("/admin/users/{id}/credentials") { credentials(call, d) }
    }
}

/** The global value of a cfg key now (registry default when no value is set), read in the caller's transaction. */
private fun cfgGlobal(h: Handle, key: String): kotlinx.serialization.json.JsonElement? =
    h.createQuery(
        "SELECT COALESCE(v.value, k.default_value)::text FROM app.cfg_key k LEFT JOIN app.cfg_value v ON v.key = k.key AND v.scope_type = 'global' " +
            "AND v.effective_from <= now() AND (v.effective_to IS NULL OR v.effective_to > now()) WHERE k.key = :k AND k.retired_at IS NULL ORDER BY v.effective_from DESC NULLS LAST LIMIT 1",
    ).bind("k", key).mapTo(String::class.java).findOne().orElse(null)?.let { kotlinx.serialization.json.Json.parseToJsonElement(it) }

/**
 * B2: may an SR/AMO user of fewer than 4 characters be created now? Only when `cfg.release.short_rep_id_version_code` names a release (> 0) and the configured
 * minimum version code of that role's app (`cfg.release.min_version_code`) is at least that release. Default: refuse. Used by the portal and the bulk loader.
 */
internal fun shortRepIdAllowed(h: Handle, role: Role): Boolean {
    val release = (cfgGlobal(h, "cfg.release.short_rep_id_version_code") as? JsonPrimitive)?.content?.toIntOrNull() ?: 0
    if (release <= 0) return false
    val flavour = if (role == Role.AMO) "amo" else "sr"
    val min = ((cfgGlobal(h, "cfg.release.min_version_code") as? kotlinx.serialization.json.JsonObject)?.get(flavour) as? JsonPrimitive)?.content?.toIntOrNull() ?: 0
    return min >= release
}
