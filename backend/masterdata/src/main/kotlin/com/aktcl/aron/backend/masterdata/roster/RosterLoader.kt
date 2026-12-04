package com.aktcl.aron.backend.masterdata.roster

import com.aktcl.aron.backend.masterdata.AccountsException
import com.aktcl.aron.backend.masterdata.MasterRules
import com.aktcl.aron.backend.masterdata.loader.MasterLoadCommand
import com.aktcl.aron.backend.masterdata.shortRepIdAllowed
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AuditLog
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.contract.Role
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jdbi.v3.core.Handle
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneId

/**
 * Loads the supervisor and portal roster (D-REAL-ACCOUNTS-04; closes mapping gap M14): AMO, TSO, DMO, WM, NATIONAL, BRAND, ADMIN, ANALYST and SUPPORT accounts
 * with their SERVER-SIDE scope (`app.user_scope`, `app.user_brand_scope`), from one CSV ([RosterCsv]).
 *
 * What it guarantees (each one is a test in `RosterLoaderTest`):
 *  - **dry run by default; apply needs `confirm` = the SHA-256 of the file**, so what is applied is the file the dry run judged;
 *  - **all or nothing**: one row error and nothing is applied; the whole apply is one transaction under an advisory lock;
 *  - **idempotent**: the same file again changes no row and bumps no version;
 *  - a new account has NO password (`password_hash` NULL, `must_change_password` true): it cannot log in until the first-password batch issues one;
 *  - an existing account of the same role gets its name, employee code, phone and e-mail updated (an empty cell leaves the stored value); its **password, MFA,
 *    role and status are never touched**; an account of another role is a row error, never an overwrite;
 *  - a scope change is effective-dated like `PUT /v1/admin/users/{id}/scope`: the old node is closed at `valid_from`, the new one starts there, `scope_version`
 *    is bumped (old tokens die), and a `user_scope` audit row holds the before and after nodes;
 *  - the national levels (NATIONAL, BRAND, ADMIN, ANALYST, SUPPORT) get NO `user_scope` row: [com.aktcl.aron.backend.masterdata.ReachCalculator] gives them
 *    national reach by role, and their existing rows are left alone. A BRAND user's brands go to `app.user_brand_scope`. An ADMIN holds no module until a
 *    SUPERADMIN grants one in the portal (fail closed);
 *  - **no value of the file leaves it**: the result, the errors file (`row N: <code>`), every exception and the audit rows carry counts, codes of OURS and ids.
 */
class RosterLoader(private val db: Database, private val clock: AronClock = AronClock.SYSTEM) {
    class Args(val file: Path, val apply: Boolean = false, val confirm: String? = null, val validFrom: LocalDate? = null, val errorsFile: Path? = null)

    class RoleCounts { var created = 0; var updated = 0; var unchanged = 0; var scopeChanged = 0 }

    class Result(
        val dryRun: Boolean, val applied: Boolean, val fileSha256: String, val validFrom: LocalDate, val rows: Int,
        /** Row error code to the number of rows that have it. */
        val errors: Map<String, Int>,
        val byRole: Map<String, RoleCounts>,
        /** Counts that do not stop a load: `zone_has_two_amos`, `zone_without_amo`, `territory_without_tso`, `status_differs_left_alone`. */
        val notes: Map<String, Int>,
    ) {
        val rowErrors: Int get() = errors.values.sum()

        fun lines(): List<String> = buildList {
            add("roster load: " + when { rowErrors > 0 -> "NOT APPLIED (row errors; nothing was changed)"; dryRun -> "DRY RUN (nothing was changed)"; else -> "applied" })
            add("file sha256: $fileSha256")
            add("valid from: $validFrom")
            add("rows: $rows, row errors: $rowErrors")
            errors.forEach { (k, n) -> add("error $k: $n") }
            byRole.forEach { (r, c) -> add("$r: created ${c.created}, updated ${c.updated}, unchanged ${c.unchanged}, scope changed ${c.scopeChanged}") }
            notes.forEach { (k, n) -> add("note $k: $n") }
            if (dryRun && rowErrors == 0) add("confirm token: $fileSha256")
        }

        fun render(): String = lines().joinToString("\n", postfix = "\n")
    }

