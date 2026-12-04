package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronPrincipal
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.Reach
import com.aktcl.aron.backend.platform.ReachResolver
import com.aktcl.aron.backend.platform.ServerConfig
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.jdbi.v3.core.Handle
import java.time.LocalDate
import java.util.UUID

/**
 * Shared rules of the target portal (lane target-portal, D-TARGET-PORTAL-01..): who may enter targets (`cfg.target.entry_roles`), how many rows a batch may
 * hold (`cfg.target.upload_max_rows`), what a change after the first day of the month is (`cfg.target.lock_after_month_start`), the reach of a TSO, DMO or WM
 * on every line, and the append-only change log. Every reader of the config falls back to the value the registry ships, so a missing key never widens access.
 */
internal object TargetPortal {
    const val ENTRY_ROLES_KEY = "cfg.target.entry_roles"
    const val MAX_ROWS_KEY = "cfg.target.upload_max_rows"
    const val LOCK_KEY = "cfg.target.lock_after_month_start"
    const val TEMPLATE_KEY = "cfg.target.template_version"

    /** The cap app.route_target_batch.row_count has always had: the config can lower it, never raise it. */
    const val ROW_CAP = 20_000

    /** Roles that may enter targets: SUPERADMIN always, ADMIN by default, plus the roles of `cfg.target.entry_roles`. A malformed value fails closed (ADMIN and SUPERADMIN). */
    fun entryRoles(config: ServerConfig?): Set<Role> {
        val configured = runCatching { config?.value(ENTRY_ROLES_KEY)?.jsonArray?.mapNotNull { e -> Role.entries.firstOrNull { it.wire == e.jsonPrimitive.content } }?.toSet() }.getOrNull()
        val roles = (configured ?: setOf(Role.ADMIN)) + Role.SUPERADMIN
        // Only the portal roles that can sit on the maker side of a target change are honoured.
        return roles.filter { it in MAKER_ROLES }.toSet()
    }

    private val MAKER_ROLES = setOf(Role.TSO, Role.DMO, Role.WM, Role.ADMIN, Role.SUPERADMIN)

    fun maxRows(config: ServerConfig?): Int =
        runCatching { config?.value(MAX_ROWS_KEY)?.jsonPrimitive?.int }.getOrNull()?.coerceIn(1, ROW_CAP) ?: ROW_CAP

    fun lockAfterStart(config: ServerConfig?): Boolean =
        runCatching { config?.value(LOCK_KEY)?.jsonPrimitive?.boolean }.getOrNull() ?: true

    fun templateVersion(config: ServerConfig?): Int =
        runCatching { config?.value(TEMPLATE_KEY)?.jsonPrimitive?.int }.getOrNull()?.coerceIn(1, 999) ?: 1

    /** A change applied after the first day of the month it targets is a correction (recorded as such in the history). */
    fun isCorrection(config: ServerConfig?, month: LocalDate, today: LocalDate): Boolean =
        lockAfterStart(config) && month == today.withDayOfMonth(1) && today.dayOfMonth > 1

    /** The roles besides ADMIN and SUPERADMIN whose lines are judged by reach (TSO, DMO, WM). */
    fun reachJudged(role: Role): Boolean = role !in setOf(Role.ADMIN, Role.SUPERADMIN)

    /** The reach of the user who made a request, as it is now (a maker's reach may have changed since the request was submitted). */
    fun makerReach(resolver: ReachResolver?, userId: Long, roleWire: String, today: LocalDate): Reach? {
        val role = Role.entries.firstOrNull { it.wire == roleWire } ?: return null
        return resolver?.reach(userId, role, 0L, today)
    }

    fun outOfScope(pointer: String): ApiProblem =
        ApiProblem(ProblemCode.ERR_OUT_OF_SCOPE, "a row is outside your territory", errors = listOf(FieldError(pointer, "out_of_reach")))

    /** The caller's reach when the role is judged by reach, null for ADMIN and SUPERADMIN (national by role). A judged role without a resolver is refused (fail closed). */
    fun callerReach(resolver: ReachResolver?, p: AronPrincipal, today: LocalDate): Reach? {
        if (!reachJudged(p.role)) return null
        if (resolver == null) throw AdminSupport.forbidden("targets are not available to this role in this environment")
        return resolver.reach(p.userId, p.role, p.scopeVersion, today)
    }

    class Change(val kind: String, val key: String, val old: JsonElement?, val new: JsonElement, val correction: Boolean = false)

    /** One log line per changed cell, in the transaction of the live write. An unchanged cell writes nothing. */
    fun log(h: Handle, changes: List<Change>, batch: UUID, requestId: Long?, madeBy: Long, appliedBy: Long, reason: String, businessDate: LocalDate) {
        val real = changes.filter { it.old != it.new }
        if (real.isEmpty()) return
        val b = h.prepareBatch(
            "INSERT INTO app.target_change_log (kind, key, old_value, new_value, change, batch_uuid, approval_request_id, made_by, applied_by, reason, correction, business_date) " +
                "VALUES (:kind, :key, CAST(:old AS jsonb), CAST(:new AS jsonb), :change, :batch, :req, :made, :applied, :reason, :corr, :bd)",
        )
        real.forEach { c ->
            b.bind("kind", c.kind).bind("key", c.key.take(200)).bind("old", c.old?.toString()).bind("new", c.new.toString()).bind("change", if (c.old == null) "insert" else "update")
                .bind("batch", batch).bind("req", requestId).bind("made", madeBy).bind("applied", appliedBy).bind("reason", reason).bind("corr", c.correction).bind("bd", businessDate).add()
        }
        b.execute()
    }

    fun obj(vararg pairs: Pair<String, Any?>): JsonObject = JsonObject(pairs.associate { (k, v) ->
        k to when (v) { null -> JsonNull; is Number -> JsonPrimitive(v); is Boolean -> JsonPrimitive(v); is JsonElement -> v; else -> JsonPrimitive(v.toString()) }
    })

    fun arr(items: List<JsonElement>) = JsonArray(items)
}

/** What a commit needs to write its history: the approval request row (null under the direct policy), the lock flag and the Dhaka business date. */
internal class LogCtx(val requestRowId: Long?, val lock: Boolean, val today: LocalDate) {
    /** True for a change to the month that has already started (after its first day) while the lock is on. */
    fun correction(month: LocalDate): Boolean = lock && month == today.withDayOfMonth(1) && today.dayOfMonth > 1
}