    private class Existing(val id: Long, val role: String, val status: String, val fullName: String, val employeeCode: String?, val phone: String?, val email: String?, val homeZoneId: Long?)

    private class Plan(
        val role: Role, val username: String, val name: String, val employeeCode: String?, val phone: String?, val email: String?, val locale: String, val status: String,
        val scopeType: String?, val scopeIds: List<Long>, val brandIds: List<Long>, val existing: Existing?,
    )

    fun run(a: Args): Result {
        fun refuse(msg: String): Nothing = throw AccountsException(msg)
        if (!Files.isRegularFile(a.file)) refuse("--file is not a file")
        if (a.errorsFile != null && Files.exists(a.errorsFile)) refuse("the errors file already exists; it is never overwritten")
        val today = clock.now().atZone(ZoneId.of("Asia/Dhaka")).toLocalDate()
        val from = a.validFrom ?: today
        if (from.isBefore(today)) refuse("--valid-from must be today (Dhaka) or later")
        val sha = MasterLoadCommand.sha256(a.file)
        if (a.apply) {
            val given = a.confirm?.trim()?.lowercase().orEmpty()
            if (given.isEmpty()) refuse("--apply needs --confirm <the file sha256 the dry run printed>")
            if (!MessageDigest.isEqual(given.toByteArray(), sha.toByteArray())) refuse("--confirm does not match this file: run the dry run again; nothing was changed")
        }
        val rows = Files.newBufferedReader(a.file, StandardCharsets.UTF_8).use { RosterCsv.parse(it) }
        val rowErrors = sortedMapOf<Int, String>()
        val result = try {
            db.jdbi.inTransaction<Result, Exception> { h ->
                h.execute("SELECT pg_advisory_xact_lock($LOCK_KEY)")
                val notes = sortedMapOf<String, Int>()
                val plans = plan(h, rows, rowErrors, notes)
                val byRole = sortedMapOf<String, RoleCounts>()
                if (rowErrors.isEmpty()) {
                    for (p in plans) write(h, p, from, a.apply, byRole.getOrPut(p.role.wire) { RoleCounts() })
                    if (a.apply) {
                        AuditLog.write(
                            h, null, "roster", sha, "roster.load", null,
                            JsonObject(mapOf(
                                "file_sha256" to JsonPrimitive(sha), "valid_from" to JsonPrimitive(from.toString()), "rows" to JsonPrimitive(rows.size),
                                "roles" to JsonObject(byRole.mapValues { (_, c) ->
                                    JsonObject(mapOf(
                                        "created" to JsonPrimitive(c.created), "updated" to JsonPrimitive(c.updated), "unchanged" to JsonPrimitive(c.unchanged),
                                        "scope_changed" to JsonPrimitive(c.scopeChanged),
                                    ))
                                }),
                            )),
                            "roster load", null, via = "job",
                        )
                    }
                }
                Result(!a.apply, a.apply && rowErrors.isEmpty(), sha, from, rows.size, rowErrors.values.groupingBy { it }.eachCount().toSortedMap(), byRole, notes)
            }
        } catch (e: AccountsException) {
            throw e
        } catch (e: Throwable) {
            throw sanitize(e)
        }
        if (a.errorsFile != null && rowErrors.isNotEmpty()) {
            Files.writeString(a.errorsFile, rowErrors.entries.joinToString("\n", postfix = "\n") { "row ${it.key}: ${it.value}" }, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW)
        }
        return result
    }

    // ---- validation --------------------------------------------------------------------------------------------------------------------------

    private fun plan(h: Handle, rows: List<RosterCsv.Row>, errors: MutableMap<Int, String>, notes: MutableMap<String, Int>): List<Plan> {
        fun codes(table: String): Map<String, Long> =
            h.createQuery("SELECT code, id FROM app.$table").map { rs, _ -> rs.getString(1) to rs.getLong(2) }.list().toMap()
        val geo = mapOf("zone" to codes("zone"), "territory" to codes("territory"), "division" to codes("division"), "wing" to codes("wing"))
        val brands = h.createQuery("SELECT code, id FROM app.product_node WHERE level = 'brand' AND code IS NOT NULL").map { rs, _ -> rs.getString(1) to rs.getLong(2) }.list().toMap()
        val names = rows.map { it["username"].lowercase() }
        val existing = if (names.isEmpty()) emptyMap() else h.createQuery(
            "SELECT id, lower(username) AS u, role, status, full_name, employee_code, phone, email, home_zone_id FROM app.app_user WHERE lower(username) = ANY(:n)",
        ).bindArray("n", String::class.java, names.distinct()).map { rs, _ ->
            rs.getString("u") to Existing(
                rs.getLong("id"), rs.getString("role"), rs.getString("status"), rs.getString("full_name"), rs.getString("employee_code"), rs.getString("phone"),
                rs.getString("email"), rs.getObject("home_zone_id")?.let { (it as Number).toLong() },
            )
        }.list().toMap()
        val employeeCodes = rows.map { it["employee_code"] }.filter { it.isNotEmpty() }
        val codeOwner = if (employeeCodes.isEmpty()) emptyMap() else h.createQuery("SELECT employee_code, lower(username) FROM app.app_user WHERE employee_code = ANY(:c)")
            .bindArray("c", String::class.java, employeeCodes.distinct()).map { rs, _ -> rs.getString(1) to rs.getString(2) }.list().toMap()
        val nameCount = names.groupingBy { it }.eachCount()
        val codeCount = employeeCodes.groupingBy { it }.eachCount()
        val shortAmoAllowed by lazy { shortRepIdAllowed(h, Role.AMO) }

        val plans = ArrayList<Plan>()
        for (r in rows) {
            fun err(code: String) { errors[r.no] = code }
            if (!r.wellFormed) { err("cells"); continue }
            val role = Role.entries.firstOrNull { it.wire == r["role"].uppercase() }?.takeIf { it in ROLES }
            if (role == null) { err("bad_role"); continue }
            val username = r["username"].lowercase()
            val shapeOk = if (role == Role.AMO) MasterRules.MEMO_USERNAME.matches(username) else USERNAME.matches(username)
            if (!shapeOk || username == SYSTEM_USER) { err("bad_username"); continue }
            if (role == Role.AMO && username.length < MasterRules.APP_MIN_USERNAME_LENGTH && !shortAmoAllowed) { err("username_needs_app_release"); continue }
            if (nameCount.getValue(username) > 1) { err("duplicate_username_in_file"); continue }
            val ex = existing[username]
            if (ex != null && ex.role != role.wire) { err(if (ex.role == Role.SR.wire) "username_is_sr" else "role_conflict"); continue }
            val name = r["display_name"]
            if (name.isEmpty() || name.length > MasterRules.NAME_MAX) { err("bad_name"); continue }
            val phone = r["phone"].ifEmpty { null }
            if (phone != null && !PHONE.matches(phone)) { err("bad_phone"); continue }
            val status = r["status"].lowercase()
            if (status !in setOf("active", "disabled")) { err("bad_status"); continue }
            if (ex != null && ex.status == "active" && status == "disabled") { err("disable_in_portal"); continue }
            val employeeCode = r["employee_code"].ifEmpty { null }
            val email = r["email"].ifEmpty { null }
            val locale = r["locale"].lowercase().ifEmpty { if (role == Role.AMO || role == Role.TSO) "bn" else "en" }
            if ((employeeCode?.length ?: 0) > MasterRules.EMPLOYEE_CODE_MAX || (email?.length ?: 0) > 120 || locale !in setOf("bn", "en")) { err("cells"); continue }
            if (employeeCode != null && (codeCount.getValue(employeeCode) > 1 || codeOwner[employeeCode]?.let { it != username } == true)) { err("employee_code_taken"); continue }
            val wantKind = KIND.getValue(role)
            val kind = r["scope_kind"].lowercase().ifEmpty { if (wantKind == "national") "national" else "" }
            if (kind != wantKind) { err("scope_kind_mismatch"); continue }
            val scopeCodes = r["scope_codes"].split(';').map { it.trim() }.filter { it.isNotEmpty() }
            val countOk = when (wantKind) { "national" -> scopeCodes.isEmpty(); "zone" -> scopeCodes.size == 1; else -> scopeCodes.size in 1..100 }
            if (!countOk || scopeCodes.toSet().size != scopeCodes.size) { err("scope_count"); continue }
            val scopeIds = scopeCodes.map { geo[wantKind]?.get(it) }
            if (scopeIds.any { it == null }) { err("scope_code_unknown"); continue }
            val brandCodes = r["brands"].split(';').map { it.trim() }.filter { it.isNotEmpty() }
            if (role != Role.BRAND && brandCodes.isNotEmpty()) { err("brands_not_applicable"); continue }
            val brandIds = brandCodes.map { brands[it] }
            if (role == Role.BRAND && (brandIds.isEmpty() || brandIds.any { it == null } || brandIds.toSet().size != brandIds.size)) { err("brand_unknown"); continue }
            if (ex != null && ex.status != status) notes["status_differs_left_alone"] = (notes["status_differs_left_alone"] ?: 0) + 1
            plans += Plan(role, username, name, employeeCode, phone, email, locale, status, wantKind.takeIf { it != "national" }, scopeIds.filterNotNull(), brandIds.filterNotNull().sorted(), ex)
        }

        // Counts the owner should look at; none of them stops a load.
        val amoZones = plans.filter { it.role == Role.AMO && it.status == "active" }.map { it.scopeIds.single() }
        if (amoZones.isNotEmpty()) {
            amoZones.groupingBy { it }.eachCount().count { it.value > 1 }.takeIf { it > 0 }?.let { notes["zone_has_two_amos"] = it }
            val active = h.createQuery("SELECT id FROM app.zone WHERE status = 'active'").mapTo(Long::class.java).list()
            active.count { it !in amoZones.toSet() }.takeIf { it > 0 }?.let { notes["zone_without_amo"] = it }
        }
        val tsoTerritories = plans.filter { it.role == Role.TSO && it.status == "active" }.flatMap { it.scopeIds }.toSet()
        if (tsoTerritories.isNotEmpty()) {
            val active = h.createQuery("SELECT id FROM app.territory WHERE status = 'active'").mapTo(Long::class.java).list()
            active.count { it !in tsoTerritories }.takeIf { it > 0 }?.let { notes["territory_without_tso"] = it }
        }
        return plans
    }

    // ---- apply -------------------------------------------------------------------------------------------------------------------------------

    /** Counts what [p] needs and, when [apply], writes it. The counting and the writing share every comparison, so the dry run says what the apply does. */
    private fun write(h: Handle, p: Plan, from: LocalDate, apply: Boolean, counts: RoleCounts) {
        val homeZone = if (p.role == Role.AMO) p.scopeIds.single() else null
        val ex = p.existing
        var changed = false
        val userId: Long? = if (ex == null) {
            counts.created++
            if (!apply) null else h.createQuery(
                "INSERT INTO app.app_user (username, full_name, role, employee_code, phone, email, locale, home_zone_id, status, must_change_password, disabled_at) " +
                    "VALUES (:u, :n, :r, :e, :p, :m, :l, :z, :s, true, CASE WHEN :s = 'disabled' THEN now() END) RETURNING id",
            ).bind("u", p.username).bind("n", p.name).bind("r", p.role.wire).bind("e", p.employeeCode).bind("p", p.phone).bind("m", p.email).bind("l", p.locale)
                .bind("z", homeZone).bind("s", p.status).mapTo(Long::class.java).one()
        } else {
            val name = p.name
            val employeeCode = p.employeeCode ?: ex.employeeCode
            val phone = p.phone ?: ex.phone
            val email = p.email ?: ex.email
            val zone = homeZone ?: ex.homeZoneId
            if (name != ex.fullName || employeeCode != ex.employeeCode || phone != ex.phone || email != ex.email || zone != ex.homeZoneId) {
                changed = true
                if (apply) {
                    // A home zone change is a scope change of the account: the version bump ends the tokens that carry the old one.
                    h.createUpdate(
                        "UPDATE app.app_user SET full_name = :n, employee_code = :e, phone = :p, email = :m, home_zone_id = :z, " +
                            "scope_version = scope_version + CASE WHEN home_zone_id IS DISTINCT FROM :z THEN 1 ELSE 0 END WHERE id = :id",
                    ).bind("n", name).bind("e", employeeCode).bind("p", phone).bind("m", email).bind("z", zone).bind("id", ex.id).execute()
                }
            }
            ex.id
        }

        var scopeChanged = false
        if (p.scopeType != null) scopeChanged = scope(h, userId, p.scopeType, p.scopeIds.toSet(), from, apply)
        if (p.role == Role.BRAND) scopeChanged = brands(h, userId, p.brandIds, apply) || scopeChanged
        if (scopeChanged) counts.scopeChanged++
        if (ex != null) { if (changed || scopeChanged) counts.updated++ else counts.unchanged++ }
    }

    /** The effective-dated scope diff of one user; true when a node was closed, opened or removed. A new user ([userId] null on a dry run) always changes. */
    private fun scope(h: Handle, userId: Long?, type: String, wanted: Set<Long>, from: LocalDate, apply: Boolean): Boolean {
        if (userId == null) return true
        class Node(val id: Long, val type: String, val nodeId: Long, val validFrom: LocalDate, val validTo: LocalDate?)
        val open = h.createQuery("SELECT id, node_type, node_id, valid_from, valid_to FROM app.user_scope WHERE user_id = :u AND (valid_to IS NULL OR valid_to > :f) ORDER BY id FOR UPDATE")
            .bind("u", userId).bind("f", from)
            .map { rs, _ -> Node(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getObject(4, LocalDate::class.java), rs.getObject(5, LocalDate::class.java)) }.list()
        fun json(type: String, nodeId: Long, vf: LocalDate, vt: LocalDate?): JsonElement = JsonObject(mapOf(
            "node_type" to JsonPrimitive(type), "node_id" to JsonPrimitive(nodeId), "valid_from" to JsonPrimitive(vf.toString()), "valid_to" to (vt?.let { JsonPrimitive(it.toString()) } ?: JsonNull),
        ))
        val before = ArrayList<JsonElement>(); val after = ArrayList<JsonElement>()
        val pending = wanted.toMutableSet()
        // Rows that start after the load's date are plans this roster replaces: they go first, so nothing can overlap what is opened below.
        for (n in open.filter { it.validFrom.isAfter(from) }) {
            before += json(n.type, n.nodeId, n.validFrom, n.validTo)
            if (apply) h.createUpdate("DELETE FROM app.user_scope WHERE id = :i").bind("i", n.id).execute()
        }
        for (n in open.filter { !it.validFrom.isAfter(from) }) {
            val keep = n.type == type && n.nodeId in pending
            if (keep) {
                pending.remove(n.nodeId)
                if (n.validTo != null) {
                    before += json(n.type, n.nodeId, n.validFrom, n.validTo)
                    if (apply) h.createUpdate("UPDATE app.user_scope SET valid_to = NULL WHERE id = :i").bind("i", n.id).execute()
                    after += json(n.type, n.nodeId, n.validFrom, null)
                }
            } else {
                before += json(n.type, n.nodeId, n.validFrom, n.validTo)
                if (n.validFrom == from) { if (apply) h.createUpdate("DELETE FROM app.user_scope WHERE id = :i").bind("i", n.id).execute() }
                else {
                    if (apply) h.createUpdate("UPDATE app.user_scope SET valid_to = :t WHERE id = :i").bind("t", from).bind("i", n.id).execute()
                    after += json(n.type, n.nodeId, n.validFrom, from)
                }
            }
        }
        for (nodeId in pending.sorted()) {
            if (apply) {
                h.createUpdate("INSERT INTO app.user_scope (user_id, node_type, node_id, valid_from, reason) VALUES (:u, :t, :n, :f, 'roster load')")
                    .bind("u", userId).bind("t", type).bind("n", nodeId).bind("f", from).execute()
            }
            after += json(type, nodeId, from, null)
        }
        if (before.isEmpty() && after.isEmpty()) return false
        if (apply) {
            h.createUpdate("UPDATE app.app_user SET scope_version = scope_version + 1 WHERE id = :u").bind("u", userId).execute()
            AuditLog.write(h, null, "user_scope", userId.toString(), "put", JsonArray(before), JsonArray(after), "roster load", null, via = "job")
        }
        return true
    }

    private fun brands(h: Handle, userId: Long?, wanted: List<Long>, apply: Boolean): Boolean {
        if (userId == null) return true
        val have = h.createQuery("SELECT brand_id FROM app.user_brand_scope WHERE user_id = :u ORDER BY brand_id").bind("u", userId).mapTo(Long::class.java).list()
        if (have == wanted) return false
        if (apply) {
            h.createUpdate("DELETE FROM app.user_brand_scope WHERE user_id = :u").bind("u", userId).execute()
            wanted.forEach { b -> h.createUpdate("INSERT INTO app.user_brand_scope (user_id, brand_id) VALUES (:u, :b)").bind("u", userId).bind("b", b).execute() }
            h.createUpdate("UPDATE app.app_user SET scope_version = scope_version + 1 WHERE id = :u").bind("u", userId).execute()
            AuditLog.write(
                h, null, "user_access", userId.toString(), "set_brands", JsonObject(mapOf("brand_ids" to JsonArray(have.map { JsonPrimitive(it) }))),
                JsonObject(mapOf("brand_ids" to JsonArray(wanted.map { JsonPrimitive(it) }))), "roster load", null, via = "job",
            )
        }
        return true
    }

    /** The only things taken from a database failure: its SQLSTATE and constraint NAME. Never its message or cause (they echo the row). */
    private fun sanitize(e: Throwable): AccountsException {
        var state: String? = null
        var constraint: String? = null
        var t: Throwable? = e
        var hops = 0
        while (t != null && hops++ < 16) {
            if (t is java.sql.SQLException) {
                state = t.sqlState
                val sql: Throwable = t
                constraint = runCatching {
                    val m = sql.javaClass.getMethod("getServerErrorMessage").invoke(sql)
                    m?.javaClass?.getMethod("getConstraint")?.invoke(m) as String?
                }.getOrNull()
                break
            }
            t = t.cause
        }
        return AccountsException("the roster load failed (${e.javaClass.simpleName}, SQLSTATE ${state ?: "none"}, constraint ${constraint ?: "none"}); nothing was applied")
    }

    companion object {
        /** Roles a roster may carry. SR comes from the master workbook, SUPERADMIN from the bootstrap, TOP is retired. */
        val ROLES: Set<Role> = setOf(Role.AMO, Role.TSO, Role.DMO, Role.WM, Role.NATIONAL, Role.BRAND, Role.ADMIN, Role.ANALYST, Role.SUPPORT)
        internal val KIND: Map<Role, String> = mapOf(
            Role.AMO to "zone", Role.TSO to "territory", Role.DMO to "division", Role.WM to "wing",
            Role.NATIONAL to "national", Role.BRAND to "national", Role.ADMIN to "national", Role.ANALYST to "national", Role.SUPPORT to "national",
        )
        private val USERNAME = Regex("^[a-z][a-z0-9._-]{2,39}$")
        private val PHONE = Regex("^01[3-9][0-9]{8}$")
        private const val SYSTEM_USER = "aron.system"
        /** One roster load at a time (transaction-level advisory lock). */
        const val LOCK_KEY = 7204190231L
    }
}
